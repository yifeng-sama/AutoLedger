# AutoLedger 系统架构与模块说明

本文档详细阐述 AutoLedger 的整体拓扑、跨设备捕获与去重数据流、Android 客户端模块划分、后端分层结构、核心 UI 设计规范以及 SQLite 数据库模型，帮助开发者快速理解全栈实现。

---

## 1. 整体分层架构

AutoLedger 采用 **「离线优先客户端 + 端到端密文网关 + 轻量单容器私有云后端」** 架构，服务端仅依赖 Python FastAPI 与 SQLite WAL，常驻内存约 `35~70 MB`。

```mermaid
flowchart TB
    subgraph Client["Android 客户端 (Kotlin + Jetpack Compose · R8 单 DEX)"]
        UI["UI 表现层 (ui/)\n月账单 / 日历规划 / 会员账单 / 设置 / 一键隐私隐藏"]
        Cap["捕获与胶囊层 (service/ & parser/ & notification/)\n无障碍 / 银行短信 / 通知 / 取件码实时胶囊 & 超级岛 / ML Kit OCR"]
        Store["本地持久与同步层 (data/)\nSQLite 离线队列 + WorkManager + 概览/取件码缓存"]
        Net["网络与安全层\nBackendClient(共享连接池) + TransportCryptoInterceptor\nSmsOtpCrypto + ApkDeltaPatcher"]
    end

    subgraph Gateway["统一安全网关 (server/app/main.py)"]
        RPC["POST /api/e2e/rpc\nAES-256-GCM 拆包 & 时间戳/Nonce 防重放"]
        Auth["多账号会话鉴权 (auth.py)\nBearer alu_... / 可选兼容 API_TOKEN"]
    end

    subgraph Domain["后端领域模块 (server/app/)"]
        Dedup["dedup.py & history_import.py\n跨端 ±180s 去重 / 多截图批量导入与无损撤回"]
        Cls["classifier.py & sub_vision.py\n规则 + 商户记忆 + 可选 LLM/识图"]
        Plan["planning.py\n6大类习惯预算 & 预付款跨月顺延 & 个人余额核算"]
        Track["subscriptions.py / phone_plans.py(按天均摊)\ncredit_bills.py / friend_loans.py"]
        Commit["commitments.py\n全量月度应付聚合引擎 & 快递取件码同步"]
        Relay["otp_relay.py\n内存态密文验证码信箱"]
        Ota["apk_delta.py\nALDP1 差分补丁与短效下载票据"]
    end

    DB[("SQLite WAL\nauto_ledger.db")]

    Cap --> Store --> Net
    UI <--> Store
    UI <--> Net
    Net <==AES-256-GCM==> RPC --> Auth
    Auth --> Dedup & Cls & Plan & Track & Commit & Relay & Ota
    Dedup & Cls & Plan & Track & Commit --> DB
```

---

## 2. 跨设备自动捕获与融合去重流程

当用户使用副机（如支付宝）扫码走银行卡付款、同时主机收到银行扣款短信时，两条记录会各自携带真实 `occurred_at` 时间戳上传并在服务端自动融合为单笔账单，并通知冗余端撤回重复横幅：

```mermaid
sequenceDiagram
    participant P1 as 手机 A (支付宝/微信无障碍)
    participant P2 as 手机 B (银行动账短信)
    participant API as 私有云后端 (/api/e2e/rpc)
    participant Dedup as dedup.py 去重引擎
    participant DB as SQLite WAL

    P1->>P1: 捕获支付成功页 (商户=麦当劳, ¥38.50)
    P1->>API: 加密上报 client_event_id=A-1
    API->>Dedup: 检查 ±180s 同金额记录
    Dedup->>DB: 无冲突 -> 插入新记录 (id=101)
    API-->>P1: 200 OK (弹出通知栏快速回复目的)

    P2->>P2: 收到银行扣款短信 (尾号卡, ¥38.50)
    P2->>API: 加密上报 client_event_id=B-1
    API->>Dedup: 命中 id=101 (±180s + 同金额 + 跨渠道)
    Dedup->>DB: 融合支付方式 ("支付宝 · 招行")，保留真实商户
    API-->>P2: merged=true -> 本地静默取消重复通知
```

---

## 3. Android 客户端目录结构 (`android/app/src/main/java/com/autoledger/`)

