#!/usr/bin/env python3
"""
AutoLedger 数据库落盘密文保险库（ALDB1 AES-256-GCM）离线运维工具。

用法（从环境变量 DB_ENCRYPTION_KEY 或 TRANSPORT_SECRET 读取密钥）：
  python db_vault_tool.py verify  <vault.db.enc>
  python db_vault_tool.py encrypt <plain.db> <vault.db.enc> [--shred-src]
  python db_vault_tool.py decrypt <vault.db.enc> <plain.db>
"""
from __future__ import annotations

import argparse
import json
import os
import sqlite3
import sys
from pathlib import Path

from app.db_crypto import (
    atomic_write_vault,
    decrypt_db_bytes,
    derive_db_master_key,
    load_plain_sqlite_bytes,
    read_table_counts_from_sqlite_bytes,
    secure_shred_file,
)


def _resolve_key_from_env() -> bytes:
    db_key = os.environ.get("DB_ENCRYPTION_KEY", "")
    tr_sec = os.environ.get("TRANSPORT_SECRET", "")
    return derive_db_master_key(db_encryption_key=db_key, transport_secret=tr_sec)


def main() -> int:
    parser = argparse.ArgumentParser(description="AutoLedger ALDB1 加密数据库运维工具")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_ver = sub.add_parser("verify", help="在内存中验证密文保险库完整性并输出各表行数")
    p_ver.add_argument("vault_path")

    p_enc = sub.add_parser("encrypt", help="将明文 SQLite 数据库加密为 ALDB1 保险库")
    p_enc.add_argument("plain_path")
    p_enc.add_argument("vault_path")
    p_enc.add_argument("--shred-src", action="store_true", help="加密并校验通过后粉碎原明文 .db / -wal / -shm")

    p_dec = sub.add_parser("decrypt", help="将 ALDB1 密文保险库解密导出为标准明文 SQLite")
    p_dec.add_argument("vault_path")
    p_dec.add_argument("plain_path")

    args = parser.parse_args()
    master_key = _resolve_key_from_env()

    if args.cmd == "verify":
        blob = Path(args.vault_path).read_bytes()
        raw = decrypt_db_bytes(master_key, blob)
        counts = read_table_counts_from_sqlite_bytes(raw)
        print(json.dumps({"ok": True, "vault_bytes": len(blob), "sqlite_bytes": len(raw), "counts": counts}, ensure_ascii=False))
        return 0

    if args.cmd == "encrypt":
        raw = load_plain_sqlite_bytes(args.plain_path)
        counts_src = read_table_counts_from_sqlite_bytes(raw)
        atomic_write_vault(args.vault_path, master_key, raw)
        # 严格回读解密校验一致
        raw_check = decrypt_db_bytes(master_key, Path(args.vault_path).read_bytes())
        counts_dst = read_table_counts_from_sqlite_bytes(raw_check)
        if counts_src != counts_dst:
            raise RuntimeError(f"加密校验行数不一致: src={counts_src}, dst={counts_dst}")
        if args.shred_src:
            for suffix in ("", "-wal", "-shm", "-journal"):
                secure_shred_file(f"{args.plain_path}{suffix}")
        print(json.dumps({"ok": True, "vault_path": args.vault_path, "shredded": bool(args.shred_src), "counts": counts_dst}, ensure_ascii=False))
        return 0

    if args.cmd == "decrypt":
        blob = Path(args.vault_path).read_bytes()
        raw = decrypt_db_bytes(master_key, blob)
        dst_path = os.path.abspath(args.plain_path)
        os.makedirs(os.path.dirname(dst_path), exist_ok=True)
        mem = sqlite3.connect(":memory:")
        dst = sqlite3.connect(dst_path)
        try:
            mem.deserialize(raw)
            mem.backup(dst)
            dst.commit()
        finally:
            dst.close()
            mem.close()
        os.chmod(dst_path, 0o600)
        print(json.dumps({"ok": True, "plain_path": dst_path, "sqlite_bytes": len(raw)}, ensure_ascii=False))
        return 0

    return 1


if __name__ == "__main__":
    sys.exit(main())
