# 三层最小更新体系：0KB 热配置 + ALDP1 二进制增量 OTA

为了避免每次微小规则调整或界面优化都重新下载全量安装包，AutoLedger 结合 **R8 代码/资源瘦身（v2.2.9 起整包由 37.5 MB 减半至 18.4 MB）** 与**「能热更就不发包，必须发包则走增量差分」**的最小更新原则。

---

## 三层更新策略对比

| 层级 | 适用场景 | 手机端流量 | 是否需重装 APK | 发布脚本 |
| --- | --- | --- | --- | --- |
| **Tier 1 · 0KB 热更新** | 后端计算逻辑升级、分类规则调整、运营商/白条/充值档位预设（`ui_config`） | **< 2 KB** | 否（打开即生效） | `server/push_hot_update.sh` |
| **Tier 2 · ALDP1 增量补丁** | Android Kotlin/Compose 界面或业务逻辑改动（不更换大型离线 ML Kit 模型） | **~2.4 MB**（节省 **~87%**） | 是（本地合成同签名 APK 后直接覆盖） | `server/upgrade_cloud.sh` |
| **Tier 3 · 全量 APK 兜底** | 跨大版本升级、首次安装或底层依赖大重构 | **~18.4 MB**（R8 单 DEX） | 是（自动降级兜底） | `server/upgrade_cloud.sh` |

---

## ALDP1 移位无关二进制差分原理

开启 R8 压缩（`android/app/proguard-rules.pro`）后，Android 端 DEX 由 3 个共 `25.3 MB` 精简为单个 `classes.dex`（`5.6 MB`），而离线中文 OCR 引擎与模型（`libmlkit_google_ocr_pipeline.so` + `assets/mlkit-google-ocr-models/`）仍占据 APK 约 70% 的体积。每次迭代重新打包时，小型单 DEX 与资源索引发生变化，ZIP 偏移量整体发生位移。

- **服务端生成器（[apk_delta.py](../server/apk_delta.py)）**：纯 Python 标准库实现，基于滚动指纹锚点（Shift-Invariant Anchors）与贪心扩展匹配，将新 APK 拆解为少量 `COPY(old_offset, length)` 与 `INSERT(zlib_compressed_bytes)` 指令，生成紧凑的 `ALDP1` 补丁文件，并在上传前自动执行一次 `apply` 逐字节校验 SHA-256。
- **客户端合成器（[ApkDeltaPatcher.kt](../android/app/src/main/java/com/autoledger/data/ApkDeltaPatcher.kt)）**：
  1. 检查更新时，客户端携带本机已安装 `applicationInfo.sourceDir` 的 `base_sha256`；
  2. 若云端 `latest.json` 中存在匹配该 `base_sha256` 的 `.patch`，仅下载几 MB 的增量补丁；
  3. 读取本机已安装基础 APK + 补丁流式还原出完整新版 APK；
  4. **逐字节比对还原后 APK 的 SHA-256** 与云端目标签名一致后，唤起系统安装器（或可选 Root 静默覆盖）；若任何一步校验异常，自动无缝回退至 Tier 3 全量下载。
- **下载鉴权（`dl_ticket`）**：在 `REQUIRE_ENCRYPTED_TRANSPORT=true` 严格加密模式下，更新元数据通过 AES-256-GCM 网关签发 15 分钟短效 HMAC 下载票据，使大文件流式下载既无需经过 JSON Base64 膨胀，又能防止未授权外链盗刷。

---

## 本地发布配置（零 IP 硬编码）

将 `server/.deploy.local.example` 复制为 `server/.deploy.local`（已被 `.gitignore` 忽略）并填入你自己的 SSH 目标：

```bash
cp server/.deploy.local.example server/.deploy.local
# 编辑写入 CLOUD_REMOTE="root@你的服务器IP"
```

之后即可直接运行：

```bash
# 仅热更新后端逻辑与规则配置（0KB 客户端下载）
bash server/push_hot_update.sh

# 发布新版 Android 客户端（自动为 dist/ 下最近 2 个旧版 APK 生成并自检增量 .patch）
bash server/upgrade_cloud.sh dist/AutoLedger-v2.2.9.apk 43 2.2.9 "本次更新说明"
```
