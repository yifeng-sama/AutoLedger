#!/usr/bin/env bash
set -euo pipefail

# 一键发布 SMS Relay Lite (独立验证码接收端) 云端 OTA 全量包 + 真增量差分补丁 (.patch)
# 上传至 /opt/auto-ledger-cloud/data/updates/sms-relay/，供接收端 App 内一键检查与增量升级。
# 用法: bash publish_sms_relay_cloud.sh <apk_path> <version_code> <version_name> <changelog> [root@YOUR_SERVER_IP] [base_apk_path]

if [ $# -lt 4 ]; then
  echo "用法: $0 <apk_path> <version_code> <version_name> <changelog> [root@YOUR_SERVER_IP] [base_apk_path]"
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
[ -f "$SCRIPT_DIR/.deploy.local" ] && source "$SCRIPT_DIR/.deploy.local"
APK_SRC="$1"
VER_CODE="$2"
VER_NAME="$3"
CHANGELOG="$4"
REMOTE="${5:-${CLOUD_REMOTE:-}}"
BASE_APK_EXPLICIT="${6:-}"
REMOTE_APP="/opt/auto-ledger-cloud"
REMOTE_DIR="${REMOTE_APP}/data/updates/sms-relay"

if [ -z "$REMOTE" ]; then
  echo "❌ 请在命令行第 5 参数传入 SSH 目标（如 root@YOUR_SERVER_IP），或在 server/.deploy.local 中配置 CLOUD_REMOTE"
  exit 1
fi

if [ ! -f "$APK_SRC" ]; then
  echo "❌ 找不到 APK：$APK_SRC"
  exit 1
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

SHA256="$(shasum -a 256 "$APK_SRC" | awk '{print $1}')"
SIZE_BYTES="$(stat -f%z "$APK_SRC")"
SIZE_MB="$(awk -v s="$SIZE_BYTES" 'BEGIN{printf "%.2f MB", s/1048576}' </dev/null)"
NOW_MS="$(python3 -c 'import time; print(int(time.time()*1000))')"
FILE_NAME="SmsRelay-v${VER_NAME}.apk"
cp "$APK_SRC" "$TMP_DIR/$FILE_NAME"

PATCH_META_JSON="$TMP_DIR/patches_meta.json"
python3 - "$SCRIPT_DIR" "$APK_SRC" "$VER_NAME" "$TMP_DIR" "$PATCH_META_JSON" "$BASE_APK_EXPLICIT" <<'PYDELTA'
import json
import re
import sys
from pathlib import Path

script_dir = Path(sys.argv[1])
new_apk = Path(sys.argv[2]).resolve()
ver_name = sys.argv[3]
tmp_dir = Path(sys.argv[4])
out_meta = Path(sys.argv[5])
explicit_base = sys.argv[6].strip()

sys.path.insert(0, str(script_dir))
from apk_delta import create_delta_patch

candidates = []
if explicit_base:
    p = Path(explicit_base).resolve()
    if p.exists() and p != new_apk:
        candidates.append(p)
else:
    dist_dir = new_apk.parent
    if dist_dir.is_dir():
        apks = [
            p.resolve()
            for p in dist_dir.glob("SmsRelay-v*.apk")
            if p.resolve() != new_apk
        ]
        apks.sort(key=lambda p: p.stat().st_mtime, reverse=True)
        candidates = apks[:2]

patches = []
for old_apk in candidates:
    m = re.search(r"SmsRelay-v([0-9A-Za-z._-]+)\.apk$", old_apk.name)
    old_ver = m.group(1) if m else "prev"
    patch_name = f"SmsRelay-v{old_ver}-to-v{ver_name}.patch"
    patch_path = tmp_dir / patch_name
    try:
        info = create_delta_patch(old_apk, new_apk, patch_path, verify=True)
        patch_mb = info["patch_size_bytes"] / 1048576.0
        full_mb = info["target_size_bytes"] / 1048576.0
        if info["patch_size_bytes"] < int(info["target_size_bytes"] * 0.85):
            patches.append({
                "base_version_name": old_ver,
                "base_sha256": info["base_sha256"],
                "patch_file": patch_name,
                "patch_size_bytes": info["patch_size_bytes"],
                "patch_sha256": info["patch_sha256"],
            })
            print(f">>> 已生成并自检增量补丁 {patch_name}: {patch_mb:.2f} MB（相比全量 {full_mb:.2f} MB 节省 {info['saving_ratio']*100:.1f}%）")
        else:
            patch_path.unlink(missing_ok=True)
            print(f">>> 跳过 {old_apk.name} 补丁（差异率过大：{patch_mb:.2f} MB / {full_mb:.2f} MB）")
    except Exception as exc:
        patch_path.unlink(missing_ok=True)
        print(f">>> 警告：为 {old_apk.name} 生成补丁失败（{exc}），跳过")

out_meta.write_text(json.dumps(patches, ensure_ascii=False, indent=2), encoding="utf-8")
PYDELTA

python3 - "$TMP_DIR/latest.json" "$VER_CODE" "$VER_NAME" "$FILE_NAME" "$SHA256" "$SIZE_BYTES" "$NOW_MS" "$CHANGELOG" "$PATCH_META_JSON" <<'PY'
import json, sys
out, vc, vn, fn, sha, sz, ts, log, pmeta = sys.argv[1:]
patches = json.loads(open(pmeta, "r", encoding="utf-8").read())
with open(out, "w", encoding="utf-8") as f:
    json.dump({
        "app": "sms-relay",
        "version_code": int(vc),
        "version_name": vn,
        "file_name": fn,
        "sha256": sha,
        "size_bytes": int(sz),
        "published_at": int(ts),
        "changelog": log,
        "patches": patches,
    }, f, ensure_ascii=False, indent=2)
PY

UPLOAD_FILES=("$TMP_DIR/$FILE_NAME" "$TMP_DIR/latest.json")
PATCH_NAMES=()
while IFS= read -r pf; do
  if [ -n "$pf" ] && [ -f "$TMP_DIR/$pf" ]; then
    UPLOAD_FILES+=("$TMP_DIR/$pf")
    PATCH_NAMES+=("$pf")
  fi
done < <(python3 -c 'import json,sys; [print(x["patch_file"]) for x in json.load(open(sys.argv[1]))]' "$PATCH_META_JSON")

echo ">>> 1/2 正在上传 SmsRelay v${VER_NAME} ($SIZE_MB) + ${#PATCH_NAMES[@]} 个增量补丁到 $REMOTE ..."
scp -o ServerAliveInterval=10 "${UPLOAD_FILES[@]}" "${REMOTE}:/tmp/"

PATCH_MV_CMD=""
for pf in "${PATCH_NAMES[@]:-}"; do
  if [ -n "$pf" ]; then
    PATCH_MV_CMD+="mv -f '/tmp/${pf}' '${REMOTE_DIR}/'; "
  fi
done

echo ">>> 2/2 正在更新云端 sms-relay OTA 仓库并修复权限..."
ssh -o ServerAliveInterval=10 "$REMOTE" "set -e
  mkdir -p ${REMOTE_DIR}
  mv -f /tmp/${FILE_NAME} /tmp/latest.json ${REMOTE_DIR}/
  ${PATCH_MV_CMD}
  chown -R autoledger:autoledger ${REMOTE_DIR}
"
echo "✅ SMS Relay Lite v${VER_NAME} (b${VER_CODE}) 已发布至云端 OTA！接收端打开 App 即可一键更新！"
