package com.retailshop.voice

import com.retailshop.voice.domain.ApprovalPolicy
import com.retailshop.voice.domain.UserRole
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalPolicyTest {

    @Test
    fun cashierBasicSaleAndPosWithdrawalAutoApprove() {
        val sale = ApprovalPolicy.evaluate(
            actorRole = UserRole.CASHIER,
            commandType = "Sale",
            posType = "",
            paymentChannel = "Incoming Transfer",
            expectedNormalTotal = 1000.0,
            discountAmount = 0.0
        )
        assertTrue(sale.allowedForActor)
        assertFalse(sale.requiresSupervisorApproval)

        val posWithdrawal = ApprovalPolicy.evaluate(
            actorRole = UserRole.CASHIER,
            commandType = "POS / Transfer",
            posType = "Withdrawal",
            paymentChannel = "Card Swipe",
            expectedNormalTotal = 20000.0,
            discountAmount = 0.0
        )
        assertTrue(posWithdrawal.allowedForActor)
        assertFalse(posWithdrawal.requiresSupervisorApproval)
    }

    @Test
    fun cashierLiveBankDebitAndLargeDiscountsRequireSupervisorApproval() {
        val deposit = ApprovalPolicy.evaluate(
            actorRole = UserRole.CASHIER,
            commandType = "POS / Transfer",
            posType = "Cash Deposit / Instant Transfer",
            paymentChannel = "Outgoing Transfer",
            expectedNormalTotal = 20000.0,
            discountAmount = 0.0
        )
        assertTrue(deposit.allowedForActor)
        assertTrue(deposit.requiresSupervisorApproval)

        val outgoingTransfer = ApprovalPolicy.evaluate(
            actorRole = UserRole.CASHIER,
            commandType = "POS / Transfer",
            posType = "Transfer",
            paymentChannel = "Outgoing Transfer",
            expectedNormalTotal = 15000.0,
            discountAmount = 0.0
        )
        assertTrue(outgoingTransfer.allowedForActor)
        assertTrue(outgoingTransfer.requiresSupervisorApproval)

        val largeDiscount = ApprovalPolicy.evaluate(
            actorRole = UserRole.CASHIER,
            commandType = "Sale",
            posType = "",
            paymentChannel = "",
            expectedNormalTotal = 2000.0,
            discountAmount = 500.0
        )
        assertTrue(largeDiscount.allowedForActor)
        assertTrue(largeDiscount.requiresSupervisorApproval)
    }

    @Test
    fun cashierCannotCreatePurchasesOrExpenses() {
        val purchase = ApprovalPolicy.evaluate(
            actorRole = UserRole.CASHIER,
            commandType = "Purchase",
            posType = "",
            paymentChannel = "",
            expectedNormalTotal = 5000.0,
            discountAmount = 0.0
        )
        assertFalse(purchase.allowedForActor)
    }
}

