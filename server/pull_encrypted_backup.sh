#!/usr/bin/env bash
set -euo pipefail

# 从私有云服务器一键拉取已落盘加密的 ALDB1 数据库保险库备份到本机 ~/Documents/AutoLedger-Backups/
# 用法: bash pull_encrypted_backup.sh [root@YOUR_SERVER_IP]

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
[ -f "$SCRIPT_DIR/.deploy.local" ] && source "$SCRIPT_DIR/.deploy.local"

REMOTE="${1:-${CLOUD_REMOTE:-}}"
REMOTE_VAULT="/opt/auto-ledger-cloud/data/auto_ledger.db.enc"
BACKUP_DIR="${AUTOLEDGER_LOCAL_BACKUP_DIR:-$HOME/Documents/AutoLedger-Backups}"

if [ -z "$REMOTE" ]; then
  echo "❌ 请在参数传入 SSH 目标（如 root@YOUR_SERVER_IP），或在 server/.deploy.local 中配置 CLOUD_REMOTE"
  exit 1
fi

mkdir -p "$BACKUP_DIR"
chmod 700 "$BACKUP_DIR"

STAMP="$(date +%Y%m%d-%H%M%S)"
DEST="$BACKUP_DIR/auto_ledger-${STAMP}.db.enc"

echo ">>> 正在从 ${REMOTE} 拉取全库密文备份..."
scp -o ServerAliveInterval=10 "${REMOTE}:${REMOTE_VAULT}" "$DEST"
chmod 600 "$DEST"

python3 - "$DEST" <<'PY'
import sys
from pathlib import Path

p = Path(sys.argv[1])
data = p.read_bytes()
if not data.startswith(b"ALDB1\x00"):
    raise SystemExit(f"❌ 拉取的文件头部异常，非 ALDB1 密文格式：{p}")
print(f"✅ 已保存 ALDB1 全库密文备份 ({len(data)} bytes): {p}")
PY
