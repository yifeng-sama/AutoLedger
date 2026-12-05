package com.autoledger.data

import android.content.Context
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

data class MonthSummaryData(
    val grossExpenseCents: Long = 0L,
    val reimbursedCents: Long = 0L,
    val netExpenseCents: Long = 0L,
    val subscriptionPrechargeCents: Long = 0L,
    val plannedExpenseCents: Long = 0L,
    val upcomingPrechargeCents: Long = 0L,
    val projectedExpenseCents: Long = 0L,
    val incomeCents: Long = 0L,
    val expenseCount: Int = 0,
    val totalCount: Int = 0,
    val prevMonthExpenseCents: Long = 0L,
    val momDiffCents: Long = 0L,
    val momPct: Double? = null,
    val monthlyBudgetCents: Long = 0L,
    val budgetRemainingCents: Long = 0L,
    val projectedBudgetRemainingCents: Long = 0L,
    val budgetRatio: Double = 0.0,
    val isOverBudget: Boolean = false,
    val pendingReimburseCount: Int = 0,
    val pendingReimburseCents: Long = 0L,
    val pendingConfirmCount: Int = 0,
    val pendingConfirmCents: Long = 0L,
    val myBalanceConfigured: Boolean = false,
    val myBalanceCents: Long = 0L,
    val myBalanceBaseAt: Long = 0L
)

data class PlannedExpenseItem(
    val id: Long,
    val title: String,
    val amountCents: Long,
    val groupKey: String,
    val groupLabel: String,
    val groupShortLabel: String,
    val category: String,
    val owner: String,
    val targetYm: String,
    val expectedDate: String,
    val status: String, // pending | paid | cancelled
    val autoRollover: Boolean,
    val rolloverCount: Int,
    val note: String
)

data class BudgetGroupItem(
    val groupKey: String,
    val label: String,
    val shortLabel: String,
    val prevSpentCents: Long,
    val prevCount: Int,
    val currentSpentCents: Long,
    val currentCount: Int,
    val subscriptionPrechargeCents: Long,
    val plannedExpenseCents: Long,
    val prechargeCents: Long,
    val recurringCents: Long,
    val projectedCents: Long,
    val suggestedBudgetCents: Long,
    val plannedBudgetCents: Long,
    val remainingCents: Long,
    val ratio: Double,
    val isOver: Boolean,
    val habitHint: String
)

data class BudgetPlanData(
    val ym: String,
    val prevYm: String,
    val owner: String,
    val hasSavedPlan: Boolean,
    val totalPlannedCents: Long,
    val totalSuggestedCents: Long,
    val totalPrevSpentCents: Long,
    val totalCurrentSpentCents: Long,
    val totalPrechargeCents: Long,
    val totalProjectedCents: Long,
    val groups: List<BudgetGroupItem>
)

data class UpcomingPrechargeItem(
    val subscriptionId: Long,
    val name: String,
    val amountCents: Long,
    val chargeDate: String,
    val day: Int,
    val daysLeft: Int,
    val billingCycle: String,
    val category: String,
    val owner: String,
    val isDueSoon: Boolean,
    val renewMode: String = "auto",
    val planRenew: Boolean = true,
    val priceEstimated: Boolean = false,
    val priceSource: String = "",
    val note: String = ""
)

data class SubscriptionItem(
    val id: Long,
    val name: String,
    val amountCents: Long,
    val billingCycle: String,
    val expireDate: String,
    val autoRenew: Boolean,
    val renewMode: String = if (autoRenew) "auto" else "manual",
    val planRenew: Boolean = autoRenew,
    val priceEstimated: Boolean = false,
    val priceSource: String = "",
    val lastActualAmountCents: Long = 0L,
    val remindDaysBefore: Int,
    val category: String,
    val owner: String,
    val note: String,
    val enabled: Boolean,
    val daysLeft: Int,
    val isDueSoon: Boolean,
    val isExpired: Boolean
)

data class SubscriptionCandidateBill(
    val id: Long,
    val merchant: String,
    val purpose: String,
    val category: String,
    val amountCents: Long,
    val occurredAt: Long,
    val dateStr: String,
    val score: Int,
    val strongMatch: Boolean,
    val matchReason: String,
    val suggestedExpireDate: String
)

data class SubscriptionCandidateBillsResult(
    val defaultNextExpireDate: String,
    val candidates: List<SubscriptionCandidateBill>
)

data class SubscriptionRenewResult(
    val ok: Boolean,
    val newExpireDate: String = "",
    val newAmountCents: Long = 0L,
    val matchedTxId: Long? = null,
    val createdTxId: Long? = null,
    val error: String = ""
)

data class PhonePlanItem(
    val id: Long,
    val name: String,
    val carrier: String,
    val phoneTail: String,
    val planDescription: String,
    val monthlyFeeCents: Long,
    val rechargeAmountCents: Long,
    val balanceCents: Long,
    val billingDay: Int,
    val deductMode: String = "monthly", // monthly | daily
    val dailyFeeCents: Long = 0L,
    val daysCovered: Int = 0,
    val lowBalanceThresholdCents: Long,
    val remindDaysBefore: Int,
    val category: String,
    val owner: String,
    val note: String,
    val enabled: Boolean,
    val lastDeductedYm: String,
    val lastRechargedAt: Long,
    val nextBillingDate: String,
    val monthsCovered: Int,
    val nextRechargeDate: String,
    val daysUntilRecharge: Int,
    val balanceAfterNextBillCents: Long,
    val isOverdue: Boolean,
    val isLowBalance: Boolean,
    val isDueSoon: Boolean
)

