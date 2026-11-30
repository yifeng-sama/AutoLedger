#!/usr/bin/env bash
set -euo pipefail

# 一键将本地编译好的 Release APK + latest.json 推送至云服务器 OTA 目录
# 用法: ./publish_apk_cloud.sh <APK路径> <versionCode> <versionName> <更新日志> [root@YOUR_SERVER_IP]

if [ $# -lt 4 ]; then
  echo "用法: $0 <apk_path> <version_code> <version_name> <changelog> [root@YOUR_SERVER_IP]"
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
[ -f "$SCRIPT_DIR/.deploy.local" ] && source "$SCRIPT_DIR/.deploy.local"
APK_SRC="$1"
VER_CODE="$2"
VER_NAME="$3"
CHANGELOG="$4"
REMOTE="${5:-${CLOUD_REMOTE:-}}"
REMOTE_DIR="/opt/auto-ledger-cloud/data/updates"

if [ -z "$REMOTE" ]; then
  echo "❌ 请在第 5 参数传入 SSH 目标（如 root@YOUR_SERVER_IP），或在 server/.deploy.local 中配置 CLOUD_REMOTE"
  exit 1
fi

if [ ! -f "$APK_SRC" ]; then
  echo "❌ 找不到 APK 文件：$APK_SRC"
  exit 1
fi

SHA256="$(shasum -a 256 "$APK_SRC" | awk '{print $1}')"
SIZE_BYTES="$(stat -f%z "$APK_SRC")"
SIZE_MB="$(awk -v s="$SIZE_BYTES" 'BEGIN{printf "%.1f MB", s/1048576}' </dev/null)"
NOW_MS="$(python3 -c 'import time; print(int(time.time()*1000))')"
FILE_NAME="AutoLedger-v${VER_NAME}.apk"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT
cp "$APK_SRC" "$TMP_DIR/$FILE_NAME"

python3 - "$TMP_DIR/latest.json" "$VER_CODE" "$VER_NAME" "$FILE_NAME" "$SHA256" "$SIZE_BYTES" "$NOW_MS" "$CHANGELOG" <<'PY'
import json, sys
out, vc, vn, fn, sha, sz, ts, log = sys.argv[1:]
with open(out, "w", encoding="utf-8") as f:
    json.dump({
        "version_code": int(vc),
        "version_name": vn,
        "file_name": fn,
        "sha256": sha,
        "size_bytes": int(sz),
        "published_at": int(ts),
        "changelog": log,
    }, f, ensure_ascii=False, indent=2)
PY

echo ">>> 正在推送 $FILE_NAME ($SIZE_MB, SHA256: ${SHA256:0:12}...) 到 $REMOTE:$REMOTE_DIR ..."
scp -o ServerAliveInterval=10 "$TMP_DIR/$FILE_NAME" "$TMP_DIR/latest.json" "${REMOTE}:${REMOTE_DIR}/"
echo "✅ 云端 OTA 发布完成！两台手机打开 AutoLedger（4G/5G/Wi-Fi 均可）即可直接收到 v${VER_NAME} 更新提示！"
