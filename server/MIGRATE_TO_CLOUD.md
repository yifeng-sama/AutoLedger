# AutoLedger 云服务器一键无缝迁移指南

AutoLedger 后端完全独立封装（单 SQLite 数据库 + 无外部强依赖），3 分钟即可从本地环境迁移到任意 Linux 云服务器。

> **⚠️ 重要安全前置提醒**：在使用云服务器并上传您的私人数据之前，**请务必清楚您正在做什么且充分知晓数据泄露风险**。请至少先基础了解**数据加密、密钥管理、防火墙与服务器网络通讯**等相关内容；若不熟悉服务器安全运维，**建议先向 AI 详细询问安全部署步骤与注意事项后再操作**。因不当操作、配置错误或端口误暴露造成的任何数据泄露或损失，**本人不负任何责任**。

---

## 第一步：在本地生成完整迁移包
在终端执行：
```bash
cd server
./backup_for_cloud.sh
```
脚本会使用 SQLite 在线原子备份安全导出你所有的历史账单、会员、大类预算、计划预付款和配置，并打包到 `dist/auto-ledger-cloud-migrate-*.tar.gz`。

> 也可以随时在浏览器访问 `http://127.0.0.1:8765/api/admin/export-bundle?token=你的API_TOKEN` 在线下载迁移包。

---

## 第二步：上传到云服务器并启动
```bash
# 1. 上传并解压
scp dist/auto-ledger-cloud-migrate-*.tar.gz root@你的服务器IP:/opt/
ssh root@你的服务器IP
cd /opt && tar -xzf auto-ledger-cloud-migrate-*.tar.gz && cd auto-ledger-cloud

# 2. 配置高强度 API_TOKEN
cp .env.cloud.example .env
# 推荐用随机 40 位十六进制密钥替换 API_TOKEN：
sed -i "s/replace-with-strong-random-token-2026/$(openssl rand -hex 20)/" .env
cat .env

# 3A. 方式一（推荐，有域名自动 HTTPS，安全且随时可接入短信验证码转发）：
cp Caddyfile.example Caddyfile
# 编辑 Caddyfile 填入你的域名，并将 .env 中 AUTO_LEDGER_BIND 改为 127.0.0.1
docker compose -f docker-compose.cloud.yml --profile https up -d --build

# 3B. 方式二（无域名，配合 Tailscale / IP 直连）：
docker compose -f docker-compose.cloud.yml up -d --build
```

---

## 第三步：手机 App 无痛切换（免重装、免重授权）
1. 在各台手机上打开 AutoLedger → **`设置 → 外观连接`**；
2. 将「主服务器地址」改为 `https://你的域名`（或 `http://你的服务器IP:8765`），「API_TOKEN」改为新密钥；
3. 手机会自动识别为 **☁️ 云端托管模式**（关闭无意义的局域网扫段，出门用 4G/5G 也能 0 秒同步记账与接收 OTA 更新！），点击 **保存配置 → 测试连通性** 即全部切换完成。
