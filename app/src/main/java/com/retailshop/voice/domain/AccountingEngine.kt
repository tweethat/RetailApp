package com.retailshop.voice.domain

data class LedgerTxSnapshot(
    val id: Long,
    val date: String,
    val commandType: String,
    val paymentMethod: String,
    val accountProvider: String,
    val counterpartyId: Long?,
    val counterpartyRef: String,
    val expenseCategory: String,
    val posType: String,
    val principalAmount: Double,
    val feeCharged: Double,
    val providerCharge: Double,
    val posResultStatus: String,
    val discountAmount: Double,
    val totalAmount: Double,
    val status: String,
    val lines: List<LedgerLineSnapshot> = emptyList()
)

data class LedgerLineSnapshot(
    val sku: String,
    val quantity: Double,
    val baseQty: Double,
    val stockGroupSku: String,
    val lineTotal: Double,
    val unitCostSnapshot: Double
)

data class SettlementSnapshot(
    val id: Long,
    val date: String,
    val settlementType: String, // CUSTOMER_RECEIPT or SUPPLIER_PAYMENT
    val counterpartyId: Long,
    val counterpartyName: String,
    val amount: Double,
    val paymentMethod: String,
    val accountProvider: String,
    val status: String
)

data class CounterpartySnapshot(
    val id: Long,
    val name: String,
    val type: String, // CUSTOMER or SUPPLIER
    val phone: String,
    val openingBalance: Double,
    val isActive: Boolean
)

data class ProviderOpening(
    val providerName: String,
    val accountType: String,
    val openingBalance: Double
)

data class SetupSnapshot(
    val businessName: String = "My Retail Shop",
    val bookStartDate: String = "2026-01-01",
    val openingCash: Double = 0.0,
    val openingReceivables: Double = 0.0,
    val openingPayables: Double = 0.0,
    val openingOtherAssets: Double = 0.0,
    val openingOtherLiabilities: Double = 0.0
)

data class ProviderBalanceSummary(
    val providerName: String,
    val accountType: String,
    val openingBalance: Double,
    val totalInflows: Double,
    val totalOutflows: Double,
    val closingBalance: Double,
    val successfulPosCount: Int,
    val failedOrReversedPosCount: Int
)

data class CounterpartyBalanceSummary(
    val counterparty: CounterpartySnapshot,
    val openingBalance: Double,
    val creditActivity: Double, // Credit sales (AR) or credit purchases (AP)
    val settlementsTotal: Double, // Receipts (AR) or Payments (AP)
    val currentBalance: Double
)

data class ProfitAndLossReport(
    val fromDate: String,
    val toDate: String,
    val grossSales: Double,
    val salesDiscounts: Double,
    val netSales: Double,
    val cogs: Double,
    val grossProfit: Double,
    val posFeeCharged: Double,
    val posProviderCharges: Double,
    val netPosIncome: Double,
    val expensesByCategory: Map<String, Double>,
    val totalExpenses: Double,
    val netProfit: Double
)

data class BalanceSheetReport(
    val asOfDate: String,
    val cashOnHand: Double,
    val totalBankAndPos: Double,
    val inventoryAtCost: Double,
    val accountsReceivable: Double,
    val otherAssets: Double,
    val totalAssets: Double,
    val accountsPayable: Double,
    val otherLiabilities: Double,
    val totalLiabilities: Double,
    val openingCapital: Double,
    val cumulativeNetProfit: Double,
    val totalEquity: Double,
    val balanceCheck: Double // Total Assets - (Total Liabilities + Total Equity) == 0
)

data class FinancialReportBundle(
    val periodPnl: ProfitAndLossReport,
    val balanceSheet: BalanceSheetReport,
    val providerBalances: List<ProviderBalanceSummary>,
    val customerBalances: List<CounterpartyBalanceSummary>,
    val supplierBalances: List<CounterpartyBalanceSummary>,
    val failedOrReversedPosCount: Int
)

