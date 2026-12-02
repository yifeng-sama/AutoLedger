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


SMART_SCREENSHOT_SYSTEM_PROMPT = """你是一位全能中文个人记账与生活信息截图识别专家。用户会随手把手机里的各种截图分享给你，它**不一定**是会员页面，可能是以下 4 种场景之一：
1. `pickup_sms`：快递取件码短信/驿站通知截图（菜鸟驿站、丰巢、兔喜、驿小哥、多多驿站、京东/顺丰/四通一达等含取件码、货架号、提货码、开箱码）。
2. `single_tx`：单笔消费/收款截图或单条银行动账短信截图（如单条工行/招行/建行/农行/中行/交行/信用卡扣款或入账短信、单笔微信/支付宝「支付成功」页或单笔「账单详情」页）。
3. `ledger_bills`：多笔账单列表截图或记账软件账本页面（如微信账单列表、支付宝账单列表、第三方记账 App 账本页、银行流水明细页，或包含 2 条及以上消费/入账记录的短信列表截图）。
4. `subscription`：会员订阅/连续包月/到期时间页面（如淘宝 88VIP、京东 PLUS、百度网盘 SVIP、B站大会员、Apple Music、骑行卡、宽带/云盘/视频音乐会员管理页）。

请先仔细看图并结合辅助 OCR 文字，精准判定 `scene`，再填写对应字段，严格只输出合法 JSON（不要 markdown 代码块、不要多余说明）：
- 若 `scene == "pickup_sms"`：提取图中所有未取快递取件码填入 `pickup_codes` 数组（每项含 `code`, `station`, `carrier`, `raw_text`）；严格忽略登录/支付验证码与手机号。
- 若 `scene == "single_tx"`：填写 `transaction`（`amount_cents` 整数分、`direction`: `"expense"` 或 `"income"`、`merchant`、`category` 限于 餐饮/交通/购物/娱乐/居家/学习/数码/医疗/人情/其他、`purpose`、`payment_method`、`channel`: `wechat/alipay/sms_icbc/sms_cmb/manual`、`occurred_time`: `"YYYY-MM-DD HH:MM"` 或 `""`）。注意：银行动账短信必须严格提取实际消费/支出/收入金额，**绝不能提取账户余额**！
- 若 `scene == "ledger_bills"`：填写 `bill_hint_count`（估计图中共有几笔独立账单，>=2），不需要逐条展开全部明细（系统会立刻转入专用多笔账本去重与冲突比对界面）。
- 若 `scene == "subscription"`：完整填写 `subscription`（字段与规则：两位年份补全为 20XX；忽略已过期与优惠券/已省/打车券金额；优先次年自动续费价；单选列表只取选中项；有待生效叠加卡请累加天数并写进 note；画面无续费价则 `amount_cents: 0, price_found: false`）。

严格返回以下 JSON 结构：
{
  "scene": "pickup_sms | single_tx | ledger_bills | subscription",
  "confidence": 0.95,
  "reason": "一句简短判断依据",
  "bill_hint_count": 0,
  "pickup_codes": [
    {"code": "12-3-4567", "station": "东门菜鸟驿站", "carrier": "菜鸟驿站", "raw_text": ""}
  ],
  "transaction": {
    "amount_cents": 0,
    "direction": "expense",
    "merchant": "",
    "category": "其他",
    "purpose": "",
    "payment_method": "",
    "channel": "manual",
    "occurred_time": ""
  },
  "subscription": {
    "name": "",
    "expire_date": "",
    "amount_cents": 0,
    "price_found": false,
    "billing_cycle": "monthly",
    "renew_mode_hint": "unknown",
    "category": "娱乐",
    "note": ""
  }
}"""

_SCENE_LABELS = {
    "pickup_sms": "快递取件码短信",
    "single_tx": "单笔账单 / 动账短信",
    "ledger_bills": "多笔账本明细",
    "subscription": "会员订阅",
}

