from __future__ import annotations

import datetime as dt
import hashlib
import json
import re
from typing import Any, Dict, List, Optional

import httpx

from .qq_bot import TZ_SHANGHAI
from .sub_vision import _normalize_chat_url

DEFAULT_TERM_NAME = "大二上"
DEFAULT_TERM_START = "2026-08-31"
DEFAULT_TOTAL_WEEKS = 20

# 严格对齐用户提供的 WakeUp 课表作息时间（1~10 节）
DEFAULT_TIME_SLOTS: List[Dict[str, Any]] = [
    {"node": 1, "start": "08:00", "end": "08:45"},
    {"node": 2, "start": "08:50", "end": "09:35"},
    {"node": 3, "start": "10:05", "end": "10:50"},
    {"node": 4, "start": "10:55", "end": "11:40"},
    {"node": 5, "start": "13:30", "end": "14:15"},
    {"node": 6, "start": "14:20", "end": "15:05"},
    {"node": 7, "start": "15:35", "end": "16:20"},
    {"node": 8, "start": "16:25", "end": "17:10"},
    {"node": 9, "start": "18:30", "end": "19:15"},
    {"node": 10, "start": "19:20", "end": "20:05"},
]

# WakeUp 风格柔和莫兰迪课程色盘
COURSE_PALETTE: List[str] = [
    "#68D9BA",  # 薄荷绿（商法概论）
    "#6498CC",  # 晴空蓝（马哲）
    "#E397AA",  # 豆沙粉（刑分/侵权）
    "#F0B66B",  # 暖杏橙（知识产权）
    "#EF7C90",  # 珊瑚红（习思想）
    "#BFA2F0",  # 薰衣草（羽毛球）
    "#7ADDC3",  # 浅水绿（航空法）
    "#7AA2F2",  # 雾霾蓝（数码摄影）
    "#E5A97C",  # 焦糖橘
    "#88B9D6",  # 浅灰蓝
]

_CN_DAY_MAP = {
    "一": 1, "1": 1, "周一": 1, "星期一": 1, "礼拜一": 1, "mon": 1,
    "二": 2, "2": 2, "周二": 2, "星期二": 2, "礼拜二": 2, "tue": 2,
    "三": 3, "3": 3, "周三": 3, "星期三": 3, "礼拜三": 3, "wed": 3,
    "四": 4, "4": 4, "周四": 4, "星期四": 4, "礼拜四": 4, "thu": 4,
    "五": 5, "5": 5, "周五": 5, "星期五": 5, "礼拜五": 5, "fri": 5,
    "六": 6, "6": 6, "周六": 6, "星期六": 6, "礼拜六": 6, "sat": 6,
    "日": 7, "天": 7, "7": 7, "周日": 7, "周天": 7, "星期日": 7, "星期天": 7, "sun": 7,
}


def pick_course_color(name: str) -> str:
    clean = (name or "").strip()
    if not clean:
        return COURSE_PALETTE[0]
    digest = hashlib.md5(clean.encode("utf-8")).digest()
    return COURSE_PALETTE[digest[0] % len(COURSE_PALETTE)]


def normalize_time_slots(raw_slots: Optional[List[Dict[str, Any]]]) -> List[Dict[str, Any]]:
    if not raw_slots:
        return [dict(item) for item in DEFAULT_TIME_SLOTS]
    by_node: Dict[int, Dict[str, Any]] = {}
    for item in raw_slots:
        if not isinstance(item, dict):
            continue
        try:
            node = int(item.get("node") or 0)
        except (TypeError, ValueError):
            continue
        if not (1 <= node <= 16):
            continue
        s = str(item.get("start") or "").strip()
        e = str(item.get("end") or "").strip()
        if not re.match(r"^\d{2}:\d{2}$", s) or not re.match(r"^\d{2}:\d{2}$", e):
            continue
        by_node[node] = {"node": node, "start": s, "end": e}
    if not by_node:
        return [dict(item) for item in DEFAULT_TIME_SLOTS]
    return [by_node[k] for k in sorted(by_node.keys())]


