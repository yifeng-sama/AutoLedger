from __future__ import annotations

import datetime as dt
import json
import re
from typing import Any, Dict, Tuple

import httpx

from .db import Database

VALID_CATEGORIES = [
    "餐饮",
    "交通",
    "购物",
    "日用",
    "居家",
    "娱乐",
    "医疗",
    "数码",
    "学习",
    "人情",
    "旅行",
    "理财",
    "收入",
    "工资",
    "退款",
    "其他",
]

GENERIC_MERCHANT_KEYWORDS = {
    "",
    "未知商户",
    "商户",
    "快捷支付",
    "网上支付",
    "财付通",
    "微信支付",
    "支付宝",
    "银联",
    "云闪付",
    "消费",
    "扣款",
    "网联",
    "银行卡消费",
    "银行扣款",
    "工商银行",
    "招商银行",
}

KEYWORD_RULES: list[tuple[list[str], str, str]] = [
    (
        [
            "咖啡", "星巴克", "瑞幸", "luckin", "库迪", "蜜雪", "霸王茶姬", "喜茶", "奈雪", "茶百道", "一点点", "古茗", "沪上阿姨", "奶茶",
        ],
        "餐饮",
        "饮品/咖啡",
    ),
    (
        [
            "麦当劳", "肯德基", "kfc", "汉堡王", "必胜客", "华莱士", "塔斯汀", "海底捞", "老乡鸡", "沙县", "兰州拉面", "牛肉面", "黄焖鸡", "麻辣烫", "烧烤", "火锅", "饭店", "餐厅", "餐饮", "美食", "小吃", "早餐", "食堂", "面包", "烘焙", "好利来", "鲍师傅", "美团外卖", "饿了么", "外卖", "烤肉", "米线", "饺子", "粥", "面馆", "大排档", "小龙虾",
        ],
        "餐饮",
        "",
    ),
    (
        [
            "滴滴", "高德打车", "出租车", "地铁", "公交", "通卡", "乘车码", "铁路", "12306", "中铁", "航空", "机票", "停车", "etc", "高速", "加油", "中石化", "中石油", "充电桩", "特来电", "星星充电", "哈啰", "青桔", "美团单车", "曹操出行", "T3出行",
        ],
        "交通",
        "",
    ),
    (
        [
            "超市", "便利店", "7-11", "711", "罗森", "全家", "美宜佳", "盒马", "山姆", "永辉", "大润发", "沃尔玛", "物美", "胖东来", "华润万家", "小卖部", "百货", "屈臣氏", "名创优品", "叮咚买菜", "朴朴", "小象超市",
        ],
        "日用",
        "超市/日用采购",
    ),
    (
        [
            "淘宝", "天猫", "京东", "拼多多", "唯品会", "得物", "抖音电商", "小红书", "优衣库", "迪卡侬", "耐克", "阿迪", "服饰", "鞋", "服装", "百联", "万达",
        ],
        "购物",
        "",
    ),
    (
        [
            "电费", "水费", "燃气", "物业", "宽带", "中国移动", "中国联通", "中国电信", "话费", "房租", "自如", "链家", "国家电网",
        ],
        "居家",
        "水电/房租/通讯",
    ),
    (
        [
            "电影", "猫眼", "淘票票", "万达影城", "steam", "网易游戏", "腾讯游戏", "王者", "原神", "bilibili", "b站", "爱奇艺", "腾讯视频", "优酷", "网易云", "qq音乐", "ktv", "网吧", "剧本杀", "健身", "台球",
        ],
        "娱乐",
        "",
    ),
    (
        [
            "医院", "药房", "药店", "大药房", "益丰", "老百姓", "国大", "一心堂", "诊所", "体检", "牙科", "口腔", "挂号", "医保",
        ],
        "医疗",
        "看病/买药",
    ),
    (
        [
            "apple", "苹果", "华为", "小米", "三星", "sony", "顺电", "数码", "云服务器", "阿里云", "腾讯云", "openai", "deepseek", "github",
        ],
        "数码",
        "",
    ),
    (
        [
            "酒店", "宾馆", "民宿", "携程", "去哪儿", "飞猪", "同程", "亚朵", "全季", "汉庭", "如家", "景区", "门票",
        ],
        "旅行",
        "",
    ),
    (
        [
            "书店", "得到", "极客时间", "慕课", "课程", "考试", "报名费", "文具", "打印",
        ],
        "学习",
        "",
    ),
    (
        [
            "红包", "转账", "礼金", "鲜花", "蛋糕",
        ],
        "人情",
        "",
    ),
]


