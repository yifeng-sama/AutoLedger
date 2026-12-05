package com.autoledger.service

import android.content.Context
import com.autoledger.data.BackendClient
import com.autoledger.data.ConfirmStatus
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.LocalTransaction
import com.autoledger.data.Prefs
import com.autoledger.data.SyncState
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.parser.BankSmsParser
import com.autoledger.parser.LocalClassifier
import com.autoledger.parser.ParsedPayment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

object CapturePipeline {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val APP_CHANNELS = setOf("wechat", "alipay")

    fun handleCapturedPayment(
        context: Context,
        parsed: ParsedPayment,
        occurredAt: Long = System.currentTimeMillis(),
        allowNotification: Boolean = true
    ) {
        val appContext = context.applicationContext
        val prefs = Prefs(appContext)
        val db = LedgerDbHelper.getInstance(appContext)

        scope.launch {
            // 1. 单机本地防抖与跨渠道合并（如本机微信支付 + 银行动账短信）
            val candidates = db.findRecentCandidates(
                amountCents = parsed.amountCents,
                direction = parsed.direction,
                occurredAt = occurredAt,
                windowMs = 120_000L
            )

            for (cand in candidates) {
                val delta = kotlin.math.abs(cand.occurredAt - occurredAt)
                if (cand.channel == parsed.channel && delta <= 15_000L) {
                    return@launch
                }
                val isAppAndSms = (cand.channel in APP_CHANNELS && BankSmsParser.isSmsChannel(parsed.channel)) ||
                    (BankSmsParser.isSmsChannel(cand.channel) && parsed.channel in APP_CHANNELS)
                if (isAppAndSms) {
                    val appSide = if (parsed.channel in APP_CHANNELS) parsed else null
                    val smsSide = if (BankSmsParser.isSmsChannel(parsed.channel)) parsed else null

                    val newChannel = appSide?.channel ?: cand.channel
                    val card4 = smsSide?.cardLast4?.ifBlank { cand.cardLast4 } ?: cand.cardLast4
                    val bankTag = BankSmsParser.bankShortLabel(smsSide?.channel ?: cand.channel)
                    val appLabel = if (newChannel == "wechat") "微信" else "支付宝"
                    val mergedPm = if (card4.isNotBlank()) "$appLabel · $bankTag($card4)" else "$appLabel · $bankTag"
                    val betterMerchant = when {
                        !LocalClassifier.isGenericMerchant(parsed.merchant) && LocalClassifier.isGenericMerchant(cand.merchant) -> parsed.merchant
                        !LocalClassifier.isGenericMerchant(cand.merchant) -> cand.merchant
                        else -> parsed.merchant.ifBlank { cand.merchant }
                    }

                    val nextSyncState = when {
                        cand.serverId == null && (cand.syncState == SyncState.PENDING || cand.syncState == SyncState.AWAITING_CONFIRM) -> SyncState.PENDING
                        else -> SyncState.PENDING_UPDATE
                    }

                    val mergedOwner = if (cand.owner == "custody" || parsed.owner == "custody") "custody" else "me"
                    val mergedTx = cand.copy(
                        channel = newChannel,
                        paymentMethod = mergedPm,
                        cardLast4 = card4,
                        merchant = betterMerchant,
                        owner = mergedOwner,
                        syncState = nextSyncState,
                        updatedAt = System.currentTimeMillis()
                    )
                    db.update(mergedTx)
                    // 立即将融合后的信息同步至云端（待确认仍保留在云端待确认队列，已确认则更新正式账单）
                    SyncWorker.syncImmediateOrEnqueue(appContext, mergedTx.clientEventId)
                    if (allowNotification && mergedTx.confirmStatus == ConfirmStatus.PENDING) {
                        LedgerNotificationHelper.showCapturedNotification(
                            appContext,
                            mergedTx,
                            statusHint = "已自动合并银行卡动账（$mergedPm）· 云端待确认"
                        )
                    }
                    return@launch
                }
            }

            // 2. 本地 0ms 推断默认分类与花销目的，并标记为「云端待确认」（不再等待 3 分钟缓冲）
            val (initCat, initPurpose, initSource) = LocalClassifier.classify(
                db = db,
                merchant = parsed.merchant,
                direction = parsed.direction,
                occurredAt = occurredAt,
                rawText = parsed.rawText
            )

            val eventId = "${prefs.deviceName.lowercase()}-${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val tx = LocalTransaction(
                clientEventId = eventId,
                occurredAt = occurredAt,
                amountCents = parsed.amountCents,
                direction = parsed.direction,
                channel = parsed.channel,
                paymentMethod = parsed.paymentMethod,
                cardLast4 = parsed.cardLast4,
                merchant = parsed.merchant,
                category = initCat,
                purpose = initPurpose,
                purposeSource = initSource,
                deviceName = prefs.deviceName,
                rawText = parsed.rawText,
                owner = parsed.owner,
                confirmStatus = ConfirmStatus.PENDING,
                syncState = SyncState.PENDING
            )
            db.insert(tx)

            // 3. 立刻弹出横幅通知：【确认无误】【修改目的】【误记撤销】
            if (allowNotification) {
                LedgerNotificationHelper.showCapturedNotification(appContext, tx)
            }

            // 4. 零缓冲直接上传云端待确认队列（确认完毕后再正式合并入账本；离线时自动交由 WorkManager 联网补传）
            SyncWorker.syncImmediateOrEnqueue(appContext, tx.clientEventId)

            // 5. 若本机开启了大模型 API 且未命中商户历史记忆，异步补充推断并在用户尚未确认时同步更新云端待确认项与通知
            if (prefs.llmEnabled && initSource == "auto" && !LocalClassifier.isGenericMerchant(tx.merchant)) {
                val client = BackendClient(prefs)
                val llmRes = client.classifyViaLlm(
                    merchant = tx.merchant,
                    amountCents = tx.amountCents,
                    direction = tx.direction,
                    channel = tx.channel,
                    occurredAt = tx.occurredAt
                )
                if (llmRes != null) {
                    val latest = db.findByClientEventId(tx.clientEventId)
                    if (latest != null && latest.confirmStatus == ConfirmStatus.PENDING && latest.purposeSource == "auto" && !latest.isDeleted) {
                        val nextState = if (latest.serverId == null && latest.syncState == SyncState.PENDING) {
                            SyncState.PENDING
                        } else {
                            SyncState.PENDING_UPDATE
                        }
                        val updated = latest.copy(
                            category = llmRes.first,
                            purpose = llmRes.second,
                            purposeSource = "ai",
                            syncState = nextState,
                            updatedAt = System.currentTimeMillis()
                        )
                        db.update(updated)
                        SyncWorker.syncImmediateOrEnqueue(appContext, updated.clientEventId)
                        if (allowNotification) {
                            LedgerNotificationHelper.showCapturedNotification(appContext, updated, statusHint = "AI 已推断目的 · 云端待确认")
                        }
                    }
                }
            }
        }
    }
}
