from __future__ import annotations

import calendar
import datetime as dt
from typing import Any, Dict, List, Optional

from .db import Database
from .planning import get_planned_expenses_for_month
from .qq_bot import TZ_SHANGHAI
from .subscriptions import get_upcoming_precharges_for_month

TYPE_META: List[tuple[str, str]] = [
    ("credit_bill", "白条/月付"),
    ("friend_loan", "朋友借账"),
    ("phone_plan", "电话费"),
    ("subscription", "会员订阅"),
    ("recurring", "固定账单"),
    ("planned", "近期预付"),
]

TYPE_LABEL_MAP: Dict[str, str] = dict(TYPE_META)


def _clamp_day(year: int, month: int, day: int) -> int:
    max_day = calendar.monthrange(year, month)[1]
    return max(1, min(int(day or 1), max_day))


def compute_monthly_commitment_summary(
    db: Database,
    ym_str: str,
    owner: str = "me",
    today: Optional[dt.date] = None,
    user_id: int = 1,
) -> Dict[str, Any]:
    """
    计算指定月份 ym_str 下全部 5 类应付账单的聚合总额与逐项明细：
    1. 白条/月付（credit_bills 指定月份未还账单）
    2. 电话费（phone_plans 推演落在该月的固定充值）
    3. 会员订阅（subscriptions 该月到期且计划续费）
    4. 固定账单（recurring_rules 启用中的支出规则；当月已自动入账 last_run_ym == ym 则跳过）
    5. 近期预付款（planned_expenses 该月待支付项，含当月跨月顺延项）
    """
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    try:
        t_year, t_month = [int(x) for x in ym_str.strip().split("-")]
        if not (2000 <= t_year <= 2100 and 1 <= t_month <= 12):
            raise ValueError
    except Exception:
        t_year, t_month = ref.year, ref.month

    norm_ym = f"{t_year:04d}-{t_month:02d}"
    cur_ym = f"{ref.year:04d}-{ref.month:02d}"
    is_past_month = (t_year, t_month) < (ref.year, ref.month)
    days_in_month = calendar.monthrange(t_year, t_month)[1]

    items: List[Dict[str, Any]] = []
    totals_by_type: Dict[str, int] = {k: 0 for k, _ in TYPE_META}
    counts_by_type: Dict[str, int] = {k: 0 for k, _ in TYPE_META}

    # 1 + 2 + 3: 统一复用预扣引擎（单次 DB 扫描，零重复计算）
    precharges = get_upcoming_precharges_for_month(
        db, ym_str=norm_ym, owner=owner, today=ref, user_id=user_id
    )
    for p in precharges:
        amt = int(p.get("amount_cents") or 0)
        if amt <= 0:
            continue
        raw_type = str(p.get("item_type") or "subscription")
        if raw_type == "credit_bill":
            item_type = "credit_bill"
            ref_id = int(p.get("credit_bill_id") or 0)
            subtitle = str(p.get("note") or "信用账单待还")
            due_date = str(p.get("charge_date") or "")
        elif raw_type == "friend_loan":
            item_type = "friend_loan"
            ref_id = int(p.get("friend_loan_id") or 0)
            subtitle = str(p.get("note") or "朋友借账 · 未还")
            due_date = str(p.get("exact_due_date") or "")
        elif raw_type == "phone_plan":
            item_type = "phone_plan"
            ref_id = int(p.get("phone_plan_id") or 0)
            subtitle = str(p.get("note") or "固定话费充值")
            due_date = str(p.get("charge_date") or "")
        else:
            item_type = "subscription"
            ref_id = int(p.get("subscription_id") or 0)
            mode_tag = "自动续费" if p.get("renew_mode") == "auto" else "计划续费"
            est_tag = " · 预估" if p.get("price_estimated") else ""
            note_part = f" · {p['note']}" if p.get("note") else ""
            subtitle = f"{mode_tag}{est_tag}{note_part}"
            due_date = str(p.get("charge_date") or "")

        days_left = int(p.get("days_left") if p.get("days_left") is not None else 999)
        items.append(
            {
                "key": f"{item_type}:{ref_id}:{due_date}",
                "item_type": item_type,
                "type_label": TYPE_LABEL_MAP[item_type],
                "ref_id": ref_id,
                "name": str(p.get("name") or ""),
                "due_date": due_date,
                "due_label": due_date[5:] if len(due_date) == 10 else f"{t_month}月内",
                "days_left": days_left,
                "amount_cents": amt,
                "amount_yuan": round(amt / 100.0, 2),
                "category": str(p.get("category") or "其他"),
                "subtitle": subtitle,
                "is_due_soon": bool(p.get("is_due_soon", False)),
                "action_target": item_type,
                "_sort_date": due_date or f"{norm_ym}-99",
            }
        )
        totals_by_type[item_type] += amt
        counts_by_type[item_type] += 1

    # 4. 固定账单（过去月份跳过；本月已入账 last_run_ym == norm_ym 跳过避免重复统计）
    if not is_past_month:
        for rule in db.list_recurring_rules(user_id=user_id):
            if not rule.get("enabled"):
                continue
            if rule.get("direction") != "expense":
                continue
            if (rule.get("owner") or "me") != owner:
                continue
            amt = int(rule.get("amount_cents") or 0)
            if amt <= 0:
                continue
            if norm_ym == cur_ym and str(rule.get("last_run_ym") or "").strip() == norm_ym:
                continue
            d_day = _clamp_day(t_year, t_month, int(rule.get("day_of_month") or 1))
            due_dt = dt.date(t_year, t_month, d_day)
            due_date = due_dt.strftime("%Y-%m-%d")
            days_left = (due_dt - ref).days
            pm = str(rule.get("payment_method") or "固定账单").strip()
            items.append(
                {
                    "key": f"recurring:{rule['id']}:{norm_ym}",
                    "item_type": "recurring",
                    "type_label": TYPE_LABEL_MAP["recurring"],
                    "ref_id": int(rule["id"]),
                    "name": str(rule.get("name") or "固定账单"),
                    "due_date": due_date,
                    "due_label": due_date[5:],
                    "days_left": days_left,
                    "amount_cents": amt,
                    "amount_yuan": round(amt / 100.0, 2),
                    "category": str(rule.get("category") or "居家"),
                    "subtitle": f"每月{rule['day_of_month']}日 · {pm}",
                    "is_due_soon": 0 <= days_left <= 5,
                    "action_target": "recurring",
                    "_sort_date": due_date,
                }
            )
            totals_by_type["recurring"] += amt
            counts_by_type["recurring"] += 1

    # 5. 近期预付款（当月自动先执行跨月顺延，仅统计 pending）
    planned_list = get_planned_expenses_for_month(
        db, norm_ym, owner=owner, include_settled=False, today=ref, user_id=user_id
    )
    for pe in planned_list:
        amt = int(pe.get("amount_cents") or 0)
        if amt <= 0:
            continue
        exp_date = str(pe.get("expected_date") or "").strip()
        days_left = 999
        due_label = f"{t_month}月内"
        sort_date = f"{norm_ym}-{days_in_month:02d}~z"
        if len(exp_date) == 10:
            try:
                pe_dt = dt.date.fromisoformat(exp_date)
                days_left = (pe_dt - ref).days
                due_label = exp_date[5:]
                sort_date = exp_date
            except Exception:
                exp_date = ""
        roll_cnt = int(pe.get("rollover_count") or 0)
        sub_parts: List[str] = []
        if roll_cnt > 0:
            sub_parts.append(f"顺延第{roll_cnt}月")
        if pe.get("group_short_label"):
            sub_parts.append(str(pe["group_short_label"]))
        if pe.get("note"):
            sub_parts.append(str(pe["note"]))
        items.append(
            {
                "key": f"planned:{pe['id']}:{norm_ym}",
                "item_type": "planned",
                "type_label": TYPE_LABEL_MAP["planned"],
                "ref_id": int(pe["id"]),
                "name": str(pe.get("title") or "近期预付"),
                "due_date": exp_date,
                "due_label": due_label,
                "days_left": days_left,
                "amount_cents": amt,
                "amount_yuan": round(amt / 100.0, 2),
                "category": str(pe.get("category") or "其他"),
                "subtitle": " · ".join(sub_parts) if sub_parts else "计划预付款",
                "is_due_soon": 0 <= days_left <= 5,
                "action_target": "planned",
                "_sort_date": sort_date,
            }
        )
        totals_by_type["planned"] += amt
        counts_by_type["planned"] += 1

    items.sort(key=lambda x: (x["_sort_date"], -x["amount_cents"], x["key"]))
    for it in items:
        it.pop("_sort_date", None)

    breakdown = [
        {
            "type": t_key,
            "label": t_label,
            "amount_cents": totals_by_type[t_key],
            "amount_yuan": round(totals_by_type[t_key] / 100.0, 2),
            "count": counts_by_type[t_key],
        }
        for t_key, t_label in TYPE_META
    ]
    total_due_cents = sum(totals_by_type.values())

    return {
        "ym": norm_ym,
        "owner": owner,
        "total_due_cents": total_due_cents,
        "total_due_yuan": round(total_due_cents / 100.0, 2),
        "item_count": len(items),
        "breakdown": breakdown,
        "items": items,
    }
