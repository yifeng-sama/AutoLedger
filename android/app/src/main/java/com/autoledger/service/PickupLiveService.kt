package com.autoledger.service

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.PickupCodeItem
import com.autoledger.data.Prefs
import com.autoledger.notification.HyperFocusHelper
import com.autoledger.notification.LedgerNotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 轻量级 specialUse 前台服务：仅在存在未取快递且开启「未取快递常驻胶囊/超级岛」时运行。
 * - 动态感知锁屏/解锁状态（ACTION_SCREEN_OFF / ACTION_SCREEN_ON / ACTION_USER_PRESENT）：
 *   1. 锁屏态（底部胶囊）：第一行仅展示取件码，第二行仅展示精炼 4 字驿站/件数标签，完全静态不滚动；
 *   2. 解锁态（左上角小胶囊）：仅展示取件码，长度 <= 9 静态完整显示，超过 9 位时仅针对取件码平滑往返滑动，
 *      完整驿站名与多件明细仅在点击展开大面板后展示；
 *   3. 多件未取时，解锁亮屏下每轮平滑切换至下一件取件码；灭屏/锁屏零唤醒零耗电。
 */
class PickupLiveService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tickerJob: Job? = null
    private var screenReceiverRegistered = false

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // 锁屏/灭屏瞬间立刻切回静态「第一行取件码 + 第二行4字」锁屏视图，停止滚动
                    tickerJob?.cancel()
                    tickerJob = null
                    pingPongStep = 0
                    pushImmediateSnapshot(isLocked = true)
                }
                Intent.ACTION_SCREEN_ON -> {
                    val locked = LedgerNotificationHelper.isDeviceKeyguardLocked(applicationContext)
                    if (locked) {
                        pushImmediateSnapshot(isLocked = true)
                    } else {
                        pushImmediateSnapshot(isLocked = false)
                        ensureTickerLoop()
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    // 解锁进桌面瞬间立刻切换为「仅取件码」左上角小胶囊视图，必要时启动平滑往返滚动
                    pingPongStep = 0
                    pushImmediateSnapshot(isLocked = false)
                    ensureTickerLoop()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerScreenReceiver()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        LedgerNotificationHelper.ensureChannels(this)
        val notif = pendingNotification ?: rebuildFallbackNotification()
        if (notif == null) {
            stopCleanly()
            return START_NOT_STICKY
        }
        promoteForeground(notif)
        isRunning = true
        ensureTickerLoop()
        return START_STICKY
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(screenStateReceiver, filter)
            }
            screenReceiverRegistered = true
        }
    }

    private fun pushImmediateSnapshot(isLocked: Boolean) {
        val snapshot = latestItems
        if (snapshot.none { !it.isPicked }) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val built = LedgerNotificationHelper.buildPickupLiveNotificationOrNull(
            context = applicationContext,
            items = snapshot,
            shouldSoundAlert = false,
            enableHyperFloat = false,
            activeIndex = carouselIndex,
            isLockedOverride = isLocked
        ) ?: return
        pendingNotification = built
        runCatching { nm.notify(LedgerNotificationHelper.PICKUP_LIVE_NOTIF_ID, built) }
    }

    private fun promoteForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    LedgerNotificationHelper.PICKUP_LIVE_NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(LedgerNotificationHelper.PICKUP_LIVE_NOTIF_ID, notification)
            }
        } catch (_: Exception) {
            runCatching {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(LedgerNotificationHelper.PICKUP_LIVE_NOTIF_ID, notification)
            }
        }
    }

    private fun ensureTickerLoop() {
        val unpicked = latestItems.filter { !it.isPicked }
        if (unpicked.isEmpty()) {
            tickerJob?.cancel()
            tickerJob = null
            return
        }
        val isXiaomi = HyperFocusHelper.isXiaomiFamily()
        val locked = LedgerNotificationHelper.isDeviceKeyguardLocked(applicationContext)
        if (locked) {
            // 锁屏态两行内容（取件码 + 4字标签）完全够显示，无需任何滚动
            tickerJob?.cancel()
            tickerJob = null
            return
        }

        val hasOverflowCode = !isXiaomi && Build.VERSION.SDK_INT >= 36 && unpicked.any {
            LedgerNotificationHelper.buildCodeOnlyPingPongFrames(it.code, CAPSULE_WINDOW_GLYPHS).size > 1
        }
        val needsMultiRotate = unpicked.size > 1

        if (!hasOverflowCode && !needsMultiRotate) {
            tickerJob?.cancel()
            tickerJob = null
            carouselIndex = 0
            pingPongStep = 0
            return
        }
        if (tickerJob?.isActive == true) return

        tickerJob = scope.launch {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            while (isActive) {
                val snapshot = latestItems
                val currentUnpicked = snapshot.filter { !it.isPicked }
                if (currentUnpicked.isEmpty()) break

                if (!pm.isInteractive || LedgerNotificationHelper.isDeviceKeyguardLocked(applicationContext)) {
                    delay(IDLE_CHECK_MS)
                    continue
                }

                if (!isXiaomi && Build.VERSION.SDK_INT >= 36) {
                    val safeIdx = ((carouselIndex % currentUnpicked.size) + currentUnpicked.size) % currentUnpicked.size
                    val activeItem = currentUnpicked[safeIdx]
                    val frames = LedgerNotificationHelper.buildCodeOnlyPingPongFrames(activeItem.code, CAPSULE_WINDOW_GLYPHS)

                    if (frames.size <= 1) {
                        // 当前取件码完全放得下，静态停顿；多件时切到下一件
                        if (currentUnpicked.size <= 1) break
                        delay(MULTI_PARCEL_HOLD_MS)
                        if (!pm.isInteractive || LedgerNotificationHelper.isDeviceKeyguardLocked(applicationContext)) continue
                        carouselIndex = (safeIdx + 1) % currentUnpicked.size
                        pingPongStep = 0
                        pushUnlockedCodeFrame(nm, latestItems, carouselIndex, null)
                    } else {
                        // 超出 9 位的取件码：仅针对取件码本身平滑往返滑动，两端自然停顿
                        val isEndPoint = (pingPongStep == 0 || pingPongStep == frames.size / 2)
                        delay(if (isEndPoint) PINGPONG_END_HOLD_MS else PINGPONG_STEP_MS)
                        if (!pm.isInteractive || LedgerNotificationHelper.isDeviceKeyguardLocked(applicationContext)) continue

                        val latestSnap = latestItems
                        val latestUnpicked = latestSnap.filter { !it.isPicked }
                        if (latestUnpicked.isEmpty()) break
                        val curIdx = ((carouselIndex % latestUnpicked.size) + latestUnpicked.size) % latestUnpicked.size
                        val curFrames = LedgerNotificationHelper.buildCodeOnlyPingPongFrames(
                            latestUnpicked[curIdx].code,
                            CAPSULE_WINDOW_GLYPHS
                        )
                        val nextStep = pingPongStep + 1
                        if (nextStep >= curFrames.size) {
                            pingPongStep = 0
                            if (latestUnpicked.size > 1) {
                                carouselIndex = (curIdx + 1) % latestUnpicked.size
                            }
                        } else {
                            pingPongStep = nextStep
                        }
                        val targetIdx = ((carouselIndex % latestUnpicked.size) + latestUnpicked.size) % latestUnpicked.size
                        val targetFrames = LedgerNotificationHelper.buildCodeOnlyPingPongFrames(
                            latestUnpicked[targetIdx].code,
                            CAPSULE_WINDOW_GLYPHS
                        )
                        val frameText = targetFrames[pingPongStep % targetFrames.size]
                        pushUnlockedCodeFrame(nm, latestSnap, targetIdx, frameText)
                    }
                } else {
                    if (currentUnpicked.size <= 1) {
                        carouselIndex = 0
                        break
                    }
                    delay(XIAOMI_CAROUSEL_MS)
                    if (!pm.isInteractive || LedgerNotificationHelper.isDeviceKeyguardLocked(applicationContext)) continue
                    val latestSnap = latestItems
                    val latestUnpicked = latestSnap.filter { !it.isPicked }
                    if (latestUnpicked.size <= 1) break
                    carouselIndex = (carouselIndex + 1) % latestUnpicked.size
                    pushUnlockedCodeFrame(nm, latestSnap, carouselIndex, null)
                }
            }
        }
    }

    private fun pushUnlockedCodeFrame(
        nm: NotificationManager,
        items: List<PickupCodeItem>,
        activeIndex: Int,
        frameText: String?
    ) {
        val updated = LedgerNotificationHelper.buildPickupLiveNotificationOrNull(
            context = applicationContext,
            items = items,
            shouldSoundAlert = false,
            enableHyperFloat = false,
            activeIndex = activeIndex,
            chipTextOverride = frameText,
            isLockedOverride = false
        ) ?: return
        pendingNotification = updated
        runCatching { nm.notify(LedgerNotificationHelper.PICKUP_LIVE_NOTIF_ID, updated) }
    }

    private fun rebuildFallbackNotification(): Notification? {
        return runCatching {
            val prefs = Prefs(this)
            if (!prefs.pickupLiveCapsuleEnabled) return null
            val list = LedgerDbHelper.getInstance(this).listLocalPickupCodes()
            latestItems = list
            pingPongStep = 0
            carouselIndex = 0
            LedgerNotificationHelper.buildPickupLiveNotificationOrNull(
                context = this,
                items = list,
                shouldSoundAlert = false,
                enableHyperFloat = false,
                activeIndex = 0
            )
        }.getOrNull()
    }

    private fun stopCleanly() {
        isRunning = false
        tickerJob?.cancel()
        tickerJob = null
        carouselIndex = 0
        pingPongStep = 0
        pendingNotification = null
        latestItems = emptyList()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        isRunning = false
        tickerJob?.cancel()
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            screenReceiverRegistered = false
        }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CAPSULE_WINDOW_GLYPHS = 9
        private const val PINGPONG_END_HOLD_MS = 2_000L
        private const val PINGPONG_STEP_MS = 320L
        private const val MULTI_PARCEL_HOLD_MS = 6_000L
        private const val XIAOMI_CAROUSEL_MS = 8_000L
        private const val IDLE_CHECK_MS = 3_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var pendingNotification: Notification? = null

        @Volatile
        private var latestItems: List<PickupCodeItem> = emptyList()

        @Volatile
        private var carouselIndex: Int = 0

        @Volatile
        private var pingPongStep: Int = 0

        fun startOrUpdate(
            context: Context,
            notification: Notification,
            items: List<PickupCodeItem> = emptyList()
        ) {
            val appCtx = context.applicationContext
            pendingNotification = notification
            if (items.isNotEmpty()) {
                latestItems = items
                carouselIndex = 0
                pingPongStep = 0
            }
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (isRunning) {
                nm.notify(LedgerNotificationHelper.PICKUP_LIVE_NOTIF_ID, notification)
                runCatching { appCtx.startService(Intent(appCtx, PickupLiveService::class.java)) }
                return
            }
            try {
                val intent = Intent(appCtx, PickupLiveService::class.java)
                appCtx.startForegroundService(intent)
                nm.notify(LedgerNotificationHelper.PICKUP_LIVE_NOTIF_ID, notification)
            } catch (_: Exception) {
                nm.notify(LedgerNotificationHelper.PICKUP_LIVE_NOTIF_ID, notification)
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            pendingNotification = null
            latestItems = emptyList()
            carouselIndex = 0
            pingPongStep = 0
            isRunning = false
            runCatching { appCtx.stopService(Intent(appCtx, PickupLiveService::class.java)) }
            runCatching {
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(LedgerNotificationHelper.PICKUP_LIVE_NOTIF_ID)
            }
        }
    }
}
