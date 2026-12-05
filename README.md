# AutoLedger · 多端无感自动记账与账单管理系统

> Android (Jetpack Compose) + Python (FastAPI & SQLite) + 端到端加密传输 + 真增量差分 OTA

---

## 写在前面：项目初衷

做 AutoLedger 的初衷非常纯粹：**不想为了日常记账年年给商业记账软件交会员费**，也不希望把自己的每一笔消费流水、银行短信和生活习惯交给第三方商业云平台。

市面上的记账 App 要么核心功能（自动记账、多端同步、预算分析、账单导出）层层收费，要么广告繁杂、数据难以自主掌控。于是干脆自己动手打造一套**完全部署在个人私有服务器上的全自动无感记账工具**——不依赖商业 SaaS，一切功能都只围绕**满足自己的真实日常需求**自然生长（双机支付/短信自动捕获、跨端去重、月度预算、白条/朋友借账/话费/会员统一追踪）。

本项目**不是商业产品，也没有任何商业化运营或对外分发计划**；将仓库公开在 GitHub，仅用于记录迭代过程以及方便与朋友之间的分享交流和协作共创。

---

> [!CAUTION]
> ## ⚠️ 重要法律声明、软件著作权与全维度风险提示（使用前必读）
>
> **1. 严守刑事与合规红线（严禁用于他人设备）**：本项目含无障碍服务、通知/短信读取与离线截屏 OCR 能力，**严格限定用于使用者本人合法拥有的自有设备**；严禁未经授权监听他人手机、截获他人验证码或用于任何黑灰产/违法犯罪活动，违者独立承担全部刑事、行政及民事责任。
>
> **2. 第三方账号封号 / 风控风险**：使用无障碍服务、通知监听、静默截屏 OCR、可选 Root 保活 / LSPosed 超级岛或 OneBot v11（QQ 机器人）联动，可能触发微信、支付宝、银行 App、QQ 或系统厂商的反自动化风控检测，**存在导致账号受限、冻结甚至永久封禁的风险**。
>
> **3. 软件著作权与严禁二次分发（公开代码 ≠ 放弃版权）**：作者与共创者对本项目依法享有完整的**软件著作权（All Rights Reserved）**，公开源码仅限备份与好友间分享共创，**绝非自由开源许可**；**本人不接受任何形式的二次分发、转载搬运、打包传播、换壳上架或商业使用**，侵权必究。
>
> **4. 第三方品牌与商标归属声明**：本项目提及的微信、支付宝、京东/京东白条、抖音/抖音月付、淘宝、QQ、各大银行、三大运营商、澎湃 OS、DeepSeek 等名称与商标**均归其各自所属公司及权利人所有**；本项目完全独立，**与上述任何机构无任何关联、合作、赞助或官方授权关系**。
>
> **5. 验证码 / AI / 自建服务器 / 非财务借贷凭证免责**：短信验证码中继、可选第三方 AI 识图、OTA/Root 覆盖及公网服务器部署均存在极高安全与合规要求，由部署者与使用者自行把控；本软件记录的账单与 **「朋友借账」仅作日常备忘，不构成法律借条、正式财务凭证或催收依据**，因漏记、误差、逾期、盗刷、封号或设备故障产生的一切后果**均由使用者自负**，作者无持续维护义务且不承担任何责任。
>
> 完整 14 章立体法律与免责条款（含课表/考试提醒、桌面小组件隐私、多账号部署者义务及适用法律）请务必阅读 [DISCLAIMER.md](./DISCLAIMER.md) 与 [LICENSE](./LICENSE)。

---

## 核心特性

