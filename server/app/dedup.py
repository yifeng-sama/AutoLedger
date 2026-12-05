from __future__ import annotations

import json
import time
from typing import Any, Dict, Tuple

from .classifier import clean_merchant_name, infer_category_and_purpose, is_generic_merchant
from .db import Database
from .models import TransactionIngest

APP_CHANNELS = {"wechat", "alipay"}
SMS_CHANNELS = {
    "sms_icbc", "sms_cmb", "sms_ccb", "sms_abc", "sms_boc", "sms_comm",
    "sms_psbc", "sms_citic", "sms_pingan", "sms_spdb", "sms_cib",
    "sms_ceb", "sms_cmbc", "sms_gdb",
}

CHANNEL_LABELS = {
    "wechat": "微信",
    "alipay": "支付宝",
    "sms_icbc": "工商银行",
    "sms_cmb": "招商银行",
    "sms_ccb": "建设银行",
    "sms_abc": "农业银行",
    "sms_boc": "中国银行",
    "sms_comm": "交通银行",
    "sms_psbc": "邮储银行",
    "sms_citic": "中信银行",
    "sms_pingan": "平安银行",
    "sms_spdb": "浦发银行",
    "sms_cib": "兴业银行",
    "sms_ceb": "光大银行",
    "sms_cmbc": "民生银行",
    "sms_gdb": "广发银行",
    "manual": "手动",
    "qq_bot": "QQ机器人",
    "recurring": "固定账单",
}

BANK_SHORT_LABELS = {
    "sms_icbc": "工行",
    "sms_cmb": "招行",
    "sms_ccb": "建行",
    "sms_abc": "农行",
    "sms_boc": "中行",
    "sms_comm": "交行",
    "sms_psbc": "邮储",
    "sms_citic": "中信",
    "sms_pingan": "平安",
    "sms_spdb": "浦发",
    "sms_cib": "兴业",
    "sms_ceb": "光大",
    "sms_cmbc": "民生",
    "sms_gdb": "广发",
}


def _is_sms_channel(ch: str) -> bool:
    return ch in SMS_CHANNELS or ch.startswith("sms_")

FAMILY_CARD_HINTS = ("亲属卡", "亲情卡", "亲密付", "家人卡")


def detect_custody_owner(
    declared_owner: str,
    tx_kind: str,
    payment_method: str,
    raw_text: str,
    purpose: str,
) -> str:
    if declared_owner == "custody" or tx_kind in ("custody_deposit", "custody_withdraw"):
        return "custody"
    hay = f"{payment_method} {raw_text} {purpose}"
    if any(k in hay for k in FAMILY_CARD_HINTS):
        return "custody"
    return "me"


def format_payment_method(channel: str, payment_method: str, card_last4: str) -> str:
    if payment_method.strip():
        return payment_method.strip()
    label = CHANNEL_LABELS.get(channel, channel)
    if card_last4:
        return f"{label}({card_last4})"
    return label


def build_merged_payment_method(
    app_channel: str,
    app_payment_method: str,
    sms_channel: str,
    card_last4: str,
) -> str:
    app_label = CHANNEL_LABELS.get(app_channel, app_channel)
    bank_label = BANK_SHORT_LABELS.get(sms_channel, CHANNEL_LABELS.get(sms_channel, sms_channel))
    bank_part = f"{bank_label}({card_last4})" if card_last4 else bank_label
    if bank_part in app_payment_method:
        return app_payment_method
    if "亲属卡" in app_payment_method or "亲情卡" in app_payment_method:
        return f"{app_payment_method} · {bank_part}"
    return f"{app_label} · {bank_part}"


def _pick_better_merchant(m1: str, m2: str) -> str:
    c1 = clean_merchant_name(m1)
    c2 = clean_merchant_name(m2)
    g1 = is_generic_merchant(c1)
    g2 = is_generic_merchant(c2)
    if not g1 and g2:
        return c1
    if g1 and not g2:
        return c2
    if not g1 and not g2:
        return c1 if len(c1) >= len(c2) else c2
    return c1 or c2


def _has_channel_group(merged_sources: list[dict[str, Any]], group: set[str]) -> bool:
    if group is SMS_CHANNELS:
        return any(_is_sms_channel(str(s.get("channel") or "")) for s in merged_sources)
    return any(s.get("channel") in group for s in merged_sources)


