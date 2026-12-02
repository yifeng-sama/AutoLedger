from __future__ import annotations

import datetime as dt
import json
import re
import sqlite3
import time
import uuid
from difflib import SequenceMatcher
from typing import Any, Dict, List, Optional, Tuple

import httpx

from .classifier import VALID_CATEGORIES, is_generic_merchant, rule_classify
from .db import Database
from .qq_bot import TZ_SHANGHAI


def _classify_with_memory(
    db: Database,
    merchant: str,
    direction: str,
    occurred_at_ms: int,
    user_id: int = 1,
) -> Tuple[str, str]:
    mem = db.get_merchant_memory(merchant, user_id=user_id)
    if mem and direction == "expense":
        cat = str(mem.get("category") or "").strip()
        purp = str(mem.get("purpose") or "").strip()
        if cat in VALID_CATEGORIES:
            return cat, purp or merchant
    return rule_classify(merchant=merchant, direction=direction, occurred_at_ms=occurred_at_ms)

# 常见统计汇总/页面噪音行过滤（绝不把月总支出/筛选栏误当成单笔账单）
_NOISE_PATTERNS = [
    re.compile(r"^(?:支出|收入|总支出|总收入|合计|总计|结余|净支出)\s*[¥￥]?\s*\d"),
    re.compile(r"^(?:全部交易类型|筛选|统计|账单|月账单|账单明细|交易明细|交易成功|支付成功|已存入零钱|已收钱|已完成|查看详情|搜索|分类|金额)$"),
    re.compile(r"^\d{1,2}:\d{2}$"),
    re.compile(r"^[0-9]{1,3}%$"),
]

_YEAR_MONTH_HEADER_RE = re.compile(r"(20\d{2})\s*年\s*(\d{1,2})\s*月(?:\s*(\d{1,2})\s*[日号])?")
_MONTH_DAY_HEADER_RE = re.compile(r"^(\d{1,2})\s*月\s*(\d{1,2})\s*[日号](?:\s*(?:周[一二三四五六日天]|星期[一二三四五六日天]))?$")
_FULL_DATETIME_RE = re.compile(r"(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})[日号]?\s+(\d{1,2}):(\d{2})(?::(\d{2}))?")
_MD_TIME_RE = re.compile(r"(?<!\d)(\d{1,2})[-/.月](\d{1,2})[日号]?\s+(\d{1,2}):(\d{2})(?::(\d{2}))?")
_REL_TIME_RE = re.compile(r"(今天|昨天|前天)\s*(\d{1,2}):(\d{2})")
_ONLY_TIME_RE = re.compile(r"(?<!\d)(\d{1,2}):(\d{2})(?::(\d{2}))?(?!\d)")
_FULL_DATE_RE = re.compile(r"(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})[日号]?")

# 金额匹配：支持 "-35.00"、"+200.00"、"-¥18.50"、"¥ 42.80"、"支出 15.00"、"35.00元"
_AMOUNT_RE = re.compile(
    r"(?<![A-Za-z0-9.])([+\-−]?)\s*(?:[¥￥]\s*)?(\d{1,6}(?:,\d{3})*(?:\.\d{1,2})|\d{1,6}\.\d{1,2}|(?<=[+\-−¥￥])\s*\d{1,6})(?:\s*元)?(?![A-Za-z0-9.%])"
)
_INCOME_HINTS = ("退款", "退回", "收款", "转入", "工资", "奖金", "报销", "返现", "收入", "红包收入", "转账收款")
_PAYMENT_METHOD_HINTS = (
    "零钱通", "零钱", "花呗", "余额宝", "余额", "京东白条", "白条", "抖音月付",
    "信用卡", "储蓄卡", "亲属卡", "工商银行", "招商银行", "建设银行", "农业银行",
    "中国银行", "交通银行", "平安银行", "中信银行", "浦发银行", "民生银行", "邮储银行",
)


def _normalize_merchant(name: str) -> str:
    s = (name or "").strip().lower()
    s = re.sub(r"[\s\-_·•()（）\[\]【】,，.。:：/\\]+", "", s)
    return s


def _merchant_similarity(a: str, b: str) -> float:
    na, nb = _normalize_merchant(a), _normalize_merchant(b)
    if not na or not nb:
        return 0.0
    if na == nb:
        return 1.0
    if na in nb or nb in na:
        return 0.85
    return SequenceMatcher(None, na, nb).ratio()


def _day_key_shanghai(ts_ms: int) -> str:
    return dt.datetime.fromtimestamp(ts_ms / 1000.0, tz=TZ_SHANGHAI).strftime("%Y-%m-%d")


def _detect_channel_hint(lines: List[str]) -> str:
    joined = " ".join(lines[:15])
    if any(k in joined for k in ("微信支付", "微信账单", "零钱通", "零钱")):
        return "wechat"
    if any(k in joined for k in ("支付宝", "花呗", "余额宝")):
        return "alipay"
    if "工商银行" in joined or "工行" in joined:
        return "sms_icbc"
    if "招商银行" in joined or "招行" in joined:
        return "sms_cmb"
    return "manual"


def _extract_payment_method(text: str) -> str:
    for kw in _PAYMENT_METHOD_HINTS:
        if kw in text:
            return kw
    return ""


def _is_noise_line(line: str) -> bool:
    s = line.strip()
    if not s or len(s) <= 1:
        return True
    for pat in _NOISE_PATTERNS:
        if pat.search(s):
            return True
    # 包含“支出”且同时包含“收入”的月度统计汇总行
    if "支出" in s and "收入" in s:
        return True
    return False


