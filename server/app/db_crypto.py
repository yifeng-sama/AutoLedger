from __future__ import annotations

import os
import sqlite3
from typing import Optional

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

VAULT_MAGIC = b"ALDB1\x00"
VAULT_VERSION = 1
VAULT_FLAGS = 0
SALT_LEN = 16
NONCE_LEN = 12
HEADER_LEN = len(VAULT_MAGIC) + 2 + SALT_LEN  # 6 + 2 + 16 = 24 bytes
SQLITE_HEADER = b"SQLite format 3\x00"

_MASTER_EXPLICIT_SALT = b"autoledger-db-master-v1"
_MASTER_EXPLICIT_INFO = b"autoledger-db-key-explicit"
_MASTER_TRANSPORT_SALT = b"autoledger-db-vault-salt-v1"
_MASTER_TRANSPORT_INFO = b"autoledger-db-at-rest-aes256gcm-v1"
_COMMIT_KEY_INFO = b"autoledger-db-commit-v1"


class DatabaseVaultError(ValueError):
    """数据库密文保险库解密、认证或完整性校验失败。"""


def derive_db_master_key(db_encryption_key: str = "", transport_secret: str = "") -> bytes:
    """
    派生 256-bit 数据库落盘主密钥：
    - 优先使用独立 DB_ENCRYPTION_KEY；
    - 未单独配置时，从 TRANSPORT_SECRET 经独立 HKDF 域隔离派生。
    """
    explicit = (db_encryption_key or "").strip()
    if explicit:
        return HKDF(
            algorithm=hashes.SHA256(),
            length=32,
            salt=_MASTER_EXPLICIT_SALT,
            info=_MASTER_EXPLICIT_INFO,
        ).derive(explicit.encode("utf-8"))

    fallback = (transport_secret or "").strip()
    if fallback:
        return HKDF(
            algorithm=hashes.SHA256(),
            length=32,
            salt=_MASTER_TRANSPORT_SALT,
            info=_MASTER_TRANSPORT_INFO,
        ).derive(fallback.encode("utf-8"))

    raise ValueError("启用数据库落盘加密需要配置 DB_ENCRYPTION_KEY 或 TRANSPORT_SECRET")


def _derive_commit_key(master_key: bytes, salt: bytes) -> bytes:
    return HKDF(
        algorithm=hashes.SHA256(),
        length=32,
        salt=salt,
        info=_COMMIT_KEY_INFO,
    ).derive(master_key)


def encrypt_db_bytes(master_key: bytes, raw_sqlite: bytes) -> bytes:
    """
    使用每笔提交独立 16B 随机盐 + 12B 随机 Nonce 派生密钥，以 AES-256-GCM 整库加密为 ALDB1 格式。
    HEADER（24B）作为 GCM AAD 参与完整性保护，防止密文头部被篡改。
    """
    if len(master_key) != 32:
        raise ValueError("数据库主密钥长度必须为 32 字节")
    if not raw_sqlite.startswith(SQLITE_HEADER):
        raise ValueError("仅允许加密标准 SQLite 3 二进制镜像")

    salt = os.urandom(SALT_LEN)
    nonce = os.urandom(NONCE_LEN)
    commit_key = _derive_commit_key(master_key, salt)
    header = VAULT_MAGIC + bytes([VAULT_VERSION, VAULT_FLAGS]) + salt
    ct = AESGCM(commit_key).encrypt(nonce, raw_sqlite, header)
    return header + nonce + ct


def decrypt_db_bytes(master_key: bytes, blob: bytes) -> bytes:
    """校验 ALDB1 头部、GCM 认证标签与 SQLite 文件头，任一异常即抛出 DatabaseVaultError。"""
    if len(master_key) != 32:
        raise DatabaseVaultError("数据库主密钥长度非法")
    min_len = HEADER_LEN + NONCE_LEN + len(SQLITE_HEADER) + 16
    if len(blob) < min_len:
        raise DatabaseVaultError("数据库密文文件过短或已损坏")
    if not blob.startswith(VAULT_MAGIC):
        raise DatabaseVaultError("非法的加密数据库标识（非 ALDB1 格式）")

    ver = blob[len(VAULT_MAGIC)]
    if ver != VAULT_VERSION:
        raise DatabaseVaultError(f"不支持的加密数据库版本：{ver}")

    header = blob[:HEADER_LEN]
    salt = header[-SALT_LEN:]
    nonce = blob[HEADER_LEN : HEADER_LEN + NONCE_LEN]
    ct = blob[HEADER_LEN + NONCE_LEN :]
    commit_key = _derive_commit_key(master_key, salt)
    try:
        raw = AESGCM(commit_key).decrypt(nonce, ct, header)
    except Exception as exc:
        raise DatabaseVaultError("数据库解密或完整性校验失败：请检查 DB_ENCRYPTION_KEY / 密文是否被篡改") from exc

    if not raw.startswith(SQLITE_HEADER):
        raise DatabaseVaultError("解密结果不是有效的 SQLite 数据库")
    return normalize_sqlite_bytes_for_memory(raw)


