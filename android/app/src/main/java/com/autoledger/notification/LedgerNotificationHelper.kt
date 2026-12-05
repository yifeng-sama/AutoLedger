package com.autoledger.notification

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.autoledger.MainActivity
import com.autoledger.QuickPurposeActivity
import com.autoledger.R
import com.autoledger.data.CreditBillItem
import com.autoledger.data.FriendLoanItem
import com.autoledger.data.LocalTransaction
import com.autoledger.data.PhonePlanItem
import com.autoledger.data.PickupCodeItem
import com.autoledger.data.Prefs
import com.autoledger.data.StudyMemoItem
import com.autoledger.parser.BankSmsParser
import com.autoledger.service.PickupLiveService

object LedgerNotificationHelper {

    const val CHANNEL_ID_CAPTURE = "auto_ledger_capture_v2"
    const val CHANNEL_ID_SUB_REMIND = "auto_ledger_sub_remind_v1"
    const val CHANNEL_ID_OTP = "auto_ledger_otp_v1"
    const val CHANNEL_ID_PICKUP_LIVE = "auto_ledger_pickup_live_v2"
    const val PICKUP_LIVE_NOTIF_ID = 95_001
    const val PENDING_REMIND_NOTIF_ID = 94_001
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    private const val SAMSUNG_NOWBAR_GATE_KEY = "enable_notification_nowbar_test"

    enum class NowBarGateState {
        ENABLED,
        DISABLED,
        DEVELOPER_OPTIONS_OFF,
        NOT_APPLICABLE
    }
    const val KEY_TEXT_REPLY = "key_purpose_reply"
    const val ACTION_CONFIRM_TX = "cn.personal.autoledger.ACTION_CONFIRM_TX"
    const val ACTION_CONFIRM_ALL_PENDING = "cn.personal.autoledger.ACTION_CONFIRM_ALL_PENDING"
    const val ACTION_REPLY_PURPOSE = "cn.personal.autoledger.ACTION_REPLY_PURPOSE"
    const val ACTION_UNDO_TX = "cn.personal.autoledger.ACTION_UNDO_TX"
    const val ACTION_SUB_PLAN_RENEW = "cn.personal.autoledger.ACTION_SUB_PLAN_RENEW"
    const val ACTION_SUB_SKIP_RENEW = "cn.personal.autoledger.ACTION_SUB_SKIP_RENEW"
    const val ACTION_SUB_TO_MANUAL_SKIP = "cn.personal.autoledger.ACTION_SUB_TO_MANUAL_SKIP"
    const val ACTION_OTP_PULL = "cn.personal.autoledger.ACTION_OTP_PULL"
    const val ACTION_OTP_COPY = "cn.personal.autoledger.ACTION_OTP_COPY"
    const val ACTION_OTP_DISMISS = "cn.personal.autoledger.ACTION_OTP_DISMISS"
    const val ACTION_PICKUP_MARK_PICKED = "cn.personal.autoledger.ACTION_PICKUP_MARK_PICKED"
    const val EXTRA_CLIENT_EVENT_ID = "extra_client_event_id"
    const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    const val EXTRA_OPEN_TAB = "extra_open_tab"
    const val EXTRA_OPEN_CALENDAR_SUBTAB = "extra_open_calendar_subtab"
    const val EXTRA_OPEN_OTP_VAULT = "extra_open_otp_vault"
    const val EXTRA_SUB_ID = "extra_sub_id"
    const val EXTRA_SUB_NAME = "extra_sub_name"
    const val EXTRA_OTP_ID = "extra_otp_id"
    const val EXTRA_OTP_SOURCE = "extra_otp_source"
    const val EXTRA_OTP_CODE = "extra_otp_code"
    const val EXTRA_PICKUP_SERVER_ID = "extra_pickup_server_id"
    const val EXTRA_PICKUP_LOCAL_ID = "extra_pickup_local_id"
    const val EXTRA_PICKUP_CODE = "extra_pickup_code"

