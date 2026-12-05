#!/usr/bin/env bash
set -euo pipefail

# 一键无损升级云服务器后端代码 + 自动生成真增量差分补丁（.patch）与 OTA 安装包
# （绝不覆盖云端数据库和 .env 密钥！后续优先对老版本手机仅下发几 MB 补丁，自动兜底全量包）
# 用法: bash upgrade_cloud.sh <apk_path> <version_code> <version_name> <changelog> [root@YOUR_SERVER_IP] [base_apk_path]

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

# 1. 打包纯净后端代码（不含本地 data 与 .env，绝不覆盖云端账单数据与密钥）
COPYFILE_DISABLE=1 tar --no-xattrs -czf "$TMP_DIR/app_code.tar.gz" -C "$SCRIPT_DIR" app requirements.txt 2>/dev/null || \
  COPYFILE_DISABLE=1 tar -czf "$TMP_DIR/app_code.tar.gz" -C "$SCRIPT_DIR" app requirements.txt

# 2. 准备全量 APK 与基础元数据
SHA256="$(shasum -a 256 "$APK_SRC" | awk '{print $1}')"
SIZE_BYTES="$(stat -f%z "$APK_SRC")"
SIZE_MB="$(awk -v s="$SIZE_BYTES" 'BEGIN{printf "%.1f MB", s/1048576}' </dev/null)"
NOW_MS="$(python3 -c 'import time; print(int(time.time()*1000))')"
FILE_NAME="AutoLedger-v${VER_NAME}.apk"
cp "$APK_SRC" "$TMP_DIR/$FILE_NAME"

# 3. 自动为近期旧版 APK 生成并 100% 校验真增量差分补丁（.patch）
PATCH_META_JSON="$TMP_DIR/patches_meta.json"
python3 - "$SCRIPT_DIR" "$APK_SRC" "$VER_NAME" "$TMP_DIR" "$PATCH_META_JSON" "$BASE_APK_EXPLICIT" <<'PYDELTA'
import json
import os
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
            for p in dist_dir.glob("AutoLedger-v*.apk")
            if p.resolve() != new_apk
        ]
        apks.sort(key=lambda p: p.stat().st_mtime, reverse=True)
        candidates = apks[:2]

patches = []
for old_apk in candidates:
    m = re.search(r"AutoLedger-v([0-9A-Za-z._-]+)\.apk$", old_apk.name)
    old_ver = m.group(1) if m else "prev"
    patch_name = f"AutoLedger-v{old_ver}-to-v{ver_name}.patch"
    patch_path = tmp_dir / patch_name
    try:
        info = create_delta_patch(old_apk, new_apk, patch_path, verify=True)
        patch_mb = info["patch_size_bytes"] / 1048576.0
        full_mb = info["target_size_bytes"] / 1048576.0
        # 仅当补丁确实比全量包小 20% 以上时才附带下发（否则直接走全量包更省事）
        if info["patch_size_bytes"] < int(info["target_size_bytes"] * 0.85):
            patches.append({
                "base_version_name": old_ver,
                "base_sha256": info["base_sha256"],
                "patch_file": patch_name,
                "patch_size_bytes": info["patch_size_bytes"],
                "patch_sha256": info["patch_sha256"],
            })
            print(f">>> 已生成并自检增量补丁 {patch_name}: {patch_mb:.2f} MB（相比全量 {full_mb:.1f} MB 节省 {info['saving_ratio']*100:.1f}%）")
        else:
            patch_path.unlink(missing_ok=True)
            print(f">>> 跳过 {old_apk.name} 补丁（差异率过大：{patch_mb:.1f} MB / {full_mb:.1f} MB，将自动走全量包）")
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

UPLOAD_FILES=("$TMP_DIR/app_code.tar.gz" "$TMP_DIR/$FILE_NAME" "$TMP_DIR/latest.json")
PATCH_NAMES=()
while IFS= read -r pf; do
  if [ -n "$pf" ] && [ -f "$TMP_DIR/$pf" ]; then
    UPLOAD_FILES+=("$TMP_DIR/$pf")
    PATCH_NAMES+=("$pf")
  fi
done < <(python3 -c 'import json,sys; [print(x["patch_file"]) for x in json.load(open(sys.argv[1]))]' "$PATCH_META_JSON")

