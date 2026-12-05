from __future__ import annotations

import calendar
import datetime as dt
import time
from typing import Any, Dict, List, Optional, Tuple

from .db import Database
from .qq_bot import TZ_SHANGHAI
from .subscriptions import get_upcoming_precharges_for_month

# 6 个直观大类定义（固定顺序，两端统一）
BUDGET_GROUPS: List[Dict[str, Any]] = [
    {
        "key": "food",
        "label": "餐饮饮食",
        "short_label": "餐饮",
        "default_category": "餐饮",
        "categories": ["餐饮"],
    },
    {
        "key": "transport",
        "label": "交通出行",
        "short_label": "交通",
        "default_category": "交通",
        "categories": ["交通", "旅行"],
    },
    {
        "key": "shopping",
        "label": "购物日用",
        "short_label": "购物",
        "default_category": "购物",
        "categories": ["购物", "日用"],
    },
    {
        "key": "entertainment",
        "label": "娱乐数码",
        "short_label": "娱乐",
        "default_category": "娱乐",
        "categories": ["娱乐", "数码"],
    },
    {
        "key": "living",
        "label": "居家学习",
        "short_label": "居家",
        "default_category": "居家",
        "categories": ["居家", "学习"],
    },
    {
        "key": "other",
        "label": "医疗人情其他",
        "short_label": "其他",
        "default_category": "其他",
        "categories": ["医疗", "人情", "理财", "其他"],
    },
]

GROUP_BY_KEY: Dict[str, Dict[str, Any]] = {g["key"]: g for g in BUDGET_GROUPS}


def category_to_budget_group(category: str) -> str:
    cat = (category or "").strip()
    for g in BUDGET_GROUPS:
        if cat in g["categories"]:
            return g["key"]
    return "other"


def default_category_for_group(group_key: str) -> str:
    g = GROUP_BY_KEY.get(group_key)
    return g["default_category"] if g else "其他"


def shift_ym(ym_str: str, delta_months: int) -> str:
    y, m = [int(x) for x in ym_str.split("-")]
    total = y * 12 + (m - 1) + delta_months
    ny, nm = divmod(total, 12)
    return f"{ny:04d}-{nm + 1:02d}"


def ym_bounds_ms(ym_str: str) -> Tuple[int, int]:
    y, m = [int(x) for x in ym_str.split("-")]
    start = dt.datetime(y, m, 1, 0, 0, 0, tzinfo=TZ_SHANGHAI)
    if m == 12:
        end = dt.datetime(y + 1, 1, 1, 0, 0, 0, tzinfo=TZ_SHANGHAI)
    else:
        end = dt.datetime(y, m + 1, 1, 0, 0, 0, tzinfo=TZ_SHANGHAI)
    return int(start.timestamp() * 1000), int(end.timestamp() * 1000)


def _effective_expense_cents(tx: Dict[str, Any]) -> int:
    if tx.get("tx_kind", "normal") != "normal" or tx.get("direction") != "expense":
        return 0
    amt = int(tx["amount_cents"])
    if tx.get("reimburse_status") == "settled":
        reimb = int(tx.get("reimburse_amount_cents") or amt)
        return max(0, amt - reimb)
    return amt


