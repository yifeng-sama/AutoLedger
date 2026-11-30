from __future__ import annotations

import calendar
import datetime as dt
import time
from typing import Any, Dict, List, Optional, Tuple

from .db import Database
from .qq_bot import TZ_SHANGHAI


def _ym_str(y: int, m: int) -> str:
    return f"{y:04d}-{m:02d}"


def _prev_ym(y: int, m: int) -> Tuple[int, int]:
    return (y - 1, 12) if m == 1 else (y, m - 1)


def _next_ym(y: int, m: int) -> Tuple[int, int]:
    return (y + 1, 1) if m == 12 else (y, m + 1)


def _billing_date_in_month(y: int, m: int, billing_day: int) -> dt.date:
    clamped_day = max(1, min(int(billing_day or 1), calendar.monthrange(y, m)[1]))
    return dt.date(y, m, clamped_day)


def initial_deducted_ym(billing_day: int, today: Optional[dt.date] = None) -> str:
    """
    新建卡片或手动校准余额时计算「已扣费基准月」：
    - 若今天 >= 本月扣费日，说明用户填入的当前余额已经历过本月扣租，基准月设为本月；
    - 若今天 < 本月扣费日，说明本月尚未扣租，基准月设为上月，到本月扣费日时会自动扣减。
    """
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    this_bill = _billing_date_in_month(ref.year, ref.month, billing_day)
    if ref >= this_bill:
        return _ym_str(ref.year, ref.month)
    py, pm = _prev_ym(ref.year, ref.month)
    return _ym_str(py, pm)


def sync_phone_plan_deductions(
    db: Database,
    user_id: Optional[int] = None,
    today: Optional[dt.date] = None,
) -> int:
    """
    幂等执行按扣费日自动扣减月租：
    - 严格按 `last_deducted_ym` 逐月推进到今天所在扣费周期，绝不重复扣费；
    - 余额允许减为负数（直观体现已欠费金额）。
    """
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    plans = db.list_phone_plans(user_id=user_id)
    now_ms = int(time.time() * 1000)
    deducted_events = 0

    for plan in plans:
        if not plan.get("enabled"):
            continue
        fee = int(plan.get("monthly_fee_cents") or 0)
        bday = int(plan.get("billing_day") or 1)
        last_ym = (plan.get("last_deducted_ym") or "").strip()

        if not last_ym:
            # 兜底初始化基准月，避免历史异常记录误扣
            init_ym = initial_deducted_ym(bday, ref)
            with db.connection() as conn:
                conn.execute(
                    "UPDATE phone_plans SET last_deducted_ym = ?, updated_at = ? WHERE id = ?",
                    (init_ym, now_ms, plan["id"]),
                )
            continue

        try:
            ly, lm = [int(x) for x in last_ym.split("-")]
        except Exception:
            continue

        new_bal = int(plan.get("balance_cents") or 0)
        new_last_ym = last_ym
        cy, cm = _next_ym(ly, lm)
        steps = 0
        while steps < 36:
            bill_dt = _billing_date_in_month(cy, cm, bday)
            if bill_dt > ref:
                break
            new_bal -= fee
            new_last_ym = _ym_str(cy, cm)
            deducted_events += 1
            cy, cm = _next_ym(cy, cm)
            steps += 1

        if new_last_ym != last_ym:
            with db.connection() as conn:
                conn.execute(
                    "UPDATE phone_plans SET balance_cents = ?, last_deducted_ym = ?, updated_at = ? WHERE id = ?",
                    (new_bal, new_last_ym, now_ms, plan["id"]),
                )

    return deducted_events


def _next_unpaid_billing_date(plan: Dict[str, Any], ref_today: dt.date) -> dt.date:
    bday = int(plan.get("billing_day") or 1)
    last_ym = (plan.get("last_deducted_ym") or "").strip()
    cur_ym = _ym_str(ref_today.year, ref_today.month)
    this_bill = _billing_date_in_month(ref_today.year, ref_today.month, bday)
    if (not last_ym or last_ym < cur_ym) and this_bill >= ref_today:
        return this_bill
    ny, nm = _next_ym(ref_today.year, ref_today.month)
    return _billing_date_in_month(ny, nm, bday)


def enrich_phone_plan(plan: Dict[str, Any], today: Optional[dt.date] = None) -> Dict[str, Any]:
    """计算话费卡的下次扣租日、可撑期数、预计下次交费日期与低余额预警状态。"""
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    bal = int(plan.get("balance_cents") or 0)
    fee = int(plan.get("monthly_fee_cents") or 0)
    bday = int(plan.get("billing_day") or 1)
    threshold = max(0, int(plan.get("low_balance_threshold_cents") or 0))
    remind_days = int(plan.get("remind_days_before") or 5)
    enabled = bool(plan.get("enabled", True))

    next_bill = _next_unpaid_billing_date(plan, ref)
    bal_after_next = bal - fee
    is_overdue = bal < 0
    is_low_balance = (bal < fee) or (threshold > 0 and bal <= threshold)

    if fee <= 0:
        months_covered = 99
        next_recharge_dt = next_bill
    elif is_overdue:
        months_covered = 0
        next_recharge_dt = ref
    else:
        sim_bal = bal
        months_covered = 0
        probe = next_bill
        next_recharge_dt = next_bill
        for _ in range(120):
            if sim_bal < fee:
                next_recharge_dt = probe
                break
            sim_bal -= fee
            months_covered += 1
            ny, nm = _next_ym(probe.year, probe.month)
            probe = _billing_date_in_month(ny, nm, bday)
            if threshold > 0 and sim_bal <= threshold:
                next_recharge_dt = probe
                break
        else:
            next_recharge_dt = probe

    days_until_recharge = (next_recharge_dt - ref).days
    is_due_soon = enabled and (is_overdue or is_low_balance or (0 <= days_until_recharge <= remind_days))

    return {
        **plan,
        "next_billing_date": next_bill.strftime("%Y-%m-%d"),
        "months_covered": months_covered,
        "next_recharge_date": next_recharge_dt.strftime("%Y-%m-%d"),
        "days_until_recharge": days_until_recharge,
        "balance_after_next_bill_cents": bal_after_next,
        "balance_after_next_bill_yuan": round(bal_after_next / 100.0, 2),
        "is_overdue": is_overdue,
        "is_low_balance": is_low_balance,
        "is_due_soon": is_due_soon,
    }


