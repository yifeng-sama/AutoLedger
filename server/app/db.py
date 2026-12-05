from __future__ import annotations

import json
import os
import sqlite3
import threading
import time
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Dict, Iterator, List, Optional

from .auth import generate_session_token, hash_password
from .db_crypto import (
    atomic_write_vault,
    decrypt_db_bytes,
    load_plain_sqlite_bytes,
    secure_shred_file,
)

DEFAULT_ADMIN_USERNAME = os.environ.get("DEFAULT_ADMIN_USERNAME", "admin")
DEFAULT_ADMIN_INITIAL_PASSWORD = os.environ.get("DEFAULT_ADMIN_PASSWORD", "changeme123456")

DEFAULT_SETTINGS: Dict[str, str] = {
    "llm_enabled": "false",
    "llm_base_url": "https://api.deepseek.com/v1",
    "llm_api_key": "",
    "llm_model": "deepseek-flash",
    "llm_vision_model": "deepseek-flash",
    "qq_bot_enabled": "false",
    "qq_onebot_url": os.environ.get("QQ_ONEBOT_URL", ""),
    "qq_onebot_token": "",
    "qq_target_type": "private",
    "qq_target_id": "",
    "qq_notify_on_record": "false",
    "qq_daily_report_enabled": "true",
    "qq_daily_report_time": "22:00",
    "dedup_window_seconds": "180",
    "last_daily_report_date": "",
    "last_sub_remind_date": "",
    "monthly_budget_cents": "0",
    "custody_name": "亲属卡/代管",
    "registration_invite_code": os.environ.get("INVITE_CODE", "changeme-invite"),
}