def normalize_sqlite_bytes_for_memory(raw: bytes) -> bytes:
    """将磁盘 WAL 模式头标志 (bytes[18:20]=02 02) 规范化为 01 01，确保 sqlite3 memdb VFS 可安全反序列化。"""
    if len(raw) >= 20 and raw.startswith(SQLITE_HEADER) and raw[18:20] != b"\x01\x01":
        buf = bytearray(raw)
        buf[18] = 1
        buf[19] = 1
        return bytes(buf)
    return raw


def atomic_write_vault(vault_path: str, master_key: bytes, raw_sqlite: bytes) -> None:
    """写入同目录临时文件 -> fsync -> chmod 0600 -> 原子 replace，避免异常断电损坏主保险库。"""
    abs_path = os.path.abspath(vault_path)
    parent = os.path.dirname(abs_path)
    os.makedirs(parent, exist_ok=True)
    encrypted = encrypt_db_bytes(master_key, raw_sqlite)
    tmp_path = f"{abs_path}.tmp.{os.getpid()}"
    try:
        fd = os.open(tmp_path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "wb") as f:
            f.write(encrypted)
            f.flush()
            os.fsync(f.fileno())
        os.chmod(tmp_path, 0o600)
        os.replace(tmp_path, abs_path)
        os.chmod(abs_path, 0o600)
        try:
            dir_fd = os.open(parent, os.O_RDONLY)
            try:
                os.fsync(dir_fd)
            finally:
                os.close(dir_fd)
        except OSError:
            pass
    except Exception:
        try:
            if os.path.exists(tmp_path):
                os.unlink(tmp_path)
        except OSError:
            pass
        raise


def load_plain_sqlite_bytes(plain_db_path: str) -> bytes:
    """安全打开明文 SQLite（自动合并 WAL 日志），导出干净一致且兼容内存 VFS 的单文件二进制镜像。"""
    src = sqlite3.connect(plain_db_path, timeout=30.0)
    mem = sqlite3.connect(":memory:")
    try:
        src.backup(mem)
        return normalize_sqlite_bytes_for_memory(mem.serialize())
    finally:
        mem.close()
        src.close()


def secure_shred_file(path: str) -> None:
    """全零覆写 + fsync 后删除旧明文数据库文件，消除残余痕迹。"""
    if not path or not os.path.exists(path):
        return
    try:
        size = os.path.getsize(path)
        if size > 0:
            with open(path, "r+b") as f:
                rem = size
                zero_chunk = b"\x00" * min(65536, size)
                while rem > 0:
                    n = min(len(zero_chunk), rem)
                    f.write(zero_chunk[:n])
                    rem -= n
                f.flush()
                os.fsync(f.fileno())
    except OSError:
        pass
    finally:
        try:
            if os.path.exists(path):
                os.unlink(path)
        except OSError:
            pass


def read_table_counts_from_sqlite_bytes(raw_sqlite: bytes, tables: Optional[list[str]] = None) -> dict[str, int]:
    """在不写明文文件的前提下，于内存中核对指定表（或所有已存在表）行数。"""
    targets = tables or ["users", "transactions", "course_items", "study_memos", "subscriptions"]
    conn = sqlite3.connect(":memory:")
    try:
        conn.deserialize(raw_sqlite)
        existing = {
            str(r[0])
            for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()
        }
        counts: dict[str, int] = {}
        for t in targets:
            if t in existing:
                row = conn.execute(f"SELECT COUNT(*) FROM {t}").fetchone()
                counts[t] = int(row[0]) if row else 0
        return counts
    finally:
        conn.close()
