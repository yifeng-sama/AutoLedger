package com.autoledger.notification

import android.Manifest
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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.autoledger.MainActivity
import com.autoledger.OtpQuickPullActivity
import com.autoledger.QuickPurposeActivity
import com.autoledger.R
import com.autoledger.data.LocalTransaction
import com.autoledger.data.PickupCodeItem
import com.autoledger.data.Prefs

object LedgerNotificationHelper {

    const val CHANNEL_ID_CAPTURE = "auto_ledger_capture_v2"
    const val CHANNEL_ID_SUB_REMIND = "auto_ledger_sub_remind_v1"
    const val CHANNEL_ID_OTP = "auto_ledger_otp_v1"
    const val CHANNEL_ID_PICKUP_LIVE = "auto_ledger_pickup_live_v1"
    const val PICKUP_LIVE_NOTIF_ID = 95_001
    const val KEY_TEXT_REPLY = "key_purpose_reply"
    const val ACTION_CONFIRM_TX = "cn.personal.autoledger.ACTION_CONFIRM_TX"
    const val ACTION_REPLY_PURPOSE = "cn.personal.autoledger.ACTION_REPLY_PURPOSE"
    const val ACTION_UNDO_TX = "cn.personal.autoledger.ACTION_UNDO_TX"
    const val ACTION_SUB_PLAN_RENEW = "cn.personal.autoledger.ACTION_SUB_PLAN_RENEW"
    const val ACTION_SUB_SKIP_RENEW = "cn.personal.autoledger.ACTION_SUB_SKIP_RENEW"
    const val ACTION_SUB_TO_MANUAL_SKIP = "cn.personal.autoledger.ACTION_SUB_TO_MANUAL_SKIP"
    const val ACTION_OTP_DISMISS = "cn.personal.autoledger.ACTION_OTP_DISMISS"
    const val ACTION_PICKUP_MARK_PICKED = "cn.personal.autoledger.ACTION_PICKUP_MARK_PICKED"
    const val EXTRA_CLIENT_EVENT_ID = "extra_client_event_id"
    const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    const val EXTRA_OPEN_TAB = "extra_open_tab"
    const val EXTRA_OPEN_OTP_VAULT = "extra_open_otp_vault"
    const val EXTRA_SUB_ID = "extra_sub_id"
    const val EXTRA_SUB_NAME = "extra_sub_name"
    const val EXTRA_OTP_ID = "extra_otp_id"
    const val EXTRA_OTP_SOURCE = "extra_otp_source"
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
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(pickupLiveChannel)
        }
    }

    fun cancelPickupLiveNotification(context: Context) {
        lastPickupLiveSignature = ""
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
        return try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val m = nm.javaClass.getMethod("canPostPromotedNotifications")
            m.invoke(nm) as? Boolean
        } catch (_: Exception) {
            null // Android 15 及以下无此 API
        }
    }

    /** 一键跳转到系统实时通知 / Live Updates 授权页（旧系统自动回落至应用通知设置页） */
    fun openPromotedNotificationSettings(context: Context) {
        val pkg = context.packageName
        val promoIntent = Intent("android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS").apply {
            putExtra("android.provider.extra.APP_PACKAGE", pkg)
            data = android.net.Uri.fromParts("package", pkg, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(promoIntent)
            return
        } catch (_: Exception) {
        }
        val fallback = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(fallback)
        } catch (_: Exception) {
        }
    }

    /**
     * 同步刷新「待取快递」常驻超级岛（HyperOS）与状态栏左上角实时胶囊（Android 16 Live Updates / Now Bar）：
     * - 严格按厂商通道隔离扩展字段：澎湃设备只注入 miui.focus.*，非澎湃设备注入标准 Live Updates + Now Bar 字段；
     * - 严禁对 Promoted Ongoing 通知调用 setColorized(true)（否则 Android 16 hasPromotableCharacteristics 会判定不合规）；
     * - 通过 activeNotifications 检查避免重复刷屏，同时确保首次上岛/内容变化/被划掉后能立即重新拉起。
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

        val primary = unpicked.first()
        val count = unpicked.size
        val signature = unpicked.joinToString("|") { "${it.id}:${it.localId}:${it.code}:${it.station}" }
        val alreadyActive = isPickupLiveCurrentlyPosted(appCtx)
        if (!forceRepush && alreadyActive && signature == lastPickupLiveSignature) {
            return null
        }
        val isFirstOrChanged = !alreadyActive || signature != lastPickupLiveSignature || forceRepush
        val shouldSoundAlert = alertOnNew && isFirstOrChanged
        lastPickupLiveSignature = signature

        val primaryStation = primary.station.ifBlank { primary.carrier }.ifBlank { "快递驿站" }
        val title = if (count == 1) {
            "待取快递 · ${primary.code}"
        } else {
            "待取 ${count} 件 · ${primary.code}"
        }
        val shortBody = if (count == 1) {
            primaryStation
        } else {
            "$primaryStation 等 ${count} 件未取"
        }
        val expandedBody = buildString {
            unpicked.take(5).forEachIndexed { idx, item ->
                if (idx > 0) append("\n")
                val loc = item.station.ifBlank { item.carrier }.ifBlank { "快递驿站" }
                append("${item.code} · $loc")
            }
            if (count > 5) {
                append("\n还有 ${count - 5} 件未取，点开首页查看全部")
            }
        }
        val chipText = if (count == 1) {
            primary.code.trim().take(10)
        } else {
            "${count}件 ${primary.code.trim().take(6)}"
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
        val isXiaomi = HyperFocusHelper.isXiaomiFamily()
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val notification: Notification = if (isXiaomi) {
            // 小米澎湃 OS 专用通道：复用已授权焦点/超级岛的 CHANNEL_ID_CAPTURE，只注入纯净 miui.focus.*，绝不混入异厂商字段！
            val extraBundle = Bundle()
            if (prefs.enableHyperFocus) {
                HyperFocusHelper.attachPickupHyperFocusExtras(
                    context = appCtx,
                    primaryCode = primary.code,
                    primaryStation = primaryStation,
                    unpickedCount = count,
                    title = title,
                    body = expandedBody,
                    enableFloat = isFirstOrChanged,
                    markPickedPi = markPickedPi,
                    openHomePi = openPi,
                    targetExtras = extraBundle
                )
            }
            NotificationCompat.Builder(appCtx, CHANNEL_ID_CAPTURE)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(shortBody)
                .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(!shouldSoundAlert)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setColor(accentColor)
                .setShowWhen(true)
                .setWhen(primary.receivedAt.takeIf { it > 0L } ?: System.currentTimeMillis())
                .setContentIntent(openPi)
                .addAction(0, "标记已取", markPickedPi)
                .addAction(0, if (count > 1) "查看全部($count)" else "打开首页", openPi)
                .addExtras(extraBundle)
                .build()
        } else {
            // Android 16+ 原生 Live Updates & 系统实时胶囊 / Now Bar 通道（严格不设置 setColorized(true) 以满足 hasPromotableCharacteristics！）
            val notifIcon = Icon.createWithResource(appCtx, R.drawable.ic_notification)
            val extraBundle = Bundle().apply {
                putBoolean("android.requestPromotedOngoing", true)
                putCharSequence("android.shortCriticalText", chipText)
                putInt("android.ongoingActivityNoti.style", 1)
                putString("android.ongoingActivityNoti.primaryInfo", title)
                putString("android.ongoingActivityNoti.secondaryInfo", shortBody)
                putString("android.ongoingActivityNoti.chipExpandedText", chipText)
                putInt("android.ongoingActivityNoti.chipBgColor", accentColor)
                putParcelable("android.ongoingActivityNoti.chipIcon", notifIcon)
                putString("android.ongoingActivityNoti.nowbarPrimaryInfo", title)
                putString("android.ongoingActivityNoti.nowbarSecondaryInfo", shortBody)
            }

            val builder = Notification.Builder(appCtx, CHANNEL_ID_PICKUP_LIVE)
                .setSmallIcon(notifIcon)
                .setContentTitle(title)
                .setContentText(shortBody)
                .setStyle(Notification.BigTextStyle().bigText(expandedBody))
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(!shouldSoundAlert)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setColor(accentColor)
                .setShowWhen(true)
                .setWhen(primary.receivedAt.takeIf { it > 0L } ?: System.currentTimeMillis())
                .setContentIntent(openPi)
                .addAction(Notification.Action.Builder(notifIcon, "标记已取", markPickedPi).build())
                .addAction(Notification.Action.Builder(notifIcon, if (count > 1) "查看全部($count)" else "打开首页", openPi).build())
                .addExtras(extraBundle)

            try {
                builder.javaClass.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                    .invoke(builder, true)
            } catch (_: Exception) {
            }
            try {
                builder.javaClass.getMethod("setShortCriticalText", CharSequence::class.java)
                    .invoke(builder, chipText)
            } catch (_: Exception) {
            }
            builder.build()
        }

        nm.notify(PICKUP_LIVE_NOTIF_ID, notification)
        return notification
    }

    /** 供设置页一键实测并输出本机超级岛 / 左上角状态栏胶囊的真实系统诊断报告 */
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
        val prevEnabled = prefs.pickupLiveCapsuleEnabled
        if (!prevEnabled) prefs.pickupLiveCapsuleEnabled = true
        val notif = syncPickupLiveNotification(appCtx, testItems, alertOnNew = true, forceRepush = true)

        val sb = StringBuilder()
        sb.append(if (unpicked.isNotEmpty()) "✅ 已强推真实未取快递（${unpicked.size} 件）\n" else "✅ 已推送模拟取件码测试卡片\n")
        sb.append("• 系统版本：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
        if (isXiaomi) {
            val focusOk = HyperFocusHelper.hasSystemFocusPermission(appCtx)
            val islandOk = HyperFocusHelper.isSupportSuperIsland()
            sb.append("• 澎湃焦点权限：${if (focusOk) "✅ 已授权" else "❌ 未授权（需在 LSPosed/HyperFocus 或系统通知中开启焦点通知）"}\n")
            sb.append("• 超级岛特性：${if (islandOk) "✅ 支持 (protocol=3)" else "⚠️ 焦点卡片模式 (protocol=1)"}\n")
            sb.append("• 应用内超级岛开关：${if (prefs.enableHyperFocus) "✅ 已开" else "❌ 已关（请打开下方超级岛开关）"}")
        } else {
            val canPromote = canPostPromotedNotifications(appCtx)
            val hasChars: Boolean? = try {
                notif?.javaClass?.getMethod("hasPromotableCharacteristics")?.invoke(notif) as? Boolean
            } catch (_: Exception) {
                null
            }
            sb.append("• 系统实时胶囊授权：${when (canPromote) {
                true -> "✅ 已允许"
                false -> "❌ 未允许（请点「去开系统实时胶囊权限」或在开发者选项开启「为所有应用开启实时通知」）"
                null -> "ℹ️ 当前为 Android ${Build.VERSION.RELEASE}，已注入状态栏胶囊/Now Bar 协议（若未进左上角胶囊，请在系统「开发者选项」开启「为所有应用开启实时通知」）"
            }}\n")
            if (hasChars != null) {
                sb.append("• 通知实时胶囊合规校验：${if (hasChars) "✅ 通过" else "❌ 未通过"}")
            }
        }
        return sb.toString().trim()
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

        // Action 1: 拉取解码并复制到剪贴板（通过透明轻 Activity 确保 Android 10~15 剪贴板 100% 可写）
        val pullIntent = Intent(context, OtpQuickPullActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OTP_ID, otpId)
            putExtra(EXTRA_OTP_SOURCE, sourceDevice)
            putExtra(EXTRA_NOTIFICATION_ID, notifId)
        }
        val pullPi = PendingIntent.getActivity(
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
            if (!statusHint.isNullOrBlank()) {
                append("\n")
                append(statusHint)
            }
        }

        // 点击通知本体打开 App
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

    private fun channelShortName(channel: String): String = when (channel) {
        "wechat" -> "微信"
        "alipay" -> "支付宝"
        "sms_icbc" -> "工行短信"
        "sms_cmb" -> "招行短信"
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