def _parse_datetime_from_text(
    text: str,
    ref_year: int,
    ref_month: int,
    ref_day: int,
    today: dt.date,
) -> Tuple[Optional[int], str]:
    """返回 (timestamp_ms, precision: 'minute' | 'day' | 'none')。"""
    m = _FULL_DATETIME_RE.search(text)
    if m:
        y, mo, d, hh, mm = int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4)), int(m.group(5))
        ss = int(m.group(6) or 0)
        try:
            dobj = dt.datetime(y, mo, d, hh, mm, ss, tzinfo=TZ_SHANGHAI)
            return int(dobj.timestamp() * 1000), "minute"
        except Exception:
            pass

    m = _MD_TIME_RE.search(text)
    if m:
        mo, d, hh, mm = int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4))
        ss = int(m.group(5) or 0)
        if 1 <= mo <= 12 and 1 <= d <= 31 and 0 <= hh <= 23 and 0 <= mm <= 59:
            y = ref_year
            if mo > today.month + 1 and ref_year == today.year:
                y -= 1
            try:
                dobj = dt.datetime(y, mo, d, hh, mm, ss, tzinfo=TZ_SHANGHAI)
                return int(dobj.timestamp() * 1000), "minute"
            except Exception:
                pass

    m = _REL_TIME_RE.search(text)
    if m:
        rel, hh, mm = m.group(1), int(m.group(2)), int(m.group(3))
        delta = {"今天": 0, "昨天": -1, "前天": -2}.get(rel, 0)
        target_d = today + dt.timedelta(days=delta)
        if 0 <= hh <= 23 and 0 <= mm <= 59:
            dobj = dt.datetime(target_d.year, target_d.month, target_d.day, hh, mm, 0, tzinfo=TZ_SHANGHAI)
            return int(dobj.timestamp() * 1000), "minute"

    m = _FULL_DATE_RE.search(text)
    if m:
        y, mo, d = int(m.group(1)), int(m.group(2)), int(m.group(3))
        try:
            dobj = dt.datetime(y, mo, d, 12, 0, 0, tzinfo=TZ_SHANGHAI)
            return int(dobj.timestamp() * 1000), "day"
        except Exception:
            pass

    m = _ONLY_TIME_RE.search(text)
    if m:
        hh, mm = int(m.group(1)), int(m.group(2))
        ss = int(m.group(3) or 0)
        if 0 <= hh <= 23 and 0 <= mm <= 59:
            try:
                dobj = dt.datetime(ref_year, ref_month, ref_day, hh, mm, ss, tzinfo=TZ_SHANGHAI)
                return int(dobj.timestamp() * 1000), "minute"
            except Exception:
                pass

    return None, "none"


def _extract_amount(line: str) -> Optional[Tuple[int, str, str]]:
    """
    提取金额，返回 (amount_cents, sign_hint: 'plus'|'minus'|'none', matched_raw)。
    过滤掉看起来像手机号/订单号/年份的数字。
    """
    s = line.strip()
    if _is_noise_line(s):
        return None
    # 纯时间或日期行不含金额
    if _FULL_DATETIME_RE.fullmatch(s) or _MD_TIME_RE.fullmatch(s) or _FULL_DATE_RE.fullmatch(s):
        return None
    matches = list(_AMOUNT_RE.finditer(s))
    if not matches:
        return None
    # 账单行通常金额在右侧，优先取最后一个带符号或带小数的匹配
    chosen = None
    for m in reversed(matches):
        sign = (m.group(1) or "").strip()
        num_str = m.group(2).replace(",", "").strip()
        try:
            val = float(num_str)
        except Exception:
            continue
        cents = int(round(val * 100))
        if cents <= 0 or cents > 50_000_000:
            continue
        # 若没有符号且没有小数点也没有货币符号，极易是序号/时间，跳过
        has_symbol = bool(sign) or ("¥" in m.group(0)) or ("￥" in m.group(0)) or ("元" in m.group(0))
        has_decimal = "." in num_str
        if not has_symbol and not has_decimal:
            continue
        sign_hint = "plus" if sign == "+" else ("minus" if sign in ("-", "−") else "none")
        chosen = (cents, sign_hint, m.group(0))
        break
    return chosen


def _clean_merchant_candidate(text: str) -> str:
    s = (text or "").strip()
    s = _FULL_DATETIME_RE.sub("", s)
    s = _MD_TIME_RE.sub("", s)
    s = _REL_TIME_RE.sub("", s)
    s = _ONLY_TIME_RE.sub("", s)
    s = _AMOUNT_RE.sub("", s)
    s = re.sub(r"(?:交易成功|支付成功|已存入零钱|已退款|消费|支出|收入|元)", "", s)
    s = re.sub(r"[¥￥+\-−]+$", "", s).strip(" ·|-:：,，")
    return s[:48]


def _is_plausible_merchant(text: str) -> bool:
    s = _clean_merchant_candidate(text)
    if len(s) < 2:
        return False
    if _is_noise_line(s):
        return False
    if _YEAR_MONTH_HEADER_RE.fullmatch(s) or _MONTH_DAY_HEADER_RE.fullmatch(s):
        return False
    if re.fullmatch(r"[\d\s\-:/.]+", s):
        return False
    if s in _PAYMENT_METHOD_HINTS:
        return False
    return True


