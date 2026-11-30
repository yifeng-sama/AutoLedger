from __future__ import annotations

import datetime as dt
import html
import ipaddress
import json
import re
import socket
import statistics
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import quote_plus, urlparse

import httpx

from .classifier import VALID_CATEGORIES
from .qq_bot import TZ_SHANGHAI

SUBSCRIPTION_VISION_SYSTEM_PROMPT = """你是一位精准的中国与海外手机App会员订阅截图识别专家。请仔细查看用户上传的会员/订阅页面截图，结合视觉布局、图标、配色与文字，提取会员续费信息，并严格返回合法 JSON 对象（不要 markdown 代码块，不要多余解释）。

必须严格遵守以下识别规则：
1. **服务名称 (name)**：结合页面文字与 App 视觉特征给出简洁标准名。
   - 例如黑底红字「管理订阅 / 你的订阅 / 个人(1个月) ¥12 / 家庭 ¥20 / 大学生 ¥7 / 取消订阅」即使画面没写品牌名，也应识别为「Apple Music 个人版」。
   - 「SVIP 5 / 10T大空间 / 10万转存 / 度小满 / 一刻相册」是「百度网盘SVIP」，绝不能被底部的“网易云音乐8元券”“百度地图打车券”广告带偏。
   - 「88VIP生活卡 / 88VIP会员中心」是「淘宝88VIP」；「PLUS会员 / 年卡」是「京东PLUS会员」；「大会员」是「B站大会员」；「我的骑行卡 / 单车时长卡」是「共享单车骑行卡」。
2. **到期日期 (expire_date, 格式 YYYY-MM-DD)**：
   - 两位年份必须补全为 20XX（如 `27.09.04到期` -> `2027-09-04`）。
   - 严格忽略标记为「已过期」的历史卡片，以及促销活动倒计时（如 `大促年卡仅剩7天`、`23:59:43后失效`）。
   - 若页面有「当前生效卡（如有效期 2026-11-28）」且下方还有「待生效 / 前置卡用完后自动生效（如 30天）」的叠加卡，请将到期日推算为加上待生效天数后的最终到期日（如 `2026-12-28`），并在 `note` 里注明「当前卡2026-11-28到期+待生效30天卡」。
3. **续费价格 (amount_cents 单位分 & price_found 布尔值)**：
   - 若页面同时有首年/大促折扣价与正常自动续费价（如 `¥148` 下方写了 `每年按168元自动续费`），**必须提取下次实际续费价 `16800`**，在 note 说明首年优惠价。
   - 若是单选列表（如 Apple Music 管理订阅），**只取当前被红点/勾选框选中的那一项价格**（如 ¥12.00 -> `1200`）。
   - **严格忽略所有无关金额**：如「本期已省65.25元」「外卖券18元」「打车券100元」「券后价¥42.76」「一键领102元」「1元秒周边」「联合会员¥268」「立减¥85」。
   - 若截图根本没有标明该会员的续费价格（例如 百度网盘我的会员、京东PLUS首页、淘宝88VIP首页、骑行卡页），**必须输出 `"amount_cents": 0, "price_found": false`**，切勿瞎编或抓优惠券价格！
4. **续费周期 (billing_cycle)**：仅限 `monthly` / `quarterly` / `yearly` / `once`。年卡/连续包年选 `yearly`，月卡/1个月/30天时长卡选 `monthly`。
5. **续费方式提示 (renew_mode_hint)**：
   - 画面明确写明“将于某日续期 + 取消订阅 / 已开启自动续费 / 签约中”填 `auto`；
   - 画面明确写明“已关闭自动续费 / 单次时长卡”填 `manual`；
   - 画面只是会员中心首页或未开通确认页、无法确定用户当前是否开了自动续费，填 `unknown`（前端会询问用户选择自动或手动续费）。

严格返回以下 JSON 格式：
{
  "name": "淘宝88VIP",
  "expire_date": "2027-03-06",
  "amount_cents": 0,
  "price_found": false,
  "billing_cycle": "yearly",
  "renew_mode_hint": "unknown",
  "category": "购物",
  "note": "88VIP生活卡"
}"""