data class ReconciliationCheckResult(
    val expectedCash: Double,
    val countedCash: Double,
    val cashVariance: Double,
    val expectedProviderTotal: Double,
    val countedProviderTotal: Double,
    val providerVariance: Double,
    val checkVariance: Double, // (countedCash + countedProviderTotal) - (expectedCash + expectedProviderTotal)
    val isBalancedZero: Boolean
)

object AccountingEngine {

    fun computeReconciliationCheck(
        expectedCash: Double,
        countedCash: Double,
        expectedProviders: Map<String, Double>,
        countedProviders: Map<String, Double>
    ): ReconciliationCheckResult {
        val expProvTotal = MoneyFormat.round2(expectedProviders.values.sum())
        val cntProvTotal = MoneyFormat.round2(
            expectedProviders.keys.sumOf { countedProviders[it] ?: 0.0 } +
                countedProviders.filterKeys { it !in expectedProviders.keys }.values.sum()
        )
        val cashVar = MoneyFormat.round2(countedCash - expectedCash)
        val provVar = MoneyFormat.round2(cntProvTotal - expProvTotal)
        val check = MoneyFormat.round2((countedCash + cntProvTotal) - (expectedCash + expProvTotal))
        return ReconciliationCheckResult(
            expectedCash = MoneyFormat.round2(expectedCash),
            countedCash = MoneyFormat.round2(countedCash),
            cashVariance = cashVar,
            expectedProviderTotal = expProvTotal,
            countedProviderTotal = cntProvTotal,
            providerVariance = provVar,
            checkVariance = check,
            isBalancedZero = kotlin.math.abs(check) < 0.01
        )
    }

