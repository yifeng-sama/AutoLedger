from __future__ import annotations

import asyncio
import calendar
import datetime as dt
import time
from typing import Any, Dict, List

from .db import Database
from .dedup import ingest_transaction
from .models import TransactionIngest
from .qq_bot import TZ_SHANGHAI, notify_transaction_if_enabled


async def execute_recurring_rule(db: Database, rule: Dict[str, Any], force: bool = False) -> Dict[str, Any] | None:
    """将单条周期固定账单写入 transactions，同月防重。"""
    now = dt.datetime.now(TZ_SHANGHAI)
    ym = now.strftime("%Y-%m")
    if not force and rule.get("last_run_ym") == ym:
        return None

    suffix = f"{ym}-{int(time.time())}" if force else ym
    event_id = f"rec-{rule['id']}-{suffix}"
    ingest = TransactionIngest(
        client_event_id=event_id,
        occurred_at=int(time.time() * 1000),
        amount_cents=int(rule["amount_cents"]),
        direction=rule.get("direction") or "expense",
        channel="recurring",
        payment_method=rule.get("payment_method") or "固定账单",
        merchant=rule["name"],
        category=rule.get("category") or "居家",
        purpose=f"{rule['name']}（每月固定）",
        purpose_source="user",
        device_name="自动固定账单",
        owner=rule.get("owner") or "me",
        tx_kind="normal",
    )
    rule_uid = int(rule.get("user_id") or 1)
    status, merged, tx = await ingest_transaction(db, ingest, user_id=rule_uid)
    now_ms = int(time.time() * 1000)
    with db.connection() as conn:
        conn.execute(
            "UPDATE recurring_rules SET last_run_ym = ?, updated_at = ? WHERE id = ?",
            (ym, now_ms, rule["id"]),
        )
    if status == "created" and rule_uid == 1:
        await notify_transaction_if_enabled(db, tx, merged=merged)
    return tx


async def run_due_recurring_rules(db: Database) -> List[Dict[str, Any]]:
    now = dt.datetime.now(TZ_SHANGHAI)
    ym = now.strftime("%Y-%m")
    days_in_month = calendar.monthrange(now.year, now.month)[1]
    created: List[Dict[str, Any]] = []

    for rule in db.list_recurring_rules():
        if not rule["enabled"]:
            continue
        if rule.get("last_run_ym") == ym:
            continue
        target_day = min(int(rule["day_of_month"]), days_in_month)
        if now.day >= target_day:
            tx = await execute_recurring_rule(db, rule, force=False)
            if tx is not None:
                created.append(tx)
    return created


async def recurring_scheduler(db: Database, stop_event: asyncio.Event) -> None:
    """后台轻定时循环：启动检查一次，之后每 30 分钟检查一次到日固定账单。"""
    while not stop_event.is_set():
        try:
            await run_due_recurring_rules(db)
        except Exception:
            pass
        try:
            await asyncio.wait_for(stop_event.wait(), timeout=1800.0)
        except asyncio.TimeoutError:
            continue