_PICKUP_ANCHOR_RE = re.compile(
    r"(?:取件码|取货码|提货码|开箱码|取件密码|货架号|货架码|入柜码|取件号)"
    r"[为是:：\s【\[「]*([A-Za-z0-9\-]+(?:\s*[、,，/和及]\s*[A-Za-z0-9\-]+)*)"
)
_PICKUP_PING_RE = re.compile(
    r"凭\s*(?:取件码|取货码|提货码|开箱码|码)?\s*[【\[「]?"
    r"([A-Za-z0-9]{1,5}(?:-[A-Za-z0-9]{1,6}){1,3}|[A-Za-z]{1,2}\d{3,8}[A-Za-z]?|\d{4,8}[A-Za-z]?)"
    r"[】\]」]?\s*(?:到店|到|前往|至|取件|取货|取走|提取|领取|取出|自提|开箱)"
)
_PICKUP_SHELF_RE = re.compile(r"(?<![A-Za-z0-9\-])([A-Za-z]{0,2}\d{1,4}-[A-Za-z0-9]{1,4}-[A-Za-z0-9]{1,6})(?![A-Za-z0-9\-])")
_PICKUP_CARRIERS = [
    ("菜鸟驿站", "菜鸟驿站"), ("菜鸟裹裹", "菜鸟裹裹"), ("菜鸟", "菜鸟驿站"),
    ("驿小哥", "驿小哥"), ("多多驿站", "多多驿站"), ("丰巢", "丰巢"),
    ("兔喜生活", "兔喜生活"), ("兔喜", "兔喜生活"), ("妈妈驿站", "妈妈驿站"),
    ("小兵驿站", "小兵驿站"), ("熊猫快收", "熊猫快收"), ("近邻宝", "近邻宝"),
    ("京东快递服务站", "京东快递服务站"), ("京东快递", "京东快递"), ("顺丰", "顺丰"),
    ("中通", "中通"), ("圆通", "圆通"), ("韵达", "韵达"), ("申通", "申通"), ("极兔", "极兔"),
]
_SMART_BANK_NAMES = (
    "工商银行", "工行", "招商银行", "招行", "建设银行", "建行", "农业银行", "农行",
    "中国银行", "中行", "交通银行", "交行", "平安银行", "中信银行", "浦发银行",
    "民生银行", "光大银行", "广发银行", "兴业银行", "邮储银行", "邮政储蓄", "信用卡", "储蓄卡",
)
_SMART_AMOUNT_LINE_RE = re.compile(
    r"(?<![A-Za-z0-9.])([+\-−]?)\s*(?:[¥￥]\s*)?(\d{1,6}(?:,\d{3})*\.\d{1,2}|(?<=[+\-−¥￥])\s*\d{1,6})(?:\s*元)?(?![A-Za-z0-9.%])"
)
_SMART_BALANCE_STRIP_RE = re.compile(
    r"(?:活期|可用|账户|当前)?余额(?:为)?\s*(?:人民币|RMB|CNY|[¥￥])?\s*[0-9,]+(?:\.\d{1,2})?\s*元?"
)


def _extract_pickup_codes_fallback(cleaned: List[str]) -> List[Dict[str, str]]:
    full = "\n".join(cleaned)
    has_pickup_kw = any(
        k in full
        for k in (
            "取件码", "取货码", "提货码", "开箱码", "货架号", "菜鸟", "丰巢",
            "兔喜", "驿小哥", "多多驿站", "驿站", "快递柜", "包裹", "快递已到", "已到站",
        )
    )
    if not has_pickup_kw:
        return []
    if any(k in full for k in ("验证码", "校验码", "动态密码")) and not any(
        k in full for k in ("取件码", "取货码", "提货码", "开箱码")
    ):
        return []

    codes: List[str] = []
    for m in _PICKUP_ANCHOR_RE.finditer(full):
        for tok in re.split(r"[、,，/和及\s]+", m.group(1)):
            t = tok.strip().strip("-—")
            if 3 <= len(t) <= 18 and any(ch.isdigit() for ch in t) and not re.fullmatch(r"1[3-9]\d{9}", t):
                if t not in codes:
                    codes.append(t)
    for m in _PICKUP_PING_RE.finditer(full):
        t = m.group(1).strip()
        if 3 <= len(t) <= 18 and t not in codes:
            codes.append(t)
    if not codes:
        for m in _PICKUP_SHELF_RE.finditer(full):
            t = m.group(1).strip()
            if not re.fullmatch(r"20\d{2}-\d{1,2}-\d{1,2}", t) and t not in codes:
                codes.append(t)
    if not codes:
        return []

    carrier = ""
    for kw, std in _PICKUP_CARRIERS:
        if kw in full:
            carrier = std
            break
    station = ""
    for pat in (
        r"(?:取件|驿站|自提)?地址[：:]\s*([^，。；！？\r\n]{2,32})",
        r"(?:已到达|已到|已放至|已存入|存放在|送达至?)\s*([^，。；！？\r\n]{2,32})",
        r"(?:前往|请到|请至|到)\s*([^，。；！？\r\n]{2,32}?(?:驿站|快递柜|丰巢|服务站|菜鸟|自提点|门店|店))",
    ):
        ms = re.search(pat, full)
        if ms:
            station = ms.group(1).strip()
            break
    if not station:
        station = carrier or "快递驿站"

    raw_clip = full[:260]
    return [
        {"code": c, "station": station, "carrier": carrier, "raw_text": raw_clip}
        for c in codes[:6]
    ]


