from __future__ import annotations

import asyncio
import datetime as dt
import re
import time
import uuid
from typing import Any, Dict, Optional, Tuple

import httpx

from .db import Database
from .dedup import ingest_transaction
from .models import TransactionIngest

TZ_SHANGHAI = dt.timezone(dt.timedelta(hours=8))


def _period_range(period: str) -> Tuple[int, int, str]:
    now = dt.datetime.now(TZ_SHANGHAI)
    start_today = now.replace(hour=0, minute=0, second=0, microsecond=0)
    if period in ("today", "今天", "今日"):
        start = start_today
        end = start + dt.timedelta(days=1)
        label = start.strftime("%Y-%m-%d（今日）")
    elif period in ("yesterday", "昨天", "昨日"):
        start = start_today - dt.timedelta(days=1)
        end = start_today
        label = start.strftime("%Y-%m-%d（昨日）")
    elif period in ("week", "本周", "这周"):
        start = start_today - dt.timedelta(days=start_today.weekday())
        end = start + dt.timedelta(days=7)
        label = f"{start.strftime('%m/%d')}~{now.strftime('%m/%d')}（本周）"
    else:
        start = start_today.replace(day=1)
        if start.month == 12:
            end = start.replace(year=start.year + 1, month=1)
        else:
            end = start.replace(month=start.month + 1)
        label = start.strftime("%Y年%m月")
    return int(start.timestamp() * 1000), int(end.timestamp() * 1000), label


def compute_custody_balance_cents(db: Database, user_id: int = 1) -> int:
    with db.connection() as conn:
        rows = conn.execute(
            "SELECT amount_cents, direction, tx_kind FROM transactions WHERE is_deleted = 0 AND confirm_status = 'confirmed' AND user_id = ? AND owner = 'custody'",
            (user_id,),
        ).fetchall()
    bal = 0
    for r in rows:
        amt = int(r["amount_cents"])
        kind = r["tx_kind"] or "normal"
        direction = r["direction"]
        if kind == "custody_deposit":
            bal += amt
        elif kind == "custody_withdraw":
            bal -= amt
        elif direction == "expense":
            bal -= amt
        elif direction == "income":
            bal += amt
    return bal


def build_summary_text(db: Database, period: str = "today", owner: str = "me", user_id: int = 1) -> str:
    start_ms, end_ms, label = _period_range(period)
    settings = db.get_settings()
    user_rec = db.find_user_by_id(user_id)
    custody_name = (user_rec or {}).get("custody_name") or settings.get("custody_name", "亲属卡/代管")

    with db.connection() as conn:
        rows = conn.execute(
            """
            SELECT * FROM transactions
            WHERE is_deleted = 0 AND confirm_status = 'confirmed' AND user_id = ? AND owner = ? AND occurred_at >= ? AND occurred_at < ?
            ORDER BY occurred_at DESC
            """,
            (user_id, owner, start_ms, end_ms),
        ).fetchall()
    txs = [db.row_to_tx(r) for r in rows]

    normal_expenses = [t for t in txs if t["tx_kind"] == "normal" and t["direction"] == "expense"]
    gross_expense_cents = sum(t["amount_cents"] for t in normal_expenses)
    reimbursed_cents = sum(
        t["reimburse_amount_cents"]
        for t in normal_expenses
        if t["reimburse_status"] == "settled"
    )
    net_expense_cents = max(0, gross_expense_cents - reimbursed_cents)
    income_cents = sum(t["amount_cents"] for t in txs if t["tx_kind"] == "normal" and t["direction"] == "income")

    title_owner = "我的账单" if owner == "me" else custody_name
    lines = [f"📒 {title_owner}【{label}】"]

    if owner == "custody":
        bal_cents = compute_custody_balance_cents(db, user_id=user_id)
        dep_cents = sum(t["amount_cents"] for t in txs if t["tx_kind"] == "custody_deposit")
        lines.append(f"🏦 当前代管余额：¥{bal_cents / 100.0:.2f}")
        if dep_cents > 0:
            lines.append(f"➕ 本期存入：¥{dep_cents / 100.0:.2f}")
        lines.append(f"💸 本期花销：¥{gross_expense_cents / 100.0:.2f}（{len(normal_expenses)} 笔）")
    else:
        if not txs:
            lines.append("暂无收支记录。")
        else:
            lines.append(f"💸 净支出：¥{net_expense_cents / 100.0:.2f}（{len(normal_expenses)} 笔）")
            if reimbursed_cents > 0:
                lines.append(f"🧾 已报销/AA冲抵：¥{reimbursed_cents / 100.0:.2f}")
            if income_cents > 0:
                lines.append(f"💰 收入/退款：¥{income_cents / 100.0:.2f}")

    cat_map: Dict[str, int] = {}
    for t in normal_expenses:
        eff = max(0, t["amount_cents"] - (t["reimburse_amount_cents"] if t["reimburse_status"] == "settled" else 0))
        cat_map[t["category"]] = cat_map.get(t["category"], 0) + eff
    top_cats = sorted(cat_map.items(), key=lambda x: x[1], reverse=True)[:5]

    if top_cats and net_expense_cents > 0:
        lines.append("📂 分类 Top：")
        for cat, cents in top_cats:
            pct = cents / net_expense_cents * 100.0
            lines.append(f"  · {cat}：¥{cents / 100.0:.2f} ({pct:.0f}%)")

    if normal_expenses:
        lines.append("🧾 最近几笔：")
        for t in normal_expenses[:5]:
            tm = dt.datetime.fromtimestamp(t["occurred_at"] / 1000.0, tz=TZ_SHANGHAI).strftime("%H:%M")
            title = t["purpose"] or t["merchant"] or t["category"]
            lines.append(f"  #{t['id']} [{tm}] ¥{t['amount_yuan']:.2f} {title}（{t['payment_method']}）")

    if owner == "me":
        bal = compute_custody_balance_cents(db, user_id=user_id)
        if bal != 0:
            lines.append(f"💳 {custody_name}当前余额：¥{bal / 100.0:.2f}")

    lines.append("💡 发送「备注 编号 内容」可随时改花销目的")
    return "\n".join(lines)