data class PhonePlanCandidateBill(
    val id: Long,
    val merchant: String,
    val purpose: String,
    val paidAmountCents: Long,
    val inferredFaceCents: Long,
    val occurredAt: Long,
    val dateStr: String,
    val score: Int,
    val strongMatch: Boolean,
    val matchReason: String
)

data class CreditBillMonthItem(
    val ym: String,
    val amountCents: Long,
    val paid: Boolean,
    val repayDate: String,
    val note: String = ""
)

data class CreditBillItem(
    val id: Long,
    val name: String,
    val provider: String,
    val repayDay: Int,
    val autoRepay: Boolean,
    val repayAccount: String,
    val creditLimitCents: Long,
    val availableLimitCents: Long,
    val totalOutstandingCents: Long,
    val nextBillYm: String,
    val nextRepayDate: String,
    val nextBillAmountCents: Long,
    val daysUntilRepay: Int,
    val unpaidMonthsCount: Int,
    val isOverdue: Boolean,
    val isDueSoon: Boolean,
    val remindDaysBefore: Int,
    val category: String,
    val owner: String,
    val note: String,
    val enabled: Boolean,
    val monthlyBills: List<CreditBillMonthItem>
)

data class FriendLoanItem(
    val id: Long,
    val friendName: String,
    val title: String,
    val amountCents: Long,
    val dueYm: String,
    val dueDate: String,
    val isPaid: Boolean,
    val paidAt: Long,
    val remindDaysBefore: Int,
    val category: String,
    val owner: String,
    val note: String,
    val enabled: Boolean,
    val daysUntilDue: Int,
    val isOverdue: Boolean,
    val isDueSoon: Boolean
)

data class SubCalibratedInfo(
    val subscriptionId: Long,
    val name: String,
    val oldAmountCents: Long,
    val newAmountCents: Long,
    val wasEstimated: Boolean,
    val newExpireDate: String
)

data class MerchantMemoryItem(
    val merchantKey: String,
    val category: String,
    val purpose: String,
    val hitCount: Int = 1,
    val updatedAt: Long = 0L
)

data class ParsedScreenshotResult(
    val name: String,
    val expireDate: String,
    val amountCents: Long,
    val priceFound: Boolean,
    val priceEstimated: Boolean,
    val priceSource: String,
    val billingCycle: String,
    val renewModeHint: String, // auto | manual | unknown
    val category: String,
    val note: String,
    val recognizedBy: String
)

data class CustodySummaryData(
    val name: String = "亲属卡/代管",
    val balanceCents: Long = 0L,
    val monthDepositCents: Long = 0L,
    val monthWithdrawCents: Long = 0L,
    val monthExpenseCents: Long = 0L
)

data class CategoryStatItem(
    val category: String,
    val amountCents: Long,
    val percent: Double,
    val count: Int
)

data class DayStatItem(
    val day: Int,
    val date: String,
    val expenseCents: Long,
    val incomeCents: Long,
    val count: Int
)

data class ServerTransactionItem(
    val serverId: Long?, // null 表示尚未同步到服务器的本机离线记录
    val clientEventId: String,
    val occurredAt: Long,
    val amountCents: Long,
    val direction: String,
    val channel: String,
    val paymentMethod: String,
    val merchant: String,
    val category: String,
    val purpose: String,
    val purposeSource: String,
    val deviceName: String,
    val owner: String,
    val txKind: String,
    val reimburseStatus: String,
    val reimburseAmountCents: Long,
    val reimburseNote: String,
    val isMergedCrossDevice: Boolean,
    val confirmStatus: String = ConfirmStatus.CONFIRMED,
    val isLocalUnsynced: Boolean = false,
    val localSyncState: String = SyncState.SYNCED,
    val aaTotalPeople: Int = 0,
    val aaIncludeSelf: Boolean = true,
    val aaSettledPeople: Int = 0,
    val aaSettledCents: Long = 0L,
    val aaOwedPeople: Int = 0,
    val aaPerPersonCents: Long = 0L,
    val aaRemainingPeople: Int = 0,
    val aaRemainingCents: Long = 0L
) {
    val isPendingConfirm: Boolean
        get() = confirmStatus == ConfirmStatus.PENDING

    fun formattedAmount(): String = String.format(Locale.US, "%.2f", amountCents / 100.0)
    fun effectiveExpenseCents(): Long {
        if (txKind != "normal" || direction != "expense") return 0L
        if (reimburseStatus == "settled") return (amountCents - reimburseAmountCents).coerceAtLeast(0L)
        if (reimburseStatus == "pending" && aaSettledCents > 0L) {
            return (amountCents - aaSettledCents).coerceAtLeast(0L)
        }
        return amountCents
    }
    fun pendingReimburseRemainingCents(): Long {
        if (reimburseStatus != "pending") return 0L
        if (aaRemainingCents > 0L) return aaRemainingCents
        val target = if (reimburseAmountCents > 0L) reimburseAmountCents else amountCents
        return (target - aaSettledCents).coerceAtLeast(0L)
    }
}

data class RecurringRuleItem(
    val id: Long,
    val name: String,
    val amountCents: Long,
    val direction: String,
    val category: String,
    val owner: String,
    val dayOfMonth: Int,
    val paymentMethod: String,
    val enabled: Boolean,
    val lastRunYm: String
)

