#!/usr/bin/env bash
set -euo pipefail

# 用法：./publish_apk.sh <apk路径> <version_code> <version_name> "<更新说明>"
APK_SRC="${1:?请提供 APK 路径}"
V_CODE="${2:?请提供 versionCode}"
V_NAME="${3:?请提供 versionName}"
CHANGELOG="${4:-性能优化与问题修复}"

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
UPDATES_DIR="$SCRIPT_DIR/data/updates"
mkdir -p "$UPDATES_DIR"

FILE_NAME="AutoLedger-v${V_NAME}.apk"
DST_APK="$UPDATES_DIR/$FILE_NAME"
rm -f "$UPDATES_DIR"/AutoLedger-v*.apk
cp "$APK_SRC" "$DST_APK"

SHA256="$(shasum -a 256 "$DST_APK" | awk '{print $1}')"
SIZE_BYTES="$(stat -f%z "$DST_APK")"
PUB_MS="$(($(date +%s) * 1000))"

cat > "$UPDATES_DIR/latest.json" <<EOF
{
  "version_code": ${V_CODE},
  "version_name": "${V_NAME}",
  "file_name": "${FILE_NAME}",
  "size_bytes": ${SIZE_BYTES},
  "sha256": "${SHA256}",
  "published_at": ${PUB_MS},
  "changelog": "${CHANGELOG}"
}
EOF

SIZE_MB="$(awk -v s="$SIZE_BYTES" 'BEGIN{printf "%.1f MB", s/1048576}' </dev/null)"
echo "✅ 已发布局域网 OTA 更新包：$DST_APK ($SIZE_MB)"
echo "   SHA-256: $SHA256"
echo "   手机打开 AutoLedger 连上家里 Wi-Fi 即可自动发现并一键覆盖更新！"
