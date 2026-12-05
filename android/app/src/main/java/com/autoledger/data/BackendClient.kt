package com.autoledger.data

import kotlinx.coroutines.runBlocking
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class IngestApiResult(
    val ok: Boolean,
    val merged: Boolean = false,
    val serverId: Long? = null,
    val serverCategory: String? = null,
    val serverPurpose: String? = null,
    val serverPaymentMethod: String? = null,
    val serverMerchant: String? = null,
    val serverConfirmStatus: String? = null,
    val subscriptionUpdated: SubCalibratedInfo? = null,
    val error: String? = null
)

class BackendClient(private val prefs: Prefs) {

    private val cryptoInterceptor = TransportCryptoInterceptor(prefs)

    private val client = sharedBaseClient.newBuilder()
        .addInterceptor(cryptoInterceptor)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    private val visionClient = sharedBaseClient.newBuilder()
        .addInterceptor(cryptoInterceptor)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(18, TimeUnit.SECONDS)
        .build()

    private val otpLongPollClient = sharedBaseClient.newBuilder()
        .addInterceptor(cryptoInterceptor)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun baseUrl(): String = prefs.serverUrl.trim().trimEnd('/')

    private fun authBuilder(url: String): Request.Builder =
        Request.Builder().url(url).header("Authorization", "Bearer ${prefs.activeBearerToken()}")

    /**
     * 当当前保存的服务器 IP 因路由器动态分配 IP 变化而失联时，自动尝试：
     * 1) 备用 mDNS 域名 (如 http://your-host.local:8765)
     * 2) 当前 Wi-Fi 所在 /24 网段并发寻址 (20秒冷却，不耗电)
     * 一旦找到立刻自动更新 prefs.serverUrl 并返回新地址！
     */
    private fun tryRecoverServerUrl(forceScan: Boolean = false): String? {
        val current = baseUrl()
        // 云端公网域名 / HTTPS 托管模式：绝不浪费时间扫描局域网 /24，仅按需尝试备用地址！
        if (!isPrivateLanUrl(current) && !forceScan) {
            val fb = prefs.fallbackServerUrl.trim().trimEnd('/')
            if (fb.isNotBlank() && fb != current && LanDiscovery.probeHealth(fb)) {
                CaptureDebugLog.add("网络", "主云端暂不可达，临时切至备用地址：$fb")
                return fb
            }
            return null
        }
        if (!prefs.autoDiscoverLan && !forceScan) return null
        val now = System.currentTimeMillis()
        val prev = lastDiscoveryTime.get()
        if (!forceScan && (now - prev < 20_000L || !lastDiscoveryTime.compareAndSet(prev, now))) {
            val fb = prefs.fallbackServerUrl.trim().trimEnd('/')
            if (fb.isNotBlank() && fb != current && LanDiscovery.probeHealth(fb)) {
                prefs.serverUrl = fb
                CaptureDebugLog.add("网络", "已自动切换到备用地址：$fb")
                return fb
            }
            return null
        }
        if (forceScan) lastDiscoveryTime.set(now)
        val candidates = listOfNotNull(prefs.fallbackServerUrl.takeIf { it.isNotBlank() })
            .filter { it.trimEnd('/') != current }
        val found = runBlocking {
            LanDiscovery.discoverServerUrl(port = 8765, candidateUrls = candidates)
        }
        if (!found.isNullOrBlank()) {
            prefs.serverUrl = found
            CaptureDebugLog.add("网络", "IP漂移自愈成功！已更新为：$found")
        }
        return found
    }

    private inline fun <T> executeWithAutoFailover(
        block: (activeBaseUrl: String) -> T
    ): T {
        val primary = baseUrl()
        return try {
            block(primary)
        } catch (e: IOException) {
            CaptureDebugLog.add("网络", "连接 $primary 失败(${e.javaClass.simpleName})，尝试自动寻址...")
            val recovered = tryRecoverServerUrl(forceScan = false)
            if (recovered != null && recovered != primary) {
                block(recovered)
            } else {
                throw e
            }
        }
    }