data class MonthlyOverviewData(
    val ym: String,
    val daysInMonth: Int,
    val owner: String,
    val generatedAt: Long,
    val summary: MonthSummaryData,
    val custodySummary: CustodySummaryData,
    val byCategory: List<CategoryStatItem>,
    val byDay: List<DayStatItem>,
    val topExpenses: List<ServerTransactionItem>,
    val transactions: List<ServerTransactionItem>,
    val pendingConfirmItems: List<ServerTransactionItem> = emptyList(),
    val pendingReimburseItems: List<ServerTransactionItem>,
    val upcomingPrecharges: List<UpcomingPrechargeItem> = emptyList(),
    val plannedExpenses: List<PlannedExpenseItem> = emptyList(),
    val budgetGroups: List<BudgetGroupItem> = emptyList(),
    val hasCategoryBudgetPlan: Boolean = false,
    val isFromCache: Boolean = false,
    val overlaidLocalCount: Int = 0
)

data class MultiMonthPoint(
    val ym: String,
    val shortLabel: String,
    val netExpenseCents: Long,
    val incomeCents: Long,
    val expenseCount: Int
)

data class MerchantStatItem(
    val merchant: String,
    val amountCents: Long,
    val count: Int
)

data class MultiMonthTrendData(
    val owner: String,
    val monthsRequested: Int,
    val startYm: String,
    val endYm: String,
    val totalExpenseCents: Long,
    val totalIncomeCents: Long,
    val avgMonthlyExpenseCents: Long,
    val activeMonthsCount: Int,
    val totalCount: Int,
    val maxMonthYm: String,
    val maxMonthCents: Long,
    val months: List<MultiMonthPoint>,
    val topCategories: List<CategoryStatItem>,
    val topMerchants: List<MerchantStatItem>
)

object OverviewParser {

    fun parseOverviewJson(raw: String, fromCache: Boolean = false): MonthlyOverviewData {
        val root = JSONObject(raw)
        val ym = root.optString("ym", currentYm())
        val daysInMonth = root.optInt("days_in_month", 30)
        val owner = root.optString("owner", "me")
        val generatedAt = root.optLong("generated_at", System.currentTimeMillis())

        val s = root.optJSONObject("summary") ?: JSONObject()
        val summary = MonthSummaryData(
            grossExpenseCents = s.optLong("gross_expense_cents", 0L),
            reimbursedCents = s.optLong("reimbursed_cents", 0L),
            netExpenseCents = s.optLong("net_expense_cents", 0L),
            subscriptionPrechargeCents = s.optLong("subscription_precharge_cents", s.optLong("upcoming_precharge_cents", 0L)),
            plannedExpenseCents = s.optLong("planned_expense_cents", 0L),
            upcomingPrechargeCents = s.optLong("upcoming_precharge_cents", 0L),
            projectedExpenseCents = s.optLong("projected_expense_cents", s.optLong("net_expense_cents", 0L)),
            incomeCents = s.optLong("income_cents", 0L),
            expenseCount = s.optInt("expense_count", 0),
            totalCount = s.optInt("total_count", 0),
            prevMonthExpenseCents = s.optLong("prev_month_expense_cents", 0L),
            momDiffCents = s.optLong("mom_diff_cents", 0L),
            momPct = if (s.isNull("mom_pct")) null else s.optDouble("mom_pct"),
            monthlyBudgetCents = s.optLong("monthly_budget_cents", 0L),
            budgetRemainingCents = s.optLong("budget_remaining_cents", 0L),
            projectedBudgetRemainingCents = s.optLong("projected_budget_remaining_cents", s.optLong("budget_remaining_cents", 0L)),
            budgetRatio = s.optDouble("budget_ratio", 0.0),
            isOverBudget = s.optBoolean("is_over_budget", false),
            pendingReimburseCount = s.optInt("pending_reimburse_count", 0),
            pendingReimburseCents = s.optLong("pending_reimburse_cents", 0L),
            pendingConfirmCount = s.optInt("pending_confirm_count", 0),
            pendingConfirmCents = s.optLong("pending_confirm_cents", 0L),
            myBalanceConfigured = s.optBoolean("my_balance_configured", false),
            myBalanceCents = s.optLong("my_balance_cents", 0L),
            myBalanceBaseAt = s.optLong("my_balance_base_at", 0L)
        )

        val c = root.optJSONObject("custody_summary") ?: JSONObject()
        val custody = CustodySummaryData(
            name = c.optString("name", "亲属卡/代管"),
            balanceCents = c.optLong("balance_cents", 0L),
            monthDepositCents = c.optLong("month_deposit_cents", 0L),
            monthWithdrawCents = c.optLong("month_withdraw_cents", 0L),
            monthExpenseCents = c.optLong("month_expense_cents", 0L)
        )

        val cats = mutableListOf<CategoryStatItem>()
        val catArr = root.optJSONArray("by_category")
        if (catArr != null) {
            for (i in 0 until catArr.length()) {
                val obj = catArr.getJSONObject(i)
                cats.add(
                    CategoryStatItem(
                        category = obj.optString("category", "其他"),
                        amountCents = obj.optLong("amount_cents", 0L),
                        percent = obj.optDouble("percent", 0.0),
                        count = obj.optInt("count", 0)
                    )
                )
            }
        }

        val days = mutableListOf<DayStatItem>()
        val dayArr = root.optJSONArray("by_day")
        if (dayArr != null) {
            for (i in 0 until dayArr.length()) {
                val obj = dayArr.getJSONObject(i)
                days.add(
                    DayStatItem(
                        day = obj.optInt("day", i + 1),
                        date = obj.optString("date", ""),
                        expenseCents = obj.optLong("expense_cents", 0L),
                        incomeCents = obj.optLong("income_cents", 0L),
                        count = obj.optInt("count", 0)
                    )
                )
            }
        }

        fun parseTxList(key: String): List<ServerTransactionItem> {
            val out = mutableListOf<ServerTransactionItem>()
            val arr = root.optJSONArray(key) ?: return out
            for (i in 0 until arr.length()) {
                out.add(parseServerTransactionJson(arr.getJSONObject(i)))
            }
            return out
        }

        val precharges = mutableListOf<UpcomingPrechargeItem>()
        val preArr = root.optJSONArray("upcoming_precharges")
        if (preArr != null) {
            for (i in 0 until preArr.length()) {
                val o = preArr.getJSONObject(i)
                precharges.add(
                    UpcomingPrechargeItem(
                        subscriptionId = o.optLong("subscription_id"),
                        name = o.optString("name"),
                        amountCents = o.optLong("amount_cents", 0L),
                        chargeDate = o.optString("charge_date", ""),
                        day = o.optInt("day", 1),
                        daysLeft = o.optInt("days_left", 0),
                        billingCycle = o.optString("billing_cycle", "monthly"),
                        category = o.optString("category", "娱乐"),
                        owner = o.optString("owner", "me"),
                        isDueSoon = o.optBoolean("is_due_soon", false),
                        renewMode = o.optString("renew_mode", if (o.optBoolean("auto_renew", true)) "auto" else "manual"),
                        planRenew = o.optBoolean("plan_renew", true),
                        priceEstimated = o.optBoolean("price_estimated", false),
                        priceSource = o.optString("price_source", ""),
                        note = o.optString("note", "")
                    )
                )
            }
        }

        val plannedExpenses = parsePlannedExpenseArray(root.optJSONArray("planned_expenses"))
        val budgetGroups = parseBudgetGroupArray(root.optJSONArray("budget_groups"))

        return MonthlyOverviewData(
            ym = ym,
            daysInMonth = daysInMonth,
            owner = owner,
            generatedAt = generatedAt,
            summary = summary,
            custodySummary = custody,
            byCategory = cats,
            byDay = days,
            topExpenses = parseTxList("top_expenses"),
            transactions = parseTxList("transactions"),
            pendingConfirmItems = parseTxList("pending_confirm_items"),
            pendingReimburseItems = parseTxList("pending_reimburse_items"),
            upcomingPrecharges = precharges,
            plannedExpenses = plannedExpenses,
            budgetGroups = budgetGroups,
            hasCategoryBudgetPlan = root.optBoolean("has_category_budget_plan", false),
            isFromCache = fromCache
        )
    }