def _extract_single_tx_fallback(cleaned: List[str]) -> Optional[Dict[str, Any]]:
    full = "\n".join(cleaned)
    no_bal = _SMART_BALANCE_STRIP_RE.sub("", full)
    amount_cents = 0
    for m in re.finditer(
        r"(?:支出|消费|扣款|扣费|付款|代扣|转出|刷卡|实付|支付|收入|入账|退款|退回|转入|到账)"
        r"(?:[（(][^）)]{1,28}[）)])?\s*(?:人民币|RMB|CNY|[¥￥])?\s*([0-9,]+(?:\.\d{1,2})?)\s*元?",
        no_bal,
    ):
        try:
            v = float(m.group(1).replace(",", ""))
            if 0.01 <= v <= 500000.0:
                amount_cents = int(round(v * 100))
                break
        except Exception:
            pass
    if amount_cents <= 0:
        for m in re.finditer(r"(?:人民币|RMB|CNY|[¥￥])\s*([0-9,]+(?:\.\d{1,2})?)", no_bal):
            try:
                v = float(m.group(1).replace(",", ""))
                if 0.01 <= v <= 500000.0:
                    amount_cents = int(round(v * 100))
                    break
            except Exception:
                pass
    if amount_cents <= 0:
        return None

    is_income = any(k in full for k in ("退款", "退回", "冲正", "收款", "转入", "工资", "代发", "收入", "入账", "到账")) and not any(
        k in full for k in ("支出", "消费", "扣款", "扣费", "付款", "刷卡", "支付成功")
    )
    if any(k in full for k in ("退款", "退回", "冲正")):
        is_income = True
    direction = "income" if is_income else "expense"

    channel = "manual"
    payment_method = ""
    if "工商银行" in full or "工行" in full or "95588" in full:
        channel = "sms_icbc"
        payment_method = "工商银行"
    elif "招商银行" in full or "招行" in full or "95555" in full:
        channel = "sms_cmb"
        payment_method = "招商银行"
    elif "微信" in full or "零钱" in full:
        channel = "wechat"
        payment_method = "微信支付"
    elif "支付宝" in full or "花呗" in full or "余额宝" in full:
        channel = "alipay"
        payment_method = "支付宝"
    else:
        for bk in _SMART_BANK_NAMES:
            if bk in full:
                payment_method = bk
                break

    tail_m = re.search(r"(?:尾号(?:为)?|账户|卡号[*xX]*)\s*(\d{4})", full)
    if tail_m and payment_method:
        payment_method = f"{payment_method}({tail_m.group(1)})"

    merchant = ""
    for pat in (
        r"在[【\[]([^】\]]{2,36})[】\]]",
        r"(?:支出|消费|扣款|收入)[（(]([^）)]{2,36})[）)]",
        r"(?:商户|收款方|交易对象|商品说明|付款给)[：:\s]*([^\r\n]{2,36})",
    ):
        mm = re.search(pat, full)
        if mm:
            cand = mm.group(1).strip()
            if "余额" not in cand:
                merchant = cand[:36]
                break
    if not merchant:
        merchant = payment_method or ("收入入账" if direction == "income" else "截图记账")

    time_m = re.search(r"(20\d{2}[-/.年]\d{1,2}[-/.月]\d{1,2}[日号]?\s+\d{1,2}:\d{2})", full)
    occ_time = ""
    if time_m:
        occ_time = re.sub(r"[年月/.]", "-", time_m.group(1)).replace("日", "").replace("号", "")

    from .classifier import rule_classify

    cat, auto_purpose = rule_classify(merchant=merchant, direction=direction, occurred_at_ms=0)
    return {
        "amount_cents": amount_cents,
        "direction": direction,
        "merchant": merchant,
        "category": cat,
        "purpose": auto_purpose or merchant,
        "payment_method": payment_method,
        "channel": channel,
        "occurred_time": occ_time,
    }


