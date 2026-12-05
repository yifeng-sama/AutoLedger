package com.autoledger.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class LedgerDbHelper private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    private val _dataVersion = MutableStateFlow(0L)
    val dataVersion: StateFlow<Long> = _dataVersion.asStateFlow()

    private fun bumpVersion() {
        _dataVersion.value = _dataVersion.value + 1
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE local_transactions (
                local_id INTEGER PRIMARY KEY AUTOINCREMENT,
                client_event_id TEXT NOT NULL UNIQUE,
                server_id INTEGER,
                occurred_at INTEGER NOT NULL,
                amount_cents INTEGER NOT NULL,
                direction TEXT NOT NULL DEFAULT 'expense',
                channel TEXT NOT NULL,
                payment_method TEXT NOT NULL DEFAULT '',
                card_last4 TEXT NOT NULL DEFAULT '',
                merchant TEXT NOT NULL DEFAULT '',
                category TEXT NOT NULL DEFAULT '其他',
                purpose TEXT NOT NULL DEFAULT '',
                purpose_source TEXT NOT NULL DEFAULT 'auto',
                device_name TEXT NOT NULL DEFAULT '',
                raw_text TEXT NOT NULL DEFAULT '',
                owner TEXT NOT NULL DEFAULT 'me',
                tx_kind TEXT NOT NULL DEFAULT 'normal',
                reimburse_status TEXT NOT NULL DEFAULT 'none',
                reimburse_amount_cents INTEGER NOT NULL DEFAULT 0,
                reimburse_note TEXT NOT NULL DEFAULT '',
                aa_total_people INTEGER NOT NULL DEFAULT 0,
                aa_include_self INTEGER NOT NULL DEFAULT 1,
                aa_settled_people INTEGER NOT NULL DEFAULT 0,
                aa_settled_cents INTEGER NOT NULL DEFAULT 0,
                confirm_status TEXT NOT NULL DEFAULT 'confirmed',
                sync_state TEXT NOT NULL DEFAULT 'PENDING',
                is_deleted INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_local_tx_time ON local_transactions(occurred_at DESC)")
        db.execSQL("CREATE INDEX idx_local_tx_sync ON local_transactions(sync_state)")

        db.execSQL(
            """
            CREATE TABLE merchant_memory (
                merchant_key TEXT PRIMARY KEY,
                category TEXT NOT NULL,
                purpose TEXT NOT NULL DEFAULT '',
                hit_count INTEGER NOT NULL DEFAULT 1,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        createPickupCodesTable(db)
    }

    private fun createPickupCodesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS local_pickup_codes (
                local_id INTEGER PRIMARY KEY AUTOINCREMENT,
                server_id INTEGER,
                code TEXT NOT NULL,
                station TEXT NOT NULL DEFAULT '',
                carrier TEXT NOT NULL DEFAULT '',
                raw_text TEXT NOT NULL DEFAULT '',
                sender TEXT NOT NULL DEFAULT '',
                source_device TEXT NOT NULL DEFAULT '',
                received_at INTEGER NOT NULL,
                is_picked INTEGER NOT NULL DEFAULT 0,
                picked_at INTEGER NOT NULL DEFAULT 0,
                note TEXT NOT NULL DEFAULT '',
                sync_state TEXT NOT NULL DEFAULT 'PENDING',
                is_deleted INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_local_pickup_status ON local_pickup_codes(is_deleted, is_picked, received_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // 无损升级：保留手机本地全部历史账单与商户记忆
            val existing = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(local_transactions)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    if (nameIdx >= 0) existing.add(c.getString(nameIdx))
                }
            }
            val cols = listOf(
                "owner" to "TEXT NOT NULL DEFAULT 'me'",
                "tx_kind" to "TEXT NOT NULL DEFAULT 'normal'",
                "reimburse_status" to "TEXT NOT NULL DEFAULT 'none'",
                "reimburse_amount_cents" to "INTEGER NOT NULL DEFAULT 0",
                "reimburse_note" to "TEXT NOT NULL DEFAULT ''"
            )
            for ((col, def) in cols) {
                if (col !in existing) {
                    db.execSQL("ALTER TABLE local_transactions ADD COLUMN $col $def")
                }
            }
        }
        if (oldVersion < 3) {
            createPickupCodesTable(db)
        }
        if (oldVersion < 4) {
            val existing = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(local_transactions)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    if (nameIdx >= 0) existing.add(c.getString(nameIdx))
                }
            }
            if ("confirm_status" !in existing) {
                db.execSQL("ALTER TABLE local_transactions ADD COLUMN confirm_status TEXT NOT NULL DEFAULT 'confirmed'")
            }
            // 无损升级：把旧版仍在 3 分钟缓冲态的本地记录转为云端待确认 + 立刻可上传
            db.execSQL(
                "UPDATE local_transactions SET confirm_status = 'pending', sync_state = 'PENDING' WHERE sync_state = 'AWAITING_CONFIRM' AND is_deleted = 0"
            )
        }
        if (oldVersion < 5) {
            val existing = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(local_transactions)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    if (nameIdx >= 0) existing.add(c.getString(nameIdx))
                }
            }
            val aaCols = listOf(
                "aa_total_people" to "INTEGER NOT NULL DEFAULT 0",
                "aa_include_self" to "INTEGER NOT NULL DEFAULT 1",
                "aa_settled_people" to "INTEGER NOT NULL DEFAULT 0",
                "aa_settled_cents" to "INTEGER NOT NULL DEFAULT 0"
            )
            for ((col, def) in aaCols) {
                if (col !in existing) {
                    db.execSQL("ALTER TABLE local_transactions ADD COLUMN $col $def")
                }
            }
        }
    }

    @Synchronized
    fun insert(tx: LocalTransaction): Long {
        val id = writableDatabase.insertWithOnConflict("local_transactions", null, toValues(tx), SQLiteDatabase.CONFLICT_REPLACE)
        bumpVersion()
        return id
    }

    @Synchronized
    fun update(tx: LocalTransaction) {
        val values = toValues(tx)
        writableDatabase.update(
            "local_transactions",
            values,
            "client_event_id = ?",
            arrayOf(tx.clientEventId)
        )
        bumpVersion()
    }

    @Synchronized
    fun findByClientEventId(clientEventId: String): LocalTransaction? {
        readableDatabase.rawQuery(
            "SELECT * FROM local_transactions WHERE client_event_id = ? LIMIT 1",
            arrayOf(clientEventId)
        ).use { c ->
            return if (c.moveToFirst()) fromCursor(c) else null
        }
    }

    @Synchronized
    fun findRecentCandidates(
        amountCents: Long,
        direction: String,
        occurredAt: Long,
        windowMs: Long
    ): List<LocalTransaction> {
        val minTs = occurredAt - windowMs
        val maxTs = occurredAt + windowMs
        val list = mutableListOf<LocalTransaction>()
        readableDatabase.rawQuery(
            """
            SELECT * FROM local_transactions
            WHERE is_deleted = 0
              AND tx_kind = 'normal'
              AND direction = ?
              AND amount_cents = ?
              AND occurred_at BETWEEN ? AND ?
            ORDER BY ABS(occurred_at - ?) ASC
            LIMIT 10
            """.trimIndent(),
            arrayOf(direction, amountCents.toString(), minTs.toString(), maxTs.toString(), occurredAt.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(fromCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun listVisible(limit: Int = 200): List<LocalTransaction> {
        val list = mutableListOf<LocalTransaction>()
        readableDatabase.rawQuery(
            "SELECT * FROM local_transactions WHERE is_deleted = 0 ORDER BY occurred_at DESC, local_id DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(fromCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun listUnsyncedForMonth(startMs: Long, endMsExcl: Long, owner: String): List<LocalTransaction> {
        val list = mutableListOf<LocalTransaction>()
        readableDatabase.rawQuery(
            """
            SELECT * FROM local_transactions
            WHERE is_deleted = 0
              AND confirm_status = ?
              AND owner = ?
              AND occurred_at >= ?
              AND occurred_at < ?
              AND sync_state IN (?, ?)
            ORDER BY occurred_at DESC
            """.trimIndent(),
            arrayOf(
                ConfirmStatus.CONFIRMED,
                owner,
                startMs.toString(),
                endMsExcl.toString(),
                SyncState.PENDING,
                SyncState.PENDING_UPDATE
            )
        ).use { c ->
            while (c.moveToNext()) {
                list.add(fromCursor(c))
            }
        }
        return list
    }

    /** 列出本机尚未上传成功的「待确认」记录（跨月/跨账本统一呈现，绝不混入正式账本统计） */
    @Synchronized
    fun listAllUnsyncedPendingConfirm(): List<LocalTransaction> {
        val list = mutableListOf<LocalTransaction>()
        readableDatabase.rawQuery(
            """
            SELECT * FROM local_transactions
            WHERE is_deleted = 0
              AND confirm_status = ?
              AND sync_state IN (?, ?, ?)
            ORDER BY occurred_at DESC
            """.trimIndent(),
            arrayOf(
                ConfirmStatus.PENDING,
                SyncState.PENDING,
                SyncState.PENDING_UPDATE,
                SyncState.AWAITING_CONFIRM
            )
        ).use { c ->
            while (c.moveToNext()) {
                list.add(fromCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun listNeedingSync(limit: Int = 100): List<LocalTransaction> {
        val list = mutableListOf<LocalTransaction>()
        readableDatabase.rawQuery(
            """
            SELECT * FROM local_transactions
            WHERE sync_state IN (?, ?, ?, ?)
            ORDER BY occurred_at ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(
                SyncState.PENDING,
                SyncState.PENDING_UPDATE,
                SyncState.PENDING_DELETE,
                SyncState.AWAITING_CONFIRM,
                limit.toString()
            )
        ).use { c ->
            while (c.moveToNext()) {
                list.add(fromCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun countPendingSync(): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM local_transactions WHERE sync_state IN (?, ?, ?, ?)",
            arrayOf(SyncState.AWAITING_CONFIRM, SyncState.PENDING, SyncState.PENDING_UPDATE, SyncState.PENDING_DELETE)
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun confirmTransaction(clientEventId: String): LocalTransaction? {
        val existing = findByClientEventId(clientEventId) ?: return null
        if (existing.isDeleted) return null
        val neverUploaded = existing.serverId == null &&
            (existing.syncState == SyncState.PENDING || existing.syncState == SyncState.AWAITING_CONFIRM)
        val nextSyncState = when {
            neverUploaded -> SyncState.PENDING
            existing.confirmStatus == ConfirmStatus.PENDING -> SyncState.PENDING_UPDATE
            existing.syncState == SyncState.SYNCED || existing.syncState == SyncState.MERGED -> existing.syncState
            else -> SyncState.PENDING_UPDATE
        }
        val updated = existing.copy(
            confirmStatus = ConfirmStatus.CONFIRMED,
            syncState = nextSyncState,
            updatedAt = System.currentTimeMillis()
        )
        update(updated)
        return updated
    }

    @Synchronized
    fun markConfirmedFromServer(clientEventId: String, serverId: Long? = null): LocalTransaction? {
        val existing = findByClientEventId(clientEventId) ?: return null
        val updated = existing.copy(
            serverId = serverId ?: existing.serverId,
            confirmStatus = ConfirmStatus.CONFIRMED,
            syncState = SyncState.SYNCED,
            updatedAt = System.currentTimeMillis()
        )
        update(updated)
        return updated
    }

    @Synchronized
    fun updatePurposeByUser(
        clientEventId: String,
        newPurpose: String,
        newCategory: String? = null,
        newOwner: String? = null,
        newReimburseStatus: String? = null,
        newReimburseAmountCents: Long? = null,
        newAmountCents: Long? = null,
        newMerchant: String? = null,
        newOccurredAt: Long? = null,
        newAaTotalPeople: Int? = null,
        newAaIncludeSelf: Boolean? = null
    ): LocalTransaction? {
        val existing = findByClientEventId(clientEventId) ?: return null
        val neverUploaded = existing.serverId == null &&
            (existing.syncState == SyncState.PENDING || existing.syncState == SyncState.AWAITING_CONFIRM)
        val nextSyncState = if (neverUploaded) SyncState.PENDING else SyncState.PENDING_UPDATE
        var cleanedPurpose = newPurpose.trim()
        var resolvedOwner = newOwner ?: existing.owner
        // 快捷口令：在通知栏回复以 @ 开头（如 "@买奶茶"）即可直接归入亲属卡/代管
        if (cleanedPurpose.startsWith("@") || cleanedPurpose.startsWith("亲属卡 ")) {
            resolvedOwner = "custody"
            cleanedPurpose = cleanedPurpose.removePrefix("@").removePrefix("亲属卡 ").trim()
        }
        val nextReimbStatus = newReimburseStatus ?: existing.reimburseStatus
        val updated = existing.copy(
            purpose = cleanedPurpose.ifBlank { existing.purpose },
            category = newCategory?.takeIf { it.isNotBlank() } ?: existing.category,
            owner = resolvedOwner,
            reimburseStatus = nextReimbStatus,
            reimburseAmountCents = newReimburseAmountCents ?: existing.reimburseAmountCents,
            amountCents = newAmountCents?.takeIf { it > 0L } ?: existing.amountCents,
            merchant = newMerchant?.trim() ?: existing.merchant,
            occurredAt = newOccurredAt?.takeIf { it > 0L } ?: existing.occurredAt,
            aaTotalPeople = if (nextReimbStatus == "none") 0 else (newAaTotalPeople ?: existing.aaTotalPeople),
            aaIncludeSelf = newAaIncludeSelf ?: existing.aaIncludeSelf,
            aaSettledPeople = if (nextReimbStatus == "none") 0 else existing.aaSettledPeople,
            aaSettledCents = if (nextReimbStatus == "none") 0L else existing.aaSettledCents,
            purposeSource = "user",
            confirmStatus = ConfirmStatus.CONFIRMED,
            syncState = nextSyncState,
            updatedAt = System.currentTimeMillis()
        )
        update(updated)
        if (updated.txKind == "normal" && updated.merchant.length >= 2) {
            upsertMerchantMemory(updated.merchant, updated.category, updated.purpose)
        }
        return updated
    }

    @Synchronized
    fun markDeleted(clientEventId: String, serverAlreadyDeleted: Boolean = false): LocalTransaction? {
        val existing = findByClientEventId(clientEventId) ?: return null
        val nextSyncState = if (serverAlreadyDeleted) SyncState.SYNCED else SyncState.PENDING_DELETE
        val updated = existing.copy(
            isDeleted = true,
            syncState = nextSyncState,
            updatedAt = System.currentTimeMillis()
        )
        update(updated)
        return updated
    }

    @Synchronized
    fun getMerchantMemory(merchant: String): MerchantMemory? {
        val key = merchant.trim().lowercase()
        if (key.length < 2) return null
        readableDatabase.rawQuery(
            "SELECT * FROM merchant_memory WHERE merchant_key = ? LIMIT 1",
            arrayOf(key)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return MerchantMemory(
                merchantKey = c.getString(c.getColumnIndexOrThrow("merchant_key")),
                category = c.getString(c.getColumnIndexOrThrow("category")),
                purpose = c.getString(c.getColumnIndexOrThrow("purpose")),
                hitCount = c.getInt(c.getColumnIndexOrThrow("hit_count")),
                updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"))
            )
        }
    }

    @Synchronized
    fun upsertMerchantMemory(merchant: String, category: String, purpose: String) {
        val key = merchant.trim().lowercase()
        if (key.length < 2) return
        val existing = getMerchantMemory(key)
        val cv = ContentValues().apply {
            put("merchant_key", key)
            put("category", category)
            put("purpose", purpose.trim().ifEmpty { existing?.purpose ?: "" })
            put("hit_count", (existing?.hitCount ?: 0) + 1)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("merchant_memory", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun setMerchantMemory(merchantKey: String, category: String, purpose: String) {
        val key = merchantKey.trim().lowercase()
        if (key.length < 2) return
        val existing = getMerchantMemory(key)
        val cv = ContentValues().apply {
            put("merchant_key", key)
            put("category", category.trim().ifEmpty { "其他" })
            put("purpose", purpose.trim())
            put("hit_count", (existing?.hitCount ?: 1).coerceAtLeast(1))
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("merchant_memory", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun deleteMerchantMemory(merchantKey: String) {
        val key = merchantKey.trim().lowercase()
        if (key.isEmpty()) return
        writableDatabase.delete("merchant_memory", "merchant_key = ?", arrayOf(key))
    }

    // --- 本地取件码离线表（收短信秒级落盘，立即可见于首页，联网自动同步云端） ---

    @Synchronized
    fun findRecentLocalPickupByCode(
        code: String,
        receivedAt: Long,
        unpickedWindowMs: Long = 24L * 3600L * 1000L,
        pickedWindowMs: Long = 10L * 60L * 1000L
    ): PickupCodeItem? {
        val norm = code.trim().uppercase()
        if (norm.isBlank()) return null
        readableDatabase.rawQuery(
            """
            SELECT * FROM local_pickup_codes
            WHERE is_deleted = 0 AND UPPER(TRIM(code)) = ?
            ORDER BY received_at DESC, local_id DESC
            LIMIT 5
            """.trimIndent(),
            arrayOf(norm)
        ).use { c ->
            while (c.moveToNext()) {
                val item = pickupFromCursor(c)
                val delta = kotlin.math.abs(receivedAt - item.receivedAt)
                if (!item.isPicked && delta <= unpickedWindowMs) return item
                if (item.isPicked && delta <= pickedWindowMs) return item
            }
        }
        return null
    }

    @Synchronized
    fun insertLocalPickupCode(
        code: String,
        station: String,
        carrier: String,
        rawText: String,
        sender: String,
        sourceDevice: String,
        receivedAt: Long,
        note: String = "",
        serverId: Long? = null,
        syncState: String = SyncState.PENDING
    ): PickupCodeItem {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            if (serverId != null && serverId > 0L) put("server_id", serverId) else putNull("server_id")
            put("code", code.trim())
            put("station", station.trim())
            put("carrier", carrier.trim())
            put("raw_text", rawText.trim().take(500))
            put("sender", sender.trim())
            put("source_device", sourceDevice.trim())
            put("received_at", receivedAt)
            put("is_picked", 0)
            put("picked_at", 0L)
            put("note", note.trim())
            put("sync_state", syncState)
            put("is_deleted", 0)
            put("updated_at", now)
        }
        val lid = writableDatabase.insert("local_pickup_codes", null, cv)
        bumpVersion()
        return PickupCodeItem(
            id = if (serverId != null && serverId > 0L) serverId else -lid,
            localId = lid,
            code = code.trim(),
            station = station.trim(),
            carrier = carrier.trim(),
            rawText = rawText.trim().take(500),
            sender = sender.trim(),
            sourceDevice = sourceDevice.trim(),
            receivedAt = receivedAt,
            isPicked = false,
            pickedAt = 0L,
            note = note.trim(),
            pendingSync = syncState != SyncState.SYNCED
        )
    }

    @Synchronized
    fun markLocalPickupSynced(localId: Long, serverId: Long) {
        val cv = ContentValues().apply {
            put("server_id", serverId)
            put("sync_state", SyncState.SYNCED)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("local_pickup_codes", cv, "local_id = ?", arrayOf(localId.toString()))
        bumpVersion()
    }

    @Synchronized
    fun updateLocalPickupStatus(localId: Long, isPicked: Boolean, markPendingSync: Boolean = true) {
        val now = System.currentTimeMillis()
        val existingState = readableDatabase.rawQuery(
            "SELECT server_id, sync_state FROM local_pickup_codes WHERE local_id = ? LIMIT 1",
            arrayOf(localId.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                val sid = if (c.isNull(0)) null else c.getLong(0)
                val st = c.getString(1)
                sid to st
            } else {
                null to null
            }
        }
        val nextState = when {
            !markPendingSync -> SyncState.SYNCED
            existingState.first == null || existingState.second == SyncState.PENDING -> SyncState.PENDING
            else -> SyncState.PENDING_UPDATE
        }
        val cv = ContentValues().apply {
            put("is_picked", if (isPicked) 1 else 0)
            put("picked_at", if (isPicked) now else 0L)
            put("sync_state", nextState)
            put("updated_at", now)
        }
        writableDatabase.update("local_pickup_codes", cv, "local_id = ?", arrayOf(localId.toString()))
        bumpVersion()
    }

    @Synchronized
    fun deleteLocalPickupCode(localId: Long) {
        writableDatabase.delete("local_pickup_codes", "local_id = ?", arrayOf(localId.toString()))
        bumpVersion()
    }

    @Synchronized
    fun listLocalPickupCodes(limit: Int = 80): List<PickupCodeItem> {
        val list = mutableListOf<PickupCodeItem>()
        readableDatabase.rawQuery(
            """
            SELECT * FROM local_pickup_codes
            WHERE is_deleted = 0
            ORDER BY is_picked ASC, received_at DESC, local_id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(pickupFromCursor(c))
            }
        }
        return list
    }

    @Synchronized
    fun listPendingLocalPickupCodes(limit: Int = 50): List<Pair<Long, PickupCodeItem>> {
        val list = mutableListOf<Pair<Long, PickupCodeItem>>()
        readableDatabase.rawQuery(
            """
            SELECT * FROM local_pickup_codes
            WHERE is_deleted = 0 AND sync_state IN (?, ?)
            ORDER BY received_at ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(SyncState.PENDING, SyncState.PENDING_UPDATE, limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val item = pickupFromCursor(c)
                val lid = item.localId ?: continue
                list.add(lid to item)
            }
        }
        return list
    }

    /** 用云端最新列表刷新本地离线缓存，并保留尚未同步到云端的本地新取件码（离线秒现） */
    @Synchronized
    fun replaceSyncedPickupCacheAndMerge(serverItems: List<PickupCodeItem>): List<PickupCodeItem> {
        val now = System.currentTimeMillis()
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete("local_pickup_codes", "sync_state = ?", arrayOf(SyncState.SYNCED))
            for (item in serverItems) {
                if (item.id <= 0L) continue
                val cv = ContentValues().apply {
                    put("server_id", item.id)
                    put("code", item.code)
                    put("station", item.station)
                    put("carrier", item.carrier)
                    put("raw_text", item.rawText.take(500))
                    put("sender", item.sender)
                    put("source_device", item.sourceDevice)
                    put("received_at", item.receivedAt)
                    put("is_picked", if (item.isPicked) 1 else 0)
                    put("picked_at", item.pickedAt)
                    put("note", item.note)
                    put("sync_state", SyncState.SYNCED)
                    put("is_deleted", 0)
                    put("updated_at", now)
                }
                writableDatabase.insert("local_pickup_codes", null, cv)
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
        val pendingOnly = listPendingLocalPickupCodes().map { it.second }
        val serverKeys = serverItems.map { it.code.trim().uppercase() }.toSet()
        val overlayPending = pendingOnly.filter { it.id <= 0L && it.code.trim().uppercase() !in serverKeys }
        return (overlayPending + serverItems).sortedWith(
            compareBy<PickupCodeItem> { if (it.isPicked) 1 else 0 }
                .thenByDescending { it.receivedAt }
                .thenByDescending { it.id }
        )
    }

    private fun pickupFromCursor(c: Cursor): PickupCodeItem {
        val localId = c.getLong(c.getColumnIndexOrThrow("local_id"))
        val serverId = if (c.isNull(c.getColumnIndexOrThrow("server_id"))) null else c.getLong(c.getColumnIndexOrThrow("server_id"))
        val syncState = c.getString(c.getColumnIndexOrThrow("sync_state")) ?: SyncState.SYNCED
        return PickupCodeItem(
            id = serverId ?: -localId,
            localId = localId,
            code = c.getString(c.getColumnIndexOrThrow("code")) ?: "",
            station = c.getString(c.getColumnIndexOrThrow("station")) ?: "",
            carrier = c.getString(c.getColumnIndexOrThrow("carrier")) ?: "",
            rawText = c.getString(c.getColumnIndexOrThrow("raw_text")) ?: "",
            sender = c.getString(c.getColumnIndexOrThrow("sender")) ?: "",
            sourceDevice = c.getString(c.getColumnIndexOrThrow("source_device")) ?: "",
            receivedAt = c.getLong(c.getColumnIndexOrThrow("received_at")),
            isPicked = c.getInt(c.getColumnIndexOrThrow("is_picked")) == 1,
            pickedAt = c.getLong(c.getColumnIndexOrThrow("picked_at")),
            note = c.getString(c.getColumnIndexOrThrow("note")) ?: "",
            pendingSync = syncState != SyncState.SYNCED
        )
    }

    private fun toValues(tx: LocalTransaction): ContentValues = ContentValues().apply {
        put("client_event_id", tx.clientEventId)
        if (tx.serverId != null) put("server_id", tx.serverId) else putNull("server_id")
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
        put("device_name", tx.deviceName)
        put("raw_text", tx.rawText.take(600))
        put("owner", tx.owner)
        put("tx_kind", tx.txKind)
        put("reimburse_status", tx.reimburseStatus)
        put("reimburse_amount_cents", tx.reimburseAmountCents)
        put("reimburse_note", tx.reimburseNote)
        put("aa_total_people", tx.aaTotalPeople)
        put("aa_include_self", if (tx.aaIncludeSelf) 1 else 0)
        put("aa_settled_people", tx.aaSettledPeople)
        put("aa_settled_cents", tx.aaSettledCents)
        put("confirm_status", tx.confirmStatus)
        put("sync_state", tx.syncState)
        put("is_deleted", if (tx.isDeleted) 1 else 0)
        put("updated_at", tx.updatedAt)
    }

    private fun fromCursor(c: Cursor): LocalTransaction = LocalTransaction(
        localId = c.getLong(c.getColumnIndexOrThrow("local_id")),
        clientEventId = c.getString(c.getColumnIndexOrThrow("client_event_id")),
        serverId = if (c.isNull(c.getColumnIndexOrThrow("server_id"))) null else c.getLong(c.getColumnIndexOrThrow("server_id")),
        occurredAt = c.getLong(c.getColumnIndexOrThrow("occurred_at")),
        amountCents = c.getLong(c.getColumnIndexOrThrow("amount_cents")),
        direction = c.getString(c.getColumnIndexOrThrow("direction")),
        channel = c.getString(c.getColumnIndexOrThrow("channel")),
        paymentMethod = c.getString(c.getColumnIndexOrThrow("payment_method")),
        cardLast4 = c.getString(c.getColumnIndexOrThrow("card_last4")),
        merchant = c.getString(c.getColumnIndexOrThrow("merchant")),
        category = c.getString(c.getColumnIndexOrThrow("category")),
        purpose = c.getString(c.getColumnIndexOrThrow("purpose")),
        purposeSource = c.getString(c.getColumnIndexOrThrow("purpose_source")),
        deviceName = c.getString(c.getColumnIndexOrThrow("device_name")),
        rawText = c.getString(c.getColumnIndexOrThrow("raw_text")),
        owner = c.getString(c.getColumnIndexOrThrow("owner")) ?: "me",
        txKind = c.getString(c.getColumnIndexOrThrow("tx_kind")) ?: "normal",
        reimburseStatus = c.getString(c.getColumnIndexOrThrow("reimburse_status")) ?: "none",
        reimburseAmountCents = c.getLong(c.getColumnIndexOrThrow("reimburse_amount_cents")),
        reimburseNote = c.getString(c.getColumnIndexOrThrow("reimburse_note")) ?: "",
        aaTotalPeople = c.getColumnIndex("aa_total_people").let { idx -> if (idx >= 0) c.getInt(idx) else 0 },
        aaIncludeSelf = c.getColumnIndex("aa_include_self").let { idx -> if (idx >= 0) c.getInt(idx) != 0 else true },
        aaSettledPeople = c.getColumnIndex("aa_settled_people").let { idx -> if (idx >= 0) c.getInt(idx) else 0 },
        aaSettledCents = c.getColumnIndex("aa_settled_cents").let { idx -> if (idx >= 0) c.getLong(idx) else 0L },
        confirmStatus = c.getColumnIndex("confirm_status").let { idx ->
            if (idx >= 0) c.getString(idx) ?: ConfirmStatus.CONFIRMED else ConfirmStatus.CONFIRMED
        },
        syncState = c.getString(c.getColumnIndexOrThrow("sync_state")),
        isDeleted = c.getInt(c.getColumnIndexOrThrow("is_deleted")) == 1,
        updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"))
    )

    companion object {
        private const val DB_NAME = "auto_ledger_local.db"
        private const val DB_VERSION = 5

        @Volatile
        private var instance: LedgerDbHelper? = null

        fun getInstance(context: Context): LedgerDbHelper {
            return instance ?: synchronized(this) {
                instance ?: LedgerDbHelper(context).also { instance = it }
            }
        }
    }
}