    fun parseServerTransactionJson(o: JSONObject): ServerTransactionItem {
        val sources = o.optJSONArray("merged_sources")
        return ServerTransactionItem(
            serverId = o.optLong("id").takeIf { it > 0L },
            clientEventId = o.optString("client_event_id", ""),
            occurredAt = o.optLong("occurred_at", 0L),
            amountCents = o.optLong("amount_cents", 0L),
            direction = o.optString("direction", "expense"),
            channel = o.optString("channel", "manual"),
            paymentMethod = o.optString("payment_method", ""),
            merchant = o.optString("merchant", ""),
            category = o.optString("category", "其他"),
            purpose = o.optString("purpose", ""),
            purposeSource = o.optString("purpose_source", "auto"),
            deviceName = o.optString("device_name", ""),
            owner = o.optString("owner", "me"),
            txKind = o.optString("tx_kind", "normal"),
            reimburseStatus = o.optString("reimburse_status", "none"),
            reimburseAmountCents = o.optLong("reimburse_amount_cents", 0L),
            reimburseNote = o.optString("reimburse_note", ""),
            isMergedCrossDevice = (sources?.length() ?: 0) > 1,
            confirmStatus = o.optString("confirm_status", ConfirmStatus.CONFIRMED),
            aaTotalPeople = o.optInt("aa_total_people", 0),
            aaIncludeSelf = o.optBoolean("aa_include_self", true),
            aaSettledPeople = o.optInt("aa_settled_people", 0),
            aaSettledCents = o.optLong("aa_settled_cents", 0L),
            aaOwedPeople = o.optInt("aa_owed_people", 0),
            aaPerPersonCents = o.optLong("aa_per_person_cents", 0L),
            aaRemainingPeople = o.optInt("aa_remaining_people", 0),
            aaRemainingCents = o.optLong("aa_remaining_cents", 0L)
        )
    }

    fun parseMultiMonthTrendJson(root: JSONObject): MultiMonthTrendData {
        val mArr = root.optJSONArray("months")
        val months = buildList {
            if (mArr != null) {
                for (i in 0 until mArr.length()) {
                    val o = mArr.optJSONObject(i) ?: continue
                    val ym = o.optString("ym", "")
                    add(
                        MultiMonthPoint(
                            ym = ym,
                            shortLabel = o.optString("short_label", ym.takeLast(2).trimStart('0') + "月"),
                            netExpenseCents = o.optLong("net_expense_cents", 0L),
                            incomeCents = o.optLong("income_cents", 0L),
                            expenseCount = o.optInt("expense_count", 0)
                        )
                    )
                }
            }
        }
        val cArr = root.optJSONArray("top_categories")
        val cats = buildList {
            if (cArr != null) {
                for (i in 0 until cArr.length()) {
                    val o = cArr.optJSONObject(i) ?: continue
                    add(
                        CategoryStatItem(
                            category = o.optString("category", "其他"),
                            amountCents = o.optLong("amount_cents", 0L),
                            percent = o.optDouble("percent", 0.0),
                            count = o.optInt("count", 0)
                        )
                    )
                }
            }
        }
        val merArr = root.optJSONArray("top_merchants")
        val merchants = buildList {
            if (merArr != null) {
                for (i in 0 until merArr.length()) {
                    val o = merArr.optJSONObject(i) ?: continue
                    add(
                        MerchantStatItem(
                            merchant = o.optString("merchant", ""),
                            amountCents = o.optLong("amount_cents", 0L),
                            count = o.optInt("count", 0)
                        )
                    )
                }
            }
        }
        return MultiMonthTrendData(
            owner = root.optString("owner", "me"),
            monthsRequested = root.optInt("months_requested", months.size),
            startYm = root.optString("start_ym", ""),
            endYm = root.optString("end_ym", ""),
            totalExpenseCents = root.optLong("total_expense_cents", 0L),
            totalIncomeCents = root.optLong("total_income_cents", 0L),
            avgMonthlyExpenseCents = root.optLong("avg_monthly_expense_cents", 0L),
            activeMonthsCount = root.optInt("active_months_count", 0),
            totalCount = root.optInt("total_count", 0),
            maxMonthYm = root.optString("max_month_ym", ""),
            maxMonthCents = root.optLong("max_month_cents", 0L),
            months = months,
            topCategories = cats,
            topMerchants = merchants
        )
    }