# 4. 本地预下载纯 Python kyber-py wheel，避免云端内网 PyPI 镜像超时
if command -v uv >/dev/null 2>&1; then
  uv run --with pip python -m pip download --no-deps --only-binary=:all: -q -d "$TMP_DIR" kyber-py==1.2.0 2>/dev/null || true
fi
KYBER_WHL="$(ls "$TMP_DIR"/kyber_py-*.whl 2>/dev/null | head -n 1 || true)"
KYBER_INSTALL_CMD="if ! ${REMOTE_APP}/.venv/bin/python -c 'import kyber_py' 2>/dev/null; then ${REMOTE_APP}/.venv/bin/pip install --no-cache-dir -r ${REMOTE_APP}/requirements.txt; fi"
if [ -n "$KYBER_WHL" ] && [ -f "$KYBER_WHL" ]; then
  UPLOAD_FILES+=("$KYBER_WHL")
  KYBER_WHL_NAME="$(basename "$KYBER_WHL")"
  KYBER_INSTALL_CMD="if ! ${REMOTE_APP}/.venv/bin/python -c 'import kyber_py' 2>/dev/null; then ${REMOTE_APP}/.venv/bin/pip install --no-cache-dir --no-index --find-links=/tmp kyber-py==1.2.0; fi; rm -f /tmp/${KYBER_WHL_NAME}"
fi

echo ">>> 1/2 正在上传 v${VER_NAME} 后端代码包 + OTA 全量包 ($SIZE_MB) + ${#PATCH_NAMES[@]} 个增量补丁到 $REMOTE ..."
scp -o ServerAliveInterval=10 "${UPLOAD_FILES[@]}" "${REMOTE}:/tmp/"

PATCH_MV_CMD=""
for pf in "${PATCH_NAMES[@]:-}"; do
  if [ -n "$pf" ]; then
    PATCH_MV_CMD+="mv -f '/tmp/${pf}' '${REMOTE_APP}/data/updates/'; "
  fi
done

echo ">>> 2/2 正在无损更新云端后端（保留全部数据库与密钥，自动降权至专用低权限账号 autoledger）并发布 OTA..."
ssh -o ServerAliveInterval=10 "$REMOTE" "set -e
  mkdir -p ${REMOTE_APP}/data/updates
  tar -xzf /tmp/app_code.tar.gz -C ${REMOTE_APP}
  mv -f /tmp/${FILE_NAME} /tmp/latest.json ${REMOTE_APP}/data/updates/
  ${PATCH_MV_CMD}
  rm -f /tmp/app_code.tar.gz
  ${KYBER_INSTALL_CMD}
  if ! id -u autoledger >/dev/null 2>&1; then
    useradd --system --no-create-home --shell /usr/sbin/nologin autoledger
  fi
  chown -R autoledger:autoledger ${REMOTE_APP}
  chmod 600 ${REMOTE_APP}/.env
  chmod 700 ${REMOTE_APP}/data
  cat > /etc/systemd/system/auto-ledger.service <<'UNIT'
[Unit]
Description=AutoLedger Encrypted Personal Bookkeeping Backend
After=network.target

[Service]
Type=simple
User=autoledger
Group=autoledger
WorkingDirectory=/opt/auto-ledger-cloud
EnvironmentFile=/opt/auto-ledger-cloud/.env
Environment=PYTHONDONTWRITEBYTECODE=1
Environment=DB_FLUSH_DEBOUNCE_SECONDS=0.25
ExecStart=/opt/auto-ledger-cloud/.venv/bin/uvicorn app.main:app --host 0.0.0.0 --port 8765 --workers 1
Restart=always
RestartSec=3
MemoryMax=512M
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=strict
ProtectHome=true
ReadWritePaths=/opt/auto-ledger-cloud/data

[Install]
WantedBy=multi-user.target
UNIT
  systemctl daemon-reload
  systemctl restart auto-ledger
  sleep 2
  curl -sS http://127.0.0.1:8765/health && echo ''
  echo '>>> 当前运行账号：' \$(ps -o user= -p \$(systemctl show -p MainPID --value auto-ledger))
"
echo "✅ 云端服务已无损升级至 v${VER_NAME} 并发布全量 + 增量补丁 OTA！两台手机打开 AutoLedger 即可更新！"