def parse_ocr_screenshot_lines(
    image_index: int,
    ocr_lines: List[str],
    db: Database,
    owner: str = "me",
    user_id: int = 1,
    today: Optional[dt.date] = None,
) -> List[Dict[str, Any]]:
    """
    从单张账单截图的 OCR 文本行中解析历史账单记录（纯规则引擎，零外部依赖，离线可用）。
    支持微信账单、支付宝账单、银行明细及通用记账 App 列表截图。
    """
    ref_today = today or dt.datetime.now(TZ_SHANGHAI).date()
    cur_year, cur_month, cur_day = ref_today.year, ref_today.month, ref_today.day

    cleaned_lines = [ln.strip() for ln in ocr_lines if ln and ln.strip()]
    if not cleaned_lines:
        return []

    default_channel = _detect_channel_hint(cleaned_lines)
    results: List[Dict[str, Any]] = []
    used_as_merchant: set[int] = set()

    for idx, line in enumerate(cleaned_lines):
        # 追踪页面上的年月/日期分组标题
        ym_m = _YEAR_MONTH_HEADER_RE.search(line)
        if ym_m and _extract_amount(line) is None:
            cur_year = int(ym_m.group(1))
            cur_month = int(ym_m.group(2))
            if ym_m.group(3):
                cur_day = int(ym_m.group(3))
            continue

        md_m = _MONTH_DAY_HEADER_RE.match(line)
        if md_m:
            cur_month = int(md_m.group(1))
            cur_day = int(md_m.group(2))
            continue

        if line in ("今天", "昨天", "前天"):
            delta = {"今天": 0, "昨天": -1, "前天": -2}[line]
            d = ref_today + dt.timedelta(days=delta)
            cur_year, cur_month, cur_day = d.year, d.month, d.day
            continue

        amt_info = _extract_amount(line)
        if amt_info is None:
            continue
        amount_cents, sign_hint, _ = amt_info

        # 收集同条账单邻近上下文行（向上 2 行找商户，向下 2 行找时间/支付方式）
        merchant = ""
        inline_m = _clean_merchant_candidate(line)
        if _is_plausible_merchant(inline_m):
            merchant = inline_m

        if not merchant:
            for back in range(1, 3):
                p_idx = idx - back
                if p_idx < 0 or p_idx in used_as_merchant:
                    continue
                prev = cleaned_lines[p_idx]
                if _extract_amount(prev) is not None:
                    break
                if _is_plausible_merchant(prev):
                    merchant = _clean_merchant_candidate(prev)
                    used_as_merchant.add(p_idx)
                    break

        if not merchant:
            continue

        # 提取时间（同行 -> 向下 2 行 -> 向上 1 行 -> 兜底当前分组日期）
        occurred_at: Optional[int] = None
        time_precision = "day"
        context_texts = [line]
        for off in (0, 1, 2, -1):
            t_idx = idx + off
            if 0 <= t_idx < len(cleaned_lines):
                if off != 0 and _extract_amount(cleaned_lines[t_idx]) is not None:
                    continue
                context_texts.append(cleaned_lines[t_idx])
                ts, prec = _parse_datetime_from_text(
                    cleaned_lines[t_idx], cur_year, cur_month, cur_day, ref_today
                )
                if ts is not None:
                    occurred_at = ts
                    time_precision = prec
                    d_seen = dt.datetime.fromtimestamp(ts / 1000.0, tz=TZ_SHANGHAI)
                    cur_year, cur_month, cur_day = d_seen.year, d_seen.month, d_seen.day
                    break

        if occurred_at is None:
            try:
                fallback_dt = dt.datetime(cur_year, cur_month, cur_day, 12, 0, 0, tzinfo=TZ_SHANGHAI)
            except Exception:
                fallback_dt = dt.datetime(ref_today.year, ref_today.month, ref_today.day, 12, 0, 0, tzinfo=TZ_SHANGHAI)
            occurred_at = int(fallback_dt.timestamp() * 1000)
            time_precision = "day"

        joined_ctx = " ".join(context_texts)
        if sign_hint == "plus" or any(k in merchant for k in _INCOME_HINTS):
            direction = "income"
        else:
            direction = "expense"

        payment_method = _extract_payment_method(joined_ctx)
        channel = default_channel
        if "微信" in joined_ctx or payment_method in ("零钱", "零钱通"):
            channel = "wechat"
        elif "支付宝" in joined_ctx or payment_method in ("花呗", "余额宝"):
            channel = "alipay"

        category, purpose = _classify_with_memory(
            db=db,
            merchant=merchant,
            direction=direction,
            occurred_at_ms=occurred_at,
            user_id=user_id,
        )

        results.append(
            {
                "merchant": merchant,
                "amount_cents": amount_cents,
                "direction": direction,
                "occurred_at": occurred_at,
                "time_precision": time_precision,
                "channel": channel,
                "payment_method": payment_method,
                "category": category,
                "purpose": purpose,
                "owner": owner,
                "source_images": [image_index],
                "merged_count": 1,
            }
        )

    return results