    fun parsePlannedExpenseArray(arr: org.json.JSONArray?): List<PlannedExpenseItem> {
        val out = mutableListOf<PlannedExpenseItem>()
        if (arr == null) return out
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val gk = o.optString("group_key", "other")
            out.add(
                PlannedExpenseItem(
                    id = o.optLong("id"),
                    title = o.optString("title"),
                    amountCents = o.optLong("amount_cents", 0L),
                    groupKey = gk,
                    groupLabel = o.optString("group_label", defaultGroupLabel(gk)),
                    groupShortLabel = o.optString("group_short_label", defaultGroupShort(gk)),
                    category = o.optString("category", "其他"),
                    owner = o.optString("owner", "me"),
                    targetYm = o.optString("target_ym", currentYm()),
                    expectedDate = o.optString("expected_date", ""),
                    status = o.optString("status", "pending"),
                    autoRollover = o.optBoolean("auto_rollover", true),
                    rolloverCount = o.optInt("rollover_count", 0),
                    note = o.optString("note", "")
                )
            )
        }
        return out
    }

    fun parseBudgetGroupArray(arr: org.json.JSONArray?): List<BudgetGroupItem> {
        val out = mutableListOf<BudgetGroupItem>()
        if (arr == null) return out
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                BudgetGroupItem(
                    groupKey = o.optString("group_key", "other"),
                    label = o.optString("label", "其他"),
                    shortLabel = o.optString("short_label", "其他"),
                    prevSpentCents = o.optLong("prev_spent_cents", 0L),
                    prevCount = o.optInt("prev_count", 0),
                    currentSpentCents = o.optLong("current_spent_cents", 0L),
                    currentCount = o.optInt("current_count", 0),
                    subscriptionPrechargeCents = o.optLong("subscription_precharge_cents", 0L),
                    plannedExpenseCents = o.optLong("planned_expense_cents", 0L),
                    prechargeCents = o.optLong("precharge_cents", 0L),
                    recurringCents = o.optLong("recurring_cents", 0L),
                    projectedCents = o.optLong("projected_cents", 0L),
                    suggestedBudgetCents = o.optLong("suggested_budget_cents", 0L),
                    plannedBudgetCents = o.optLong("planned_budget_cents", 0L),
                    remainingCents = o.optLong("remaining_cents", 0L),
                    ratio = o.optDouble("ratio", 0.0),
                    isOver = o.optBoolean("is_over", false),
                    habitHint = o.optString("habit_hint", "")
                )
            )
        }
        return out
    }

    fun parseBudgetPlanJson(root: JSONObject): BudgetPlanData = BudgetPlanData(
        ym = root.optString("ym", currentYm()),
        prevYm = root.optString("prev_ym", shiftYm(currentYm(), -1)),
        owner = root.optString("owner", "me"),
        hasSavedPlan = root.optBoolean("has_saved_plan", false),
        totalPlannedCents = root.optLong("total_planned_cents", 0L),
        totalSuggestedCents = root.optLong("total_suggested_cents", 0L),
        totalPrevSpentCents = root.optLong("total_prev_spent_cents", 0L),
        totalCurrentSpentCents = root.optLong("total_current_spent_cents", 0L),
        totalPrechargeCents = root.optLong("total_precharge_cents", 0L),
        totalProjectedCents = root.optLong("total_projected_cents", 0L),
        groups = parseBudgetGroupArray(root.optJSONArray("groups"))
    )

    fun parseMonthlyCommitmentSummaryJson(root: JSONObject): MonthlyCommitmentSummary {
        val bdArr = root.optJSONArray("breakdown")
        val breakdown = buildList {
            if (bdArr != null) {
                for (i in 0 until bdArr.length()) {
                    val o = bdArr.optJSONObject(i) ?: continue
                    add(
                        CommitmentBreakdownItem(
                            type = o.optString("type", ""),
                            label = o.optString("label", ""),
                            amountCents = o.optLong("amount_cents", 0L),
                            count = o.optInt("count", 0)
                        )
                    )
                }
            }
        }
        val itemArr = root.optJSONArray("items")
        val items = buildList {
            if (itemArr != null) {
                for (i in 0 until itemArr.length()) {
                    val o = itemArr.optJSONObject(i) ?: continue
                    add(
                        MonthlyCommitmentItem(
                            key = o.optString("key", "item_$i"),
                            itemType = o.optString("item_type", "other"),
                            typeLabel = o.optString("type_label", "待付"),
                            refId = o.optLong("ref_id", 0L),
                            name = o.optString("name", ""),
                            dueDate = o.optString("due_date", ""),
                            dueLabel = o.optString("due_label", ""),
                            daysLeft = o.optInt("days_left", 999),
                            amountCents = o.optLong("amount_cents", 0L),
                            category = o.optString("category", "其他"),
                            subtitle = o.optString("subtitle", ""),
                            isDueSoon = o.optBoolean("is_due_soon", false),
                            actionTarget = o.optString("action_target", o.optString("item_type", ""))
                        )
                    )
                }
            }
        }
        return MonthlyCommitmentSummary(
            ym = root.optString("ym", currentYm()),
            owner = root.optString("owner", "me"),
            totalDueCents = root.optLong("total_due_cents", 0L),
            itemCount = root.optInt("item_count", items.size),
            breakdown = breakdown,
            items = items
        )
    }

    private fun defaultGroupLabel(key: String): String = when (key) {
        "food" -> "餐饮饮食"
        "transport" -> "交通出行"
        "shopping" -> "购物日用"
        "entertainment" -> "娱乐数码"
        "living" -> "居家学习"
        else -> "医疗人情其他"
    }

    private fun defaultGroupShort(key: String): String = when (key) {
        "food" -> "餐饮"
        "transport" -> "交通"
        "shopping" -> "购物"
        "entertainment" -> "娱乐"
        "living" -> "居家"
        else -> "其他"
    }

    /**
     * 核心离线增强：
     * 1. 已确认但尚未联网同步的新支出，临时叠加到月账单汇总与明细列表；
     * 2. 处于「待确认」状态的离线记录仅归入 pendingConfirmItems，绝不提前计入正式账本统计！
     */
    fun overlayLocalUnsynced(
        base: MonthlyOverviewData?,
        ym: String,
        owner: String,
        unsyncedLocals: List<LocalTransaction>,
        unsyncedPendingConfirm: List<LocalTransaction> = emptyList()
    ): MonthlyOverviewData {
        val (year, month, daysInMonth) = parseYmInfo(ym)
        val existing = base ?: MonthlyOverviewData(
            ym = ym,
            daysInMonth = daysInMonth,
            owner = owner,
            generatedAt = System.currentTimeMillis(),
            summary = MonthSummaryData(),
            custodySummary = CustodySummaryData(),
            byCategory = emptyList(),
            byDay = (1..daysInMonth).map { d ->
                DayStatItem(d, String.format(Locale.US, "%04d-%02d-%02d", year, month, d), 0L, 0L, 0)
            },
            topExpenses = emptyList(),
            transactions = emptyList(),
            pendingConfirmItems = emptyList(),
            pendingReimburseItems = emptyList(),
            isFromCache = true
        )

        val serverConfirmedIds = existing.transactions.map { it.clientEventId }.toSet()
        val serverPendingIds = existing.pendingConfirmItems.map { it.clientEventId }.toSet()

        // 仅叠加「已确认」的本机离线记录到正式账本统计；待确认记录单独进入待确认队列
        val extraConfirmedLocals = unsyncedLocals.filter {
            it.confirmStatus == ConfirmStatus.CONFIRMED && it.clientEventId !in serverConfirmedIds
        }
        val extraPendingLocals = (unsyncedPendingConfirm + unsyncedLocals.filter { it.confirmStatus == ConfirmStatus.PENDING })
            .distinctBy { it.clientEventId }
            .filter { it.clientEventId !in serverPendingIds && it.clientEventId !in serverConfirmedIds }

        val mergedPendingConfirm = if (extraPendingLocals.isEmpty()) {
            existing.pendingConfirmItems
        } else {
            val mapped = extraPendingLocals.map { loc ->
                ServerTransactionItem(
                    serverId = loc.serverId,
                    clientEventId = loc.clientEventId,
                    occurredAt = loc.occurredAt,
                    amountCents = loc.amountCents,
                    direction = loc.direction,
                    channel = loc.channel,
                    paymentMethod = loc.paymentMethod,
                    merchant = loc.merchant,
                    category = loc.category,
                    purpose = loc.purpose,
                    purposeSource = loc.purposeSource,
                    deviceName = loc.deviceName,
                    owner = loc.owner,
                    txKind = loc.txKind,
                    reimburseStatus = loc.reimburseStatus,
                    reimburseAmountCents = loc.reimburseAmountCents,
                    reimburseNote = loc.reimburseNote,
                    isMergedCrossDevice = false,
                    confirmStatus = ConfirmStatus.PENDING,
                    isLocalUnsynced = true,
                    localSyncState = loc.syncState
                )
            }
            (mapped + existing.pendingConfirmItems).sortedByDescending { it.occurredAt }
        }
        val mergedPendingCents = mergedPendingConfirm
            .filter { it.direction == "expense" }
            .sumOf { it.amountCents }

        if (extraConfirmedLocals.isEmpty() && extraPendingLocals.isEmpty()) return existing
        if (extraConfirmedLocals.isEmpty()) {
            return existing.copy(
                summary = existing.summary.copy(
                    pendingConfirmCount = mergedPendingConfirm.size,
                    pendingConfirmCents = mergedPendingCents
                ),
                pendingConfirmItems = mergedPendingConfirm,
                overlaidLocalCount = extraPendingLocals.size
            )
        }

        val extraLocals = extraConfirmedLocals

        val catMap = existing.byCategory.associate { it.category to (it.amountCents to it.count) }.toMutableMap()
        val dayMap = existing.byDay.associateBy { it.day }.toMutableMap()
        var grossExp = existing.summary.grossExpenseCents
        var netExp = existing.summary.netExpenseCents
        var inc = existing.summary.incomeCents
        var expCnt = existing.summary.expenseCount
        var custodyBal = existing.custodySummary.balanceCents
        var custodyMonthExp = existing.custodySummary.monthExpenseCents
        var custodyMonthDep = existing.custodySummary.monthDepositCents

        val extraItems = extraLocals.map { loc ->
            val cal = Calendar.getInstance().apply { timeInMillis = loc.occurredAt }
            val d = cal.get(Calendar.DAY_OF_MONTH)
            val prevDay = dayMap[d] ?: DayStatItem(d, String.format(Locale.US, "%04d-%02d-%02d", year, month, d), 0L, 0L, 0)
            if (loc.txKind == "custody_deposit") {
                custodyBal += loc.amountCents
                custodyMonthDep += loc.amountCents
            } else if (loc.txKind == "custody_withdraw") {
                custodyBal -= loc.amountCents
            } else if (loc.direction == "expense") {
                grossExp += loc.amountCents
                netExp += loc.amountCents
                expCnt += 1
                val curCat = catMap[loc.category] ?: (0L to 0)
                catMap[loc.category] = (curCat.first + loc.amountCents) to (curCat.second + 1)
                dayMap[d] = prevDay.copy(expenseCents = prevDay.expenseCents + loc.amountCents, count = prevDay.count + 1)
                if (owner == "custody") {
                    custodyBal -= loc.amountCents
                    custodyMonthExp += loc.amountCents
                }
            } else if (loc.direction == "income") {
                inc += loc.amountCents
                dayMap[d] = prevDay.copy(incomeCents = prevDay.incomeCents + loc.amountCents, count = prevDay.count + 1)
                if (owner == "custody") custodyBal += loc.amountCents
            }

            ServerTransactionItem(
                serverId = loc.serverId,
                clientEventId = loc.clientEventId,
                occurredAt = loc.occurredAt,
                amountCents = loc.amountCents,
                direction = loc.direction,
                channel = loc.channel,
                paymentMethod = loc.paymentMethod,
                merchant = loc.merchant,
                category = loc.category,
                purpose = loc.purpose,
                purposeSource = loc.purposeSource,
                deviceName = loc.deviceName,
                owner = loc.owner,
                txKind = loc.txKind,
                reimburseStatus = loc.reimburseStatus,
                reimburseAmountCents = loc.reimburseAmountCents,
                reimburseNote = loc.reimburseNote,
                isMergedCrossDevice = false,
                isLocalUnsynced = true,
                localSyncState = loc.syncState
            )
        }

        val mergedCats = catMap.entries
            .sortedByDescending { it.value.first }
            .map { (cat, pair) ->
                val pct = if (netExp > 0L) Math.round(pair.first * 1000.0 / netExp) / 10.0 else 0.0
                CategoryStatItem(cat, pair.first, pct, pair.second)
            }
        val mergedDays = (1..existing.daysInMonth).map { d ->
            dayMap[d] ?: DayStatItem(d, String.format(Locale.US, "%04d-%02d-%02d", year, month, d), 0L, 0L, 0)
        }
        val mergedTxs = (extraItems + existing.transactions).sortedByDescending { it.occurredAt }
        val top5 = mergedTxs
            .filter { it.txKind == "normal" && it.direction == "expense" }
            .sortedByDescending { it.effectiveExpenseCents() }
            .take(5)

        val budget = existing.summary.monthlyBudgetCents
        val budgetRem = if (budget > 0L) budget - netExp else 0L
        val budgetRatio = if (budget > 0L) netExp.toDouble() / budget.toDouble() else 0.0

        return existing.copy(
            summary = existing.summary.copy(
                grossExpenseCents = grossExp,
                netExpenseCents = netExp,
                projectedExpenseCents = netExp + existing.summary.upcomingPrechargeCents,
                incomeCents = inc,
                expenseCount = expCnt,
                totalCount = mergedTxs.size,
                budgetRemainingCents = budgetRem,
                budgetRatio = budgetRatio,
                isOverBudget = budget > 0L && netExp > budget,
                pendingConfirmCount = mergedPendingConfirm.size,
                pendingConfirmCents = mergedPendingCents
            ),
            custodySummary = existing.custodySummary.copy(
                balanceCents = custodyBal,
                monthDepositCents = custodyMonthDep,
                monthExpenseCents = custodyMonthExp
            ),
            byCategory = mergedCats,
            byDay = mergedDays,
            topExpenses = top5,
            transactions = mergedTxs,
            pendingConfirmItems = mergedPendingConfirm,
            overlaidLocalCount = extraLocals.size + extraPendingLocals.size
        )
    }

    fun currentYm(): String {
        val cal = Calendar.getInstance()
        return String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    fun shiftYm(ym: String, deltaMonths: Int): String {
        val (y, m, _) = parseYmInfo(ym)
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, y)
            set(Calendar.MONTH, m - 1)
            set(Calendar.DAY_OF_MONTH, 1)
            add(Calendar.MONTH, deltaMonths)
        }
        return String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    fun monthBoundsMs(ym: String): Pair<Long, Long> {
        val (y, m, _) = parseYmInfo(ym)
        val start = Calendar.getInstance().apply {
            set(y, m - 1, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val end = (start.clone() as Calendar).apply { add(Calendar.MONTH, 1) }
        return start.timeInMillis to end.timeInMillis
    }

    fun parseYmInfo(ym: String): Triple<Int, Int, Int> {
        val parts = ym.split("-")
        val y = parts.getOrNull(0)?.toIntOrNull() ?: Calendar.getInstance().get(Calendar.YEAR)
        val m = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 12) ?: (Calendar.getInstance().get(Calendar.MONTH) + 1)
        val cal = Calendar.getInstance().apply { set(y, m - 1, 1) }
        return Triple(y, m, cal.getActualMaximum(Calendar.DAY_OF_MONTH))
    }
}

