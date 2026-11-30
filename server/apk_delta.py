#!/usr/bin/env python3
"""
AutoLedger APK 增量差分补丁生成器与校验器（纯 Python 标准库，零外部依赖）。

补丁格式（gzip 压缩封装）：
  Header:
    - Magic (6B): b"ALDP1\\x00"
    - base_sha256 (32B): 旧版 APK 的 SHA-256 原始字节
    - target_sha256 (32B): 新版 APK 的 SHA-256 原始字节
    - target_size (8B big-endian uint64): 新版 APK 字节长度
  Ops stream:
    - 0x01 (COPY):   offset (8B big-endian uint64) + length (4B big-endian uint32)
                     直接从手机已安装的旧版 APK 复制 length 字节（跳过全部未变动资源/模型/SO）
    - 0x02 (INSERT): length (4B big-endian uint32) + raw_bytes[length]
                     写入本次新增/修改的字节
    - 0x00 (EOF):    结束标志

采用内容定义锚点（ZIP Local Header `PK\\x03\\x04` + 移位不变 1/4096 随机二字节锚点），
即使旧包与新包之间发生任意字节偏移，依然能毫秒级匹配 100% 未变更的 MLKit 模型与 native SO，
并以逐字节完全一致的 SHA-256 还原签名 APK（天然兼容 Android APK Signature v2/v3）。
"""
from __future__ import annotations

import gzip
import hashlib
import os
import re
import struct
import sys
import tempfile
from pathlib import Path
from typing import Any, Dict, List

MAGIC = b"ALDP1\x00"
OP_EOF = 0
OP_COPY = 1
OP_INSERT = 2

# 移位不变内容定义锚点：匹配所有 ZIP Local Header 或 16/65536 (~1/4096) 均匀分布二字节
ANCHOR_RE = re.compile(rb"(?:PK\x03\x04|[\x70-\x7f]\x91)")
KEY_LEN = 32
MIN_MATCH_LEN = 64
MAX_OP_CHUNK = 64 * 1024 * 1024  # 64 MB，保证在 Kotlin 端始终为正 Int


def _sha256_bytes(data: bytes) -> bytes:
    return hashlib.sha256(data).digest()


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def _extend_forward(old_mv: memoryview, o_pos: int, new_mv: memoryview, n_pos: int) -> int:
    """分级大块 memcmp 加速前向扩展匹配长度（在 50MB 级别仅需数毫秒）。"""
    max_len = min(len(old_mv) - o_pos, len(new_mv) - n_pos)
    matched = 0
    for step in (65536, 4096, 256, 16, 1):
        while matched + step <= max_len and old_mv[o_pos + matched : o_pos + matched + step] == new_mv[n_pos + matched : n_pos + matched + step]:
            matched += step
    return matched


def _extend_backward(old_mv: memoryview, o_pos: int, new_mv: memoryview, n_pos: int, n_min: int) -> int:
    """分级块对比向后扩展匹配长度，吞并前置可复用字节。"""
    max_back = min(o_pos, n_pos - n_min)
    back = 0
    for step in (4096, 256, 16, 1):
        while back + step <= max_back and old_mv[o_pos - back - step : o_pos - back] == new_mv[n_pos - back - step : n_pos - back]:
            back += step
    return back


def _emit_insert(out_f, data: memoryview) -> None:
    total = len(data)
    off = 0
    while off < total:
        n = min(MAX_OP_CHUNK, total - off)
        out_f.write(struct.pack(">BI", OP_INSERT, n))
        out_f.write(data[off : off + n])
        off += n


def _emit_copy(out_f, offset: int, length: int) -> None:
    remaining = length
    cur_off = offset
    while remaining > 0:
        n = min(MAX_OP_CHUNK, remaining)
        out_f.write(struct.pack(">BQI", OP_COPY, cur_off, n))
        cur_off += n
        remaining -= n