def format_single_tx_message(tx: Dict[str, Any], merged: bool = False) -> str:
    if tx["tx_kind"] == "custody_deposit":
        return f"🏦 代管小金库存入 #{tx['id']}：+¥{tx['amount_yuan']:.2f}（{tx['purpose']}）"
    icon = "💳" if tx["owner"] == "custody" else ("💸" if tx["direction"] == "expense" else "💰")
    owner_tag = "【亲属卡/代管】" if tx["owner"] == "custody" else ""
    merge_tag = "（已跨设备自动合并）" if merged else ""
    tm = dt.datetime.fromtimestamp(tx["occurred_at"] / 1000.0, tz=TZ_SHANGHAI).strftime("%H:%M")
    lines = [
        f"{icon} 自动记账 #{tx['id']}{owner_tag}{merge_tag}",
        f"金额：¥{tx['amount_yuan']:.2f}  |  分类：{tx['category']}",
        f"渠道：{tx['payment_method']}（{tx['device_name']}）",
    ]
    if tx["merchant"]:
        lines.append(f"商户：{tx['merchant']}")
    if tx["purpose"]:
        lines.append(f"目的：{tx['purpose']}")
    lines.append(f"时间：{tm}  |  回复「备注 {tx['id']} 新目的」可修改")
    return "\n".join(lines)


async def send_onebot_message(
    settings: Dict[str, Any],
    message: str,
    target_type: Optional[str] = None,
    target_id: Optional[str] = None,
) -> Tuple[bool, str]:
    base_url = (settings.get("qq_onebot_url") or "").strip().rstrip("/")
    t_type = (target_type or settings.get("qq_target_type") or "private").strip()
    t_id = str(target_id or settings.get("qq_target_id") or "").strip()
    token = (settings.get("qq_onebot_token") or "").strip()

    if not base_url or not t_id:
        return False, "未配置 OneBot API 地址或目标 QQ/群号"

    headers: Dict[str, str] = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"

    if t_type == "group":
        url = f"{base_url}/send_group_msg"
        payload = {"group_id": int(t_id), "message": message}
    else:
        url = f"{base_url}/send_private_msg"
        payload = {"user_id": int(t_id), "message": message}

    try:
        async with httpx.AsyncClient(timeout=8.0) as client:
            resp = await client.post(url, headers=headers, json=payload)
            resp.raise_for_status()
            return True, f"HTTP {resp.status_code}"
    except Exception as exc:
        return False, str(exc)