def enrich_study_memo(memo: Dict[str, Any], today: Optional[dt.date] = None) -> Dict[str, Any]:
    ref = today or dt.datetime.now(TZ_SHANGHAI).date()
    out = dict(memo)
    raw_date = str(out.get("exam_date") or "").strip()
    days_left = 999
    is_overdue = False
    is_due_soon = False
    try:
        target_d = dt.date.fromisoformat(raw_date[:10])
        days_left = (target_d - ref).days
        if not out.get("is_done"):
            is_overdue = days_left < 0
            remind_days = int(out.get("remind_days_before") or 3)
            is_due_soon = days_left <= remind_days
    except Exception:
        pass
    out["days_left"] = days_left
    out["is_overdue"] = is_overdue
    out["is_due_soon"] = is_due_soon
    return out


SCHEDULE_VISION_SYSTEM_PROMPT = """你是一位精准的中国高校教务系统课表与考试安排视觉解析专家。请仔细查看用户上传的教务系统截图（或 WakeUp 风格课表、正方/强智教务网格、考试安排表），结合表格横纵坐标（星期几、第几节）、格子高度跨度（通常每块占 2 节或 3 节）以及文字内容，严格输出合法 JSON（不要 markdown 代码块，不要任何多余解释）。

请严格遵守以下规则：
1. 判断截图类型 `mode`：
   - 仅含课程表 -> `"timetable"`
   - 仅含考试/考查/DDL安排 -> `"exam"`
   - 同时包含课程与考试 -> `"mixed"`
2. 提取学期名 `term_name`（若图上写了如 大二上 / 2026-2027-1 则提取，否则留空字符串）。
3. 课程数组 `courses` 每项结构：
   - `name`：课程名称，去掉多余符号（如“商法概论”）
   - `room`：上课地点（去掉前缀 `@`，如 `"南教一 111"`）
   - `teacher`：授课老师（没有则 `""`）
   - `day_of_week`：整数 1..7（1=周一 ... 7=周日），务必根据所在列位置精确判定！
   - `start_node`：起始节次整数 1..14（结合左侧节次轴精确判定）
   - `step`：连续节数 1..6（例如 1-2 节填 2，3-4 节填 2，5-7 节填 3）
   - `start_week`：起始周 1..30（默认 1）
   - `end_week`：结束周 1..30（默认 16）
   - `week_type`：仅限 `"all"`（每周）、`"odd"`（单周）、`"even"`（双周）
4. 考试/备忘数组 `memos` 每项结构：
   - `kind`：`"exam"`（考试）或 `"memo"`（课程论文/作业/实验报告）
   - `course_name`：关联课程名
   - `title`：标题（例如 `"商法概论 · 期末考试"`）
   - `exam_date`：格式 `YYYY-MM-DD`（缺失年份按用户提供的当前年份推算）
   - `start_time`：如 `"09:00"`，未知填 `""`
   - `end_time`：如 `"11:00"`，未知填 `""`
   - `location`：考场地点，未知填 `""`
   - `seat`：座位号（纯文本如 `"28"`），未知填 `""`
   - `note`：备注说明

严格输出如下 JSON 模板：
{
  "mode": "timetable",
  "term_name": "",
  "courses": [
    {
      "name": "商法概论",
      "room": "南教一 111",
      "teacher": "李老师",
      "day_of_week": 5,
      "start_node": 3,
      "step": 2,
      "start_week": 1,
      "end_week": 16,
      "week_type": "all"
    }
  ],
  "memos": []
}"""