def _classify_and_fallback_smart_screenshot(ocr_lines: List[str]) -> Dict[str, Any]:
    cleaned = [ln.strip() for raw in (ocr_lines or []) for ln in str(raw).split("\n") if ln.strip()]
    full = "\n".join(cleaned)
    lower = full.lower()

    # 1. 强信号：快递取件码短信
    pickups = _extract_pickup_codes_fallback(cleaned)
    if pickups:
        return {
            "scene": "pickup_sms",
            "scene_label": _SCENE_LABELS["pickup_sms"],
            "confidence": 0.94,
            "reason": f"检测到 {len(pickups)} 个快递取件码",
            "bill_hint_count": 0,
            "pickup_codes": pickups,
            "transaction": None,
            "subscription": None,
            "recognized_by": "local_rule_fallback",
        }

    # 2. 统计各场景特征分
    ledger_list_kw = sum(
        1
        for k in (
            "账单明细", "月账单", "全部交易类型", "交易明细", "收支明细", "微信账单",
            "支付宝账单", "本月支出", "总支出", "总收入", "筛选", "记账", "账本",
        )
        if k in full
    )
    amount_lines = 0
    for ln in cleaned:
        if any(bad in ln for bad in ("已省", "原价", "立减", "优惠券", "余额", "总支出", "总收入", "月支出", "月收入")):
            continue
        if _SMART_AMOUNT_LINE_RE.search(ln):
            amount_lines += 1

    has_bank_sms = any(bk in full for bk in _SMART_BANK_NAMES) and any(
        k in full for k in ("尾号", "余额", "快捷支付", "网上支付", "支出", "消费", "扣款", "入账", "转入", "转出")
    )
    has_single_pay = any(
        k in full for k in ("支付成功", "付款成功", "账单详情", "交易单号", "商户单号", "当前状态")
    )
    sub_score = sum(
        1
        for k in (
            "到期", "有效期", "自动续费", "连续包月", "连续包年", "连续包季",
            "取消订阅", "管理订阅", "续期", "会员中心", "88vip", "plus会员",
            "svip", "大会员", "骑行卡", "apple music", "黑胶", "绿钻",
        )
        if k in lower
    )

    # 3. 优先判定多笔账单列表（账本 / 微信支付宝账单 / 多条银行短信）
    if (ledger_list_kw >= 2 and amount_lines >= 2) or (amount_lines >= 3 and sub_score <= 1):
        return {
            "scene": "ledger_bills",
            "scene_label": _SCENE_LABELS["ledger_bills"],
            "confidence": 0.88,
            "reason": f"检测到多笔账单明细（约 {amount_lines} 行金额记录）",
            "bill_hint_count": amount_lines,
            "pickup_codes": [],
            "transaction": None,
            "subscription": None,
            "recognized_by": "local_rule_fallback",
        }

    # 4. 单笔银行动账短信或单笔支付结果页
    if (has_bank_sms or has_single_pay) and sub_score <= 1:
        tx = _extract_single_tx_fallback(cleaned)
        if tx is not None:
            return {
                "scene": "single_tx",
                "scene_label": _SCENE_LABELS["single_tx"],
                "confidence": 0.9,
                "reason": "检测到银行动账短信或单笔支付截图",
                "bill_hint_count": 1,
                "pickup_codes": [],
                "transaction": tx,
                "subscription": None,
                "recognized_by": "local_rule_fallback",
            }

    # 5. 会员订阅截图
    if sub_score >= 1:
        sub_res = _fallback_parse_from_ocr_lines(cleaned)
        return {
            "scene": "subscription",
            "scene_label": _SCENE_LABELS["subscription"],
            "confidence": 0.85,
            "reason": f"检测到会员订阅页面特征（{sub_res.get('name', '会员')}）",
            "bill_hint_count": 0,
            "pickup_codes": [],
            "transaction": None,
            "subscription": sub_res,
            "recognized_by": "local_rule_fallback",
        }

    # 6. 兜底：若提取出单笔金额则归为单笔账单，否则若多行金额归为账本列表，最后回退会员
    if amount_lines >= 2:
        return {
            "scene": "ledger_bills",
            "scene_label": _SCENE_LABELS["ledger_bills"],
            "confidence": 0.65,
            "reason": "检测到多处金额信息，按账本明细处理",
            "bill_hint_count": amount_lines,
            "pickup_codes": [],
            "transaction": None,
            "subscription": None,
            "recognized_by": "local_rule_fallback",
        }
    tx = _extract_single_tx_fallback(cleaned)
    if tx is not None:
        return {
            "scene": "single_tx",
            "scene_label": _SCENE_LABELS["single_tx"],
            "confidence": 0.68,
            "reason": "检测到单笔交易金额，按单笔记账处理",
            "bill_hint_count": 1,
            "pickup_codes": [],
            "transaction": tx,
            "subscription": None,
            "recognized_by": "local_rule_fallback",
        }

    sub_res = _fallback_parse_from_ocr_lines(cleaned)
    return {
        "scene": "subscription",
        "scene_label": _SCENE_LABELS["subscription"],
        "confidence": 0.5,
        "reason": "未命中明确账单或短信特征，默认按会员/订阅处理（可手动切换）",
        "bill_hint_count": 0,
        "pickup_codes": [],
        "transaction": None,
        "subscription": sub_res,
        "recognized_by": "local_rule_fallback",
    }


