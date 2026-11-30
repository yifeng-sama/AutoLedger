package com.autoledger.service

import android.content.Context
import com.autoledger.data.BackendClient
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.OtpStatusData
import com.autoledger.data.Prefs
import com.autoledger.notification.LedgerNotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 后台毫秒级加密验证码到达监听协程（HTTP 长轮询 /api/otp/wait）：
 * - 零密文传输：只监听「有新密文到达」的轻信号，绝不在后台自动拉取或解码密文；
 * - 一旦其他手机上传新的加密验证码，立刻弹出高优先级系统通知，让你一键选择「拉取解码并复制」或「不拉取·关闭」。
 */
object OtpArrivalWatcher {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var watchJob: Job? = null

    private val _latestStatus = MutableStateFlow(OtpStatusData())
    val latestStatus: StateFlow<OtpStatusData> = _latestStatus.asStateFlow()

    fun updateExternalStatus(status: OtpStatusData) {
        _latestStatus.value = status
    }

    fun ensureRunning(context: Context) {
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        synchronized(lock) {
            val needWatch = (prefs.otpReceiverNotifyEnabled || prefs.pickupLiveCapsuleEnabled) && prefs.serverUrl.isNotBlank()
            if (!needWatch) {
                watchJob?.cancel()
                watchJob = null
                return
            }
            if (watchJob?.isActive == true) return

            watchJob = scope.launch {
                var errorBackoffMs = 3_000L
                var lastPickupSyncMs = 0L
                while (isActive) {
                    val curPrefs = Prefs(appCtx)
                    if ((!curPrefs.otpReceiverNotifyEnabled && !curPrefs.pickupLiveCapsuleEnabled) || curPrefs.serverUrl.isBlank()) {
                        break
                    }
                    // 每 30 秒同步一次云端未取快递，确保两台手机均能自动上岛 / 上胶囊并在任意一端取件后自动消岛
                    val nowMs = System.currentTimeMillis()
                    if (curPrefs.pickupLiveCapsuleEnabled && nowMs - lastPickupSyncMs >= 30_000L) {
                        lastPickupSyncMs = nowMs
                        try {
                            val db = LedgerDbHelper.getInstance(appCtx)
                            val prevUnpickedCodes = db.listLocalPickupCodes().filter { !it.isPicked }.map { it.code }.toSet()
                            val (remotePickups, _) = BackendClient(curPrefs).fetchPickupCodes(includePicked = true, limit = 60)
                            if (remotePickups != null) {
                                val merged = db.replaceSyncedPickupCacheAndMerge(remotePickups)
                                val hasNew = merged.any { !it.isPicked && it.code !in prevUnpickedCodes }
                                LedgerNotificationHelper.syncPickupLiveNotification(appCtx, merged, alertOnNew = hasNew)
                            }
                        } catch (_: Exception) {
                        }
                    }
                    if (!curPrefs.otpReceiverNotifyEnabled) {
                        delay(30_000L)
                        continue
                    }
                    val sinceId = curPrefs.lastHandledOtpId
                    val (status, err) = BackendClient(curPrefs).waitOtpArrival(sinceId = sinceId, timeoutSec = 25)
                    if (status != null) {
                        errorBackoffMs = 3_000L
                        _latestStatus.value = status

                        val latestId = status.latestId
                        if (status.hasNew && latestId.isNotBlank() && latestId != curPrefs.lastHandledOtpId) {
                            val isOwnRealSms = status.latestSourceDevice.equals(curPrefs.deviceName, ignoreCase = true)
                            curPrefs.lastHandledOtpId = latestId
                            // 发件机自己发出的真实短信无需重复弹系统通知（测试按钮带"(测试)"后缀仍会弹出便于单机测试）
                            if (!isOwnRealSms) {
                                LedgerNotificationHelper.showOtpArrivalNotification(
                                    context = appCtx,
                                    otpId = latestId,
                                    sourceDevice = status.latestSourceDevice.ifBlank { "发件机" },
                                    remainingSeconds = status.latestRemainingSeconds.coerceAtLeast(30)
                                )
                            }
                        }
                    } else {
                        // 网络异常或离线时指数退避（最多 15 秒），极省电
                        delay(errorBackoffMs)
                        errorBackoffMs = (errorBackoffMs * 2).coerceAtMost(15_000L)
                    }
                }
            }
        }
    }

    fun restart(context: Context) {
        synchronized(lock) {
            watchJob?.cancel()
            watchJob = null
        }
        ensureRunning(context)
    }
}