| 模块 | 核心能力 |
| --- | --- |
| **多端自动捕获与去重** | 无障碍服务 + 银行动账短信 + 通知栏兜底 + Android 11+ 本地 ML Kit 离线中文 OCR（内存即识即销，不落盘不传图）；服务端 `±180s` 跨设备同金额自动融合去重 |
| **短信快递取件码置顶** | 自动捕获菜鸟驿站、丰巢、驿小哥、多多驿站、京东服务站等取件码短信（支持多码提取与 24h 防重），**首页最上方直出 + 常驻 Android 16 实时胶囊与澎湃超级岛**（锁屏/解锁自适应显示），支持一键复制与 **`未取` / `已取`** 双向切换、离线缓存及多机同步 |
| **自适应截图识别与历史导入** | 支持外部单图/多图直接分享至 AutoLedger，自动判别 **账本明细 / 银行动账短信 / 快递取件码 / 会员订阅** 四类场景（离线 OCR + DeepSeek 混合分析 + 顶部非阻塞「卡片→扫描横条→绿线成圆打勾」连贯动效 + 一键切换类型纠偏）；多图批量导入支持最多 25 张跨图去重、冲突双版本裁决与**按导入批次 100% 无损撤回** |
| **端到端后量子加密与全库静态保护** | 公网 `POST /api/e2e/rpc` 默认采用 **X25519 + NIST FIPS 203 ML-KEM-768 + AES-256-GCM 后量子混合会话（`v2`）**（支持 `REQUIRE_PQ_V2=true` 防降级、滑动窗口防爆破限流、已登录设备随时查看/踢下线）；**云端 SQLite 全库 `ALDB1` AES-256-GCM 静态加密 + 防抖刷盘 + 每日 7 天轮转快照**；**客户端 Android Keystore 硬件级凭据加密 + 禁止系统云备份**；ChaCha20-Poly1305 零知识短信验证码中继 + **全应用一键隐私隐藏（`¥****`）** |
| **月账单、余额与苹果弹簧动效** | 全屏大呼吸感地面 Hero（本月净支出 + **「我的余额」默认自动核算与手动校准**）+ **超支动态红条斜线预算进度条**；全应用统一苹果阻尼弹簧动效（切月滚轮、iOS 滑动胶囊滑块、子导航弹簧下划线、临界阻尼手风琴展开、环形图与日历选日弹性交互）；日历**日均预算水位填充**、6 大类预算规划、近期预付款、报销核销与亲属卡代管 |
| **会员与账单全聚合** | 首页对仗全屏「本月 / 下月应付总计」切月仪表盘 + 构成色带 + 原地明细展开；统一管理 **白条/月付（多期）**、**朋友借账（单期未还/已还）**、**话费套餐（按月/按天均摊扣租 + 优惠实付自动按整数面额入账 + 6 格续航条）** 与 **会员订阅（智能自动匹配 + 一键「我已续费」账单关联 + AI 截图估价）** |
| **WakeUp 课表与可滑动桌面小组件** | 整学期/单周教务课表多截图批量识别导入与考试备忘；**2×2 极简透明桌面小组件**（节次前缀 + 今日/近期预告 + 超过 2 节支持上下滑动 + **下课+1分钟/跨零点准点刷新** + 本月净支出直达） |
| **高性能与三层更新体系** | **R8 代码压缩 + 资源瘦身（单 DEX `5.6 MB`，APK 约 `20 MB`）** + 全局共享 OkHttp 连接池 + 首页并发刷新；① 0KB 热配置；② ALDP1 二进制增量补丁（仅 **~2.6 MB**，省流 87%）；③ 同签名全量 APK 自动兜底（同步支持 `SmsRelay` 云端 OTA） |

---

## 系统架构总览

