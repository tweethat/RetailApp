package com.retailshop.voice.domain

data class FeeBand(
    val id: Long = 0L,
    val transactionType: String,
    val fromAmount: Double,
    val toAmount: Double,
    val suggestedFee: Double
)

object PosFeeEngine {

    val defaultProviders = listOf(
        "PalmPay POS" to "POS_WALLET",
        "OPay POS" to "POS_WALLET",
        "Warpspeed/Moniepoint" to "POS_WALLET",
        "Kuda POS" to "POS_WALLET",
        "Kuda Shop Account" to "BANK"
    )

    val supportedPosTypes = listOf(
        "Withdrawal",
        "Cash Back",
        "Cash Deposit / Instant Transfer",
        "Transfer"
    )

    fun canonicalPosType(posType: String): String {
        val clean = posType.trim()
        return when {
            clean.equals("Cash Withdrawal", ignoreCase = true) ||
                clean.equals("Withdrawal", ignoreCase = true) -> "Withdrawal"
            clean.equals("Cash Back", ignoreCase = true) ||
                clean.equals("Cashback", ignoreCase = true) -> "Cash Back"
            clean.equals("Cash Deposit / Instant Transfer", ignoreCase = true) ||
                clean.equals("Deposit", ignoreCase = true) -> "Cash Deposit / Instant Transfer"
            clean.equals("Transfer", ignoreCase = true) -> "Transfer"
            else -> clean
        }
    }

    fun defaultFeeBands(): List<FeeBand> {
        return supportedPosTypes.flatMap { type ->
            listOf(
                FeeBand(transactionType = type, fromAmount = 0.0, toAmount = 5000.0, suggestedFee = 100.0),
                FeeBand(transactionType = type, fromAmount = 5000.01, toAmount = 10000.0, suggestedFee = 200.0),
                FeeBand(transactionType = type, fromAmount = 10000.01, toAmount = 20000.0, suggestedFee = 300.0),
                FeeBand(transactionType = type, fromAmount = 20000.01, toAmount = 50000.0, suggestedFee = 500.0),
                FeeBand(transactionType = type, fromAmount = 50000.01, toAmount = 100000.0, suggestedFee = 1000.0),
                FeeBand(transactionType = type, fromAmount = 100000.01, toAmount = 10000000.0, suggestedFee = 2000.0)
            )
        }
    }

    fun lookupFee(posType: String, principal: Double, bands: List<FeeBand>): Double? {
        if (principal <= 0.0 || bands.isEmpty()) return null
        val target = canonicalPosType(posType)
        val direct = bands.firstOrNull {
            canonicalPosType(it.transactionType).equals(target, ignoreCase = true) &&
                principal >= it.fromAmount &&
                principal <= it.toAmount
        }
        if (direct != null) return direct.suggestedFee

        // Fallback if Transfer uses Cash Deposit / Instant Transfer band or Cash Back uses Withdrawal
        val fallbackType = when (target) {
            "Transfer" -> "Cash Deposit / Instant Transfer"
            "Cash Back" -> "Withdrawal"
            else -> return null
        }
        return bands.firstOrNull {
            canonicalPosType(it.transactionType).equals(fallbackType, ignoreCase = true) &&
                principal >= it.fromAmount &&
                principal <= it.toAmount
        }?.suggestedFee
    }
}
