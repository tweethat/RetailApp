package com.retailshop.voice

import com.retailshop.voice.domain.AccountingEngine
import com.retailshop.voice.domain.CounterpartySnapshot
import com.retailshop.voice.domain.ExpenseCategory
import com.retailshop.voice.domain.LedgerLineSnapshot
import com.retailshop.voice.domain.LedgerTxSnapshot
import com.retailshop.voice.domain.PosFeeEngine
import com.retailshop.voice.domain.ProviderOpening
import com.retailshop.voice.domain.SettlementSnapshot
import com.retailshop.voice.domain.SetupSnapshot
import com.retailshop.voice.domain.ShopProduct
import com.retailshop.voice.domain.VoiceCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2And3AccountingTest {

    @Test
    fun posFeeBandLookupMatchesDefaultAndCanonicalTypes() {
        val bands = PosFeeEngine.defaultFeeBands()
        assertEquals(100.0, PosFeeEngine.lookupFee("Withdrawal", 4500.0, bands)!!, 0.01)
        assertEquals(300.0, PosFeeEngine.lookupFee("Cash Withdrawal", 15000.0, bands)!!, 0.01)
        assertEquals(500.0, PosFeeEngine.lookupFee("Transfer", 40000.0, bands)!!, 0.01)
    }

    @Test
    fun expenseCategoryDetectionMapsShopExpensesCorrectly() {
        val parser = VoiceCommandParser()
        assertEquals(ExpenseCategory.POWER_FUEL.label, parser.detectExpenseCategory("expense generator fuel amount 5000"))
        assertEquals(ExpenseCategory.TRANSPORT.label, parser.detectExpenseCategory("spent transport waybill 2500"))
        assertEquals(ExpenseCategory.REPAIRS_SUPPLIES.label, parser.detectExpenseCategory("expense polythene bag 1200"))
    }

    @Test
    fun fullPnlBalanceSheetProvidersSettlementsAndReconciliationCheckToZero() {
        val setup = SetupSnapshot(openingCash = 50000.0, openingReceivables = 0.0, openingPayables = 0.0)
        val products = listOf(
            ShopProduct(sku = "DW005", name = "Coke PET", unitCost = "350", sellPrice = "500", openingQty = 10.0)
        )
        val providers = listOf(
            ProviderOpening("PalmPay POS", "POS_WALLET", 20000.0),
            ProviderOpening("OPay POS", "POS_WALLET", 30000.0)
        )
        val parties = listOf(
            CounterpartySnapshot(1L, "Ada", "CUSTOMER", "", openingBalance = 0.0, isActive = true),
            CounterpartySnapshot(2L, "Chief Supplier", "SUPPLIER", "", openingBalance = 0.0, isActive = true)
        )
        val txs = listOf(
            // 1. Credit Purchase of 10 Coke @ 350 = 3,500
            LedgerTxSnapshot(
                id = 1, date = "2026-05-01", commandType = "Purchase", paymentMethod = "Credit",
                accountProvider = "", counterpartyId = 2L, counterpartyRef = "Chief Supplier",
                expenseCategory = "", posType = "", principalAmount = 0.0, feeCharged = 0.0,
                providerCharge = 0.0, posResultStatus = "", discountAmount = 0.0, totalAmount = 3500.0,
                status = "Approved",
                lines = listOf(LedgerLineSnapshot("DW005", 10.0, 10.0, "DW005", 3500.0, 350.0))
            ),
            // 2. Credit Sale of 4 Coke @ 500 = 2,000 (COGS = 1,400)
            LedgerTxSnapshot(
                id = 2, date = "2026-05-01", commandType = "Sale", paymentMethod = "Credit",
                accountProvider = "", counterpartyId = 1L, counterpartyRef = "Ada",
                expenseCategory = "", posType = "", principalAmount = 0.0, feeCharged = 0.0,
                providerCharge = 0.0, posResultStatus = "", discountAmount = 0.0, totalAmount = 2000.0,
                status = "Approved",
                lines = listOf(LedgerLineSnapshot("DW005", 4.0, 4.0, "DW005", 2000.0, 350.0))
            ),
            // 3. POS Withdrawal 10,000 via PalmPay (Cash fee 200, provider charge 20) -> Net POS = 180
            LedgerTxSnapshot(
                id = 3, date = "2026-05-01", commandType = "POS / Transfer", paymentMethod = "Cash",
                accountProvider = "PalmPay POS", counterpartyId = null, counterpartyRef = "",
                expenseCategory = "", posType = "Withdrawal", principalAmount = 10000.0,
                feeCharged = 200.0, providerCharge = 20.0, posResultStatus = "Successful",
                discountAmount = 0.0, totalAmount = 180.0, status = "Approved"
            ),
            // 4. Reversed POS Transfer 5,000 via OPay -> must NOT affect Cash, OPay, or Profit
            LedgerTxSnapshot(
                id = 4, date = "2026-05-01", commandType = "POS / Transfer", paymentMethod = "Cash",
                accountProvider = "OPay POS", counterpartyId = null, counterpartyRef = "",
                expenseCategory = "", posType = "Transfer", principalAmount = 5000.0,
                feeCharged = 100.0, providerCharge = 10.0, posResultStatus = "Reversed",
                discountAmount = 0.0, totalAmount = 90.0, status = "Approved"
            ),
            // 5. Fuel Expense 1,000 Cash
            LedgerTxSnapshot(
                id = 5, date = "2026-05-01", commandType = "Expense", paymentMethod = "Cash",
                accountProvider = "", counterpartyId = null, counterpartyRef = "",
                expenseCategory = ExpenseCategory.POWER_FUEL.label, posType = "",
                principalAmount = 0.0, feeCharged = 0.0, providerCharge = 0.0,
                posResultStatus = "", discountAmount = 0.0, totalAmount = 1000.0, status = "Approved"
            )
        )
        val settlements = listOf(
            // Ada pays 1,500 into OPay POS -> Ada owes 500
            SettlementSnapshot(1L, "2026-05-01", "CUSTOMER_RECEIPT", 1L, "Ada", 1500.0, "Bank/POS", "OPay POS", "Approved"),
            // Shop pays Chief Supplier 2,000 Cash -> Shop owes 1,500
            SettlementSnapshot(2L, "2026-05-01", "SUPPLIER_PAYMENT", 2L, "Chief Supplier", 2000.0, "Cash", "", "Approved")
        )

        val bundle = AccountingEngine.generateFinancialReport(
            setup, products, providers, parties, txs, settlements, "2026-05-01", "2026-05-01"
        )

        // P&L: Net Sales 2000 - COGS 1400 = Gross Profit 600 + Net POS 180 - Expense 1000 = -220
        assertEquals(600.0, bundle.periodPnl.grossProfit, 0.01)
        assertEquals(180.0, bundle.periodPnl.netPosIncome, 0.01)
        assertEquals(-220.0, bundle.periodPnl.netProfit, 0.01)

        // Cash = 50000 - 10000 + 200 - 1000 - 2000 = 37200
        assertEquals(37200.0, bundle.balanceSheet.cashOnHand, 0.01)
        // PalmPay = 20000 + 10000 - 20 = 29980; OPay = 30000 + 1500 = 31500
        val palmpay = bundle.providerBalances.first { it.providerName == "PalmPay POS" }
        val opay = bundle.providerBalances.first { it.providerName == "OPay POS" }
        assertEquals(29980.0, palmpay.closingBalance, 0.01)
        assertEquals(31500.0, opay.closingBalance, 0.01)
        assertEquals(1, opay.failedOrReversedPosCount)

        // Debtors & Payables
        assertEquals(500.0, bundle.balanceSheet.accountsReceivable, 0.01)
        assertEquals(1500.0, bundle.balanceSheet.accountsPayable, 0.01)

        // Balance Sheet Check MUST equal 0
        assertEquals(0.0, bundle.balanceSheet.balanceCheck, 0.01)

        // POS Check = 0 verification
        val exactRecon = AccountingEngine.computeReconciliationCheck(
            expectedCash = 37200.0,
            countedCash = 37200.0,
            expectedProviders = mapOf("PalmPay POS" to 29980.0, "OPay POS" to 31500.0),
            countedProviders = mapOf("PalmPay POS" to 29980.0, "OPay POS" to 31500.0)
        )
        assertTrue(exactRecon.isBalancedZero)
        assertEquals(0.0, exactRecon.checkVariance, 0.01)

        val mismatchRecon = AccountingEngine.computeReconciliationCheck(
            expectedCash = 37200.0,
            countedCash = 37000.0,
            expectedProviders = mapOf("PalmPay POS" to 29980.0),
            countedProviders = mapOf("PalmPay POS" to 29980.0)
        )
        assertFalse(mismatchRecon.isBalancedZero)
        assertEquals(-200.0, mismatchRecon.checkVariance, 0.01)
    }
}