# 2026 国内主流会员官方常规续费价参考表（联网抓取失败或被搜索限流时的可靠预估兜底）
# 格式: (关键词列表, 默认分类, {cycle: 价格(分)}, 说明)
CURATED_PRICE_TABLE: List[Tuple[List[str], str, Dict[str, int], str]] = [
    (["88vip", "淘宝88"], "购物", {"yearly": 8800, "monthly": 800}, "淘宝88VIP官方年费约¥88/年"),
    (["京东plus", "plus会员"], "购物", {"yearly": 9900, "monthly": 1000}, "京东PLUS年卡常规续费约¥99/年"),
    (["百度网盘", "svip"], "数码", {"yearly": 18800, "quarterly": 5300, "monthly": 1900}, "百度网盘SVIP连续包年约¥188/年、包月约¥19/月"),
    (["b站", "哔哩哔哩", "bilibili", "大会员"], "娱乐", {"yearly": 16800, "quarterly": 4500, "monthly": 1500}, "B站大会员连续包年约¥168/年、包月约¥15/月"),
    (["apple music", "苹果音乐"], "娱乐", {"monthly": 1200, "yearly": 12000}, "Apple Music国区个人版¥12/月"),
    (["骑行卡", "单车", "哈啰", "美团单车", "青桔"], "交通", {"monthly": 1690, "quarterly": 4500, "once": 1690}, "共享单车30天畅骑卡常规价约¥16.9/月"),
    (["爱奇艺"], "娱乐", {"monthly": 2500, "quarterly": 6800, "yearly": 23800}, "爱奇艺黄金VIP连续包月约¥25/月"),
    (["腾讯视频"], "娱乐", {"monthly": 2500, "quarterly": 6800, "yearly": 23800}, "腾讯视频VIP连续包月约¥25/月"),
    (["优酷"], "娱乐", {"monthly": 2500, "quarterly": 6800, "yearly": 22800}, "优酷VIP连续包月约¥25/月"),
    (["芒果tv", "芒果"], "娱乐", {"monthly": 2200, "quarterly": 5800, "yearly": 21800}, "芒果TV连续包月约¥22/月"),
    (["qq音乐", "绿钻"], "娱乐", {"monthly": 1500, "quarterly": 4500, "yearly": 15800}, "QQ音乐绿钻连续包月约¥15/月"),
    (["网易云", "黑胶"], "娱乐", {"monthly": 1500, "quarterly": 4500, "yearly": 15800}, "网易云黑胶VIP连续包月约¥15/月"),
    (["夸克"], "数码", {"monthly": 1980, "quarterly": 5500, "yearly": 19800}, "夸克网盘SVIP连续包月约¥19.8/月"),
    (["阿里云盘"], "数码", {"monthly": 2500, "yearly": 23800}, "阿里云盘SVIP连续包月约¥25/月"),
    (["icloud"], "数码", {"monthly": 2100, "yearly": 25200}, "iCloud+ 200GB国区¥21/月"),
    (["wps"], "学习", {"monthly": 1500, "yearly": 14800}, "WPS超级会员连续包年约¥148/年"),
    (["美团神会员", "美团会员"], "餐饮", {"monthly": 1500}, "美团神会员月卡约¥15/月"),
    (["饿了么", "吃货卡"], "餐饮", {"monthly": 1500}, "饿了么吃货卡月卡约¥15/月"),
    (["知乎", "盐选"], "学习", {"monthly": 1900, "yearly": 19800}, "知乎盐选会员连续包月约¥19/月"),
    (["微信读书"], "学习", {"monthly": 1900, "yearly": 16800}, "微信读书付费会员连续包月约¥19/月"),
    (["chatgpt", "openai"], "数码", {"monthly": 14500}, "ChatGPT Plus $20/月（约¥145/月）"),
    (["claude"], "数码", {"monthly": 14500}, "Claude Pro $20/月（约¥145/月）"),
    (["gemini", "google ai"], "数码", {"monthly": 14500}, "Google AI Pro $19.99/月（约¥145/月）"),
    (["youtube"], "娱乐", {"monthly": 3000, "yearly": 30000}, "YouTube Premium参考价约¥30/月"),
    (["spotify"], "娱乐", {"monthly": 2500}, "Spotify Premium参考价约¥25/月"),
    (["迅雷"], "数码", {"monthly": 2500, "yearly": 24800}, "迅雷超级会员连续包月约¥25/月"),
]


