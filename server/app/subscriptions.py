from __future__ import annotations

import asyncio
import calendar
import datetime as dt
import re
import time
from typing import Any, Dict, List, Optional, Tuple

from .credit_bills import get_upcoming_credit_bill_precharges_for_month
from .db import Database
from .friend_loans import get_upcoming_friend_loan_precharges_for_month
from .phone_plans import enrich_phone_plan, get_upcoming_phone_precharges_for_month, sync_phone_plan_deductions
from .qq_bot import TZ_SHANGHAI, send_onebot_message


def _parse_date(date_str: str) -> dt.date | None:
    try:
        parts = date_str.strip().split("-")
        return dt.date(int(parts[0]), int(parts[1]), int(parts[2]))
    except Exception:
        return None


def _add_months(d: dt.date, months: int) -> dt.date:
    y = d.year + (d.month - 1 + months) // 12
    m = (d.month - 1 + months) % 12 + 1
    max_day = calendar.monthrange(y, m)[1]
    return dt.date(y, m, min(d.day, max_day))


def advance_expire_date(current_expire_str: str, billing_cycle: str, tx_date: dt.date) -> str:
    """
    实际续费发生后，自动把到期日顺延一个周期：
    - 若提前续费（原到期日还没过且距离付款日在 45 天内），在原到期日基础上顺延，避免吃掉剩余天数；
    - 若已过期后续费或距原到期日过远，以本次付款日为起点顺延。
    """
    cur = _parse_date(current_expire_str)
    if cur is not None and (cur >= tx_date and (cur - tx_date).days <= 45):
        base = cur
    else:
        base = tx_date

    cycle = billing_cycle or "monthly"
    if cycle == "yearly":
        nxt = _add_months(base, 12)
    elif cycle == "quarterly":
        nxt = _add_months(base, 3)
    elif cycle == "monthly":
        nxt = _add_months(base, 1)
    else:
        nxt = base + dt.timedelta(days=30)
    return nxt.strftime("%Y-%m-%d")


def enrich_subscription(sub: Dict[str, Any], today: dt.date | None = None) -> Dict[str, Any]:
    ref_today = today or dt.datetime.now(TZ_SHANGHAI).date()
    exp = _parse_date(sub.get("expire_date", ""))
    days_left = (exp - ref_today).days if exp else 9999
    remind_days = int(sub.get("remind_days_before") or 5)
    is_due_soon = bool(sub.get("enabled")) and (0 <= days_left <= remind_days)
    is_expired = bool(sub.get("enabled")) and (days_left < 0)
    return {
        **sub,
        "days_left": days_left,
        "is_due_soon": is_due_soon,
        "is_expired": is_expired,
    }