def get_upcoming_phone_precharges_for_month(
    db: Database,
    ym_str: str,
    owner: str = "me",
    today: Optional[dt.date] = None,
    user_id: int = 1,
) -> List[Dict[str, Any]]:
    """
    当某张电话卡余额不足下期月租（或已低于低余额预警线）且预计交费日落在目标月份 ym_str 时，
    按「固定充值金额」自动生成预扣项目，与首页「本月待扣/预扣费」和 6 大类预算完全联动！
    """
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    try:
        t_year, t_month = [int(x) for x in ym_str.split("-")]
    except Exception:
        return []

    cur_ym_tuple = (ref.year, ref.month)
    target_ym_tuple = (t_year, t_month)
    if target_ym_tuple < cur_ym_tuple:
        return []

    sync_phone_plan_deductions(db, user_id=user_id, today=ref)
    items: List[Dict[str, Any]] = []

    for raw in db.list_phone_plans(user_id=user_id):
        if not raw.get("enabled"):
            continue
        if (raw.get("owner") or "me") != owner:
            continue
        recharge_cents = int(raw.get("recharge_amount_cents") or 0)
        fee = int(raw.get("monthly_fee_cents") or 0)
        if recharge_cents <= 0 or fee <= 0:
            continue

        enriched = enrich_phone_plan(raw, ref)
        bday = int(raw.get("billing_day") or 1)
        threshold = max(0, int(raw.get("low_balance_threshold_cents") or 0))
        bal = int(raw.get("balance_cents") or 0)

        matched_date: Optional[dt.date] = None

        # 情况 1：已欠费或当前余额已低于预警线，立刻计入本月预扣
        if target_ym_tuple == cur_ym_tuple and (enriched["is_overdue"] or (threshold > 0 and bal <= threshold)):
            matched_date = ref if enriched["is_overdue"] else min(
                dt.date.fromisoformat(enriched["next_recharge_date"]),
                _billing_date_in_month(t_year, t_month, calendar.monthrange(t_year, t_month)[1]),
            )
            if matched_date < ref:
                matched_date = ref
        else:
            # 情况 2：按扣费日向后推演余额，命中目标月份需要充值时加入预扣
            sim_bal = bal
            probe = _next_unpaid_billing_date(raw, ref)
            for _ in range(48):
                py, pm = probe.year, probe.month
                if (py, pm) > target_ym_tuple:
                    break
                needs_topup = (sim_bal < fee) or (threshold > 0 and sim_bal <= threshold)
                if needs_topup:
                    if (py, pm) == target_ym_tuple and (target_ym_tuple > cur_ym_tuple or probe >= ref):
                        matched_date = probe
                        break
                    sim_bal += recharge_cents
                sim_bal -= fee
                ny, nm = _next_ym(py, pm)
                probe = _billing_date_in_month(ny, nm, bday)

        if matched_date is not None:
            days_left = (matched_date - ref).days
            bal_yuan = round(bal / 100.0, 2)
            fee_yuan = round(fee / 100.0, 2)
            plan_desc = (raw.get("plan_description") or "").strip()
            note_text = f"余额 ¥{bal_yuan:.2f} · 月租 ¥{fee_yuan:.2f}" + (f" · {plan_desc}" if plan_desc else "")
            items.append(
                {
                    "subscription_id": -int(raw["id"]),
                    "phone_plan_id": int(raw["id"]),
                    "item_type": "phone_plan",
                    "name": f"话费充值 · {raw['name']}",
                    "amount_cents": recharge_cents,
                    "amount_yuan": round(recharge_cents / 100.0, 2),
                    "charge_date": matched_date.strftime("%Y-%m-%d"),
                    "day": matched_date.day,
                    "days_left": days_left,
                    "billing_cycle": "phone_recharge",
                    "category": raw.get("category") or "居家",
                    "owner": raw.get("owner") or "me",
                    "auto_renew": False,
                    "renew_mode": "phone_recharge",
                    "plan_renew": True,
                    "price_estimated": False,
                    "price_source": "固定充值金额",
                    "is_due_soon": bool(enriched["is_due_soon"]) or (0 <= days_left <= int(raw.get("remind_days_before") or 5)),
                    "note": note_text,
                }
            )

    return items
