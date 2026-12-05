package com.autoledger.data

import android.content.Context
import android.os.Build

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("auto_ledger_prefs", Context.MODE_PRIVATE)

    init {
        if (!sp.contains(KEY_INITIALIZED)) {
            sp.edit()
                .putBoolean(KEY_INITIALIZED, true)
                .putString(KEY_DEVICE_NAME, Build.MODEL.take(24).ifBlank { "Android" })
                .putBoolean(KEY_WATCH_WECHAT, true)
                .putBoolean(KEY_WATCH_ALIPAY, true)
                .putBoolean(KEY_WATCH_BANK_SMS, true)
                .putBoolean(KEY_WATCH_PICKUP_SMS, true)
                .putBoolean(KEY_WATCH_NOTIFICATION, true)
                .putBoolean(KEY_ENABLE_OCR_FALLBACK, true)
                .apply()
        }
    }

    fun applyPrimaryPhonePreset() {
        sp.edit()
            .putBoolean(KEY_INITIALIZED, true)
            .putString(KEY_DEVICE_NAME, "主力机")
            .putBoolean(KEY_WATCH_WECHAT, true)
            .putBoolean(KEY_WATCH_ALIPAY, false)
            .putBoolean(KEY_WATCH_BANK_SMS, true)
            .putBoolean(KEY_WATCH_NOTIFICATION, true)
            .putBoolean(KEY_ENABLE_OCR_FALLBACK, true)
            .putBoolean(KEY_ROOT_KEEP_ALIVE, false)
            .putBoolean(KEY_ENABLE_HYPER_FOCUS, false)
            .apply()
    }

    fun applySecondaryPhonePreset() {
        sp.edit()
            .putBoolean(KEY_INITIALIZED, true)
            .putString(KEY_DEVICE_NAME, "副机")
            .putBoolean(KEY_WATCH_WECHAT, false)
            .putBoolean(KEY_WATCH_ALIPAY, true)
            .putBoolean(KEY_WATCH_BANK_SMS, false)
            .putBoolean(KEY_WATCH_NOTIFICATION, true)
            .putBoolean(KEY_ENABLE_OCR_FALLBACK, true)
            .putBoolean(KEY_ROOT_KEEP_ALIVE, true)
            .putBoolean(KEY_ENABLE_HYPER_FOCUS, true)
            .apply()
    }

    var deviceName: String
        get() = sp.getString(KEY_DEVICE_NAME, Build.MODEL.take(24)) ?: "Android"
        set(value) = sp.edit().putString(KEY_DEVICE_NAME, value.trim().ifEmpty { "Android" }).apply()

    var watchWechat: Boolean
        get() = sp.getBoolean(KEY_WATCH_WECHAT, true)
        set(value) = sp.edit().putBoolean(KEY_WATCH_WECHAT, value).apply()

    var watchAlipay: Boolean
        get() = sp.getBoolean(KEY_WATCH_ALIPAY, false)
        set(value) = sp.edit().putBoolean(KEY_WATCH_ALIPAY, value).apply()

    var watchBankSms: Boolean
        get() = sp.getBoolean(KEY_WATCH_BANK_SMS, true)
        set(value) = sp.edit().putBoolean(KEY_WATCH_BANK_SMS, value).apply()

    /** 自动识别并记住短信中的快递取件码（默认开启，一打开首页即可看到） */
    var watchPickupSms: Boolean
        get() = sp.getBoolean(KEY_WATCH_PICKUP_SMS, true)
        set(value) = sp.edit().putBoolean(KEY_WATCH_PICKUP_SMS, value).apply()

    /** 未取快递常驻澎湃超级岛 / 状态栏实时胶囊（全部标记已取后自动消除） */
    var pickupLiveCapsuleEnabled: Boolean
        get() = sp.getBoolean(KEY_PICKUP_LIVE_CAPSULE, true)
        set(value) = sp.edit().putBoolean(KEY_PICKUP_LIVE_CAPSULE, value).apply()

    var watchNotificationFallback: Boolean
        get() = sp.getBoolean(KEY_WATCH_NOTIFICATION, true)
        set(value) = sp.edit().putBoolean(KEY_WATCH_NOTIFICATION, value).apply()

    var enableOcrFallback: Boolean
        get() = sp.getBoolean(KEY_ENABLE_OCR_FALLBACK, true)
        set(value) = sp.edit().putBoolean(KEY_ENABLE_OCR_FALLBACK, value).apply()

    var rootKeepAlive: Boolean
        get() = sp.getBoolean(KEY_ROOT_KEEP_ALIVE, false)
        set(value) = sp.edit().putBoolean(KEY_ROOT_KEEP_ALIVE, value).apply()

    /** 澎湃 OS 焦点通知与超级岛上岛开关：支持的系统设备升级覆盖后自动默认开启 */
    var enableHyperFocus: Boolean
        get() {
            val defaultOn = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) ||
                Build.BRAND.equals("Redmi", ignoreCase = true) ||
                Build.BRAND.equals("Xiaomi", ignoreCase = true)
            return sp.getBoolean(KEY_ENABLE_HYPER_FOCUS, defaultOn)
        }
        set(value) = sp.edit().putBoolean(KEY_ENABLE_HYPER_FOCUS, value).apply()

    var serverUrl: String
        get() = sp.getString(KEY_SERVER_URL, "") ?: ""
        set(value) = sp.edit().putString(KEY_SERVER_URL, value.trim().trimEnd('/')).apply()

    /** 备用地址（可填写局域网 mDNS 固定域名，如 http://your-host.local:8765） */
    var fallbackServerUrl: String
        get() = sp.getString(KEY_FALLBACK_SERVER_URL, "") ?: ""
        set(value) = sp.edit().putString(KEY_FALLBACK_SERVER_URL, value.trim().trimEnd('/')).apply()

    /** 当旧 IP 失联时，自动尝试备用地址或扫描同 Wi-Fi 局域网发现电脑的新 IP */
    var autoDiscoverLan: Boolean
        get() = sp.getBoolean(KEY_AUTO_DISCOVER_LAN, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_DISCOVER_LAN, value).apply()

    private fun getSensitiveString(key: String, default: String = ""): String {
        val raw = sp.getString(key, null) ?: return default
        if (raw.isEmpty()) return ""
        val (plain, needsMigration) = SecurePrefsCrypto.decrypt(raw)
        if (needsMigration && plain.isNotEmpty()) {
            sp.edit().putString(key, SecurePrefsCrypto.encrypt(plain)).apply()
        }
        return plain
    }

    private fun putSensitiveString(key: String, value: String) {
        val clean = value.trim()
        if (clean.isEmpty()) {
            sp.edit().putString(key, "").apply()
        } else {
            sp.edit().putString(key, SecurePrefsCrypto.encrypt(clean)).apply()
        }
    }

    var apiToken: String
        get() = getSensitiveString(KEY_API_TOKEN, "")
        set(value) = putSensitiveString(KEY_API_TOKEN, value)

    /** 是否开启 AES-256-GCM 账单通道全链路加密（公网 IP 直连免备案加密核心） */
    var transportEncryptionEnabled: Boolean
        get() = sp.getBoolean(KEY_TRANSPORT_ENC_ENABLED, false)
        set(value) = sp.edit().putBoolean(KEY_TRANSPORT_ENC_ENABLED, value).apply()

    /** 与云服务器 .env 中一致的 TRANSPORT_SECRET（用于派生 AES-256-GCM 传输密钥） */
    var transportSecret: String
        get() = getSensitiveString(KEY_TRANSPORT_SECRET, "")
        set(value) = putSensitiveString(KEY_TRANSPORT_SECRET, value)

    /** 是否在首页顶部自动弹出新版本更新通知条（关闭后仍可在设置里手动检查更新） */
    var notifyAppUpdate: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_APP_UPDATE, true)
        set(value) = sp.edit().putBoolean(KEY_NOTIFY_APP_UPDATE, value).apply()

    /** 本机作为加密短信验证码发件机（拦截验证码短信后本地 ChaCha20-Poly1305 加密上传） */
    var otpSenderEnabled: Boolean
        get() = sp.getBoolean(KEY_OTP_SENDER_ENABLED, false)
        set(value) = sp.edit().putBoolean(KEY_OTP_SENDER_ENABLED, value).apply()

    /** 是否转发收件箱全部普通短信（关闭时仅转发命中验证码关键词的短信） */
    var otpForwardAllSms: Boolean
        get() = sp.getBoolean(KEY_OTP_FORWARD_ALL_SMS, false)
        set(value) = sp.edit().putBoolean(KEY_OTP_FORWARD_ALL_SMS, value).apply()

    /** 本机在顶部提示有新的加密验证码到达（需手动点拉取并在本地解密） */
    var otpReceiverNotifyEnabled: Boolean
        get() = sp.getBoolean(KEY_OTP_RECEIVER_NOTIFY, true)
        set(value) = sp.edit().putBoolean(KEY_OTP_RECEIVER_NOTIFY, value).apply()

    /** 手动拉取解密后是否立即通知云端粉碎该条密文（阅后即焚，默认开启） */
    var otpBurnAfterRead: Boolean
        get() = sp.getBoolean(KEY_OTP_BURN_AFTER_READ, true)
        set(value) = sp.edit().putBoolean(KEY_OTP_BURN_AFTER_READ, value).apply()

    /** 可选额外本地加盐口令（留空则自动复用 TRANSPORT_SECRET 经 PBKDF2-SHA512 派生独立密钥；填写后绝不上传服务器，防云端 root 窥探） */
    var otpExtraPassphrase: String
        get() = getSensitiveString(KEY_OTP_EXTRA_PASSPHRASE, "")
        set(value) = putSensitiveString(KEY_OTP_EXTRA_PASSPHRASE, value)

    /** 已弹过通知或已处理的最新验证码 ID，防止重复弹系统通知 */
    var lastHandledOtpId: String
        get() = sp.getString(KEY_LAST_HANDLED_OTP_ID, "") ?: ""
        set(value) = sp.edit().putString(KEY_LAST_HANDLED_OTP_ID, value.trim()).apply()

    fun otpBaseSecret(): String = transportSecret.ifBlank { apiToken }

    /** 多账号独立会话令牌（`alu_...`），优先于旧版全局 API_TOKEN 使用 */
    var authToken: String
        get() = getSensitiveString(KEY_AUTH_TOKEN, "")
        set(value) = putSensitiveString(KEY_AUTH_TOKEN, value)

    var currentUserId: Long
        get() = sp.getLong(KEY_CURRENT_USER_ID, 1L)
        set(value) = sp.edit().putLong(KEY_CURRENT_USER_ID, value).apply()

    var currentUsername: String
        get() = sp.getString(KEY_CURRENT_USERNAME, "admin") ?: "admin"
        set(value) = sp.edit().putString(KEY_CURRENT_USERNAME, value.trim().ifBlank { "admin" }).apply()

    var currentDisplayName: String
        get() = sp.getString(KEY_CURRENT_DISPLAY_NAME, "admin") ?: "admin"
        set(value) = sp.edit().putString(KEY_CURRENT_DISPLAY_NAME, value.trim().ifBlank { "admin" }).apply()

    var isAdminUser: Boolean
        get() = sp.getBoolean(KEY_IS_ADMIN_USER, true)
        set(value) = sp.edit().putBoolean(KEY_IS_ADMIN_USER, value).apply()

    fun activeBearerToken(): String = authToken.ifBlank { apiToken }

    fun saveLoggedInUser(
        token: String,
        userId: Long,
        username: String,
        displayName: String,
        isAdmin: Boolean
    ) {
        val cleanTok = token.trim()
        val storedTok = if (cleanTok.isEmpty()) "" else SecurePrefsCrypto.encrypt(cleanTok)
        sp.edit()
            .putString(KEY_AUTH_TOKEN, storedTok)
            .putLong(KEY_CURRENT_USER_ID, userId)
            .putString(KEY_CURRENT_USERNAME, username.trim().ifBlank { "admin" })
            .putString(KEY_CURRENT_DISPLAY_NAME, displayName.trim().ifBlank { username.trim().ifBlank { "admin" } })
            .putBoolean(KEY_IS_ADMIN_USER, isAdmin)
            .apply()
    }

    fun updateCurrentUserMeta(userId: Long, username: String, displayName: String, isAdmin: Boolean) {
        sp.edit()
            .putLong(KEY_CURRENT_USER_ID, userId)
            .putString(KEY_CURRENT_USERNAME, username.trim().ifBlank { "admin" })
            .putString(KEY_CURRENT_DISPLAY_NAME, displayName.trim().ifBlank { username.trim().ifBlank { "admin" } })
            .putBoolean(KEY_IS_ADMIN_USER, isAdmin)
            .apply()
    }

    fun clearSessionToken() {
        sp.edit().putString(KEY_AUTH_TOKEN, "").apply()
    }

    var llmEnabled: Boolean
        get() = sp.getBoolean(KEY_LLM_ENABLED, false)
        set(value) = sp.edit().putBoolean(KEY_LLM_ENABLED, value).apply()

    var llmBaseUrl: String
        get() = sp.getString(KEY_LLM_BASE_URL, "https://api.deepseek.com/v1") ?: ""
        set(value) = sp.edit().putString(KEY_LLM_BASE_URL, value.trim().trimEnd('/')).apply()

    var llmApiKey: String
        get() = getSensitiveString(KEY_LLM_API_KEY, "")
        set(value) = putSensitiveString(KEY_LLM_API_KEY, value)

    var llmModel: String
        get() = sp.getString(KEY_LLM_MODEL, "deepseek-flash") ?: "deepseek-flash"
        set(value) = sp.edit().putString(KEY_LLM_MODEL, value.trim().ifBlank { "deepseek-flash" }).apply()

    /** DeepSeek Flash 多模态视觉识图模型（默认 deepseek-flash） */
    var llmVisionModel: String
        get() = sp.getString(KEY_LLM_VISION_MODEL, "deepseek-flash") ?: "deepseek-flash"
        set(value) = sp.edit().putString(KEY_LLM_VISION_MODEL, value.trim().ifBlank { "deepseek-flash" }).apply()

    /** 外观深浅色模式：system (跟随系统) | light (浅色) | dark (深色) */
    var themeMode: String
        get() = sp.getString(KEY_THEME_MODE, "system") ?: "system"
        set(value) = sp.edit().putString(KEY_THEME_MODE, value).apply()

    /** 主题强调色：blue | green | purple | orange | rose */
    var accentTheme: String
        get() = sp.getString(KEY_ACCENT_THEME, "blue") ?: "blue"
        set(value) = sp.edit().putString(KEY_ACCENT_THEME, value).apply()

    /** 一键隐私模式：开启后全应用所有金额统一脱敏为 ¥**** */
    var hideAmounts: Boolean
        get() = sp.getBoolean(KEY_HIDE_AMOUNTS, false)
        set(value) = sp.edit().putBoolean(KEY_HIDE_AMOUNTS, value).apply()

    /** 服务器热更新规则 JSON 缓存（免发 APK 即可实时微调拦截词与锚点） */
    var hotRulesJson: String
        get() = sp.getString(KEY_HOT_RULES_JSON, "") ?: ""
        set(value) = sp.edit().putString(KEY_HOT_RULES_JSON, value).apply()

    var hotRulesVersion: Int
        get() = sp.getInt(KEY_HOT_RULES_VERSION, 0)
        set(value) = sp.edit().putInt(KEY_HOT_RULES_VERSION, value).apply()

    var lastPendingRemindDate: String
        get() = sp.getString(KEY_LAST_PENDING_REMIND_DATE, "") ?: ""
        set(value) = sp.edit().putString(KEY_LAST_PENDING_REMIND_DATE, value).apply()

    fun getLastReminderDate(key: String): String =
        sp.getString("reminded_$key", "") ?: ""

    fun markRemindedToday(key: String, dateStr: String) {
        sp.edit().putString("reminded_$key", dateStr).apply()
    }

    fun getLastSubRemindDate(subId: Long): String =
        sp.getString("sub_reminded_$subId", "") ?: ""

    fun markSubRemindedToday(subId: Long, dateStr: String) {
        sp.edit().putString("sub_reminded_$subId", dateStr).apply()
    }

    companion object {
        private const val KEY_INITIALIZED = "initialized"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_WATCH_WECHAT = "watch_wechat"
        private const val KEY_WATCH_ALIPAY = "watch_alipay"
        private const val KEY_WATCH_BANK_SMS = "watch_bank_sms"
        private const val KEY_WATCH_PICKUP_SMS = "watch_pickup_sms"
        private const val KEY_PICKUP_LIVE_CAPSULE = "pickup_live_capsule"
        private const val KEY_WATCH_NOTIFICATION = "watch_notification"
        private const val KEY_ENABLE_OCR_FALLBACK = "enable_ocr_fallback"
        private const val KEY_ROOT_KEEP_ALIVE = "root_keep_alive"
        private const val KEY_ENABLE_HYPER_FOCUS = "enable_hyper_focus"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_FALLBACK_SERVER_URL = "fallback_server_url"
        private const val KEY_AUTO_DISCOVER_LAN = "auto_discover_lan"
        private const val KEY_API_TOKEN = "api_token"
        private const val KEY_TRANSPORT_ENC_ENABLED = "transport_enc_enabled"
        private const val KEY_TRANSPORT_SECRET = "transport_secret"
        private const val KEY_NOTIFY_APP_UPDATE = "notify_app_update"
        private const val KEY_OTP_SENDER_ENABLED = "otp_sender_enabled"
        private const val KEY_OTP_FORWARD_ALL_SMS = "otp_forward_all_sms"
        private const val KEY_OTP_RECEIVER_NOTIFY = "otp_receiver_notify"
        private const val KEY_OTP_BURN_AFTER_READ = "otp_burn_after_read"
        private const val KEY_OTP_EXTRA_PASSPHRASE = "otp_extra_passphrase"
        private const val KEY_LAST_HANDLED_OTP_ID = "last_handled_otp_id"
        private const val KEY_AUTH_TOKEN = "auth_token"
        private const val KEY_CURRENT_USER_ID = "current_user_id"
        private const val KEY_CURRENT_USERNAME = "current_username"
        private const val KEY_CURRENT_DISPLAY_NAME = "current_display_name"
        private const val KEY_IS_ADMIN_USER = "is_admin_user"
        private const val KEY_LLM_ENABLED = "llm_enabled"
        private const val KEY_LLM_BASE_URL = "llm_base_url"
        private const val KEY_LLM_API_KEY = "llm_api_key"
        private const val KEY_LLM_MODEL = "llm_model"
        private const val KEY_LLM_VISION_MODEL = "llm_vision_model"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_ACCENT_THEME = "accent_theme"
        private const val KEY_HIDE_AMOUNTS = "hide_amounts"
        private const val KEY_LAST_PENDING_REMIND_DATE = "last_pending_remind_date"
        private const val KEY_HOT_RULES_JSON = "hot_rules_json"
        private const val KEY_HOT_RULES_VERSION = "hot_rules_version"
    }
}