def is_generic_merchant(name: str) -> bool:
    cleaned = clean_merchant_name(name).lower()
    if not cleaned:
        return True
    if cleaned in GENERIC_MERCHANT_KEYWORDS:
        return True
    for kw in ("快捷支付", "网上支付", "银行卡消费", "微信支付", "支付宝", "财付通"):
        if cleaned == kw:
            return True
    return False


def clean_merchant_name(name: str) -> str:
    if not name:
        return ""
    s = name.strip()
    # 去掉银行短信里常见的冗余前缀，如 "支付宝-麦当劳" -> "麦当劳"
    s = re.sub(r"^(支付宝|微信支付|财付通|云闪付|网联)[-—_:：\s]+", "", s)
    s = re.sub(r"\s+", " ", s).strip()
    return s[:64]


def _meal_purpose_by_hour(occurred_at_ms: int) -> str:
    try:
        tz = dt.timezone(dt.timedelta(hours=8))
        hour = dt.datetime.fromtimestamp(occurred_at_ms / 1000.0, tz=tz).hour
        if 5 <= hour < 10:
            return "早餐"
        if 10 <= hour < 14:
            return "午餐"
        if 14 <= hour < 17:
            return "下午茶"
        if 17 <= hour < 21:
            return "晚餐"
        return "夜宵"
    except Exception:
        return "餐饮消费"


def rule_classify(
    merchant: str,
    direction: str,
    occurred_at_ms: int,
    raw_text: str = "",
) -> Tuple[str, str]:
    if direction == "income":
        text = f"{merchant} {raw_text}".lower()
        if "退款" in text or "退回" in text or "冲正" in text:
            return "收入", f"{merchant}退款" if merchant else "消费退款"
        if "工资" in text or "薪资" in text or "代发" in text:
            return "收入", "工资收入"
        return "收入", f"{merchant}入账" if merchant else "收入"

    if direction == "transfer":
        return "理财", "账户互转"

    target = f"{merchant} {raw_text}".lower()
    for keywords, cat, default_purpose in KEYWORD_RULES:
        for kw in keywords:
            if kw in target:
                if cat == "餐饮" and not default_purpose:
                    purpose = f"{_meal_purpose_by_hour(occurred_at_ms)}（{merchant}）" if merchant else _meal_purpose_by_hour(occurred_at_ms)
                else:
                    purpose = default_purpose or (merchant if not is_generic_merchant(merchant) else cat)
                return cat, purpose

    if merchant and not is_generic_merchant(merchant):
        return "其他", merchant
    return "其他", "日常消费"


