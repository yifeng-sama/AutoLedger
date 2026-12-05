package com.autoledger.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingConfirmOverlayTest {

    @Test
    fun pendingLocalTransactionsStayOutOfFormalLedgerAndAppearInPendingQueue() {
        val now = System.currentTimeMillis()
        val ym = OverviewParser.currentYm()

        val pendingLocal = LocalTransaction(
            clientEventId = "ev-pending-1",
            occurredAt = now,
            amountCents = 3500L,
            direction = "expense",
            channel = "wechat",
            paymentMethod = "微信支付",
            merchant = "霸王茶姬",
            category = "餐饮",
            purpose = "霸王茶姬",
            confirmStatus = ConfirmStatus.PENDING,
            syncState = SyncState.PENDING
        )

        val confirmedLocal = LocalTransaction(
            clientEventId = "ev-confirmed-1",
            occurredAt = now - 1000L,
            amountCents = 1200L,
            direction = "expense",
            channel = "manual",
            paymentMethod = "手动记账",
            merchant = "便利店",
            category = "日用",
            purpose = "买水",
            confirmStatus = ConfirmStatus.CONFIRMED,
            syncState = SyncState.PENDING
        )

        val merged = OverviewParser.overlayLocalUnsynced(
            base = null,
            ym = ym,
            owner = "me",
            unsyncedLocals = listOf(pendingLocal, confirmedLocal),
            unsyncedPendingConfirm = listOf(pendingLocal)
        )

        assertEquals(1200L, merged.summary.netExpenseCents)
        assertEquals(1, merged.summary.expenseCount)
        assertEquals(1, merged.transactions.size)
        assertEquals("ev-confirmed-1", merged.transactions.first().clientEventId)

        assertEquals(1, merged.summary.pendingConfirmCount)
        assertEquals(3500L, merged.summary.pendingConfirmCents)
        assertEquals(1, merged.pendingConfirmItems.size)
        assertEquals("ev-pending-1", merged.pendingConfirmItems.first().clientEventId)
        assertTrue(merged.pendingConfirmItems.first().isPendingConfirm)
    }

    @Test
    fun cloudConfirmedTransactionDeduplicatesPendingLocalOverlay() {
        val now = System.currentTimeMillis()
        val ym = OverviewParser.currentYm()

        val alreadyConfirmedOnCloud = ServerTransactionItem(
            serverId = 42L,
            clientEventId = "ev-dup-1",
            occurredAt = now,
            amountCents = 2800L,
            direction = "expense",
            channel = "alipay",
            paymentMethod = "支付宝",
            merchant = "瑞幸咖啡",
            category = "餐饮",
            purpose = "拿铁",
            purposeSource = "user",
            deviceName = "PhoneA",
            owner = "me",
            txKind = "normal",
            reimburseStatus = "none",
            reimburseAmountCents = 0L,
            reimburseNote = "",
            isMergedCrossDevice = false,
            confirmStatus = ConfirmStatus.CONFIRMED
        )

        val base = MonthlyOverviewData(
            ym = ym,
            daysInMonth = 30,
            owner = "me",
            generatedAt = now,
            summary = MonthSummaryData(
                grossExpenseCents = 2800L,
                netExpenseCents = 2800L,
                expenseCount = 1,
                totalCount = 1
            ),
            custodySummary = CustodySummaryData(),
            byCategory = listOf(CategoryStatItem("餐饮", 2800L, 100.0, 1)),
            byDay = emptyList(),
            topExpenses = listOf(alreadyConfirmedOnCloud),
            transactions = listOf(alreadyConfirmedOnCloud),
            pendingConfirmItems = emptyList(),
            pendingReimburseItems = emptyList()
        )

        val staleLocalPending = LocalTransaction(
            clientEventId = "ev-dup-1",
            occurredAt = now,
            amountCents = 2800L,
            direction = "expense",
            channel = "alipay",
            paymentMethod = "支付宝",
            merchant = "瑞幸咖啡",
            category = "餐饮",
            purpose = "瑞幸咖啡",
            confirmStatus = ConfirmStatus.PENDING,
            syncState = SyncState.PENDING
        )

        val merged = OverviewParser.overlayLocalUnsynced(
            base = base,
            ym = ym,
            owner = "me",
            unsyncedLocals = emptyList(),
            unsyncedPendingConfirm = listOf(staleLocalPending)
        )

        assertEquals(2800L, merged.summary.netExpenseCents)
        assertEquals(0, merged.pendingConfirmItems.size)
        assertEquals(0, merged.summary.pendingConfirmCount)
    }
}
