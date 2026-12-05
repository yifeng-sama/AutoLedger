from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import secrets
import threading
import time
from typing import Any, Dict, Optional, Tuple

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import x25519
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from kyber_py.ml_kem import ML_KEM_768

PROTOCOL_VERSION = 1
PROTOCOL_VERSION_PQ = 2
PQ_SUITE = "X25519+ML-KEM-768+PSK+AES-256-GCM"
RPC_AAD = b"autoledger-rpc-v1"
RPC_V2_AAD_PREFIX = b"autoledger-rpc-v2:"
KEY_DOMAIN = "autoledger-transport-v1:"
TICKET_DOMAIN = "autoledger-ota-ticket-v1:"
PQ_HKDF_INFO_PREFIX = "autoledger-pq-v2:"
PQ_INIT_MAC_PREFIX = "autoledger-pq-init-v2:"
PQ_HS_C2S_PREFIX = "autoledger-pq-hs-c2s:"
PQ_HS_S2C_PREFIX = "autoledger-pq-hs-s2c:"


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


class PQKeyExpiredError(ValueError):
    """临时后量子密钥已轮换或过期，需重新拉取公钥。"""


class PQAuthError(ValueError):
    """后量子握手 MAC 校验失败。"""


def derive_pq_session_key(
    ss_x25519: bytes,
    ss_mlkem: bytes,
    transport_secret: str,
    client_salt: bytes,
    key_id: str,
) -> bytes:
    """
    结合经典 ECDH (X25519)、NIST FIPS 203 后量子 KEM (ML-KEM-768) 与 PSK (TRANSPORT_SECRET)，
    经 HKDF-SHA256 派生 256-bit 会话密钥（任一算法未破即保证安全，兼顾抗量子与前向保密）。
    """
    if len(ss_x25519) != 32 or len(ss_mlkem) != 32:
        raise ValueError("共享秘密长度非法")
    if len(client_salt) < 16:
        raise ValueError("client_salt 长度非法")
    psk = derive_transport_key(transport_secret)
    ikm = ss_x25519 + ss_mlkem + psk
    info = f"{PQ_HKDF_INFO_PREFIX}{key_id}".encode("utf-8")
    return HKDF(
        algorithm=hashes.SHA256(),
        length=32,
        salt=client_salt,
        info=info,
    ).derive(ikm)


def _hmac_sha256_hex(key: bytes, msg: str) -> str:
    return hmac.new(key, msg.encode("utf-8"), hashlib.sha256).hexdigest()