def get_upcoming_precharges_for_month(
    db: Database,
    ym_str: str,
    owner: str = "me",
    today: dt.date | None = None,
    user_id: int = 1,
) -> List[Dict[str, Any]]:
    """
    计算指定月份 ym_str 下，需要体现到月账单「⏳ 本月待扣 / 预扣费」中的会员项目：
    - 自动续费 (`renew_mode == 'auto'`)：只要 `plan_renew` 为 True 即默认计入对应月份预扣账单；
    - 手动续费 (`renew_mode == 'manual'`)：仅当用户明确选择了「准备续费（计入预扣账单）」(`plan_renew == True`) 时才加入！
    - 当前月仅统计今天及之后（>= today）的预扣费，避免与已扣款真实账单重复；历史月不展示预扣费。
    """
    ref_today = today or dt.datetime.now(TZ_SHANGHAI).date()
    try:
        t_year, t_month = [int(x) for x in ym_str.split("-")]
    except Exception:
        return []

    cur_ym_tuple = (ref_today.year, ref_today.month)
    target_ym_tuple = (t_year, t_month)
    if target_ym_tuple < cur_ym_tuple:
        return []

    items: List[Dict[str, Any]] = []
    for raw_sub in db.list_subscriptions(user_id=user_id):
        if not raw_sub["enabled"]:
            continue
        renew_mode = raw_sub.get("renew_mode") or ("auto" if raw_sub.get("auto_renew") else "manual")
        plan_renew = bool(raw_sub.get("plan_renew", renew_mode == "auto"))
        # 核心控制：手动续费必须用户勾选「计划续费」才入预扣账单；自动续费默认计入
        if not plan_renew:
            continue
        if (raw_sub.get("owner") or "me") != owner:
            continue
        if int(raw_sub.get("amount_cents") or 0) <= 0:
            continue

        exp = _parse_date(raw_sub.get("expire_date", ""))
        if not exp:
            continue

        cycle = raw_sub.get("billing_cycle") or "monthly"
        step_months = {"monthly": 1, "quarterly": 3, "yearly": 12}.get(cycle, 0)

        matched_date: dt.date | None = None
        if (exp.year, exp.month) == target_ym_tuple:
            if target_ym_tuple > cur_ym_tuple or exp >= ref_today:
                matched_date = exp
        elif renew_mode == "auto" and step_months > 0 and (exp.year, exp.month) < target_ym_tuple:
            # 自动续费才按周期向更远的未来月份推演；手动续费只针对当前这一期决定是否入账
            probe = exp
            for _ in range(36):
                probe = _add_months(probe, step_months)
                if (probe.year, probe.month) == target_ym_tuple:
                    if target_ym_tuple > cur_ym_tuple or probe >= ref_today:
                        matched_date = probe
                    break
                if (probe.year, probe.month) > target_ym_tuple:
                    break

        if matched_date is not None:
            days_left = (matched_date - ref_today).days
            items.append(
                {
                    "subscription_id": raw_sub["id"],
                    "name": raw_sub["name"],
                    "amount_cents": int(raw_sub["amount_cents"]),
                    "amount_yuan": round(int(raw_sub["amount_cents"]) / 100.0, 2),
                    "charge_date": matched_date.strftime("%Y-%m-%d"),
                    "day": matched_date.day,
                    "days_left": days_left,
                    "billing_cycle": cycle,
                    "category": raw_sub.get("category") or "娱乐",
                    "owner": raw_sub.get("owner") or "me",
                    "auto_renew": renew_mode == "auto",
                    "renew_mode": renew_mode,
                    "plan_renew": plan_renew,
                    "price_estimated": bool(raw_sub.get("price_estimated", False)),
                    "price_source": raw_sub.get("price_source") or "",
                    "is_due_soon": 0 <= days_left <= int(raw_sub.get("remind_days_before") or 5),
                    "note": raw_sub.get("note") or "",
                }
            )

    # 联动话费余额：当某张电话卡预计本月需充值（或余额低于预警线）时，按固定充值金额自动计入本月待扣预扣费
    items.extend(
        get_upcoming_phone_precharges_for_month(
            db, ym_str=ym_str, owner=owner, today=ref_today, user_id=user_id
        )
    )

    # 联动白条/月付等信用账单：若目标月份存在未还待还金额，自动计入本月待扣预扣费
    items.extend(
        get_upcoming_credit_bill_precharges_for_month(
            db, ym_str=ym_str, owner=owner, today=ref_today, user_id=user_id
        )
    )

    # 联动朋友借账：未还且填了对应预计还款月份时，自动计入本月待扣预扣费
    items.extend(
        get_upcoming_friend_loan_precharges_for_month(
            db, ym_str=ym_str, owner=owner, today=ref_today, user_id=user_id
        )
    )

    items.sort(key=lambda x: x["charge_date"])
    return items