def validate_public_https_url(raw_url: str) -> str:
    """
    SSRF 防护：校验客户端自定义大模型 API 地址必须为公网 HTTPS 地址，
    禁止环回、内网私有段、链路本地及云厂商元数据地址（如 100.100.100.200 / 169.254.169.254）。
    """
    url = (raw_url or "").strip()
    if not url:
        return ""
    parsed = urlparse(url)
    if parsed.scheme.lower() != "https" or not parsed.hostname:
        raise ValueError("自定义 API 地址必须使用 https:// 公网域名")
    host = parsed.hostname.strip().lower()
    if host in ("localhost", "localhost.localdomain") or host.endswith((".local", ".internal", ".lan")):
        raise ValueError("禁止指向本地或内网域名")

    def _check_ip(ip_str: str) -> None:
        ip = ipaddress.ip_address(ip_str)
        # 显式拦截云厂商元数据 CGNAT 段 100.64.0.0/10 以及所有非公网地址
        cgnat = ipaddress.ip_network("100.64.0.0/10")
        if (
            not ip.is_global
            or ip.is_private
            or ip.is_loopback
            or ip.is_link_local
            or ip.is_multicast
            or ip.is_reserved
            or (isinstance(ip, ipaddress.IPv4Address) and ip in cgnat)
        ):
            raise ValueError("禁止指向内网、环回或云元数据 IP 地址")

    try:
        _check_ip(host)
    except ValueError as exc:
        # 若 host 本身就是非公网 IP 字面量，直接抛出；若只是普通域名则继续做 DNS 解析校验
        try:
            ipaddress.ip_address(host)
            raise exc
        except ValueError:
            pass
        try:
            infos = socket.getaddrinfo(host, parsed.port or 443, type=socket.SOCK_STREAM)
        except Exception as dns_exc:
            raise ValueError("自定义 API 域名解析失败") from dns_exc
        if not infos:
            raise ValueError("自定义 API 域名未返回有效公网地址")
        for info in infos:
            _check_ip(info[4][0])

    return url.rstrip("/")


def _normalize_chat_url(base_url: str) -> str:
    b = (base_url or "https://api.deepseek.com/v1").strip().rstrip("/")
    if b.endswith("/chat/completions"):
        return b
    return f"{b}/chat/completions"


def _normalize_date_str(raw: str, today: dt.date | None = None) -> str:
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    s = (raw or "").strip()
    m = re.search(r"(20\d{2})\s*[-./年]\s*(\d{1,2})\s*[-./月]\s*(\d{1,2})", s)
    if m:
        y, mo, d = int(m.group(1)), int(m.group(2)), int(m.group(3))
        if 1 <= mo <= 12 and 1 <= d <= 31:
            try:
                return dt.date(y, mo, min(d, 28 if mo == 2 else (30 if mo in (4, 6, 9, 11) else 31))).strftime("%Y-%m-%d")
            except Exception:
                pass
    # 两位年份如 27.09.04
    m2 = re.search(r"(?<!\d)(\d{2})\s*[-./年]\s*(\d{1,2})\s*[-./月]\s*(\d{1,2})", s)
    if m2:
        y, mo, d = 2000 + int(m2.group(1)), int(m2.group(2)), int(m2.group(3))
        if 2024 <= y <= 2040 and 1 <= mo <= 12 and 1 <= d <= 31:
            try:
                return dt.date(y, mo, min(d, 28 if mo == 2 else (30 if mo in (4, 6, 9, 11) else 31))).strftime("%Y-%m-%d")
            except Exception:
                pass
    return (ref + dt.timedelta(days=30)).strftime("%Y-%m-%d")