    @Volatile
    private var lastPickupLiveSignature: String = ""

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID_CAPTURE,
                "支付捕获与记账通知",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "捕获到微信、支付宝或工行/招行消费后弹出横幅/焦点通知，可一键确认无误上传、修改花销目的或误记撤销"
                enableVibration(true)
                setBypassDnd(true)
            }
            nm.createNotificationChannel(channel)
            val subChannel = NotificationChannel(
                CHANNEL_ID_SUB_REMIND,
                "会员到期续费提醒",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "会员到期前 5 天提醒你是否关闭自动续费"
                enableVibration(true)
            }
            nm.createNotificationChannel(subChannel)
            val otpChannel = NotificationChannel(
                CHANNEL_ID_OTP,
                "加密验证码到达通知",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "发件手机收到加密验证码并上传云端后立即弹出横幅，可一键选择拉取解码复制或关闭通知"
                enableVibration(true)
                setBypassDnd(true)
            }
            nm.createNotificationChannel(otpChannel)
            val pickupLiveChannel = NotificationChannel(
                CHANNEL_ID_PICKUP_LIVE,
                "待取快递常驻胶囊 / 超级岛",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "有未取快递时常驻状态栏左上角实时胶囊与澎湃超级岛，全部标记已取后自动消失"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(pickupLiveChannel)
        }
    }

    fun cancelPickupLiveNotification(context: Context) {
        lastPickupLiveSignature = ""
        PickupLiveService.stop(context)
        NotificationManagerCompat.from(context).cancel(PICKUP_LIVE_NOTIF_ID)
    }

    fun isPickupLiveCurrentlyPosted(context: Context): Boolean {
        return try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.activeNotifications.any { it.id == PICKUP_LIVE_NOTIF_ID }
        } catch (_: Exception) {
            false
        }
    }

    /** Android 16+ 检查系统是否允许本应用发送 Promoted Ongoing / Live Updates 实时状态栏胶囊 */
    fun canPostPromotedNotifications(context: Context): Boolean? {
        if (Build.VERSION.SDK_INT < 36) return null
        return try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.canPostPromotedNotifications()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 检测系统 Now Bar / 第三方实时胶囊隐藏门控开关：Settings.Secure["enable_notification_nowbar_test"]。
     * 该开关在部分 Android 16 稳定版默认关闭（即使应用已开启全部实时通知权限，关闭时左上角胶囊与 Now Bar 仍不显示）。
     */
    fun getNowBarGateState(context: Context): NowBarGateState {
        if (Build.VERSION.SDK_INT < 36) return NowBarGateState.NOT_APPLICABLE
        return try {
            val resolver = context.contentResolver
            val value = Settings.Secure.getInt(resolver, SAMSUNG_NOWBAR_GATE_KEY, -1)
            if (value < 0) return NowBarGateState.NOT_APPLICABLE
            if (value > 0) return NowBarGateState.ENABLED
            val devEnabled = Settings.Global.getInt(
                resolver,
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                0
            )
            if (devEnabled == 0) NowBarGateState.DEVELOPER_OPTIONS_OFF else NowBarGateState.DISABLED
        } catch (_: Exception) {
            NowBarGateState.NOT_APPLICABLE
        }
    }

    /** 一键跳转到系统开发者选项（或关于手机页以解锁开发者选项） */
    fun openNowBarGateSettings(context: Context) {
        val state = getNowBarGateState(context)
        val primaryAction = when (state) {
            NowBarGateState.DEVELOPER_OPTIONS_OFF -> Settings.ACTION_DEVICE_INFO_SETTINGS
            else -> Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
        }
        try {
            context.startActivity(Intent(primaryAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
        }
        try {
            context.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    /** 一键跳转到系统实时通知 / Live Updates 授权页（旧系统自动回落至应用通知设置页） */
    fun openPromotedNotificationSettings(context: Context) {
        val pkg = context.packageName
        if (Build.VERSION.SDK_INT >= 36) {
            val promoIntent = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                if (promoIntent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(promoIntent)
                    return
                }
            } catch (_: Exception) {
            }
        }
        val fallback = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(fallback)
        } catch (_: Exception) {
        }
    }

    fun isDeviceKeyguardLocked(context: Context): Boolean {
        return try {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.isKeyguardLocked == true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 计算胶囊显示等效字宽（中文/全角计 2，ASCII 计 1）。
     */
    internal fun displayGlyphWidth(text: String): Int {
        var w = 0
        for (ch in text) {
            w += if (ch.code > 0x7F) 2 else 1
        }
        return w
    }

    /**
     * 锁屏底部胶囊第二行：精炼为最多 4 个清晰汉字（如「多多驿站」「菜鸟驿站」「南院店」「2件待取」），
     * 无需滚动即可完整展示，绝不出现截断乱字。
     */
    internal fun lockScreenFourCharLabel(station: String, carrier: String, unpickedCount: Int): String {
        if (unpickedCount > 1) {
            return if (unpickedCount <= 9) "${unpickedCount}件待取" else "多件待取"
        }
        val st = station.trim()
        val cr = carrier.trim()
        val combined = "$st $cr"
        val exactFourKeywords = listOf(
            "多多驿站", "菜鸟驿站", "兔喜生活", "妈妈驿站",
            "丰巢快递", "丰巢货柜", "小兵驿站", "熊猫快收",
            "京东驿站", "顺丰驿站", "圆通驿站", "申通驿站",
            "中通驿站", "韵达驿站", "极兔驿站", "邮政驿站",
            "快递驿站"
        )
        for (kw in exactFourKeywords) {
            if (combined.contains(kw)) return kw
        }
        when {
            combined.contains("多多") -> return "多多驿站"
            combined.contains("菜鸟") -> return "菜鸟驿站"
            combined.contains("丰巢") -> return "丰巢货柜"
            combined.contains("京东") -> return "京东驿站"
            combined.contains("驿小哥") -> return "驿小哥店"
        }
        // 去掉冗长的学校/社区前缀，只留简洁末尾店名（<= 4字）
        val stripped = st
            .replace(Regex("^.*?(?:大学|学院|校区|小区|社区|花园|广场|大厦|科技园|工业园)"), "")
            .replace(Regex("[\\s·•\\-—()（）【】\\[\\]]+"), "")
            .trim()
        if (stripped.isNotEmpty() && stripped.length <= 4) {
            return stripped
        }
        val brands = listOf("顺丰", "京东", "圆通", "申通", "中通", "韵达", "极兔", "邮政", "德邦", "菜鸟")
        for (b in brands) {
            if (combined.contains(b)) return "${b}快递"
        }
        val cleanSt = st.replace(Regex("[\\s·•\\-—()（）【】\\[\\]]+"), "")
        if (cleanSt.isNotEmpty()) {
            return cleanSt.take(4)
        }
        return "待取快递"
    }

    /**
     * 解锁态顶部状态栏小胶囊：只保留取件码本身（不含驿站名或其他文字）；
     * - 宽度 <= 9 字时直接完整静态展示（无需滚动）；
     * - 超过 9 字时生成仅针对取件码的平滑往返（ping-pong）滑动帧，绝不混入中文截断。
     */
    internal fun buildCodeOnlyPingPongFrames(primaryCode: String, maxGlyphWidth: Int = 9): List<String> {
        val code = primaryCode.trim().replace(" ", "").ifBlank { "待取件" }
        if (displayGlyphWidth(code) <= maxGlyphWidth) {
            return listOf(code)
        }
        val forward = mutableListOf<String>()
        var start = 0
        while (start < code.length) {
            val sb = StringBuilder()
            var w = 0
            var idx = start
            while (idx < code.length) {
                val ch = code[idx]
                val cw = if (ch.code > 0x7F) 2 else 1
                if (w + cw > maxGlyphWidth) break
                sb.append(ch)
                w += cw
                idx++
            }
            val frame = sb.toString()
            if (frame.isNotEmpty() && forward.lastOrNull() != frame) {
                forward.add(frame)
            }
            if (idx >= code.length) break
            start++
        }
        if (forward.size <= 1) return forward.ifEmpty { listOf(code.take(maxGlyphWidth)) }
        // 往返平滑滑动：A -> B -> C -> B（无缝衔接回到 A）
        val cycle = ArrayList<String>(forward.size * 2 - 2)
        cycle.addAll(forward)
        for (i in (forward.size - 2) downTo 1) {
            cycle.add(forward[i])
        }
        return cycle
    }

    /**
     * 构建极简无进度条、无遮挡大图标的 Android 16 Promoted Ongoing（自动适配 API 36.0/36.1+）+ 小米澎湃双栈通知：
     * - 标题仅保留取件码（锁屏底部第一行完整不省略）；
     * - 锁屏态芯片为精炼 4 字标签（完整不滚动）；解锁态小胶囊仅保留取件码（超长时仅取件码平滑往返滑动）；
     * - 完整驿站名、快递公司与多件列表仅在点击展开大面板后展示。
     */
    @SuppressLint("NewApi")
    fun buildPickupLiveNotificationOrNull(
        context: Context,
        items: List<PickupCodeItem>,
        shouldSoundAlert: Boolean,
        enableHyperFloat: Boolean,
        activeIndex: Int = 0,
        chipTextOverride: String? = null,
        isLockedOverride: Boolean? = null
    ): Notification? {
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        val unpicked = items.filter { !it.isPicked }
        if (!prefs.pickupLiveCapsuleEnabled || unpicked.isEmpty()) return null
        if (!canPostNotifications(appCtx)) return null
        ensureChannels(appCtx)

        val count = unpicked.size
        val safeIdx = ((activeIndex % count) + count) % count
        val primary = unpicked[safeIdx]
        val cleanCode = primary.code.trim().ifBlank { "待取件" }
        val primaryStation = primary.station.ifBlank { primary.carrier }.ifBlank { "快递驿站" }
        val carrierSuffix = if (primary.carrier.isNotBlank() && !primaryStation.contains(primary.carrier)) {
            " · ${primary.carrier}"
        } else {
            ""
        }

        // 第一行仅保留取件码，确保锁屏底部胶囊与展开标题都不被省略号截断
        val title = cleanCode
        val shortBody = if (count == 1) {
            "$primaryStation$carrierSuffix"
        } else {
            "$primaryStation$carrierSuffix · 共 ${count} 件未取"
        }
        val expandedBody = if (count == 1) {
            "$primaryStation$carrierSuffix"
        } else {
            buildString {
                unpicked.take(5).forEachIndexed { idx, item ->
                    if (idx > 0) append("\n")
                    val loc = item.station.ifBlank { item.carrier }.ifBlank { "快递驿站" }
                    val marker = if (idx == safeIdx) "▸ " else ""
                    append("$marker${item.code} · $loc")
                }
                if (count > 5) {
                    append("\n还有 ${count - 5} 件未取，点开首页查看全部")
                }
            }
        }

        val isXiaomi = HyperFocusHelper.isXiaomiFamily()
        val locked = isLockedOverride ?: isDeviceKeyguardLocked(appCtx)
        val tickerText = cleanCode
        val chipText = chipTextOverride ?: when {
            isXiaomi -> cleanCode.replace(" ", "").take(12)
            locked -> lockScreenFourCharLabel(primary.station, primary.carrier, count)
            else -> buildCodeOnlyPingPongFrames(cleanCode).first()
        }

        val openIntent = Intent(appCtx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, 0)
        }
        val openPi = PendingIntent.getActivity(
            appCtx,
            PICKUP_LIVE_NOTIF_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val markPickedIntent = Intent(appCtx, NotificationActionReceiver::class.java).apply {
            action = ACTION_PICKUP_MARK_PICKED
            putExtra(EXTRA_PICKUP_SERVER_ID, primary.id)
            putExtra(EXTRA_PICKUP_LOCAL_ID, primary.localId ?: -1L)
            putExtra(EXTRA_PICKUP_CODE, primary.code)
        }
        val markPickedPi = PendingIntent.getBroadcast(
            appCtx,
            PICKUP_LIVE_NOTIF_ID + 1,
            markPickedIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val accentColor = 0xFFEA580C.toInt()
        val targetChannel = if (isXiaomi) CHANNEL_ID_CAPTURE else CHANNEL_ID_PICKUP_LIVE
        val notifIcon = Icon.createWithResource(appCtx, R.drawable.ic_notification)

        val hyperExtras = Bundle()
        if (isXiaomi && prefs.enableHyperFocus) {
            HyperFocusHelper.attachPickupHyperFocusExtras(
                context = appCtx,
                primaryCode = primary.code,
                primaryStation = primaryStation,
                unpickedCount = count,
                title = title,
                body = expandedBody,
                enableFloat = enableHyperFloat,
                markPickedPi = markPickedPi,
                openHomePi = openPi,
                targetExtras = hyperExtras
            )
        }

        if (Build.VERSION.SDK_INT >= 36) {
            fun buildApi36(useColorized: Boolean, useBigText: Boolean): Notification {
                val extras = Bundle().apply {
                    putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
                    if (!hyperExtras.isEmpty) putAll(hyperExtras)
                }

                val markAction = Notification.Action.Builder(notifIcon, "标记已取", markPickedPi)
                    .setAuthenticationRequired(false)
                    .build()
                val openAction = Notification.Action.Builder(
                    notifIcon,
                    if (count > 1) "全部(${count}件)" else "打开首页",
                    openPi
                ).build()

                val builder = Notification.Builder(appCtx, targetChannel)
                    .setSmallIcon(notifIcon)
                    .setContentTitle(title)
                    .setContentText(shortBody)
                    .setTicker(tickerText)
                    .setCategory(Notification.CATEGORY_PROGRESS)
                    .setOngoing(true)
                    .setAutoCancel(false)
                    .setOnlyAlertOnce(!shouldSoundAlert)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setColor(accentColor)
                    .setColorized(useColorized)
                    .setShowWhen(false)
                    .setShortCriticalText(chipText)
                    .setContentIntent(openPi)
                    .addAction(markAction)
                    .addAction(openAction)
                    .addExtras(extras)

                if (useBigText) {
                    builder.setStyle(Notification.BigTextStyle().bigText(expandedBody))
                }

                // API 36.1+ 原生 setter 兼容调用
                runCatching {
                    builder.javaClass.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                        .invoke(builder, true)
                }
                return builder.build()
            }

            // 严禁再使用 ProgressStyle（无多余进度条），按 BigText -> 标准样式自动探测 API 36.1+ / 36.0 合规判据
            val candidates = sequenceOf(
                buildApi36(useColorized = false, useBigText = true),
                buildApi36(useColorized = true, useBigText = true),
                buildApi36(useColorized = false, useBigText = false),
                buildApi36(useColorized = true, useBigText = false)
            )
            return candidates.firstOrNull { it.hasPromotableCharacteristics() }
                ?: buildApi36(useColorized = false, useBigText = true)
        }

        // Android 15 及以下：清爽无进度条、无遮挡大图标的常驻卡片 + 澎湃超级岛扩展
        return NotificationCompat.Builder(appCtx, targetChannel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(shortBody)
            .setTicker(tickerText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
            .setPriority(if (isXiaomi) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(!shouldSoundAlert)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(accentColor)
            .setShowWhen(false)
            .setContentIntent(openPi)
            .addAction(0, "标记已取", markPickedPi)
            .addAction(0, if (count > 1) "全部($count)" else "打开首页", openPi)
            .apply { if (!hyperExtras.isEmpty) addExtras(hyperExtras) }
            .build()
    }

    /**
     * 同步刷新「待取快递」常驻超级岛（HyperOS）与状态栏左上角实时胶囊（Android 16 Live Updates / Now Bar）：
     * - 通过 specialUse 前台服务（PickupLiveService）挂载常驻通知，并在多件未取时自动亮屏轮播；
     * - 全部标记已取或关闭开关后立即停掉服务并清除通知。
     */
    fun syncPickupLiveNotification(
        context: Context,
        items: List<PickupCodeItem>,
        alertOnNew: Boolean = false,
        forceRepush: Boolean = false
    ): Notification? {
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        val unpicked = items.filter { !it.isPicked }
        if (!prefs.pickupLiveCapsuleEnabled || unpicked.isEmpty()) {
            cancelPickupLiveNotification(appCtx)
            return null
        }
        if (!canPostNotifications(appCtx)) return null
        ensureChannels(appCtx)

        val signature = unpicked.joinToString("|") { "${it.id}:${it.localId}:${it.code}:${it.station}" }
        val alreadyActive = isPickupLiveCurrentlyPosted(appCtx)
        if (!forceRepush && alreadyActive && PickupLiveService.isRunning && signature == lastPickupLiveSignature) {
            return null
        }
        val isFirstOrChanged = !alreadyActive || signature != lastPickupLiveSignature || forceRepush
        val shouldSoundAlert = alertOnNew && isFirstOrChanged
        lastPickupLiveSignature = signature

        val notification = buildPickupLiveNotificationOrNull(
            context = appCtx,
            items = items,
            shouldSoundAlert = shouldSoundAlert,
            enableHyperFloat = isFirstOrChanged,
            activeIndex = 0
        ) ?: return null

        PickupLiveService.startOrUpdate(appCtx, notification, items)
        return notification
    }

    /** 供设置页一键实测并输出本机超级岛 / 左上角状态栏胶囊的真实系统诊断报告 */
    @SuppressLint("NewApi")
    fun diagnoseAndPushPickupLiveNotification(context: Context, items: List<PickupCodeItem>): String {
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        val hasNotifPerm = canPostNotifications(appCtx)
        val isXiaomi = HyperFocusHelper.isXiaomiFamily()
        val unpicked = items.filter { !it.isPicked }
        val testItems = if (unpicked.isNotEmpty()) {
            unpicked
        } else {
            listOf(
                PickupCodeItem(
                    id = -99999L,
                    localId = -99999L,
                    code = "8-2-1024",
                    station = "测试驿站（实测卡片）",
                    carrier = "快递驿站",
                    receivedAt = System.currentTimeMillis(),
                    isPicked = false
                )
            )
        }

        if (!hasNotifPerm) {
            return "❌ 尚未授予「通知权限 (POST_NOTIFICATIONS)」，请先在系统通知设置中允许通知。"
        }
        if (!prefs.pickupLiveCapsuleEnabled) prefs.pickupLiveCapsuleEnabled = true
        val notif = syncPickupLiveNotification(appCtx, testItems, alertOnNew = true, forceRepush = true)

        // 等待 SystemUI 150ms 落盘后再回查真实 activeNotifications 标记
        runCatching { Thread.sleep(150L) }
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val posted = runCatching { nm.activeNotifications.firstOrNull { it.id == PICKUP_LIVE_NOTIF_ID } }.getOrNull()
        val targetChannelId = if (isXiaomi) CHANNEL_ID_CAPTURE else CHANNEL_ID_PICKUP_LIVE
        val channelImp = runCatching { nm.getNotificationChannel(targetChannelId)?.importance }.getOrNull()

        val sb = StringBuilder()
        sb.append(if (unpicked.isNotEmpty()) "✅ 已强推真实未取快递（${unpicked.size} 件）\n" else "✅ 已推送模拟取件码测试卡片\n")
        sb.append("• 设备系统：${Build.MANUFACTURER} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        sb.append("• 前台挂载：${if (PickupLiveService.isRunning) "✅ 前台服务运行中" else "ℹ️ 标准常驻通道"} | 渠道级别：${channelImportanceLabel(channelImp)}\n")

        if (Build.VERSION.SDK_INT >= 36) {
            val canPromote = canPostPromotedNotifications(appCtx)
            val hasChars = notif?.hasPromotableCharacteristics()
            val promotedFlag = posted?.notification?.flags?.and(Notification.FLAG_PROMOTED_ONGOING) ?: 0
            val postedChip = posted?.notification?.shortCriticalText
            sb.append("• Android 16 实时胶囊授权：${if (canPromote == true) "✅ 已允许" else "❌ 未允许（请点「系统胶囊/通知权限」开启）"}\n")
            sb.append("• 通知结构合规校验：${if (hasChars == true) "✅ 通过 (无进度条清爽样式)" else "❌ 未通过"}\n")
            sb.append("• 系统实发胶囊标记：${when {
                posted == null -> "⚠️ 未查到在栏通知"
                promotedFlag != 0 -> "✅ FLAG_PROMOTED_ONGOING 生效（胶囊字：「${postedChip ?: ""}」）"
                else -> "❌ 未获提升（仅普通通知）"
            }}\n")
        }

        val hasNowBarFeature = runCatching {
            appCtx.packageManager.hasSystemFeature("com.samsung.feature.nowbar")
        }.getOrDefault(false)
        val nowBarGate = getNowBarGateState(appCtx)
        if (hasNowBarFeature || nowBarGate != NowBarGateState.NOT_APPLICABLE) {
            sb.append("• Now Bar / 左上角胶囊门控：${when (nowBarGate) {
                NowBarGateState.ENABLED -> "✅ 已开启「所有应用的实时通知」"
                NowBarGateState.DISABLED -> "❌ 未开启！请在「开发者选项」打开「所有应用的实时通知 / Live notifications for all apps」（系统默认关闭，不开则左上角胶囊不显示）"
                NowBarGateState.DEVELOPER_OPTIONS_OFF -> "❌ 开发者选项未解锁！请先在「关于手机→软件信息」连点版本号 7 次，再开启「所有应用的实时通知」"
                NowBarGateState.NOT_APPLICABLE -> if (Build.VERSION.SDK_INT < 36) "⚠️ 当前为 Android ${Build.VERSION.RELEASE}（Android 15 及以下未对第三方开放系统实时胶囊，需升级至 Android 16）" else "ℹ️ 已启用标准 Live Updates 协议"
            }}\n")
        }

        if (isXiaomi) {
            val focusProtocol = HyperFocusHelper.getFocusProtocolVersion(appCtx)
            val focusOk = HyperFocusHelper.hasSystemFocusPermission(appCtx)
            val islandOk = HyperFocusHelper.isSupportSuperIsland(appCtx)
            sb.append("• 澎湃焦点协议：v$focusProtocol | 超级岛特性：${if (islandOk) "✅ 支持" else "⚠️ 仅焦点卡片"}\n")
            sb.append("• 澎湃焦点白名单 (canShowFocus)：${if (focusOk) "✅ 已放行" else "❌ 未放行（小米国行默认拦截第三方 miui.focus.param；Root 机请检查 LSPosed 模块作用域是否勾选「系统界面」+「AutoLedger」并重启系统界面）"}\n")
            sb.append("• 应用内超级岛开关：${if (prefs.enableHyperFocus) "✅ 已开" else "❌ 已关"}")
        }
        return sb.toString().trim()
    }

    private fun channelImportanceLabel(imp: Int?): String = when (imp) {
        NotificationManager.IMPORTANCE_HIGH -> "高 (HIGH)"
        NotificationManager.IMPORTANCE_DEFAULT -> "中 (DEFAULT)"
        NotificationManager.IMPORTANCE_LOW -> "低 (LOW，建议调为中/高)"
        NotificationManager.IMPORTANCE_MIN -> "❌ 最低 (MIN，会拦截胶囊！)"
        NotificationManager.IMPORTANCE_NONE -> "❌ 已屏蔽 (NONE)"
        else -> "未知($imp)"
    }

    fun otpNotificationId(otpId: String): Int = 92_000 + ((otpId.hashCode() and 0x0FFF))

    fun cancelOtpNotification(context: Context, otpId: String) {
        NotificationManagerCompat.from(context).cancel(otpNotificationId(otpId))
    }

    /**
     * 收到云端加密验证码到达信号后弹出高优先级通知：
     * - 通知正文绝不含验证码明文；
     * - 按钮 1「拉取解码并复制」：打开透明轻浮窗拉取密文、本机 ChaCha20-Poly1305 解密并直接写入剪贴板；
     * - 按钮 2「不拉取·关闭」：直接关闭通知，不拉取也不解密。
     */
    fun showOtpArrivalNotification(
        context: Context,
        otpId: String,
        sourceDevice: String,
        remainingSeconds: Int
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val prefs = Prefs(context)
        val notifId = otpNotificationId(otpId)
        val title = "🔐 收到加密验证码（来自 $sourceDevice）"
        val body = "密文已到达云端（约 ${remainingSeconds} 秒后自动销毁）。是否现在拉取并在本机解码复制到剪贴板？"

        // 点击通知本体打开 App 并弹出验证码收件箱（可查看完整短信正文）
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_OTP_VAULT, true)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action 1: 纯后台广播静默拉取并本机解密写入剪贴板（零弹窗、不抢焦点、不收起输入法键盘！）
        val pullIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_OTP_PULL
            putExtra(EXTRA_OTP_ID, otpId)
            putExtra(EXTRA_OTP_SOURCE, sourceDevice)
            putExtra(EXTRA_NOTIFICATION_ID, notifId)
        }
        val pullPi = PendingIntent.getBroadcast(
            context,
            notifId + 1,
            pullIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action 2: 不拉取，直接关闭通知
        val dismissIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_OTP_DISMISS
            putExtra(EXTRA_OTP_ID, otpId)
            putExtra(EXTRA_NOTIFICATION_ID, notifId)
        }
        val dismissPi = PendingIntent.getBroadcast(
            context,
            notifId + 2,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val extraBundle = Bundle()
        // 澎湃 OS 注入超级岛 + 焦点悬浮卡片协议（解决部分 ROM 新建渠道默认关闭悬浮横幅的问题）
        if (prefs.enableHyperFocus) {
            HyperFocusHelper.attachOtpHyperFocusExtras(
                context = context,
                sourceDevice = sourceDevice,
                remainingSeconds = remainingSeconds,
                title = title,
                body = body,
                pullPi = pullPi,
                dismissPi = dismissPi,
                targetExtras = extraBundle
            )
        }

        // 复用已授权悬浮与焦点的主通知渠道 CHANNEL_ID_CAPTURE，无需手动进系统通知分类再开一遍悬浮权限！
        val targetChannel = if (HyperFocusHelper.isXiaomiFamily()) CHANNEL_ID_CAPTURE else CHANNEL_ID_OTP

        val notification = NotificationCompat.Builder(context, targetChannel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setTimeoutAfter(remainingSeconds.coerceIn(30, 600) * 1000L)
            .setContentIntent(openPi)
            .addAction(0, "拉取解码并复制", pullPi)
            .addAction(0, "不拉取·关闭", dismissPi)
            .addExtras(extraBundle)
            .build()

        NotificationManagerCompat.from(context).notify(notifId, notification)
    }

    /**
     * 后台静默解码成功后的原地静音通知更新：
     * - 零弹窗、不抢焦点、不收键盘；
     * - 明码短暂展示 25 秒后自动清除，作为后台写剪贴板（少数 ROM 拦截）时的零打断双保险；
     * - 提供「再复制」纯广播按钮，随时一键重写剪贴板。
     */
    fun showOtpDecodedResultNotification(
        context: Context,
        notifId: Int,
        code: String,
        appName: String,
        bodyPreview: String
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val targetChannel = if (HyperFocusHelper.isXiaomiFamily()) CHANNEL_ID_CAPTURE else CHANNEL_ID_OTP
        val srcSuffix = if (appName.isNotBlank()) "（$appName）" else ""
        val title = if (code.isNotBlank()) "验证码：$code$srcSuffix" else "短信已解码并复制$srcSuffix"
        val copyPayload = code.ifBlank { bodyPreview }
        val subtitle = buildString {
            append("已复制到剪贴板 · 25 秒后自动清除")
            val snippet = bodyPreview.trim().replace("\n", " ").take(48)
            if (snippet.isNotBlank() && code.isNotBlank()) {
                append("\n")
                append(snippet)
            }
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_OTP_VAULT, true)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val copyIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_OTP_COPY
            putExtra(EXTRA_OTP_CODE, copyPayload)
            putExtra(EXTRA_NOTIFICATION_ID, notifId)
        }
        val copyPi = PendingIntent.getBroadcast(
            context,
            notifId + 3,
            copyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, targetChannel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText("已复制到剪贴板 · 25 秒后自动清除")
            .setStyle(NotificationCompat.BigTextStyle().bigText(subtitle))
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(25_000L)
            .setContentIntent(openPi)
            .addAction(0, "再复制一次", copyPi)
            .build()

        NotificationManagerCompat.from(context).notify(notifId, notification)
    }

    /** 后台拉取或解密失败时的静音提示通知（点击可打开收件箱排查密钥或重试） */
    fun showOtpPullErrorNotification(
        context: Context,
        notifId: Int,
        errorMsg: String
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val targetChannel = if (HyperFocusHelper.isXiaomiFamily()) CHANNEL_ID_CAPTURE else CHANNEL_ID_OTP
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_OTP_VAULT, true)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, targetChannel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("验证码拉取失败（点此打开收件箱）")
            .setContentText(errorMsg)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(15_000L)
            .setContentIntent(openPi)
            .build()

        NotificationManagerCompat.from(context).notify(notifId, notification)
    }

    /** 晚间轻提醒：若云端仍有待确认账单，每日最多提示一次并支持一键全部入账 */
    fun showEveningPendingConfirmReminder(
        context: Context,
        count: Int,
        totalCents: Long
    ) {
        if (count <= 0 || !canPostNotifications(context)) return
        ensureChannels(context)

        val yuan = String.format(java.util.Locale.US, "%.2f", totalCents / 100.0)
        val title = "还有 $count 笔待确认账单未入账"
        val body = "云端待确认共 ¥$yuan。点击打开首页逐笔核对，或点下方「一键全部入账」合并入正式账本。"

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, 0)
        }
        val openPi = PendingIntent.getActivity(
            context,
            PENDING_REMIND_NOTIF_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val confirmAllIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_CONFIRM_ALL_PENDING
        }
        val confirmAllPi = PendingIntent.getBroadcast(
            context,
            PENDING_REMIND_NOTIF_ID + 1,
            confirmAllIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID_SUB_REMIND)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .addAction(0, "一键全部入账", confirmAllPi)
            .build()

        NotificationManagerCompat.from(context).notify(PENDING_REMIND_NOTIF_ID, notification)
    }

    fun showSubscriptionReminderNotification(
        context: Context,
        subId: Long,
        name: String,
        expireDate: String,
        daysLeft: Int,
        amountCents: Long,
        autoRenew: Boolean,
        renewMode: String = if (autoRenew) "auto" else "manual",
        planRenew: Boolean = autoRenew,
        priceEstimated: Boolean = false
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val dayDesc = if (daysLeft <= 0) "今天到期" else "还剩 $daysLeft 天到期"
        val estTag = if (priceEstimated) "预估 " else ""
        val yuan = String.format(java.util.Locale.US, "%.2f", amountCents / 100.0)
        val isAuto = renewMode == "auto"

        val title = if (isAuto) {
            "⏰ 自动续费预警：$name（$dayDesc）"
        } else {
            "⏰ 手动续费询问：$name（$dayDesc）"
        }
        val body = if (isAuto) {
            "到期日 $expireDate · 自动续费 ${estTag}¥$yuan（已入预扣）。如不再续费，请提前停续或点下方转为手动！"
        } else {
            val statusStr = if (planRenew) "已计入本月预扣" else "暂未计入账单"
            "到期日 $expireDate · 手动续费 ${estTag}¥$yuan（$statusStr）。本次准备续费并计入账单吗？"
        }

        val notifId = 80_000 + (subId.toInt() and 0x0FFF)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, 2)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun buildSubActionPi(action: String, reqOffset: Int): PendingIntent {
            val i = Intent(context, NotificationActionReceiver::class.java).apply {
                this.action = action
                putExtra(EXTRA_SUB_ID, subId)
                putExtra(EXTRA_SUB_NAME, name)
                putExtra(EXTRA_NOTIFICATION_ID, notifId)
            }
            return PendingIntent.getBroadcast(
                context,
                notifId + reqOffset,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID_SUB_REMIND)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPi)

        if (isAuto) {
            builder.addAction(0, "继续自动续费", buildSubActionPi(ACTION_SUB_PLAN_RENEW, 1))
            builder.addAction(0, "改手动/暂不续", buildSubActionPi(ACTION_SUB_TO_MANUAL_SKIP, 2))
        } else {
            builder.addAction(0, "计划续费(入账)", buildSubActionPi(ACTION_SUB_PLAN_RENEW, 1))
            builder.addAction(0, "暂不续费(不入账)", buildSubActionPi(ACTION_SUB_SKIP_RENEW, 2))
        }

        NotificationManagerCompat.from(context).notify(notifId, builder.build())
    }

    /** 信用账单（京东白条 / 抖音月付 / 信用卡）临近还款日或已逾期主动提醒 */
    fun showCreditBillReminderNotification(context: Context, bill: CreditBillItem) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val dayDesc = when {
            bill.daysUntilRepay < 0 -> "已逾期 ${-bill.daysUntilRepay} 天"
            bill.daysUntilRepay == 0 -> "今天是还款日"
            else -> "还剩 ${bill.daysUntilRepay} 天还款"
        }
        val yuan = String.format(java.util.Locale.US, "%.2f", bill.nextBillAmountCents / 100.0)
        val autoTag = if (bill.autoRepay) "已开自动扣款，请确认余额充足" else "需手动还款，避免逾期"
        val title = "信用账单提醒：${bill.name}（$dayDesc）"
        val body = "还款日 ${bill.nextRepayDate} · 应还 ¥$yuan · $autoTag。"

        val notifId = 86_000 + (bill.id.toInt() and 0x03FF)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, 2)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID_SUB_REMIND)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .build()
        NotificationManagerCompat.from(context).notify(notifId, notification)
    }

    /** 朋友借款临近到期或逾期主动提醒 */
    fun showFriendLoanReminderNotification(context: Context, loan: FriendLoanItem) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val dayDesc = when {
            loan.daysUntilDue < 0 -> "已逾期 ${-loan.daysUntilDue} 天"
            loan.daysUntilDue == 0 -> "今天到期"
            else -> "还剩 ${loan.daysUntilDue} 天到期"
        }
        val yuan = String.format(java.util.Locale.US, "%.2f", loan.amountCents / 100.0)
        val titlePart = loan.title.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: ""
        val title = "朋友借款提醒：还 ${loan.friendName}（$dayDesc）"
        val body = "应付 ¥$yuan$titlePart · 约定日期 ${loan.dueDate.ifBlank { loan.dueYm }}，点击打开账单页处理。"

        val notifId = 87_000 + (loan.id.toInt() and 0x03FF)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, 2)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID_SUB_REMIND)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .build()
        NotificationManagerCompat.from(context).notify(notifId, notification)
    }

    /** 话费余额不足或临近扣费主动提醒 */
    fun showPhonePlanReminderNotification(context: Context, plan: PhonePlanItem) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val balYuan = String.format(java.util.Locale.US, "%.2f", plan.balanceCents / 100.0)
        val feeYuan = String.format(java.util.Locale.US, "%.2f", plan.monthlyFeeCents / 100.0)
        val reason = when {
            plan.isOverdue -> "余额已欠费/需立即充值"
            plan.isLowBalance -> "当前余额低于预警线"
            plan.daysUntilRecharge <= 0 -> "今日需充值"
            else -> "${plan.daysUntilRecharge} 天后需充值"
        }
        val title = "话费预警：${plan.name}（$reason）"
        val body = "当前余额 ¥$balYuan · 月租 ¥$feeYuan，建议提前充值防停机。"

        val notifId = 88_000 + (plan.id.toInt() and 0x03FF)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, 2)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID_SUB_REMIND)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .build()
        NotificationManagerCompat.from(context).notify(notifId, notification)
    }

    /** 考试 / 课程作业截止临期提醒（点击直达课表页） */
    fun showExamReminderNotification(context: Context, memo: StudyMemoItem) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val dayDesc = when {
            memo.daysLeft < 0 -> "已过期 ${-memo.daysLeft} 天"
            memo.daysLeft == 0 -> "今天就是考试/截止日"
            memo.daysLeft == 1 -> "明天"
            else -> "还剩 ${memo.daysLeft} 天"
        }
        val kindLabel = if (memo.kind == "exam") "考试提醒" else "课程备忘"
        val title = "$kindLabel：${memo.title}（$dayDesc）"
        val locPart = buildString {
            if (memo.startTime.isNotBlank()) {
                append(memo.startTime)
                if (memo.endTime.isNotBlank()) append("-${memo.endTime}")
                append(" ")
            }
            if (memo.location.isNotBlank()) append("· ${memo.location} ")
            if (memo.seat.isNotBlank()) append("座位${memo.seat}")
        }.trim()
        val body = "${memo.examDate}${if (locPart.isNotBlank()) " · $locPart" else ""}"

        val notifId = 89_000 + (memo.id.toInt() and 0x03FF)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, 1)
            putExtra(EXTRA_OPEN_CALENDAR_SUBTAB, 1)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID_SUB_REMIND)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .build()
        NotificationManagerCompat.from(context).notify(notifId, notification)
    }

    fun showSubscriptionCalibratedNotification(
        context: Context,
        name: String,
        newAmountCents: Long,
        newExpireDate: String,
        wasEstimated: Boolean
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)
        val yuan = String.format(java.util.Locale.US, "%.2f", newAmountCents / 100.0)
        val title = "✅ 会员续费已自动校准：$name"
        val body = buildString {
            append("实付 ¥$yuan，")
            if (wasEstimated) append("已将预估价自动修正为实付价，") else append("已更新下期价格，")
            append("到期日顺延至 $newExpireDate。")
        }
        val notifId = 85_000 + (name.hashCode() and 0x0FFF)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, 2)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID_SUB_REMIND)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .build()
        NotificationManagerCompat.from(context).notify(notifId, notification)
    }

    fun notificationIdFor(clientEventId: String): Int {
        return (clientEventId.hashCode() and 0x7FFFFFFF) % 900_000 + 10_000
    }

    fun showCapturedNotification(
        context: Context,
        tx: LocalTransaction,
        statusHint: String? = null
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val prefs = Prefs(context)
        val notifId = notificationIdFor(tx.clientEventId)
        val dirLabel = when (tx.direction) {
            "income" -> "收入"
            "transfer" -> "互转"
            else -> "支出"
        }
        val ownerPrefix = if (tx.owner == "custody") "[亲属卡] " else ""
        val title = "$ownerPrefix${channelShortName(tx.channel)}$dirLabel ¥${tx.formattedAmount()} · ${tx.category}"
        val merchantPart = if (tx.merchant.isNotBlank()) "商户：${tx.merchant} | " else ""
        val purposePart = if (tx.purpose.isNotBlank()) "目的：${tx.purpose}" else "请确认或修改花销目的"
        val body = buildString {
            append(merchantPart)
            append(purposePart)
            append("\n")
            append(statusHint?.takeIf { it.isNotBlank() } ?: "已同步云端待确认 · 确认后合并入账本")
        }

        // 点击通知本体打开 App 首页待确认卡片
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, 0)
        }
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action 1: 确认无误（直接上传并删除通知）
        val confirmIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_CONFIRM_TX
            putExtra(EXTRA_CLIENT_EVENT_ID, tx.clientEventId)
            putExtra(EXTRA_NOTIFICATION_ID, notifId)
        }
        val confirmPi = PendingIntent.getBroadcast(
            context,
            notifId + 1,
            confirmIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val confirmAction = NotificationCompat.Action.Builder(
            R.drawable.ic_notification,
            "确认无误",
            confirmPi
        ).build()

        // Action 2 (原生通知): 修改目的（通知栏 RemoteInput 直接输入，发送后直传并删通知）
        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel("输入花销目的（如：请同事午饭）")
            .build()

        val replyIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_REPLY_PURPOSE
            putExtra(EXTRA_CLIENT_EVENT_ID, tx.clientEventId)
            putExtra(EXTRA_NOTIFICATION_ID, notifId)
        }
        val replyFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val replyPi = PendingIntent.getBroadcast(context, notifId + 2, replyIntent, replyFlags)

        val replyAction = NotificationCompat.Action.Builder(
            R.drawable.ic_notification,
            "修改目的",
            replyPi
        ).addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()

        // Action 3: 误记撤销
        val undoIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_UNDO_TX
            putExtra(EXTRA_CLIENT_EVENT_ID, tx.clientEventId)
            putExtra(EXTRA_NOTIFICATION_ID, notifId)
        }
        val undoPi = PendingIntent.getBroadcast(
            context,
            notifId + 3,
            undoIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val undoAction = NotificationCompat.Action.Builder(
            R.drawable.ic_notification,
            "误记撤销",
            undoPi
        ).build()

        val extraBundle = Bundle()
        // 澎湃 OS 焦点通知 + 超级岛 (HyperIsland) 注入
        if (prefs.enableHyperFocus) {
            val editActivityIntent = Intent(context, QuickPurposeActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_CLIENT_EVENT_ID, tx.clientEventId)
                putExtra(EXTRA_NOTIFICATION_ID, notifId)
            }
            val editActivityPi = PendingIntent.getActivity(
                context,
                notifId + 4,
                editActivityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            HyperFocusHelper.attachHyperFocusExtras(
                context = context,
                tx = tx,
                title = title,
                body = body,
                confirmPi = confirmPi,
                editActivityPi = editActivityPi,
                undoPi = undoPi,
                targetExtras = extraBundle
            )
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID_CAPTURE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .addAction(confirmAction)
            .addAction(replyAction)
            .addAction(undoAction)
            .addExtras(extraBundle)
            .build()

        NotificationManagerCompat.from(context).notify(notifId, notification)
    }

    fun cancelNotification(context: Context, clientEventId: String) {
        NotificationManagerCompat.from(context).cancel(notificationIdFor(clientEventId))
    }

    fun cancelNotificationById(context: Context, notifId: Int) {
        NotificationManagerCompat.from(context).cancel(notifId)
    }

    private fun channelShortName(channel: String): String = when {
        channel == "wechat" -> "微信"
        channel == "alipay" -> "支付宝"
        BankSmsParser.isSmsChannel(channel) -> "${BankSmsParser.bankShortLabel(channel)}短信"
        else -> "记账"
    }

    fun canPostNotifications(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }
}
