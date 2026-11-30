package com.autoledger.service

import android.content.Context
import com.autoledger.data.BackendClient
import com.autoledger.data.CaptureDebugLog
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.Prefs
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.parser.PickupCodeParser
import java.util.concurrent.Executors

/**
 * 快递取件码三通道捕获与云端同步管线：
 * - 统一承接短信广播（BankSmsReceiver）、短信箱监听（SmsInboxObserver）与短信通知栏（PaymentNotificationListenerService）；
 * - 30 秒内存防重 + 本地 SQLite 24h 防重 + 云端 24h 防重；
 * - 收到短信后先秒级落盘到本地 SQLite（首页立即可见），再异步推送到云端实现多机同步；断网时自动交由 SyncWorker 补传。
 */
object PickupCodePipeline {

    private val executor = Executors.newSingleThreadExecutor()
    private val recentLock = Any()
    private val recentMap = LinkedHashMap<String, Long>()

    fun tryCaptureSms(
        context: Context,
        sender: String,
        body: String,
        receivedAt: Long = System.currentTimeMillis(),
        sourceHint: String = "短信",
        onComplete: (() -> Unit)? = null
    ): Boolean {
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        if (!prefs.watchPickupSms) {
            onComplete?.invoke()
            return false
        }

        val parsedList = PickupCodeParser.parseAll(sender, body)
        if (parsedList.isEmpty()) {
            onComplete?.invoke()
            return false
        }

        val now = System.currentTimeMillis()
        val toProcess = parsedList.filter { item ->
            val key = item.code.trim().uppercase()
            synchronized(recentLock) {
                recentMap.entries.removeIf { now - it.value > 30_000L }
                if (recentMap.containsKey(key)) {
                    false
                } else {
                    recentMap[key] = now
                    true
                }
            }
        }
        if (toProcess.isEmpty()) {
            onComplete?.invoke()
            return false
        }

        executor.execute {
            try {
                val db = LedgerDbHelper.getInstance(appCtx)
                val client = BackendClient(prefs)
                var needRetryLater = false

                for (parsed in toProcess) {
                    val existingLocal = db.findRecentLocalPickupByCode(parsed.code, receivedAt)
                    if (existingLocal != null) {
                        continue
                    }

                    val localSaved = db.insertLocalPickupCode(
                        code = parsed.code,
                        station = parsed.station,
                        carrier = parsed.carrier,
                        rawText = parsed.rawText,
                        sender = parsed.sender,
                        sourceDevice = prefs.deviceName,
                        receivedAt = receivedAt
                    )
                    CaptureDebugLog.add(
                        "取件码",
                        "[$sourceHint] 已记住取件码 ${parsed.code}（${parsed.station.ifBlank { parsed.carrier }}）"
                    )
                    // 立即刷新常驻超级岛 / 状态栏左上角胶囊（不等待网络返回，秒级上岛！）
                    LedgerNotificationHelper.syncPickupLiveNotification(
                        context = appCtx,
                        items = db.listLocalPickupCodes(),
                        alertOnNew = true
                    )

                    val (remote, err) = client.createPickupCode(
                        code = parsed.code,
                        station = parsed.station,
                        carrier = parsed.carrier,
                        rawText = parsed.rawText,
                        sender = parsed.sender,
                        sourceDevice = prefs.deviceName,
                        receivedAt = receivedAt
                    )
                    val lid = localSaved.localId
                    if (remote != null && remote.id > 0L && lid != null) {
                        db.markLocalPickupSynced(lid, remote.id)
                    } else {
                        needRetryLater = true
                        if (!err.isNullOrBlank()) {
                            CaptureDebugLog.add("取件码", "已存本机，云端待联网同步：$err")
                        }
                    }
                }

                if (needRetryLater) {
                    SyncWorker.enqueueNow(appCtx)
                }
            } catch (e: Exception) {
                CaptureDebugLog.add("取件码", "处理取件码异常：${e.message}")
            } finally {
                onComplete?.invoke()
            }
        }
        return true
    }

    /** 补传离线期间捕获或离线切换过已取/未取状态的本地取件码记录 */
    fun syncPendingPickupCodes(context: Context): Boolean {
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        val db = LedgerDbHelper.getInstance(appCtx)
        val client = BackendClient(prefs)
        val pending = db.listPendingLocalPickupCodes(50)
        if (pending.isEmpty()) return true

        var allOk = true
        for ((localId, item) in pending) {
            if (item.id > 0L) {
                // 已存在云端 ID，但状态被离线改过
                val (updated, _) = client.setPickupCodeStatus(item.id, item.isPicked)
                if (updated != null) {
                    db.markLocalPickupSynced(localId, updated.id)
                } else {
                    allOk = false
                }
            } else {
                // 本地新建待上传
                val (created, _) = client.createPickupCode(
                    code = item.code,
                    station = item.station,
                    carrier = item.carrier,
                    rawText = item.rawText,
                    sender = item.sender,
                    sourceDevice = item.sourceDevice.ifBlank { prefs.deviceName },
                    receivedAt = item.receivedAt,
                    note = item.note
                )
                if (created != null && created.id > 0L) {
                    if (item.isPicked && !created.isPicked) {
                        client.setPickupCodeStatus(created.id, true)
                    }
                    db.markLocalPickupSynced(localId, created.id)
                } else {
                    allOk = false
                }
            }
        }
        return allOk
    }
}