data class CommitmentBreakdownItem(
    val type: String,
    val label: String,
    val amountCents: Long,
    val count: Int
)

data class MonthlyCommitmentItem(
    val key: String,
    val itemType: String, // credit_bill | phone_plan | subscription | recurring | planned
    val typeLabel: String,
    val refId: Long,
    val name: String,
    val dueDate: String,
    val dueLabel: String,
    val daysLeft: Int,
    val amountCents: Long,
    val category: String,
    val subtitle: String,
    val isDueSoon: Boolean,
    val actionTarget: String
)

data class MonthlyCommitmentSummary(
    val ym: String,
    val owner: String = "me",
    val totalDueCents: Long = 0L,
    val itemCount: Int = 0,
    val breakdown: List<CommitmentBreakdownItem> = emptyList(),
    val items: List<MonthlyCommitmentItem> = emptyList()
)

data class AuthUserInfo(
    val id: Long,
    val username: String,
    val displayName: String,
    val isAdmin: Boolean,
    val monthlyBudgetCents: Long = 0L,
    val custodyName: String = "亲属卡/代管",
    val txCount: Int = 0,
    val subCount: Int = 0
)

data class AuthMeData(
    val user: AuthUserInfo,
    val authMode: String, // session | legacy_token
    val registrationInviteCode: String,
    val users: List<AuthUserInfo>
)