```mermaid
flowchart LR
    subgraph Devices["Android 多设备客户端 (Jetpack Compose · R8 单 DEX)"]
        A1["捕获管线\n无障碍 / 银行短信 / 通知 / 离线OCR / 取件码"]
        A2["本地 SQLite + WorkManager\n离线缓存 / 实时胶囊与超级岛 / 断点补传"]
        A3["UI 4 大主页面 + 一键隐私隐藏\n并发刷新 / 共享 OkHttp 连接池"]
        A4["增量 OTA 引擎\n0KB 热配置 + ALDP1 补丁合成"]
    end

    subgraph Security["端到端加密通道"]
        E1["AES-256-GCM 加密 RPC\n/api/e2e/rpc (防重放)"]
        E2["ChaCha20-Poly1305\n零知识短信验证码中继"]
    end

    subgraph Cloud["私有云后端 (FastAPI + SQLite WAL)"]
        S1["核心账本与去重引擎\ndedup.py / classifier.py / history_import.py"]
        S2["余额核算与规划引擎\nplanning.py / commitments.py / pickup_codes"]
        S3["账单与智能匹配模块\nsubscriptions / phone_plans(按天扣租)\ncredit_bills / friend_loans"]
        S4["OTA 发布与差分引擎\napk_delta.py + 短效票据"]
    end

    subgraph Optional["可选外部集成"]
        O1["DeepSeek / OpenAI 兼容 API\n账单推断 & 会员识图"]
        O2["OneBot v11 (QQ 机器人)\n日报推送 & 指令查账"]
    end

    A1 --> A2 --> E1 --> S1
    A3 <--> E1
    A3 <--> E2 --> Cloud
    A4 <--> S4
    S1 <--> S2 <--> S3
    Cloud -.可选.-> O1
    Cloud -.可选.-> O2
```

更多详细模块拆分、跨端去重算法、UI 视觉规范与数据库结构，请阅读 [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md)。

---

## 文档导航

- [LICENSE](./LICENSE) — **软件著作权归属、保留所有权利与禁止二次分发法律声明**
- [DISCLAIMER.md](./DISCLAIMER.md) — **完整免责声明与封号风险提示**
- [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md) — **系统架构、模块划分、UI 设计规范与数据模型**
- [docs/SECURITY_AND_CRYPTO.md](./docs/SECURITY_AND_CRYPTO.md) — **AES-256-GCM 传输加密、ChaCha20 验证码中继与服务端加固**
- [docs/OTA_AND_HOT_UPDATE.md](./docs/OTA_AND_HOT_UPDATE.md) — **0KB 热配置与 ALDP1 二进制增量补丁原理**
- [server/MIGRATE_TO_CLOUD.md](./server/MIGRATE_TO_CLOUD.md) — **私有云服务器迁移与在线原子备份指南**
- [CHANGELOG.md](./CHANGELOG.md) — **里程碑大版本演进记录**

---

## 开发历程与协作成员