def lookup_curated_price(name: str, billing_cycle: str) -> Tuple[int, str]:
    lower = (name or "").lower()
    cycle = billing_cycle if billing_cycle in ("monthly", "quarterly", "yearly", "once") else "monthly"
    for keywords, _cat, prices, desc in CURATED_PRICE_TABLE:
        if any(kw in lower for kw in keywords):
            if cycle in prices:
                return prices[cycle], f"参考官价预估 · {desc}"
            # 按周期折算
            if "yearly" in prices and cycle == "monthly":
                return max(500, prices["yearly"] // 12), f"参考官价预估 · {desc}"
            if "monthly" in prices and cycle == "yearly":
                return prices["monthly"] * 10, f"参考官价预估 · {desc}"
            if "monthly" in prices and cycle == "quarterly":
                return prices["monthly"] * 3, f"参考官价预估 · {desc}"
            first_val = next(iter(prices.values()))
            return first_val, f"参考官价预估 · {desc}"
    return 0, ""


async def _fetch_web_price_snippets(name: str, billing_cycle: str) -> List[str]:
    cycle_cn = {
        "monthly": "连续包月 价格",
        "quarterly": "连续包季 价格",
        "yearly": "连续包年 年卡 价格",
        "once": "月卡 价格",
    }.get(billing_cycle, "续费价格")
    query = f"{name} {cycle_cn} 多少钱"
    headers = {
        "User-Agent": (
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        ),
        "Accept-Language": "zh-CN,zh;q=0.9",
    }
    snippets: List[str] = []
    urls = [
        f"https://cn.bing.com/search?q={quote_plus(query)}",
        f"https://html.duckduckgo.com/html/?q={quote_plus(query)}",
    ]
    async with httpx.AsyncClient(timeout=5.0, follow_redirects=True) as client:
        for url in urls:
            try:
                resp = await client.get(url, headers=headers)
                if resp.status_code != 200 or not resp.text:
                    continue
                # 提取可见纯文本摘要，避免解析庞大 HTML
                cleaned = re.sub(r"<(script|style)[^>]*>.*?</\1>", " ", resp.text, flags=re.S | re.I)
                cleaned = re.sub(r"<[^>]+>", " ", cleaned)
                cleaned = html.unescape(re.sub(r"\s+", " ", cleaned))
                # 截取包含价格数字和会员关键词的上下文片段
                for m in re.finditer(r"(.{0,35}(?:[¥￥]\s*\d+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?\s*元(?:/[月季年])?).{0,35})", cleaned):
                    seg = m.group(1).strip()
                    if any(k in seg for k in ("续费", "包月", "包年", "包季", "年卡", "月卡", "会员", "VIP", "PLUS", "88", "单车", "骑行", "每月", "每年")):
                        snippets.append(seg)
                    if len(snippets) >= 8:
                        break
                if snippets:
                    break
            except Exception:
                continue
    return snippets[:8]


async def estimate_subscription_price_online(
    name: str,
    billing_cycle: str,
    settings: Dict[str, Any],
    override_api_key: str = "",
    override_base_url: str = "",
    override_model: str = "",
) -> Dict[str, Any]:
    """
    当截屏没有标注续费价格时，先尝试联网抓取公开续费价（+ 若配置了 DeepSeek Flash 则总结搜索结果），
    抓不到时再降级至内置 2026 国内会员官价预估表，始终返回可读的预估结果。
    """
    snippets = await _fetch_web_price_snippets(name, billing_cycle)
    api_key = (override_api_key or settings.get("llm_api_key") or "").strip()
    base_url = (override_base_url or settings.get("llm_base_url") or "https://api.deepseek.com/v1").strip()
    model = (override_model or settings.get("llm_vision_model") or settings.get("llm_model") or "deepseek-flash").strip()

    cycle_cn = {"monthly": "每月/连续包月", "quarterly": "每季/连续包季", "yearly": "每年/连续包年", "once": "单次/月卡"}.get(
        billing_cycle, "每月"
    )

    # 1. 若有搜索摘要 + DeepSeek API Key，由 DeepSeek Flash 结合搜索摘要给出最准确的官方常规续费预估价
    if api_key and snippets:
        prompt = (
            f"请结合以下联网搜索摘要，估算「{name}」按「{cycle_cn}」的常规续费价格（人民币）。\n"
            f"搜索摘要：\n" + "\n".join(f"- {s}" for s in snippets[:6]) + "\n"
            '仅返回合法 JSON：{"amount_cents": 9900, "reason": "京东PLUS年卡常规续费约99元/年"}'
        )
        try:
            async with httpx.AsyncClient(timeout=8.0) as client:
                resp = await client.post(
                    _normalize_chat_url(base_url),
                    headers={"Authorization": f"Bearer {api_key}", "Content-Type": "application/json"},
                    json={
                        "model": model,
                        "temperature": 0.1,
                        "max_tokens": 120,
                        "response_format": {"type": "json_object"},
                        "messages": [
                            {"role": "system", "content": "只输出合法 JSON 对象，输出合理的人民币续费预估价格（单位分）。"},
                            {"role": "user", "content": prompt},
                        ],
                    },
                )
                resp.raise_for_status()
                content = resp.json()["choices"][0]["message"]["content"]
                parsed = json.loads(content)
                cents = int(parsed.get("amount_cents") or 0)
                reason = str(parsed.get("reason") or "").strip()[:80]
                if 300 <= cents <= 200000:
                    return {
                        "amount_cents": cents,
                        "amount_yuan": round(cents / 100.0, 2),
                        "price_estimated": True,
                        "price_source": f"联网抓取预估 · {reason or '搜索结果汇总'}",
                        "web_hit": True,
                    }
        except Exception:
            pass

    # 2. 若抓到了搜索摘要但没配置 Key，先看是否在知名会员库里（避免搜索噪音），否则取摘要里合理价格中位数
    curated_cents, curated_src = lookup_curated_price(name, billing_cycle)
    if snippets:
        extracted: List[float] = []
        min_y, max_y = (5.0, 60.0) if billing_cycle == "monthly" else ((25.0, 120.0) if billing_cycle == "quarterly" else (48.0, 400.0))
        for seg in snippets:
            for m in re.finditer(r"(?:[¥￥]\s*([0-9]+(?:\.\d{1,2})?)|([0-9]+(?:\.\d{1,2})?)\s*元)", seg):
                val_s = m.group(1) or m.group(2)
                try:
                    v = float(val_s)
                    if min_y <= v <= max_y:
                        extracted.append(v)
                except Exception:
                    pass
        if curated_cents > 0 and extracted:
            # 两者互相印证，若网页抓到的价与官价接近则采用网页抓取价
            med = statistics.median(extracted)
            med_cents = int(round(med * 100))
            if abs(med_cents - curated_cents) <= max(3000, int(curated_cents * 0.45)):
                return {
                    "amount_cents": med_cents,
                    "amount_yuan": round(med_cents / 100.0, 2),
                    "price_estimated": True,
                    "price_source": f"联网抓取预估（约¥{med:.2f}）",
                    "web_hit": True,
                }
        elif extracted:
            med = statistics.median(extracted)
            med_cents = int(round(med * 100))
            return {
                "amount_cents": med_cents,
                "amount_yuan": round(med_cents / 100.0, 2),
                "price_estimated": True,
                "price_source": f"联网抓取预估（约¥{med:.2f}）",
                "web_hit": True,
            }

    # 3. 已知会员官价库兜底
    if curated_cents > 0:
        return {
            "amount_cents": curated_cents,
            "amount_yuan": round(curated_cents / 100.0, 2),
            "price_estimated": True,
            "price_source": curated_src,
            "web_hit": False,
        }

    # 4. 若服务名非常冷门但配置了 DeepSeek Key，请 DeepSeek Flash 直接按常识预估
    if api_key:
        try:
            async with httpx.AsyncClient(timeout=7.0) as client:
                resp = await client.post(
                    _normalize_chat_url(base_url),
                    headers={"Authorization": f"Bearer {api_key}", "Content-Type": "application/json"},
                    json={
                        "model": model,
                        "temperature": 0.1,
                        "max_tokens": 100,
                        "response_format": {"type": "json_object"},
                        "messages": [
                            {"role": "system", "content": "只返回合法 JSON 对象。"},
                            {
                                "role": "user",
                                "content": f"估算会员「{name}」按「{cycle_cn}」的人民币常规续费价，不确定则返回0。JSON格式：{{\"amount_cents\": 1500, \"reason\": \"常规月卡参考价\"}}",
                            },
                        ],
                    },
                )
                resp.raise_for_status()
                parsed = json.loads(resp.json()["choices"][0]["message"]["content"])
                cents = int(parsed.get("amount_cents") or 0)
                if 300 <= cents <= 200000:
                    return {
                        "amount_cents": cents,
                        "amount_yuan": round(cents / 100.0, 2),
                        "price_estimated": True,
                        "price_source": f"AI预估 · {str(parsed.get('reason') or '参考价')[:50]}",
                        "web_hit": False,
                    }
        except Exception:
            pass

    return {
        "amount_cents": 0,
        "amount_yuan": 0.0,
        "price_estimated": True,
        "price_source": "暂未抓到公开价，可先留空或手填，下次实付后自动校准",
        "web_hit": False,
    }


def _fallback_parse_from_ocr_lines(ocr_lines: List[str]) -> Dict[str, Any]:
    cleaned = [line.strip() for raw in ocr_lines for line in str(raw).split("\n") if line.strip()]
    full = "\n".join(cleaned)
    lower = full.lower()
    today = dt.datetime.now(TZ_SHANGHAI).date()

    # 1. 服务名识别（优先识别页面主题，避免被底部广告误导）
    name = "未知会员"
    category = "娱乐"
    if "88vip" in lower:
        name, category = "淘宝88VIP", "购物"
    elif "plus会员" in lower or "京东plus" in lower or ("plus" in lower and "年卡" in full):
        name, category = "京东PLUS会员", "购物"
    elif any(k in lower for k in ("百度网盘", "10t大空间", "10万转存", "度小满", "一刻相册", "svip 5", "svip5")):
        name, category = "百度网盘SVIP", "数码"
    elif "骑行卡" in full or ("单车" in full and "时长卡" in full):
        name, category = "共享单车骑行卡", "交通"
    elif ("管理订阅" in full and "续期选项" in full) or ("apple music" in lower):
        name, category = "Apple Music", "娱乐"
    elif any(k in lower for k in ("大会员", "哔哩哔哩", "bilibili")):
        name, category = "B站大会员", "娱乐"
    else:
        for kws, cat, _prices, _desc in CURATED_PRICE_TABLE:
            if any(k in lower for k in kws):
                name = kws[0].upper() if kws[0].isascii() else kws[0]
                category = cat
                break

    # 2. 日期识别（支持 2 位年份、排除已过期）
    best_date: Optional[str] = None
    best_score = -999
    for idx, line in enumerate(cleaned):
        neighbor = " ".join(cleaned[max(0, idx - 1): min(len(cleaned), idx + 2)])
        if "已过期" in neighbor or re.search(r"(?<!\d)0\s*天", neighbor):
            continue
        score = 0
        if any(h in neighbor for h in ("到期", "有效", "续期", "至", "扣款")):
            score += 100
        if any(h in line for h in ("开通时间", "购买时间", "创建时间")):
            score -= 80
        for m in re.finditer(r"(20\d{2})\s*[-./年]\s*(\d{1,2})\s*[-./月]\s*(\d{1,2})", line):
            d_str = _normalize_date_str(m.group(0), today)
            if score > best_score or (score == best_score and (best_date is None or d_str > best_date)):
                best_score, best_date = score, d_str
        for m in re.finditer(r"(?<!\d)(\d{2})\s*[-./年]\s*(\d{1,2})\s*[-./月]\s*(\d{1,2})", line):
            if int(m.group(1)) >= 25:
                d_str = _normalize_date_str(m.group(0), today)
                if score > best_score or (score == best_score and (best_date is None or d_str > best_date)):
                    best_score, best_date = score, d_str

    note = ""
    # 检查叠加待生效卡（如 骑行卡 待生效 + 30天）：仅从包含「待生效/自动生效」及其紧邻上一行中提取天数
    if best_date and ("待生效" in full or "自动生效" in full):
        extra_days = 0
        for idx, line in enumerate(cleaned):
            if "待生效" in line or "自动生效" in line:
                ctx = " ".join(cleaned[max(0, idx - 2): idx + 1])
                m_days = re.search(r"(\d{1,3})\s*天", ctx)
                if m_days:
                    extra_days = int(m_days.group(1))
                    break
        if 1 <= extra_days <= 366:
            base_d = dt.date.fromisoformat(best_date)
            final_d = base_d + dt.timedelta(days=extra_days)
            note = f"当前卡{best_date}到期 + 待生效{extra_days}天卡"
            best_date = final_d.strftime("%Y-%m-%d")

    expire_date = best_date or (today + dt.timedelta(days=30)).strftime("%Y-%m-%d")

    # 3. 续费价识别（严格过滤券/已省/广告）
    amount_cents = 0
    price_found = False
    m_auto = re.search(r"每[年季月]按\s*([0-9]+(?:\.\d{1,2})?)\s*元\s*自动续费", full)
    if m_auto:
        amount_cents = int(round(float(m_auto.group(1)) * 100))
        price_found = True
    else:
        for line in cleaned:
            if any(bad in line for bad in ("已省", "原价", "立减", "优惠", "券", "秒周边", "一键领", "联合会员", "打车", "大促")):
                continue
            if any(good in line for good in ("续费", "续期", "包年", "包月", "包季", "个人", "/月", "/年")):
                m_p = re.search(r"[¥￥]\s*([0-9]+(?:\.\d{1,2})?)|([0-9]+(?:\.\d{1,2})?)\s*元", line)
                if m_p:
                    v = float(m_p.group(1) or m_p.group(2))
                    if 1.0 <= v <= 2000.0:
                        amount_cents = int(round(v * 100))
                        price_found = True
                        break

    # 4. 周期
    cycle = "monthly"
    if any(k in full for k in ("包年", "年卡", "每年", "/年", "88VIP", "PLUS")):
        cycle = "yearly"
    elif any(k in full for k in ("包季", "季卡", "每季", "/季")):
        cycle = "quarterly"

    # 5. 续费方式提示
    renew_hint = "unknown"
    if "取消订阅" in full or "续期" in full:
        renew_hint = "auto"
    elif "已关闭自动续费" in full or "骑行卡" in full:
        renew_hint = "manual"

    return {
        "name": name,
        "expire_date": expire_date,
        "amount_cents": amount_cents,
        "price_found": price_found,
        "billing_cycle": cycle,
        "renew_mode_hint": renew_hint,
        "category": category,
        "note": note,
        "recognized_by": "local_ocr_fallback",
    }


async def parse_subscription_screenshot(
    settings: Dict[str, Any],
    image_base64: str,
    mime_type: str = "image/jpeg",
    ocr_lines: Optional[List[str]] = None,
    client_api_key: str = "",
    client_base_url: str = "",
    client_model: str = "",
) -> Dict[str, Any]:
    """
    核心会员截屏识别流水线：
    1. 优先调用 DeepSeek Flash (`deepseek-flash`) 多模态视觉识图（支持直接看图识别 App 风格、勾选单选框、排除优惠券广告）；
    2. 未配置 Key 或外网不可达时，降级至升级版 OCR 规则解析；
    3. 若画面未标注续费价格 (`price_found == False` 或 `amount_cents == 0`)，自动联网抓取官方预估续费价并标记 `price_estimated = True`。
    """
    api_key = (settings.get("llm_api_key") or client_api_key or "").strip()
    base_url = (settings.get("llm_base_url") or client_base_url or "https://api.deepseek.com/v1").strip()
    model = (settings.get("llm_vision_model") or client_model or settings.get("llm_model") or "deepseek-flash").strip()
    today = dt.datetime.now(TZ_SHANGHAI).date()

    result: Optional[Dict[str, Any]] = None
    vision_error = ""

    b64_clean = (image_base64 or "").strip()
    if b64_clean.startswith("data:"):
        data_url = b64_clean
    elif b64_clean:
        safe_mime = mime_type if mime_type in ("image/jpeg", "image/png", "image/webp", "image/gif") else "image/jpeg"
        data_url = f"data:{safe_mime};base64,{b64_clean}"
    else:
        data_url = ""

    if api_key and data_url:
        user_text = f"今天日期是 {today.strftime('%Y-%m-%d')}。请精准识别这张会员订阅截图并输出 JSON。"
        if ocr_lines:
            ocr_snippet = " | ".join(s.strip() for s in ocr_lines[:20] if s.strip())[:500]
            if ocr_snippet:
                user_text += f"\n（本地辅助OCR文字仅供参考，请以图片视觉内容为准：{ocr_snippet}）"

        payload = {
            "model": model,
            "temperature": 0.1,
            "max_tokens": 450,
            "response_format": {"type": "json_object"},
            "messages": [
                {"role": "system", "content": SUBSCRIPTION_VISION_SYSTEM_PROMPT},
                {
                    "role": "user",
                    "content": [
                        {"type": "text", "text": user_text},
                        {"type": "image_url", "image_url": {"url": data_url, "detail": "high"}},
                    ],
                },
            ],
        }
        try:
            async with httpx.AsyncClient(timeout=22.0) as client:
                resp = await client.post(
                    _normalize_chat_url(base_url),
                    headers={
                        "Authorization": f"Bearer {api_key}",
                        "Content-Type": "application/json",
                    },
                    json=payload,
                )
                resp.raise_for_status()
                raw_content = resp.json()["choices"][0]["message"]["content"].strip()
            m = re.search(r"\{[\s\S]*\}", raw_content)
            parsed = json.loads(m.group(0) if m else raw_content)

            name = str(parsed.get("name") or "未知会员").strip()[:40] or "未知会员"
            expire_date = _normalize_date_str(str(parsed.get("expire_date") or ""), today)
            amount_cents = max(0, int(parsed.get("amount_cents") or 0))
            price_found = bool(parsed.get("price_found")) and amount_cents > 0
            cycle = str(parsed.get("billing_cycle") or "monthly").strip()
            if cycle not in ("monthly", "quarterly", "yearly", "once"):
                cycle = "monthly"
            renew_hint = str(parsed.get("renew_mode_hint") or "unknown").strip()
            if renew_hint not in ("auto", "manual", "unknown"):
                renew_hint = "unknown"
            cat = str(parsed.get("category") or "娱乐").strip()
            if cat not in VALID_CATEGORIES:
                cat = "娱乐"
            note = str(parsed.get("note") or "").strip()[:140]

            result = {
                "name": name,
                "expire_date": expire_date,
                "amount_cents": amount_cents if price_found else 0,
                "price_found": price_found,
                "billing_cycle": cycle,
                "renew_mode_hint": renew_hint,
                "category": cat,
                "note": note,
                "recognized_by": f"deepseek_vision ({model})",
            }
        except Exception as e:
            vision_error = str(e)[:120]

    if result is None:
        result = _fallback_parse_from_ocr_lines(ocr_lines or [])
        if vision_error:
            result["vision_error"] = vision_error

    # 若截屏未显示续费价 -> 自动联网抓取预估订阅费用！
    if not result.get("price_found") or int(result.get("amount_cents") or 0) <= 0:
        est = await estimate_subscription_price_online(
            name=result["name"],
            billing_cycle=result["billing_cycle"],
            settings=settings,
            override_api_key=client_api_key,
            override_base_url=client_base_url,
            override_model=client_model,
        )
        result["amount_cents"] = est["amount_cents"]
        result["amount_yuan"] = est["amount_yuan"]
        result["price_estimated"] = True
        result["price_source"] = est["price_source"]
    else:
        result["amount_yuan"] = round(int(result["amount_cents"]) / 100.0, 2)
        result["price_estimated"] = False
        result["price_source"] = "截屏直接识别"

    return result