# 品牌续费自动校准关键词映射：(订阅名匹配词, 账单商户/备注必须命中的品牌词, 是否为泛电商平台需叠加会员词)
SUBSCRIPTION_MATCH_ALIASES: List[tuple[List[str], List[str], bool]] = [
    (["88vip", "淘宝88"], ["88vip", "淘宝88", "88会员"], False),
    (["88vip", "淘宝88"], ["淘宝", "天猫"], True),
    (["京东plus", "plus会员"], ["京东plus", "plus会员", "京东会员"], False),
    (["京东plus", "plus会员"], ["京东"], True),
    (["百度网盘", "svip"], ["百度网盘", "百度云", "度小满", "网盘svip"], False),
    (["b站", "哔哩哔哩", "bilibili", "大会员"], ["哔哩哔哩", "bilibili", "b站", "大会员"], False),
    (["apple music", "苹果音乐"], ["apple music", "apple services", "apple.com", "app store", "itunes", "苹果"], False),
    (["骑行卡", "单车"], ["骑行卡", "时长卡", "哈啰单车", "哈啰出行", "美团单车", "青桔单车", "美团骑行"], False),
    (["中兴", "zte", "中兴网", "中兴随身", "中兴wifi", "中兴物联"], ["中兴", "zte", "中兴通讯", "中兴微", "中兴物联", "中兴视通", "中兴网"], False),
    (["校园网", "宽带", "网费", "随身wifi", "流量卡", "物联卡"], ["校园网", "宽带", "网费", "随身wifi", "流量包", "物联卡", "上网费"], False),
    (["移动宽带"], ["移动宽带"], False),
    (["联通宽带"], ["联通宽带"], False),
    (["电信宽带"], ["电信宽带"], False),
    (["爱奇艺"], ["爱奇艺", "iqiyi"], False),
    (["腾讯视频"], ["腾讯视频"], False),
    (["优酷"], ["优酷"], False),
    (["芒果"], ["芒果tv", "芒果"], False),
    (["qq音乐", "绿钻"], ["qq音乐", "绿钻"], False),
    (["网易云", "黑胶"], ["网易云", "黑胶"], False),
    (["酷狗"], ["酷狗"], False),
    (["酷我"], ["酷我"], False),
    (["喜马拉雅"], ["喜马拉雅"], False),
    (["迅雷"], ["迅雷"], False),
    (["夸克"], ["夸克"], False),
    (["阿里云盘"], ["阿里云盘"], False),
    (["icloud"], ["icloud", "apple"], False),
    (["wps"], ["wps", "金山办公"], False),
    (["知乎", "盐选"], ["知乎", "盐选"], False),
    (["微信读书"], ["微信读书"], False),
    (["美团神会员"], ["美团神会员", "神会员"], False),
    (["饿了么", "吃货卡"], ["吃货卡", "饿了么会员"], False),
    (["chatgpt", "openai"], ["openai", "chatgpt"], False),
    (["claude"], ["anthropic", "claude"], False),
    (["gemini", "google one"], ["google one", "gemini", "google"], False),
    (["github", "copilot"], ["github", "copilot"], False),
    (["cursor"], ["cursor", "anysphere"], False),
    (["notion"], ["notion"], False),
    (["youtube"], ["youtube", "google youtube"], False),
    (["spotify"], ["spotify"], False),
    (["netflix"], ["netflix"], False),
    (["keep"], ["keep"], False),
]

RENEWAL_SIGNAL_WORDS = (
    "会员", "续费", "续期", "订阅", "年卡", "月卡", "季卡", "包年", "包月",
    "svip", "vip", "plus", "88vip", "时长卡", "骑行卡",
    "网费", "宽带", "流量", "套餐", "月租", "随身wifi", "wifi", "上网",
)

_PHONE_TOPUP_EXCLUDE_WORDS = ("话费充值", "手机充值", "充话费", "交话费", "话费缴纳")