async def try_parse_screenshots_with_llm(
    screenshots: List[Dict[str, Any]],
    db: Database,
    owner: str = "me",
    user_id: int = 1,
    today: Optional[dt.date] = None,
    client_api_key: str = "",
    client_base_url: str = "",
    client_model: str = "",
) -> Optional[List[Dict[str, Any]]]:
    """可选 AI 增强解析：若服务器或客户端配置了 DeepSeek/OpenAI 兼容接口，辅助解析复杂第三方便签/记账 App/短信列表截图文本。"""
    settings = db.get_settings()
    srv_enabled = bool(settings.get("llm_enabled"))
    api_key = (str(settings.get("llm_api_key") or "").strip() if srv_enabled else "") or (client_api_key or "").strip()
    base_url = (
        (str(settings.get("llm_base_url") or "").strip() if srv_enabled else "")
        or (client_base_url or "").strip()
        or "https://api.deepseek.com/v1"
    ).rstrip("/")
    model = (
        (str(settings.get("llm_model") or "").strip() if srv_enabled else "")
        or (client_model or "").strip()
        or "deepseek-flash"
    )
    if not api_key or not base_url:
        return None

    ref_today = today or dt.datetime.now(TZ_SHANGHAI).date()
    blocks: List[str] = []
    for s in screenshots[:20]:
        img_idx = int(s.get("image_index") or 1)
        lines = [ln.strip() for ln in (s.get("ocr_lines") or []) if ln and ln.strip()]
        if lines:
            blocks.append(f"=== 截图 {img_idx} ===\n" + "\n".join(lines[:120]))
    if not blocks:
        return None

    prompt = (
        f"今天日期是 {ref_today.isoformat()}（东八区）。请从以下多张账单或银行动账短信截图的 OCR 文本中提取所有真实单笔交易记录，"
        "严格忽略月度总支出/总收入汇总行、账户余额数字、取件码、验证码和按钮文字。\n"
        '请只返回 JSON 对象：{"items": [{"merchant": "商户名", "amount_yuan": 12.5, '
        '"direction": "expense 或 income", "occurred_time": "YYYY-MM-DD HH:MM 或 YYYY-MM-DD", '
        '"channel": "wechat/alipay/sms_icbc/sms_cmb/manual", "payment_method": "", '
        f'"category": "从 {",".join(VALID_CATEGORIES)} 中选一个", "purpose": "简短用途", "source_image": 1'
        "}]}\n\n"
        + "\n\n".join(blocks)[:12000]
    )

    chat_url = base_url if base_url.endswith("/chat/completions") else f"{base_url}/chat/completions"
    try:
        async with httpx.AsyncClient(timeout=25.0) as client:
            resp = await client.post(
                chat_url,
                headers={"Authorization": f"Bearer {api_key}", "Content-Type": "application/json"},
                json={
                    "model": model,
                    "temperature": 0.1,
                    "response_format": {"type": "json_object"},
                    "messages": [
                        {"role": "system", "content": "你是精准的中文账单结构化提取助手，只输出合法 JSON。"},
                        {"role": "user", "content": prompt},
                    ],
                },
            )
            if resp.status_code != 200:
                return None
            content = resp.json()["choices"][0]["message"]["content"]
            parsed = json.loads(content)
            raw_items = parsed.get("items") if isinstance(parsed, dict) else None
            if not isinstance(raw_items, list) or not raw_items:
                return None
    except Exception:
        return None

    out: List[Dict[str, Any]] = []
    for item in raw_items:
        if not isinstance(item, dict):
            continue
        merchant = str(item.get("merchant") or "").strip()[:48]
        try:
            cents = int(round(float(item.get("amount_yuan") or 0) * 100))
        except Exception:
            cents = 0
        if not merchant or cents <= 0 or cents > 50_000_000:
            continue
        direction = "income" if str(item.get("direction") or "").lower() == "income" else "expense"
        t_str = str(item.get("occurred_time") or "").strip()
        ts, prec = _parse_datetime_from_text(t_str, ref_today.year, ref_today.month, ref_today.day, ref_today)
        if ts is None:
            ts = int(dt.datetime(ref_today.year, ref_today.month, ref_today.day, 12, 0, tzinfo=TZ_SHANGHAI).timestamp() * 1000)
            prec = "day"
        ch = str(item.get("channel") or "manual").strip().lower()
        if ch not in ("wechat", "alipay", "sms_icbc", "sms_cmb", "manual"):
            ch = "manual"
        cat = str(item.get("category") or "").strip()
        purpose = str(item.get("purpose") or "").strip()
        if cat not in VALID_CATEGORIES:
            cat, auto_p = _classify_with_memory(db, merchant, direction, ts, user_id=user_id)
            if not purpose:
                purpose = auto_p
        img_idx = int(item.get("source_image") or 1)
        out.append(
            {
                "merchant": merchant,
                "amount_cents": cents,
                "direction": direction,
                "occurred_at": ts,
                "time_precision": prec,
                "channel": ch,
                "payment_method": str(item.get("payment_method") or "").strip()[:32],
                "category": cat,
                "purpose": purpose[:64],
                "owner": owner,
                "source_images": [img_idx],
                "merged_count": 1,
            }
        )
    return out or None


