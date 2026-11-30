from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import threading
import time
from typing import Any, Dict, Tuple

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

PROTOCOL_VERSION = 1
RPC_AAD = b"autoledger-rpc-v1"
KEY_DOMAIN = "autoledger-transport-v1:"
TICKET_DOMAIN = "autoledger-ota-ticket-v1:"


def derive_transport_key(secret: str) -> bytes:
    """将用户/部署配置的 TRANSPORT_SECRET 派生为 256-bit AES 密钥（与 Android 端字节级一致）。"""
    clean = (secret or "").strip()
    if not clean:
        raise ValueError("TRANSPORT_SECRET 不能为空")
    return hashlib.sha256(f"{KEY_DOMAIN}{clean}".encode("utf-8")).digest()


def encrypt_envelope(secret: str, payload: Dict[str, Any]) -> Dict[str, Any]:
    """将明文 JSON 对象使用 AES-256-GCM 加密打包为标准信封。"""
    key = derive_transport_key(secret)
    iv = os.urandom(12)
    raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    ct = AESGCM(key).encrypt(iv, raw, RPC_AAD)
    return {
        "v": PROTOCOL_VERSION,
        "iv": base64.b64encode(iv).decode("ascii"),
        "ct": base64.b64encode(ct).decode("ascii"),
    }


def decrypt_envelope(secret: str, envelope: Dict[str, Any]) -> Dict[str, Any]:
    """校验版本与 GCM 完整性标签，解密并还原 JSON 对象。"""
    if not isinstance(envelope, dict) or int(envelope.get("v") or 0) != PROTOCOL_VERSION:
        raise ValueError("不支持的加密信封版本")
    iv_b64 = str(envelope.get("iv") or "").strip()
    ct_b64 = str(envelope.get("ct") or "").strip()
    if not iv_b64 or not ct_b64:
        raise ValueError("加密信封缺少 iv 或 ct 字段")
    try:
        iv = base64.b64decode(iv_b64, validate=True)
        ct = base64.b64decode(ct_b64, validate=True)
    except Exception as exc:
        raise ValueError("加密信封 Base64 格式错误") from exc
    if len(iv) != 12 or len(ct) < 16:
        raise ValueError("加密信封长度非法")

    key = derive_transport_key(secret)
    try:
        raw = AESGCM(key).decrypt(iv, ct, RPC_AAD)
    except Exception as exc:
        raise ValueError("解密失败：请检查手机与云端的传输加密密钥（TRANSPORT_SECRET）是否一致") from exc
    data = json.loads(raw.decode("utf-8"))
    if not isinstance(data, dict):
        raise ValueError("解密后的载荷不是 JSON 对象")
    return data


class ReplayGuard:
    """防重放窗口校验器：拒绝过期数据包或重复使用的 nonce。"""

    def __init__(self, max_skew_ms: int = 300_000, max_entries: int = 8192) -> None:
        self._max_skew_ms = max_skew_ms
        self._max_entries = max_entries
        self._lock = threading.Lock()
        self._seen: Dict[str, int] = {}

    def verify_and_record(self, ts_ms: int, nonce: str) -> Tuple[bool, str]:
        now_ms = int(time.time() * 1000)
        if abs(now_ms - int(ts_ms)) > self._max_skew_ms:
            return False, "请求时间戳偏差超过 5 分钟，请检查手机与服务器系统时间"
        clean_nonce = (nonce or "").strip()
        if len(clean_nonce) < 8 or len(clean_nonce) > 128:
            return False, "缺少合法的防重放随机串 (nonce)"

        cutoff = now_ms - (self._max_skew_ms * 2)
        with self._lock:
            if len(self._seen) > self._max_entries or len(self._seen) % 256 == 0:
                expired = [k for k, v in self._seen.items() if v < cutoff]
                for k in expired:
                    self._seen.pop(k, None)
            if clean_nonce in self._seen:
                return False, "检测到重复请求（已拦截重放攻击）"
            self._seen[clean_nonce] = now_ms
        return True, ""


def create_download_ticket(secret: str, ttl_seconds: int = 600) -> str:
    """生成仅限下载 OTA 安装包的短效 HMAC 票据，避免在明文下载流中暴露账号会话令牌。"""
    exp = int(time.time()) + max(60, ttl_seconds)
    key = derive_transport_key(secret)
    sig = hmac.new(key, f"{TICKET_DOMAIN}{exp}".encode("utf-8"), hashlib.sha256).hexdigest()[:32]
    return f"{exp}.{sig}"


def verify_download_ticket(secret: str, ticket: str) -> bool:
    if not secret or not ticket or "." not in ticket:
        return False
    parts = ticket.strip().split(".", 1)
    if len(parts) != 2:
        return False
    try:
        exp = int(parts[0])
    except ValueError:
        return False
    if exp < int(time.time()):
        return False
    key = derive_transport_key(secret)
    expected = hmac.new(key, f"{TICKET_DOMAIN}{exp}".encode("utf-8"), hashlib.sha256).hexdigest()[:32]
    return hmac.compare_digest(parts[1], expected)