_SUB_GENERIC_STRIP_RE = re.compile(
    r"(自动续费|手动续费|连续包月|连续包年|连续包季|超级会员|尊享会员|普通会员|"
    r"会员|订阅|续费|续期|套餐|月卡|年卡|季卡|周卡|包月|包年|包季|"
    r"网费|宽带|话费|流量|随身wifi|随身|服务|账号|svip|vip|plus|pro|max)",
    re.IGNORECASE,
)

_SUB_TOKEN_STOPWORDS = {
    "自动", "手动", "连续", "超级", "尊享", "官方", "个人", "家庭", "学生", "我的",
    "每月", "年度", "月度", "季度", "会员", "订阅", "服务", "套餐", "充值", "缴费",
    "账单", "消费", "付款", "支付", "微信", "支付宝", "中国", "科技", "有限", "公司",
    "网络", "通信", "系统", "平台", "应用", "软件", "账号", "费用", "网费", "宽带",
    "流量", "月租", "包月", "包年", "月卡", "年卡", "季卡", "随身",
}


def _extract_subscription_tokens(name: str, note: str = "") -> List[str]:
    """从订阅名及备注提取核心品牌词根（如 '中兴网费' -> ['中兴']，'中兴随身WiFi' -> ['中兴', 'wifi']）。"""
    tokens: List[str] = []
    seen = set()

    def _add(tok: str) -> None:
        t = tok.strip().lower()
        if not t or t in seen or t in _SUB_TOKEN_STOPWORDS:
            return
        seen.add(t)
        tokens.append(t)

    for raw in (name, note):
        text = (raw or "").strip()
        if not text:
            continue
        cleaned = _SUB_GENERIC_STRIP_RE.sub(" ", text)
        for chunk in re.findall(r"[\u4e00-\u9fff]{2,}|[a-zA-Z0-9]{3,}", cleaned):
            _add(chunk)
            if re.fullmatch(r"[\u4e00-\u9fff]+", chunk) and len(chunk) >= 3:
                _add(chunk[:2])
                if len(chunk) >= 4:
                    _add(chunk[:3])
        # 同时保留原名首部 2 字品牌前缀（兼容如「中兴网费」「夸克网盘」等紧凑命名）
        raw_cjk = re.findall(r"[\u4e00-\u9fff]{2,}", text)
        if raw_cjk and len(raw_cjk[0]) >= 2:
            _add(raw_cjk[0][:2])
    return tokens


