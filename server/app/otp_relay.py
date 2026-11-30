from __future__ import annotations

import asyncio
import secrets
import threading
import time
from typing import Any, Dict, List, Optional


class OtpRelayStore:
    """
    零落盘纯内存加密短信验证码中继仓库：
    - 绝不写入 SQLite 硬盘、绝不记录明文、服务端绝不尝试解密 ct_b64；
    - 严格按 user_id 多账号隔离；
    - 每条密文默认 300 秒（最长 600 秒）后自动从内存粉碎，支持「手动拉取后阅后即焚」；
    - 支持 asyncio.Event 毫秒级长轮询唤醒（/api/otp/wait），授权设备可在后台秒级弹出系统到达通知。
    """

    def __init__(self, max_items_per_user: int = 20, max_waiters_per_user: int = 6) -> None:
        self._lock = threading.Lock()
        self._max_items = max_items_per_user
        self._max_waiters = max(1, max_waiters_per_user)
        self._by_user: Dict[int, List[Dict[str, Any]]] = {}
        self._waiters: Dict[int, List[asyncio.Event]] = {}

    def _prune_locked(self, user_id: int, now_ms: int) -> List[Dict[str, Any]]:
        bucket = self._by_user.get(user_id)
        if not bucket:
            return []
        alive = [x for x in bucket if int(x["expires_at"]) > now_ms]
        if alive:
            self._by_user[user_id] = alive
        else:
            self._by_user.pop(user_id, None)
        return alive

    def push(
        self,
        user_id: int,
        source_device: str,
        cipher: str,
        salt_b64: str,
        nonce_b64: str,
        ct_b64: str,
        ttl_seconds: int = 300,
    ) -> Dict[str, Any]:
        now_ms = int(time.time() * 1000)
        ttl_clamped = max(30, min(600, int(ttl_seconds)))
        expires_at = now_ms + ttl_clamped * 1000
        item = {
            "id": f"otp_{secrets.token_hex(8)}",
            "user_id": user_id,
            "source_device": (source_device or "Android").strip()[:32] or "Android",
            "cipher": (cipher or "chacha20-poly1305-pbkdf2-sha512").strip()[:64],
            "salt_b64": salt_b64.strip(),
            "nonce_b64": nonce_b64.strip(),
            "ct_b64": ct_b64.strip(),
            "created_at": now_ms,
            "expires_at": expires_at,
        }
        with self._lock:
            alive = self._prune_locked(user_id, now_ms)
            alive.insert(0, item)
            if len(alive) > self._max_items:
                alive = alive[: self._max_items]
            self._by_user[user_id] = alive
            waiters = list(self._waiters.get(user_id, ()))
        for ev in waiters:
            try:
                ev.set()
            except Exception:
                pass
        return {
            "id": item["id"],
            "source_device": item["source_device"],
            "created_at": item["created_at"],
            "expires_at": item["expires_at"],
            "ttl_seconds": ttl_clamped,
        }

    async def wait_for_new(
        self,
        user_id: int,
        since_id: str = "",
        timeout_seconds: int = 25,
    ) -> Dict[str, Any]:
        """
        零延迟长轮询到达信号（绝不下发密文）：
        - 若当前已有 latest_id != since_id 的未读密文，立刻返回；
        - 否则挂起等待最多 timeout_seconds 秒，一旦发件机推送立刻毫秒级唤醒。
        """
        st0 = self.status(user_id)
        if st0["has_new"] and st0["latest_id"] != since_id:
            return {"changed": True, **st0}

        wait_sec = max(1, min(30, int(timeout_seconds)))
        ev = asyncio.Event()
        evicted: List[asyncio.Event] = []
        with self._lock:
            bucket = self._waiters.setdefault(user_id, [])
            bucket.append(ev)
            while len(bucket) > self._max_waiters:
                evicted.append(bucket.pop(0))
        for old_ev in evicted:
            try:
                old_ev.set()
            except Exception:
                pass
        try:
            # 注册后再复查一次，彻底杜绝并发竞态漏唤醒
            st_check = self.status(user_id)
            if st_check["has_new"] and st_check["latest_id"] != since_id:
                return {"changed": True, **st_check}
            try:
                await asyncio.wait_for(ev.wait(), timeout=float(wait_sec))
            except asyncio.TimeoutError:
                pass
        finally:
            with self._lock:
                lst = self._waiters.get(user_id)
                if lst:
                    try:
                        lst.remove(ev)
                    except ValueError:
                        pass
                    if not lst:
                        self._waiters.pop(user_id, None)

        st1 = self.status(user_id)
        return {
            "changed": bool(st1["has_new"] and st1["latest_id"] != since_id),
            **st1,
        }

    def status(self, user_id: int) -> Dict[str, Any]:
        """仅返回到达提示元数据，绝不下发密文（需授权设备手动点拉取）。"""
        now_ms = int(time.time() * 1000)
        with self._lock:
            alive = self._prune_locked(user_id, now_ms)
            summary_items = [
                {
                    "id": x["id"],
                    "source_device": x["source_device"],
                    "cipher": x["cipher"],
                    "created_at": x["created_at"],
                    "expires_at": x["expires_at"],
                    "remaining_seconds": max(0, (int(x["expires_at"]) - now_ms) // 1000),
                }
                for x in alive
            ]
        latest = summary_items[0] if summary_items else None
        return {
            "has_new": len(summary_items) > 0,
            "count": len(summary_items),
            "latest_id": latest["id"] if latest else "",
            "latest_source_device": latest["source_device"] if latest else "",
            "latest_created_at": latest["created_at"] if latest else 0,
            "latest_expires_at": latest["expires_at"] if latest else 0,
            "latest_remaining_seconds": latest["remaining_seconds"] if latest else 0,
            "items": summary_items,
        }

    def pull(
        self,
        user_id: int,
        otp_id: Optional[str] = None,
        burn_after_read: bool = True,
    ) -> Optional[Dict[str, Any]]:
        now_ms = int(time.time() * 1000)
        with self._lock:
            alive = self._prune_locked(user_id, now_ms)
            if not alive:
                return None
            target_idx = -1
            if otp_id:
                for idx, item in enumerate(alive):
                    if item["id"] == otp_id:
                        target_idx = idx
                        break
            else:
                target_idx = 0
            if target_idx < 0:
                return None
            item = dict(alive[target_idx])
            if burn_after_read:
                alive.pop(target_idx)
                if alive:
                    self._by_user[user_id] = alive
                else:
                    self._by_user.pop(user_id, None)
        return {
            "id": item["id"],
            "source_device": item["source_device"],
            "cipher": item["cipher"],
            "salt_b64": item["salt_b64"],
            "nonce_b64": item["nonce_b64"],
            "ct_b64": item["ct_b64"],
            "created_at": item["created_at"],
            "expires_at": item["expires_at"],
            "remaining_seconds": max(0, (int(item["expires_at"]) - now_ms) // 1000),
            "burned": bool(burn_after_read),
        }

    def delete(self, user_id: int, otp_id: str) -> bool:
        now_ms = int(time.time() * 1000)
        with self._lock:
            alive = self._prune_locked(user_id, now_ms)
            before = len(alive)
            alive = [x for x in alive if x["id"] != otp_id]
            if alive:
                self._by_user[user_id] = alive
            else:
                self._by_user.pop(user_id, None)
            return len(alive) < before

    def clear(self, user_id: int) -> int:
        with self._lock:
            bucket = self._by_user.pop(user_id, [])
            return len(bucket)