    fun generateFinancialReport(
        setup: SetupSnapshot,
        products: List<ShopProduct>,
        providerOpenings: List<ProviderOpening>,
        counterparties: List<CounterpartySnapshot>,
        transactions: List<LedgerTxSnapshot>,
        settlements: List<SettlementSnapshot>,
        fromDate: String,
        toDate: String
    ): FinancialReportBundle {
        val approvedTx = transactions.filter { it.status.equals(WorkflowStatus.APPROVED.label, ignoreCase = true) }
        val approvedSettlements = settlements.filter { it.status.equals(WorkflowStatus.APPROVED.label, ignoreCase = true) }

        val periodTx = approvedTx.filter { it.date in fromDate..toDate }
        val asOfTx = approvedTx.filter { it.date <= toDate }
        val asOfSettlements = approvedSettlements.filter { it.date <= toDate }

        val periodPnl = computePnl(fromDate, toDate, periodTx)
        val cumulativePnl = computePnl("0000-00-00", toDate, asOfTx)

        // Cash & Per-Provider Balances up to toDate
        val providerMap = linkedMapOf<String, ProviderState>()
        for (p in providerOpenings) {
            providerMap[p.providerName] = ProviderState(
                providerName = p.providerName,
                accountType = p.accountType,
                openingBalance = p.openingBalance
            )
        }
        fun providerBucket(name: String): ProviderState {
            val key = name.trim().ifBlank { "Unassigned Bank/POS" }
            return providerMap.getOrPut(key) {
                ProviderState(providerName = key, accountType = "BANK", openingBalance = 0.0)
            }
        }

        var cash = setup.openingCash
        var openingInventoryValue = 0.0
        for (product in products) {
            openingInventoryValue += product.openingQty * product.costDouble()
        }
        openingInventoryValue = MoneyFormat.round2(openingInventoryValue)

        var totalPurchasedInventory = 0.0
        var totalCogs = 0.0
        var unlinkedCreditSales = 0.0
        var unlinkedCreditPurchases = 0.0
        var failedOrReversedCount = 0

        val customerCredits = mutableMapOf<Long, Double>()
        val supplierCredits = mutableMapOf<Long, Double>()

        fun resolvePartyId(tx: LedgerTxSnapshot, expectedType: String): Long? {
            if (tx.counterpartyId != null) return tx.counterpartyId
            val ref = tx.counterpartyRef.trim()
            if (ref.isBlank()) return null
            return counterparties.firstOrNull {
                it.type.equals(expectedType, ignoreCase = true) &&
                    it.name.equals(ref, ignoreCase = true)
            }?.id
        }

        for (tx in asOfTx) {
            when (tx.commandType) {
                "Sale" -> {
                    val lineCogs = tx.lines.sumOf { it.quantity * it.unitCostSnapshot }
                    totalCogs += lineCogs
                    when (tx.paymentMethod) {
                        "Cash" -> cash += tx.totalAmount
                        "Bank/POS" -> providerBucket(tx.accountProvider).inflow(tx.totalAmount)
                        "Credit" -> {
                            val cid = resolvePartyId(tx, CounterpartyType.CUSTOMER.name)
                            if (cid != null) customerCredits[cid] = (customerCredits[cid] ?: 0.0) + tx.totalAmount
                            else unlinkedCreditSales += tx.totalAmount
                        }
                    }
                }

                "Purchase" -> {
                    totalPurchasedInventory += tx.totalAmount
                    when (tx.paymentMethod) {
                        "Cash" -> cash -= tx.totalAmount
                        "Bank/POS" -> providerBucket(tx.accountProvider).outflow(tx.totalAmount)
                        "Credit" -> {
                            val sid = resolvePartyId(tx, CounterpartyType.SUPPLIER.name)
                            if (sid != null) supplierCredits[sid] = (supplierCredits[sid] ?: 0.0) + tx.totalAmount
                            else unlinkedCreditPurchases += tx.totalAmount
                        }
                    }
                }

                "Expense" -> {
                    when (tx.paymentMethod) {
                        "Cash" -> cash -= tx.totalAmount
                        "Bank/POS" -> providerBucket(tx.accountProvider).outflow(tx.totalAmount)
                        "Credit" -> {
                            val sid = resolvePartyId(tx, CounterpartyType.SUPPLIER.name)
                            if (sid != null) supplierCredits[sid] = (supplierCredits[sid] ?: 0.0) + tx.totalAmount
                            else unlinkedCreditPurchases += tx.totalAmount
                        }
                    }
                }

                "POS / Transfer" -> {
                    val bucket = providerBucket(tx.accountProvider)
                    val posStatus = PosResultStatus.fromString(tx.posResultStatus)
                    if (posStatus == PosResultStatus.FAILED || posStatus == PosResultStatus.REVERSED) {
                        bucket.failedOrReversedCount++
                        failedOrReversedCount++
                        continue
                    }
                    bucket.successfulCount++
                    val canonicalType = PosFeeEngine.canonicalPosType(tx.posType)
                    when (canonicalType) {
                        "Withdrawal", "Cash Back" -> {
                            cash -= tx.principalAmount
                            if (tx.paymentMethod == "Bank/POS") {
                                bucket.inflow(tx.principalAmount + tx.feeCharged)
                            } else {
                                cash += tx.feeCharged
                                bucket.inflow(tx.principalAmount)
                            }
                            if (tx.providerCharge > 0.0) {
                                bucket.outflow(tx.providerCharge)
                            }
                        }

                        "Cash Deposit / Instant Transfer", "Transfer" -> {
                            cash += tx.principalAmount + tx.feeCharged
                            bucket.outflow(tx.principalAmount + tx.providerCharge)
                        }
                    }
                }
            }
        }

        val customerSettlementTotals = mutableMapOf<Long, Double>()
        val supplierSettlementTotals = mutableMapOf<Long, Double>()

        for (s in asOfSettlements) {
            when (s.settlementType) {
                "CUSTOMER_RECEIPT" -> {
                    customerSettlementTotals[s.counterpartyId] =
                        (customerSettlementTotals[s.counterpartyId] ?: 0.0) + s.amount
                    if (s.paymentMethod == "Bank/POS") {
                        providerBucket(s.accountProvider).inflow(s.amount)
                    } else {
                        cash += s.amount
                    }
                }

                "SUPPLIER_PAYMENT" -> {
                    supplierSettlementTotals[s.counterpartyId] =
                        (supplierSettlementTotals[s.counterpartyId] ?: 0.0) + s.amount
                    if (s.paymentMethod == "Bank/POS") {
                        providerBucket(s.accountProvider).outflow(s.amount)
                    } else {
                        cash -= s.amount
                    }
                }
            }
        }

        val customerSummaries = counterparties
            .filter { it.type == CounterpartyType.CUSTOMER.name }
            .map { c ->
                val credit = MoneyFormat.round2(customerCredits[c.id] ?: 0.0)
                val settled = MoneyFormat.round2(customerSettlementTotals[c.id] ?: 0.0)
                CounterpartyBalanceSummary(
                    counterparty = c,
                    openingBalance = MoneyFormat.round2(c.openingBalance),
                    creditActivity = credit,
                    settlementsTotal = settled,
                    currentBalance = MoneyFormat.round2(c.openingBalance + credit - settled)
                )
            }

        val supplierSummaries = counterparties
            .filter { it.type == CounterpartyType.SUPPLIER.name }
            .map { s ->
                val credit = MoneyFormat.round2(supplierCredits[s.id] ?: 0.0)
                val settled = MoneyFormat.round2(supplierSettlementTotals[s.id] ?: 0.0)
                CounterpartyBalanceSummary(
                    counterparty = s,
                    openingBalance = MoneyFormat.round2(s.openingBalance),
                    creditActivity = credit,
                    settlementsTotal = settled,
                    currentBalance = MoneyFormat.round2(s.openingBalance + credit - settled)
                )
            }

        val providerSummaries = providerMap.values.map { st ->
            ProviderBalanceSummary(
                providerName = st.providerName,
                accountType = st.accountType,
                openingBalance = MoneyFormat.round2(st.openingBalance),
                totalInflows = MoneyFormat.round2(st.inflows),
                totalOutflows = MoneyFormat.round2(st.outflows),
                closingBalance = MoneyFormat.round2(st.openingBalance + st.inflows - st.outflows),
                successfulPosCount = st.successfulCount,
                failedOrReversedPosCount = st.failedOrReversedCount
            )
        }

        val closingCash = MoneyFormat.round2(cash)
        val totalBankPos = MoneyFormat.round2(providerSummaries.sumOf { it.closingBalance })
        val closingInventory = MoneyFormat.round2(openingInventoryValue + totalPurchasedInventory - totalCogs)
        val closingReceivables = MoneyFormat.round2(
            setup.openingReceivables + customerSummaries.sumOf { it.currentBalance } + unlinkedCreditSales
        )
        val closingPayables = MoneyFormat.round2(
            setup.openingPayables + supplierSummaries.sumOf { it.currentBalance } + unlinkedCreditPurchases
        )

        val totalAssets = MoneyFormat.round2(
            closingCash + totalBankPos + closingInventory + closingReceivables + setup.openingOtherAssets
        )
        val totalLiabilities = MoneyFormat.round2(closingPayables + setup.openingOtherLiabilities)

        // Opening Equity = Opening Assets - Opening Liabilities
        val openingBankPos = providerOpenings.sumOf { it.openingBalance }
        val openingReceivablesTotal = setup.openingReceivables +
            counterparties.filter { it.type == CounterpartyType.CUSTOMER.name }.sumOf { it.openingBalance }
        val openingPayablesTotal = setup.openingPayables +
            counterparties.filter { it.type == CounterpartyType.SUPPLIER.name }.sumOf { it.openingBalance }
        val openingAssets = setup.openingCash + openingBankPos + openingInventoryValue +
            openingReceivablesTotal + setup.openingOtherAssets
        val openingLiabilities = openingPayablesTotal + setup.openingOtherLiabilities
        val openingCapital = MoneyFormat.round2(openingAssets - openingLiabilities)

        val totalEquity = MoneyFormat.round2(openingCapital + cumulativePnl.netProfit)
        val balanceCheck = MoneyFormat.round2(totalAssets - (totalLiabilities + totalEquity))

        val balanceSheet = BalanceSheetReport(
            asOfDate = toDate,
            cashOnHand = closingCash,
            totalBankAndPos = totalBankPos,
            inventoryAtCost = closingInventory,
            accountsReceivable = closingReceivables,
            otherAssets = MoneyFormat.round2(setup.openingOtherAssets),
            totalAssets = totalAssets,
            accountsPayable = closingPayables,
            otherLiabilities = MoneyFormat.round2(setup.openingOtherLiabilities),
            totalLiabilities = totalLiabilities,
            openingCapital = openingCapital,
            cumulativeNetProfit = cumulativePnl.netProfit,
            totalEquity = totalEquity,
            balanceCheck = balanceCheck
        )

        return FinancialReportBundle(
            periodPnl = periodPnl,
            balanceSheet = balanceSheet,
            providerBalances = providerSummaries,
            customerBalances = customerSummaries,
            supplierBalances = supplierSummaries,
            failedOrReversedPosCount = failedOrReversedCount
        )
    }

