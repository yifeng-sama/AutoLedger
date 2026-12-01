# 安全设计、端到端加密与服务端加固

AutoLedger 面向个人公网 IP 直连或私有云部署场景设计，核心目标是：**即使在无域名证书的公网 IP 环境下，账单、账号密码与短信验证码也全程密文传输，且服务器进程遵循最小权限隔离。**

---

## 1. 全链路传输加密网关（AES-256-GCM）

当服务端在 `.env` 中配置 `TRANSPORT_SECRET` 并开启 `REQUIRE_ENCRYPTED_TRANSPORT=true` 时：

1. **强制拒收明文**：除 `/health`、加密网关 `POST /api/e2e/rpc` 与携带短效 HMAC 签名的 OTA 下载端点外，所有直接访问业务 API 的明文请求一律返回 `HTTP 426 Upgrade Required`。
2. **信封结构**：
   - 客户端 `TransportCryptoInterceptor` 自动拦截所有业务 HTTP 请求，将 `method`、`path`、`query`、`headers`（含 Bearer Token）、`body_b64`、`ts`（毫秒时间戳）与 `nonce`（随机 UUID）打包为 JSON 明文；
   - 使用 `SHA-256(TRANSPORT_SECRET)` 派生 256-bit 密钥 + 随机 96-bit IV，经 **AES-256-GCM** 加密后封装为 `{"v": 1, "iv": "...", "ct": "..."}` 发送至 `POST /api/e2e/rpc`；
   - 服务端验证时间戳窗口（±300s）与 Nonce 防重放缓存后，在内部 ASGI 路由直接调度对应接口，再将响应状态码与响应体用新随机 IV 加密返回。
3. **跨端一致性验证**：服务端 [crypto_transport.py](../server/app/crypto_transport.py) 与客户端 [TransportCryptoTest.kt](../android/app/src/test/java/com/autoledger/data/TransportCryptoTest.kt) 共享标准密文向量，保证跨语言字节级互通。

---

## 2. 零知识加密短信验证码中继（ChaCha20-Poly1305）

对于双机用户（例如收短信机与日常主力机分离），AutoLedger 提供可选的端到端加密验证码中继：

- **本地加密**：发件机在本地使用 `PBKDF2-HMAC-SHA512` 派生密钥，经 **ChaCha20-Poly1305** 加密短信正文后再上传密文至云端内存信箱；
- **可选防云端窥探口令**：用户可在两台手机设置同一串 `otpExtraPassphrase`（**绝不上传服务器**），即使云服务器本身被 Root 入侵也无法解密验证码内容；
- **纯内存 + 阅后即焚**：服务端 `OtpRelayStore` 绝不将密文写入 SQLite 磁盘，默认 300 秒 TTL 自动销毁，且接收机拉取解密后默认立即触发粉碎（Burn-After-Read）；
- **按需拉取**：收件机仅轮询“是否有新密文到达”的轻量状态信号，**仅在用户主动点击「拉取解密」时**才拉取并在本地解密。

---

## 3. 多账号隔离与最小权限部署

1. **账号数据隔离**：每条账单、会员、预算、预付款、话费、信用账单与朋友借账均严格绑定 `user_id`，跨账号访问或越权修改/删除均返回 `404`。
2. **废止旧全局 Token**：多账号登录后，可在 `.env` 将 `DISABLE_LEGACY_API_TOKEN=true`，彻底关闭旧版静态 `API_TOKEN` 直连，仅允许可随时吊销的独立会话令牌 `alu_...`。
3. **SSRF 防护**：会员识图与外部 URL 校验模块（`sub_vision.py`）显式拦截环回地址、内网私有段、链路本地与云厂商元数据地址（`169.254.169.254`、`100.64.0.0/10` 等）。
4. **Linux `systemd` 安全沙箱**：部署脚本默认创建无登录权限系统账号 `autoledger`，并启用：
   - `NoNewPrivileges=true`
   - `PrivateTmp=true`
   - `ProtectSystem=strict`
   - `ProtectHome=true`
   - `ReadWritePaths=/opt/auto-ledger-cloud/data`（仅允许读写数据目录，`.env` 权限锁死 `600`）
5. **客户端本地防窥屏隐私模式**：通过全局响应式 `LocalPrivacyHideAmounts`（持久化于本地 `SharedPreferences`），支持在首页、会员页与设置页一键将全应用金额瞬间脱敏为 `¥****`（日历格子缩为 `••`），在公共场合查看账本无需担心余额或支出泄露。