    fun testConnection(): Pair<Boolean, String> {
        var base = baseUrl()
        if (base.isBlank()) return false to "请先填写后端服务器地址"
        return try {
            var healthBody = ""
            val healthOk = try {
                client.newCall(Request.Builder().url("$base/health").get().build()).execute().use {
                    healthBody = it.body?.string().orEmpty()
                    it.isSuccessful
                }
            } catch (_: IOException) {
                false
            }
            if (!healthOk) {
                val recovered = if (isPrivateLanUrl(base)) tryRecoverServerUrl(forceScan = true) else null
                if (recovered != null) {
                    base = recovered
                } else {
                    return false to "无法连接 $base（如为云服务器，请确认已放行 TCP 8765 端口）"
                }
            }
            val serverReqEnc = try {
                JSONObject(healthBody).optBoolean("encrypted_transport_required", false)
            } catch (_: Exception) {
                false
            }
            if (serverReqEnc && (!prefs.transportEncryptionEnabled || prefs.transportSecret.isBlank())) {
                return false to "云服务器已强制开启 AES-256-GCM 传输加密！请开启「账单全链路加密」并填入云端 TRANSPORT_SECRET"
            }

            val req2 = authBuilder("$base/api/auth/me").get().build()
            client.newCall(req2).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val cipherHeader = resp.header("X-AutoLedger-Encrypted").orEmpty()
                val encryptedOk = cipherHeader.isNotBlank()
                when (resp.code) {
                    200 -> {
                        val uName = try {
                            JSONObject(raw).optJSONObject("user")?.optString("display_name", "")
                        } catch (_: Exception) {
                            ""
                        }.orEmpty()
                        val who = if (uName.isNotBlank()) "（当前账号：$uName）" else ""
                        val encTag = when {
                            cipherHeader.contains("PQ-v2") -> "🔒 后量子混合加密 v2 (ML-KEM-768+X25519) 已生效 · "
                            encryptedOk -> "🔒 AES-256-GCM 传输加密已生效 · "
                            else -> ""
                        }
                        true to "${encTag}连接与账号认证全部通过！$who\n地址：$base"
                    }
                    400 -> false to extractErrorDetail(raw, 400)
                    401 -> false to "已连通 $base，但账号登录已失效或 API_TOKEN 不正确"
                    426 -> false to extractErrorDetail(raw, 426)
                    else -> false to "接口返回 HTTP ${resp.code}: ${extractErrorDetail(raw, resp.code)}"
                }
            }
        } catch (e: Exception) {
            false to "无法连接：${e.message}"
        }
    }

    fun ingest(tx: LocalTransaction): IngestApiResult {
        if (baseUrl().isBlank()) return IngestApiResult(false, error = "未配置服务器地址")

        val bodyObj = JSONObject().apply {
            put("client_event_id", tx.clientEventId)
            put("occurred_at", tx.occurredAt)
            put("amount_cents", tx.amountCents)
            put("direction", tx.direction)
            put("channel", tx.channel)
            put("payment_method", tx.paymentMethod)
            put("card_last4", tx.cardLast4)
            put("merchant", tx.merchant)
            put("category", tx.category)
            put("purpose", tx.purpose)
            put("purpose_source", tx.purposeSource)
            put("device_name", tx.deviceName.ifBlank { prefs.deviceName })
            put("raw_text", tx.rawText.take(400))
            put("owner", tx.owner)
            put("tx_kind", tx.txKind)
            put("reimburse_status", tx.reimburseStatus)
            put("reimburse_amount_cents", tx.reimburseAmountCents)
            put("reimburse_note", tx.reimburseNote)
            put("aa_total_people", tx.aaTotalPeople)
            put("aa_include_self", tx.aaIncludeSelf)
            put("aa_settled_people", tx.aaSettledPeople)
            put("aa_settled_cents", tx.aaSettledCents)
            put("confirm_status", tx.confirmStatus)
        }
        val payloadStr = bodyObj.toString()

        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions")
                    .post(payloadStr.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        CaptureDebugLog.add("同步", "上传失败 HTTP ${resp.code}")
                        return@executeWithAutoFailover IngestApiResult(false, error = "HTTP ${resp.code}: $raw")
                    }
                    val json = JSONObject(raw)
                    val merged = json.optBoolean("merged", false)
                    val txJson = json.optJSONObject("transaction")
                    val subUpdObj = json.optJSONObject("subscription_updated")
                    val subUpdated = subUpdObj?.let {
                        SubCalibratedInfo(
                            subscriptionId = it.optLong("subscription_id"),
                            name = it.optString("name"),
                            oldAmountCents = it.optLong("old_amount_cents", 0L),
                            newAmountCents = it.optLong("new_amount_cents", 0L),
                            wasEstimated = it.optBoolean("was_estimated", false),
                            newExpireDate = it.optString("new_expire_date", "")
                        )
                    }
                    CaptureDebugLog.add("同步", "上传成功 ¥${tx.formattedAmount()} (${tx.confirmStatus}) -> $activeBase")
                    IngestApiResult(
                        ok = true,
                        merged = merged,
                        serverId = txJson?.optLong("id"),
                        serverCategory = txJson?.optString("category"),
                        serverPurpose = txJson?.optString("purpose"),
                        serverPaymentMethod = txJson?.optString("payment_method"),
                        serverMerchant = txJson?.optString("merchant"),
                        serverConfirmStatus = txJson?.optString("confirm_status")?.takeIf { it.isNotBlank() },
                        subscriptionUpdated = subUpdated
                    )
                }
            }
        } catch (e: Exception) {
            CaptureDebugLog.add("同步", "上传异常：${e.message}")
            IngestApiResult(false, error = e.message)
        }
    }

    fun patchPurpose(tx: LocalTransaction): Boolean {
        if (baseUrl().isBlank()) return false

        val bodyObj = JSONObject().apply {
            put("purpose", tx.purpose)
            put("purpose_source", tx.purposeSource)
            put("category", tx.category)
            put("owner", tx.owner)
            put("tx_kind", tx.txKind)
            put("reimburse_status", tx.reimburseStatus)
            put("reimburse_amount_cents", tx.reimburseAmountCents)
            put("reimburse_note", tx.reimburseNote)
            put("aa_total_people", tx.aaTotalPeople)
            put("aa_include_self", tx.aaIncludeSelf)
            put("aa_settled_people", tx.aaSettledPeople)
            put("aa_settled_cents", tx.aaSettledCents)
            put("confirm_status", tx.confirmStatus)
            if (tx.amountCents > 0L) put("amount_cents", tx.amountCents)
            if (tx.occurredAt > 0L) put("occurred_at", tx.occurredAt)
            if (tx.merchant.isNotBlank()) put("merchant", tx.merchant)
            if (tx.paymentMethod.isNotBlank()) put("payment_method", tx.paymentMethod)
        }
        val payloadStr = bodyObj.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions/by-client/${tx.clientEventId}")
                    .patch(payloadStr.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) true
                    else if (resp.code == 404) ingest(tx).ok
                    else false
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 按 clientEventId 确认云端待确认账单并合并入正式账本（若云端尚未落库则自动回退直传确认） */
    fun confirmByClient(tx: LocalTransaction): IngestApiResult {
        if (baseUrl().isBlank()) return IngestApiResult(false, error = "未配置服务器地址")

        val bodyObj = JSONObject().apply {
            put("purpose", tx.purpose)
            put("purpose_source", tx.purposeSource)
            put("category", tx.category)
            put("owner", tx.owner)
            put("tx_kind", tx.txKind)
            put("reimburse_status", tx.reimburseStatus)
            put("reimburse_amount_cents", tx.reimburseAmountCents)
            put("reimburse_note", tx.reimburseNote)
            put("aa_total_people", tx.aaTotalPeople)
            put("aa_include_self", tx.aaIncludeSelf)
            if (tx.amountCents > 0L) put("amount_cents", tx.amountCents)
            if (tx.occurredAt > 0L) put("occurred_at", tx.occurredAt)
            if (tx.merchant.isNotBlank()) put("merchant", tx.merchant)
            if (tx.paymentMethod.isNotBlank()) put("payment_method", tx.paymentMethod)
        }
        val payloadStr = bodyObj.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions/by-client/${tx.clientEventId}/confirm")
                    .post(payloadStr.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 404) {
                        return@executeWithAutoFailover ingest(tx.copy(confirmStatus = ConfirmStatus.CONFIRMED))
                    }
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@executeWithAutoFailover IngestApiResult(false, error = "HTTP ${resp.code}: $raw")
                    }
                    val json = JSONObject(raw)
                    val txJson = json.optJSONObject("transaction")
                    val subUpdObj = json.optJSONObject("subscription_updated")
                    val subUpdated = subUpdObj?.let {
                        SubCalibratedInfo(
                            subscriptionId = it.optLong("subscription_id"),
                            name = it.optString("name"),
                            oldAmountCents = it.optLong("old_amount_cents", 0L),
                            newAmountCents = it.optLong("new_amount_cents", 0L),
                            wasEstimated = it.optBoolean("was_estimated", false),
                            newExpireDate = it.optString("new_expire_date", "")
                        )
                    }
                    IngestApiResult(
                        ok = true,
                        serverId = txJson?.optLong("id"),
                        serverCategory = txJson?.optString("category"),
                        serverPurpose = txJson?.optString("purpose"),
                        serverPaymentMethod = txJson?.optString("payment_method"),
                        serverMerchant = txJson?.optString("merchant"),
                        serverConfirmStatus = ConfirmStatus.CONFIRMED,
                        subscriptionUpdated = subUpdated
                    )
                }
            }
        } catch (e: Exception) {
            IngestApiResult(false, error = e.message)
        }
    }

    /** 按云端账单 ID 确认待确认账单入账（可同时附带修改后的金额/商户/时间/目的/分类/归属/报销信息） */
    fun confirmServerTransaction(
        txId: Long,
        purpose: String? = null,
        category: String? = null,
        owner: String? = null,
        reimburseStatus: String? = null,
        reimburseAmountCents: Long? = null,
        reimburseNote: String? = null,
        amountCents: Long? = null,
        merchant: String? = null,
        occurredAt: Long? = null,
        aaTotalPeople: Int? = null,
        aaIncludeSelf: Boolean? = null
    ): Pair<Boolean, SubCalibratedInfo?> {
        if (baseUrl().isBlank()) return false to null
        val body = JSONObject().apply {
            if (purpose != null) {
                put("purpose", purpose)
                put("purpose_source", "user")
            }
            if (!category.isNullOrBlank()) put("category", category)
            if (!owner.isNullOrBlank()) put("owner", owner)
            if (!reimburseStatus.isNullOrBlank()) put("reimburse_status", reimburseStatus)
            if (reimburseAmountCents != null) put("reimburse_amount_cents", reimburseAmountCents)
            if (reimburseNote != null) put("reimburse_note", reimburseNote)
            if (amountCents != null && amountCents > 0L) put("amount_cents", amountCents)
            if (merchant != null) put("merchant", merchant)
            if (occurredAt != null && occurredAt > 0L) put("occurred_at", occurredAt)
            if (aaTotalPeople != null) put("aa_total_people", aaTotalPeople)
            if (aaIncludeSelf != null) put("aa_include_self", aaIncludeSelf)
        }
        val payloadStr = body.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions/$txId/confirm")
                    .post(payloadStr.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover false to null
                    val raw = resp.body?.string().orEmpty()
                    val subUpd = runCatching {
                        JSONObject(raw).optJSONObject("subscription_updated")?.let {
                            SubCalibratedInfo(
                                subscriptionId = it.optLong("subscription_id"),
                                name = it.optString("name"),
                                oldAmountCents = it.optLong("old_amount_cents", 0L),
                                newAmountCents = it.optLong("new_amount_cents", 0L),
                                wasEstimated = it.optBoolean("was_estimated", false),
                                newExpireDate = it.optString("new_expire_date", "")
                            )
                        }
                    }.getOrNull()
                    true to subUpd
                }
            }
        } catch (_: Exception) {
            false to null
        }
    }

    /** 批量确认云端待确认账单并合并入正式账本 */
    fun confirmBatchTransactions(txIds: List<Long>? = null, owner: String? = null): Pair<Boolean, Int> {
        if (baseUrl().isBlank()) return false to 0
        val body = JSONObject().apply {
            if (txIds != null) {
                val arr = JSONArray()
                txIds.forEach { arr.put(it) }
                put("tx_ids", arr)
            }
            if (!owner.isNullOrBlank()) put("owner", owner)
        }
        val payloadStr = body.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions/confirm-batch")
                    .post(payloadStr.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover false to 0
                    val cnt = runCatching {
                        JSONObject(resp.body?.string().orEmpty()).optInt("confirmed_count", 0)
                    }.getOrDefault(0)
                    true to cnt
                }
            }
        } catch (_: Exception) {
            false to 0
        }
    }

    fun deleteByClientId(clientEventId: String): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions/by-client/$clientEventId").delete().build()
                client.newCall(req).execute().use { resp -> resp.isSuccessful || resp.code == 404 }
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 拉取全设备月度总览（带自动 IP 漂移寻址自愈） */
    fun fetchMonthlyOverview(ym: String, owner: String): Triple<MonthlyOverviewData?, String?, String?> {
        if (baseUrl().isBlank()) return Triple(null, null, "未配置服务器地址")
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/monthly-overview?ym=$ym&owner=$owner").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover Triple(null, null, "HTTP ${resp.code}")
                    val parsed = OverviewParser.parseOverviewJson(raw, fromCache = false)
                    Triple(parsed, raw, null)
                }
            }
        } catch (e: Exception) {
            Triple(null, null, e.message ?: "连接失败")
        }
    }

    /** 跨月全局搜索已确认账单（商户/目的/支付方式/备注，支持按账本与渠道筛选） */
    fun searchTransactions(
        keyword: String,
        owner: String? = null,
        channel: String? = null,
        limit: Int = 120
    ): Triple<List<ServerTransactionItem>?, Int, String?> {
        if (baseUrl().isBlank()) return Triple(null, 0, "未配置服务器地址")
        val qParts = mutableListOf("limit=$limit", "confirm_status=confirmed")
        val kw = keyword.trim()
        if (kw.isNotEmpty()) {
            qParts.add("keyword=${java.net.URLEncoder.encode(kw, "UTF-8")}")
        }
        if (owner == "me" || owner == "custody") {
            qParts.add("owner=$owner")
        }
        if (!channel.isNullOrBlank()) {
            qParts.add("channel=${java.net.URLEncoder.encode(channel, "UTF-8")}")
        }
        val queryStr = qParts.joinToString("&")
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions?$queryStr").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover Triple(null, 0, "HTTP ${resp.code}")
                    val obj = JSONObject(raw)
                    val total = obj.optInt("total", 0)
                    val arr = obj.optJSONArray("items")
                    val list = buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                add(OverviewParser.parseServerTransactionJson(arr.getJSONObject(i)))
                            }
                        }
                    }
                    Triple(list, total, null)
                }
            }
        } catch (e: Exception) {
            Triple(null, 0, e.message ?: "搜索失败")
        }
    }

    /** 查询云端待确认入账数量与金额（用于晚间防积压轻提醒） */
    fun fetchPendingConfirmSummary(): Triple<Int, Long, String?> {
        if (baseUrl().isBlank()) return Triple(0, 0L, "未配置服务器地址")
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions/pending-confirm").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover Triple(0, 0L, "HTTP ${resp.code}")
                    val obj = JSONObject(raw)
                    Triple(obj.optInt("count", 0), obj.optLong("total_cents", 0L), null)
                }
            }
        } catch (e: Exception) {
            Triple(0, 0L, e.message)
        }
    }

    /** 拉取近半年 / 近一年多月收支趋势与累计排行 */
    fun fetchMultiMonthTrend(months: Int = 6, endYm: String, owner: String = "me"): Pair<MultiMonthTrendData?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/multi-month-trend?months=$months&end_ym=$endYm&owner=$owner")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to "HTTP ${resp.code}"
                    OverviewParser.parseMultiMonthTrendJson(JSONObject(raw)) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "加载趋势失败")
        }
    }

    fun updateServerTransaction(
        txId: Long,
        purpose: String,
        category: String,
        owner: String,
        reimburseStatus: String,
        reimburseAmountCents: Long,
        reimburseNote: String = "",
        amountCents: Long? = null,
        merchant: String? = null,
        occurredAt: Long? = null,
        aaTotalPeople: Int? = null,
        aaIncludeSelf: Boolean? = null
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            put("purpose", purpose)
            put("purpose_source", "user")
            put("category", category)
            put("owner", owner)
            put("reimburse_status", reimburseStatus)
            put("reimburse_amount_cents", reimburseAmountCents)
            put("reimburse_note", reimburseNote)
            if (amountCents != null && amountCents > 0L) put("amount_cents", amountCents)
            if (merchant != null) put("merchant", merchant)
            if (occurredAt != null && occurredAt > 0L) put("occurred_at", occurredAt)
            if (aaTotalPeople != null) put("aa_total_people", aaTotalPeople)
            if (aaIncludeSelf != null) put("aa_include_self", aaIncludeSelf)
        }
        val payloadStr = body.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions/$txId")
                    .patch(payloadStr.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun deleteServerTransaction(txId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions/$txId").delete().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun settleReimburse(
        txId: Long,
        settlePeople: Int? = null,
        settleAmountCents: Long? = null
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            if (settlePeople != null && settlePeople > 0) put("settle_people", settlePeople)
            if (settleAmountCents != null && settleAmountCents > 0L) put("settle_amount_cents", settleAmountCents)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/transactions/$txId/reimburse/settle")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 批量核销报销 / AA 待收款账单，返回 (ok, settledCount, totalSettledCents) */
    fun settleReimburseBatch(txIds: List<Long>): Triple<Boolean, Int, Long> {
        if (baseUrl().isBlank() || txIds.isEmpty()) return Triple(false, 0, 0L)
        val arr = JSONArray()
        txIds.distinct().forEach { arr.put(it) }
        val payloadStr = JSONObject().put("tx_ids", arr).toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/reimburse/settle-batch")
                    .post(payloadStr.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover Triple(false, 0, 0L)
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    Triple(
                        true,
                        obj.optInt("settled_count", 0),
                        obj.optLong("total_settled_cents", 0L)
                    )
                }
            }
        } catch (_: Exception) {
            Triple(false, 0, 0L)
        }
    }

    /** 拉取云端商户自动分类记忆列表 */
    fun fetchMerchantMemories(): Pair<List<MerchantMemoryItem>?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/memories").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to "HTTP ${resp.code}"
                    val arr = JSONObject(raw).optJSONArray("items")
                    val list = buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val o = arr.getJSONObject(i)
                                add(
                                    MerchantMemoryItem(
                                        merchantKey = o.optString("merchant_key"),
                                        category = o.optString("category", "其他"),
                                        purpose = o.optString("purpose", ""),
                                        hitCount = o.optInt("hit_count", 1),
                                        updatedAt = o.optLong("updated_at", 0L)
                                    )
                                )
                            }
                        }
                    }
                    list to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "加载失败")
        }
    }

    /** 新增或修改单条云端商户自动分类记忆 */
    fun upsertMerchantMemory(merchantKey: String, category: String, purpose: String): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            put("merchant_key", merchantKey.trim())
            put("category", category.trim().ifEmpty { "其他" })
            put("purpose", purpose.trim())
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/memories")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 删除单条云端商户自动分类记忆 */
    fun deleteMerchantMemory(merchantKey: String): Boolean {
        if (baseUrl().isBlank()) return false
        val encoded = java.net.URLEncoder.encode(merchantKey.trim().lowercase(), "UTF-8").replace("+", "%20")
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/memories/$encoded").delete().build()
                client.newCall(req).execute().use { it.isSuccessful || it.code == 404 }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun updateBudgetAndCustody(monthlyBudgetCents: Long? = null, custodyName: String? = null): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            if (monthlyBudgetCents != null) put("monthly_budget_cents", monthlyBudgetCents)
            if (!custodyName.isNullOrBlank()) put("custody_name", custodyName.trim())
        }
        val payloadStr = body.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/settings")
                    .put(payloadStr.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun updateMyBalance(balanceCents: Long? = null, resetToAuto: Boolean = false): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            if (resetToAuto) {
                put("my_balance_reset", true)
            } else if (balanceCents != null) {
                put("my_balance_cents", balanceCents)
            }
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/settings")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun fetchRecurringRules(): Pair<List<RecurringRuleItem>?, String?> {
        val base = baseUrl()
        if (base.isBlank()) return null to "未配置服务器地址"
        return try {
            val req = authBuilder("$base/api/recurring").get().build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return null to "HTTP ${resp.code}"
                val arr = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                val out = mutableListOf<RecurringRuleItem>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out.add(
                        RecurringRuleItem(
                            id = o.optLong("id"),
                            name = o.optString("name"),
                            amountCents = o.optLong("amount_cents"),
                            direction = o.optString("direction", "expense"),
                            category = o.optString("category", "居家"),
                            owner = o.optString("owner", "me"),
                            dayOfMonth = o.optInt("day_of_month", 1),
                            paymentMethod = o.optString("payment_method", "固定账单"),
                            enabled = o.optBoolean("enabled", true),
                            lastRunYm = o.optString("last_run_ym", "")
                        )
                    )
                }
                out to null
            }
        } catch (e: Exception) {
            null to (e.message ?: "连接失败")
        }
    }

    fun createRecurringRule(
        name: String,
        amountCents: Long,
        dayOfMonth: Int,
        category: String,
        owner: String
    ): Boolean {
        val base = baseUrl()
        if (base.isBlank()) return false
        val body = JSONObject().apply {
            put("name", name)
            put("amount_cents", amountCents)
            put("day_of_month", dayOfMonth)
            put("category", category)
            put("owner", owner)
            put("enabled", true)
        }
        return try {
            val req = authBuilder("$base/api/recurring")
                .post(body.toString().toRequestBody(jsonType))
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    fun toggleRecurringRule(ruleId: Long, enabled: Boolean): Boolean {
        val base = baseUrl()
        if (base.isBlank()) return false
        val body = JSONObject().put("enabled", enabled)
        return try {
            val req = authBuilder("$base/api/recurring/$ruleId")
                .put(body.toString().toRequestBody(jsonType))
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    fun deleteRecurringRule(ruleId: Long): Boolean {
        val base = baseUrl()
        if (base.isBlank()) return false
        return try {
            val req = authBuilder("$base/api/recurring/$ruleId").delete().build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    fun triggerRecurringRule(ruleId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/recurring/$ruleId/trigger")
                    .post("{}".toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun fetchSubscriptions(): Pair<List<SubscriptionItem>?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/subscriptions").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to "HTTP ${resp.code}"
                    val arr = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                    val out = mutableListOf<SubscriptionItem>()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val autoRenew = o.optBoolean("auto_renew", true)
                        val renewMode = o.optString("renew_mode", if (autoRenew) "auto" else "manual")
                        out.add(
                            SubscriptionItem(
                                id = o.optLong("id"),
                                name = o.optString("name"),
                                amountCents = o.optLong("amount_cents", 0L),
                                billingCycle = o.optString("billing_cycle", "monthly"),
                                expireDate = o.optString("expire_date", ""),
                                autoRenew = renewMode == "auto",
                                renewMode = renewMode,
                                planRenew = o.optBoolean("plan_renew", renewMode == "auto"),
                                priceEstimated = o.optBoolean("price_estimated", false),
                                priceSource = o.optString("price_source", ""),
                                lastActualAmountCents = o.optLong("last_actual_amount_cents", 0L),
                                remindDaysBefore = o.optInt("remind_days_before", 5),
                                category = o.optString("category", "娱乐"),
                                owner = o.optString("owner", "me"),
                                note = o.optString("note", ""),
                                enabled = o.optBoolean("enabled", true),
                                daysLeft = o.optInt("days_left", 999),
                                isDueSoon = o.optBoolean("is_due_soon", false),
                                isExpired = o.optBoolean("is_expired", false)
                            )
                        )
                    }
                    out to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "连接失败")
        }
    }

    fun createSubscription(
        name: String,
        amountCents: Long,
        billingCycle: String,
        expireDate: String,
        autoRenew: Boolean,
        renewMode: String = if (autoRenew) "auto" else "manual",
        planRenew: Boolean = autoRenew,
        priceEstimated: Boolean = false,
        priceSource: String = "",
        remindDaysBefore: Int,
        category: String,
        owner: String,
        note: String
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            put("name", name)
            put("amount_cents", amountCents)
            put("billing_cycle", billingCycle)
            put("expire_date", expireDate)
            put("auto_renew", renewMode == "auto")
            put("renew_mode", renewMode)
            put("plan_renew", planRenew)
            put("price_estimated", priceEstimated)
            put("price_source", priceSource)
            put("remind_days_before", remindDaysBefore)
            put("category", category)
            put("owner", owner)
            put("note", note)
            put("enabled", true)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/subscriptions")
                    .post(body.toRequestBody(jsonType))
                    .build()
                visionClient.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun updateSubscription(
        subId: Long,
        name: String? = null,
        amountCents: Long? = null,
        billingCycle: String? = null,
        expireDate: String? = null,
        autoRenew: Boolean? = null,
        renewMode: String? = null,
        planRenew: Boolean? = null,
        priceEstimated: Boolean? = null,
        priceSource: String? = null,
        remindDaysBefore: Int? = null,
        category: String? = null,
        owner: String? = null,
        note: String? = null,
        enabled: Boolean? = null
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            if (name != null) put("name", name)
            if (amountCents != null) put("amount_cents", amountCents)
            if (billingCycle != null) put("billing_cycle", billingCycle)
            if (expireDate != null) put("expire_date", expireDate)
            if (autoRenew != null) put("auto_renew", autoRenew)
            if (renewMode != null) put("renew_mode", renewMode)
            if (planRenew != null) put("plan_renew", planRenew)
            if (priceEstimated != null) put("price_estimated", priceEstimated)
            if (priceSource != null) put("price_source", priceSource)
            if (remindDaysBefore != null) put("remind_days_before", remindDaysBefore)
            if (category != null) put("category", category)
            if (owner != null) put("owner", owner)
            if (note != null) put("note", note)
            if (enabled != null) put("enabled", enabled)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/subscriptions/$subId")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun deleteSubscription(subId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/subscriptions/$subId").delete().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun fetchSubscriptionCandidateBills(subId: Long, daysBack: Int = 35): SubscriptionCandidateBillsResult? {
        if (baseUrl().isBlank()) return null
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/subscriptions/$subId/candidate-bills?days_back=$daysBack").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null
                    val obj = JSONObject(raw)
                    val arr = obj.optJSONArray("candidates") ?: JSONArray()
                    val list = buildList {
                        for (i in 0 until arr.length()) {
                            val it = arr.optJSONObject(i) ?: continue
                            add(
                                SubscriptionCandidateBill(
                                    id = it.optLong("id", 0L),
                                    merchant = it.optString("merchant", ""),
                                    purpose = it.optString("purpose", ""),
                                    category = it.optString("category", ""),
                                    amountCents = it.optLong("amount_cents", 0L),
                                    occurredAt = it.optLong("occurred_at", 0L),
                                    dateStr = it.optString("date_str", ""),
                                    score = it.optInt("score", 0),
                                    strongMatch = it.optBoolean("strong_match", false),
                                    matchReason = it.optString("match_reason", ""),
                                    suggestedExpireDate = it.optString("suggested_expire_date", "")
                                )
                            )
                        }
                    }
                    SubscriptionCandidateBillsResult(
                        defaultNextExpireDate = obj.optString("default_next_expire_date", ""),
                        candidates = list
                    )
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun renewSubscription(
        subId: Long,
        amountCents: Long? = null,
        newExpireDate: String? = null,
        matchedTxId: Long? = null,
        recordExpense: Boolean = false,
        note: String = ""
    ): SubscriptionRenewResult {
        if (baseUrl().isBlank()) return SubscriptionRenewResult(ok = false, error = "未配置服务器地址")
        val body = JSONObject().apply {
            if (amountCents != null && amountCents > 0L) put("amount_cents", amountCents)
            if (!newExpireDate.isNullOrBlank()) put("new_expire_date", newExpireDate.trim())
            if (matchedTxId != null && matchedTxId > 0L) put("matched_tx_id", matchedTxId)
            put("record_expense", recordExpense)
            if (note.isNotBlank()) put("note", note.trim())
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/subscriptions/$subId/renew")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val detail = runCatching { JSONObject(raw).optString("detail") }.getOrDefault("")
                        return@executeWithAutoFailover SubscriptionRenewResult(
                            ok = false,
                            error = detail.ifBlank { "HTTP ${resp.code}" }
                        )
                    }
                    val obj = JSONObject(raw)
                    val ren = obj.optJSONObject("renewal")
                    val sub = obj.optJSONObject("subscription")
                    SubscriptionRenewResult(
                        ok = true,
                        newExpireDate = ren?.optString("new_expire_date")
                            ?.ifBlank { sub?.optString("expire_date").orEmpty() }
                            .orEmpty(),
                        newAmountCents = ren?.optLong("new_amount_cents", 0L)
                            ?: sub?.optLong("amount_cents", 0L)
                            ?: 0L,
                        matchedTxId = if (obj.isNull("matched_tx_id")) null else obj.optLong("matched_tx_id"),
                        createdTxId = if (obj.isNull("created_transaction_id")) null else obj.optLong("created_transaction_id")
                    )
                }
            }
        } catch (e: Exception) {
            SubscriptionRenewResult(ok = false, error = e.message ?: "网络异常")
        }
    }

    // --- 电话费与余额管理 API（展示在会员订阅页） ---
    fun fetchPhonePlans(): Pair<List<PhonePlanItem>?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/phone-plans").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to "HTTP ${resp.code}"
                    val arr = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                    val out = mutableListOf<PhonePlanItem>()
                    for (i in 0 until arr.length()) {
                        out.add(parsePhonePlanJson(arr.getJSONObject(i)))
                    }
                    out to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "连接失败")
        }
    }

    private fun parsePhonePlanJson(o: JSONObject): PhonePlanItem = PhonePlanItem(
        id = o.optLong("id"),
        name = o.optString("name", ""),
        carrier = o.optString("carrier", ""),
        phoneTail = o.optString("phone_tail", ""),
        planDescription = o.optString("plan_description", ""),
        monthlyFeeCents = o.optLong("monthly_fee_cents", 0L),
        rechargeAmountCents = o.optLong("recharge_amount_cents", 5000L),
        balanceCents = o.optLong("balance_cents", 0L),
        billingDay = o.optInt("billing_day", 1),
        deductMode = o.optString("deduct_mode", "monthly").ifBlank { "monthly" },
        dailyFeeCents = o.optLong("daily_fee_cents", 0L),
        daysCovered = o.optInt("days_covered", 0),
        lowBalanceThresholdCents = o.optLong("low_balance_threshold_cents", 0L),
        remindDaysBefore = o.optInt("remind_days_before", 5),
        category = o.optString("category", "居家"),
        owner = o.optString("owner", "me"),
        note = o.optString("note", ""),
        enabled = o.optBoolean("enabled", true),
        lastDeductedYm = o.optString("last_deducted_ym", ""),
        lastRechargedAt = o.optLong("last_recharged_at", 0L),
        nextBillingDate = o.optString("next_billing_date", ""),
        monthsCovered = o.optInt("months_covered", 0),
        nextRechargeDate = o.optString("next_recharge_date", ""),
        daysUntilRecharge = o.optInt("days_until_recharge", 0),
        balanceAfterNextBillCents = o.optLong("balance_after_next_bill_cents", 0L),
        isOverdue = o.optBoolean("is_overdue", false),
        isLowBalance = o.optBoolean("is_low_balance", false),
        isDueSoon = o.optBoolean("is_due_soon", false)
    )

    fun createPhonePlan(
        name: String,
        carrier: String,
        phoneTail: String,
        planDescription: String,
        monthlyFeeCents: Long,
        rechargeAmountCents: Long,
        balanceCents: Long,
        billingDay: Int,
        deductMode: String = "monthly",
        lowBalanceThresholdCents: Long,
        remindDaysBefore: Int,
        category: String,
        owner: String,
        note: String
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            put("name", name.trim())
            put("carrier", carrier.trim())
            put("phone_tail", phoneTail.trim())
            put("plan_description", planDescription.trim())
            put("monthly_fee_cents", monthlyFeeCents)
            put("recharge_amount_cents", rechargeAmountCents)
            put("balance_cents", balanceCents)
            put("billing_day", billingDay.coerceIn(1, 28))
            put("deduct_mode", if (deductMode == "daily") "daily" else "monthly")
            put("low_balance_threshold_cents", lowBalanceThresholdCents.coerceAtLeast(0L))
            put("remind_days_before", remindDaysBefore.coerceIn(1, 60))
            put("category", category)
            put("owner", owner)
            put("note", note.trim())
            put("enabled", true)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/phone-plans")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun updatePhonePlan(
        planId: Long,
        name: String? = null,
        carrier: String? = null,
        phoneTail: String? = null,
        planDescription: String? = null,
        monthlyFeeCents: Long? = null,
        rechargeAmountCents: Long? = null,
        balanceCents: Long? = null,
        billingDay: Int? = null,
        deductMode: String? = null,
        lowBalanceThresholdCents: Long? = null,
        remindDaysBefore: Int? = null,
        category: String? = null,
        owner: String? = null,
        note: String? = null,
        enabled: Boolean? = null
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            if (name != null) put("name", name.trim())
            if (carrier != null) put("carrier", carrier.trim())
            if (phoneTail != null) put("phone_tail", phoneTail.trim())
            if (planDescription != null) put("plan_description", planDescription.trim())
            if (monthlyFeeCents != null) put("monthly_fee_cents", monthlyFeeCents)
            if (rechargeAmountCents != null) put("recharge_amount_cents", rechargeAmountCents)
            if (balanceCents != null) put("balance_cents", balanceCents)
            if (billingDay != null) put("billing_day", billingDay.coerceIn(1, 28))
            if (deductMode != null) put("deduct_mode", if (deductMode == "daily") "daily" else "monthly")
            if (lowBalanceThresholdCents != null) put("low_balance_threshold_cents", lowBalanceThresholdCents.coerceAtLeast(0L))
            if (remindDaysBefore != null) put("remind_days_before", remindDaysBefore.coerceIn(1, 60))
            if (category != null) put("category", category)
            if (owner != null) put("owner", owner)
            if (note != null) put("note", note.trim())
            if (enabled != null) put("enabled", enabled)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/phone-plans/$planId")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun fetchPhonePlanCandidateBills(planId: Long, daysBack: Int = 35): List<PhonePlanCandidateBill> {
        if (baseUrl().isBlank()) return emptyList()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/phone-plans/$planId/candidate-bills?days_back=$daysBack").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover emptyList()
                    val arr = JSONObject(raw).optJSONArray("candidates") ?: JSONArray()
                    buildList {
                        for (i in 0 until arr.length()) {
                            val it = arr.optJSONObject(i) ?: continue
                            add(
                                PhonePlanCandidateBill(
                                    id = it.optLong("id", 0L),
                                    merchant = it.optString("merchant", ""),
                                    purpose = it.optString("purpose", ""),
                                    paidAmountCents = it.optLong("paid_amount_cents", 0L),
                                    inferredFaceCents = it.optLong("inferred_face_cents", 0L),
                                    occurredAt = it.optLong("occurred_at", 0L),
                                    dateStr = it.optString("date_str", ""),
                                    score = it.optInt("score", 0),
                                    strongMatch = it.optBoolean("strong_match", false),
                                    matchReason = it.optString("match_reason", "")
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun rechargePhonePlan(
        planId: Long,
        amountCents: Long? = null,
        matchedTxId: Long? = null,
        recordExpense: Boolean = false,
        note: String = ""
    ): Pair<PhonePlanItem?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val body = JSONObject().apply {
            if (amountCents != null && amountCents > 0L) put("amount_cents", amountCents)
            if (matchedTxId != null && matchedTxId > 0L) put("matched_tx_id", matchedTxId)
            put("record_expense", if (matchedTxId != null) false else recordExpense)
            if (note.isNotBlank()) put("note", note.trim())
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/phone-plans/$planId/recharge")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val planObj = JSONObject(raw).optJSONObject("phone_plan")
                    (planObj?.let { parsePhonePlanJson(it) }) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "充值失败")
        }
    }

    fun deletePhonePlan(planId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/phone-plans/$planId").delete().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    // --- 白条 / 月付 / 信用账单管理 API（展示在会员订阅页） ---
    fun fetchCreditBills(): Pair<List<CreditBillItem>?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/credit-bills").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to "HTTP ${resp.code}"
                    val arr = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                    val out = mutableListOf<CreditBillItem>()
                    for (i in 0 until arr.length()) {
                        out.add(parseCreditBillJson(arr.getJSONObject(i)))
                    }
                    out to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "无法连接服务器")
        }
    }

    private fun parseCreditBillJson(o: JSONObject): CreditBillItem {
        val mArr = o.optJSONArray("monthly_bills") ?: JSONArray()
        val months = mutableListOf<CreditBillMonthItem>()
        for (i in 0 until mArr.length()) {
            val m = mArr.getJSONObject(i)
            months.add(
                CreditBillMonthItem(
                    ym = m.optString("ym", ""),
                    amountCents = m.optLong("amount_cents", 0L),
                    paid = m.optBoolean("paid", false),
                    repayDate = m.optString("repay_date", ""),
                    note = m.optString("note", "")
                )
            )
        }
        return CreditBillItem(
            id = o.optLong("id", 0L),
            name = o.optString("name", ""),
            provider = o.optString("provider", ""),
            repayDay = o.optInt("repay_day", 10),
            autoRepay = o.optBoolean("auto_repay", false),
            repayAccount = o.optString("repay_account", ""),
            creditLimitCents = o.optLong("credit_limit_cents", 0L),
            availableLimitCents = o.optLong("available_limit_cents", 0L),
            totalOutstandingCents = o.optLong("total_outstanding_cents", 0L),
            nextBillYm = o.optString("next_bill_ym", ""),
            nextRepayDate = o.optString("next_repay_date", ""),
            nextBillAmountCents = o.optLong("next_bill_amount_cents", 0L),
            daysUntilRepay = o.optInt("days_until_repay", 999),
            unpaidMonthsCount = o.optInt("unpaid_months_count", 0),
            isOverdue = o.optBoolean("is_overdue", false),
            isDueSoon = o.optBoolean("is_due_soon", false),
            remindDaysBefore = o.optInt("remind_days_before", 5),
            category = o.optString("category", "购物"),
            owner = o.optString("owner", "me"),
            note = o.optString("note", ""),
            enabled = o.optBoolean("enabled", true),
            monthlyBills = months
        )
    }

    fun createCreditBill(
        name: String,
        provider: String,
        repayDay: Int,
        autoRepay: Boolean,
        repayAccount: String,
        creditLimitCents: Long,
        availableLimitCents: Long,
        monthlyBills: List<CreditBillMonthItem>,
        remindDaysBefore: Int,
        category: String = "购物",
        owner: String = "me",
        note: String = ""
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val mArr = JSONArray().apply {
            monthlyBills.forEach { m ->
                put(
                    JSONObject().apply {
                        put("ym", m.ym.trim())
                        put("amount_cents", m.amountCents.coerceAtLeast(0L))
                        put("paid", m.paid)
                        put("note", m.note.trim())
                    }
                )
            }
        }
        val body = JSONObject().apply {
            put("name", name.trim())
            put("provider", provider.trim())
            put("repay_day", repayDay.coerceIn(1, 28))
            put("auto_repay", autoRepay)
            put("repay_account", repayAccount.trim())
            put("credit_limit_cents", creditLimitCents.coerceAtLeast(0L))
            put("available_limit_cents", availableLimitCents.coerceAtLeast(0L))
            put("monthly_bills", mArr)
            put("remind_days_before", remindDaysBefore.coerceIn(1, 60))
            put("category", category)
            put("owner", owner)
            put("note", note.trim())
            put("enabled", true)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/credit-bills")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun updateCreditBill(
        billId: Long,
        name: String? = null,
        provider: String? = null,
        repayDay: Int? = null,
        autoRepay: Boolean? = null,
        repayAccount: String? = null,
        creditLimitCents: Long? = null,
        availableLimitCents: Long? = null,
        monthlyBills: List<CreditBillMonthItem>? = null,
        remindDaysBefore: Int? = null,
        category: String? = null,
        owner: String? = null,
        note: String? = null,
        enabled: Boolean? = null
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            if (name != null) put("name", name.trim())
            if (provider != null) put("provider", provider.trim())
            if (repayDay != null) put("repay_day", repayDay.coerceIn(1, 28))
            if (autoRepay != null) put("auto_repay", autoRepay)
            if (repayAccount != null) put("repay_account", repayAccount.trim())
            if (creditLimitCents != null) put("credit_limit_cents", creditLimitCents.coerceAtLeast(0L))
            if (availableLimitCents != null) put("available_limit_cents", availableLimitCents.coerceAtLeast(0L))
            if (monthlyBills != null) {
                val mArr = JSONArray().apply {
                    monthlyBills.forEach { m ->
                        put(
                            JSONObject().apply {
                                put("ym", m.ym.trim())
                                put("amount_cents", m.amountCents.coerceAtLeast(0L))
                                put("paid", m.paid)
                                put("note", m.note.trim())
                            }
                        )
                    }
                }
                put("monthly_bills", mArr)
            }
            if (remindDaysBefore != null) put("remind_days_before", remindDaysBefore.coerceIn(1, 60))
            if (category != null) put("category", category)
            if (owner != null) put("owner", owner)
            if (note != null) put("note", note.trim())
            if (enabled != null) put("enabled", enabled)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/credit-bills/$billId")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun payCreditBill(
        billId: Long,
        ym: String?,
        amountCents: Long? = null,
        recordExpense: Boolean = false,
        note: String = ""
    ): Pair<CreditBillItem?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val body = JSONObject().apply {
            if (!ym.isNullOrBlank()) put("ym", ym.trim())
            if (amountCents != null && amountCents > 0L) put("amount_cents", amountCents)
            put("record_expense", recordExpense)
            if (note.isNotBlank()) put("note", note.trim())
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/credit-bills/$billId/pay")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val obj = JSONObject(raw).optJSONObject("credit_bill")
                    (obj?.let { parseCreditBillJson(it) }) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "还款标记失败")
        }
    }

    fun deleteCreditBill(billId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/credit-bills/$billId").delete().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    // --- 朋友借账管理 API（单期待还，展示在会员页，支持已还/未还双向切换） ---
    fun fetchFriendLoans(): Pair<List<FriendLoanItem>?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/friend-loans").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to "HTTP ${resp.code}"
                    val arr = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                    val out = mutableListOf<FriendLoanItem>()
                    for (i in 0 until arr.length()) {
                        out.add(parseFriendLoanJson(arr.getJSONObject(i)))
                    }
                    out to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "无法连接服务器")
        }
    }

    private fun parseFriendLoanJson(o: JSONObject): FriendLoanItem = FriendLoanItem(
        id = o.optLong("id", 0L),
        friendName = o.optString("friend_name", ""),
        title = o.optString("title", ""),
        amountCents = o.optLong("amount_cents", 0L),
        dueYm = o.optString("due_ym", ""),
        dueDate = o.optString("due_date", ""),
        isPaid = o.optBoolean("is_paid", false),
        paidAt = o.optLong("paid_at", 0L),
        remindDaysBefore = o.optInt("remind_days_before", 5),
        category = o.optString("category", "其他"),
        owner = o.optString("owner", "me"),
        note = o.optString("note", ""),
        enabled = o.optBoolean("enabled", true),
        daysUntilDue = o.optInt("days_until_due", 999),
        isOverdue = o.optBoolean("is_overdue", false),
        isDueSoon = o.optBoolean("is_due_soon", false)
    )

    fun createFriendLoan(
        friendName: String,
        title: String,
        amountCents: Long,
        dueYm: String,
        dueDate: String,
        isPaid: Boolean,
        remindDaysBefore: Int = 5,
        category: String = "其他",
        owner: String = "me",
        note: String = ""
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            put("friend_name", friendName.trim())
            put("title", title.trim())
            put("amount_cents", amountCents.coerceAtLeast(1L))
            put("due_ym", dueYm.trim())
            put("due_date", dueDate.trim())
            put("is_paid", isPaid)
            put("remind_days_before", remindDaysBefore.coerceIn(1, 60))
            put("category", category)
            put("owner", owner)
            put("note", note.trim())
            put("enabled", true)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/friend-loans")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun updateFriendLoan(
        loanId: Long,
        friendName: String? = null,
        title: String? = null,
        amountCents: Long? = null,
        dueYm: String? = null,
        dueDate: String? = null,
        isPaid: Boolean? = null,
        remindDaysBefore: Int? = null,
        category: String? = null,
        owner: String? = null,
        note: String? = null,
        enabled: Boolean? = null
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            if (friendName != null) put("friend_name", friendName.trim())
            if (title != null) put("title", title.trim())
            if (amountCents != null) put("amount_cents", amountCents.coerceAtLeast(1L))
            if (dueYm != null) put("due_ym", dueYm.trim())
            if (dueDate != null) put("due_date", dueDate.trim())
            if (isPaid != null) put("is_paid", isPaid)
            if (remindDaysBefore != null) put("remind_days_before", remindDaysBefore.coerceIn(1, 60))
            if (category != null) put("category", category)
            if (owner != null) put("owner", owner)
            if (note != null) put("note", note.trim())
            if (enabled != null) put("enabled", enabled)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/friend-loans/$loanId")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun setFriendLoanStatus(
        loanId: Long,
        isPaid: Boolean,
        recordExpense: Boolean = false,
        note: String = ""
    ): Pair<FriendLoanItem?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val body = JSONObject().apply {
            put("is_paid", isPaid)
            put("record_expense", recordExpense)
            if (note.isNotBlank()) put("note", note.trim())
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/friend-loans/$loanId/status")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val obj = JSONObject(raw).optJSONObject("friend_loan")
                    (obj?.let { parseFriendLoanJson(it) }) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "状态更新失败")
        }
    }

    fun deleteFriendLoan(loanId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/friend-loans/$loanId").delete().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    // --- 快递取件码管理 API（收到短信自动记住，首页直出，支持未取 / 已取双向切换） ---
    fun fetchPickupCodes(includePicked: Boolean = true, limit: Int = 80): Pair<List<PickupCodeItem>?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/pickup-codes?include_picked=$includePicked&limit=$limit")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to "HTTP ${resp.code}"
                    val arr = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                    val out = mutableListOf<PickupCodeItem>()
                    for (i in 0 until arr.length()) {
                        out.add(parsePickupCodeJson(arr.getJSONObject(i)))
                    }
                    out to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "获取取件码失败")
        }
    }

    fun createPickupCode(
        code: String,
        station: String = "",
        carrier: String = "",
        rawText: String = "",
        sender: String = "",
        sourceDevice: String = prefs.deviceName,
        receivedAt: Long = System.currentTimeMillis(),
        note: String = ""
    ): Pair<PickupCodeItem?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val body = JSONObject().apply {
            put("code", code.trim())
            put("station", station.trim())
            put("carrier", carrier.trim())
            put("raw_text", rawText.trim().take(500))
            put("sender", sender.trim())
            put("source_device", sourceDevice.trim())
            put("received_at", receivedAt)
            put("note", note.trim())
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/pickup-codes")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val obj = JSONObject(raw).optJSONObject("pickup_code")
                    (obj?.let { parsePickupCodeJson(it) }) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "上传取件码失败")
        }
    }

    fun setPickupCodeStatus(itemId: Long, isPicked: Boolean): Pair<PickupCodeItem?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val body = JSONObject().apply {
            put("is_picked", isPicked)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/pickup-codes/$itemId/status")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val obj = JSONObject(raw).optJSONObject("pickup_code")
                    (obj?.let { parsePickupCodeJson(it) }) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "更新取件状态失败")
        }
    }

    fun deletePickupCode(itemId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/pickup-codes/$itemId").delete().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun clearPickedPickupCodes(): Pair<Boolean, Int> {
        if (baseUrl().isBlank()) return false to 0
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/pickup-codes/clear-picked")
                    .post("{}".toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover false to 0
                    val deleted = JSONObject(resp.body?.string().orEmpty()).optInt("deleted", 0)
                    true to deleted
                }
            }
        } catch (_: Exception) {
            false to 0
        }
    }

    private fun parsePickupCodeJson(o: JSONObject): PickupCodeItem = PickupCodeItem(
        id = o.optLong("id"),
        code = o.optString("code", ""),
        station = o.optString("station", ""),
        carrier = o.optString("carrier", ""),
        rawText = o.optString("raw_text", ""),
        sender = o.optString("sender", ""),
        sourceDevice = o.optString("source_device", ""),
        receivedAt = o.optLong("received_at", 0L),
        isPicked = o.optBoolean("is_picked", false),
        pickedAt = o.optLong("picked_at", 0L),
        note = o.optString("note", ""),
        pendingSync = false
    )

    // --- 多截图历史账单导入 API（跨图自动去重合并 + 与软件内已有账本冲突逐条比对） ---
    fun previewHistoryImport(
        screenshots: List<Pair<Int, List<String>>>,
        owner: String = "me",
        useLlm: Boolean = true
    ): Pair<HistoryImportPreviewResult?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val scArr = JSONArray()
        for ((idx, lines) in screenshots) {
            val lineArr = JSONArray()
            lines.take(350).forEach { lineArr.put(it) }
            scArr.put(
                JSONObject().apply {
                    put("image_index", idx)
                    put("ocr_lines", lineArr)
                }
            )
        }
        val body = JSONObject().apply {
            put("owner", owner)
            put("use_llm", useLlm)
            put("screenshots", scArr)
            if (useLlm && prefs.llmApiKey.isNotBlank()) {
                put("client_llm_api_key", prefs.llmApiKey)
                put("client_llm_base_url", prefs.llmBaseUrl)
                put("client_llm_model", prefs.llmModel.ifBlank { prefs.llmVisionModel })
            }
        }.toString()
        val activeClient = if (useLlm) visionClient else client
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/import/preview-screenshots")
                    .post(body.toRequestBody(jsonType))
                    .build()
                activeClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val root = JSONObject(raw)
                    val arr = root.optJSONArray("items") ?: JSONArray()
                    val parsedItems = mutableListOf<HistoryImportPreviewItem>()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val imp = o.getJSONObject("imported")
                        val srcArr = imp.optJSONArray("source_images") ?: JSONArray()
                        val srcImgs = mutableListOf<Int>()
                        for (j in 0 until srcArr.length()) srcImgs.add(srcArr.optInt(j))
                        val cand = HistoryImportCandidate(
                            merchant = imp.optString("merchant", ""),
                            amountCents = imp.optLong("amount_cents", 0L),
                            direction = imp.optString("direction", "expense"),
                            occurredAt = imp.optLong("occurred_at", 0L),
                            timePrecision = imp.optString("time_precision", "minute"),
                            channel = imp.optString("channel", "manual"),
                            paymentMethod = imp.optString("payment_method", ""),
                            category = imp.optString("category", "其他"),
                            purpose = imp.optString("purpose", ""),
                            owner = imp.optString("owner", owner),
                            sourceImages = srcImgs,
                            mergedCount = imp.optInt("merged_count", 1)
                        )
                        val exObj = o.optJSONObject("existing")
                        val ex = if (exObj != null) {
                            HistoryImportExisting(
                                id = exObj.optLong("id"),
                                merchant = exObj.optString("merchant", ""),
                                amountCents = exObj.optLong("amount_cents", 0L),
                                direction = exObj.optString("direction", "expense"),
                                occurredAt = exObj.optLong("occurred_at", 0L),
                                channel = exObj.optString("channel", "manual"),
                                paymentMethod = exObj.optString("payment_method", ""),
                                category = exObj.optString("category", "其他"),
                                purpose = exObj.optString("purpose", ""),
                                owner = exObj.optString("owner", owner)
                            )
                        } else null
                        val diffArr = o.optJSONArray("diff_fields") ?: JSONArray()
                        val diffs = mutableListOf<String>()
                        for (j in 0 until diffArr.length()) diffs.add(diffArr.optString(j))
                        parsedItems.add(
                            HistoryImportPreviewItem(
                                itemKey = o.optString("item_key", "imp_$i"),
                                status = o.optString("status", "new"),
                                defaultAction = o.optString("default_action", "insert"),
                                diffFields = diffs,
                                imported = cand,
                                existing = ex
                            )
                        )
                    }
                    HistoryImportPreviewResult(
                        engine = root.optString("engine", "rule"),
                        screenshotCount = root.optInt("screenshot_count", screenshots.size),
                        rawExtractedCount = root.optInt("raw_extracted_count", parsedItems.size),
                        crossScreenshotDeduped = root.optInt("cross_screenshot_deduped", 0),
                        totalUniqueCount = root.optInt("total_unique_count", parsedItems.size),
                        newCount = root.optInt("new_count", 0),
                        conflictCount = root.optInt("conflict_count", 0),
                        identicalCount = root.optInt("identical_count", 0),
                        items = parsedItems
                    ) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "历史账单解析失败")
        }
    }

    fun commitHistoryImport(
        owner: String = "me",
        decisions: List<HistoryImportCommitDecision>
    ): Pair<HistoryImportCommitResult?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val decArr = JSONArray()
        for (d in decisions) {
            val c = d.candidate
            decArr.put(
                JSONObject().apply {
                    put("action", d.action)
                    if (d.existingId != null) put("existing_id", d.existingId)
                    put("merchant", c.merchant)
                    put("amount_cents", c.amountCents)
                    put("direction", c.direction)
                    put("occurred_at", c.occurredAt)
                    put("channel", c.channel)
                    put("payment_method", c.paymentMethod)
                    put("category", c.category)
                    put("purpose", c.purpose)
                    put("owner", c.owner.ifBlank { owner })
                }
            )
        }
        val body = JSONObject().apply {
            put("owner", owner)
            put("decisions", decArr)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/import/commit")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val root = JSONObject(raw)
                    HistoryImportCommitResult(
                        inserted = root.optInt("inserted", 0),
                        overwritten = root.optInt("overwritten", 0),
                        skipped = root.optInt("skipped", 0),
                        batchKey = root.optString("batch_key", "")
                    ) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "提交导入失败")
        }
    }

    fun fetchHistoryImportBatches(limit: Int = 30): Pair<List<HistoryImportBatchItem>?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/import/batches?limit=$limit").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val root = JSONObject(raw)
                    val arr = root.optJSONArray("items") ?: JSONArray()
                    val list = mutableListOf<HistoryImportBatchItem>()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val mArr = o.optJSONArray("sample_merchants") ?: JSONArray()
                        val merchants = mutableListOf<String>()
                        for (j in 0 until mArr.length()) {
                            val m = mArr.optString(j, "").trim()
                            if (m.isNotEmpty()) merchants.add(m)
                        }
                        list.add(
                            HistoryImportBatchItem(
                                id = o.optLong("id", 0L),
                                batchKey = o.optString("batch_key", ""),
                                owner = o.optString("owner", "me"),
                                insertedCount = o.optInt("inserted_count", 0),
                                activeInsertedCount = o.optInt("active_inserted_count", 0),
                                overwrittenCount = o.optInt("overwritten_count", 0),
                                skippedCount = o.optInt("skipped_count", 0),
                                totalAmountCents = o.optLong("total_amount_cents", 0L),
                                sampleMerchants = merchants,
                                isReverted = o.optBoolean("is_reverted", false),
                                revertedAt = o.optLong("reverted_at", 0L),
                                createdAt = o.optLong("created_at", 0L),
                                isLegacy = o.optBoolean("is_legacy", false),
                                canRollback = o.optBoolean("can_rollback", false)
                            )
                        )
                    }
                    list to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "获取导入批次失败")
        }
    }

    fun rollbackHistoryImportBatch(batchKey: String): Pair<HistoryImportRollbackResult?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val cleanKey = batchKey.trim()
        if (cleanKey.isBlank()) return null to "批次标识为空"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/import/batches/$cleanKey/rollback")
                    .post("{}".toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val root = JSONObject(raw)
                    HistoryImportRollbackResult(
                        batchKey = root.optString("batch_key", cleanKey),
                        deletedInserted = root.optInt("deleted_inserted", 0),
                        restoredOverwritten = root.optInt("restored_overwritten", 0),
                        isLegacy = root.optBoolean("is_legacy", false)
                    ) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "撤回导入失败")
        }
    }

    /** 把手机上填写的 DeepSeek Flash 配置同步一份给电脑 Docker（实现填一次、全端共享） */
    fun syncLlmSettingsToDocker(
        enabled: Boolean,
        baseUrlStr: String,
        model: String,
        visionModel: String,
        apiKey: String
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            put("llm_enabled", enabled)
            put("llm_base_url", baseUrlStr.trim().trimEnd('/'))
            put("llm_model", model.trim().ifBlank { "deepseek-flash" })
            put("llm_vision_model", visionModel.trim().ifBlank { "deepseek-flash" })
            if (apiKey.isNotBlank()) put("llm_api_key", apiKey.trim())
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/settings")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 测试 DeepSeek Flash 连通性（优先用手机 Key 直连测试，否则走 Docker /api/settings/test-llm） */
    fun testDeepSeekFlash(): Pair<Boolean, String> {
        val key = prefs.llmApiKey.trim()
        val rawUrl = prefs.llmBaseUrl.trim().trimEnd('/').ifBlank { "https://api.deepseek.com/v1" }
        val model = prefs.llmVisionModel.trim().ifBlank { "deepseek-flash" }
        if (key.isNotBlank()) {
            val chatUrl = if (rawUrl.endsWith("/chat/completions")) rawUrl else "$rawUrl/chat/completions"
            val payload = JSONObject().apply {
                put("model", model)
                put("temperature", 0.1)
                put("max_tokens", 30)
                put("response_format", JSONObject().put("type", "json_object"))
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", "只返回 JSON：{\"ok\":true}"))
                    put(JSONObject().put("role", "user").put("content", "回复合法 JSON"))
                })
            }.toString()
            return try {
                val req = Request.Builder()
                    .url(chatUrl)
                    .header("Authorization", "Bearer $key")
                    .post(payload.toRequestBody(jsonType))
                    .build()
                visionClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        true to "DeepSeek Flash ($model) 直连测试通过！"
                    } else {
                        val errBody = resp.body?.string().orEmpty().take(120)
                        false to "DeepSeek 返回 HTTP ${resp.code}: $errBody"
                    }
                }
            } catch (e: Exception) {
                false to "直连 DeepSeek 失败：${e.message}"
            }
        }
        // 手机未填 Key 时尝试让电脑 Docker 测试其已存 Key
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/settings/test-llm")
                    .post("{}".toRequestBody(jsonType))
                    .build()
                visionClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover false to "Docker HTTP ${resp.code}"
                    val o = JSONObject(raw)
                    o.optBoolean("ok", false) to o.optString("message", "测试完成")
                }
            }
        } catch (e: Exception) {
            false to "请先填写 DeepSeek API Key（或连接已配置 Key 的电脑 Docker）"
        }
    }

    /**
     * 混合智能会员截图识别：
     * 1) 在家连上电脑 Docker -> 走 Docker DeepSeek Flash 多模态识图 + 自动联网抓取官价预估；
     * 2) 出门连不上家里电脑但手机填了 DeepSeek Key -> 手机直连 DeepSeek Flash 多模态识图；
     * 3) 均不可用则返回 null，交由调用方降级为本地离线 OCR + 本地参考价库。
     */
    fun parseSubscriptionScreenshotHybrid(
        imageBase64: String,
        mimeType: String = "image/jpeg",
        ocrLines: List<String> = emptyList()
    ): ParsedScreenshotResult? {
        // Tier 1: Docker 后端（同时享受联网抓价）
        if (baseUrl().isNotBlank()) {
            try {
                val body = JSONObject().apply {
                    put("image_base64", imageBase64)
                    put("mime_type", mimeType)
                    put("ocr_lines", JSONArray(ocrLines))
                    if (prefs.llmApiKey.isNotBlank()) {
                        put("client_llm_api_key", prefs.llmApiKey)
                        put("client_llm_base_url", prefs.llmBaseUrl)
                        put("client_llm_model", prefs.llmVisionModel)
                    }
                }.toString()
                val dockerRes = executeWithAutoFailover { activeBase ->
                    val req = authBuilder("$activeBase/api/subscriptions/parse-screenshot")
                        .post(body.toRequestBody(jsonType))
                        .build()
                    visionClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@executeWithAutoFailover null
                        val root = JSONObject(resp.body?.string().orEmpty())
                        val p = root.optJSONObject("parsed") ?: return@executeWithAutoFailover null
                        ParsedScreenshotResult(
                            name = p.optString("name", "未知会员"),
                            expireDate = p.optString("expire_date", ""),
                            amountCents = p.optLong("amount_cents", 0L),
                            priceFound = p.optBoolean("price_found", false),
                            priceEstimated = p.optBoolean("price_estimated", false),
                            priceSource = p.optString("price_source", ""),
                            billingCycle = p.optString("billing_cycle", "monthly"),
                            renewModeHint = p.optString("renew_mode_hint", "unknown"),
                            category = p.optString("category", "娱乐"),
                            note = p.optString("note", ""),
                            recognizedBy = p.optString("recognized_by", "docker")
                        )
                    }
                }
                if (dockerRes != null) {
                    CaptureDebugLog.add("会员识图", "Docker识别成功：${dockerRes.name} (${dockerRes.recognizedBy})")
                    return dockerRes
                }
            } catch (e: Exception) {
                CaptureDebugLog.add("会员识图", "Docker不可达(${e.javaClass.simpleName})，尝试手机直连DeepSeek")
            }
        }

        // Tier 2: 出门在外手机直连 DeepSeek Flash 视觉 API
        val key = prefs.llmApiKey.trim()
        if (key.isBlank() || imageBase64.isBlank()) return null
        val rawUrl = prefs.llmBaseUrl.trim().trimEnd('/').ifBlank { "https://api.deepseek.com/v1" }
        val chatUrl = if (rawUrl.endsWith("/chat/completions")) rawUrl else "$rawUrl/chat/completions"
        val model = prefs.llmVisionModel.trim().ifBlank { "deepseek-flash" }
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        val sysPrompt = "你是精准的手机App会员订阅截图识别专家。根据图片视觉特征与文字严格输出JSON：" +
            "{\"name\":\"标准会员名\",\"expire_date\":\"YYYY-MM-DD\",\"amount_cents\":0,\"price_found\":false," +
            "\"billing_cycle\":\"monthly|quarterly|yearly|once\",\"renew_mode_hint\":\"auto|manual|unknown\"," +
            "\"category\":\"娱乐|数码|购物|交通|餐饮|学习|居家|其他\",\"note\":\"简短说明\"}。" +
            "规则：两位年份如27.09.04转2027-09-04；忽略已过期卡片和优惠券/已省/外卖券/打车券/联合会员价格；" +
            "若有首年折扣与次年自动续费价(如每年按168元自动续费)取次年续费价；单选列表只取选中项；" +
            "若有待生效叠加时长卡请加上天数并在note注明；页面无续费价时输出amount_cents=0且price_found=false。"

        val contentArr = JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", "今天是 $todayStr，请识别这张会员截图并输出合法 JSON。"))
            put(
                JSONObject().put("type", "image_url").put(
                    "image_url",
                    JSONObject()
                        .put("url", "data:$mimeType;base64,$imageBase64")
                        .put("detail", "high")
                )
            )
        }
        val payload = JSONObject().apply {
            put("model", model)
            put("temperature", 0.1)
            put("max_tokens", 420)
            put("response_format", JSONObject().put("type", "json_object"))
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", sysPrompt))
                put(JSONObject().put("role", "user").put("content", contentArr))
            })
        }.toString()

        return try {
            val req = Request.Builder()
                .url(chatUrl)
                .header("Authorization", "Bearer $key")
                .post(payload.toRequestBody(jsonType))
                .build()
            visionClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                val text = JSONObject(raw)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                val m = Regex("\\{[\\s\\S]*\\}").find(text) ?: return null
                val p = JSONObject(m.value)
                val name = p.optString("name", "未知会员").trim().ifBlank { "未知会员" }
                val cycle = p.optString("billing_cycle", "monthly")
                var amt = p.optLong("amount_cents", 0L).coerceAtLeast(0L)
                val found = p.optBoolean("price_found", amt > 0L) && amt > 0L
                var estimated = false
                var src = if (found) "截屏直接识别" else ""
                if (!found) {
                    val (estCents, estSrc) = com.autoledger.parser.SubscriptionOcrParser.lookupEstimatedPrice(name, cycle)
                    amt = estCents
                    estimated = true
                    src = estSrc.ifBlank { "暂未标价，续费后自动校准" }
                }
                CaptureDebugLog.add("会员识图", "手机直连 DeepSeek Flash 成功：$name")
                ParsedScreenshotResult(
                    name = name,
                    expireDate = p.optString("expire_date", ""),
                    amountCents = amt,
                    priceFound = found,
                    priceEstimated = estimated,
                    priceSource = src,
                    billingCycle = cycle,
                    renewModeHint = p.optString("renew_mode_hint", "unknown"),
                    category = p.optString("category", "娱乐"),
                    note = p.optString("note", ""),
                    recognizedBy = "phone_deepseek ($model)"
                )
            }
        } catch (e: Exception) {
            CaptureDebugLog.add("会员识图", "手机直连 DeepSeek 失败：${e.message}")
            null
        }
    }

    /**
     * 全能截图自适应混合识别（支持 4 大场景：快递取件码短信 / 单笔账单或动账短信 / 多笔账本明细 / 会员订阅）：
     * 1) 优先走云端 POST /api/vision/smart-parse（DeepSeek 视觉分析 + 联网参考价估价 + 规则兜底）；
     * 2) 云端不可达且本机配置了 DeepSeek Key 时，手机直连 DeepSeek Flash 完成同构 4 类判别；
     * 3) 均不可用返回 null，由调用方瞬间无缝降级至本地 SmartScreenshotClassifier。
     */
    fun smartParseScreenshotHybrid(
        imageBase64: String,
        mimeType: String = "image/jpeg",
        ocrLines: List<String> = emptyList()
    ): com.autoledger.parser.SmartScreenshotResult? {
        // Tier 1: 云端统一自适应识图
        if (baseUrl().isNotBlank()) {
            try {
                val body = JSONObject().apply {
                    put("image_base64", imageBase64)
                    put("mime_type", mimeType)
                    put("ocr_lines", JSONArray(ocrLines))
                    if (prefs.llmApiKey.isNotBlank()) {
                        put("client_llm_api_key", prefs.llmApiKey)
                        put("client_llm_base_url", prefs.llmBaseUrl)
                        put("client_llm_model", prefs.llmVisionModel)
                    }
                }.toString()
                val remoteRes = executeWithAutoFailover { activeBase ->
                    val req = authBuilder("$activeBase/api/vision/smart-parse")
                        .post(body.toRequestBody(jsonType))
                        .build()
                    visionClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@executeWithAutoFailover null
                        val root = JSONObject(resp.body?.string().orEmpty())
                        val r = root.optJSONObject("result") ?: return@executeWithAutoFailover null
                        parseSmartScreenshotJson(r, fallbackEngine = "云端 DeepSeek")
                    }
                }
                if (remoteRes != null) {
                    CaptureDebugLog.add("智能识图", "云端识别为 ${remoteRes.sceneLabel} (${remoteRes.recognizedBy})")
                    return remoteRes
                }
            } catch (e: Exception) {
                CaptureDebugLog.add("智能识图", "云端不可达(${e.javaClass.simpleName})，尝试手机直连 DeepSeek")
            }
        }

        // Tier 2: 手机直连 DeepSeek Flash 多模态 4 类自适应判别
        val key = prefs.llmApiKey.trim()
        if (key.isBlank() || imageBase64.isBlank()) return null
        val rawUrl = prefs.llmBaseUrl.trim().trimEnd('/').ifBlank { "https://api.deepseek.com/v1" }
        val chatUrl = if (rawUrl.endsWith("/chat/completions")) rawUrl else "$rawUrl/chat/completions"
        val model = prefs.llmVisionModel.trim().ifBlank { "deepseek-flash" }
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        val sysPrompt = "你是全能中文记账与生活截图识别专家。判断截图属于 4 种场景之一：" +
            "pickup_sms(快递取件码短信)、single_tx(单笔支付/单条银行动账短信)、ledger_bills(多笔账本明细/微信支付宝账单/多条短信列表)、subscription(会员订阅到期页)。" +
            "只输出合法JSON：{\"scene\":\"pickup_sms|single_tx|ledger_bills|subscription\",\"confidence\":0.95,\"reason\":\"简短理由\",\"bill_hint_count\":0," +
            "\"pickup_codes\":[{\"code\":\"\",\"station\":\"\",\"carrier\":\"\",\"raw_text\":\"\"}]," +
            "\"transaction\":{\"amount_cents\":0,\"direction\":\"expense|income\",\"merchant\":\"\",\"category\":\"餐饮|交通|购物|娱乐|居家|学习|数码|医疗|人情|其他\",\"purpose\":\"\",\"payment_method\":\"\",\"channel\":\"wechat|alipay|sms_icbc|sms_cmb|manual\",\"occurred_time\":\"YYYY-MM-DD HH:MM\"}," +
            "\"subscription\":{\"name\":\"\",\"expire_date\":\"YYYY-MM-DD\",\"amount_cents\":0,\"price_found\":false,\"billing_cycle\":\"monthly|quarterly|yearly|once\",\"renew_mode_hint\":\"auto|manual|unknown\",\"category\":\"娱乐\",\"note\":\"\"}}。" +
            "银行短信严格提取消费/支出/入账金额，绝不提取账户余额；会员页忽略优惠券/已省/广告金额。"

        val ocrHint = ocrLines.take(25).joinToString(" | ").take(600)
        val userPrompt = buildString {
            append("今天是 $todayStr。请识别截图类型并提取对应结构化信息，输出合法 JSON。")
            if (ocrHint.isNotBlank()) append("\n本地辅助OCR参考：$ocrHint")
        }
        val contentArr = JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", userPrompt))
            put(
                JSONObject().put("type", "image_url").put(
                    "image_url",
                    JSONObject()
                        .put("url", "data:$mimeType;base64,$imageBase64")
                        .put("detail", "high")
                )
            )
        }
        val payload = JSONObject().apply {
            put("model", model)
            put("temperature", 0.1)
            put("max_tokens", 580)
            put("response_format", JSONObject().put("type", "json_object"))
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", sysPrompt))
                put(JSONObject().put("role", "user").put("content", contentArr))
            })
        }.toString()

        return try {
            val req = Request.Builder()
                .url(chatUrl)
                .header("Authorization", "Bearer $key")
                .post(payload.toRequestBody(jsonType))
                .build()
            visionClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                val text = JSONObject(raw)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                val m = Regex("\\{[\\s\\S]*\\}").find(text) ?: return null
                val parsed = parseSmartScreenshotJson(JSONObject(m.value), fallbackEngine = "手机直连 DeepSeek ($model)")
                CaptureDebugLog.add("智能识图", "手机直连 DeepSeek 识别为：${parsed.sceneLabel}")
                parsed
            }
        } catch (e: Exception) {
            CaptureDebugLog.add("智能识图", "手机直连 DeepSeek 失败：${e.message}")
            null
        }
    }

    private fun parseSmartScreenshotJson(
        r: JSONObject,
        fallbackEngine: String
    ): com.autoledger.parser.SmartScreenshotResult {
        val scene = com.autoledger.parser.SmartScreenshotScene.fromKey(r.optString("scene"))
        val recBy = r.optString("recognized_by", fallbackEngine).ifBlank { fallbackEngine }
        val pickups = mutableListOf<com.autoledger.parser.SmartPickupDraft>()
        val pArr = r.optJSONArray("pickup_codes")
        if (pArr != null) {
            for (i in 0 until pArr.length()) {
                val o = pArr.optJSONObject(i) ?: continue
                val c = o.optString("code", "").trim()
                if (c.isNotBlank()) {
                    pickups.add(
                        com.autoledger.parser.SmartPickupDraft(
                            code = c,
                            station = o.optString("station", "").trim(),
                            carrier = o.optString("carrier", "").trim(),
                            rawText = o.optString("raw_text", "").trim()
                        )
                    )
                }
            }
        }
        val txObj = r.optJSONObject("transaction")
        val txDraft = if (txObj != null && txObj.optLong("amount_cents", 0L) > 0L) {
            val occStr = txObj.optString("occurred_time", "").trim()
            com.autoledger.parser.SmartTransactionDraft(
                amountCents = txObj.optLong("amount_cents", 0L),
                direction = if (txObj.optString("direction", "expense") == "income") "income" else "expense",
                merchant = txObj.optString("merchant", "").trim(),
                category = txObj.optString("category", "其他").trim().ifBlank { "其他" },
                purpose = txObj.optString("purpose", "").trim(),
                paymentMethod = txObj.optString("payment_method", "").trim(),
                channel = txObj.optString("channel", "manual").trim().ifBlank { "manual" },
                occurredTime = occStr,
                occurredAtMs = com.autoledger.parser.SmartScreenshotClassifier.parseOccurredTimeMs(occStr)
            )
        } else {
            null
        }

        val subObj = r.optJSONObject("subscription")
        val subRes = if (subObj != null && scene == com.autoledger.parser.SmartScreenshotScene.SUBSCRIPTION) {
            val name = subObj.optString("name", "未知会员").trim().ifBlank { "未知会员" }
            val cycle = subObj.optString("billing_cycle", "monthly")
            var amt = subObj.optLong("amount_cents", 0L).coerceAtLeast(0L)
            val found = subObj.optBoolean("price_found", amt > 0L) && amt > 0L
            var estimated = subObj.optBoolean("price_estimated", !found)
            var src = subObj.optString("price_source", "")
            if (!found && amt <= 0L) {
                val (estCents, estSrc) = com.autoledger.parser.SubscriptionOcrParser.lookupEstimatedPrice(name, cycle)
                amt = estCents
                estimated = true
                src = estSrc.ifBlank { "暂未标价，续费后自动校准" }
            }
            ParsedScreenshotResult(
                name = name,
                expireDate = subObj.optString("expire_date", ""),
                amountCents = amt,
                priceFound = found,
                priceEstimated = estimated,
                priceSource = src.ifBlank { if (found) "截屏直接识别" else "参考官价预估" },
                billingCycle = cycle,
                renewModeHint = subObj.optString("renew_mode_hint", "unknown"),
                category = subObj.optString("category", "娱乐"),
                note = subObj.optString("note", ""),
                recognizedBy = subObj.optString("recognized_by", recBy).ifBlank { recBy }
            )
        } else {
            null
        }

        return com.autoledger.parser.SmartScreenshotResult(
            scene = scene,
            sceneLabel = r.optString("scene_label", scene.label).ifBlank { scene.label },
            confidence = r.optDouble("confidence", 0.85).toFloat(),
            reason = r.optString("reason", "").trim(),
            recognizedBy = recBy,
            billHintCount = r.optInt("bill_hint_count", 0),
            pickupCodes = pickups,
            transaction = txDraft,
            subscription = subRes
        )
    }

    /** 联网抓取会员预估续费价（优先走电脑 Docker 联网搜索，离线时降级至本地官价预估表） */
    fun estimateSubscriptionPrice(name: String, billingCycle: String): Pair<Long, String> {
        if (baseUrl().isNotBlank()) {
            try {
                val body = JSONObject().apply {
                    put("name", name)
                    put("billing_cycle", billingCycle)
                }.toString()
                val res = executeWithAutoFailover { activeBase ->
                    val req = authBuilder("$activeBase/api/subscriptions/estimate-price")
                        .post(body.toRequestBody(jsonType))
                        .build()
                    visionClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@executeWithAutoFailover null
                        val o = JSONObject(resp.body?.string().orEmpty())
                        o.optLong("amount_cents", 0L) to o.optString("price_source", "联网抓取预估")
                    }
                }
                if (res != null && res.first > 0L) return res
            } catch (_: Exception) {
            }
        }
        return com.autoledger.parser.SubscriptionOcrParser.lookupEstimatedPrice(name, billingCycle)
    }

    fun classifyViaLlm(
        merchant: String,
        amountCents: Long,
        direction: String,
        channel: String,
        occurredAt: Long
    ): Pair<String, String>? {
        if (!prefs.llmEnabled || prefs.llmApiKey.isBlank() || prefs.llmBaseUrl.isBlank()) return null
        val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(occurredAt))
        val yuan = String.format(Locale.US, "%.2f", amountCents / 100.0)
        val prompt = "根据脱敏消费信息选一个分类(餐饮,交通,购物,日用,居家,娱乐,医疗,数码,学习,人情,旅行,理财,工资,退款,其他)并推断简短中文花销目的(12字内)。" +
            "时间=$timeStr，方向=$direction，渠道=$channel，金额=${yuan}元，商户=${merchant.ifBlank { "未知" }}。" +
            "仅输出严格JSON：{\"category\":\"餐饮\",\"purpose\":\"午餐\"}"

        val payload = JSONObject().apply {
            put("model", prefs.llmModel.ifBlank { "deepseek-flash" })
            put("temperature", 0.1)
            put("max_tokens", 80)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", "只输出合法JSON，不要任何解释。"))
                put(JSONObject().put("role", "user").put("content", prompt))
            })
        }
        return try {
            val base = prefs.llmBaseUrl.trimEnd('/')
            val chatUrl = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
            val req = Request.Builder()
                .url(chatUrl)
                .header("Authorization", "Bearer ${prefs.llmApiKey}")
                .post(payload.toString().toRequestBody(jsonType))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                val content = JSONObject(raw)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                val match = Regex("\\{[\\s\\S]*?\\}").find(content) ?: return null
                val parsed = JSONObject(match.value)
                val cat = parsed.optString("category", "其他").trim()
                val purpose = parsed.optString("purpose", "").trim().take(40)
                if (purpose.isBlank()) null else (cat to purpose)
            }
        } catch (_: Exception) {
            null
        }
    }

    // --- 月度全量应付账单汇总 API（会员与账单页顶部月度切换块） ---
    fun fetchMonthlyCommitmentSummary(ym: String, owner: String = "me"): MonthlyCommitmentSummary? {
        if (baseUrl().isBlank()) return null
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/commitments/monthly-summary?ym=$ym&owner=$owner").get().build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover null
                    OverviewParser.parseMonthlyCommitmentSummaryJson(JSONObject(resp.body?.string().orEmpty()))
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    // --- 6大类月度预算智能规划 API ---
    fun fetchBudgetPlan(ym: String, owner: String = "me"): BudgetPlanData? {
        if (baseUrl().isBlank()) return null
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/budget-plan?ym=$ym&owner=$owner").get().build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover null
                    OverviewParser.parseBudgetPlanJson(JSONObject(resp.body?.string().orEmpty()))
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun applyBudgetSuggestion(ym: String, owner: String = "me"): BudgetPlanData? {
        if (baseUrl().isBlank()) return null
        val body = JSONObject().apply {
            put("ym", ym)
            put("owner", owner)
            put("sync_global_budget", true)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/budget-plan/apply-suggestion")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover null
                    val p = JSONObject(resp.body?.string().orEmpty()).optJSONObject("plan") ?: return@executeWithAutoFailover null
                    OverviewParser.parseBudgetPlanJson(p)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun saveBudgetPlan(ym: String, owner: String, items: List<Pair<String, Long>>): BudgetPlanData? {
        if (baseUrl().isBlank()) return null
        val arr = JSONArray()
        items.forEach { (k, cents) ->
            arr.put(JSONObject().put("group_key", k).put("budget_cents", cents))
        }
        val body = JSONObject().apply {
            put("ym", ym)
            put("owner", owner)
            put("items", arr)
            put("sync_global_budget", true)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/budget-plan")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover null
                    val p = JSONObject(resp.body?.string().orEmpty()).optJSONObject("plan") ?: return@executeWithAutoFailover null
                    OverviewParser.parseBudgetPlanJson(p)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    // --- 近期手动计划预付款 / 跨月自动顺延备忘 API ---
    fun fetchPlannedExpenses(owner: String = "me", includeSettled: Boolean = false): List<PlannedExpenseItem>? {
        if (baseUrl().isBlank()) return null
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/planned-expenses?owner=$owner&include_settled=$includeSettled")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover null
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("items")
                    OverviewParser.parsePlannedExpenseArray(arr)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun createPlannedExpense(
        title: String,
        amountCents: Long,
        groupKey: String,
        targetYm: String,
        expectedDate: String,
        autoRollover: Boolean,
        owner: String,
        note: String
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            put("title", title)
            put("amount_cents", amountCents)
            put("group_key", groupKey)
            put("target_ym", targetYm)
            put("expected_date", expectedDate)
            put("auto_rollover", autoRollover)
            put("owner", owner)
            put("note", note)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/planned-expenses")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun updatePlannedExpense(
        itemId: Long,
        title: String,
        amountCents: Long,
        groupKey: String,
        targetYm: String,
        autoRollover: Boolean,
        note: String
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            put("title", title)
            put("amount_cents", amountCents)
            put("group_key", groupKey)
            put("target_ym", targetYm)
            put("auto_rollover", autoRollover)
            put("note", note)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/planned-expenses/$itemId")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun settlePlannedExpense(itemId: Long, createTransaction: Boolean): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().put("create_transaction", createTransaction).toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/planned-expenses/$itemId/settle")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun rolloverPlannedExpenseNextMonth(itemId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/planned-expenses/$itemId/rollover-next")
                    .post("{}".toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun deletePlannedExpense(itemId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/planned-expenses/$itemId").delete().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    // --- 多账号登录 / 邀请码自助注册 / 密码与邀请码管理 API ---
    private fun parseAuthUser(o: JSONObject): AuthUserInfo = AuthUserInfo(
        id = o.optLong("id", 1L),
        username = o.optString("username", "admin"),
        displayName = o.optString("display_name", o.optString("username", "admin")),
        isAdmin = o.optBoolean("is_admin", false),
        monthlyBudgetCents = o.optLong("monthly_budget_cents", 0L),
        custodyName = o.optString("custody_name", "亲属卡/代管"),
        txCount = o.optInt("tx_count", 0),
        subCount = o.optInt("sub_count", 0)
    )

    private fun extractErrorDetail(raw: String, httpCode: Int): String {
        return try {
            JSONObject(raw).optString("detail", "").ifBlank { "请求失败 (HTTP $httpCode)" }
        } catch (_: Exception) {
            "请求失败 (HTTP $httpCode)"
        }
    }

    fun fetchAuthMe(): Pair<AuthMeData?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/auth/me").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    }
                    val root = JSONObject(raw)
                    val userObj = root.optJSONObject("user") ?: return@executeWithAutoFailover null to "数据格式异常"
                    val users = mutableListOf<AuthUserInfo>()
                    val arr = root.optJSONArray("users")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            users.add(parseAuthUser(arr.getJSONObject(i)))
                        }
                    }
                    AuthMeData(
                        user = parseAuthUser(userObj),
                        authMode = root.optString("auth_mode", "legacy_token"),
                        registrationInviteCode = root.optString("registration_invite_code", ""),
                        users = users
                    ) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "连接失败")
        }
    }

    fun login(username: String, password: String): AuthLoginResult {
        if (baseUrl().isBlank()) return AuthLoginResult(ok = false, error = "未配置服务器地址")
        val body = JSONObject().apply {
            put("username", username.trim())
            put("password", password)
            put("device_name", prefs.deviceName)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = Request.Builder()
                    .url("$activeBase/api/auth/login")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@executeWithAutoFailover AuthLoginResult(ok = false, error = extractErrorDetail(raw, resp.code))
                    }
                    val root = JSONObject(raw)
                    val tok = root.optString("token", "")
                    val userObj = root.optJSONObject("user")
                    if (tok.isBlank() || userObj == null) {
                        return@executeWithAutoFailover AuthLoginResult(ok = false, error = "服务器未返回会话令牌")
                    }
                    AuthLoginResult(ok = true, token = tok, user = parseAuthUser(userObj))
                }
            }
        } catch (e: Exception) {
            AuthLoginResult(ok = false, error = "连接失败：${e.message}")
        }
    }

    fun register(username: String, password: String, displayName: String, inviteCode: String): AuthLoginResult {
        if (baseUrl().isBlank()) return AuthLoginResult(ok = false, error = "未配置服务器地址")
        val body = JSONObject().apply {
            put("username", username.trim())
            put("password", password)
            put("display_name", displayName.trim())
            put("invite_code", inviteCode.trim())
            put("device_name", prefs.deviceName)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = Request.Builder()
                    .url("$activeBase/api/auth/register")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@executeWithAutoFailover AuthLoginResult(ok = false, error = extractErrorDetail(raw, resp.code))
                    }
                    val root = JSONObject(raw)
                    val tok = root.optString("token", "")
                    val userObj = root.optJSONObject("user")
                    if (tok.isBlank() || userObj == null) {
                        return@executeWithAutoFailover AuthLoginResult(ok = false, error = "服务器未返回会话令牌")
                    }
                    AuthLoginResult(ok = true, token = tok, user = parseAuthUser(userObj))
                }
            }
        } catch (e: Exception) {
            AuthLoginResult(ok = false, error = "连接失败：${e.message}")
        }
    }

    fun changePassword(oldPassword: String, newPassword: String): Pair<Boolean, String> {
        if (baseUrl().isBlank()) return false to "未配置服务器地址"
        val body = JSONObject().apply {
            put("old_password", oldPassword)
            put("new_password", newPassword)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/auth/change-password")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) true to "密码修改成功"
                    else false to extractErrorDetail(raw, resp.code)
                }
            }
        } catch (e: Exception) {
            false to "连接失败：${e.message}"
        }
    }

    fun updateInviteCode(inviteCode: String): Pair<Boolean, String> {
        if (baseUrl().isBlank()) return false to "未配置服务器地址"
        val body = JSONObject().put("invite_code", inviteCode.trim()).toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/auth/invite-code")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        if (inviteCode.isBlank()) true to "已清空邀请码（已暂停新账号注册）"
                        else true to "邀请码已更新为：$inviteCode"
                    } else {
                        false to extractErrorDetail(raw, resp.code)
                    }
                }
            }
        } catch (e: Exception) {
            false to "连接失败：${e.message}"
        }
    }

    fun logout(): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/auth/logout")
                    .post("{}".toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun fetchAuthSessions(): Pair<List<AuthSessionItem>?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/auth/sessions").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    }
                    val arr = JSONObject(raw).optJSONArray("sessions")
                    val list = mutableListOf<AuthSessionItem>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            list.add(
                                AuthSessionItem(
                                    id = o.optLong("id", 0L),
                                    deviceName = o.optString("device_name", "未命名设备"),
                                    createdAt = o.optLong("created_at", 0L),
                                    lastUsedAt = o.optLong("last_used_at", 0L),
                                    isCurrent = o.optBoolean("is_current", false)
                                )
                            )
                        }
                    }
                    list to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "连接失败")
        }
    }

    fun revokeAuthSession(sessionId: Long): Pair<Boolean, String> {
        if (baseUrl().isBlank()) return false to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/auth/sessions/$sessionId").delete().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) true to "已下线该设备"
                    else false to extractErrorDetail(raw, resp.code)
                }
            }
        } catch (e: Exception) {
            false to (e.message ?: "操作失败")
        }
    }

    fun revokeOtherSessions(): Pair<Int?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/auth/sessions/revoke-others")
                    .post("{}".toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        JSONObject(raw).optInt("revoked", 0) to null
                    } else {
                        null to extractErrorDetail(raw, resp.code)
                    }
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "操作失败")
        }
    }

    // --- 加密短信验证码中继 API（云端纯内存存 ChaCha20-Poly1305 密文、仅下发到达信号） ---
    fun pushEncryptedOtp(blob: EncryptedOtpBlob, ttlSeconds: Int = 300): Pair<Boolean, String> {
        if (baseUrl().isBlank()) return false to "未配置服务器地址"
        val body = JSONObject().apply {
            put("source_device", blob.sourceDevice.ifBlank { prefs.deviceName })
            put("cipher", blob.cipher)
            put("salt_b64", blob.saltB64)
            put("nonce_b64", blob.nonceB64)
            put("ct_b64", blob.ctB64)
            put("ttl_seconds", ttlSeconds)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/otp/push")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) true to "已加密推送至云端中继"
                    else false to extractErrorDetail(raw, resp.code)
                }
            }
        } catch (e: Exception) {
            false to (e.message ?: "连接失败")
        }
    }

    fun fetchOtpStatus(): Pair<OtpStatusData?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/otp/status").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val o = JSONObject(raw)
                    val arr = o.optJSONArray("items")
                    val items = mutableListOf<OtpArrivalItem>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val it = arr.getJSONObject(i)
                            items.add(
                                OtpArrivalItem(
                                    id = it.optString("id", ""),
                                    sourceDevice = it.optString("source_device", "Android"),
                                    cipher = it.optString("cipher", SmsOtpCrypto.CIPHER_ID),
                                    createdAt = it.optLong("created_at", 0L),
                                    expiresAt = it.optLong("expires_at", 0L),
                                    remainingSeconds = it.optInt("remaining_seconds", 0)
                                )
                            )
                        }
                    }
                    OtpStatusData(
                        hasNew = o.optBoolean("has_new", items.isNotEmpty()),
                        count = o.optInt("count", items.size),
                        latestId = o.optString("latest_id", ""),
                        latestSourceDevice = o.optString("latest_source_device", ""),
                        latestCreatedAt = o.optLong("latest_created_at", 0L),
                        latestExpiresAt = o.optLong("latest_expires_at", 0L),
                        latestRemainingSeconds = o.optInt("latest_remaining_seconds", 0),
                        items = items
                    ) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "连接失败")
        }
    }

    fun pullEncryptedOtp(otpId: String? = null, burnAfterRead: Boolean = true): Pair<EncryptedOtpBlob?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val body = JSONObject().put("burn_after_read", burnAfterRead).toString()
        val path = if (otpId.isNullOrBlank()) "/api/otp/pull-latest" else "/api/otp/$otpId/pull"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase$path")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val root = JSONObject(raw)
                    val item = root.optJSONObject("item")
                        ?: return@executeWithAutoFailover null to "当前云端暂无待拉取的加密验证码"
                    EncryptedOtpBlob(
                        id = item.optString("id", ""),
                        sourceDevice = item.optString("source_device", ""),
                        cipher = item.optString("cipher", SmsOtpCrypto.CIPHER_ID),
                        saltB64 = item.optString("salt_b64", ""),
                        nonceB64 = item.optString("nonce_b64", ""),
                        ctB64 = item.optString("ct_b64", ""),
                        createdAt = item.optLong("created_at", 0L),
                        expiresAt = item.optLong("expires_at", 0L),
                        remainingSeconds = item.optInt("remaining_seconds", 0),
                        burned = item.optBoolean("burned", burnAfterRead)
                    ) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "连接失败")
        }
    }

    fun clearServerOtps(): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/otp/clear").delete().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 零延迟长轮询：等待云端有新加密验证码到达（仅返回到达信号，绝不返回密文） */
    fun waitOtpArrival(sinceId: String = "", timeoutSec: Int = 25): Pair<OtpStatusData?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val safeSince = java.net.URLEncoder.encode(sinceId.trim(), "UTF-8")
        val clamped = timeoutSec.coerceIn(5, 30)
        return try {
            val activeBase = baseUrl()
            val req = authBuilder("$activeBase/api/otp/wait?since_id=$safeSince&timeout=$clamped").get().build()
            otpLongPollClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return null to extractErrorDetail(raw, resp.code)
                val o = JSONObject(raw)
                val arr = o.optJSONArray("items")
                val items = mutableListOf<OtpArrivalItem>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val it = arr.getJSONObject(i)
                        items.add(
                            OtpArrivalItem(
                                id = it.optString("id", ""),
                                sourceDevice = it.optString("source_device", "Android"),
                                cipher = it.optString("cipher", SmsOtpCrypto.CIPHER_ID),
                                createdAt = it.optLong("created_at", 0L),
                                expiresAt = it.optLong("expires_at", 0L),
                                remainingSeconds = it.optInt("remaining_seconds", 0)
                            )
                        )
                    }
                }
                OtpStatusData(
                    hasNew = o.optBoolean("has_new", items.isNotEmpty()),
                    count = o.optInt("count", items.size),
                    latestId = o.optString("latest_id", ""),
                    latestSourceDevice = o.optString("latest_source_device", ""),
                    latestCreatedAt = o.optLong("latest_created_at", 0L),
                    latestExpiresAt = o.optLong("latest_expires_at", 0L),
                    latestRemainingSeconds = o.optInt("latest_remaining_seconds", 0),
                    items = items
                ) to null
            }
        } catch (e: Exception) {
            null to (e.message ?: "连接中断")
        }
    }

    // --- 课程表与考试/学习备忘接口 ---

    fun fetchScheduleBundle(): Pair<ScheduleBundle?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/bundle").get().build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val parsed = ScheduleParser.parseBundleJson(raw)
                    if (parsed != null) parsed to null else null to "课表数据解析失败"
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "加载课表失败")
        }
    }

    fun updateScheduleSettings(
        termName: String? = null,
        termStartDate: String? = null,
        totalWeeks: Int? = null,
        timeSlots: List<TimeSlotItem>? = null
    ): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().apply {
            if (termName != null) put("term_name", termName.trim())
            if (termStartDate != null) put("term_start_date", termStartDate.trim())
            if (totalWeeks != null) put("total_weeks", totalWeeks.coerceIn(1, 30))
            if (timeSlots != null && timeSlots.isNotEmpty()) {
                put("time_slots", JSONArray().apply {
                    timeSlots.forEach { slot ->
                        put(JSONObject().apply {
                            put("node", slot.node)
                            put("start", slot.start)
                            put("end", slot.end)
                        })
                    }
                })
            }
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/settings")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun createCourse(course: CourseItem): Boolean {
        if (baseUrl().isBlank()) return false
        val body = courseJsonBody(course).toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/courses")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun updateCourse(courseId: Long, course: CourseItem): Boolean {
        if (baseUrl().isBlank()) return false
        val body = courseJsonBody(course).toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/courses/$courseId")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun deleteCourse(courseId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/courses/$courseId").delete().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun importCoursesBatch(
        courses: List<CourseItem>,
        replaceAll: Boolean = false,
        termName: String? = null
    ): Pair<Boolean, Int> {
        if (baseUrl().isBlank()) return false to 0
        val arr = JSONArray().apply {
            courses.forEach { put(courseJsonBody(it)) }
        }
        val body = JSONObject().apply {
            put("replace_all", replaceAll)
            if (!termName.isNullOrBlank()) put("term_name", termName.trim())
            put("courses", arr)
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/courses/import-batch")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover false to 0
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    true to obj.optInt("inserted_count", 0)
                }
            }
        } catch (_: Exception) {
            false to 0
        }
    }

    fun createStudyMemo(memo: StudyMemoItem): Boolean {
        if (baseUrl().isBlank()) return false
        val body = memoJsonBody(memo).toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/memos")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun updateStudyMemo(memoId: Long, memo: StudyMemoItem): Boolean {
        if (baseUrl().isBlank()) return false
        val body = memoJsonBody(memo).toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/memos/$memoId")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun toggleStudyMemoDone(memoId: Long, isDone: Boolean): Boolean {
        if (baseUrl().isBlank()) return false
        val body = JSONObject().put("is_done", isDone).toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/memos/$memoId")
                    .put(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun deleteStudyMemo(memoId: Long): Boolean {
        if (baseUrl().isBlank()) return false
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/memos/$memoId").delete().build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun importStudyMemosBatch(memos: List<StudyMemoItem>): Pair<Boolean, Int> {
        if (baseUrl().isBlank()) return false to 0
        val arr = JSONArray().apply {
            memos.forEach { put(memoJsonBody(it)) }
        }
        val body = JSONObject().put("memos", arr).toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/memos/import-batch")
                    .post(body.toRequestBody(jsonType))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@executeWithAutoFailover false to 0
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    true to obj.optInt("inserted_count", 0)
                }
            }
        } catch (_: Exception) {
            false to 0
        }
    }

    fun parseScheduleScreenshot(
        imageBase64: String,
        mimeType: String = "image/jpeg",
        ocrLines: List<String> = emptyList(),
        hint: String = "auto"
    ): Pair<ScheduleScreenshotParseResult?, String?> {
        if (baseUrl().isBlank()) return null to "未配置服务器地址"
        val body = JSONObject().apply {
            put("image_base64", imageBase64)
            put("mime_type", mimeType)
            put("ocr_lines", JSONArray().apply { ocrLines.forEach { put(it) } })
            put("hint", hint)
            if (prefs.llmEnabled && prefs.llmApiKey.isNotBlank()) {
                put("client_llm_api_key", prefs.llmApiKey)
                put("client_llm_base_url", prefs.llmBaseUrl)
                put("client_llm_model", prefs.llmVisionModel.ifBlank { prefs.llmModel })
            }
        }.toString()
        return try {
            executeWithAutoFailover { activeBase ->
                val req = authBuilder("$activeBase/api/schedule/parse-screenshot")
                    .post(body.toRequestBody(jsonType))
                    .build()
                visionClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) return@executeWithAutoFailover null to extractErrorDetail(raw, resp.code)
                    val resObj = JSONObject(raw).optJSONObject("result")
                        ?: return@executeWithAutoFailover null to "未返回有效识别结果"
                    ScheduleParser.parseScreenshotResultJson(resObj) to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "截图解析失败")
        }
    }

    private fun courseJsonBody(c: CourseItem): JSONObject = JSONObject().apply {
        put("name", c.name.trim())
        put("room", c.room.trim())
        put("teacher", c.teacher.trim())
        put("day_of_week", c.dayOfWeek.coerceIn(1, 7))
        put("start_node", c.startNode.coerceIn(1, 14))
        put("step", c.step.coerceIn(1, 6))
        put("start_week", c.startWeek.coerceIn(1, 30))
        put("end_week", c.endWeek.coerceAtLeast(c.startWeek).coerceIn(1, 30))
        put("week_type", c.weekType.ifBlank { "all" })
        put("color_hex", c.colorHex)
        put("note", c.note.trim())
    }

    private fun memoJsonBody(m: StudyMemoItem): JSONObject = JSONObject().apply {
        put("kind", m.kind.ifBlank { "exam" })
        put("course_name", m.courseName.trim())
        put("title", m.title.trim())
        put("exam_date", m.examDate.trim())
        put("start_time", m.startTime.trim())
        put("end_time", m.endTime.trim())
        put("location", m.location.trim())
        put("seat", m.seat.trim())
        put("remind_days_before", m.remindDaysBefore.coerceIn(0, 30))
        put("is_done", m.isDone)
        put("color_hex", m.colorHex)
        put("note", m.note.trim())
    }

    companion object {
        private val lastDiscoveryTime = AtomicLong(0L)

        /**
         * 全应用共享的单一 OkHttp 基类实例：
         * - 所有 BackendClient / AppUpdater 通过 .newBuilder() 派生，共享同一个 TCP/TLS Keep-Alive 连接池与线程池；
         * - 提高同主机最大并发数至 12，配合首页并发刷新彻底消除线程池泄漏与连接反复握手延迟。
         */
        private val sharedBaseClient: OkHttpClient by lazy {
            val dispatcher = Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 12
            }
            OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
                .retryOnConnectionFailure(true)
                .build()
        }

        internal fun sharedOkHttpClient(): OkHttpClient = sharedBaseClient

        /** 判断服务器地址是否为私有局域网/本地 mDNS 地址（若是公网域名或云端 HTTPS 则返回 false） */
        fun isPrivateLanUrl(url: String): Boolean {
            val trimmed = url.trim().lowercase()
            if (trimmed.isBlank()) return true
            if (trimmed.startsWith("https://")) return false
            val host = try {
                java.net.URI(trimmed).host?.lowercase().orEmpty()
            } catch (_: Exception) {
                ""
            }
            if (host.isBlank()) return true
            if (host == "localhost" || host.endsWith(".local")) return true
            if (host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("127.")) return true
            if (host.startsWith("172.")) {
                val second = host.split(".").getOrNull(1)?.toIntOrNull() ?: 0
                if (second in 16..31) return true
            }
            return false
        }
    }
}