def deduplicate_candidates_across_screenshots(candidates: List[Dict[str, Any]]) -> Tuple[List[Dict[str, Any]], int]:
    """
    跨多张截图自动去重合并：
    - 滚动长截图重叠区域的同一笔交易（同金额、同方向、时间相近且商户匹配）自动合并为一条；
    - 保留更精确的时间戳、更完整的商户名、非空支付方式，并记录所有来源截图编号。
    """
    merged: List[Dict[str, Any]] = []
    removed_dups = 0

    for cand in candidates:
        matched_idx: Optional[int] = None
        for idx, existing in enumerate(merged):
            if existing["direction"] != cand["direction"]:
                continue
            if int(existing["amount_cents"]) != int(cand["amount_cents"]):
                continue

            both_minute = existing.get("time_precision") == "minute" and cand.get("time_precision") == "minute"
            time_diff = abs(int(existing["occurred_at"]) - int(cand["occurred_at"]))
            same_day = _day_key_shanghai(int(existing["occurred_at"])) == _day_key_shanghai(int(cand["occurred_at"]))
            sim = _merchant_similarity(existing["merchant"], cand["merchant"])
            either_generic = is_generic_merchant(existing["merchant"]) or is_generic_merchant(cand["merchant"])

            is_dup = False
            if both_minute:
                if time_diff <= 120_000 and (sim >= 0.45 or either_generic):
                    is_dup = True
            else:
                # 至少有一方只有日期精度：要求同日且商户高度匹配
                if same_day and sim >= 0.7:
                    is_dup = True

            if is_dup:
                matched_idx = idx
                break

        if matched_idx is None:
            merged.append(dict(cand))
        else:
            removed_dups += 1
            cur = merged[matched_idx]
            # 合并更丰富的信息
            if cur.get("time_precision") != "minute" and cand.get("time_precision") == "minute":
                cur["occurred_at"] = cand["occurred_at"]
                cur["time_precision"] = "minute"
            if (is_generic_merchant(cur["merchant"]) and not is_generic_merchant(cand["merchant"])) or (
                len(cand["merchant"]) > len(cur["merchant"]) and _merchant_similarity(cur["merchant"], cand["merchant"]) >= 0.6
            ):
                cur["merchant"] = cand["merchant"]
            if not cur.get("payment_method") and cand.get("payment_method"):
                cur["payment_method"] = cand["payment_method"]
            if cur.get("channel") == "manual" and cand.get("channel") != "manual":
                cur["channel"] = cand["channel"]
            if not cur.get("purpose") and cand.get("purpose"):
                cur["purpose"] = cand["purpose"]
            imgs = sorted(set(cur.get("source_images") or []) | set(cand.get("source_images") or []))
            cur["source_images"] = imgs
            cur["merged_count"] = int(cur.get("merged_count") or 1) + int(cand.get("merged_count") or 1)

    merged.sort(key=lambda x: int(x["occurred_at"]), reverse=True)
    return merged, removed_dups


def compare_candidates_with_ledger(
    db: Database,
    candidates: List[Dict[str, Any]],
    owner: str = "me",
    user_id: int = 1,
) -> List[Dict[str, Any]]:
    """
    将去重后的导入候选列表与软件内现有历史账单逐条比对：
    - new: 软件内无对应记录，默认建议导入 (insert)
    - identical: 软件内已有完全一致的记录，默认跳过 (skip)
    - conflict: 软件内存在疑似同一笔但字段有差异的记录，附上双版本详情与 diff_fields，交由用户决定保留哪个版本！
    """
    if not candidates:
        return []

    min_ts = min(int(c["occurred_at"]) for c in candidates) - 36 * 3600 * 1000
    max_ts = max(int(c["occurred_at"]) for c in candidates) + 36 * 3600 * 1000

    with db.connection() as conn:
        rows = conn.execute(
            """
            SELECT * FROM transactions
            WHERE user_id = ? AND owner = ? AND occurred_at BETWEEN ? AND ?
            ORDER BY occurred_at DESC
            """,
            (user_id, owner, min_ts, max_ts),
        ).fetchall()
    existing_txs = [db.row_to_tx(r) for r in rows]

    used_existing_ids: set[int] = set()
    preview_items: List[Dict[str, Any]] = []

    for idx, cand in enumerate(candidates):
        cand_ts = int(cand["occurred_at"])
        cand_cents = int(cand["amount_cents"])
        cand_day = _day_key_shanghai(cand_ts)
        cand_prec = cand.get("time_precision") or "minute"

        best_tx: Optional[Dict[str, Any]] = None
        best_score = -1.0

        for tx in existing_txs:
            tx_id = int(tx["id"])
            if tx_id in used_existing_ids:
                continue
            if int(tx["amount_cents"]) != cand_cents:
                continue

            time_diff = abs(int(tx["occurred_at"]) - cand_ts)
            same_day = _day_key_shanghai(int(tx["occurred_at"])) == cand_day
            sim = _merchant_similarity(tx["merchant"], cand["merchant"])
            either_generic = is_generic_merchant(tx["merchant"]) or is_generic_merchant(cand["merchant"])

            # 命中疑似同一笔的判定条件：
            # 1) 精确时间相差 <= 3 分钟（同金额即视为同一笔，哪怕商户/方向/分类不同 -> 触发冲突给用户决策）
            # 2) 同日且商户相似（如导入截图只有日期无时分，或存在手工补记时间偏差）
            if cand_prec == "minute" and time_diff <= 180_000:
                score = 100.0 + sim * 10.0 - (time_diff / 60000.0)
            elif same_day and (sim >= 0.55 or (cand_prec == "day" and either_generic)):
                score = 50.0 + sim * 20.0
            else:
                continue

            if score > best_score:
                best_score = score
                best_tx = tx

        item_key = f"imp_{idx + 1}_{uuid.uuid4().hex[:6]}"
        if best_tx is None:
            preview_items.append(
                {
                    "item_key": item_key,
                    "status": "new",
                    "default_action": "insert",
                    "diff_fields": [],
                    "imported": cand,
                    "existing": None,
                }
            )
            continue

        used_existing_ids.add(int(best_tx["id"]))

        diff_fields: List[str] = []
        if best_tx["direction"] != cand["direction"]:
            diff_fields.append("direction")
        if _normalize_merchant(best_tx["merchant"]) != _normalize_merchant(cand["merchant"]):
            diff_fields.append("merchant")
        if (best_tx.get("category") or "") != (cand.get("category") or ""):
            diff_fields.append("category")
        if (
            (cand.get("payment_method") or "").strip()
            and (best_tx.get("payment_method") or "").strip()
            and (best_tx.get("payment_method") or "").strip() != (cand.get("payment_method") or "").strip()
        ):
            diff_fields.append("payment_method")
        if cand_prec == "minute" and abs(int(best_tx["occurred_at"]) - cand_ts) > 120_000:
            diff_fields.append("occurred_at")

        existing_snapshot = {
            "id": int(best_tx["id"]),
            "merchant": best_tx["merchant"],
            "amount_cents": int(best_tx["amount_cents"]),
            "direction": best_tx["direction"],
            "occurred_at": int(best_tx["occurred_at"]),
            "channel": best_tx["channel"],
            "payment_method": best_tx.get("payment_method") or "",
            "category": best_tx.get("category") or "其他",
            "purpose": best_tx.get("purpose") or "",
            "owner": best_tx.get("owner") or owner,
        }

        if not diff_fields:
            preview_items.append(
                {
                    "item_key": item_key,
                    "status": "identical",
                    "default_action": "skip",
                    "diff_fields": [],
                    "imported": cand,
                    "existing": existing_snapshot,
                }
            )
        else:
            preview_items.append(
                {
                    "item_key": item_key,
                    "status": "conflict",
                    "default_action": "keep_existing",
                    "diff_fields": diff_fields,
                    "imported": cand,
                    "existing": existing_snapshot,
                }
            )

    return preview_items