| 成员 | 分工角色 | 主要贡献 |
| --- | --- | --- |
| **[@yifeng-sama](https://github.com/yifeng-sama)**（作者） | **前端开发 · UX 设计** | 项目发起、Android Jetpack Compose 前端开发、全应用交互体验与 UX 视觉设计、日常真实需求规划 |
| **[@afaem-1](https://github.com/afaem-1)**（共创好友） | **架构设计 · 后端开发** | 特别鸣谢在 **`v1.8` 版本核心架构重构** 及后端开发中的关键贡献，为后续多账号、端到端加密、大类预算与增量更新演进奠定了坚实基础 |

> 说明：本项目 `v1.8.0` 之前属于纯粹的 **Wish Coding** 阶段——本人不懂后端，早期原型纯靠向 AI「许愿」搭建，代码中夹杂了不少难以彻底剥离的个人隐私信息，因此**不上传 `v1.8.0` 之前的早期版本**；公开历史从好友 `@afaem-1` 深度参与核心架构重构与后端深化的 **`v1.8.0`** 起步，随后由两人持续协作打磨至今（详见 [CHANGELOG.md](./CHANGELOG.md)）。

---

## 快速开始

### 1. 部署后端服务（二选一）

> [!WARNING]
> **部署与数据安全前置提醒**：在使用自建服务器并上传您的个人财务流水、短信等私人数据前，**请务必清楚您正在做什么并充分知晓公网数据泄露风险**！
> 请至少先基础了解**数据加密（AES-256-GCM / HTTPS）、防火墙与端口安全、密钥管理以及服务器通讯原理**等相关基础知识；若对 Linux / Docker / 网络配置不熟悉，**强烈建议先向 AI 或专业人员咨询安全部署方案并彻底理解每一步后再动手部署**。因错误配置、盲目暴露端口、弱口令或任何不当操作造成的数据泄露、服务器被入侵或财产损失，**本人不负任何责任**。

#### 方式 A：Ubuntu 云服务器 `systemd` 一键部署（推荐，常驻内存 ~70 MB）

```bash
cd server
sudo bash deploy_ubuntu.sh
```

脚本会自动创建非 root 系统用户 `autoledger`、随机生成强 `API_TOKEN` 与 `TRANSPORT_SECRET`（写入 `server/.env`）、配置 `ProtectSystem=strict` 安全加固版 `systemd` 守护进程并启动 `8765` 端口。

> 首次初始化默认管理员账号为 `admin`，初始密码可通过 `.env` 的 `DEFAULT_ADMIN_PASSWORD` 指定（默认 `changeme123456`），**首次登录后请立即修改密码**。

#### 方式 B：Docker Compose 本地 / NAS 部署

```bash
cd server
cp .env.cloud.example .env
# 编辑 .env 填入高强度 API_TOKEN 与 TRANSPORT_SECRET
docker compose -f docker-compose.cloud.yml up -d --build
```

### 2. 编译 Android 客户端

要求：JDK 17、Android SDK 36（`compileSdk 36` / `targetSdk 36` / `minSdk 29` Android 10+）。Release 构建默认启用 R8 代码压缩与资源瘦身（规则位于 `android/app/proguard-rules.pro`）。

```bash
# 如需自定义 Release 正式签名，请先准备签名文件与密码配置（均已被 .gitignore 忽略）：
cp android/keystore.properties.example android/keystore.properties
# 将你的 release.keystore 放到 android/app/release.keystore 并填写 android/keystore.properties
# （若不配置，Release 构建将自动回退至 Debug 签名）

cd android
./gradlew testReleaseUnitTest assembleRelease lintVitalRelease
```

编译产物位于 `android/app/build/outputs/apk/release/app-release.apk`（R8 瘦身后约 `18.4 MB`）。

### 3. 运行单元测试

```bash
# 后端单元测试（38 项核心用例覆盖去重、PQ 混合加密、ALDB1 全库落盘加密、防抖/快照、限流、多账号会话、课表、导入撤回、增量补丁等）
cd server
.venv/bin/python -m unittest discover -s tests -v

# Android 本地单元测试（覆盖解析器、快递取件码、Keystore 凭据加密、课表与小组件准点刷新、AES-GCM / PQ 等）
cd android
./gradlew testReleaseUnitTest
```

---

## 版本发布策略（GitHub Releases）

本仓库严格禁止将二进制 APK 打包提交到 Git 历史中。主要架构里程碑演进记录见 [CHANGELOG.md](./CHANGELOG.md)，最新脱敏版本安装包见 **GitHub Releases**。

---

## 软件著作权与法律声明（All Rights Reserved）

**尽管本仓库代码在 GitHub 上公开可见，但作者依法对本项目享有完整的软件著作权及全部相关权利，并未放弃任何权利，亦未按 MIT / GPL 等自由开源协议授权对外分发。**

- **仅限用途**：仅用于作者个人自用记录，以及与朋友之间的交流分享与协作共创；
- **严禁行为**：未经作者明确书面许可，严禁任何形式的二次分发、搬运转载、重新打包发布、换壳上架或商业盈利使用；
- **法律依据与追责**：详见 [LICENSE](./LICENSE) 与 [DISCLAIMER.md](./DISCLAIMER.md)。