def score_transaction_for_subscription(
    sub: Dict[str, Any],
    tx: Dict[str, Any],
) -> Tuple[int, bool, List[str]]:
    """
    评估一笔支出交易与某项订阅的匹配度，返回 (score, auto_match_eligible, reasons)。
    - auto_match_eligible=True 表示置信度足够高，可在交易入账时自动推进订阅到期日；
    - score > 0 时可用于「我已续费」弹窗向用户智能推荐关联近期已入账账单。
    """
    if tx.get("is_deleted") or tx.get("direction") != "expense" or tx.get("tx_kind", "normal") != "normal":
        return 0, False, []
    tx_cents = int(tx.get("amount_cents") or 0)
    if tx_cents < 100 or tx_cents > 200000:
        return 0, False, []
    if (sub.get("owner") or "me") != (tx.get("owner") or "me"):
        return 0, False, []

    tx_ts = int(tx.get("occurred_at") or int(time.time() * 1000))
    tx_date = dt.datetime.fromtimestamp(tx_ts / 1000.0, tz=TZ_SHANGHAI).date()
    haystack = f"{tx.get('merchant', '')} {tx.get('purpose', '')} {tx.get('raw_text', '')}".lower()
    if not haystack.strip():
        return 0, False, []

    sub_name = (sub.get("name") or "").strip()
    sub_lower = sub_name.lower()
    # 明确属于手机话费充值的账单交由 phone_plans 自动匹配，不误伤普通会员/网费订阅
    if any(w in haystack for w in _PHONE_TOPUP_EXCLUDE_WORDS) and "话费" not in sub_lower:
        return 0, False, []
    sub_note = (sub.get("note") or "").strip()
    exp_date = _parse_date(sub.get("expire_date", ""))
    near_expiry = exp_date is not None and (-30 <= (exp_date - tx_date).days <= 30)
    has_renewal_signal = any(w in haystack for w in RENEWAL_SIGNAL_WORDS)

    est = int(sub.get("amount_cents") or 0)
    price_exact = est > 0 and tx_cents == est
    price_close = est > 0 and abs(tx_cents - est) <= max(1500, int(est * 0.25))
    price_loose = est > 0 and abs(tx_cents - est) <= max(2000, int(est * 0.50))

    score = 0
    reasons: List[str] = []
    auto_ok = False
    name_hit = False

    # 1. 订阅全名命中
    if len(sub_lower) >= 3 and sub_lower in haystack:
        score += 65
        reasons.append("名称完全匹配")
        name_hit = True
        auto_ok = True
    elif len(sub_lower) == 2 and sub_lower not in _SUB_TOKEN_STOPWORDS and sub_lower in haystack:
        score += 55
        reasons.append("名称匹配")
        name_hit = True
        if near_expiry or price_close or has_renewal_signal:
            auto_ok = True

    # 2. 品牌别名映射匹配
    if not name_hit:
        for sub_kws, tx_kws, is_ecommerce in SUBSCRIPTION_MATCH_ALIASES:
            if any(k in sub_lower for k in sub_kws):
                if any(tk in haystack for tk in tx_kws):
                    name_hit = True
                    score += 55
                    reasons.append("服务商匹配")
                    if is_ecommerce:
                        if has_renewal_signal or (near_expiry and price_close):
                            auto_ok = True
                    else:
                        if near_expiry or has_renewal_signal or price_loose or est == 0:
                            auto_ok = True
                    break

    # 3. 通用品牌词根提取匹配（覆盖任意自定义订阅名，如「中兴网费」↔「中兴物联科技」）
    if not name_hit:
        tokens = _extract_subscription_tokens(sub_name, sub_note)
        matched_tok = next((t for t in tokens if t in haystack), None)
        if matched_tok:
            name_hit = True
            score += 45
            reasons.append(f"关键词「{matched_tok}」匹配")
            if (near_expiry and (price_close or est == 0)) or (has_renewal_signal and (near_expiry or price_loose or est == 0)):
                auto_ok = True

    # 4. 金额与日期辅助加分
    if price_exact:
        score += 32
        reasons.append("金额完全一致")
    elif price_close:
        score += 22
        reasons.append("金额相近")
    elif price_loose:
        score += 10

    if near_expiry:
        score += 12
        reasons.append("临近到期日")
    if has_renewal_signal:
        score += 8

    # 若无任何名称/词根命中，但金额完全一致且临近到期，仅作为「候选推荐」展示（score=44），绝不自动推进！
    if not name_hit and not (price_exact and near_expiry):
        return 0, False, []

    return score, auto_ok, reasons