def commit_history_import_decisions(
    db: Database,
    decisions: List[Dict[str, Any]],
    owner: str = "me",
    user_id: int = 1,
) -> Dict[str, Any]:
    """
    按用户最终决策批量写入历史账单（insert / overwrite / skip），
    同时在同一事务内持久化导入批次快照（新增 ID 列表 + 覆盖前完整旧记录快照），支持一键无损撤回。
    """
    inserted = 0
    overwritten = 0
    skipped = 0
    total_amount_cents = 0
    inserted_tx_ids: List[int] = []
    overwritten_snapshots: List[Dict[str, Any]] = []
    sample_merchants: List[str] = []
    now_ms = int(time.time() * 1000)
    batch_key = f"impb_{now_ms}_{uuid.uuid4().hex[:6]}"
    batch_id: Optional[int] = None

    with db.connection() as conn:
        for dec in decisions:
            action = str(dec.get("action") or "skip").strip().lower()
            if action in ("skip", "keep_existing"):
                skipped += 1
                continue

            merchant = str(dec.get("merchant") or "").strip()[:64] or "历史导入"
            amount_cents = int(dec.get("amount_cents") or 0)
            if amount_cents <= 0:
                skipped += 1
                continue
            direction = "income" if str(dec.get("direction") or "") == "income" else "expense"
            occurred_at = int(dec.get("occurred_at") or now_ms)
            channel = str(dec.get("channel") or "manual").strip() or "manual"
            payment_method = str(dec.get("payment_method") or "").strip()[:48]
            category = str(dec.get("category") or "其他").strip() or "其他"
            purpose = str(dec.get("purpose") or "").strip()[:80]
            item_owner = "custody" if str(dec.get("owner") or owner) == "custody" else "me"

            if action in ("overwrite", "use_imported"):
                existing_id = dec.get("existing_id")
                if existing_id is None:
                    skipped += 1
                    continue
                row = conn.execute(
                    """
                    SELECT id, occurred_at, amount_cents, direction, channel,
                           payment_method, merchant, category, purpose,
                           purpose_source, owner, updated_at
                    FROM transactions
                    WHERE id = ? AND user_id = ? AND is_deleted = 0
                    """,
                    (int(existing_id), user_id),
                ).fetchone()
                if not row:
                    skipped += 1
                    continue
                overwritten_snapshots.append(
                    {
                        "id": int(row["id"]),
                        "occurred_at": int(row["occurred_at"]),
                        "amount_cents": int(row["amount_cents"]),
                        "direction": str(row["direction"]),
                        "channel": str(row["channel"]),
                        "payment_method": str(row["payment_method"] or ""),
                        "merchant": str(row["merchant"] or ""),
                        "category": str(row["category"] or "其他"),
                        "purpose": str(row["purpose"] or ""),
                        "purpose_source": str(row["purpose_source"] or "auto"),
                        "owner": str(row["owner"] or "me"),
                        "updated_at": int(row["updated_at"]),
                    }
                )
                conn.execute(
                    """
                    UPDATE transactions
                    SET occurred_at = ?, amount_cents = ?, direction = ?, channel = ?,
                        payment_method = ?, merchant = ?, category = ?, purpose = ?,
                        purpose_source = 'import', owner = ?, updated_at = ?
                    WHERE id = ? AND user_id = ?
                    """,
                    (
                        occurred_at,
                        amount_cents,
                        direction,
                        channel,
                        payment_method,
                        merchant,
                        category,
                        purpose,
                        item_owner,
                        now_ms,
                        int(existing_id),
                        user_id,
                    ),
                )
                overwritten += 1
                total_amount_cents += amount_cents
                if len(sample_merchants) < 4 and merchant not in sample_merchants:
                    sample_merchants.append(merchant)
            elif action in ("insert", "keep_both"):
                ceid = f"import-{user_id}-{occurred_at}-{amount_cents}-{uuid.uuid4().hex[:8]}"
                cur = conn.execute(
                    """
                    INSERT INTO transactions (
                        user_id, client_event_id, occurred_at, amount_cents, direction,
                        channel, payment_method, card_last4, merchant, category,
                        purpose, purpose_source, device_name, raw_text, merged_sources,
                        owner, tx_kind, reimburse_status, reimburse_amount_cents,
                        reimburse_note, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, '', ?, ?, ?, 'import', '历史截图导入', '', ?, ?, 'normal', 'none', 0, '', ?, ?)
                    """,
                    (
                        user_id,
                        ceid,
                        occurred_at,
                        amount_cents,
                        direction,
                        channel,
                        payment_method,
                        merchant,
                        category,
                        purpose,
                        json.dumps([f"import:{channel}"], ensure_ascii=False),
                        item_owner,
                        now_ms,
                        now_ms,
                    ),
                )
                if cur.lastrowid is not None:
                    inserted_tx_ids.append(int(cur.lastrowid))
                inserted += 1
                total_amount_cents += amount_cents
                if len(sample_merchants) < 4 and merchant not in sample_merchants:
                    sample_merchants.append(merchant)
            else:
                skipped += 1

        if inserted > 0 or overwritten > 0:
            bcur = conn.execute(
                """
                INSERT INTO import_batches (
                    user_id, batch_key, owner, inserted_count, overwritten_count, skipped_count,
                    total_amount_cents, sample_merchants_json, inserted_tx_ids_json,
                    overwritten_snapshots_json, is_reverted, reverted_at, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?)
                """,
                (
                    user_id,
                    batch_key,
                    "custody" if owner == "custody" else "me",
                    inserted,
                    overwritten,
                    skipped,
                    total_amount_cents,
                    json.dumps(sample_merchants, ensure_ascii=False),
                    json.dumps(inserted_tx_ids),
                    json.dumps(overwritten_snapshots, ensure_ascii=False),
                    now_ms,
                ),
            )
            batch_id = int(bcur.lastrowid) if bcur.lastrowid is not None else None

    return {
        "inserted": inserted,
        "overwritten": overwritten,
        "skipped": skipped,
        "batch_id": batch_id,
        "batch_key": batch_key if batch_id is not None else "",
    }