def create_delta_patch(
    old_apk_path: str | Path,
    new_apk_path: str | Path,
    out_patch_path: str | Path,
    verify: bool = True,
) -> Dict[str, Any]:
    old_path = Path(old_apk_path)
    new_path = Path(new_apk_path)
    out_path = Path(out_patch_path)
    out_path.parent.mkdir(parents=True, exist_ok=True)

    old_bytes = old_path.read_bytes()
    new_bytes = new_path.read_bytes()
    old_len = len(old_bytes)
    new_len = len(new_bytes)

    base_digest = _sha256_bytes(old_bytes)
    target_digest = _sha256_bytes(new_bytes)

    # 1. 为旧版 APK 构建内容定义锚点哈希索引（每个 32B 键最多记录 4 个候选位置）
    index: Dict[bytes, List[int]] = {}
    if old_len >= KEY_LEN:
        limit = old_len - KEY_LEN
        for m in ANCHOR_RE.finditer(old_bytes):
            pos = m.start()
            if pos > limit:
                break
            key = old_bytes[pos : pos + KEY_LEN]
            bucket = index.get(key)
            if bucket is None:
                index[key] = [pos]
            elif len(bucket) < 4:
                bucket.append(pos)

    old_mv = memoryview(old_bytes)
    new_mv = memoryview(new_bytes)

    copied_bytes = 0
    inserted_bytes = 0
    copy_ops = 0
    insert_ops = 0

    with gzip.open(out_path, "wb", compresslevel=6) as gz:
        gz.write(MAGIC)
        gz.write(base_digest)
        gz.write(target_digest)
        gz.write(struct.pack(">Q", new_len))

        lit_start = 0
        cursor = 0
        scan_limit = max(0, new_len - KEY_LEN)

        while cursor <= scan_limit:
            m = ANCHOR_RE.search(new_bytes, cursor)
            if m is None:
                break
            npos = m.start()
            if npos > scan_limit:
                break
            key = new_bytes[npos : npos + KEY_LEN]
            candidates = index.get(key)
            if not candidates:
                cursor = npos + 1
                continue

            best_old_start = -1
            best_new_start = -1
            best_len = 0

            for opos in candidates:
                fwd = _extend_forward(old_mv, opos, new_mv, npos)
                if fwd < KEY_LEN:
                    continue
                back = _extend_backward(old_mv, opos, new_mv, npos, lit_start)
                total_len = fwd + back
                if total_len > best_len:
                    best_len = total_len
                    best_old_start = opos - back
                    best_new_start = npos - back
                    # 若单次命中超过 256KB，直接采纳无需继续遍历候选
                    if total_len >= 262144:
                        break

            if best_len >= MIN_MATCH_LEN:
                if best_new_start > lit_start:
                    _emit_insert(gz, new_mv[lit_start:best_new_start])
                    inserted_bytes += best_new_start - lit_start
                    insert_ops += 1
                _emit_copy(gz, best_old_start, best_len)
                copied_bytes += best_len
                copy_ops += 1
                cursor = best_new_start + best_len
                lit_start = cursor
            else:
                cursor = npos + 1

        if lit_start < new_len:
            _emit_insert(gz, new_mv[lit_start:new_len])
            inserted_bytes += new_len - lit_start
            insert_ops += 1

        gz.write(struct.pack(">B", OP_EOF))

    patch_size = out_path.stat().st_size
    patch_sha = _sha256_file(out_path)

    if verify:
        with tempfile.TemporaryDirectory() as td:
            rebuilt = Path(td) / "rebuilt.apk"
            rebuilt_sha = apply_delta_patch(old_path, out_path, rebuilt)
            if rebuilt_sha != target_digest.hex():
                out_path.unlink(missing_ok=True)
                raise RuntimeError(
                    f"增量补丁自检失败：期望 {target_digest.hex()}，实际 {rebuilt_sha}"
                )

    return {
        "base_sha256": base_digest.hex(),
        "target_sha256": target_digest.hex(),
        "base_size_bytes": old_len,
        "target_size_bytes": new_len,
        "patch_file": out_path.name,
        "patch_size_bytes": patch_size,
        "patch_sha256": patch_sha,
        "copied_bytes": copied_bytes,
        "inserted_bytes": inserted_bytes,
        "copy_ops": copy_ops,
        "insert_ops": insert_ops,
        "saving_ratio": round(1.0 - (patch_size / max(1, new_len)), 4),
    }