| 目录 / 文件 | 职责说明 |
| --- | --- |
| `MainActivity.kt` | 顶层容器：`HorizontalPager` 4 大 Tab、极简一体胶囊 TopAppBar、自定义 `64dp` 底栏、`supervisorScope` 并发刷新引擎、全局 `hideAmounts` 隐私状态注入与弹窗编排 |
| **`data/`** | 数据模型、加密、网络与持久化层 |
| └ `BackendClient.kt` | 全量 REST API 封装、**全局单例共享 `OkHttpClient` 连接池与分发器（同主机并发 12）**、原子冷却局域网自愈切换 |
| └ `TransportCrypto.kt` | AES-256-GCM 信封加解密与 OkHttp `TransportCryptoInterceptor` 透明拦截器 |
| └ `SmsOtpCrypto.kt` | ChaCha20-Poly1305 + PBKDF2-SHA512 零知识验证码加解密 |
| └ `ApkDeltaPatcher.kt` | 客户端 ALDP1 二进制增量补丁合成器与 SHA-256 逐字节校验 |
| └ `AppUpdater.kt` & `HotConfigStore.kt` | 0KB 热配置拉取、共享连接池增量补丁优先下载与全量 APK 兜底安装 |
| └ `LedgerDbHelper.kt` & `OverviewCache.kt` | 本地未同步交易/取件码 SQLite 队列（DB v3）与月度总览离线秒开缓存 |
| └ `ServerOverviewModels.kt` & `Prefs.kt` | 全量领域数据模型（含个人余额、候选续费/充值账单、`FriendLoanItem`、`PickupCodeItem`、`MonthlyCommitmentSummary` 等）与 `SharedPreferences`（含隐私隐藏持久化） |
| **`service/` & `parser/`** | 自动捕获、OCR、快递取件码、短信解析与离线补传 |
| └ `PaymentAccessibilityService.kt` | 无障碍节点监听 + Android 11+ 静默截屏内存态 ML Kit 中文 OCR 兜底 |
| └ `BankSmsReceiver.kt` / `SmsInboxObserver.kt` | 银行动账短信、快递取件码短信与加密验证码发件监听 |
| └ `BankSmsParser.kt` / `PaymentScreenParser.kt` / `PickupCodeParser.kt` / `SubscriptionOcrParser.kt` / `SmartScreenshotClassifier.kt` | 多渠道支付文本、动账短信、多驿站取件码、会员截图及四场景自适应离线分类规则 |
| └ `CapturePipeline.kt` / `PickupCodePipeline.kt` / `OtpRelayPipeline.kt` & `SyncWorker.kt` | 统一入库、离线取件码队列同步、通知触发与 WorkManager 后台断点补传 |
| └ `PickupLiveService.kt` & `OtpArrivalWatcher.kt` | Android 16 实时胶囊 `specialUse` 前景服务（无未取件自动退出零耗电）与跨机后台长轮询 |
| └ `RootKeepAliveHelper.kt` | 可选 Root 环境下拉活无障碍服务与电池白名单 |
| **`notification/`** | 通知栏交互与双平台常驻胶囊 |
| └ `LedgerNotificationHelper.kt` & `NotificationActionReceiver.kt` | 通知栏直接回复（`RemoteInput`）、一键撤销、Android 16 Live Updates（`setShortCriticalText` / 锁屏与解锁自适应胶囊）与诊断自检 |
| └ `HyperFocusHelper.kt` | 可选小米澎湃 OS 焦点通知与超级岛 V3 长驻适配 |
| **`ui/`** | Jetpack Compose 界面层（PulseLedger 视觉体系） |
| └ `AppTheme.kt` / `PulseMotion.kt` / `PulsePrimitives.kt` | 主题令牌、5 套强调色、4 套防冲突色移表、统一苹果阻尼弹簧规范（`PulseMotion` / `PulseExpandableContent` / `PulseRotatingChevron`）、全局隐私脱敏动画（`PulseAmountText` / `PrivacyEyeToggle`）、iOS 滑动胶囊滑块（`PulseSegmentedToggle`）、弹簧下划线导航（`PulseSubTabRow`）、动态预算条（`PulseBudgetMeter`）与 6 格续航条 |
| └ `SmartScreenshotComponents.kt` | 非阻塞「卡片上传 → 顶部扫描横条 → Apple Pay 绿线成圆打勾 → 三段串行收尾」动效宿主（`ScreenshotMorphOverlay` / `ScreenshotMorphSlotSpacer`）、离线横行 OCR 合并与结果类型纠偏条 |
| └ `LedgerIcons.kt` | 轻量自绘矢量图标集（含隐私睁/闭眼图标，替代 14MB `material-icons-extended`） |
| └ `MonthlyHomeTab.kt` & `ChartsComponents.kt` | Tab 0 大呼吸感全屏仪表盘（本月净支出 + 我的余额校准 + 待扣/亲属卡）、环形图、每日柱状图、日均预算水位填充月历 |
| └ `CalendarToolsTab.kt` & `PlanningComponents.kt` | Tab 1 日历、带双段进度条的 6 大类预算规划表、近期预付款、报销核销、固定账单 |
| └ `SubscriptionsTab.kt` & `MonthlyCommitmentCard.kt` | Tab 2 对仗全屏月度应付总计仪表盘、横向 5 类筛选胶囊、一键「我已续费」关联近期账单 |
| └ `CreditBillComponents.kt` / `FriendLoanComponents.kt` / `PhonePlanComponents.kt` | 白条月付多期负债卡、朋友借账单期「未还/已还」卡、话费预付按月/按天均摊 6 格续航卡与优惠面额关联弹窗 |
| └ `HistoryImportDialog.kt` & `PickupCodeComponents.kt` | 多截图历史账单导入（去重 + 冲突裁决 + 批次一键无损撤回）与首页待取快递置顶卡 |
| └ `SettingsTab.kt` / `AccountComponents.kt` / `OtpVaultComponents.kt` | Tab 3 系统健康条、隐私模式开关、异常优先权限体检、多账号与加密验证码收件箱 |

