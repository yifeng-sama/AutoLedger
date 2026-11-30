from __future__ import annotations

import calendar
import datetime as dt
import json
import time
from typing import Any, Dict, List, Optional

from .db import Database
from .qq_bot import TZ_SHANGHAI


def _repay_date_for_ym(ym: str, repay_day: int) -> Optional[dt.date]:
    try:
        parts = ym.strip().split("-")
        y, m = int(parts[0]), int(parts[1])
        if not (2000 <= y <= 2100 and 1 <= m <= 12):
            return None
        d = max(1, min(int(repay_day or 10), calendar.monthrange(y, m)[1]))
        return dt.date(y, m, d)
    except Exception:
        return None


def normalize_monthly_bills(raw_bills: Any, repay_day: int) -> List[Dict[str, Any]]:
    """规范化按月待还账单列表，按 YYYY-MM 升序去重，并附加具体还款日。"""
    if isinstance(raw_bills, str):
        try:
            raw_bills = json.loads(raw_bills)
        except Exception:
            raw_bills = []
    if not isinstance(raw_bills, list):
        return []

    by_ym: Dict[str, Dict[str, Any]] = {}
    for item in raw_bills:
        if not isinstance(item, dict):
            continue
        ym = str(item.get("ym") or "").strip()
        rdate = _repay_date_for_ym(ym, repay_day)
        if rdate is None:
            continue
        norm_ym = f"{rdate.year:04d}-{rdate.month:02d}"
        amt = max(0, int(item.get("amount_cents") or 0))
        paid = bool(item.get("paid", False)) or amt == 0
        note = str(item.get("note") or "").strip()[:80]
        by_ym[norm_ym] = {
            "ym": norm_ym,
            "amount_cents": amt,
            "amount_yuan": round(amt / 100.0, 2),
            "paid": paid,
            "repay_date": rdate.strftime("%Y-%m-%d"),
            "note": note,
        }

    return [by_ym[k] for k in sorted(by_ym.keys())]


def enrich_credit_bill(bill: Dict[str, Any], today: Optional[dt.date] = None) -> Dict[str, Any]:
    """计算信用账单（京东白条/抖音月付/花呗/信用卡）的待还总额、下期还款日、可用额度与临期状态。"""
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    repay_day = int(bill.get("repay_day") or 10)
    remind_days = int(bill.get("remind_days_before") or 5)
    enabled = bool(bill.get("enabled", True))
    credit_limit = max(0, int(bill.get("credit_limit_cents") or 0))
    stored_avail = max(0, int(bill.get("available_limit_cents") or 0))

    monthly = normalize_monthly_bills(bill.get("monthly_bills") or bill.get("monthly_bills_json"), repay_day)
    unpaid = [m for m in monthly if (not m["paid"]) and m["amount_cents"] > 0]

    total_outstanding = sum(m["amount_cents"] for m in unpaid)
    computed_avail = max(0, credit_limit - total_outstanding) if credit_limit > 0 else stored_avail

    if unpaid:
        nxt = unpaid[0]
        next_ym = nxt["ym"]
        next_date_str = nxt["repay_date"]
        next_amount = nxt["amount_cents"]
        next_dt = dt.date.fromisoformat(next_date_str)
        days_until = (next_dt - ref).days
        is_overdue = days_until < 0
        is_due_soon = enabled and (is_overdue or (0 <= days_until <= remind_days))
    else:
        next_ym = ""
        next_date_str = ""
        next_amount = 0
        days_until = 999
        is_overdue = False
        is_due_soon = False

    return {
        **bill,
        "monthly_bills": monthly,
        "credit_limit_cents": credit_limit,
        "credit_limit_yuan": round(credit_limit / 100.0, 2),
        "available_limit_cents": computed_avail,
        "available_limit_yuan": round(computed_avail / 100.0, 2),
        "total_outstanding_cents": total_outstanding,
        "total_outstanding_yuan": round(total_outstanding / 100.0, 2),
        "next_bill_ym": next_ym,
        "next_repay_date": next_date_str,
        "next_bill_amount_cents": next_amount,
        "next_bill_amount_yuan": round(next_amount / 100.0, 2),
        "days_until_repay": days_until,
        "unpaid_months_count": len(unpaid),
        "is_overdue": is_overdue,
        "is_due_soon": is_due_soon,
    }


def get_upcoming_credit_bill_precharges_for_month(
    db: Database,
    ym_str: str,
    owner: str = "me",
    today: Optional[dt.date] = None,
    user_id: int = 1,
) -> List[Dict[str, Any]]:
    """将指定月份有未还待还金额的信用账单（京东白条/抖音月付等）自动计入月账单待扣预付款。"""
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    try:
        t_year, t_month = [int(x) for x in ym_str.split("-")]
        norm_target = f"{t_year:04d}-{t_month:02d}"
    except Exception:
        return []

    if (t_year, t_month) < (ref.year, ref.month):
        return []

    items: List[Dict[str, Any]] = []
    for raw in db.list_credit_bills(user_id=user_id):
        if not raw.get("enabled"):
            continue
        if (raw.get("owner") or "me") != owner:
            continue
        enriched = enrich_credit_bill(raw, ref)
        for m in enriched["monthly_bills"]:
            if m["ym"] != norm_target or m["paid"] or m["amount_cents"] <= 0:
                continue
            rdate = dt.date.fromisoformat(m["repay_date"])
            days_left = (rdate - ref).days
            repay_note = (
                f"{raw['repay_account']}自动扣款"
                if raw.get("auto_repay") and raw.get("repay_account")
                else ("自动扣款" if raw.get("auto_repay") else f"每月{raw['repay_day']}日还款")
            )
            items.append(
                {
                    "subscription_id": -100000 - int(raw["id"]),
                    "credit_bill_id": int(raw["id"]),
                    "item_type": "credit_bill",
                    "name": f"{raw['name']} ({t_month}月账单)",
                    "amount_cents": int(m["amount_cents"]),
                    "amount_yuan": round(int(m["amount_cents"]) / 100.0, 2),
                    "charge_date": m["repay_date"],
                    "day": rdate.day,
                    "days_left": days_left,
                    "billing_cycle": "credit_bill",
                    "category": raw.get("category") or "购物",
                    "owner": raw.get("owner") or "me",
                    "auto_renew": bool(raw.get("auto_repay")),
                    "renew_mode": "credit_bill",
                    "plan_renew": True,
                    "price_estimated": False,
                    "price_source": "信用账单待还",
                    "is_due_soon": days_left <= int(raw.get("remind_days_before") or 5),
                    "note": m.get("note") or repay_note,
                }
            )
    return items


def seed_default_credit_bills_if_needed(db: Database, user_id: int = 1) -> int:
    """保留兼容占位钩子：开源版本不再内置任何个人真实信用账单数据，由用户在 App 内按需添加。"""
    _ = (db, user_id)
    return 0