def apply_delta_patch(
    base_apk_path: str | Path,
    patch_path: str | Path,
    out_apk_path: str | Path,
) -> str:
    """将 ALDP1 补丁应用到旧版 APK 并还原新版 APK，返回还原后文件的 SHA-256。"""
    base_path = Path(base_apk_path)
    p_path = Path(patch_path)
    out_path = Path(out_apk_path)
    out_path.parent.mkdir(parents=True, exist_ok=True)

    actual_base_sha = _sha256_file(base_path)
    h_out = hashlib.sha256()
    written = 0

    def _read_exact(stream, n: int) -> bytes:
        chunks = []
        rem = n
        while rem > 0:
            c = stream.read(rem)
            if not c:
                raise ValueError("补丁文件意外截断")
            chunks.append(c)
            rem -= len(c)
        return b"".join(chunks)

    with base_path.open("rb") as base_f, gzip.open(p_path, "rb") as gz, out_path.open("wb") as out_f:
        magic = _read_exact(gz, len(MAGIC))
        if magic != MAGIC:
            raise ValueError("无效的增量补丁魔数")
        expected_base_sha = _read_exact(gz, 32).hex()
        expected_target_sha = _read_exact(gz, 32).hex()
        (expected_size,) = struct.unpack(">Q", _read_exact(gz, 8))

        if actual_base_sha != expected_base_sha:
            raise ValueError(
                f"基础安装包 SHA-256 不匹配（本地 {actual_base_sha[:12]}，补丁要求 {expected_base_sha[:12]}）"
            )

        while True:
            op_b = gz.read(1)
            if not op_b:
                raise ValueError("补丁缺少 EOF 结束标志")
            op = op_b[0]
            if op == OP_EOF:
                break
            elif op == OP_COPY:
                offset, length = struct.unpack(">QI", _read_exact(gz, 12))
                base_f.seek(offset)
                rem = length
                while rem > 0:
                    buf = base_f.read(min(65536, rem))
                    if not buf:
                        raise ValueError("基础安装包越界读取")
                    out_f.write(buf)
                    h_out.update(buf)
                    written += len(buf)
                    rem -= len(buf)
            elif op == OP_INSERT:
                (length,) = struct.unpack(">I", _read_exact(gz, 4))
                rem = length
                while rem > 0:
                    buf = gz.read(min(65536, rem))
                    if not buf:
                        raise ValueError("补丁 INSERT 数据截断")
                    out_f.write(buf)
                    h_out.update(buf)
                    written += len(buf)
                    rem -= len(buf)
            else:
                raise ValueError(f"未知的补丁操作码: {op}")

    actual_target_sha = h_out.hexdigest()
    if written != expected_size or actual_target_sha != expected_target_sha:
        out_path.unlink(missing_ok=True)
        raise ValueError(
            f"合成安装包校验失败：size={written}/{expected_size}, sha={actual_target_sha[:12]}/{expected_target_sha[:12]}"
        )
    return actual_target_sha


def main() -> int:
    if len(sys.argv) < 2:
        print("用法: apk_delta.py create <old.apk> <new.apk> <out.patch> | apply <old.apk> <in.patch> <out.apk>")
        return 1
    cmd = sys.argv[1]
    if cmd == "create" and len(sys.argv) == 5:
        import json
        info = create_delta_patch(sys.argv[2], sys.argv[3], sys.argv[4], verify=True)
        print(json.dumps(info, ensure_ascii=False, indent=2))
        return 0
    if cmd == "apply" and len(sys.argv) == 5:
        sha = apply_delta_patch(sys.argv[2], sys.argv[3], sys.argv[4])
        print(f"OK sha256={sha}")
        return 0
    print("参数错误")
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