data class AuthLoginResult(
    val ok: Boolean,
    val token: String = "",
    val user: AuthUserInfo? = null,
    val error: String = ""
)

data class AuthSessionItem(
    val id: Long,
    val deviceName: String,
    val createdAt: Long,
    val lastUsedAt: Long,
    val isCurrent: Boolean
)

data class PickupCodeItem(
    val id: Long, // >0 为云端 server_id；<=0 为本地离线未同步记录（取 -localId）
    val localId: Long? = null,
    val code: String,
    val station: String = "",
    val carrier: String = "",
    val rawText: String = "",
    val sender: String = "",
    val sourceDevice: String = "",
    val receivedAt: Long = 0L,
    val isPicked: Boolean = false,
    val pickedAt: Long = 0L,
    val note: String = "",
    val pendingSync: Boolean = false
) {
    fun stableKey(): String = if (id > 0L) "s_$id" else "l_${localId ?: -id}"
}

data class HistoryImportCandidate(
    val merchant: String,
    val amountCents: Long,
    val direction: String, // expense | income
    val occurredAt: Long,
    val timePrecision: String = "minute", // minute | day
    val channel: String = "manual",
    val paymentMethod: String = "",
    val category: String = "其他",
    val purpose: String = "",
    val owner: String = "me",
    val sourceImages: List<Int> = emptyList(),
    val mergedCount: Int = 1
)