def list_import_batches(
    db: Database,
    user_id: int = 1,
    limit: int = 30,
) -> List[Dict[str, Any]]:
    """
    列出当前用户的手动历史导入批次（按时间倒序），并自动识别升级前遗留的旧版历史导入记录作为可撤回批次。
    """
    batches: List[Dict[str, Any]] = []
    tracked_tx_ids: set[int] = set()

    with db.connection() as conn:
        rows = conn.execute(
            """
            SELECT * FROM import_batches
            WHERE user_id = ?
            ORDER BY created_at DESC
            LIMIT ?
            """,
            (user_id, max(1, min(limit, 100))),
        ).fetchall()

        for row in rows:
            ins_ids = json.loads(row["inserted_tx_ids_json"] or "[]")
            ov_snaps = json.loads(row["overwritten_snapshots_json"] or "[]")
            samples = json.loads(row["sample_merchants_json"] or "[]")
            for tid in ins_ids:
                tracked_tx_ids.add(int(tid))

            active_inserted = 0
            if ins_ids and not int(row["is_reverted"]):
                placeholders = ",".join("?" for _ in ins_ids)
                cnt_row = conn.execute(
                    f"SELECT COUNT(*) FROM transactions WHERE user_id = ? AND is_deleted = 0 AND id IN ({placeholders})",
                    [user_id, *[int(x) for x in ins_ids]],
                ).fetchone()
                active_inserted = int(cnt_row[0]) if cnt_row else 0

            is_reverted = bool(int(row["is_reverted"]))
            batches.append(
                {
                    "id": int(row["id"]),
                    "batch_key": str(row["batch_key"]),
                    "owner": str(row["owner"] or "me"),
                    "inserted_count": int(row["inserted_count"]),
                    "active_inserted_count": active_inserted,
                    "overwritten_count": int(row["overwritten_count"]),
                    "skipped_count": int(row["skipped_count"]),
                    "total_amount_cents": int(row["total_amount_cents"]),
                    "sample_merchants": [str(m) for m in samples if str(m).strip()][:4],
                    "is_reverted": is_reverted,
                    "reverted_at": int(row["reverted_at"] or 0),
                    "created_at": int(row["created_at"]),
                    "is_legacy": False,
                    "can_rollback": (not is_reverted) and (active_inserted > 0 or len(ov_snaps) > 0),
                }
            )

        # 自动发现旧版（升级 v2.2.0 前）手动历史截图导入但未写入 import_batches 表的有效记录，按提交时间聚合为可撤回批次
        legacy_rows = conn.execute(
            """
            SELECT id, owner, merchant, amount_cents, created_at
            FROM transactions
            WHERE user_id = ?
              AND is_deleted = 0
              AND (client_event_id LIKE 'import-%' OR device_name = '历史截图导入')
            ORDER BY created_at DESC
            LIMIT 500
            """,
            (user_id,),
        ).fetchall()

        legacy_groups: List[List[sqlite3.Row]] = []
        for lr in legacy_rows:
            tid = int(lr["id"])
            if tid in tracked_tx_ids:
                continue
            ts = int(lr["created_at"])
            if legacy_groups and abs(int(legacy_groups[-1][-1]["created_at"]) - ts) <= 10_000:
                legacy_groups[-1].append(lr)
            else:
                legacy_groups.append([lr])

        for grp in legacy_groups:
            min_ts = min(int(r["created_at"]) for r in grp)
            max_ts = max(int(r["created_at"]) for r in grp)
            owners = {str(r["owner"] or "me") for r in grp}
            grp_owner = next(iter(owners)) if len(owners) == 1 else "me"
            samples_leg: List[str] = []
            tot_cents = 0
            for r in grp:
                tot_cents += int(r["amount_cents"] or 0)
                m = str(r["merchant"] or "").strip()
                if m and m not in samples_leg and len(samples_leg) < 4:
                    samples_leg.append(m)
            batches.append(
                {
                    "id": -max_ts,
                    "batch_key": f"legacy_{min_ts}_{max_ts}",
                    "owner": grp_owner,
                    "inserted_count": len(grp),
                    "active_inserted_count": len(grp),
                    "overwritten_count": 0,
                    "skipped_count": 0,
                    "total_amount_cents": tot_cents,
                    "sample_merchants": samples_leg,
                    "is_reverted": False,
                    "reverted_at": 0,
                    "created_at": max_ts,
                    "is_legacy": True,
                    "can_rollback": True,
                }
            )

    batches.sort(key=lambda x: int(x["created_at"]), reverse=True)
    return batches[:limit]