async def smart_parse_screenshot(
    settings: Dict[str, Any],
    image_base64: str,
    mime_type: str = "image/jpeg",
    ocr_lines: Optional[List[str]] = None,
    client_api_key: str = "",
    client_base_url: str = "",
    client_model: str = "",
) -> Dict[str, Any]:
    """
    全能截图自适应识别流水线：
    1. 优先调用 DeepSeek Flash 多模态一次看图自动判定 4 大场景（pickup_sms / single_tx / ledger_bills / subscription）
       并同步提取结构化内容；
    2. 无 Key / 外网失败时自动无缝降级到本地强规则多分类器；
    3. 当判定为 subscription 且画面未标续费价时，自动联网抓取官方预估价格。
    """
    api_key = (settings.get("llm_api_key") or client_api_key or "").strip()
    base_url = (settings.get("llm_base_url") or client_base_url or "https://api.deepseek.com/v1").strip()
    model = (settings.get("llm_vision_model") or client_model or settings.get("llm_model") or "deepseek-flash").strip()
    today = dt.datetime.now(TZ_SHANGHAI).date()

    b64_clean = (image_base64 or "").strip()
    if b64_clean.startswith("data:"):
        data_url = b64_clean
    elif b64_clean:
        safe_mime = mime_type if mime_type in ("image/jpeg", "image/png", "image/webp", "image/gif") else "image/jpeg"
        data_url = f"data:{safe_mime};base64,{b64_clean}"
    else:
        data_url = ""

    result: Optional[Dict[str, Any]] = None
    vision_error = ""

    if api_key and data_url:
        user_text = f"今天日期是 {today.strftime('%Y-%m-%d')}（东八区）。请自动判断这张截图属于 4 种场景中的哪一种并提取对应信息，严格输出 JSON。"
        if ocr_lines:
            ocr_snippet = " | ".join(s.strip() for s in ocr_lines[:30] if s.strip())[:800]
            if ocr_snippet:
                user_text += f"\n（本地辅助OCR文字仅供参考，请以图片视觉内容为准：{ocr_snippet}）"

        payload = {
            "model": model,
            "temperature": 0.1,
            "max_tokens": 600,
            "response_format": {"type": "json_object"},
            "messages": [
                {"role": "system", "content": SMART_SCREENSHOT_SYSTEM_PROMPT},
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
            async with httpx.AsyncClient(timeout=24.0) as client:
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

            scene = str(parsed.get("scene") or "").strip().lower()
            if scene not in _SCENE_LABELS:
                scene = "subscription"
            confidence = float(parsed.get("confidence") or 0.85)
            confidence = max(0.0, min(1.0, confidence))
            reason = str(parsed.get("reason") or "").strip()[:100]
            bill_hint_count = max(0, int(parsed.get("bill_hint_count") or 0))

            pickups_out: List[Dict[str, str]] = []
            if scene == "pickup_sms":
                raw_pickups = parsed.get("pickup_codes") or []
                if isinstance(raw_pickups, list):
                    for p in raw_pickups[:8]:
                        if not isinstance(p, dict):
                            continue
                        c = str(p.get("code") or "").strip()[:32]
                        if not c:
                            continue
                        pickups_out.append(
                            {
                                "code": c,
                                "station": str(p.get("station") or "").strip()[:48],
                                "carrier": str(p.get("carrier") or "").strip()[:24],
                                "raw_text": str(p.get("raw_text") or "").strip()[:260],
                            }
                        )

            tx_out: Optional[Dict[str, Any]] = None
            if scene == "single_tx":
                raw_tx = parsed.get("transaction")
                if isinstance(raw_tx, dict):
                    cents = max(0, int(raw_tx.get("amount_cents") or 0))
                    direction = "income" if str(raw_tx.get("direction") or "").lower() == "income" else "expense"
                    merchant = str(raw_tx.get("merchant") or "").strip()[:48]
                    cat = str(raw_tx.get("category") or "其他").strip()
                    if cat not in VALID_CATEGORIES:
                        cat = "其他"
                    purpose = str(raw_tx.get("purpose") or merchant).strip()[:64]
                    pm = str(raw_tx.get("payment_method") or "").strip()[:36]
                    ch = str(raw_tx.get("channel") or "manual").strip().lower()
                    if ch not in ("wechat", "alipay", "sms_icbc", "sms_cmb", "manual"):
                        ch = "manual"
                    tx_out = {
                        "amount_cents": cents,
                        "direction": direction,
                        "merchant": merchant,
                        "category": cat,
                        "purpose": purpose,
                        "payment_method": pm,
                        "channel": ch,
                        "occurred_time": str(raw_tx.get("occurred_time") or "").strip()[:32],
                    }

            sub_out: Optional[Dict[str, Any]] = None
            if scene == "subscription":
                raw_sub = parsed.get("subscription") if isinstance(parsed.get("subscription"), dict) else parsed
                name = str(raw_sub.get("name") or "未知会员").strip()[:40] or "未知会员"
                expire_date = _normalize_date_str(str(raw_sub.get("expire_date") or ""), today)
                amount_cents = max(0, int(raw_sub.get("amount_cents") or 0))
                price_found = bool(raw_sub.get("price_found")) and amount_cents > 0
                cycle = str(raw_sub.get("billing_cycle") or "monthly").strip()
                if cycle not in ("monthly", "quarterly", "yearly", "once"):
                    cycle = "monthly"
                renew_hint = str(raw_sub.get("renew_mode_hint") or "unknown").strip()
                if renew_hint not in ("auto", "manual", "unknown"):
                    renew_hint = "unknown"
                cat = str(raw_sub.get("category") or "娱乐").strip()
                if cat not in VALID_CATEGORIES:
                    cat = "娱乐"
                note = str(raw_sub.get("note") or "").strip()[:140]
                sub_out = {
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

            result = {
                "scene": scene,
                "scene_label": _SCENE_LABELS[scene],
                "confidence": confidence,
                "reason": reason or f"DeepSeek 视觉识别为{_SCENE_LABELS[scene]}",
                "bill_hint_count": bill_hint_count,
                "pickup_codes": pickups_out,
                "transaction": tx_out,
                "subscription": sub_out,
                "recognized_by": f"deepseek_vision ({model})",
            }
        except Exception as e:
            vision_error = str(e)[:120]

    if result is None:
        result = _classify_and_fallback_smart_screenshot(ocr_lines or [])
        if vision_error:
            result["vision_error"] = vision_error

    # 若判定为会员订阅且未在图上标价 -> 自动联网抓取官方参考预估价
    if result.get("scene") == "subscription" and isinstance(result.get("subscription"), dict):
        sub_d = result["subscription"]
        if not sub_d.get("price_found") or int(sub_d.get("amount_cents") or 0) <= 0:
            est = await estimate_subscription_price_online(
                name=sub_d["name"],
                billing_cycle=sub_d["billing_cycle"],
                settings=settings,
                override_api_key=client_api_key,
                override_base_url=client_base_url,
                override_model=client_model,
            )
            sub_d["amount_cents"] = est["amount_cents"]
            sub_d["amount_yuan"] = est["amount_yuan"]
            sub_d["price_estimated"] = True
            sub_d["price_source"] = est["price_source"]
        else:
            sub_d["amount_yuan"] = round(int(sub_d["amount_cents"]) / 100.0, 2)
            sub_d["price_estimated"] = False
            sub_d["price_source"] = "截屏直接识别"

    return result
