package com.retailshop.voice.domain

import java.util.Locale

object PromoEngine {

    fun promotionTotal(product: ShopProduct?, quantity: Double): Double? {
        if (product == null || quantity < 0 || quantity % 1.0 != 0.0) return null
        val q = quantity.toInt()

        return when (product.sku.uppercase(Locale.US)) {
            // Rothmans Unit and Benson & Hedges Switch Unit:
            // 1 = ₦80, 2 = ₦150, 3 = ₦200; repeat by groups of three.
            "CG001", "CG013" -> {
                val groups = q / 3
                val remainder = q % 3
                groups * 200.0 + when (remainder) {
                    1 -> 80.0
                    2 -> 150.0
                    else -> 0.0
                }
            }

            // Vicks Blue, Tom Tom, and Cold Sachet Water Unit:
            // ₦100 per complete group of three + ₦50 per remainder piece.
            "RS019", "RS023", "DW067" -> {
                val groups = q / 3
                val remainder = q % 3
                groups * 100.0 + remainder * 50.0
            }

            // Room Temperature Sachet Water Unit: 4 for ₦100 (₦25 each).
            "DW068" -> q * 25.0

            else -> null
        }
    }

    fun promotionRuleLabel(sku: String?): String {
        return when (sku?.uppercase(Locale.US)) {
            "CG001", "CG013" -> "Promo: 1=₦80, 2=₦150, 3=₦200"
            "RS019", "RS023", "DW067" -> "Promo: 1=₦50, 3=₦100"
            "DW068" -> "Promo: 4=₦100 (₦25/unit)"
            else -> ""
        }
    }
}