def apply_subscription_renewal(
    db: Database,
    sub: Dict[str, Any],
    *,
    actual_cents: int,
    tx_date: dt.date,
    renewed_at_ms: int,
    price_source: str,
    new_expire_date: Optional[str] = None,
) -> Dict[str, Any]:
    """统一执行订阅续费推进：校准实付金额、清除预估标记、顺延到期日、重置手动续费下期预扣开关。"""
    old_cents = int(sub.get("amount_cents") or 0)
    old_expire = sub.get("expire_date", "")
    final_cents = actual_cents if actual_cents > 0 else old_cents
    final_expire = (
        new_expire_date.strip()
        if new_expire_date and _parse_date(new_expire_date) is not None
        else advance_expire_date(old_expire, sub.get("billing_cycle") or "monthly", tx_date)
    )
    renew_mode = sub.get("renew_mode") or ("auto" if sub.get("auto_renew") else "manual")
    cycle = sub.get("billing_cycle") or "monthly"
    next_plan_renew = 1 if (renew_mode == "auto" and cycle != "once") else 0
    now_ms = int(time.time() * 1000)

    with db.connection() as conn:
        conn.execute(
            """
            UPDATE subscriptions
            SET amount_cents = ?,
                price_estimated = 0,
                price_source = ?,
                last_actual_amount_cents = ?,
                last_renewed_at = ?,
                expire_date = ?,
                plan_renew = ?,
                updated_at = ?
            WHERE id = ?
            """,
            (
                final_cents,
                price_source[:120],
                final_cents,
                renewed_at_ms,
                final_expire,
                next_plan_renew,
                now_ms,
                sub["id"],
            ),
        )

    return {
        "subscription_id": sub["id"],
        "name": (sub.get("name") or "").strip(),
        "old_amount_cents": old_cents,
        "new_amount_cents": final_cents,
        "new_amount_yuan": round(final_cents / 100.0, 2),
        "was_estimated": bool(sub.get("price_estimated", False)),
        "old_expire_date": old_expire,
        "new_expire_date": final_expire,
        "renew_mode": renew_mode,
    }


def match_and_auto_update_subscription_on_payment(
    db: Database,
    tx: Dict[str, Any],
) -> Optional[Dict[str, Any]]:
    """
    真实付款入账后自动检测是否命中已登记的会员续费：
    - 若命中，自动把会员价格更新为本次实付价（解除「预估」标记），并把到期日自动顺延一个周期；
    - 若为「手动续费」，续费完成后把下一期的 `plan_renew` 重置为 False，等下期快到期时再询问是否加入账单！
    """
    if tx.get("is_deleted") or tx.get("direction") != "expense" or tx.get("tx_kind", "normal") != "normal":
        return None
    tx_cents = int(tx.get("amount_cents") or 0)
    if tx_cents < 100 or tx_cents > 200000:
        return None

    tx_ts = int(tx.get("occurred_at") or int(time.time() * 1000))
    tx_date = dt.datetime.fromtimestamp(tx_ts / 1000.0, tz=TZ_SHANGHAI).date()
    tx_uid = int(tx.get("user_id") or 1)

    best_sub: Optional[Dict[str, Any]] = None
    best_score = 0

    for sub in db.list_subscriptions(user_id=tx_uid):
        if not sub["enabled"]:
            continue
        if (sub.get("owner") or "me") != (tx.get("owner") or "me"):
            continue

        # 防止同一次续费因跨端合并或短时间重复触发多次顺延（10天冷却期）
        last_renewed = int(sub.get("last_renewed_at") or 0)
        if last_renewed > 0 and abs(tx_ts - last_renewed) < 10 * 86400 * 1000:
            continue

        score, auto_ok, _ = score_transaction_for_subscription(sub, tx)
        if auto_ok and score > best_score:
            best_score = score
            best_sub = sub

    if best_sub is None:
        return None

    return apply_subscription_renewal(
        db,
        best_sub,
        actual_cents=tx_cents,
        tx_date=tx_date,
        renewed_at_ms=tx_ts,
        price_source=f"实付自动校准 ({tx_date.strftime('%Y-%m-%d')})",
    )