def rollback_import_batch(
    db: Database,
    batch_key: str,
    user_id: int = 1,
) -> Dict[str, Any]:
    """
    原子撤回指定批次的手动历史导入：
    - 软删除该批次新增的所有交易；
    - 无损恢复该批次覆盖的所有旧交易至导入前原貌；
    - 兼容旧版（v2.2.0 之前）历史截图导入批次撤回。
    """
    clean_key = (batch_key or "").strip()
    if not clean_key:
        raise ValueError("批次标识不能为空")
    now_ms = int(time.time() * 1000)

    # 分支 1：兼容旧版历史导入虚拟批次 legacy_<min_ts>_<max_ts>
    leg_m = re.match(r"^legacy_(\d+)_(\d+)$", clean_key)
    if leg_m:
        min_ts = int(leg_m.group(1))
        max_ts = int(leg_m.group(2))
        if min_ts > max_ts or (max_ts - min_ts) > 600_000:
            raise ValueError("无效的历史批次时间区间")
        with db.connection() as conn:
            # 排除已被真实批次追踪的 ID，防止误删
            tracked_ids: set[int] = set()
            for br in conn.execute(
                "SELECT inserted_tx_ids_json FROM import_batches WHERE user_id = ?",
                (user_id,),
            ).fetchall():
                for tid in json.loads(br["inserted_tx_ids_json"] or "[]"):
                    tracked_ids.add(int(tid))

            cand_rows = conn.execute(
                """
                SELECT id FROM transactions
                WHERE user_id = ?
                  AND is_deleted = 0
                  AND created_at >= ? AND created_at <= ?
                  AND (client_event_id LIKE 'import-%' OR device_name = '历史截图导入')
                """,
                (user_id, min_ts, max_ts),
            ).fetchall()
            target_ids = [int(r["id"]) for r in cand_rows if int(r["id"]) not in tracked_ids]
            if not target_ids:
                raise LookupError("未找到可撤回的旧版导入记录（可能已撤回或删除）")
            deleted_inserted = 0
            for tid in target_ids:
                cur = conn.execute(
                    "UPDATE transactions SET is_deleted = 1, updated_at = ? WHERE id = ? AND user_id = ? AND is_deleted = 0",
                    (now_ms, tid, user_id),
                )
                deleted_inserted += int(cur.rowcount or 0)
        return {
            "batch_key": clean_key,
            "deleted_inserted": deleted_inserted,
            "restored_overwritten": 0,
            "is_legacy": True,
        }

    # 分支 2：标准导入批次（按 batch_key 或数字 ID 查询）
    with db.connection() as conn:
        if clean_key.isdigit():
            row = conn.execute(
                "SELECT * FROM import_batches WHERE id = ? AND user_id = ?",
                (int(clean_key), user_id),
            ).fetchone()
        else:
            row = conn.execute(
                "SELECT * FROM import_batches WHERE batch_key = ? AND user_id = ?",
                (clean_key, user_id),
            ).fetchone()

        if not row:
            raise LookupError("导入批次不存在")
        if int(row["is_reverted"]):
            raise ValueError("该批导入已经撤回，无需重复操作")

        ins_ids = [int(x) for x in json.loads(row["inserted_tx_ids_json"] or "[]")]
        ov_snaps = json.loads(row["overwritten_snapshots_json"] or "[]")

        deleted_inserted = 0
        for tid in ins_ids:
            cur = conn.execute(
                "UPDATE transactions SET is_deleted = 1, updated_at = ? WHERE id = ? AND user_id = ? AND is_deleted = 0",
                (now_ms, tid, user_id),
            )
            deleted_inserted += int(cur.rowcount or 0)

        restored_overwritten = 0
        for snap in ov_snaps:
            if not isinstance(snap, dict) or snap.get("id") is None:
                continue
            cur = conn.execute(
                """
                UPDATE transactions
                SET occurred_at = ?, amount_cents = ?, direction = ?, channel = ?,
                    payment_method = ?, merchant = ?, category = ?, purpose = ?,
                    purpose_source = ?, owner = ?, updated_at = ?
                WHERE id = ? AND user_id = ? AND is_deleted = 0
                """,
                (
                    int(snap["occurred_at"]),
                    int(snap["amount_cents"]),
                    str(snap["direction"]),
                    str(snap["channel"]),
                    str(snap.get("payment_method") or ""),
                    str(snap.get("merchant") or ""),
                    str(snap.get("category") or "其他"),
                    str(snap.get("purpose") or ""),
                    str(snap.get("purpose_source") or "auto"),
                    str(snap.get("owner") or "me"),
                    now_ms,
                    int(snap["id"]),
                    user_id,
                ),
            )
            restored_overwritten += int(cur.rowcount or 0)

        conn.execute(
            "UPDATE import_batches SET is_reverted = 1, reverted_at = ? WHERE id = ? AND user_id = ?",
            (now_ms, int(row["id"]), user_id),
        )

    return {
        "batch_id": int(row["id"]),
        "batch_key": str(row["batch_key"]),
        "deleted_inserted": deleted_inserted,
        "restored_overwritten": restored_overwritten,
        "is_legacy": False,
    }
