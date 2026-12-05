from __future__ import annotations

import asyncio
import datetime as dt
import os
import time
from pathlib import Path
from typing import Any, Dict, List, Optional

from .db import Database
from .db_crypto import atomic_write_vault
from .qq_bot import TZ_SHANGHAI

SNAPSHOT_PREFIX = "auto_ledger-"
SNAPSHOT_SUFFIX = ".db.enc"


def create_encrypted_snapshot(
    db: Database,
    backups_dir: Path,
    keep_days: int = 7,
    date_tag: Optional[str] = None,
) -> Optional[Path]:
    """
    将当前加密库刷新落盘，并生成每日一份 ALDB1 加密快照（权限 0600），
    自动按修改时间保留最近 keep_days 份并清理更早快照。
    """
    if not db.is_encrypted or db._encryption_key is None:
        return None
    backups_dir.mkdir(parents=True, exist_ok=True)
    try:
        os.chmod(backups_dir, 0o700)
    except OSError:
        pass

    tag = (date_tag or dt.datetime.now(TZ_SHANGHAI).strftime("%Y%m%d")).strip()
    dest_path = backups_dir / f"{SNAPSHOT_PREFIX}{tag}{SNAPSHOT_SUFFIX}"

    db.flush()
    with db._lock:
        if db._mem_conn is not None:
            raw = db._mem_conn.serialize()
        else:
            return None
        atomic_write_vault(str(dest_path), db._encryption_key, raw)

    keep = max(1, int(keep_days))
    snapshots = sorted(
        backups_dir.glob(f"{SNAPSHOT_PREFIX}*{SNAPSHOT_SUFFIX}"),
        key=lambda p: (p.stat().st_mtime, p.name),
        reverse=True,
    )
    for stale in snapshots[keep:]:
        try:
            stale.unlink()
        except OSError:
            pass

    return dest_path


def list_encrypted_snapshots(backups_dir: Path) -> List[Dict[str, Any]]:
    if not backups_dir.is_dir():
        return []
    snapshots = sorted(
        backups_dir.glob(f"{SNAPSHOT_PREFIX}*{SNAPSHOT_SUFFIX}"),
        key=lambda p: (p.stat().st_mtime, p.name),
        reverse=True,
    )
    out: List[Dict[str, Any]] = []
    for p in snapshots:
        st = p.stat()
        out.append(
            {
                "file_name": p.name,
                "size_bytes": int(st.st_size),
                "modified_at": int(st.st_mtime * 1000),
            }
        )
    return out


async def encrypted_backup_scheduler(
    db: Database,
    stop_event: asyncio.Event,
    backups_dir: Path,
    keep_days: int = 7,
) -> None:
    """每日自动检查生成当天 ALDB1 加密快照并定期清理 90 天前的失效会话与历史导入快照。"""
    try:
        await asyncio.wait_for(stop_event.wait(), timeout=10.0)
        return
    except asyncio.TimeoutError:
        pass

    while not stop_event.is_set():
        try:
            if db.is_encrypted:
                today_tag = dt.datetime.now(TZ_SHANGHAI).strftime("%Y%m%d")
                target = backups_dir / f"{SNAPSHOT_PREFIX}{today_tag}{SNAPSHOT_SUFFIX}"
                if not target.exists():
                    create_encrypted_snapshot(db, backups_dir, keep_days=keep_days, date_tag=today_tag)
            db.prune_stale_sessions(90)
            db.prune_old_import_batches(90)
        except Exception:
            pass
        try:
            await asyncio.wait_for(stop_event.wait(), timeout=3600.0)
        except asyncio.TimeoutError:
            continue
