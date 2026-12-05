# 安全设计、端到端加密与服务端加固

AutoLedger 面向个人公网 IP 直连或私有云部署场景设计，核心目标是：**即使在无域名证书的公网 IP 环境下，账单、账号密码与短信验证码也全程密文传输，且服务器进程遵循最小权限隔离。**

---

## 1. 全链路传输加密网关（PQ 混合 `v2` + AES-256-GCM）

当服务端在 `.env` 中配置 `TRANSPORT_SECRET` 并开启 `REQUIRE_ENCRYPTED_TRANSPORT=true` 时：

1. **强制拒收明文**：除 `/health`、握手接口（`/api/e2e/pq-init`、`/api/e2e/pq-handshake`）、加密网关 `POST /api/e2e/rpc` 与携带短效 HMAC 签名的 OTA 下载端点外，所有直接访问业务 API 的明文请求一律返回 `HTTP 426 Upgrade Required`。
2. **后量子混合前向安全握手（`v2`：`X25519 + NIST FIPS 203 ML-KEM-768 + PSK`）**：
   - 客户端先通过 `GET /api/e2e/pq-init` 拉取服务端短周期轮换的 `X25519` 公钥与 `ML-KEM-768` 封装密钥，并校验证实 `TRANSPORT_SECRET` 派生的 PSK MAC（防公钥掉包）；
   - 客户端在本地执行 `X25519` 密钥交换与 `ML-KEM-768` 封装生成共享秘密，混合 `client_salt` 与 `key_id` 经 HKDF 派生独立会话密钥 `sid`；
   - 后续所有业务 RPC 经 `POST /api/e2e/rpc`（`{"v": 2, "sid": "...", "iv": "...", "ct": "..."}`）封装并携带时间戳（±300s）与 Nonce 防重放；开启 `REQUIRE_PQ_V2=true` 后彻底关闭旧版 `v1` 静态密钥信封防降级。
3. **跨端一致性验证**：服务端 [crypto_transport.py](../server/app/crypto_transport.py) 与客户端 [TransportCryptoTest.kt](../android/app/src/test/java/com/autoledger/data/TransportCryptoTest.kt) 共享标准密文向量与 PQ 握手测试，保证跨语言字节级互通。

---

## 1.5 云端全库静态加密（ALDB1）与自动快照

- **整库内存 + AES-256-GCM 落盘**：配置 `DB_ENCRYPTION_KEY` 或 `ENCRYPT_DB_AT_REST=true`（严格云端模式下默认自动开启）后，服务端启动时将明文 SQLite 无损迁移为 `auto_ledger.db.enc`（`ALDB1` 格式：24B 头部作为 AAD，每笔提交独立 16B 随机盐 + 12B Nonce），并以全零覆写彻底粉碎磁盘明文 `.db/.wal/.shm`；
- **防抖刷盘与自动快照**：支持通过 `DB_FLUSH_DEBOUNCE_SECONDS` 合并高频写盘（进程退出前强制落盘），后台每日自动生成一份加密快照（保留最近 7 份轮转，支持 `/api/admin/backups` 及 `server/pull_encrypted_backup.sh` 拉取到本地）；离线迁移与检验工具见 `server/db_vault_tool.py`。

---

## 2. 零知识加密短信验证码中继（ChaCha20-Poly1305）

对于双机用户（例如收短信机与日常主力机分离），AutoLedger 提供可选的端到端加密验证码中继：

- **本地加密**：发件机在本地使用 `PBKDF2-HMAC-SHA512` 派生密钥，经 **ChaCha20-Poly1305** 加密短信正文后再上传密文至云端内存信箱；
- **可选防云端窥探口令**：用户可在两台手机设置同一串 `otpExtraPassphrase`（**绝不上传服务器**），即使云服务器本身被 Root 入侵也无法解密验证码内容；
- **纯内存 + 阅后即焚**：服务端 `OtpRelayStore` 绝不将密文写入 SQLite 磁盘，默认 300 秒 TTL 自动销毁，且接收机拉取解密后默认立即触发粉碎（Burn-After-Read）；
- **按需拉取**：收件机仅轮询“是否有新密文到达”的轻量状态信号，**仅在用户主动点击「拉取解密」时**才拉取并在本地解密。

---

## 3. 多账号隔离、防爆破限流、设备会话与客户端 Keystore

1. **账号数据隔离**：每条账单、会员、课表、预算、预付款、话费、信用账单与朋友借账均严格绑定 `user_id`，跨账号访问或越权修改/删除均返回 `404`。
2. **登录/注册/握手防爆破限流**：`rate_limit.py` 对 `/api/auth/login`、`/api/auth/register`（连续失败 5 次冷却 300s 返回 HTTP `429`）与 `/api/e2e/pq-handshake`（15 次冷却）实施滑动窗口限流；支持通过 `GET /api/auth/sessions`、`DELETE /api/auth/sessions/{id}` 与 `POST /api/auth/sessions/revoke-others` 查看与下线已登录设备。
3. **废止旧全局 Token**：多账号登录后，可在 `.env` 将 `DISABLE_LEGACY_API_TOKEN=true`，彻底关闭旧版静态 `API_TOKEN` 直连，仅允许可随时吊销的独立会话令牌 `alu_...`。
4. **SSRF 防护**：会员识图、课表识图与外部 URL 校验模块（`sub_vision.py`）显式拦截环回地址、内网私有段、链路本地与云厂商元数据地址（`169.254.169.254`、`100.64.0.0/10` 等）。
5. **Android 客户端本地安全加固**：
   - `AndroidManifest.xml` 强制 `android:allowBackup="false"`，杜绝厂商/云备份导出应用内凭证与离线流水库；
   - `SecurePrefsCrypto` 使用 **Android Keystore 硬件级 AES-256-GCM** 加密存储本地 `apiToken`、`transportSecret`、`otpExtraPassphrase`、`authToken` 与 `llmApiKey`（兼容旧版明文静默迁移）。
6. **Linux `systemd` 安全沙箱**：部署脚本默认创建无登录权限系统账号 `autoledger`，并启用：
   - `NoNewPrivileges=true`
   - `PrivateTmp=true`
   - `ProtectSystem=strict`
   - `ProtectHome=true`
   - `ReadWritePaths=/opt/auto-ledger-cloud/data`（仅允许读写数据目录，`.env` 权限锁死 `600`）
7. **客户端本地防窥屏隐私模式**：通过全局响应式 `LocalPrivacyHideAmounts`（持久化于本地 `SharedPreferences`），支持在首页、会员页与设置页一键将全应用金额瞬间脱敏为 `¥****`（日历格子与桌面小组件同步缩为 `••`），在公共场合查看账本无需担心余额或支出泄露。
