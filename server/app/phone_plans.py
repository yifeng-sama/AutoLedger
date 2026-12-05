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


def _cum_month_fee(fee_cents: int, days_in_month: int, day: int) -> int:
    """截至本月第 day 天（含）累计应扣固定月租（分），day == days_in_month 时严格等于 fee_cents，零分角漂移。"""
    if fee_cents <= 0 or day <= 0 or days_in_month <= 0:
        return 0
    d = min(day, days_in_month)
    return (fee_cents * d + days_in_month // 2) // days_in_month


def _daily_fee_on_date(fee_cents: int, target_date: dt.date) -> int:
    """计算固定月租按当月实际天数均摊到 target_date 当天应扣的金额（分）。"""
    dim = calendar.monthrange(target_date.year, target_date.month)[1]
    return _cum_month_fee(fee_cents, dim, target_date.day) - _cum_month_fee(fee_cents, dim, target_date.day - 1)


def _remaining_month_fee_after_date(fee_cents: int, ref_date: dt.date) -> int:
    """计算当月 ref_date 之后（不含当天）还需按天扣减的剩余月租（分）。"""
    if fee_cents <= 0:
        return 0
    dim = calendar.monthrange(ref_date.year, ref_date.month)[1]
    return max(0, fee_cents - _cum_month_fee(fee_cents, dim, ref_date.day))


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
    幂等执行话费自动扣减月租：
    - monthly 模式：严格按 `last_deducted_ym` 在每月扣费日一次性扣减整月月租；
    - daily 模式（如中国电信）：严格按 `last_deducted_date` 逐日扣减当月均摊月租，整月累计严格等于固定月租；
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
        deduct_mode = (plan.get("deduct_mode") or "monthly").strip().lower()

        if deduct_mode == "daily":
            last_date_str = (plan.get("last_deducted_date") or "").strip()
            if not last_date_str:
                init_date = ref.strftime("%Y-%m-%d")
                with db.connection() as conn:
                    conn.execute(
                        "UPDATE phone_plans SET last_deducted_date = ?, last_deducted_ym = ?, updated_at = ? WHERE id = ?",
                        (init_date, _ym_str(ref.year, ref.month), now_ms, plan["id"]),
                    )
                continue
            try:
                last_dt = dt.date.fromisoformat(last_date_str)
            except Exception:
                continue
            if last_dt >= ref:
                continue

            new_bal = int(plan.get("balance_cents") or 0)
            probe = last_dt
            steps = 0
            while probe < ref and steps < 366:
                probe += dt.timedelta(days=1)
                new_bal -= _daily_fee_on_date(fee, probe)
                deducted_events += 1
                steps += 1

            with db.connection() as conn:
                conn.execute(
                    "UPDATE phone_plans SET balance_cents = ?, last_deducted_date = ?, last_deducted_ym = ?, updated_at = ? WHERE id = ?",
                    (new_bal, probe.strftime("%Y-%m-%d"), _ym_str(probe.year, probe.month), now_ms, plan["id"]),
                )
            continue

        # 默认 monthly 模式：按扣费日逐月一次性扣减
        bday = int(plan.get("billing_day") or 1)
        last_ym = (plan.get("last_deducted_ym") or "").strip()

        if not last_ym:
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
    """计算话费卡的扣费模式、日均扣费、下次扣租/预计交费日期、可撑期数/天数与低余额预警状态。"""
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    bal = int(plan.get("balance_cents") or 0)
    fee = int(plan.get("monthly_fee_cents") or 0)
    bday = int(plan.get("billing_day") or 1)
    deduct_mode = (plan.get("deduct_mode") or "monthly").strip().lower()
    if deduct_mode not in ("monthly", "daily"):
        deduct_mode = "monthly"
    threshold = max(0, int(plan.get("low_balance_threshold_cents") or 0))
    remind_days = int(plan.get("remind_days_before") or 5)
    enabled = bool(plan.get("enabled", True))
    daily_fee_cents = _daily_fee_on_date(fee, ref) if (deduct_mode == "daily" and fee > 0) else 0

    is_overdue = bal < 0

    if deduct_mode == "daily":
        next_bill = ref + dt.timedelta(days=1)
        bal_after_next = bal - _remaining_month_fee_after_date(fee, ref)
        if fee <= 0:
            months_covered = 99
            days_covered = 999
            next_recharge_dt = ref + dt.timedelta(days=365)
        elif is_overdue or (threshold > 0 and bal <= threshold):
            months_covered = 0
            days_covered = 0
            next_recharge_dt = ref
        else:
            sim_bal = bal
            probe = ref
            days_covered = 0
            for _ in range(1800):
                nxt = probe + dt.timedelta(days=1)
                day_cost = _daily_fee_on_date(fee, nxt)
                if sim_bal - day_cost < 0 or (threshold > 0 and sim_bal - day_cost <= threshold):
                    next_recharge_dt = nxt
                    break
                sim_bal -= day_cost
                probe = nxt
                days_covered += 1
            else:
                next_recharge_dt = probe
            months_covered = max(0, days_covered // 30)

        days_until_recharge = (next_recharge_dt - ref).days
        is_low_balance = is_overdue or (threshold > 0 and bal <= threshold) or (days_until_recharge <= remind_days)
        is_due_soon = enabled and is_low_balance
    else:
        next_bill = _next_unpaid_billing_date(plan, ref)
        bal_after_next = bal - fee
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
        days_covered = max(0, days_until_recharge)
        is_due_soon = enabled and (is_overdue or is_low_balance or (0 <= days_until_recharge <= remind_days))

    return {
        **plan,
        "deduct_mode": deduct_mode,
        "daily_fee_cents": daily_fee_cents,
        "days_covered": days_covered,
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
    当某张电话卡预计交费日落在目标月份 ym_str 时，
    按「固定充值金额」自动生成预扣项目，与首页「本月待扣/预扣费」和 6 大类预算完全联动！
    - monthly 模式按扣费日向后推演；
    - daily 模式按当月每日均摊扣费逐天精准推演。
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
        deduct_mode = enriched["deduct_mode"]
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
        elif deduct_mode == "daily":
            # 情况 2A：按天均摊扣费，逐天向后推演直至覆盖目标月份
            sim_bal = bal
            probe = ref
            target_end = dt.date(t_year, t_month, calendar.monthrange(t_year, t_month)[1])
            for _ in range(1100):
                probe += dt.timedelta(days=1)
                if probe > target_end:
                    break
                day_cost = _daily_fee_on_date(fee, probe)
                if sim_bal - day_cost < 0 or (threshold > 0 and sim_bal - day_cost <= threshold):
                    if (probe.year, probe.month) == target_ym_tuple:
                        matched_date = probe
                        break
                    sim_bal += recharge_cents
                sim_bal -= day_cost
        else:
            # 情况 2B：按月扣费日向后推演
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
            mode_tag = f"日扣约¥{enriched['daily_fee_cents']/100.0:.2f}/天" if deduct_mode == "daily" else f"月租 ¥{fee_yuan:.2f}"
            note_text = f"余额 ¥{bal_yuan:.2f} · {mode_tag}" + (f" · {plan_desc}" if plan_desc else "")
            raw_name = (raw.get("name") or "").strip()
            display_name = raw_name if ("话费" in raw_name or "充值" in raw_name) else f"话费充值 · {raw_name}"
            items.append(
                {
                    "subscription_id": -int(raw["id"]),
                    "phone_plan_id": int(raw["id"]),
                    "item_type": "phone_plan",
                    "name": display_name,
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


# ---------------------------------------------------------------------------
# 手机话费充值账单自动识别 + 优惠实付 → 整数面额推断（如 49.89 -> 50.00）
# ---------------------------------------------------------------------------

STANDARD_PHONE_FACE_CENTS: Tuple[int, ...] = (
    1000, 2000, 3000, 5000, 10000, 20000, 30000, 50000
)

PHONE_RECHARGE_SIGNAL_WORDS: Tuple[str, ...] = (
    "话费", "手机充值", "充话费", "交话费", "话费充值", "话费缴纳",
    "通信费", "通讯费", "电信充值", "移动充值", "联通充值", "广电充值",
    "手机交费", "翼支付话费", "天翼话费",
)

CARRIER_FAMILY_KEYWORDS: List[Tuple[str, Tuple[str, ...]]] = [
    ("telecom", ("电信", "chinatelecom", "天翼", "189", "翼支付")),
    ("mobile", ("移动", "chinamobile", "10086", "和包")),
    ("unicom", ("联通", "chinaunicom", "10010", "沃钱包")),
    ("broadnet", ("广电", "10099")),
]


def infer_phone_recharge_face_cents(
    paid_cents: int,
    configured_recharge_cents: int = 0,
) -> int:
    """
    话费充值实际付款常带优惠（如充 ¥50 实付 ¥49.89 / ¥49.50 / ¥48.80），
    但运营商入账余额始终为整数面额（¥10/¥20/¥30/¥50/¥100/¥200/¥300/¥500 或卡片固定面额）。
    """
    if paid_cents <= 0:
        return configured_recharge_cents if configured_recharge_cents > 0 else 0

    candidates = set(STANDARD_PHONE_FACE_CENTS)
    if configured_recharge_cents > 0 and configured_recharge_cents % 100 == 0:
        candidates.add(int(configured_recharge_cents))

    if paid_cents in candidates:
        return paid_cents

    # 寻找最接近且 >= paid_cents 的标准整数面额（允许常规 8.5 折以内优惠或 ≤ ¥5 满减）
    for face in sorted(candidates):
        if face < paid_cents:
            continue
        diff = face - paid_cents
        max_discount = max(500, int(face * 0.15))
        if 0 < diff <= max_discount:
            return face

    # 非标准档位且带角分优惠（如 79.80 -> 80.00），向上取整到整元
    if paid_cents % 100 != 0:
        return ((paid_cents + 99) // 100) * 100
    return paid_cents


def _detect_carrier_families(text: str) -> set[str]:
    lower = (text or "").lower()
    found: set[str] = set()
    for fam, kws in CARRIER_FAMILY_KEYWORDS:
        if any(k in lower for k in kws):
            found.add(fam)
    return found


def score_transaction_for_phone_plan(
    plan: Dict[str, Any],
    tx: Dict[str, Any],
    enabled_plans_count: int = 1,
) -> Tuple[int, bool, int, List[str]]:
    """
    评估一笔支出交易与某张电话卡的话费充值匹配度，返回 (score, auto_ok, inferred_face_cents, reasons)。
    - 自动将优惠实付（如 49.89）换算为整数到账面额（50.00）；
    - 严防不同运营商交叉误配（账单明确写移动时绝不匹配电信卡）。
    """
    if tx.get("is_deleted") or tx.get("direction") != "expense" or tx.get("tx_kind", "normal") != "normal":
        return 0, False, 0, []
    if (tx.get("device_name") or "") == "phone_plan":
        return 0, False, 0, []
    tx_cents = int(tx.get("amount_cents") or 0)
    if tx_cents < 500 or tx_cents > 100000:
        return 0, False, 0, []
    if (plan.get("owner") or "me") != (tx.get("owner") or "me"):
        return 0, False, 0, []

    haystack = f"{tx.get('merchant', '')} {tx.get('purpose', '')} {tx.get('raw_text', '')}".lower()
    if not haystack.strip():
        return 0, False, 0, []

    plan_text = f"{plan.get('carrier', '')} {plan.get('name', '')}"
    plan_fams = _detect_carrier_families(plan_text)
    tx_fams = _detect_carrier_families(haystack)

    # 运营商明确冲突时立刻排除（例如账单是联通，卡片是电信）
    if plan_fams and tx_fams and plan_fams.isdisjoint(tx_fams):
        return 0, False, 0, []

    has_phone_signal = any(w in haystack for w in PHONE_RECHARGE_SIGNAL_WORDS)
    has_recharge_word = ("充值" in haystack) or ("交费" in haystack) or ("缴费" in haystack)
    carrier_matched = bool(plan_fams and tx_fams and not plan_fams.isdisjoint(tx_fams))

    tail = (plan.get("phone_tail") or "").strip()
    tail_matched = len(tail) == 4 and tail.isdigit() and (tail in haystack)

    # 排除明显属于宽带/随身WiFi而非手机话费的账单
    if ("宽带" in haystack or "随身wifi" in haystack or "中兴" in haystack) and not has_phone_signal and not tail_matched:
        return 0, False, 0, []

    cfg_recharge = int(plan.get("recharge_amount_cents") or 0)
    inferred_face = infer_phone_recharge_face_cents(tx_cents, cfg_recharge)
    face_exact_cfg = cfg_recharge > 0 and inferred_face == cfg_recharge
    is_promo_face = inferred_face != tx_cents

    score = 0
    reasons: List[str] = []

    if tail_matched:
        score += 65
        reasons.append(f"尾号 {tail} 匹配")
    if carrier_matched:
        score += 45
        reasons.append("运营商匹配")
    if has_phone_signal:
        score += 38
        reasons.append("话费充值账单")
    elif carrier_matched and has_recharge_word:
        score += 26
        reasons.append("运营商充值")

    if score <= 0:
        return 0, False, 0, []

    if face_exact_cfg:
        score += 24
        if is_promo_face:
            reasons.append(f"优惠实付→面额¥{inferred_face // 100}")
        else:
            reasons.append(f"面额匹配¥{inferred_face // 100}")
    elif is_promo_face:
        score += 10
        reasons.append(f"推算面额¥{inferred_face // 100}")

    auto_ok = False
    if tail_matched and (has_phone_signal or has_recharge_word or carrier_matched):
        auto_ok = True
    elif carrier_matched and (has_phone_signal or (has_recharge_word and (face_exact_cfg or inferred_face in STANDARD_PHONE_FACE_CENTS))):
        auto_ok = True
    elif has_phone_signal and enabled_plans_count == 1:
        auto_ok = True
    elif has_phone_signal and face_exact_cfg and not tx_fams:
        auto_ok = True

    return score, auto_ok, inferred_face, reasons


def match_and_auto_recharge_phone_plan_on_payment(
    db: Database,
    tx: Dict[str, Any],
) -> Optional[Dict[str, Any]]:
    """
    真实话费账单入账后自动匹配对应电话卡并按整数面额累加话费余额（支持 49.89 -> 50.00 等优惠实付）：
    - 自动使用 last_recharged_tx_id 与 2 分钟冷却窗口防跨端合并重复入账。
    """
    if tx.get("is_deleted") or tx.get("direction") != "expense" or tx.get("tx_kind", "normal") != "normal":
        return None
    if (tx.get("device_name") or "") == "phone_plan":
        return None
    tx_uid = int(tx.get("user_id") or 1)
    tx_id = int(tx.get("id") or 0)
    tx_ts = int(tx.get("occurred_at") or int(time.time() * 1000))
    tx_date = dt.datetime.fromtimestamp(tx_ts / 1000.0, tz=TZ_SHANGHAI).date()
    tx_owner = tx.get("owner") or "me"

    sync_phone_plan_deductions(db, user_id=tx_uid, today=tx_date)
    owner_plans = [
        p for p in db.list_phone_plans(user_id=tx_uid)
        if p.get("enabled") and (p.get("owner") or "me") == tx_owner
    ]
    if not owner_plans:
        return None

    best_plan: Optional[Dict[str, Any]] = None
    best_score = 0
    best_face = 0

    for plan in owner_plans:
        if tx_id > 0 and int(plan.get("last_recharged_tx_id") or 0) == tx_id:
            return None
        last_rec_at = int(plan.get("last_recharged_at") or 0)
        if last_rec_at > 0 and abs(tx_ts - last_rec_at) < 120 * 1000:
            continue
        score, auto_ok, face_cents, _ = score_transaction_for_phone_plan(
            plan, tx, enabled_plans_count=len(owner_plans)
        )
        if auto_ok and score > best_score and face_cents > 0:
            best_score = score
            best_plan = plan
            best_face = face_cents

    if best_plan is None or best_face <= 0:
        return None

    now_ms = int(time.time() * 1000)
    old_bal = int(best_plan.get("balance_cents") or 0)
    new_bal = old_bal + best_face
    with db.connection() as conn:
        conn.execute(
            """
            UPDATE phone_plans
            SET balance_cents = ?,
                last_recharged_at = ?,
                last_recharged_tx_id = ?,
                updated_at = ?
            WHERE id = ? AND user_id = ?
            """,
            (new_bal, tx_ts, tx_id, now_ms, best_plan["id"], tx_uid),
        )

    updated = db.find_phone_plan(best_plan["id"], user_id=tx_uid)
    enriched = enrich_phone_plan(updated, tx_date) if updated else None
    paid_cents = int(tx.get("amount_cents") or 0)
    return {
        "phone_plan_id": int(best_plan["id"]),
        "name": (best_plan.get("name") or "").strip(),
        "paid_cents": paid_cents,
        "paid_yuan": round(paid_cents / 100.0, 2),
        "credited_cents": best_face,
        "credited_yuan": round(best_face / 100.0, 2),
        "new_balance_cents": new_bal,
        "new_balance_yuan": round(new_bal / 100.0, 2),
        "next_recharge_date": enriched["next_recharge_date"] if enriched else "",
    }


def find_recent_candidate_bills_for_phone_plan(
    db: Database,
    plan: Dict[str, Any],
    user_id: int,
    days_back: int = 35,
    limit: int = 5,
) -> List[Dict[str, Any]]:
    """查找近 N 天内疑似话费充值账单，并自动推断整数到账面额（如 49.89 -> 50.00）供手动一键关联。"""
    now_ms = int(time.time() * 1000)
    start_ms = now_ms - days_back * 86400 * 1000
    owner = plan.get("owner") or "me"
    owner_plans = [
        p for p in db.list_phone_plans(user_id=user_id)
        if p.get("enabled") and (p.get("owner") or "me") == owner
    ]
    with db.connection() as conn:
        rows = conn.execute(
            """
            SELECT * FROM transactions
            WHERE user_id = ? AND is_deleted = 0 AND confirm_status = 'confirmed' AND direction = 'expense'
              AND tx_kind = 'normal' AND owner = ? AND occurred_at >= ?
            ORDER BY occurred_at DESC
            LIMIT 250
            """,
            (user_id, owner, start_ms),
        ).fetchall()

    last_linked_tx_id = int(plan.get("last_recharged_tx_id") or 0)
    scored: List[Tuple[int, int, Dict[str, Any]]] = []
    for r in rows:
        tx = dict(r)
        if last_linked_tx_id > 0 and int(tx["id"]) == last_linked_tx_id:
            continue
        score, auto_ok, face_cents, reasons = score_transaction_for_phone_plan(
            plan, tx, enabled_plans_count=max(1, len(owner_plans))
        )
        if score <= 0 or face_cents <= 0:
            continue
        tx_ts = int(tx.get("occurred_at") or now_ms)
        tx_date = dt.datetime.fromtimestamp(tx_ts / 1000.0, tz=TZ_SHANGHAI).date()
        scored.append(
            (
                score,
                tx_ts,
                {
                    "id": int(tx["id"]),
                    "merchant": tx.get("merchant") or "",
                    "purpose": tx.get("purpose") or "",
                    "paid_amount_cents": int(tx.get("amount_cents") or 0),
                    "inferred_face_cents": face_cents,
                    "occurred_at": tx_ts,
                    "date_str": tx_date.strftime("%Y-%m-%d"),
                    "score": score,
                    "strong_match": auto_ok,
                    "match_reason": " · ".join(reasons[:2]) if reasons else "近期话费账单",
                },
            )
        )

    scored.sort(key=lambda item: (item[0], item[1]), reverse=True)
    return [item[2] for item in scored[:limit]]