### 客户端性能优化与构建架构（v2.2.9+）

1. **R8 极致瘦身与单 DEX 构建**：Release 构建开启 `isMinifyEnabled = true` 与 `isShrinkResources = true`（规则见 `android/app/proguard-rules.pro`，完整保护 Manifest 组件、`SyncWorker`、ML Kit OCR、OkHttp 与系统反射），将 DEX 由 3 个共 `25.3 MB` 压缩为单个 `classes.dex`（`5.6 MB`，缩减 **77.8%**），整包 APK 从 `37.5 MB` 瘦身至 **`18.4 MB`**（直降 **51%**），冷启动更快且 OTA 增量补丁更小。
2. **全局共享 OkHttp 连接池与分发器**：`BackendClient` 与 `AppUpdater` 统一从单例 `sharedBaseClient` 通过 `.newBuilder()` 派生，全应用共享单一 TCP/TLS Keep-Alive 连接池（8 槽位 / 2 分钟）与线程池（同主机最大并发 12），杜绝反复建池导致的连接抖动与线程泄漏。
3. **首页 `supervisorScope` 并发刷新与请求去重**：启动与下拉刷新由原先 10 个串行接口改为并发发射，首屏 `fetchMonthlyOverview` 以 `1×RTT` 优先落屏渲染，其余子清单异步回填且单个异常互不影响；消除重复的 `fetchBudgetPlan` 请求。
4. **全局响应式一键隐私隐藏**：通过顶层 `CompositionLocalProvider(LocalPrivacyHideAmounts)` 驱动全应用所有金额展示组件秒切 `¥****`（日历格子缩为 `••`），零布局跳动、跨重启持久化，同时在主动点开编辑对话框时保留真实值便于录入。

### UI 视觉规范三大法则（v2.1.1+）

1. **形状表类型（Shape = Kind）**：使用纯几何图形区分资金属性——`■` 实心方（欠款/待还）、`○` 空心圆（预付话费）、`◜` 缺口弧（周期订阅）、`▢` 虚线框（计划预付）、`○○` 双圆（亲属卡代管）。
2. **颜色+形状表紧急度（Color + Shape = Severity）**：仅在 `≤7 天` 临期或逾期/短缺时着色，配合空心环（正常）/ 半圆（预警）/ 实心点（紧急）保证色弱无障碍可读。
3. **强调色仅用于交互（Accent = Action Only）**：5 套强调色均配备**防冲突语义色移表**（例如选择翡翠绿主题时，正常语义绿自动微移为橄榄绿；选择玫瑰红时，告警红自动微移为砖橙红），且 6 大类图表使用完全独立的分类色盘。

---

## 4. 后端目录结构 (`server/`)

