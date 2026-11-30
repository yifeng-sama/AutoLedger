#!/usr/bin/env bash
set -euo pipefail

# 极速热更新脚本（遵循最小更新原则）：
# 仅同步后端逻辑与热规则配置（rules.json），零 APK 重新构建、零手机端下载安装，2 秒生效！
# 用法: bash push_hot_update.sh [rules_json_path] [root@YOUR_SERVER_IP]

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
[ -f "$SCRIPT_DIR/.deploy.local" ] && source "$SCRIPT_DIR/.deploy.local"
RULES_SRC="${1:-}"
REMOTE="${2:-${CLOUD_REMOTE:-}}"
if [[ "$RULES_SRC" == *@* ]]; then
  REMOTE="$RULES_SRC"
  RULES_SRC=""
fi
if [ -z "$REMOTE" ]; then
  echo "❌ 请传入 SSH 目标（如 root@YOUR_SERVER_IP），或在 server/.deploy.local 中配置 CLOUD_REMOTE"
  exit 1
fi
REMOTE_APP="/opt/auto-ledger-cloud"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

COPYFILE_DISABLE=1 tar --no-xattrs -czf "$TMP_DIR/app_code.tar.gz" -C "$SCRIPT_DIR" app requirements.txt 2>/dev/null || \
  COPYFILE_DISABLE=1 tar -czf "$TMP_DIR/app_code.tar.gz" -C "$SCRIPT_DIR" app requirements.txt

UPLOAD_LIST=("$TMP_DIR/app_code.tar.gz")
HAS_RULES=0
if [ -n "$RULES_SRC" ]; then
  if [ ! -f "$RULES_SRC" ]; then
    echo "❌ 找不到规则热配置文件：$RULES_SRC"
    exit 1
  fi
  cp "$RULES_SRC" "$TMP_DIR/rules.json"
  UPLOAD_LIST+=("$TMP_DIR/rules.json")
  HAS_RULES=1
fi

echo ">>> 1/2 正在极速推送热更新包到 $REMOTE（零 APK 下载）..."
scp -o ServerAliveInterval=10 "${UPLOAD_LIST[@]}" "${REMOTE}:/tmp/"

echo ">>> 2/2 正在无损热加载后端服务与热配置..."
ssh -o ServerAliveInterval=10 "$REMOTE" "set -e
  mkdir -p ${REMOTE_APP}/data/updates
  tar -xzf /tmp/app_code.tar.gz -C ${REMOTE_APP}
  rm -f /tmp/app_code.tar.gz
  if [ '${HAS_RULES}' = '1' ] && [ -f /tmp/rules.json ]; then
    mv -f /tmp/rules.json ${REMOTE_APP}/data/updates/rules.json
  fi
  chown -R autoledger:autoledger ${REMOTE_APP}/app ${REMOTE_APP}/data/updates
  systemctl restart auto-ledger
  sleep 2
  curl -sS http://127.0.0.1:8765/health && echo ''
"
echo "✅ 极速热更新完成！App 打开后自动拉取最新规则与计算结果，无需重新安装 APK。"
