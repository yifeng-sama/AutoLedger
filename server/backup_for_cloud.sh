#!/usr/bin/env bash
set -euo pipefail

# 一键打包云端迁移包（包含后端源码 + 原子一致的 SQLite 数据库快照 + 云端 compose/Caddy 模板）
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
STAMP="$(date +%Y%m%d-%H%M)"
OUT_DIR="${1:-$SCRIPT_DIR/../dist}"
mkdir -p "$OUT_DIR"

TMP_STAGE="$(mktemp -d)"
trap 'rm -rf "$TMP_STAGE"' EXIT

mkdir -p "$TMP_STAGE/auto-ledger-cloud/data/updates"

# 1. 复制干净的服务端源码与云部署模板
rsync -a \
  --exclude='data' \
  --exclude='__pycache__' \
  --exclude='.pytest_cache' \
  --exclude='.env' \
  "$SCRIPT_DIR/" "$TMP_STAGE/auto-ledger-cloud/"

# 2. 若已启用 ALDB1 落盘加密则直接拷贝密文保险库，否则执行 SQLite 在线备份
if [ -f "$SCRIPT_DIR/data/auto_ledger.db.enc" ]; then
  cp "$SCRIPT_DIR/data/auto_ledger.db.enc" "$TMP_STAGE/auto-ledger-cloud/data/auto_ledger.db.enc"
  chmod 600 "$TMP_STAGE/auto-ledger-cloud/data/auto_ledger.db.enc"
elif [ -f "$SCRIPT_DIR/data/auto_ledger.db" ]; then
  python3 - "$SCRIPT_DIR/data/auto_ledger.db" "$TMP_STAGE/auto-ledger-cloud/data/auto_ledger.db" <<'PY'
import sqlite3, sys
src_path, dst_path = sys.argv[1], sys.argv[2]
src = sqlite3.connect(src_path)
dst = sqlite3.connect(dst_path)
try:
    src.backup(dst)
    dst.commit()
finally:
    dst.close()
    src.close()
PY
fi

if [ -f "$SCRIPT_DIR/data/updates/rules.json" ]; then
  cp "$SCRIPT_DIR/data/updates/rules.json" "$TMP_STAGE/auto-ledger-cloud/data/updates/rules.json"
fi

BUNDLE="$OUT_DIR/auto-ledger-cloud-migrate-${STAMP}.tar.gz"
COPYFILE_DISABLE=1 tar --no-xattrs -czf "$BUNDLE" -C "$TMP_STAGE" auto-ledger-cloud 2>/dev/null || COPYFILE_DISABLE=1 tar -czf "$BUNDLE" -C "$TMP_STAGE" auto-ledger-cloud
SIZE_MB="$(awk -v s="$(stat -f%z "$BUNDLE")" 'BEGIN{printf "%.2f MB", s/1048576}' </dev/null)"
echo "✅ 云端一键迁移包已生成：$BUNDLE ($SIZE_MB)"
echo "   上传到云服务器后按 MIGRATE_TO_CLOUD.md 执行 3 条命令即可完成无缝迁移！"
