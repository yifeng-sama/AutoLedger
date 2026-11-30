package com.autoledger.service

import android.content.Context
import com.autoledger.data.BackendClient
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.LocalTransaction
import com.autoledger.data.Prefs
import com.autoledger.data.SyncState
import com.autoledger.notification.LedgerNotificationHelper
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
    private val SMS_CHANNELS = setOf("sms_icbc", "sms_cmb")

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
                val isAppAndSms = (cand.channel in APP_CHANNELS && parsed.channel in SMS_CHANNELS) ||
                    (cand.channel in SMS_CHANNELS && parsed.channel in APP_CHANNELS)
                if (isAppAndSms) {
                    val appSide = if (parsed.channel in APP_CHANNELS) parsed else null
                    val smsSide = if (parsed.channel in SMS_CHANNELS) parsed else null

                    val newChannel = appSide?.channel ?: cand.channel
                    val card4 = smsSide?.cardLast4?.ifBlank { cand.cardLast4 } ?: cand.cardLast4
                    val bankTag = when (smsSide?.channel ?: cand.channel) {
                        "sms_icbc" -> "工行"
                        "sms_cmb" -> "招行"
                        else -> "银行卡"
                    }
                    val appLabel = if (newChannel == "wechat") "微信" else "支付宝"
                    val mergedPm = if (card4.isNotBlank()) "$appLabel · $bankTag($card4)" else "$appLabel · $bankTag"
                    val betterMerchant = when {
                        !LocalClassifier.isGenericMerchant(parsed.merchant) && LocalClassifier.isGenericMerchant(cand.merchant) -> parsed.merchant
                        !LocalClassifier.isGenericMerchant(cand.merchant) -> cand.merchant
                        else -> parsed.merchant.ifBlank { cand.merchant }
                    }

                    val nextSyncState = when (cand.syncState) {
                        SyncState.AWAITING_CONFIRM -> SyncState.AWAITING_CONFIRM
                        SyncState.PENDING -> SyncState.PENDING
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
                    if (allowNotification && mergedTx.syncState == SyncState.AWAITING_CONFIRM) {
                        LedgerNotificationHelper.showCapturedNotification(
                            appContext,
                            mergedTx,
                            statusHint = "已自动合并银行卡动账（$mergedPm）"
                        )
                    } else if (mergedTx.syncState != SyncState.AWAITING_CONFIRM) {
                        SyncWorker.enqueueNow(appContext)
                    }
                    return@launch
                }
            }

            // 2. 本地 0ms 推断默认分类与花销目的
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
                syncState = SyncState.AWAITING_CONFIRM
            )
            db.insert(tx)

            // 3. 立刻弹出横幅通知：【确认无误】【修改目的】【误记撤销】
            if (allowNotification) {
                LedgerNotificationHelper.showCapturedNotification(appContext, tx)
            }

            // 4. 预约 3 分钟防漏记兜底上传（若用户点“确认无误”或“修改目的”会提前直接上传并删通知；点“误记撤销”则不会上传）
            SyncWorker.enqueueDelayedAutoConfirm(appContext)

            // 5. 若本机开启了大模型 API 且未命中商户历史记忆，异步补充推断并在用户尚未处理通知时刷新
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
                    if (latest != null && latest.syncState == SyncState.AWAITING_CONFIRM && !latest.isDeleted) {
                        val updated = latest.copy(
                            category = llmRes.first,
                            purpose = llmRes.second,
                            purposeSource = "ai",
                            updatedAt = System.currentTimeMillis()
                        )
                        db.update(updated)
                        if (allowNotification) {
                            LedgerNotificationHelper.showCapturedNotification(appContext, updated, statusHint = "AI 已推断目的")
                        }
                    }
                }
            }
        }
    }
}