async def notify_transaction_if_enabled(db: Database, tx: Dict[str, Any], merged: bool) -> None:
    if int(tx.get("user_id") or 1) != 1:
        return
    settings = db.get_settings()
    if not settings.get("qq_bot_enabled") or not settings.get("qq_notify_on_record"):
        return
    msg = format_single_tx_message(tx, merged=merged)
    await send_onebot_message(settings, msg)


async def handle_bot_command(db: Database, text: str, user_id: int = 1) -> Optional[str]:
    cmd = (text or "").strip()
    if not cmd:
        return None
    cmd_clean = re.sub(r"^[#/!！]+", "", cmd).strip()

    if cmd_clean in ("账单帮助", "记账帮助"):
        return (
            "📒 自动记账机器人指令：\n"
            "· 今日账单 / 昨日账单 / 本周账单 / 本月账单\n"
            "· 亲属卡账单 / 代管余额\n"
            "· 记账 <目的> <金额>（例：记账 买咖啡 19.9）\n"
            "· 存钱 <金额> [备注]（存入代管小金库）\n"
            "· 代付 <目的> <金额>（从代管余额扣减）\n"
            "· 备注 <编号> <新目的>（例：备注 12 请客吃饭）\n"
            "· 撤销 <编号>（删除误记账单）"
        )

    if any(k in cmd_clean for k in ("亲属卡账单", "代管账单", "代管余额", "亲情卡账单")):
        return build_summary_text(db, "month", owner="custody", user_id=user_id)
    if any(k in cmd_clean for k in ("今日账单", "今天账单", "今天花了", "今日花了", "查今天")) or cmd_clean == "查账":
        return build_summary_text(db, "today", owner="me", user_id=user_id)
    if any(k in cmd_clean for k in ("昨日账单", "昨天账单", "昨天花了")):
        return build_summary_text(db, "yesterday", owner="me", user_id=user_id)
    if any(k in cmd_clean for k in ("本周账单", "这周账单", "这周花了", "本周花了")):
        return build_summary_text(db, "week", owner="me", user_id=user_id)
    if any(k in cmd_clean for k in ("本月账单", "这个月账单", "本月花了", "这个月花了")):
        return build_summary_text(db, "month", owner="me", user_id=user_id)

    # 存钱 <金额> [备注] -> 存入代管小金库
    m_dep = re.match(r"^(?:存钱|代管存钱)\s+(.+)$", cmd_clean)
    if m_dep:
        parts = m_dep.group(1).strip().split()
        amount_val: Optional[float] = None
        rest: list[str] = []
        for p in parts:
            if amount_val is None and re.fullmatch(r"\d+(?:\.\d{1,2})?", p):
                amount_val = float(p)
            else:
                rest.append(p)
        if amount_val is None or amount_val <= 0:
            return "❌ 格式示例：存钱 1000 或 存钱 500 零花钱"
        note = " ".join(rest).strip() or "存入代管小金库"
        ingest = TransactionIngest(
            client_event_id=f"qq-dep-{uuid.uuid4().hex}",
            occurred_at=int(time.time() * 1000),
            amount_cents=int(round(amount_val * 100)),
            direction="income",
            channel="qq_bot",
            payment_method="代管存入",
            merchant="代管存入",
            purpose=note,
            purpose_source="user",
            device_name="QQ机器人",
            owner="custody",
            tx_kind="custody_deposit",
        )
        _, _, tx = await ingest_transaction(db, ingest, user_id=user_id)
        bal = compute_custody_balance_cents(db, user_id=user_id)
        return f"🏦 已存入代管小金库 #{tx['id']}：+¥{tx['amount_yuan']:.2f}\n当前代管余额：¥{bal / 100.0:.2f}"

    # 代付 / 亲属卡 <目的> <金额>
    m_cust = re.match(r"^(?:代付|亲属卡)\s+(.+)$", cmd_clean)
    if m_cust:
        parts = m_cust.group(1).strip().split()
        amount_val = None
        rest = []
        for p in parts:
            if amount_val is None and re.fullmatch(r"\d+(?:\.\d{1,2})?", p):
                amount_val = float(p)
            else:
                rest.append(p)
        if amount_val is None or amount_val <= 0:
            return "❌ 格式示例：代付 买奶茶 28"
        purpose = " ".join(rest).strip() or "代付消费"
        ingest = TransactionIngest(
            client_event_id=f"qq-cust-{uuid.uuid4().hex}",
            occurred_at=int(time.time() * 1000),
            amount_cents=int(round(amount_val * 100)),
            direction="expense",
            channel="qq_bot",
            payment_method="亲属卡/代付",
            merchant=purpose,
            purpose=purpose,
            purpose_source="user",
            device_name="QQ机器人",
            owner="custody",
            tx_kind="normal",
        )
        _, _, tx = await ingest_transaction(db, ingest, user_id=user_id)
        bal = compute_custody_balance_cents(db, user_id=user_id)
        return f"💳 已记入亲属卡/代管 #{tx['id']}：-¥{tx['amount_yuan']:.2f}（{tx['purpose']}）\n剩余代管余额：¥{bal / 100.0:.2f}"

    m_note = re.match(r"^(?:备注|修改备注|目的)\s*#?(\d+)\s+(.+)$", cmd_clean)
    if m_note:
        tx_id = int(m_note.group(1))
        new_purpose = m_note.group(2).strip()
        tx = db.find_tx_by_id(tx_id, user_id=user_id)
        if not tx or tx["is_deleted"]:
            return f"❌ 未找到编号 #{tx_id} 的账单。"
        now = int(time.time() * 1000)
        with db.connection() as conn:
            conn.execute(
                "UPDATE transactions SET purpose = ?, purpose_source = 'user', updated_at = ? WHERE id = ? AND user_id = ?",
                (new_purpose, now, tx_id, user_id),
            )
        if tx["merchant"]:
            db.upsert_merchant_memory(tx["merchant"], tx["category"], new_purpose, user_id=user_id)
        return f"✅ 已更新账单 #{tx_id}（¥{tx['amount_yuan']:.2f}）花销目的为：{new_purpose}"

    m_del = re.match(r"^(?:撤销|删除|撤销账单|删除账单)\s*#?(\d+)$", cmd_clean)
    if m_del:
        tx_id = int(m_del.group(1))
        tx = db.find_tx_by_id(tx_id, user_id=user_id)
        if not tx:
            return f"❌ 未找到编号 #{tx_id} 的账单。"
        now = int(time.time() * 1000)
        with db.connection() as conn:
            conn.execute("UPDATE transactions SET is_deleted = 1, updated_at = ? WHERE id = ? AND user_id = ?", (now, tx_id, user_id))
        return f"🗑️ 已撤销账单 #{tx_id}（¥{tx['amount_yuan']:.2f} {tx['purpose'] or tx['merchant']}）"

    m_add = re.match(r"^记账\s+(.+)$", cmd_clean)
    if m_add:
        parts = m_add.group(1).strip().split()
        amount_val = None
        rest = []
        for p in parts:
            if amount_val is None and re.fullmatch(r"\d+(?:\.\d{1,2})?", p):
                amount_val = float(p)
            else:
                rest.append(p)
        if amount_val is None or amount_val <= 0:
            return "❌ 格式示例：记账 午饭 25.5"
        purpose = " ".join(rest).strip() or "手动记账"
        ingest = TransactionIngest(
            client_event_id=f"qq-{uuid.uuid4().hex}",
            occurred_at=int(time.time() * 1000),
            amount_cents=int(round(amount_val * 100)),
            direction="expense",
            channel="qq_bot",
            payment_method="QQ手动记账",
            merchant=purpose,
            purpose=purpose,
            purpose_source="user",
            device_name="QQ机器人",
            owner="me",
            tx_kind="normal",
        )
        _, _, tx = await ingest_transaction(db, ingest, user_id=user_id)
        return f"✅ 已记账 #{tx['id']}：¥{tx['amount_yuan']:.2f} | {tx['category']} | {tx['purpose']}"

    return None


async def daily_report_scheduler(db: Database, stop_event: asyncio.Event) -> None:
    while not stop_event.is_set():
        try:
            settings = db.get_settings()
            if settings.get("qq_bot_enabled") and settings.get("qq_daily_report_enabled"):
                now = dt.datetime.now(TZ_SHANGHAI)
                today_str = now.strftime("%Y-%m-%d")
                target_hm = (settings.get("qq_daily_report_time") or "22:00").strip()
                if now.strftime("%H:%M") == target_hm and settings.get("last_daily_report_date") != today_str:
                    db.set_setting("last_daily_report_date", today_str)
                    msg = build_summary_text(db, "today", owner="me")
                    await send_onebot_message(settings, msg)
        except Exception:
            pass
        try:
            await asyncio.wait_for(stop_event.wait(), timeout=30.0)
        except asyncio.TimeoutError:
            continue