| 文件 | 职责说明 |
| --- | --- |
| `app/main.py` | FastAPI 应用装配、PQ `v2` / AES-GCM 网关、防降级/防爆破限流、全量 REST API 与多设备会话管理 |
| `app/db.py` & `app/db_crypto.py` | SQLite（与 `ALDB1` 内存态 AES-256-GCM 静态加密库）、写防抖刷盘、无损迁移与全表 CRUD |
| `app/rate_limit.py` & `app/backup_scheduler.py` | 登录/注册/握手滑动窗口限流器，每日 7 天轮转 `ALDB1` 加密快照与过期会话清理调度 |
| `app/models.py` | Pydantic v2 请求与响应 Schema 校验 |
| `app/crypto_transport.py` | AES-256-GCM 端到端信封加解密（PBKDF2/SHA-256 密钥派生与 Android 端字节级一致） |
| `app/auth.py` | 多账号密码哈希（PBKDF2-HMAC-SHA256）、`alu_` 会话令牌与管理员权限隔离 |
| `app/dedup.py` | 跨设备 `±180s` 金额与渠道融合去重引擎 |
| `app/history_import.py` | 多截图 OCR 账单去重合并、冲突比对与单事务批次快照无损撤回 |
| `app/classifier.py` | 关键词规则 + 历史商户习惯记忆 + 可选 OpenAI 兼容大模型分类推断 |
| `app/planning.py` | 6 大类习惯预算推演与近期预付款跨月自动顺延 |
| `app/subscriptions.py` | 会员订阅生命周期、品牌词根智能匹配自动续费、候选近期账单召回与手动一键续费 |
| `app/phone_plans.py` | 话费按月一次扣 / 按天零误差均摊扣租、充值账单实时自动匹配与优惠实付整数面额推断 |
| `app/credit_bills.py` | 白条/月付多期账单聚合、可用额度计算与月度预扣联动 |
| `app/friend_loans.py` | 朋友借账单期管理、已还/未还双向切换与选填还款月汇总联动 |
| `app/commitments.py` | 聚合 6 类账单（白条、朋友借账、话费、会员、固定账单、近期预付）生成任意月份应付总计 |
| `app/otp_relay.py` | 纯内存态零知识加密验证码信箱（TTL 自动过期 + 阅后即焚） |
| `app/sub_vision.py` & `app/schedule_vision.py` | 会员截图 & 教务课表/考试截图混合识图与公网 SSRF 防护校验 |
| `app/qq_bot.py` & `app/recurring.py` | OneBot v11 机器人指令/日报后台协程、固定账单定时入账协程 |
| `apk_delta.py` & `db_vault_tool.py` | 纯标准库 ALDP1 二进制增量差分补丁生成器与 `ALDB1` 加密保险库离线迁移/核验工具 |
| `upgrade_cloud.sh` / `push_hot_update.sh` / `pull_encrypted_backup.sh` | 云端无损升级（双端 OTA + 自动补丁）、0KB 热更新与一键拉取加密备份脚本 |

---

## 5. 数据库核心表一览 (SQLite WAL)

所有业务表均带有 `user_id` 实现严格的多账号账本隔离：

- `users` / `user_sessions`：多账号体系、PBKDF2 密码哈希、独立会话令牌，以及个人余额校准基线（`my_balance_base_cents` / `my_balance_base_at`）
- `transactions`：消费/收入/亲属卡流水、跨端融合来源（`merged_sources`）与报销状态
- `import_batches`：多截图历史账本导入批次记录与覆盖前快照，支撑 100% 无损撤回
- `pickup_codes`：短信自动捕获的快递取件码记录（24h 防重、`is_picked` 状态与跨机同步）
- `merchant_memory`：用户手动修改目的后的商户记忆映射，越用越准
- `subscriptions`：会员订阅（自动/手动续费、`plan_renew`、价格预估、品牌词根自动匹配与实付校准）
- `phone_plans`：电话卡月租、扣费模式（`deduct_mode`: `monthly` / `daily`）、逐日扣费锚点、防重复入账标记（`last_recharged_tx_id`）、余额、固定充值额与续航追踪
- `credit_bills`：白条/月付/信用卡多期账单（`monthly_bills_json`）与额度
- `friend_loans`：朋友借账单期记录（金额、`due_ym`/`due_date`、`is_paid`、`paid_at`）
- `recurring_rules`：周期性固定账单规则（按月自动入账防重复）
- `category_budgets` & `planned_expenses`：6 大类月度预算计划与可顺延近期预付款
- `settings`：全局配置（邀请码、LLM、OneBot、迁移标记等）