async def ingest_transaction(
    db: Database,
    payload: TransactionIngest,
    user_id: int = 1,
) -> Tuple[str, bool, Dict[str, Any]]:
    """
    入账核心（严格按 user_id 账号隔离）：
    1. 按 client_event_id 幂等去重
    2. 同账号跨设备 / 跨渠道智能融合（自动保留亲属卡/代管归属 owner='custody'）
    3. 同渠道短窗防抖（12秒内同金额同商户防重复抓取）
    4. 本地历史记忆 + 可选 LLM 自动推断分类与花销目的
    """
    existing_exact = db.find_tx_by_client_event_id(payload.client_event_id, user_id=user_id)
    if existing_exact is not None:
        if existing_exact.get("is_deleted"):
            return "duplicate", len(existing_exact["merged_sources"]) > 1, existing_exact
        now = int(time.time() * 1000)
        updates: Dict[str, Any] = {}
        was_pending = (existing_exact.get("confirm_status") or "confirmed") == "pending"
        promoted = was_pending and payload.confirm_status == "confirmed"
        if promoted:
            updates["confirm_status"] = "confirmed"
        if payload.purpose_source == "user" and payload.purpose.strip() and existing_exact["purpose"] != payload.purpose.strip():
            updates["purpose"] = payload.purpose.strip()[:120]
            updates["purpose_source"] = "user"
            if payload.category.strip():
                updates["category"] = payload.category.strip()
        elif (
            was_pending
            and payload.purpose_source == "ai"
            and existing_exact.get("purpose_source") == "auto"
            and payload.purpose.strip()
        ):
            updates["purpose"] = payload.purpose.strip()[:120]
            updates["purpose_source"] = "ai"
            if payload.category.strip():
                updates["category"] = payload.category.strip()
        if was_pending and payload.owner in ("me", "custody") and payload.owner != existing_exact["owner"] and payload.purpose_source == "user":
            updates["owner"] = payload.owner
        if was_pending and payload.reimburse_status in ("pending", "settled"):
            updates["reimburse_status"] = payload.reimburse_status
            aa_total = max(0, int(payload.aa_total_people or 0))
            aa_inc_self = bool(payload.aa_include_self)
            owed_p = (aa_total - 1 if aa_inc_self else aa_total) if (aa_total > 0 and (not aa_inc_self or aa_total >= 2)) else 0
            per_p = (existing_exact["amount_cents"] + aa_total // 2) // aa_total if aa_total > 0 else 0
            auto_amt = min(existing_exact["amount_cents"], per_p * owed_p) if owed_p > 0 else existing_exact["amount_cents"]
            target_amt = payload.reimburse_amount_cents or auto_amt
            updates["reimburse_amount_cents"] = target_amt
            updates["reimburse_note"] = payload.reimburse_note.strip()[:120]
            updates["aa_total_people"] = aa_total
            updates["aa_include_self"] = 1 if aa_inc_self else 0
            if payload.reimburse_status == "settled":
                updates["reimbursed_at"] = now
                updates["aa_settled_people"] = owed_p
                updates["aa_settled_cents"] = target_amt
            else:
                updates["aa_settled_people"] = min(owed_p, max(0, int(payload.aa_settled_people or 0))) if owed_p > 0 else 0
                updates["aa_settled_cents"] = min(target_amt, max(0, int(payload.aa_settled_cents or 0)))
        if updates:
            updates["updated_at"] = now
            set_clause = ", ".join(f"{k} = ?" for k in updates.keys())
            with db.connection() as conn:
                conn.execute(
                    f"UPDATE transactions SET {set_clause} WHERE id = ? AND user_id = ?",
                    list(updates.values()) + [existing_exact["id"], user_id],
                )
            existing_exact = db.find_tx_by_id(existing_exact["id"], user_id=user_id) or existing_exact
            if (
                existing_exact.get("confirm_status") == "confirmed"
                and existing_exact.get("tx_kind") == "normal"
                and existing_exact.get("purpose_source") == "user"
                and existing_exact.get("merchant")
                and not is_generic_merchant(existing_exact["merchant"])
            ):
                db.upsert_merchant_memory(
                    existing_exact["merchant"],
                    existing_exact["category"],
                    existing_exact["purpose"],
                    user_id=user_id,
                )
        return ("confirmed" if promoted else "duplicate"), len(existing_exact["merged_sources"]) > 1, existing_exact

    settings = db.get_settings()
    user_profile = db.find_user_by_id(user_id)
    custody_label = (user_profile or {}).get("custody_name") or settings.get("custody_name", "亲属卡/代管")
    window_ms = int(settings.get("dedup_window_seconds", 180)) * 1000
    same_channel_window_ms = 12_000
    incoming_merchant = clean_merchant_name(payload.merchant)
    incoming_pm = format_payment_method(payload.channel, payload.payment_method, payload.card_last4)
    resolved_owner = detect_custody_owner(
        payload.owner, payload.tx_kind, incoming_pm, payload.raw_text, payload.purpose
    )
    resolved_tx_kind = payload.tx_kind
    if resolved_tx_kind in ("custody_deposit", "custody_withdraw"):
        resolved_owner = "custody"

    # 仅同账号下的普通消费/收入参与跨设备支付App<->银行短信融合（不同用户绝对不串单）
    matched_tx: Dict[str, Any] | None = None
    match_kind: str = ""

    if resolved_tx_kind == "normal" and (payload.channel in APP_CHANNELS or _is_sms_channel(payload.channel)):
        min_ts = payload.occurred_at - window_ms
        max_ts = payload.occurred_at + window_ms
        with db.connection() as conn:
            rows = conn.execute(
                """
                SELECT * FROM transactions
                WHERE is_deleted = 0
                  AND user_id = ?
                  AND tx_kind = 'normal'
                  AND direction = ?
                  AND amount_cents = ?
                  AND occurred_at BETWEEN ? AND ?
                ORDER BY ABS(occurred_at - ?) ASC
                LIMIT 10
                """,
                (user_id, payload.direction, payload.amount_cents, min_ts, max_ts, payload.occurred_at),
            ).fetchall()
        candidates = [db.row_to_tx(r) for r in rows]

        for cand in candidates:
            delta_ms = abs(cand["occurred_at"] - payload.occurred_at)
            cand_sources = cand["merged_sources"] or [{"channel": cand["channel"], "device": cand["device_name"]}]

            if _is_sms_channel(payload.channel) and _has_channel_group(cand_sources, APP_CHANNELS) and not _has_channel_group(cand_sources, SMS_CHANNELS):
                matched_tx = cand
                match_kind = "cross_app_sms"
                break
            if payload.channel in APP_CHANNELS and _has_channel_group(cand_sources, SMS_CHANNELS) and not _has_channel_group(cand_sources, APP_CHANNELS):
                matched_tx = cand
                match_kind = "cross_app_sms"
                break

            if payload.channel == cand["channel"] and delta_ms <= same_channel_window_ms:
                cm = clean_merchant_name(cand["merchant"])
                if (
                    not incoming_merchant
                    or not cm
                    or incoming_merchant.lower() == cm.lower()
                    or is_generic_merchant(incoming_merchant)
                    or is_generic_merchant(cm)
                ):
                    matched_tx = cand
                    match_kind = "same_channel_debounce"
                    break

    now = int(time.time() * 1000)

    if matched_tx is not None:
        sources = list(matched_tx["merged_sources"])
        if not sources:
            sources.append(
                {
                    "channel": matched_tx["channel"],
                    "device": matched_tx["device_name"],
                    "client_event_id": matched_tx["client_event_id"],
                    "occurred_at": matched_tx["occurred_at"],
                }
            )
        sources.append(
            {
                "channel": payload.channel,
                "device": payload.device_name,
                "client_event_id": payload.client_event_id,
                "occurred_at": payload.occurred_at,
            }
        )
        event_ids = list(dict.fromkeys(matched_tx["merged_event_ids"] + [matched_tx["client_event_id"], payload.client_event_id]))

        if match_kind == "cross_app_sms":
            if payload.channel in APP_CHANNELS:
                new_channel = payload.channel
                sms_ch = matched_tx["channel"]
                card4 = matched_tx["card_last4"] or payload.card_last4
                new_pm = build_merged_payment_method(payload.channel, incoming_pm, sms_ch, card4)
                new_device = f"{payload.device_name}+{matched_tx['device_name']}" if payload.device_name != matched_tx["device_name"] else payload.device_name
            else:
                new_channel = matched_tx["channel"]
                sms_ch = payload.channel
                card4 = payload.card_last4 or matched_tx["card_last4"]
                new_pm = build_merged_payment_method(matched_tx["channel"], matched_tx["payment_method"], sms_ch, card4)
                new_device = f"{matched_tx['device_name']}+{payload.device_name}" if payload.device_name != matched_tx["device_name"] else matched_tx["device_name"]
        else:
            new_channel = matched_tx["channel"]
            card4 = matched_tx["card_last4"] or payload.card_last4
            new_pm = matched_tx["payment_method"] or incoming_pm
            new_device = matched_tx["device_name"]

        new_merchant = _pick_better_merchant(matched_tx["merchant"], incoming_merchant)
        # 只要任意一方标记或识别出亲属卡/代管，合并后保留为 custody！
        new_owner = "custody" if (matched_tx["owner"] == "custody" or resolved_owner == "custody") else "me"

        if matched_tx["purpose_source"] == "user":
            new_category = matched_tx["category"]
            new_purpose = matched_tx["purpose"]
            new_purpose_source = "user"
            if payload.purpose_source == "user" and payload.purpose.strip() and payload.purpose.strip() not in new_purpose:
                new_purpose = f"{new_purpose} / {payload.purpose.strip()}"
        elif payload.purpose_source == "user" and payload.purpose.strip():
            new_category = payload.category or matched_tx["category"]
            new_purpose = payload.purpose.strip()
            new_purpose_source = "user"
        elif new_merchant != matched_tx["merchant"] and not is_generic_merchant(new_merchant):
            new_category, new_purpose, new_purpose_source = await infer_category_and_purpose(
                db=db,
                merchant=new_merchant,
                amount_cents=payload.amount_cents,
                direction=payload.direction,
                channel=new_channel,
                occurred_at_ms=min(matched_tx["occurred_at"], payload.occurred_at),
                existing_category=matched_tx["category"],
                existing_purpose="",
                existing_purpose_source="auto",
                raw_text=f"{matched_tx['raw_text']} | {payload.raw_text}".strip(" |"),
                user_id=user_id,
            )
        else:
            new_category = matched_tx["category"]
            new_purpose = matched_tx["purpose"]
            new_purpose_source = matched_tx["purpose_source"]

        new_raw = matched_tx["raw_text"]
        if payload.raw_text and payload.raw_text not in new_raw:
            new_raw = f"{new_raw}\n---\n{payload.raw_text}".strip()

        prev_confirm = matched_tx.get("confirm_status") or "confirmed"
        new_confirm = "confirmed" if (prev_confirm == "confirmed" or payload.confirm_status == "confirmed") else "pending"

        with db.connection() as conn:
            conn.execute(
                """
                UPDATE transactions
                SET channel = ?,
                    payment_method = ?,
                    card_last4 = ?,
                    merchant = ?,
                    category = ?,
                    purpose = ?,
                    purpose_source = ?,
                    device_name = ?,
                    raw_text = ?,
                    owner = ?,
                    confirm_status = ?,
                    merged_sources = ?,
                    merged_event_ids = ?,
                    updated_at = ?
                WHERE id = ? AND user_id = ?
                """,
                (
                    new_channel,
                    new_pm,
                    card4,
                    new_merchant,
                    new_category,
                    new_purpose,
                    new_purpose_source,
                    new_device,
                    new_raw[:1000],
                    new_owner,
                    new_confirm,
                    json.dumps(sources, ensure_ascii=False),
                    json.dumps(event_ids, ensure_ascii=False),
                    now,
                    matched_tx["id"],
                    user_id,
                ),
            )
        updated = db.find_tx_by_id(matched_tx["id"], user_id=user_id)
        assert updated is not None
        if (
            new_confirm == "confirmed"
            and resolved_tx_kind == "normal"
            and new_purpose_source == "user"
            and new_merchant
            and not is_generic_merchant(new_merchant)
        ):
            db.upsert_merchant_memory(new_merchant, new_category, new_purpose, user_id=user_id)
        return "merged", True, updated

    # 3. 创建新账单
    if resolved_tx_kind == "custody_deposit":
        category = "存钱"
        purpose = payload.purpose.strip() or f"{custody_label}存钱"
        purpose_source = "user"
    elif resolved_tx_kind == "custody_withdraw":
        category = "取款"
        purpose = payload.purpose.strip() or f"{custody_label}取回"
        purpose_source = "user"
    else:
        category, purpose, purpose_source = await infer_category_and_purpose(
            db=db,
            merchant=incoming_merchant,
            amount_cents=payload.amount_cents,
            direction=payload.direction,
            channel=payload.channel,
            occurred_at_ms=payload.occurred_at,
            existing_category=payload.category,
            existing_purpose=payload.purpose,
            existing_purpose_source=payload.purpose_source,
            raw_text=payload.raw_text,
            user_id=user_id,
        )

    reimburse_status = payload.reimburse_status
    aa_total_people = max(0, int(payload.aa_total_people or 0))
    aa_include_self = bool(payload.aa_include_self)
    owed_people = (aa_total_people - 1 if aa_include_self else aa_total_people) if (aa_total_people > 0 and (not aa_include_self or aa_total_people >= 2)) else 0
    per_person_cents = (payload.amount_cents + aa_total_people // 2) // aa_total_people if aa_total_people > 0 else 0
    reimburse_amount_cents = payload.reimburse_amount_cents
    if reimburse_status in ("pending", "settled") and reimburse_amount_cents <= 0:
        reimburse_amount_cents = (
            min(payload.amount_cents, per_person_cents * owed_people)
            if owed_people > 0
            else payload.amount_cents
        )
    if reimburse_status == "none":
        aa_total_people = 0
        aa_settled_people = 0
        aa_settled_cents = 0
    elif reimburse_status == "settled":
        aa_settled_people = owed_people
        aa_settled_cents = reimburse_amount_cents
    else:
        aa_settled_people = min(owed_people, max(0, int(payload.aa_settled_people or 0))) if owed_people > 0 else 0
        aa_settled_cents = min(reimburse_amount_cents, max(0, int(payload.aa_settled_cents or 0)))
    reimbursed_at = now if reimburse_status == "settled" else None

    initial_sources = [
        {
            "channel": payload.channel,
            "device": payload.device_name,
            "client_event_id": payload.client_event_id,
            "occurred_at": payload.occurred_at,
        }
    ]
    initial_event_ids = [payload.client_event_id]

    with db.connection() as conn:
        cursor = conn.execute(
            """
            INSERT INTO transactions (
                user_id, client_event_id, occurred_at, amount_cents, direction, channel,
                payment_method, card_last4, merchant, category, purpose,
                purpose_source, device_name, raw_text, owner, tx_kind,
                reimburse_status, reimburse_amount_cents, reimburse_note, reimbursed_at,
                aa_total_people, aa_include_self, aa_settled_people, aa_settled_cents,
                merged_sources, merged_event_ids, confirm_status, is_deleted, created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
            """,
            (
                user_id,
                payload.client_event_id,
                payload.occurred_at,
                payload.amount_cents,
                payload.direction,
                payload.channel,
                incoming_pm,
                payload.card_last4,
                incoming_merchant,
                category,
                purpose,
                purpose_source,
                payload.device_name,
                payload.raw_text[:1000],
                resolved_owner,
                resolved_tx_kind,
                reimburse_status,
                reimburse_amount_cents,
                payload.reimburse_note.strip()[:120],
                reimbursed_at,
                aa_total_people,
                1 if aa_include_self else 0,
                aa_settled_people,
                aa_settled_cents,
                json.dumps(initial_sources, ensure_ascii=False),
                json.dumps(initial_event_ids, ensure_ascii=False),
                payload.confirm_status,
                now,
                now,
            ),
        )
        new_id = int(cursor.lastrowid)

    if (
        payload.confirm_status == "confirmed"
        and resolved_tx_kind == "normal"
        and purpose_source == "user"
        and incoming_merchant
        and not is_generic_merchant(incoming_merchant)
    ):
        db.upsert_merchant_memory(incoming_merchant, category, purpose, user_id=user_id)

    created = db.find_tx_by_id(new_id, user_id=user_id)
    assert created is not None
    return "created", False, created