    private fun computePnl(
        fromDate: String,
        toDate: String,
        txs: List<LedgerTxSnapshot>
    ): ProfitAndLossReport {
        var netSales = 0.0
        var discounts = 0.0
        var cogs = 0.0
        var posFee = 0.0
        var posProviderCharge = 0.0
        val expenseMap = linkedMapOf<String, Double>()
        ExpenseCategory.labels().forEach { expenseMap[it] = 0.0 }

        for (tx in txs) {
            when (tx.commandType) {
                "Sale" -> {
                    netSales += tx.totalAmount
                    discounts += tx.discountAmount
                    cogs += tx.lines.sumOf { it.quantity * it.unitCostSnapshot }
                }

                "Expense" -> {
                    val cat = ExpenseCategory.fromString(tx.expenseCategory).label
                    expenseMap[cat] = MoneyFormat.round2((expenseMap[cat] ?: 0.0) + tx.totalAmount)
                }

                "POS / Transfer" -> {
                    val st = PosResultStatus.fromString(tx.posResultStatus)
                    if (st == PosResultStatus.SUCCESSFUL) {
                        posFee += tx.feeCharged
                        posProviderCharge += tx.providerCharge
                    }
                }
            }
        }

        val rNetSales = MoneyFormat.round2(netSales)
        val rDiscounts = MoneyFormat.round2(discounts)
        val rGrossSales = MoneyFormat.round2(rNetSales + rDiscounts)
        val rCogs = MoneyFormat.round2(cogs)
        val rGrossProfit = MoneyFormat.round2(rNetSales - rCogs)
        val rPosFee = MoneyFormat.round2(posFee)
        val rPosCharge = MoneyFormat.round2(posProviderCharge)
        val rNetPosIncome = MoneyFormat.round2(rPosFee - rPosCharge)
        val nonZeroExpenses = expenseMap.filterValues { it > 0.0 }
        val rTotalExpenses = MoneyFormat.round2(expenseMap.values.sum())
        val rNetProfit = MoneyFormat.round2(rGrossProfit + rNetPosIncome - rTotalExpenses)

        return ProfitAndLossReport(
            fromDate = fromDate,
            toDate = toDate,
            grossSales = rGrossSales,
            salesDiscounts = rDiscounts,
            netSales = rNetSales,
            cogs = rCogs,
            grossProfit = rGrossProfit,
            posFeeCharged = rPosFee,
            posProviderCharges = rPosCharge,
            netPosIncome = rNetPosIncome,
            expensesByCategory = nonZeroExpenses,
            totalExpenses = rTotalExpenses,
            netProfit = rNetProfit
        )
    }

    private class ProviderState(
        val providerName: String,
        val accountType: String,
        val openingBalance: Double
    ) {
        var inflows: Double = 0.0
        var outflows: Double = 0.0
        var successfulCount: Int = 0
        var failedOrReversedCount: Int = 0

        fun inflow(amt: Double) { inflows += amt }
        fun outflow(amt: Double) { outflows += amt }
    }
}