async def call_llm_classify(
    settings: Dict[str, Any],
    merchant: str,
    amount_cents: int,
    direction: str,
    channel: str,
    occurred_at_ms: int,
) -> Tuple[str, str] | None:
    if not settings.get("llm_enabled"):
        return None
    api_key = (settings.get("llm_api_key") or "").strip()
    base_url = (settings.get("llm_base_url") or "").strip().rstrip("/")
    model = (settings.get("llm_model") or "").strip()
    if not api_key or not base_url or not model:
        return None

    tz = dt.timezone(dt.timedelta(hours=8))
    time_str = dt.datetime.fromtimestamp(occurred_at_ms / 1000.0, tz=tz).strftime("%Y-%m-%d %H:%M")
    amount_yuan = f"{amount_cents / 100.0:.2f}"
    # 仅发送脱敏后的精简交易要素，绝不发送任何截图或卡号原文
    prompt = (
        "你是个人记账分类助手。根据下面脱敏消费信息，从给定分类列表中选出最合适的一个分类，"
        "并推断一个简短的中文花销目的（不超过12字，如“早餐”“地铁通勤”“买咖啡”“日用品采购”）。\n"
        f"可选分类：{','.join(VALID_CATEGORIES)}\n"
        f"消费信息：时间={time_str}，方向={direction}，渠道={channel}，金额={amount_yuan}元，商户={merchant or '未知'}\n"
        '仅返回严格 JSON，不要 markdown 代码块，格式：{"category":"餐饮","purpose":"午餐"}'
    )

    url = base_url if base_url.endswith("/chat/completions") else f"{base_url}/chat/completions"
    headers = {
        "Authorization": f"Bearer {api_key}",
        "Content-Type": "application/json",
    }
    payload = {
        "model": model,
        "temperature": 0.1,
        "max_tokens": 80,
        "messages": [
            {"role": "system", "content": "只输出合法 JSON 对象，不输出任何额外解释。"},
            {"role": "user", "content": prompt},
        ],
    }

    try:
        async with httpx.AsyncClient(timeout=8.0) as client:
            resp = await client.post(url, headers=headers, json=payload)
            resp.raise_for_status()
            data = resp.json()
        content = data["choices"][0]["message"]["content"].strip()
        # 兼容部分模型包裹 ```json ... ```
        m = re.search(r"\{.*?\}", content, re.S)
        if not m:
            return None
        parsed = json.loads(m.group(0))
        cat = str(parsed.get("category", "")).strip()
        purpose = str(parsed.get("purpose", "")).strip()[:40]
        if cat not in VALID_CATEGORIES:
            cat = "其他"
        if not purpose:
            return None
        return cat, purpose
    except Exception:
        return None


async def infer_category_and_purpose(
    db: Database,
    merchant: str,
    amount_cents: int,
    direction: str,
    channel: str,
    occurred_at_ms: int,
    existing_category: str = "",
    existing_purpose: str = "",
    existing_purpose_source: str = "auto",
    raw_text: str = "",
    user_id: int = 1,
) -> Tuple[str, str, str]:
    """
    返回 (category, purpose, purpose_source)
    优先级：用户手动填写 > 历史商户记忆 > 大模型 API（可选，仅脱敏文本） > 本地关键词规则
    """
    cleaned_merchant = clean_merchant_name(merchant)

    # 1. 若手机端已经由用户手填备注，绝不覆盖
    if existing_purpose_source == "user" and existing_purpose.strip():
        cat = existing_category if existing_category in VALID_CATEGORIES else rule_classify(
            cleaned_merchant, direction, occurred_at_ms, raw_text
        )[0]
        return cat, existing_purpose.strip(), "user"

    # 2. 查历史商户记忆（按账号隔离，用户改过一次之后以后每次秒命中）
    if cleaned_merchant and not is_generic_merchant(cleaned_merchant):
        mem = db.get_merchant_memory(cleaned_merchant, user_id=user_id)
        if mem:
            cat = mem["category"] if mem["category"] in VALID_CATEGORIES else "其他"
            purpose = mem["purpose"] or existing_purpose or cleaned_merchant
            return cat, purpose, "memory"

    # 3. 如果配置了大模型 API 且商户有一定信息量，尝试 AI 推断
    settings = db.get_settings()
    if settings.get("llm_enabled") and settings.get("llm_api_key"):
        llm_res = await call_llm_classify(
            settings=settings,
            merchant=cleaned_merchant,
            amount_cents=amount_cents,
            direction=direction,
            channel=channel,
            occurred_at_ms=occurred_at_ms,
        )
        if llm_res:
            return llm_res[0], llm_res[1], "ai"

    # 4. 本地规则兜底
    rule_cat, rule_purpose = rule_classify(cleaned_merchant, direction, occurred_at_ms, raw_text)
    final_cat = existing_category if (existing_category in VALID_CATEGORIES and existing_category != "其他") else rule_cat
    final_purpose = existing_purpose.strip() or rule_purpose
    return final_cat, final_purpose, existing_purpose_source or "auto"
