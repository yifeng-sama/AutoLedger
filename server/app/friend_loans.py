from __future__ import annotations

import calendar
import datetime as dt
import re
from typing import Any, Dict, List, Optional, Tuple

from .db import Database
from .qq_bot import TZ_SHANGHAI

_YM_RE = re.compile(r"^\d{4}-\d{2}$")
_DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")


def normalize_due_fields(due_ym: str = "", due_date: str = "") -> Tuple[str, str]:
    """
    规范化朋友借账的预计还款时间（均可选）：
    - 若填了合法 YYYY-MM-DD，则同步生成对应 YYYY-MM；
    - 若仅填了合法 YYYY-MM，则保留 due_ym、due_date 置空；
    - 否则两者置空（不计入具体月份应付汇总，仅单独展示提醒）。
    """
    raw_date = (due_date or "").strip()
    if _DATE_RE.match(raw_date):
        try:
            d = dt.date.fromisoformat(raw_date)
            if 2000 <= d.year <= 2100:
                norm_d = d.strftime("%Y-%m-%d")
                return norm_d[:7], norm_d
        except Exception:
            pass

    raw_ym = (due_ym or "").strip()
    if _YM_RE.match(raw_ym):
        try:
            y, m = [int(x) for x in raw_ym.split("-")]
            if 2000 <= y <= 2100 and 1 <= m <= 12:
                return f"{y:04d}-{m:02d}", ""
        except Exception:
            pass

    return "", ""


def enrich_friend_loan(loan: Dict[str, Any], today: Optional[dt.date] = None) -> Dict[str, Any]:
    """补充单期朋友借账的格式化金额、倒计时与逾期/临期标记。"""
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    amount_cents = max(0, int(loan.get("amount_cents") or 0))
    is_paid = bool(loan.get("is_paid", False))
    enabled = bool(loan.get("enabled", True))
    remind_days = int(loan.get("remind_days_before") or 5)
    due_ym, due_date = normalize_due_fields(str(loan.get("due_ym") or ""), str(loan.get("due_date") or ""))

    days_until_due = 999
    is_overdue = False
    is_due_soon = False

    if enabled and (not is_paid) and amount_cents > 0:
        if due_date:
            try:
                due_dt = dt.date.fromisoformat(due_date)
                days_until_due = (due_dt - ref).days
                is_overdue = days_until_due < 0
                is_due_soon = is_overdue or (0 <= days_until_due <= remind_days)
            except Exception:
                pass
        elif due_ym:
            try:
                y, m = [int(x) for x in due_ym.split("-")]
                if (y, m) < (ref.year, ref.month):
                    last_day = calendar.monthrange(y, m)[1]
                    days_until_due = (dt.date(y, m, last_day) - ref).days
                    is_overdue = True
                    is_due_soon = True
            except Exception:
                pass

    return {
        **loan,
        "amount_cents": amount_cents,
        "amount_yuan": round(amount_cents / 100.0, 2),
        "due_ym": due_ym,
        "due_date": due_date,
        "is_paid": is_paid,
        "paid_at": int(loan.get("paid_at") or 0),
        "remind_days_before": remind_days,
        "enabled": enabled,
        "days_until_due": days_until_due,
        "is_overdue": is_overdue,
        "is_due_soon": is_due_soon,
    }


def get_upcoming_friend_loan_precharges_for_month(
    db: Database,
    ym_str: str,
    owner: str = "me",
    today: Optional[dt.date] = None,
    user_id: int = 1,
) -> List[Dict[str, Any]]:
    """
    将「未还且填了对应预计还款月份」的朋友借账自动计入该月待扣与顶部月度应付总计；
    未填预计还款月份或已标记已还的记录不计入。
    """
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    try:
        t_year, t_month = [int(x) for x in ym_str.split("-")]
        norm_target = f"{t_year:04d}-{t_month:02d}"
        last_day = calendar.monthrange(t_year, t_month)[1]
    except Exception:
        return []

    if (t_year, t_month) < (ref.year, ref.month):
        return []

    items: List[Dict[str, Any]] = []
    for raw in db.list_friend_loans(user_id=user_id):
        if not raw.get("enabled"):
            continue
        if raw.get("is_paid"):
            continue
        if (raw.get("owner") or "me") != owner:
            continue
        enriched = enrich_friend_loan(raw, ref)
        if enriched["amount_cents"] <= 0:
            continue
        if enriched["due_ym"] != norm_target:
            continue

        exact_date = enriched["due_date"]
        sort_date = exact_date or f"{norm_target}-{last_day:02d}"
        day_num = int(exact_date[-2:]) if len(exact_date) == 10 else last_day
        friend_name = str(raw.get("friend_name") or "朋友").strip()
        title = str(raw.get("title") or "").strip()
        display_name = f"还 {friend_name}" + (f" · {title}" if title else "")
        note_text = str(raw.get("note") or "").strip()
        subtitle = note_text or (f"预计 {exact_date[5:]} 归还" if exact_date else f"预计 {t_month} 月归还")

        items.append(
            {
                "subscription_id": -200000 - int(raw["id"]),
                "friend_loan_id": int(raw["id"]),
                "item_type": "friend_loan",
                "name": display_name,
                "amount_cents": int(enriched["amount_cents"]),
                "amount_yuan": enriched["amount_yuan"],
                "charge_date": sort_date,
                "exact_due_date": exact_date,
                "day": day_num,
                "days_left": int(enriched["days_until_due"]),
                "billing_cycle": "once",
                "category": raw.get("category") or "其他",
                "owner": raw.get("owner") or "me",
                "auto_renew": False,
                "renew_mode": "friend_loan",
                "plan_renew": True,
                "price_estimated": False,
                "price_source": "朋友借账待还",
                "is_due_soon": bool(enriched["is_due_soon"]),
                "note": subtitle,
            }
        )
    return items