data class HistoryImportExisting(
    val id: Long,
    val merchant: String,
    val amountCents: Long,
    val direction: String,
    val occurredAt: Long,
    val channel: String,
    val paymentMethod: String,
    val category: String,
    val purpose: String,
    val owner: String
)

data class HistoryImportPreviewItem(
    val itemKey: String,
    val status: String, // new | conflict | identical
    val defaultAction: String, // insert | keep_existing | skip
    val diffFields: List<String>,
    val imported: HistoryImportCandidate,
    val existing: HistoryImportExisting?
)

data class HistoryImportPreviewResult(
    val engine: String,
    val screenshotCount: Int,
    val rawExtractedCount: Int,
    val crossScreenshotDeduped: Int,
    val totalUniqueCount: Int,
    val newCount: Int,
    val conflictCount: Int,
    val identicalCount: Int,
    val items: List<HistoryImportPreviewItem>
)

data class HistoryImportCommitDecision(
    val action: String, // insert | overwrite | skip | keep_both
    val existingId: Long? = null,
    val candidate: HistoryImportCandidate
)

data class HistoryImportCommitResult(
    val inserted: Int,
    val overwritten: Int,
    val skipped: Int,
    val batchKey: String = ""
)

data class HistoryImportBatchItem(
    val id: Long,
    val batchKey: String,
    val owner: String,
    val insertedCount: Int,
    val activeInsertedCount: Int,
    val overwrittenCount: Int,
    val skippedCount: Int,
    val totalAmountCents: Long,
    val sampleMerchants: List<String>,
    val isReverted: Boolean,
    val revertedAt: Long,
    val createdAt: Long,
    val isLegacy: Boolean,
    val canRollback: Boolean
)

data class HistoryImportRollbackResult(
    val batchKey: String,
    val deletedInserted: Int,
    val restoredOverwritten: Int,
    val isLegacy: Boolean
)

class OverviewCache(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("auto_ledger_overview_cache", Context.MODE_PRIVATE)

    fun save(ym: String, owner: String, rawJson: String, userId: Long = 1L) {
        sp.edit().putString("u${userId}_${owner}_${ym}", rawJson).apply()
    }

    fun load(ym: String, owner: String, userId: Long = 1L): MonthlyOverviewData? {
        val raw = sp.getString("u${userId}_${owner}_${ym}", null)
            ?: (if (userId == 1L) sp.getString("${owner}_${ym}", null) else null)
            ?: return null
        return try {
            OverviewParser.parseOverviewJson(raw, fromCache = true)
        } catch (_: Exception) {
            null
        }
    }
}