def _round_clean_budget_cents(raw_cents: int) -> int:
    """将建议预算规整为自然好记的整数（如 ¥150、¥300、¥850）。"""
    if raw_cents <= 0:
        return 0
    yuan = raw_cents / 100.0
    if yuan < 100:
        step = 10
    elif yuan < 500:
        step = 20
    else:
        step = 50
    rounded_yuan = int(((yuan + step - 0.01) // step) * step)
    return max(step * 100, rounded_yuan * 100)


def rollover_overdue_planned_expenses(
    db: Database,
    today: Optional[dt.date] = None,
    user_id: Optional[int] = None,
) -> int:
    """
    核心跨月顺延备忘逻辑：
    若某笔手动预付款开启了 auto_rollover 且到了新月份仍为 pending（上月末尚未购买），
    自动将其 target_ym 转移到当前账单月份，并记录 rollover_count + 1，防止遗忘且继续作为预付款扣减当月可用预算。
    """
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    cur_ym = ref.strftime("%Y-%m")
    now_ms = int(time.time() * 1000)
    rolled = 0
    with db.connection() as conn:
        if user_id is not None:
            rows = conn.execute(
                """
                SELECT id, target_ym, rollover_count
                FROM planned_expenses
                WHERE user_id = ? AND status = 'pending' AND auto_rollover = 1 AND target_ym < ?
                """,
                (user_id, cur_ym),
            ).fetchall()
        else:
            rows = conn.execute(
                """
                SELECT id, target_ym, rollover_count
                FROM planned_expenses
                WHERE status = 'pending' AND auto_rollover = 1 AND target_ym < ?
                """,
                (cur_ym,),
            ).fetchall()
        for r in rows:
            conn.execute(
                """
                UPDATE planned_expenses
                SET target_ym = ?,
                    rollover_count = ?,
                    updated_at = ?
                WHERE id = ?
                """,
                (cur_ym, int(r["rollover_count"] or 0) + 1, now_ms, int(r["id"])),
            )
            rolled += 1
    return rolled


def get_planned_expenses_for_month(
    db: Database,
    ym_str: str,
    owner: str = "me",
    include_settled: bool = False,
    today: Optional[dt.date] = None,
    user_id: int = 1,
) -> List[Dict[str, Any]]:
    rollover_overdue_planned_expenses(db, today=today, user_id=user_id)
    all_items = db.list_planned_expenses(owner=owner, target_ym=ym_str, user_id=user_id)
    out: List[Dict[str, Any]] = []
    for item in all_items:
        if not include_settled and item["status"] != "pending":
            continue
        g = GROUP_BY_KEY.get(item["group_key"], GROUP_BY_KEY["other"])
        out.append(
            {
                **item,
                "group_label": g["label"],
                "group_short_label": g["short_label"],
            }
        )
    return out


def _sum_expenses_by_group(
    db: Database,
    ym_str: str,
    owner: str,
    user_id: int = 1,
) -> Tuple[Dict[str, int], Dict[str, int]]:
    start_ms, end_ms = ym_bounds_ms(ym_str)
    totals: Dict[str, int] = {g["key"]: 0 for g in BUDGET_GROUPS}
    counts: Dict[str, int] = {g["key"]: 0 for g in BUDGET_GROUPS}
    with db.connection() as conn:
        rows = conn.execute(
            """
            SELECT * FROM transactions
            WHERE is_deleted = 0 AND confirm_status = 'confirmed' AND user_id = ? AND owner = ? AND tx_kind = 'normal'
              AND direction = 'expense' AND occurred_at >= ? AND occurred_at < ?
            """,
            (user_id, owner, start_ms, end_ms),
        ).fetchall()
    for r in rows:
        tx = db.row_to_tx(r)
        eff = _effective_expense_cents(tx)
        if eff <= 0:
            continue
        gk = category_to_budget_group(tx.get("category") or "其他")
        totals[gk] = totals.get(gk, 0) + eff
        counts[gk] = counts.get(gk, 0) + 1
    return totals, counts


def compute_budget_plan(
    db: Database,
    ym_str: str,
    owner: str = "me",
    today: Optional[dt.date] = None,
    user_id: int = 1,
) -> Dict[str, Any]:
    """
    基于上月花费习惯 + 本/下月固定账单 + 计划续费会员 + 手动近期预付款，
    生成 6 大类月度预算规划与执行进度（按 user_id 严格隔离）。
    """
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    rollover_overdue_planned_expenses(db, today=ref, user_id=user_id)

    prev_ym = shift_ym(ym_str, -1)
    prev2_ym = shift_ym(ym_str, -2)

    cur_spent, cur_cnt = _sum_expenses_by_group(db, ym_str, owner, user_id=user_id)
    prev_spent, prev_cnt = _sum_expenses_by_group(db, prev_ym, owner, user_id=user_id)
    prev2_spent, _ = _sum_expenses_by_group(db, prev2_ym, owner, user_id=user_id)

    # 固定账单按大类汇总
    rec_by_group: Dict[str, int] = {g["key"]: 0 for g in BUDGET_GROUPS}
    for rule in db.list_recurring_rules(user_id=user_id):
        if not rule["enabled"] or rule["direction"] != "expense" or (rule.get("owner") or "me") != owner:
            continue
        gk = category_to_budget_group(rule.get("category") or "居家")
        rec_by_group[gk] += int(rule["amount_cents"])

    # 目标月份的计划会员预扣 + 手动近期预付款按大类汇总
    sub_precharges = get_upcoming_precharges_for_month(db, ym_str, owner=owner, today=ref, user_id=user_id)
    sub_pre_by_group: Dict[str, int] = {g["key"]: 0 for g in BUDGET_GROUPS}
    for sp in sub_precharges:
        gk = category_to_budget_group(sp.get("category") or "娱乐")
        sub_pre_by_group[gk] += int(sp["amount_cents"])

    planned_list = get_planned_expenses_for_month(
        db, ym_str, owner=owner, include_settled=False, today=ref, user_id=user_id
    )
    planned_by_group: Dict[str, int] = {g["key"]: 0 for g in BUDGET_GROUPS}
    for pe in planned_list:
        gk = pe.get("group_key") or category_to_budget_group(pe.get("category") or "其他")
        planned_by_group[gk] = planned_by_group.get(gk, 0) + int(pe["amount_cents"])

    saved_map = db.get_category_budgets_map(ym_str, owner, user_id=user_id)
    has_saved_plan = any(v > 0 for v in saved_map.values())

    groups_out: List[Dict[str, Any]] = []
    for g in BUDGET_GROUPS:
        gk = g["key"]
        p_spent = prev_spent.get(gk, 0)
        p_cnt = prev_cnt.get(gk, 0)
        c_spent = cur_spent.get(gk, 0)
        c_cnt = cur_cnt.get(gk, 0)
        sub_c = sub_pre_by_group.get(gk, 0)
        plan_c = planned_by_group.get(gk, 0)
        rec_c = rec_by_group.get(gk, 0)
        committed_c = sub_c + plan_c + rec_c

        # 习惯基线：优先上月实花，若上月为 0 则看前两个月，再叠加目标月明确新增的预付款/固定账单
        habit_base = p_spent if p_spent > 0 else prev2_spent.get(gk, 0)
        # 温和留 5% 弹性余量，同时绝不低于已知待扣预付款 + 固定账单
        raw_suggest = max(int(habit_base * 1.05), committed_c)
        if habit_base > 0 and plan_c > 0:
            # 近期额外计划买的大件（如冬衣/体检），在日常习惯之上适当叠加
            raw_suggest = max(raw_suggest, habit_base + plan_c)
        suggested_c = _round_clean_budget_cents(raw_suggest) if raw_suggest > 0 else 0

        planned_budget_c = int(saved_map.get(gk, 0))
        precharge_total_c = sub_c + plan_c
        projected_c = c_spent + precharge_total_c
        remaining_c = (planned_budget_c - projected_c) if planned_budget_c > 0 else 0
        ratio = round(projected_c / planned_budget_c, 4) if planned_budget_c > 0 else 0.0

        hint_parts: List[str] = []
        if p_spent > 0:
            hint_parts.append(f"上月 ¥{p_spent / 100.0:.0f}({p_cnt}笔)")
        elif prev2_spent.get(gk, 0) > 0:
            hint_parts.append(f"近两月参考 ¥{prev2_spent[gk] / 100.0:.0f}")
        else:
            hint_parts.append("上月暂无花销")
        if plan_c > 0:
            hint_parts.append(f"预付 ¥{plan_c / 100.0:.0f}")
        if sub_c > 0:
            hint_parts.append(f"会员 ¥{sub_c / 100.0:.0f}")
        if rec_c > 0:
            hint_parts.append(f"固定 ¥{rec_c / 100.0:.0f}")

        groups_out.append(
            {
                "group_key": gk,
                "label": g["label"],
                "short_label": g["short_label"],
                "categories": g["categories"],
                "prev_spent_cents": p_spent,
                "prev_spent_yuan": round(p_spent / 100.0, 2),
                "prev_count": p_cnt,
                "current_spent_cents": c_spent,
                "current_spent_yuan": round(c_spent / 100.0, 2),
                "current_count": c_cnt,
                "subscription_precharge_cents": sub_c,
                "planned_expense_cents": plan_c,
                "precharge_cents": precharge_total_c,
                "recurring_cents": rec_c,
                "projected_cents": projected_c,
                "suggested_budget_cents": suggested_c,
                "suggested_budget_yuan": round(suggested_c / 100.0, 2),
                "planned_budget_cents": planned_budget_c,
                "planned_budget_yuan": round(planned_budget_c / 100.0, 2),
                "remaining_cents": remaining_c,
                "remaining_yuan": round(remaining_c / 100.0, 2),
                "ratio": ratio,
                "is_over": planned_budget_c > 0 and projected_c > planned_budget_c,
                "habit_hint": " · ".join(hint_parts),
            }
        )

    total_planned = sum(x["planned_budget_cents"] for x in groups_out)
    total_suggested = sum(x["suggested_budget_cents"] for x in groups_out)
    total_prev = sum(x["prev_spent_cents"] for x in groups_out)
    total_cur = sum(x["current_spent_cents"] for x in groups_out)
    total_pre = sum(x["precharge_cents"] for x in groups_out)

    return {
        "ym": ym_str,
        "prev_ym": prev_ym,
        "owner": owner,
        "has_saved_plan": has_saved_plan,
        "total_planned_cents": total_planned,
        "total_planned_yuan": round(total_planned / 100.0, 2),
        "total_suggested_cents": total_suggested,
        "total_suggested_yuan": round(total_suggested / 100.0, 2),
        "total_prev_spent_cents": total_prev,
        "total_prev_spent_yuan": round(total_prev / 100.0, 2),
        "total_current_spent_cents": total_cur,
        "total_current_spent_yuan": round(total_cur / 100.0, 2),
        "total_precharge_cents": total_pre,
        "total_precharge_yuan": round(total_pre / 100.0, 2),
        "total_projected_cents": total_cur + total_pre,
        "total_projected_yuan": round((total_cur + total_pre) / 100.0, 2),
        "groups": groups_out,
    }