class Database:
    def __init__(
        self,
        db_path: str,
        encryption_key: Optional[bytes] = None,
        flush_delay_seconds: float = 0.0,
    ) -> None:
        self.db_path = db_path
        self._encryption_key = encryption_key
        self.is_encrypted = encryption_key is not None
        self.vault_path = f"{db_path}.enc"
        self._flush_delay_seconds = max(0.0, float(flush_delay_seconds))
        self._mem_conn: Optional[sqlite3.Connection] = None
        self._conn_depth = 0
        self._dirty = False
        self._flush_timer: Optional[threading.Timer] = None
        self._closed = False
        os.makedirs(os.path.dirname(os.path.abspath(db_path)), exist_ok=True)
        self._lock = threading.RLock()
        if self.is_encrypted:
            self._load_or_migrate_vault()
        self._init_schema()

    def _load_or_migrate_vault(self) -> None:
        assert self._encryption_key is not None
        mem = sqlite3.connect(":memory:", timeout=30.0, check_same_thread=False)
        mem.row_factory = sqlite3.Row
        if os.path.exists(self.vault_path):
            blob = Path(self.vault_path).read_bytes()
            raw = decrypt_db_bytes(self._encryption_key, blob)
            mem.deserialize(raw)
            self._mem_conn = mem
            return
        if os.path.exists(self.db_path):
            raw = load_plain_sqlite_bytes(self.db_path)
            mem.deserialize(raw)
            atomic_write_vault(self.vault_path, self._encryption_key, raw)
            # 回读校验加密文件完整无损后，彻底粉碎旧明文库及 WAL 日志
            decrypt_db_bytes(self._encryption_key, Path(self.vault_path).read_bytes())
            for suffix in ("", "-wal", "-shm", "-journal"):
                secure_shred_file(f"{self.db_path}{suffix}")
            self._mem_conn = mem
            return
        self._mem_conn = mem

    def _cancel_flush_timer_locked(self) -> None:
        if self._flush_timer is not None:
            self._flush_timer.cancel()
            self._flush_timer = None

    def flush(self) -> bool:
        """将待落盘的加密内存库立即序列化并原子写入 .enc 文件。"""
        with self._lock:
            self._cancel_flush_timer_locked()
            if not self.is_encrypted or self._encryption_key is None or self._mem_conn is None:
                return False
            if not self._dirty and os.path.exists(self.vault_path):
                return False
            self._mem_conn.commit()
            atomic_write_vault(self.vault_path, self._encryption_key, self._mem_conn.serialize())
            self._dirty = False
            return True

    def close(self) -> None:
        with self._lock:
            self._closed = True
            self._cancel_flush_timer_locked()
            if self._mem_conn is not None:
                try:
                    self._mem_conn.commit()
                    if self.is_encrypted and self._encryption_key is not None:
                        if self._dirty or not os.path.exists(self.vault_path):
                            atomic_write_vault(self.vault_path, self._encryption_key, self._mem_conn.serialize())
                            self._dirty = False
                finally:
                    self._mem_conn.close()
                    self._mem_conn = None

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(self.db_path, timeout=30.0, check_same_thread=False)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        conn.execute("PRAGMA synchronous=NORMAL;")
        conn.execute("PRAGMA busy_timeout=5000;")
        return conn

    @contextmanager
    def connection(self) -> Iterator[sqlite3.Connection]:
        if self.is_encrypted:
            with self._lock:
                assert self._mem_conn is not None
                is_root = self._conn_depth == 0
                before_changes = self._mem_conn.total_changes if is_root else 0
                before_schema = (
                    int(self._mem_conn.execute("PRAGMA schema_version").fetchone()[0])
                    if is_root
                    else 0
                )
                self._conn_depth += 1
                try:
                    yield self._mem_conn
                    if is_root:
                        self._mem_conn.commit()
                        after_changes = self._mem_conn.total_changes
                        after_schema = int(self._mem_conn.execute("PRAGMA schema_version").fetchone()[0])
                        if after_changes != before_changes or after_schema != before_schema or not os.path.exists(self.vault_path):
                            assert self._encryption_key is not None
                            if self._flush_delay_seconds <= 0.0 or not os.path.exists(self.vault_path):
                                self._cancel_flush_timer_locked()
                                atomic_write_vault(self.vault_path, self._encryption_key, self._mem_conn.serialize())
                                self._dirty = False
                            else:
                                self._dirty = True
                                if self._flush_timer is None and not self._closed:
                                    t = threading.Timer(self._flush_delay_seconds, self.flush)
                                    t.daemon = True
                                    t.start()
                                    self._flush_timer = t
                except Exception:
                    if is_root:
                        self._mem_conn.rollback()
                    raise
                finally:
                    self._conn_depth -= 1
            return

        with self._lock:
            conn = self._connect()
            try:
                yield conn
                conn.commit()
            except Exception:
                conn.rollback()
                raise
            finally:
                conn.close()

    def _init_schema(self) -> None:
        now = int(time.time() * 1000)
        with self.connection() as conn:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS users (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    username TEXT NOT NULL UNIQUE,
                    display_name TEXT NOT NULL DEFAULT '',
                    password_hash TEXT NOT NULL,
                    is_admin INTEGER NOT NULL DEFAULT 0,
                    is_active INTEGER NOT NULL DEFAULT 1,
                    monthly_budget_cents INTEGER NOT NULL DEFAULT 0,
                    custody_name TEXT NOT NULL DEFAULT '亲属卡/代管',
                    my_balance_base_cents INTEGER NOT NULL DEFAULT 0,
                    my_balance_base_at INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS user_sessions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL,
                    token TEXT NOT NULL UNIQUE,
                    device_name TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    last_used_at INTEGER NOT NULL
                );

                CREATE INDEX IF NOT EXISTS idx_sessions_token ON user_sessions(token);

                CREATE TABLE IF NOT EXISTS transactions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    client_event_id TEXT NOT NULL UNIQUE,
                    occurred_at INTEGER NOT NULL,
                    amount_cents INTEGER NOT NULL,
                    direction TEXT NOT NULL DEFAULT 'expense',
                    channel TEXT NOT NULL,
                    payment_method TEXT NOT NULL DEFAULT '',
                    card_last4 TEXT NOT NULL DEFAULT '',
                    merchant TEXT NOT NULL DEFAULT '',
                    category TEXT NOT NULL DEFAULT '其他',
                    purpose TEXT NOT NULL DEFAULT '',
                    purpose_source TEXT NOT NULL DEFAULT 'auto',
                    device_name TEXT NOT NULL DEFAULT 'unknown',
                    raw_text TEXT NOT NULL DEFAULT '',
                    owner TEXT NOT NULL DEFAULT 'me',
                    tx_kind TEXT NOT NULL DEFAULT 'normal',
                    reimburse_status TEXT NOT NULL DEFAULT 'none',
                    reimburse_amount_cents INTEGER NOT NULL DEFAULT 0,
                    reimburse_note TEXT NOT NULL DEFAULT '',
                    reimbursed_at INTEGER,
                    aa_total_people INTEGER NOT NULL DEFAULT 0,
                    aa_include_self INTEGER NOT NULL DEFAULT 1,
                    aa_settled_people INTEGER NOT NULL DEFAULT 0,
                    aa_settled_cents INTEGER NOT NULL DEFAULT 0,
                    merged_sources TEXT NOT NULL DEFAULT '[]',
                    merged_event_ids TEXT NOT NULL DEFAULT '[]',
                    confirm_status TEXT NOT NULL DEFAULT 'confirmed',
                    is_deleted INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE INDEX IF NOT EXISTS idx_tx_occurred_at
                    ON transactions(occurred_at DESC);
                CREATE INDEX IF NOT EXISTS idx_tx_dedup
                    ON transactions(is_deleted, direction, amount_cents, occurred_at);

                CREATE TABLE IF NOT EXISTS merchant_memory (
                    user_id INTEGER NOT NULL DEFAULT 1,
                    merchant_key TEXT NOT NULL,
                    category TEXT NOT NULL,
                    purpose TEXT NOT NULL DEFAULT '',
                    hit_count INTEGER NOT NULL DEFAULT 1,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY (user_id, merchant_key)
                );

                CREATE TABLE IF NOT EXISTS settings (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS recurring_rules (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    name TEXT NOT NULL,
                    amount_cents INTEGER NOT NULL,
                    direction TEXT NOT NULL DEFAULT 'expense',
                    category TEXT NOT NULL DEFAULT '居家',
                    owner TEXT NOT NULL DEFAULT 'me',
                    day_of_month INTEGER NOT NULL,
                    payment_method TEXT NOT NULL DEFAULT '固定账单',
                    enabled INTEGER NOT NULL DEFAULT 1,
                    last_run_ym TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS subscriptions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    name TEXT NOT NULL,
                    amount_cents INTEGER NOT NULL DEFAULT 0,
                    billing_cycle TEXT NOT NULL DEFAULT 'monthly',
                    expire_date TEXT NOT NULL,
                    auto_renew INTEGER NOT NULL DEFAULT 1,
                    renew_mode TEXT NOT NULL DEFAULT 'auto',
                    plan_renew INTEGER NOT NULL DEFAULT 1,
                    price_estimated INTEGER NOT NULL DEFAULT 0,
                    price_source TEXT NOT NULL DEFAULT '',
                    last_actual_amount_cents INTEGER NOT NULL DEFAULT 0,
                    last_renewed_at INTEGER NOT NULL DEFAULT 0,
                    remind_days_before INTEGER NOT NULL DEFAULT 5,
                    category TEXT NOT NULL DEFAULT '娱乐',
                    owner TEXT NOT NULL DEFAULT 'me',
                    note TEXT NOT NULL DEFAULT '',
                    enabled INTEGER NOT NULL DEFAULT 1,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS category_budgets (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    ym TEXT NOT NULL,
                    owner TEXT NOT NULL DEFAULT 'me',
                    group_key TEXT NOT NULL,
                    budget_cents INTEGER NOT NULL DEFAULT 0,
                    source TEXT NOT NULL DEFAULT 'manual',
                    updated_at INTEGER NOT NULL,
                    UNIQUE(user_id, ym, owner, group_key)
                );

                CREATE TABLE IF NOT EXISTS planned_expenses (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    title TEXT NOT NULL,
                    amount_cents INTEGER NOT NULL,
                    group_key TEXT NOT NULL DEFAULT 'other',
                    category TEXT NOT NULL DEFAULT '其他',
                    owner TEXT NOT NULL DEFAULT 'me',
                    target_ym TEXT NOT NULL,
                    expected_date TEXT NOT NULL DEFAULT '',
                    status TEXT NOT NULL DEFAULT 'pending',
                    auto_rollover INTEGER NOT NULL DEFAULT 1,
                    rollover_count INTEGER NOT NULL DEFAULT 0,
                    linked_tx_id INTEGER,
                    note TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS phone_plans (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    name TEXT NOT NULL,
                    carrier TEXT NOT NULL DEFAULT '',
                    phone_tail TEXT NOT NULL DEFAULT '',
                    plan_description TEXT NOT NULL DEFAULT '',
                    monthly_fee_cents INTEGER NOT NULL DEFAULT 0,
                    recharge_amount_cents INTEGER NOT NULL DEFAULT 5000,
                    balance_cents INTEGER NOT NULL DEFAULT 0,
                    billing_day INTEGER NOT NULL DEFAULT 1,
                    deduct_mode TEXT NOT NULL DEFAULT 'monthly',
                    low_balance_threshold_cents INTEGER NOT NULL DEFAULT 0,
                    remind_days_before INTEGER NOT NULL DEFAULT 5,
                    category TEXT NOT NULL DEFAULT '居家',
                    owner TEXT NOT NULL DEFAULT 'me',
                    note TEXT NOT NULL DEFAULT '',
                    enabled INTEGER NOT NULL DEFAULT 1,
                    last_deducted_ym TEXT NOT NULL DEFAULT '',
                    last_deducted_date TEXT NOT NULL DEFAULT '',
                    last_recharged_at INTEGER NOT NULL DEFAULT 0,
                    last_recharged_tx_id INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS credit_bills (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    name TEXT NOT NULL,
                    provider TEXT NOT NULL DEFAULT '',
                    repay_day INTEGER NOT NULL DEFAULT 10,
                    auto_repay INTEGER NOT NULL DEFAULT 0,
                    repay_account TEXT NOT NULL DEFAULT '',
                    credit_limit_cents INTEGER NOT NULL DEFAULT 0,
                    available_limit_cents INTEGER NOT NULL DEFAULT 0,
                    monthly_bills_json TEXT NOT NULL DEFAULT '[]',
                    remind_days_before INTEGER NOT NULL DEFAULT 5,
                    category TEXT NOT NULL DEFAULT '购物',
                    owner TEXT NOT NULL DEFAULT 'me',
                    note TEXT NOT NULL DEFAULT '',
                    enabled INTEGER NOT NULL DEFAULT 1,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS friend_loans (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    friend_name TEXT NOT NULL,
                    title TEXT NOT NULL DEFAULT '',
                    amount_cents INTEGER NOT NULL DEFAULT 0,
                    due_ym TEXT NOT NULL DEFAULT '',
                    due_date TEXT NOT NULL DEFAULT '',
                    is_paid INTEGER NOT NULL DEFAULT 0,
                    paid_at INTEGER NOT NULL DEFAULT 0,
                    remind_days_before INTEGER NOT NULL DEFAULT 5,
                    category TEXT NOT NULL DEFAULT '其他',
                    owner TEXT NOT NULL DEFAULT 'me',
                    note TEXT NOT NULL DEFAULT '',
                    enabled INTEGER NOT NULL DEFAULT 1,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS pickup_codes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    code TEXT NOT NULL,
                    station TEXT NOT NULL DEFAULT '',
                    carrier TEXT NOT NULL DEFAULT '',
                    raw_text TEXT NOT NULL DEFAULT '',
                    sender TEXT NOT NULL DEFAULT '',
                    source_device TEXT NOT NULL DEFAULT '',
                    received_at INTEGER NOT NULL,
                    is_picked INTEGER NOT NULL DEFAULT 0,
                    picked_at INTEGER NOT NULL DEFAULT 0,
                    note TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_pickup_codes_user_status
                    ON pickup_codes(user_id, is_picked, received_at DESC);

                CREATE TABLE IF NOT EXISTS import_batches (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    batch_key TEXT NOT NULL UNIQUE,
                    owner TEXT NOT NULL DEFAULT 'me',
                    inserted_count INTEGER NOT NULL DEFAULT 0,
                    overwritten_count INTEGER NOT NULL DEFAULT 0,
                    skipped_count INTEGER NOT NULL DEFAULT 0,
                    total_amount_cents INTEGER NOT NULL DEFAULT 0,
                    sample_merchants_json TEXT NOT NULL DEFAULT '[]',
                    inserted_tx_ids_json TEXT NOT NULL DEFAULT '[]',
                    overwritten_snapshots_json TEXT NOT NULL DEFAULT '[]',
                    is_reverted INTEGER NOT NULL DEFAULT 0,
                    reverted_at INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_import_batches_user
                    ON import_batches(user_id, created_at DESC);

                CREATE TABLE IF NOT EXISTS schedule_settings (
                    user_id INTEGER PRIMARY KEY,
                    term_name TEXT NOT NULL DEFAULT '大二上',
                    term_start_date TEXT NOT NULL DEFAULT '2026-08-31',
                    total_weeks INTEGER NOT NULL DEFAULT 20,
                    time_slots_json TEXT NOT NULL DEFAULT '[]',
                    updated_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS course_items (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    name TEXT NOT NULL,
                    room TEXT NOT NULL DEFAULT '',
                    teacher TEXT NOT NULL DEFAULT '',
                    day_of_week INTEGER NOT NULL,
                    start_node INTEGER NOT NULL,
                    step INTEGER NOT NULL DEFAULT 2,
                    start_week INTEGER NOT NULL DEFAULT 1,
                    end_week INTEGER NOT NULL DEFAULT 16,
                    week_type TEXT NOT NULL DEFAULT 'all',
                    color_hex TEXT NOT NULL DEFAULT '#68D9BA',
                    note TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_course_items_user_day
                    ON course_items(user_id, day_of_week, start_node);

                CREATE TABLE IF NOT EXISTS study_memos (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL DEFAULT 1,
                    kind TEXT NOT NULL DEFAULT 'exam',
                    course_name TEXT NOT NULL DEFAULT '',
                    title TEXT NOT NULL,
                    exam_date TEXT NOT NULL,
                    start_time TEXT NOT NULL DEFAULT '',
                    end_time TEXT NOT NULL DEFAULT '',
                    location TEXT NOT NULL DEFAULT '',
                    seat TEXT NOT NULL DEFAULT '',
                    remind_days_before INTEGER NOT NULL DEFAULT 3,
                    is_done INTEGER NOT NULL DEFAULT 0,
                    color_hex TEXT NOT NULL DEFAULT '#68D9BA',
                    note TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_study_memos_user_date
                    ON study_memos(user_id, is_done, exam_date);
                """
            )

            # 1. 无损迁移 settings 默认项
            for k, v in DEFAULT_SETTINGS.items():
                conn.execute(
                    "INSERT OR IGNORE INTO settings(key, value) VALUES (?, ?)",
                    (k, v),
                )

            # 2. 初始化默认管理员账号（id=1），无损继承所有历史账单、会员、预算与代管设置！
            user_count = conn.execute("SELECT COUNT(*) FROM users").fetchone()[0]
            if user_count == 0:
                budget_row = conn.execute("SELECT value FROM settings WHERE key='monthly_budget_cents'").fetchone()
                custody_row = conn.execute("SELECT value FROM settings WHERE key='custody_name'").fetchone()
                init_budget = int(budget_row["value"] or "0") if budget_row else 0
                init_custody = (custody_row["value"] or "亲属卡/代管") if custody_row else "亲属卡/代管"
                conn.execute(
                    """
                    INSERT INTO users (
                        id, username, display_name, password_hash, is_admin, is_active,
                        monthly_budget_cents, custody_name, created_at, updated_at
                    ) VALUES (1, ?, ?, ?, 1, 1, ?, ?, ?, ?)
                    """,
                    (
                        DEFAULT_ADMIN_USERNAME,
                        DEFAULT_ADMIN_USERNAME,
                        hash_password(DEFAULT_ADMIN_INITIAL_PASSWORD),
                        init_budget,
                        init_custody,
                        now,
                        now,
                    ),
                )

            # 3. 无损迁移旧版 transactions 字段（含 v1.9.0 user_id DEFAULT 1 -> 全部自动归属默认管理员！）
            existing_cols = {
                row["name"] for row in conn.execute("PRAGMA table_info(transactions)").fetchall()
            }
            migrations = [
                ("user_id", "INTEGER NOT NULL DEFAULT 1"),
                ("owner", "TEXT NOT NULL DEFAULT 'me'"),
                ("tx_kind", "TEXT NOT NULL DEFAULT 'normal'"),
                ("reimburse_status", "TEXT NOT NULL DEFAULT 'none'"),
                ("reimburse_amount_cents", "INTEGER NOT NULL DEFAULT 0"),
                ("reimburse_note", "TEXT NOT NULL DEFAULT ''"),
                ("reimbursed_at", "INTEGER"),
                ("aa_total_people", "INTEGER NOT NULL DEFAULT 0"),
                ("aa_include_self", "INTEGER NOT NULL DEFAULT 1"),
                ("aa_settled_people", "INTEGER NOT NULL DEFAULT 0"),
                ("aa_settled_cents", "INTEGER NOT NULL DEFAULT 0"),
                ("confirm_status", "TEXT NOT NULL DEFAULT 'confirmed'"),
            ]
            for col_name, col_def in migrations:
                if col_name not in existing_cols:
                    conn.execute(f"ALTER TABLE transactions ADD COLUMN {col_name} {col_def}")

            # 4. 无损迁移 subscriptions / recurring_rules / planned_expenses 的 user_id
            existing_sub_cols = {
                row["name"] for row in conn.execute("PRAGMA table_info(subscriptions)").fetchall()
            }
            sub_migrations = [
                ("user_id", "INTEGER NOT NULL DEFAULT 1"),
                ("renew_mode", "TEXT NOT NULL DEFAULT 'auto'"),
                ("plan_renew", "INTEGER NOT NULL DEFAULT 1"),
                ("price_estimated", "INTEGER NOT NULL DEFAULT 0"),
                ("price_source", "TEXT NOT NULL DEFAULT ''"),
                ("last_actual_amount_cents", "INTEGER NOT NULL DEFAULT 0"),
                ("last_renewed_at", "INTEGER NOT NULL DEFAULT 0"),
            ]
            added_renew_mode = "renew_mode" not in existing_sub_cols
            for col_name, col_def in sub_migrations:
                if col_name not in existing_sub_cols:
                    conn.execute(f"ALTER TABLE subscriptions ADD COLUMN {col_name} {col_def}")
            if added_renew_mode:
                conn.execute(
                    "UPDATE subscriptions SET renew_mode = CASE WHEN auto_renew = 1 THEN 'auto' ELSE 'manual' END, "
                    "plan_renew = CASE WHEN auto_renew = 1 THEN 1 ELSE 0 END"
                )

            for tbl in ("recurring_rules", "planned_expenses"):
                cols = {row["name"] for row in conn.execute(f"PRAGMA table_info({tbl})").fetchall()}
                if "user_id" not in cols:
                    conn.execute(f"ALTER TABLE {tbl} ADD COLUMN user_id INTEGER NOT NULL DEFAULT 1")

            # 4.5 无损迁移 phone_plans：新增按天均摊日扣模式、已扣基准日与最近关联充值交易 ID
            existing_pp_cols = {
                row["name"] for row in conn.execute("PRAGMA table_info(phone_plans)").fetchall()
            }
            pp_migrations = [
                ("deduct_mode", "TEXT NOT NULL DEFAULT 'monthly'"),
                ("last_deducted_date", "TEXT NOT NULL DEFAULT ''"),
                ("last_recharged_tx_id", "INTEGER NOT NULL DEFAULT 0"),
            ]
            for col_name, col_def in pp_migrations:
                if col_name not in existing_pp_cols:
                    conn.execute(f"ALTER TABLE phone_plans ADD COLUMN {col_name} {col_def}")

            # 4.6 无损迁移 users：新增个人余额校准基线与基准时间戳
            existing_user_cols = {
                row["name"] for row in conn.execute("PRAGMA table_info(users)").fetchall()
            }
            for col_name, col_def in (
                ("my_balance_base_cents", "INTEGER NOT NULL DEFAULT 0"),
                ("my_balance_base_at", "INTEGER NOT NULL DEFAULT 0"),
            ):
                if col_name not in existing_user_cols:
                    conn.execute(f"ALTER TABLE users ADD COLUMN {col_name} {col_def}")

            # 5. 无损升级 category_budgets 唯一约束为 (user_id, ym, owner, group_key)
            cb_cols = {row["name"] for row in conn.execute("PRAGMA table_info(category_budgets)").fetchall()}
            if "user_id" not in cb_cols:
                conn.executescript(
                    """
                    ALTER TABLE category_budgets RENAME TO category_budgets_old;
                    CREATE TABLE category_budgets (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        user_id INTEGER NOT NULL DEFAULT 1,
                        ym TEXT NOT NULL,
                        owner TEXT NOT NULL DEFAULT 'me',
                        group_key TEXT NOT NULL,
                        budget_cents INTEGER NOT NULL DEFAULT 0,
                        source TEXT NOT NULL DEFAULT 'manual',
                        updated_at INTEGER NOT NULL,
                        UNIQUE(user_id, ym, owner, group_key)
                    );
                    INSERT INTO category_budgets (user_id, ym, owner, group_key, budget_cents, source, updated_at)
                    SELECT 1, ym, owner, group_key, budget_cents, source, updated_at FROM category_budgets_old;
                    DROP TABLE category_budgets_old;
                    """
                )

            # 6. 无损升级 merchant_memory 主键为 (user_id, merchant_key)
            mm_cols = {row["name"] for row in conn.execute("PRAGMA table_info(merchant_memory)").fetchall()}
            if "user_id" not in mm_cols:
                conn.executescript(
                    """
                    ALTER TABLE merchant_memory RENAME TO merchant_memory_old;
                    CREATE TABLE merchant_memory (
                        user_id INTEGER NOT NULL DEFAULT 1,
                        merchant_key TEXT NOT NULL,
                        category TEXT NOT NULL,
                        purpose TEXT NOT NULL DEFAULT '',
                        hit_count INTEGER NOT NULL DEFAULT 1,
                        updated_at INTEGER NOT NULL,
                        PRIMARY KEY (user_id, merchant_key)
                    );
                    INSERT INTO merchant_memory (user_id, merchant_key, category, purpose, hit_count, updated_at)
                    SELECT 1, merchant_key, category, purpose, hit_count, updated_at FROM merchant_memory_old;
                    DROP TABLE merchant_memory_old;
                    """
                )

            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_tx_user_owner_time ON transactions(user_id, is_deleted, owner, occurred_at DESC)"
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_tx_reimburse ON transactions(user_id, is_deleted, reimburse_status)"
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_tx_user_confirm ON transactions(user_id, is_deleted, confirm_status, occurred_at DESC)"
            )

    @staticmethod
    def row_to_user(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["id"] = int(d["id"])
        d["display_name"] = (d.get("display_name") or d["username"]).strip()
        d["is_admin"] = bool(d.get("is_admin", 0))
        d["is_active"] = bool(d.get("is_active", 1))
        d["monthly_budget_cents"] = int(d.get("monthly_budget_cents") or 0)
        d["custody_name"] = (d.get("custody_name") or "亲属卡/代管").strip() or "亲属卡/代管"
        return d

    @staticmethod
    def public_user_dict(u: Dict[str, Any]) -> Dict[str, Any]:
        return {
            "id": u["id"],
            "username": u["username"],
            "display_name": u["display_name"],
            "is_admin": u["is_admin"],
            "monthly_budget_cents": u["monthly_budget_cents"],
            "custody_name": u["custody_name"],
            "created_at": u["created_at"],
        }

    @staticmethod
    def row_to_tx(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["user_id"] = int(d.get("user_id") or 1)
        d["amount_yuan"] = round(d["amount_cents"] / 100.0, 2)
        d["owner"] = d.get("owner") or "me"
        d["tx_kind"] = d.get("tx_kind") or "normal"
        d["reimburse_status"] = d.get("reimburse_status") or "none"
        d["reimburse_amount_cents"] = int(d.get("reimburse_amount_cents") or 0)
        d["reimburse_amount_yuan"] = round(d["reimburse_amount_cents"] / 100.0, 2)
        d["reimburse_note"] = d.get("reimburse_note") or ""
        aa_total = max(0, int(d.get("aa_total_people") or 0))
        aa_inc_self = bool(int(d.get("aa_include_self") if d.get("aa_include_self") is not None else 1))
        aa_settled_p = max(0, int(d.get("aa_settled_people") or 0))
        aa_settled_c = max(0, int(d.get("aa_settled_cents") or 0))
        d["aa_total_people"] = aa_total
        d["aa_include_self"] = aa_inc_self
        d["aa_settled_people"] = aa_settled_p
        d["aa_settled_cents"] = aa_settled_c
        amt_c = int(d.get("amount_cents") or 0)
        reimb_c = int(d["reimburse_amount_cents"])
        if aa_total > 0 and (not aa_inc_self or aa_total >= 2):
            owed_p = aa_total - 1 if aa_inc_self else aa_total
            per_p = (amt_c + aa_total // 2) // aa_total
        else:
            owed_p = 0
            per_p = 0
        d["aa_owed_people"] = owed_p
        d["aa_per_person_cents"] = per_p
        target_reimb = reimb_c if reimb_c > 0 else amt_c
        if d["reimburse_status"] == "settled":
            d["aa_remaining_people"] = 0
            d["aa_remaining_cents"] = 0
        elif d["reimburse_status"] == "pending":
            d["aa_remaining_people"] = max(0, owed_p - aa_settled_p) if owed_p > 0 else 0
            d["aa_remaining_cents"] = max(0, target_reimb - aa_settled_c)
        else:
            d["aa_remaining_people"] = 0
            d["aa_remaining_cents"] = 0
        d["confirm_status"] = d.get("confirm_status") or "confirmed"
        d["is_deleted"] = bool(d["is_deleted"])
        try:
            d["merged_sources"] = json.loads(d.get("merged_sources") or "[]")
        except Exception:
            d["merged_sources"] = []
        try:
            d["merged_event_ids"] = json.loads(d.get("merged_event_ids") or "[]")
        except Exception:
            d["merged_event_ids"] = []
        return d

    @staticmethod
    def row_to_recurring(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["user_id"] = int(d.get("user_id") or 1)
        d["amount_yuan"] = round(d["amount_cents"] / 100.0, 2)
        d["enabled"] = bool(d["enabled"])
        return d

    @staticmethod
    def row_to_subscription(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["user_id"] = int(d.get("user_id") or 1)
        d["amount_yuan"] = round(d["amount_cents"] / 100.0, 2)
        renew_mode = (d.get("renew_mode") or ("auto" if d.get("auto_renew", 1) else "manual")).strip()
        if renew_mode not in ("auto", "manual"):
            renew_mode = "auto" if d.get("auto_renew", 1) else "manual"
        d["renew_mode"] = renew_mode
        d["auto_renew"] = renew_mode == "auto"
        d["plan_renew"] = bool(d.get("plan_renew", 1 if renew_mode == "auto" else 0))
        d["price_estimated"] = bool(d.get("price_estimated", 0))
        d["price_source"] = d.get("price_source") or ""
        d["last_actual_amount_cents"] = int(d.get("last_actual_amount_cents") or 0)
        d["last_renewed_at"] = int(d.get("last_renewed_at") or 0)
        d["enabled"] = bool(d["enabled"])
        return d

    # --- 用户与会话管理 ---
    def get_default_admin_user(self) -> Dict[str, Any]:
        with self.connection() as conn:
            row = conn.execute(
                "SELECT * FROM users WHERE is_admin = 1 ORDER BY id ASC LIMIT 1"
            ).fetchone()
            if row is None:
                row = conn.execute("SELECT * FROM users ORDER BY id ASC LIMIT 1").fetchone()
        assert row is not None
        return self.row_to_user(row)

    def find_user_by_id(self, user_id: int) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            row = conn.execute("SELECT * FROM users WHERE id = ?", (user_id,)).fetchone()
        return self.row_to_user(row) if row else None

    def find_user_by_username(self, username: str) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            row = conn.execute(
                "SELECT * FROM users WHERE username = ? COLLATE NOCASE",
                (username.strip(),),
            ).fetchone()
        return self.row_to_user(row) if row else None

    def create_user(
        self,
        username: str,
        password: str,
        display_name: str = "",
        is_admin: bool = False,
    ) -> Dict[str, Any]:
        now = int(time.time() * 1000)
        uname = username.strip()
        dname = display_name.strip() or uname
        with self.connection() as conn:
            cur = conn.execute(
                """
                INSERT INTO users (
                    username, display_name, password_hash, is_admin, is_active,
                    monthly_budget_cents, custody_name, created_at, updated_at
                ) VALUES (?, ?, ?, ?, 1, 0, '亲属卡/代管', ?, ?)
                """,
                (uname, dname, hash_password(password), 1 if is_admin else 0, now, now),
            )
            uid = int(cur.lastrowid)
        u = self.find_user_by_id(uid)
        assert u is not None
        return u

    def update_user_password(self, user_id: int, new_password: str) -> None:
        now = int(time.time() * 1000)
        with self.connection() as conn:
            conn.execute(
                "UPDATE users SET password_hash = ?, updated_at = ? WHERE id = ?",
                (hash_password(new_password), now, user_id),
            )

    def update_user_ledger_profile(
        self,
        user_id: int,
        monthly_budget_cents: Optional[int] = None,
        custody_name: Optional[str] = None,
        display_name: Optional[str] = None,
        my_balance_cents: Optional[int] = None,
        my_balance_base_at: Optional[int] = None,
        reset_my_balance: bool = False,
    ) -> Dict[str, Any]:
        updates: Dict[str, Any] = {}
        if monthly_budget_cents is not None:
            updates["monthly_budget_cents"] = max(0, int(monthly_budget_cents))
        if custody_name is not None:
            updates["custody_name"] = custody_name.strip()[:24] or "亲属卡/代管"
        if display_name is not None and display_name.strip():
            updates["display_name"] = display_name.strip()[:24]
        if reset_my_balance:
            updates["my_balance_base_cents"] = 0
            updates["my_balance_base_at"] = 0
        elif my_balance_cents is not None:
            updates["my_balance_base_cents"] = int(my_balance_cents)
            updates["my_balance_base_at"] = int(my_balance_base_at or int(time.time() * 1000))
        if updates:
            updates["updated_at"] = int(time.time() * 1000)
            set_sql = ", ".join(f"{k} = ?" for k in updates.keys())
            with self.connection() as conn:
                conn.execute(f"UPDATE users SET {set_sql} WHERE id = ?", list(updates.values()) + [user_id])
        u = self.find_user_by_id(user_id)
        assert u is not None
        return u

    def list_users_with_stats(self) -> List[Dict[str, Any]]:
        with self.connection() as conn:
            rows = conn.execute(
                """
                SELECT u.*,
                       (SELECT COUNT(*) FROM transactions t WHERE t.user_id = u.id AND t.is_deleted = 0 AND t.confirm_status = 'confirmed') AS tx_count,
                       (SELECT COUNT(*) FROM subscriptions s WHERE s.user_id = u.id AND s.enabled = 1) AS sub_count
                FROM users u
                ORDER BY u.id ASC
                """
            ).fetchall()
        out = []
        for r in rows:
            u = self.public_user_dict(self.row_to_user(r))
            u["tx_count"] = int(r["tx_count"] or 0)
            u["sub_count"] = int(r["sub_count"] or 0)
            out.append(u)
        return out

    def create_session(self, user_id: int, device_name: str = "") -> str:
        tok = generate_session_token()
        now = int(time.time() * 1000)
        with self.connection() as conn:
            conn.execute(
                "INSERT INTO user_sessions(user_id, token, device_name, created_at, last_used_at) VALUES (?, ?, ?, ?, ?)",
                (user_id, tok, device_name.strip()[:32], now, now),
            )
        return tok

    def resolve_session_user(self, token: str) -> Optional[Dict[str, Any]]:
        if not token or not token.startswith("alu_"):
            return None
        with self.connection() as conn:
            row = conn.execute(
                """
                SELECT u.* FROM user_sessions s
                JOIN users u ON u.id = s.user_id
                WHERE s.token = ? AND u.is_active = 1
                """,
                (token,),
            ).fetchone()
            if row:
                conn.execute(
                    "UPDATE user_sessions SET last_used_at = ? WHERE token = ?",
                    (int(time.time() * 1000), token),
                )
        return self.row_to_user(row) if row else None

    def revoke_session(self, token: str) -> None:
        if not token:
            return
        with self.connection() as conn:
            conn.execute("DELETE FROM user_sessions WHERE token = ?", (token,))

    def revoke_other_sessions(self, user_id: int, keep_token: str = "") -> int:
        """修改密码后自动吊销该账号下其他设备的旧会话令牌。"""
        with self.connection() as conn:
            if keep_token:
                cur = conn.execute(
                    "DELETE FROM user_sessions WHERE user_id = ? AND token != ?",
                    (user_id, keep_token),
                )
            else:
                cur = conn.execute(
                    "DELETE FROM user_sessions WHERE user_id = ?",
                    (user_id,),
                )
            return int(cur.rowcount or 0)

    def list_user_sessions(self, user_id: int, current_token: str = "") -> List[Dict[str, Any]]:
        """列出指定账号下的活跃设备会话（不返回明文 Token）。"""
        with self.connection() as conn:
            rows = conn.execute(
                """
                SELECT id, token, device_name, created_at, last_used_at
                FROM user_sessions
                WHERE user_id = ?
                ORDER BY last_used_at DESC, id DESC
                """,
                (user_id,),
            ).fetchall()
        out: List[Dict[str, Any]] = []
        for r in rows:
            tok = str(r["token"] or "")
            out.append(
                {
                    "id": int(r["id"]),
                    "device_name": str(r["device_name"] or "") or "未命名设备",
                    "created_at": int(r["created_at"] or 0),
                    "last_used_at": int(r["last_used_at"] or 0),
                    "is_current": bool(current_token and tok == current_token),
                }
            )
        return out

    def revoke_session_by_id(self, user_id: int, session_id: int) -> bool:
        with self.connection() as conn:
            cur = conn.execute(
                "DELETE FROM user_sessions WHERE id = ? AND user_id = ?",
                (session_id, user_id),
            )
            return int(cur.rowcount or 0) > 0

    def prune_stale_sessions(self, max_idle_days: int = 90) -> int:
        cutoff = int(time.time() * 1000) - max(1, int(max_idle_days)) * 86_400_000
        with self.connection() as conn:
            cur = conn.execute("DELETE FROM user_sessions WHERE last_used_at < ?", (cutoff,))
            return int(cur.rowcount or 0)

    def prune_old_import_batches(self, max_age_days: int = 90) -> int:
        cutoff = int(time.time() * 1000) - max(1, int(max_age_days)) * 86_400_000
        with self.connection() as conn:
            cur = conn.execute("DELETE FROM import_batches WHERE created_at < ?", (cutoff,))
            return int(cur.rowcount or 0)

    def get_settings(self) -> Dict[str, Any]:
        with self.connection() as conn:
            rows = conn.execute("SELECT key, value FROM settings").fetchall()
            raw = {r["key"]: r["value"] for r in rows}
        merged = {**DEFAULT_SETTINGS, **raw}
        return {
            "llm_enabled": merged["llm_enabled"].lower() == "true",
            "llm_base_url": merged["llm_base_url"],
            "llm_api_key": merged["llm_api_key"],
            "llm_model": merged["llm_model"] or "deepseek-flash",
            "llm_vision_model": merged.get("llm_vision_model") or "deepseek-flash",
            "qq_bot_enabled": merged["qq_bot_enabled"].lower() == "true",
            "qq_onebot_url": merged["qq_onebot_url"],
            "qq_onebot_token": merged["qq_onebot_token"],
            "qq_target_type": merged["qq_target_type"],
            "qq_target_id": merged["qq_target_id"],
            "qq_notify_on_record": merged["qq_notify_on_record"].lower() == "true",
            "qq_daily_report_enabled": merged["qq_daily_report_enabled"].lower() == "true",
            "qq_daily_report_time": merged["qq_daily_report_time"],
            "dedup_window_seconds": int(merged["dedup_window_seconds"] or "180"),
            "last_daily_report_date": merged.get("last_daily_report_date", ""),
            "last_sub_remind_date": merged.get("last_sub_remind_date", ""),
            "monthly_budget_cents": int(merged.get("monthly_budget_cents") or "0"),
            "custody_name": (merged.get("custody_name") or "亲属卡/代管").strip() or "亲属卡/代管",
            "registration_invite_code": merged.get("registration_invite_code", ""),
        }

    def set_setting(self, key: str, value: Any) -> None:
        str_val = "true" if value is True else ("false" if value is False else str(value))
        with self.connection() as conn:
            conn.execute(
                "INSERT INTO settings(key, value) VALUES (?, ?) "
                "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                (key, str_val),
            )

    def update_settings(self, updates: Dict[str, Any]) -> Dict[str, Any]:
        with self.connection() as conn:
            for k, v in updates.items():
                if v is None:
                    continue
                str_val = "true" if v is True else ("false" if v is False else str(v))
                conn.execute(
                    "INSERT INTO settings(key, value) VALUES (?, ?) "
                    "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                    (k, str_val),
                )
        return self.get_settings()

    def get_merchant_memory(self, merchant_key: str, user_id: int = 1) -> Optional[Dict[str, Any]]:
        key = merchant_key.strip().lower()
        if not key:
            return None
        with self.connection() as conn:
            row = conn.execute(
                "SELECT * FROM merchant_memory WHERE user_id = ? AND merchant_key = ?",
                (user_id, key),
            ).fetchone()
            return dict(row) if row else None

    def upsert_merchant_memory(self, merchant: str, category: str, purpose: str, user_id: int = 1) -> None:
        key = merchant.strip().lower()
        if not key or len(key) < 2:
            return
        now = int(time.time() * 1000)
        with self.connection() as conn:
            conn.execute(
                """
                INSERT INTO merchant_memory(user_id, merchant_key, category, purpose, hit_count, updated_at)
                VALUES (?, ?, ?, ?, 1, ?)
                ON CONFLICT(user_id, merchant_key) DO UPDATE SET
                    category = excluded.category,
                    purpose = CASE WHEN excluded.purpose != '' THEN excluded.purpose ELSE merchant_memory.purpose END,
                    hit_count = merchant_memory.hit_count + 1,
                    updated_at = excluded.updated_at
                """,
                (user_id, key, category, purpose.strip(), now),
            )

    def list_merchant_memories(self, limit: int = 200, user_id: int = 1) -> List[Dict[str, Any]]:
        with self.connection() as conn:
            rows = conn.execute(
                "SELECT * FROM merchant_memory WHERE user_id = ? ORDER BY hit_count DESC, updated_at DESC LIMIT ?",
                (user_id, limit),
            ).fetchall()
            return [dict(r) for r in rows]

    def find_tx_by_id(self, tx_id: int, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute(
                    "SELECT * FROM transactions WHERE id = ? AND user_id = ?", (tx_id, user_id)
                ).fetchone()
            else:
                row = conn.execute("SELECT * FROM transactions WHERE id = ?", (tx_id,)).fetchone()
            return self.row_to_tx(row) if row else None

    def find_tx_by_client_event_id(self, client_event_id: str, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute(
                    "SELECT * FROM transactions WHERE client_event_id = ? AND user_id = ?",
                    (client_event_id, user_id),
                ).fetchone()
            else:
                row = conn.execute(
                    "SELECT * FROM transactions WHERE client_event_id = ?",
                    (client_event_id,),
                ).fetchone()
            if row:
                return self.row_to_tx(row)
            like_pattern = f'%"{client_event_id}"%'
            if user_id is not None:
                rows = conn.execute(
                    "SELECT * FROM transactions WHERE user_id = ? AND merged_event_ids LIKE ? ORDER BY id DESC LIMIT 10",
                    (user_id, like_pattern),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM transactions WHERE merged_event_ids LIKE ? ORDER BY id DESC LIMIT 10",
                    (like_pattern,),
                ).fetchall()
            for r in rows:
                tx = self.row_to_tx(r)
                if client_event_id in tx["merged_event_ids"]:
                    return tx
            return None

    def list_recurring_rules(self, user_id: Optional[int] = None) -> List[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                rows = conn.execute(
                    "SELECT * FROM recurring_rules WHERE user_id = ? ORDER BY enabled DESC, day_of_month ASC, id ASC",
                    (user_id,),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM recurring_rules ORDER BY enabled DESC, day_of_month ASC, id ASC"
                ).fetchall()
            return [self.row_to_recurring(r) for r in rows]

    def find_recurring_rule(self, rule_id: int, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute("SELECT * FROM recurring_rules WHERE id = ? AND user_id = ?", (rule_id, user_id)).fetchone()
            else:
                row = conn.execute("SELECT * FROM recurring_rules WHERE id = ?", (rule_id,)).fetchone()
            return self.row_to_recurring(row) if row else None

    def list_subscriptions(self, user_id: Optional[int] = None) -> List[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                rows = conn.execute(
                    "SELECT * FROM subscriptions WHERE user_id = ? ORDER BY enabled DESC, expire_date ASC, id ASC",
                    (user_id,),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM subscriptions ORDER BY enabled DESC, expire_date ASC, id ASC"
                ).fetchall()
            return [self.row_to_subscription(r) for r in rows]

    def find_subscription(self, sub_id: int, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute("SELECT * FROM subscriptions WHERE id = ? AND user_id = ?", (sub_id, user_id)).fetchone()
            else:
                row = conn.execute("SELECT * FROM subscriptions WHERE id = ?", (sub_id,)).fetchone()
            return self.row_to_subscription(row) if row else None

    @staticmethod
    def row_to_phone_plan(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["user_id"] = int(d.get("user_id") or 1)
        d["monthly_fee_cents"] = int(d.get("monthly_fee_cents") or 0)
        d["monthly_fee_yuan"] = round(d["monthly_fee_cents"] / 100.0, 2)
        d["recharge_amount_cents"] = int(d.get("recharge_amount_cents") or 0)
        d["recharge_amount_yuan"] = round(d["recharge_amount_cents"] / 100.0, 2)
        d["balance_cents"] = int(d.get("balance_cents") or 0)
        d["balance_yuan"] = round(d["balance_cents"] / 100.0, 2)
        d["low_balance_threshold_cents"] = int(d.get("low_balance_threshold_cents") or 0)
        d["low_balance_threshold_yuan"] = round(d["low_balance_threshold_cents"] / 100.0, 2)
        d["billing_day"] = int(d.get("billing_day") or 1)
        d["remind_days_before"] = int(d.get("remind_days_before") or 5)
        d["enabled"] = bool(d.get("enabled", 1))
        d["last_recharged_at"] = int(d.get("last_recharged_at") or 0)
        return d

    def list_phone_plans(self, user_id: Optional[int] = None) -> List[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                rows = conn.execute(
                    "SELECT * FROM phone_plans WHERE user_id = ? ORDER BY enabled DESC, id ASC",
                    (user_id,),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM phone_plans ORDER BY enabled DESC, id ASC"
                ).fetchall()
            return [self.row_to_phone_plan(r) for r in rows]

    def find_phone_plan(self, plan_id: int, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute("SELECT * FROM phone_plans WHERE id = ? AND user_id = ?", (plan_id, user_id)).fetchone()
            else:
                row = conn.execute("SELECT * FROM phone_plans WHERE id = ?", (plan_id,)).fetchone()
            return self.row_to_phone_plan(row) if row else None

    @staticmethod
    def row_to_credit_bill(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["user_id"] = int(d.get("user_id") or 1)
        d["repay_day"] = int(d.get("repay_day") or 10)
        d["auto_repay"] = bool(d.get("auto_repay", 0))
        d["credit_limit_cents"] = int(d.get("credit_limit_cents") or 0)
        d["available_limit_cents"] = int(d.get("available_limit_cents") or 0)
        d["remind_days_before"] = int(d.get("remind_days_before") or 5)
        d["enabled"] = bool(d.get("enabled", 1))
        return d

    def list_credit_bills(self, user_id: Optional[int] = None) -> List[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                rows = conn.execute(
                    "SELECT * FROM credit_bills WHERE user_id = ? ORDER BY enabled DESC, id ASC",
                    (user_id,),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM credit_bills ORDER BY enabled DESC, id ASC"
                ).fetchall()
            return [self.row_to_credit_bill(r) for r in rows]

    def find_credit_bill(self, bill_id: int, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute("SELECT * FROM credit_bills WHERE id = ? AND user_id = ?", (bill_id, user_id)).fetchone()
            else:
                row = conn.execute("SELECT * FROM credit_bills WHERE id = ?", (bill_id,)).fetchone()
            return self.row_to_credit_bill(row) if row else None

    @staticmethod
    def row_to_friend_loan(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["user_id"] = int(d.get("user_id") or 1)
        d["amount_cents"] = int(d.get("amount_cents") or 0)
        d["is_paid"] = bool(d.get("is_paid", 0))
        d["paid_at"] = int(d.get("paid_at") or 0)
        d["remind_days_before"] = int(d.get("remind_days_before") or 5)
        d["enabled"] = bool(d.get("enabled", 1))
        return d

    def list_friend_loans(self, user_id: Optional[int] = None) -> List[Dict[str, Any]]:
        order_sql = "ORDER BY is_paid ASC, CASE WHEN due_date = '' THEN '9999-99-99' ELSE due_date END ASC, id DESC"
        with self.connection() as conn:
            if user_id is not None:
                rows = conn.execute(
                    f"SELECT * FROM friend_loans WHERE user_id = ? {order_sql}",
                    (user_id,),
                ).fetchall()
            else:
                rows = conn.execute(f"SELECT * FROM friend_loans {order_sql}").fetchall()
            return [self.row_to_friend_loan(r) for r in rows]

    def find_friend_loan(self, loan_id: int, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute("SELECT * FROM friend_loans WHERE id = ? AND user_id = ?", (loan_id, user_id)).fetchone()
            else:
                row = conn.execute("SELECT * FROM friend_loans WHERE id = ?", (loan_id,)).fetchone()
            return self.row_to_friend_loan(row) if row else None

    @staticmethod
    def row_to_pickup_code(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["user_id"] = int(d.get("user_id") or 1)
        d["received_at"] = int(d.get("received_at") or 0)
        d["is_picked"] = bool(d.get("is_picked", 0))
        d["picked_at"] = int(d.get("picked_at") or 0)
        d["created_at"] = int(d.get("created_at") or 0)
        d["updated_at"] = int(d.get("updated_at") or 0)
        return d

    def list_pickup_codes(
        self,
        user_id: Optional[int] = None,
        include_picked: bool = True,
        limit: int = 80,
    ) -> List[Dict[str, Any]]:
        where = ["1 = 1"]
        params: List[Any] = []
        if user_id is not None:
            where.append("user_id = ?")
            params.append(user_id)
        if not include_picked:
            where.append("is_picked = 0")
        params.append(max(1, min(int(limit), 200)))
        with self.connection() as conn:
            rows = conn.execute(
                f"SELECT * FROM pickup_codes WHERE {' AND '.join(where)} "
                "ORDER BY is_picked ASC, received_at DESC, id DESC LIMIT ?",
                params,
            ).fetchall()
            return [self.row_to_pickup_code(r) for r in rows]

    def find_pickup_code(self, item_id: int, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute(
                    "SELECT * FROM pickup_codes WHERE id = ? AND user_id = ?",
                    (item_id, user_id),
                ).fetchone()
            else:
                row = conn.execute("SELECT * FROM pickup_codes WHERE id = ?", (item_id,)).fetchone()
            return self.row_to_pickup_code(row) if row else None

    def find_recent_duplicate_pickup_code(
        self,
        user_id: int,
        code: str,
        received_at: int,
        unpicked_window_ms: int = 24 * 3600 * 1000,
        picked_window_ms: int = 10 * 60 * 1000,
    ) -> Optional[Dict[str, Any]]:
        norm_code = (code or "").strip().upper()
        if not norm_code:
            return None
        with self.connection() as conn:
            rows = conn.execute(
                """
                SELECT * FROM pickup_codes
                WHERE user_id = ? AND UPPER(TRIM(code)) = ?
                ORDER BY received_at DESC, id DESC
                LIMIT 5
                """,
                (user_id, norm_code),
            ).fetchall()
        for r in rows:
            item = self.row_to_pickup_code(r)
            delta = abs(int(received_at) - int(item["received_at"]))
            if not item["is_picked"] and delta <= unpicked_window_ms:
                return item
            if item["is_picked"] and delta <= picked_window_ms:
                return item
        return None

    def get_category_budgets_map(self, ym: str, owner: str = "me", user_id: int = 1) -> Dict[str, int]:
        with self.connection() as conn:
            rows = conn.execute(
                "SELECT group_key, budget_cents FROM category_budgets WHERE user_id = ? AND ym = ? AND owner = ?",
                (user_id, ym, owner),
            ).fetchall()
        return {r["group_key"]: int(r["budget_cents"] or 0) for r in rows}

    def upsert_category_budgets(
        self,
        ym: str,
        owner: str,
        items: List[tuple[str, int]],
        source: str = "manual",
        user_id: int = 1,
    ) -> Dict[str, int]:
        now = int(time.time() * 1000)
        with self.connection() as conn:
            for group_key, budget_cents in items:
                conn.execute(
                    """
                    INSERT INTO category_budgets(user_id, ym, owner, group_key, budget_cents, source, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(user_id, ym, owner, group_key) DO UPDATE SET
                        budget_cents = excluded.budget_cents,
                        source = excluded.source,
                        updated_at = excluded.updated_at
                    """,
                    (user_id, ym, owner, group_key, max(0, int(budget_cents)), source, now),
                )
        return self.get_category_budgets_map(ym, owner, user_id=user_id)

    @staticmethod
    def row_to_planned_expense(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["user_id"] = int(d.get("user_id") or 1)
        d["amount_cents"] = int(d.get("amount_cents") or 0)
        d["amount_yuan"] = round(d["amount_cents"] / 100.0, 2)
        d["auto_rollover"] = bool(d.get("auto_rollover", 1))
        d["rollover_count"] = int(d.get("rollover_count") or 0)
        return d

    def list_planned_expenses(
        self,
        owner: Optional[str] = None,
        target_ym: Optional[str] = None,
        status: Optional[str] = None,
        user_id: Optional[int] = None,
    ) -> List[Dict[str, Any]]:
        where = ["1 = 1"]
        params: List[Any] = []
        if user_id is not None:
            where.append("user_id = ?")
            params.append(user_id)
        if owner in ("me", "custody"):
            where.append("owner = ?")
            params.append(owner)
        if target_ym:
            where.append("target_ym = ?")
            params.append(target_ym)
        if status in ("pending", "paid", "cancelled"):
            where.append("status = ?")
            params.append(status)
        with self.connection() as conn:
            rows = conn.execute(
                f"SELECT * FROM planned_expenses WHERE {' AND '.join(where)} "
                "ORDER BY CASE WHEN status='pending' THEN 0 ELSE 1 END, target_ym ASC, expected_date ASC, id DESC",
                params,
            ).fetchall()
        return [self.row_to_planned_expense(r) for r in rows]

    def find_planned_expense(self, item_id: int, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute("SELECT * FROM planned_expenses WHERE id = ? AND user_id = ?", (item_id, user_id)).fetchone()
            else:
                row = conn.execute("SELECT * FROM planned_expenses WHERE id = ?", (item_id,)).fetchone()
            return self.row_to_planned_expense(row) if row else None

    # --- 课程表与考试/学习备忘（按用户隔离） ---

    def get_schedule_settings(self, user_id: int = 1) -> Dict[str, Any]:
        from .schedule_vision import (
            DEFAULT_TERM_NAME,
            DEFAULT_TERM_START,
            DEFAULT_TOTAL_WEEKS,
            normalize_time_slots,
        )

        with self.connection() as conn:
            row = conn.execute(
                "SELECT * FROM schedule_settings WHERE user_id = ?", (user_id,)
            ).fetchone()
        if not row:
            return {
                "user_id": user_id,
                "term_name": DEFAULT_TERM_NAME,
                "term_start_date": DEFAULT_TERM_START,
                "total_weeks": DEFAULT_TOTAL_WEEKS,
                "time_slots": normalize_time_slots(None),
                "updated_at": 0,
            }
        try:
            raw_slots = json.loads(row["time_slots_json"] or "[]")
        except Exception:
            raw_slots = []
        return {
            "user_id": int(row["user_id"]),
            "term_name": (row["term_name"] or DEFAULT_TERM_NAME),
            "term_start_date": (row["term_start_date"] or DEFAULT_TERM_START),
            "total_weeks": int(row["total_weeks"] or DEFAULT_TOTAL_WEEKS),
            "time_slots": normalize_time_slots(raw_slots if isinstance(raw_slots, list) else None),
            "updated_at": int(row["updated_at"] or 0),
        }

    def upsert_schedule_settings(
        self,
        user_id: int,
        term_name: Optional[str] = None,
        term_start_date: Optional[str] = None,
        total_weeks: Optional[int] = None,
        time_slots: Optional[List[Dict[str, Any]]] = None,
    ) -> Dict[str, Any]:
        from .schedule_vision import normalize_time_slots

        cur = self.get_schedule_settings(user_id=user_id)
        next_name = term_name.strip() if (term_name is not None and term_name.strip()) else cur["term_name"]
        next_start = term_start_date.strip() if term_start_date else cur["term_start_date"]
        next_weeks = max(1, min(30, int(total_weeks))) if total_weeks is not None else cur["total_weeks"]
        next_slots = normalize_time_slots(time_slots) if time_slots is not None else cur["time_slots"]
        now_ms = int(time.time() * 1000)
        with self.connection() as conn:
            conn.execute(
                """
                INSERT INTO schedule_settings(user_id, term_name, term_start_date, total_weeks, time_slots_json, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT(user_id) DO UPDATE SET
                    term_name = excluded.term_name,
                    term_start_date = excluded.term_start_date,
                    total_weeks = excluded.total_weeks,
                    time_slots_json = excluded.time_slots_json,
                    updated_at = excluded.updated_at
                """,
                (user_id, next_name, next_start, next_weeks, json.dumps(next_slots, ensure_ascii=False), now_ms),
            )
        return self.get_schedule_settings(user_id=user_id)

    @staticmethod
    def row_to_course(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["id"] = int(d["id"])
        d["user_id"] = int(d.get("user_id") or 1)
        d["day_of_week"] = int(d["day_of_week"])
        d["start_node"] = int(d["start_node"])
        d["step"] = int(d.get("step") or 2)
        d["start_week"] = int(d.get("start_week") or 1)
        d["end_week"] = int(d.get("end_week") or 16)
        return d

    def list_courses(self, user_id: int = 1) -> List[Dict[str, Any]]:
        with self.connection() as conn:
            rows = conn.execute(
                "SELECT * FROM course_items WHERE user_id = ? ORDER BY day_of_week ASC, start_node ASC, id ASC",
                (user_id,),
            ).fetchall()
        return [self.row_to_course(r) for r in rows]

    def find_course(self, course_id: int, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute("SELECT * FROM course_items WHERE id = ? AND user_id = ?", (course_id, user_id)).fetchone()
            else:
                row = conn.execute("SELECT * FROM course_items WHERE id = ?", (course_id,)).fetchone()
        return self.row_to_course(row) if row else None

    @staticmethod
    def row_to_study_memo(row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["id"] = int(d["id"])
        d["user_id"] = int(d.get("user_id") or 1)
        d["remind_days_before"] = int(d.get("remind_days_before") or 3)
        d["is_done"] = bool(d.get("is_done", 0))
        return d

    def list_study_memos(self, user_id: int = 1) -> List[Dict[str, Any]]:
        with self.connection() as conn:
            rows = conn.execute(
                "SELECT * FROM study_memos WHERE user_id = ? ORDER BY is_done ASC, exam_date ASC, start_time ASC, id DESC",
                (user_id,),
            ).fetchall()
        return [self.row_to_study_memo(r) for r in rows]

    def find_study_memo(self, memo_id: int, user_id: Optional[int] = None) -> Optional[Dict[str, Any]]:
        with self.connection() as conn:
            if user_id is not None:
                row = conn.execute("SELECT * FROM study_memos WHERE id = ? AND user_id = ?", (memo_id, user_id)).fetchone()
            else:
                row = conn.execute("SELECT * FROM study_memos WHERE id = ?", (memo_id,)).fetchone()
        return self.row_to_study_memo(row) if row else None

    def create_atomic_backup(self, dest_path: str, encrypted: Optional[bool] = None) -> str:
        """
        生成完全一致的迁移快照：
        - 启用落盘加密时，直接从受保护内存序列化并以 ALDB1 AES-256-GCM 密文写入（绝不在磁盘落地明文）；
        - 非加密模式下使用 SQLite 在线备份 API（安全兼容 WAL 模式）。
        """
        os.makedirs(os.path.dirname(os.path.abspath(dest_path)), exist_ok=True)
        if os.path.exists(dest_path):
            os.remove(dest_path)
        use_enc = self.is_encrypted if encrypted is None else bool(encrypted)
        if use_enc:
            if self._encryption_key is None:
                raise ValueError("当前数据库未开启落盘加密，无法生成密文保险库备份")
            with self._lock:
                with self.connection() as src:
                    raw = src.serialize()
                atomic_write_vault(dest_path, self._encryption_key, raw)
            return dest_path

        with self.connection() as src:
            dst = sqlite3.connect(dest_path)
            try:
                src.backup(dst)
                dst.commit()
            finally:
                dst.close()
        return dest_path