def _sanitize_course(raw: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    name = str(raw.get("name") or "").strip()[:60]
    if not name:
        return None
    try:
        day = int(raw.get("day_of_week") or 1)
    except (TypeError, ValueError):
        day = 1
    try:
        start_node = int(raw.get("start_node") or 1)
    except (TypeError, ValueError):
        start_node = 1
    try:
        step = int(raw.get("step") or 2)
    except (TypeError, ValueError):
        step = 2
    try:
        sw = int(raw.get("start_week") or 1)
    except (TypeError, ValueError):
        sw = 1
    try:
        ew = int(raw.get("end_week") or 16)
    except (TypeError, ValueError):
        ew = 16
    day = max(1, min(7, day))
    start_node = max(1, min(14, start_node))
    step = max(1, min(6, step))
    sw = max(1, min(30, sw))
    ew = max(sw, min(30, ew))
    wt = str(raw.get("week_type") or "all").strip().lower()
    if wt not in ("all", "odd", "even"):
        wt = "all"
    room = str(raw.get("room") or "").strip().lstrip("@").strip()[:60]
    teacher = str(raw.get("teacher") or "").strip()[:40]
    color = str(raw.get("color_hex") or "").strip()
    if not re.match(r"^#[0-9a-fA-F]{6}$", color):
        color = pick_course_color(name)
    return {
        "name": name,
        "room": room,
        "teacher": teacher,
        "day_of_week": day,
        "start_node": start_node,
        "step": step,
        "start_week": sw,
        "end_week": ew,
        "week_type": wt,
        "color_hex": color,
        "note": str(raw.get("note") or "").strip()[:160],
    }


def _sanitize_memo(raw: Dict[str, Any], today: dt.date) -> Optional[Dict[str, Any]]:
    title = str(raw.get("title") or "").strip()[:80]
    course_name = str(raw.get("course_name") or "").strip()[:60]
    if not title and course_name:
        title = f"{course_name} · 期末考试"
    if not title:
        return None
    kind = str(raw.get("kind") or "exam").strip().lower()
    if kind not in ("exam", "memo"):
        kind = "exam"

    raw_date = str(raw.get("exam_date") or "").strip()
    norm_date = ""
    m_full = re.search(r"(20\d{2})[-./年](\d{1,2})[-./月](\d{1,2})", raw_date)
    m_md = re.search(r"(\d{1,2})[-./月](\d{1,2})", raw_date)
    if m_full:
        try:
            norm_date = dt.date(int(m_full.group(1)), int(m_full.group(2)), int(m_full.group(3))).isoformat()
        except ValueError:
            norm_date = ""
    elif m_md:
        try:
            y = today.year
            mo, d = int(m_md.group(1)), int(m_md.group(2))
            cand = dt.date(y, mo, d)
            if (cand - today).days < -120:
                cand = dt.date(y + 1, mo, d)
            norm_date = cand.isoformat()
        except ValueError:
            norm_date = ""
    if not norm_date:
        norm_date = (today + dt.timedelta(days=14)).isoformat()

    st = str(raw.get("start_time") or "").strip()[:10]
    et = str(raw.get("end_time") or "").strip()[:10]
    if st and not re.match(r"^\d{1,2}:\d{2}$", st):
        st = ""
    if et and not re.match(r"^\d{1,2}:\d{2}$", et):
        et = ""
    if len(st) == 4:
        st = f"0{st}"
    if len(et) == 4:
        et = f"0{et}"

    color = str(raw.get("color_hex") or "").strip()
    if not re.match(r"^#[0-9a-fA-F]{6}$", color):
        color = pick_course_color(course_name or title)

    return {
        "kind": kind,
        "course_name": course_name,
        "title": title,
        "exam_date": norm_date,
        "start_time": st,
        "end_time": et,
        "location": str(raw.get("location") or "").strip()[:80],
        "seat": str(raw.get("seat") or "").strip()[:24],
        "remind_days_before": 3,
        "color_hex": color,
        "note": str(raw.get("note") or "").strip()[:160],
    }


def _fallback_parse_schedule(ocr_lines: List[str], hint: str, today: dt.date) -> Dict[str, Any]:
    lines = [str(x).strip() for x in (ocr_lines or []) if str(x).strip()]
    joined = "\n".join(lines)

    courses: List[Dict[str, Any]] = []
    memos: List[Dict[str, Any]] = []

    exam_keywords = ("考试", "期末", "期中", "考场", "座位", "闭卷", "开卷", "补考")
    # 1. 先提取含日期+考试特征的行（也可跨相邻两行组合）
    for idx, line in enumerate(lines):
        window = line
        if idx + 1 < len(lines) and not re.search(r"\d{1,2}[-./月]\d{1,2}", line):
            window = f"{line} {lines[idx + 1]}"
        is_exam_line = any(k in line for k in exam_keywords) or (hint == "exam" and re.search(r"\d{1,2}:\d{2}", window))
        if not is_exam_line:
            continue
        m_date = re.search(r"(?:20\d{2}[-./年])?\d{1,2}[-./月]\d{1,2}[日号]?", window)
        if not m_date:
            continue
        m_time = re.search(r"(\d{1,2}:\d{2})\s*[-~至—]\s*(\d{1,2}:\d{2})", window)
        m_seat = re.search(r"(?:座位|座号|第)\s*[:：]?\s*(\d{1,3})\s*(?:号|座)?", window)
        m_loc = re.search(r"([一-龥A-Za-z0-9\-]+(?:教[一二三四五六七]?|楼|馆|室)\s*[A-Za-z0-9\-]*\d{2,4}[A-Za-z]?)", window)

        clean_title = re.sub(r"(20\d{2}[-./年])?\d{1,2}[-./月]\d{1,2}[日号]?", "", line)
        clean_title = re.sub(r"\d{1,2}:\d{2}\s*[-~至—]\s*\d{1,2}:\d{2}", "", clean_title)
        clean_title = re.sub(r"(?:座位|座号)[:：]?\s*\d{1,3}[号座]?", "", clean_title)
        clean_title = re.sub(r"\s+", " ", clean_title).strip(" ·|-:：")
        if not clean_title:
            clean_title = "课程考试"
        san = _sanitize_memo(
            {
                "kind": "exam",
                "course_name": clean_title.split(" ")[0][:24],
                "title": clean_title,
                "exam_date": m_date.group(0),
                "start_time": m_time.group(1) if m_time else "",
                "end_time": m_time.group(2) if m_time else "",
                "location": m_loc.group(1).strip() if m_loc else "",
                "seat": m_seat.group(1) if m_seat else "",
            },
            today,
        )
        if san and not any(x["title"] == san["title"] and x["exam_date"] == san["exam_date"] for x in memos):
            memos.append(san)

    # 2. 提取单行结构化课表（如："周三 3-4节 商法概论 @南教一 111 1-16周"）
    for line in lines:
        m_day = re.search(r"(周[一二三四五六日天]|星期[一二三四五六日天])", line)
        m_node = re.search(r"(?:第?\s*(\d{1,2})\s*[-~到至]\s*(\d{1,2})\s*节)", line)
        if not (m_day and m_node):
            continue
        day = _CN_DAY_MAP.get(m_day.group(1), 1)
        s_node = int(m_node.group(1))
        e_node = max(s_node, int(m_node.group(2)))
        m_wk = re.search(r"(\d{1,2})\s*[-~到至]\s*(\d{1,2})\s*周", line)
        sw = int(m_wk.group(1)) if m_wk else 1
        ew = int(m_wk.group(2)) if m_wk else 16
        wt = "odd" if "单周" in line else ("even" if "双周" in line else "all")
        m_room = re.search(r"@([^\s,，;；]+(?:\s+\d{2,4}[A-Za-z]?)?)", line)
        room = m_room.group(1).strip() if m_room else ""

        name_part = line
        for pat in (m_day.group(0), m_node.group(0), m_wk.group(0) if m_wk else "", f"@{room}" if room else ""):
            if pat:
                name_part = name_part.replace(pat, " ")
        name_part = re.sub(r"(?:单周|双周|每周)", " ", name_part)
        name_part = re.sub(r"\s+", " ", name_part).strip(" ·|-@")
        if name_part:
            san_c = _sanitize_course(
                {
                    "name": name_part[:30],
                    "room": room,
                    "day_of_week": day,
                    "start_node": s_node,
                    "step": min(6, max(1, e_node - s_node + 1)),
                    "start_week": sw,
                    "end_week": ew,
                    "week_type": wt,
                }
            )
            if san_c:
                courses.append(san_c)

    if courses and memos:
        mode = "mixed"
    elif memos and not courses:
        mode = "exam"
    else:
        mode = "timetable" if hint != "exam" else "exam"

    if hint == "weekly_only" and courses:
        # 优先从独立标题行提取「第 X 周」，剔除 1-16周 类区间格式
        single_week: Optional[int] = None
        for ln in lines:
            cleaned_ln = re.sub(r"\d{1,2}\s*[-~到至]\s*\d{1,2}\s*周", " ", ln)
            m_single = re.search(r"第\s*(\d{1,2})\s*周", cleaned_ln)
            if m_single:
                cand_w = int(m_single.group(1))
                if 1 <= cand_w <= 30:
                    single_week = cand_w
                    break
        if single_week is not None:
            for c in courses:
                c["start_week"] = single_week
                c["end_week"] = single_week
                c["week_type"] = "all"

    if not courses and not memos and any(k in joined for k in exam_keywords):
        mode = "exam"

    return {
        "mode": mode,
        "term_name": "",
        "courses": courses,
        "memos": memos,
        "recognized_by": "local_ocr_fallback",
    }


async def parse_schedule_screenshot(
    settings: Dict[str, Any],
    image_base64: str,
    mime_type: str = "image/jpeg",
    ocr_lines: Optional[List[str]] = None,
    hint: str = "auto",
    client_api_key: str = "",
    client_base_url: str = "",
    client_model: str = "",
) -> Dict[str, Any]:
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

    if api_key and data_url:
        user_text = f"今天日期是 {today.strftime('%Y-%m-%d')}（东八区）。"
        if hint == "timetable":
            user_text += "用户标注这张图片为【整学期】高校教务系统总课表截图，请重点精准提取全部课程、所在星期列、起始节次、连堂节数、教室、老师以及完整起止周次与单双周。"
        elif hint == "weekly_only":
            user_text += "用户标注这张图片为【单周】课表截图（如 WakeUp 或教务系统某一周视图，顶部常有「第 X 周」字样）。请识别图上显示的周次 X，将提取出的每门课均设为 start_week=X、end_week=X、week_type=\"all\"；若图上完全未写具体周次则暂按 1-16 周返回。"
        elif hint == "exam":
            user_text += "用户标注这张图片为考试安排或学习备忘截图，请提取全部考试/截止安排。"
        else:
            user_text += "请自动判断截图是整学期课表、考试安排还是两者兼有，并提取全部结构化数据。"
        if ocr_lines:
            snippet = " | ".join(s.strip() for s in ocr_lines[:60] if s.strip())[:1500]
            if snippet:
                user_text += f"\n（辅助OCR文字参考，坐标与格子跨度以图片视觉为准：{snippet}）"

        payload = {
            "model": model,
            "temperature": 0.1,
            "max_tokens": 2200,
            "response_format": {"type": "json_object"},
            "messages": [
                {"role": "system", "content": SCHEDULE_VISION_SYSTEM_PROMPT},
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
            async with httpx.AsyncClient(timeout=32.0) as client:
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

            courses_out: List[Dict[str, Any]] = []
            for item in (parsed.get("courses") or [])[:80]:
                if isinstance(item, dict):
                    c = _sanitize_course(item)
                    if c:
                        courses_out.append(c)
            memos_out: List[Dict[str, Any]] = []
            for item in (parsed.get("memos") or [])[:40]:
                if isinstance(item, dict):
                    memo = _sanitize_memo(item, today)
                    if memo:
                        memos_out.append(memo)

            mode = str(parsed.get("mode") or "").strip().lower()
            if mode not in ("timetable", "exam", "mixed"):
                mode = "mixed" if (courses_out and memos_out) else ("exam" if memos_out else "timetable")

            return {
                "mode": mode,
                "term_name": str(parsed.get("term_name") or "").strip()[:32],
                "courses": courses_out,
                "memos": memos_out,
                "recognized_by": f"ai:{model}",
            }
        except Exception:
            pass

    return _fallback_parse_schedule(ocr_lines or [], hint, today)
