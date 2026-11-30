#!/usr/bin/env bash
set -euo pipefail

# AutoLedger Ubuntu 云服务器（2核2G 及以上）一键部署脚本
# 特点：使用 PyPI 镜像源 + 独立 Python venv + systemd 守护进程（常驻内存约 ~70MB）

APP_DIR="$(cd "$(dirname "$0")" && pwd)"
ENV_FILE="$APP_DIR/.env"
VENV_DIR="$APP_DIR/.venv"
SERVICE_NAME="auto-ledger"

echo "=========================================="
echo "  AutoLedger 云端加密版 一键部署 (Ubuntu)"
echo "=========================================="

# 1. 安装基础 Python 环境（Ubuntu 24.04 必须检查 ensurepip，防止缺少 python3.12-venv）
if ! command -v python3 >/dev/null 2>&1 || ! python3 -c "import venv, ensurepip" >/dev/null 2>&1; then
  echo ">>> 正在安装 python3-venv 与基础组件..."
  apt-get update -qq
  PY_VER="$(python3 -c 'import sys; print(f"{sys.version_info.major}.{sys.version_info.minor}")' 2>/dev/null || echo '')"
  apt-get install -y -qq python3 python3-venv ${PY_VER:+python${PY_VER}-venv} python3-pip curl openssl
fi

# 2. 生成或保留 .env（自动生成高强度 API_TOKEN 和 AES-256-GCM TRANSPORT_SECRET）
if [ ! -f "$ENV_FILE" ]; then
  API_TOK="$(openssl rand -hex 20)"
  TRANS_SEC="$(openssl rand -hex 24)"
  cat > "$ENV_FILE" <<EOF
TZ=Asia/Shanghai
DATA_DIR=$APP_DIR/data
API_TOKEN=$API_TOK
TRANSPORT_SECRET=$TRANS_SEC
REQUIRE_ENCRYPTED_TRANSPORT=true
AUTO_LEDGER_PORT=8765
EOF
  chmod 600 "$ENV_FILE"
  echo ">>> 已生成全新加密配置文件：$ENV_FILE"
else
  echo ">>> 检测到已有 $ENV_FILE，保留原有密钥与配置（升级不重置）。"
  if ! grep -q "^TRANSPORT_SECRET=" "$ENV_FILE"; then
    TRANS_SEC="$(openssl rand -hex 24)"
    echo "TRANSPORT_SECRET=$TRANS_SEC" >> "$ENV_FILE"
    echo "REQUIRE_ENCRYPTED_TRANSPORT=true" >> "$ENV_FILE"
  fi
fi

# 3. 创建独立虚拟环境并使用清华源快速安装依赖
if [ ! -x "$VENV_DIR/bin/pip" ]; then
  rm -rf "$VENV_DIR"
  python3 -m venv "$VENV_DIR"
fi
echo ">>> 正在安装 Python 依赖（使用国内镜像源，显示实时进度）..."
"$VENV_DIR/bin/pip" install --timeout 20 -r "$APP_DIR/requirements.txt" \
  -i https://mirrors.aliyun.com/pypi/simple/ \
  --trusted-host mirrors.aliyun.com \
  --extra-index-url https://pypi.org/simple

mkdir -p "$APP_DIR/data/updates"

# 4. 创建无登录权限的专用低权限运行账号 autoledger，彻底告别 root 运行服务
if ! id -u autoledger >/dev/null 2>&1; then
  useradd --system --no-create-home --shell /usr/sbin/nologin autoledger
fi
chown -R autoledger:autoledger "$APP_DIR"
chmod 600 "$ENV_FILE"
chmod 700 "$APP_DIR/data"

# 5. 配置安全加固版 systemd 开机自启守护进程（降权 + 私有 /tmp + 只读系统目录）
cat > "/etc/systemd/system/${SERVICE_NAME}.service" <<EOF
[Unit]
Description=AutoLedger Encrypted Personal Bookkeeping Backend
After=network.target

[Service]
Type=simple
User=autoledger
Group=autoledger
WorkingDirectory=$APP_DIR
EnvironmentFile=$ENV_FILE
Environment=PYTHONDONTWRITEBYTECODE=1
ExecStart=$VENV_DIR/bin/uvicorn app.main:app --host 0.0.0.0 --port 8765 --workers 1
Restart=always
RestartSec=3
MemoryMax=512M
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=strict
ProtectHome=true
ReadWritePaths=$APP_DIR/data

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable "$SERVICE_NAME" >/dev/null 2>&1
systemctl restart "$SERVICE_NAME"
sleep 2

# 5. 检查本机服务状态并打印手机端配置参数
echo ""
echo ">>> 服务健康检查："
curl -sS http://127.0.0.1:8765/health && echo ""
echo ""

source "$ENV_FILE"
PUB_IP="$(curl -sS --max-time 3 https://ifconfig.me 2>/dev/null || curl -sS --max-time 3 http://ip.sb 2>/dev/null || echo '你的公网IP')"

echo "=========================================="
echo "✅ AutoLedger 加密云端已启动并设为开机自启！"
echo "=========================================="
echo "📱 请在手机 App「设置 → 外观连接」中填入："
echo "   1) 主服务器地址 : http://${PUB_IP}:8765"
echo "   2) 开启「传输加密 (AES-256-GCM)」"
echo "   3) 传输加密密钥 : ${TRANSPORT_SECRET}"
echo "   4) API_TOKEN   : ${API_TOKEN}"
echo ""
echo "🔐 默认管理员账号：admin   初始密码：changeme123456（可在 .env 设置 DEFAULT_ADMIN_PASSWORD，登录后请尽快修改）"
echo "🛡️ 防火墙提示：请确认云服务器安全组 / 防火墙已放行 TCP 8765 端口"
echo "📋 查看运行日志：journalctl -u auto-ledger -f"
echo "=========================================="