class PQSessionManager:
    """
    线程安全的后量子混合密钥轮换与会话管理器：
    - 临时 X25519 + ML-KEM-768 密钥对每 6 小时自动轮换，旧密钥保留 30 分钟宽限期，彻底实现前向保密；
    - 会话密钥仅存于进程内存，默认 12 小时过期或进程重启后自动失效，不落盘、不可回溯。
    """

    def __init__(
        self,
        key_ttl_seconds: int = 21_600,
        grace_seconds: int = 1_800,
        session_ttl_seconds: int = 43_200,
        max_sessions: int = 4096,
    ) -> None:
        self._key_ttl = max(60, int(key_ttl_seconds))
        self._grace = max(10, int(grace_seconds))
        self._session_ttl = max(60, int(session_ttl_seconds))
        self._max_sessions = max(64, int(max_sessions))
        self._lock = threading.Lock()
        self._keys: Dict[str, Dict[str, Any]] = {}
        self._current_key_id: str = ""
        self._sessions: Dict[str, Tuple[bytes, int]] = {}

    def _rotate_key_locked(self, now: int) -> Dict[str, Any]:
        # 清理超过宽限期的旧临时密钥（从内存中移除私钥引用）
        expired_kids = [
            kid for kid, rec in self._keys.items() if now > int(rec["exp"]) + self._grace
        ]
        for kid in expired_kids:
            self._keys.pop(kid, None)

        sk_x = x25519.X25519PrivateKey.generate()
        pk_x_bytes = sk_x.public_key().public_bytes(
            encoding=serialization.Encoding.Raw,
            format=serialization.PublicFormat.Raw,
        )
        ek_pq, dk_pq = ML_KEM_768.keygen()
        kid = secrets.token_hex(8)
        rec = {
            "key_id": kid,
            "exp": now + self._key_ttl,
            "sk_x": sk_x,
            "dk_pq": dk_pq,
            "pk_x_b64": base64.b64encode(pk_x_bytes).decode("ascii"),
            "ek_pq_b64": base64.b64encode(ek_pq).decode("ascii"),
        }
        self._keys[kid] = rec
        self._current_key_id = kid
        return rec

    def _active_key_locked(self, now: int) -> Dict[str, Any]:
        rec = self._keys.get(self._current_key_id)
        if rec is None or now >= int(rec["exp"]):
            return self._rotate_key_locked(now)
        return rec

    def get_public_bundle(self, transport_secret: str) -> Dict[str, Any]:
        psk = derive_transport_key(transport_secret)
        now = int(time.time())
        with self._lock:
            rec = self._active_key_locked(now)
            kid = str(rec["key_id"])
            exp = int(rec["exp"])
            pk_x_b64 = str(rec["pk_x_b64"])
            ek_pq_b64 = str(rec["ek_pq_b64"])
        mac = _hmac_sha256_hex(psk, f"{PQ_INIT_MAC_PREFIX}{kid}:{exp}:{pk_x_b64}:{ek_pq_b64}")
        return {
            "v": PROTOCOL_VERSION_PQ,
            "suite": PQ_SUITE,
            "key_id": kid,
            "exp": exp,
            "x25519_pub": pk_x_b64,
            "mlkem_ek": ek_pq_b64,
            "mac": mac,
        }

    def complete_handshake(
        self,
        transport_secret: str,
        key_id: str,
        client_x25519_pub_b64: str,
        mlkem_ct_b64: str,
        client_salt_b64: str,
        client_mac: str,
    ) -> Dict[str, Any]:
        now = int(time.time())
        clean_kid = (key_id or "").strip()
        with self._lock:
            rec = self._keys.get(clean_kid)
            if rec is None or now > int(rec["exp"]) + self._grace:
                raise PQKeyExpiredError("服务端临时后量子密钥已轮换或过期，请重新拉取")
            sk_x: x25519.X25519PrivateKey = rec["sk_x"]
            dk_pq: bytes = rec["dk_pq"]

        try:
            client_pk_bytes = base64.b64decode(client_x25519_pub_b64.strip(), validate=True)
            mlkem_ct = base64.b64decode(mlkem_ct_b64.strip(), validate=True)
            client_salt = base64.b64decode(client_salt_b64.strip(), validate=True)
        except Exception as exc:
            raise ValueError("后量子握手参数 Base64 格式错误") from exc

        if len(client_pk_bytes) != 32:
            raise ValueError("client X25519 公钥长度非法")
        if len(mlkem_ct) != 1088:
            raise ValueError("ML-KEM-768 密文长度非法")
        if len(client_salt) < 16 or len(client_salt) > 64:
            raise ValueError("client_salt 长度非法")

        try:
            peer_pub = x25519.X25519PublicKey.from_public_bytes(client_pk_bytes)
            ss_x25519 = sk_x.exchange(peer_pub)
            ss_mlkem = ML_KEM_768.decaps(dk_pq, mlkem_ct)
        except Exception as exc:
            raise PQAuthError("后量子解封或密钥协商失败") from exc

        session_key = derive_pq_session_key(ss_x25519, ss_mlkem, transport_secret, client_salt, clean_kid)
        expected_c2s = _hmac_sha256_hex(
            session_key,
            f"{PQ_HS_C2S_PREFIX}{clean_kid}:{client_x25519_pub_b64.strip()}:{client_salt_b64.strip()}",
        )
        if not hmac.compare_digest(expected_c2s, (client_mac or "").strip().lower()):
            raise PQAuthError("后量子握手密钥确认失败，请检查 TRANSPORT_SECRET 是否一致")

        sid = secrets.token_hex(16)
        sess_exp = now + self._session_ttl
        with self._lock:
            if len(self._sessions) >= self._max_sessions:
                expired = [k for k, (_, e) in self._sessions.items() if now > e]
                for k in expired:
                    self._sessions.pop(k, None)
                if len(self._sessions) >= self._max_sessions:
                    oldest_sid = min(self._sessions.items(), key=lambda kv: kv[1][1])[0]
                    self._sessions.pop(oldest_sid, None)
            self._sessions[sid] = (session_key, sess_exp)

        server_mac = _hmac_sha256_hex(session_key, f"{PQ_HS_S2C_PREFIX}{sid}:{sess_exp}")
        return {
            "v": PROTOCOL_VERSION_PQ,
            "suite": PQ_SUITE,
            "sid": sid,
            "exp": sess_exp,
            "server_mac": server_mac,
        }

    def get_session_key(self, sid: str) -> Optional[bytes]:
        clean_sid = (sid or "").strip()
        if not clean_sid:
            return None
        now = int(time.time())
        with self._lock:
            entry = self._sessions.get(clean_sid)
            if entry is None:
                return None
            skey, exp = entry
            if now > exp:
                self._sessions.pop(clean_sid, None)
                return None
            return skey


def encrypt_envelope_v2(session_key: bytes, sid: str, payload: Dict[str, Any]) -> Dict[str, Any]:
    """使用后量子混合协商得到的会话密钥 + AES-256-GCM 打包 v2 加密信封。"""
    iv = os.urandom(12)
    aad = f"autoledger-rpc-v2:{sid}".encode("ascii")
    raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    ct = AESGCM(session_key).encrypt(iv, raw, aad)
    return {
        "v": PROTOCOL_VERSION_PQ,
        "sid": sid,
        "iv": base64.b64encode(iv).decode("ascii"),
        "ct": base64.b64encode(ct).decode("ascii"),
    }


def decrypt_envelope_v2(session_key: bytes, envelope: Dict[str, Any]) -> Tuple[str, Dict[str, Any]]:
    """校验 v2 会话标识与 GCM 认证标签，解密并还原 JSON 对象。"""
    if not isinstance(envelope, dict) or int(envelope.get("v") or 0) != PROTOCOL_VERSION_PQ:
        raise ValueError("不支持的加密信封版本")
    sid = str(envelope.get("sid") or "").strip()
    iv_b64 = str(envelope.get("iv") or "").strip()
    ct_b64 = str(envelope.get("ct") or "").strip()
    if not sid or not iv_b64 or not ct_b64:
        raise ValueError("v2 加密信封缺少 sid / iv / ct 字段")
    try:
        iv = base64.b64decode(iv_b64, validate=True)
        ct = base64.b64decode(ct_b64, validate=True)
    except Exception as exc:
        raise ValueError("v2 加密信封 Base64 格式错误") from exc
    if len(iv) != 12 or len(ct) < 16:
        raise ValueError("v2 加密信封长度非法")

    aad = f"autoledger-rpc-v2:{sid}".encode("ascii")
    try:
        raw = AESGCM(session_key).decrypt(iv, ct, aad)
    except Exception as exc:
        raise ValueError("v2 会话密钥解密失败") from exc
    data = json.loads(raw.decode("utf-8"))
    if not isinstance(data, dict):
        raise ValueError("解密后的载荷不是 JSON 对象")
    return sid, data
