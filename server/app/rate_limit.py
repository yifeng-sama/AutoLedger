from __future__ import annotations

import threading
import time
from collections import deque
from typing import Deque, Dict, Tuple


class AuthRateLimiter:
    """线程安全的滑动窗口失败限流器，用于防爆破登录、注册邀请码与 PQ 握手探测。"""

    def __init__(
        self,
        max_failures: int = 5,
        window_seconds: int = 300,
        block_seconds: int = 300,
        max_entries: int = 4096,
    ) -> None:
        self.max_failures = max(1, int(max_failures))
        self.window_seconds = max(1, int(window_seconds))
        self.block_seconds = max(1, int(block_seconds))
        self.max_entries = max(64, int(max_entries))
        self._lock = threading.Lock()
        self._failures: Dict[str, Deque[float]] = {}
        self._blocked_until: Dict[str, float] = {}

    def _prune_locked(self, now: float) -> None:
        expired_blocks = [k for k, until in self._blocked_until.items() if until <= now]
        for k in expired_blocks:
            self._blocked_until.pop(k, None)

        cutoff = now - self.window_seconds
        empty_keys = []
        for k, dq in self._failures.items():
            while dq and dq[0] < cutoff:
                dq.popleft()
            if not dq:
                empty_keys.append(k)
        for k in empty_keys:
            self._failures.pop(k, None)

        if len(self._failures) > self.max_entries:
            overflow = len(self._failures) - self.max_entries
            for k in list(self._failures.keys())[:overflow]:
                self._failures.pop(k, None)

    def check_blocked(self, key: str) -> Tuple[bool, int]:
        clean = (key or "").strip()
        if not clean:
            return False, 0
        now = time.monotonic()
        with self._lock:
            until = self._blocked_until.get(clean, 0.0)
            if until > now:
                return True, max(1, int(until - now + 0.999))
            if until > 0.0:
                self._blocked_until.pop(clean, None)
            if len(self._failures) > self.max_entries // 2:
                self._prune_locked(now)
        return False, 0

    def record_failure(self, key: str) -> Tuple[bool, int]:
        clean = (key or "").strip()
        if not clean:
            return False, 0
        now = time.monotonic()
        cutoff = now - self.window_seconds
        with self._lock:
            if len(self._failures) >= self.max_entries:
                self._prune_locked(now)
            dq = self._failures.setdefault(clean, deque())
            while dq and dq[0] < cutoff:
                dq.popleft()
            dq.append(now)
            if len(dq) >= self.max_failures:
                until = now + self.block_seconds
                self._blocked_until[clean] = until
                dq.clear()
                return True, self.block_seconds
        return False, 0

    def reset(self, key: str) -> None:
        clean = (key or "").strip()
        if not clean:
            return
        with self._lock:
            self._failures.pop(clean, None)
            self._blocked_until.pop(clean, None)
