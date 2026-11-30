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
              AND owner = ?
              AND occurred_at >= ?
              AND occurred_at < ?
              AND sync_state IN (?, ?, ?)
            ORDER BY occurred_at DESC
            """.trimIndent(),
            arrayOf(
                owner,
                startMs.toString(),
                endMsExcl.toString(),
                SyncState.AWAITING_CONFIRM,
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

    @Synchronized
    fun listNeedingSync(limit: Int = 100, includeAllAwaiting: Boolean = false): List<LocalTransaction> {
        val list = mutableListOf<LocalTransaction>()
        val autoConfirmCutoff = System.currentTimeMillis() - 180_000L
        val sql = if (includeAllAwaiting) {
            """
            SELECT * FROM local_transactions
            WHERE sync_state IN (?, ?, ?, ?)
            ORDER BY occurred_at ASC
            LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT * FROM local_transactions
            WHERE sync_state IN (?, ?, ?)
               OR (sync_state = ? AND updated_at <= ?)
            ORDER BY occurred_at ASC
            LIMIT ?
            """.trimIndent()
        }
        val args = if (includeAllAwaiting) {
            arrayOf(
                SyncState.PENDING,
                SyncState.PENDING_UPDATE,
                SyncState.PENDING_DELETE,
                SyncState.AWAITING_CONFIRM,
                limit.toString()
            )
        } else {
            arrayOf(
                SyncState.PENDING,
                SyncState.PENDING_UPDATE,
                SyncState.PENDING_DELETE,
                SyncState.AWAITING_CONFIRM,
                autoConfirmCutoff.toString(),
                limit.toString()
            )
        }
        readableDatabase.rawQuery(sql, args).use { c ->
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
        val nextSyncState = when (existing.syncState) {
            SyncState.AWAITING_CONFIRM, SyncState.PENDING -> SyncState.PENDING
            SyncState.SYNCED, SyncState.MERGED -> existing.syncState
            else -> SyncState.PENDING_UPDATE
        }
        val updated = existing.copy(
            syncState = nextSyncState,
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
        newReimburseAmountCents: Long? = null
    ): LocalTransaction? {
        val existing = findByClientEventId(clientEventId) ?: return null
        val nextSyncState = when (existing.syncState) {
            SyncState.AWAITING_CONFIRM, SyncState.PENDING -> SyncState.PENDING
            else -> SyncState.PENDING_UPDATE
        }
        var cleanedPurpose = newPurpose.trim()
        var resolvedOwner = newOwner ?: existing.owner
        // 快捷口令：在通知栏回复以 @ 开头（如 "@买奶茶"）即可直接归入亲属卡/代管
        if (cleanedPurpose.startsWith("@") || cleanedPurpose.startsWith("亲属卡 ")) {
            resolvedOwner = "custody"
            cleanedPurpose = cleanedPurpose.removePrefix("@").removePrefix("亲属卡 ").trim()
        }
        val updated = existing.copy(
            purpose = cleanedPurpose.ifBlank { existing.purpose },
            category = newCategory?.takeIf { it.isNotBlank() } ?: existing.category,
            owner = resolvedOwner,
            reimburseStatus = newReimburseStatus ?: existing.reimburseStatus,
            reimburseAmountCents = newReimburseAmountCents ?: existing.reimburseAmountCents,
            purposeSource = "user",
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
    fun markDeleted(clientEventId: String): LocalTransaction? {
        val existing = findByClientEventId(clientEventId) ?: return null
        val neverUploaded = existing.serverId == null &&
            (existing.syncState == SyncState.PENDING || existing.syncState == SyncState.AWAITING_CONFIRM)
        val nextSyncState = if (neverUploaded) {
            SyncState.SYNCED
        } else {
            SyncState.PENDING_DELETE
        }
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
        syncState = c.getString(c.getColumnIndexOrThrow("sync_state")),
        isDeleted = c.getInt(c.getColumnIndexOrThrow("is_deleted")) == 1,
        updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"))
    )

    companion object {
        private const val DB_NAME = "auto_ledger_local.db"
        private const val DB_VERSION = 2

        @Volatile
        private var instance: LedgerDbHelper? = null

        fun getInstance(context: Context): LedgerDbHelper {
            return instance ?: synchronized(this) {
                instance ?: LedgerDbHelper(context).also { instance = it }
            }
        }
    }
}
