package com.retailshop.voice.domain

data class ApprovalDecision(
    val allowedForActor: Boolean,
    val requiresSupervisorApproval: Boolean,
    val reason: String = ""
)

object ApprovalPolicy {
    const val LARGE_DISCOUNT_AMOUNT_NGN = 500.0
    const val LARGE_DISCOUNT_RATIO = 0.15
    const val MIN_PERCENT_DISCOUNT_AMOUNT_NGN = 100.0

    fun evaluate(
        actorRole: UserRole,
        commandType: String,
        posType: String,
        paymentChannel: String,
        expectedNormalTotal: Double,
        discountAmount: Double
    ): ApprovalDecision {
        // Admin & Supervisor can post anything immediately.
        if (actorRole == UserRole.ADMIN || actorRole == UserRole.SUPERVISOR) {
            return ApprovalDecision(allowedForActor = true, requiresSupervisorApproval = false)
        }

        // Cashier role restrictions:
        // 1. Purchases (supplier info) and Expenses are Admin/Supervisor only.
        if (commandType == "Purchase" || commandType == "Expense") {
            return ApprovalDecision(
                allowedForActor = false,
                requiresSupervisorApproval = true,
                reason = "$commandType requires an Admin or Supervisor profile."
            )
        }

        // 2. Any POS / Transfer that debits our live bank account requires Supervisor approval.
        val isLiveBankDebit = commandType == "POS / Transfer" && (
            posType.equals("Cash Deposit / Instant Transfer", ignoreCase = true) ||
                posType.equals("Transfer", ignoreCase = true) ||
                paymentChannel.equals("Outgoing Transfer", ignoreCase = true)
            )
        if (isLiveBankDebit) {
            return ApprovalDecision(
                allowedForActor = true,
                requiresSupervisorApproval = true,
                reason = "Live bank debit ($posType) requires Supervisor approval."
            )
        }

        // 3. Large discounts on Sales require Supervisor approval.
        val isLargeDiscount = commandType == "Sale" && (
            discountAmount >= LARGE_DISCOUNT_AMOUNT_NGN ||
                (discountAmount >= MIN_PERCENT_DISCOUNT_AMOUNT_NGN &&
                    expectedNormalTotal > 0.0 &&
                    (discountAmount / expectedNormalTotal) >= LARGE_DISCOUNT_RATIO)
            )
        if (isLargeDiscount) {
            return ApprovalDecision(
                allowedForActor = true,
                requiresSupervisorApproval = true,
                reason = "Large discount (₦${MoneyFormat.format(discountAmount)}) requires Supervisor approval."
            )
        }

        // 4. All other basic Sales & POS Withdrawals / Cash Backs auto-approve with zero delay.
        return ApprovalDecision(allowedForActor = true, requiresSupervisorApproval = false)
    }
}