def find_recent_candidate_bills_for_subscription(
    db: Database,
    sub: Dict[str, Any],
    user_id: int,
    days_back: int = 35,
    limit: int = 5,
) -> List[Dict[str, Any]]:
    """查找近 N 天内可能对应某项订阅续费的已入账支出账单，供「我已续费」弹窗一键关联校准。"""
    now_ms = int(time.time() * 1000)
    start_ms = now_ms - days_back * 86400 * 1000
    owner = sub.get("owner") or "me"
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

    scored: List[Tuple[int, int, Dict[str, Any]]] = []
    for r in rows:
        tx = dict(r)
        score, auto_ok, reasons = score_transaction_for_subscription(sub, tx)
        if score <= 0:
            continue
        tx_ts = int(tx.get("occurred_at") or now_ms)
        tx_date = dt.datetime.fromtimestamp(tx_ts / 1000.0, tz=TZ_SHANGHAI).date()
        suggested_exp = advance_expire_date(
            sub.get("expire_date", ""),
            sub.get("billing_cycle") or "monthly",
            tx_date,
        )
        scored.append(
            (
                score,
                tx_ts,
                {
                    "id": int(tx["id"]),
                    "merchant": tx.get("merchant") or "",
                    "purpose": tx.get("purpose") or "",
                    "category": tx.get("category") or "",
                    "amount_cents": int(tx.get("amount_cents") or 0),
                    "occurred_at": tx_ts,
                    "date_str": tx_date.strftime("%Y-%m-%d"),
                    "score": score,
                    "strong_match": auto_ok,
                    "match_reason": " · ".join(reasons[:2]) if reasons else "近期账单",
                    "suggested_expire_date": suggested_exp,
                },
            )
        )

    scored.sort(key=lambda item: (item[0], item[1]), reverse=True)
    return [item[2] for item in scored[:limit]]


async def subscription_reminder_scheduler(db: Database, stop_event: asyncio.Event) -> None:
    """每天上午 09:00（东八区时间）检查即将到期的会员，若已启用 QQ 机器人则自动发提醒。"""
    while not stop_event.is_set():
        try:
            settings = db.get_settings()
            if settings.get("qq_bot_enabled"):
                now = dt.datetime.now(TZ_SHANGHAI)
                today_str = now.strftime("%Y-%m-%d")
                if now.hour >= 9 and settings.get("last_sub_remind_date") != today_str:
                    sync_phone_plan_deductions(db, today=now.date())
                    due_list = [
                        enrich_subscription(s, now.date())
                        for s in db.list_subscriptions(user_id=1)
                    ]
                    alert_items = [x for x in due_list if x["is_due_soon"]]
                    phone_due = [
                        enrich_phone_plan(p, now.date())
                        for p in db.list_phone_plans(user_id=1)
                    ]
                    phone_alerts = [x for x in phone_due if x["is_due_soon"]]
                    db.set_setting("last_sub_remind_date", today_str)
                    if alert_items or phone_alerts:
                        lines = ["⏰ 会员与话费到期续费提醒："]
                        for item in alert_items:
                            est_prefix = "预估 " if item.get("price_estimated") else ""
                            if item.get("renew_mode") == "auto":
                                tag = f"自动续费 {est_prefix}¥{item['amount_yuan']:.2f}（已入预扣）"
                            else:
                                plan_str = "计划续费·已入预扣" if item.get("plan_renew") else "暂未加入账单"
                                tag = f"手动续费 {est_prefix}¥{item['amount_yuan']:.2f}（{plan_str}）"
                            day_desc = "今天到期" if item["days_left"] == 0 else f"还剩 {item['days_left']} 天"
                            lines.append(f"· {item['name']}（{item['expire_date']}，{day_desc}）— {tag}")
                        for p in phone_alerts:
                            st = "已欠费" if p["is_overdue"] else (
                                "今天需交费" if p["days_until_recharge"] <= 0 else f"还剩 {p['days_until_recharge']} 天"
                            )
                            lines.append(
                                f"· 📱 {p['name']}（余额 ¥{p['balance_yuan']:.2f}，{st}）— 预计 {p['next_recharge_date']} 充值 ¥{p['recharge_amount_yuan']:.2f}"
                            )
                        lines.append("💡 请在手机「会员」页确认续费或一键充值话费！")
                        await send_onebot_message(settings, "\n".join(lines))
        except Exception:
            pass
        try:
            await asyncio.wait_for(stop_event.wait(), timeout=1800.0)
        except asyncio.TimeoutError:
            continue
