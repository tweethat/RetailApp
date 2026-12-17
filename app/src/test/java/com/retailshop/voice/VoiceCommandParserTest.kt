package com.retailshop.voice

import com.retailshop.voice.domain.PromoEngine
import com.retailshop.voice.domain.ShopProduct
import com.retailshop.voice.domain.SpeechNormalizer
import com.retailshop.voice.domain.VoiceCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandParserTest {

    private val parser = VoiceCommandParser()

    private val sampleCatalog = listOf(
        ShopProduct("DW005", "Coke PET", "Drinks & Water", "PET soft drink", "Coke", "50cl", "Unit", "366.67", "500", "Bottle", "1", "DW005", listOf("Coke PET", "Coke 50cl")),
        ShopProduct("DW006", "Fanta PET", "Drinks & Water", "PET soft drink", "Fanta", "50cl", "Unit", "366.67", "500", "Bottle", "1", "DW006", listOf("Fanta PET", "Fanta 50cl")),
        ShopProduct("DW013", "Coke PET", "Drinks & Water", "PET soft drink", "Coke", "35cl", "Unit", "241.67", "300", "Bottle", "1", "DW013", listOf("Coke PET", "Coke 35cl")),
        ShopProduct("DW038", "Orijin Bitters Glass Bottle", "Drinks & Water", "Alcoholic bitters", "Orijin", "75cl", "Unit", "3100", "4000", "Glass bottle", "1", "DW038"),
        ShopProduct("DW039", "Orijin Bitters PET", "Drinks & Water", "Alcoholic bitters", "Orijin", "20cl", "Unit", "937.5", "1100", "Bottle", "1", "DW039"),
        ShopProduct("CG001", "Rothmans Cigarette - Unit", "Convenience Grocery", "Cigarettes", "Rothmans", "", "Unit", "43", "66.67", "Stick", "1", "CG001"),
        ShopProduct("CG002", "Rothmans Cigarette - Pack", "Convenience Grocery", "Cigarettes", "Rothmans", "", "Pack", "860", "1000", "Stick", "20", "CG001"),
        ShopProduct("CG012", "Benson & Hedges Cigarette - Pack", "Convenience Grocery", "Cigarettes", "Benson & Hedges", "", "Pack", "1180", "1300", "Stick", "20", "CG011"),
        ShopProduct("EI006", "MTN Recharge Voucher ₦200", "Essential Items", "Recharge Paper Voucher", "MTN", "₦200", "Unit", "195", "200", "Voucher", "1", "EI006"),
        ShopProduct("RS019", "Vicks Blue", "Ready to Eat / Snacks", "Sweets", "Vicks Blue", "", "Unit", "14.58", "33.33", "Sweet", "1", "RS019"),
        ShopProduct("CH058", "Colgate Sachet", "Convenience Household", "Toothpaste", "Colgate", "Sachet", "Sachet", "70", "100", "Sachet", "1", "CH058"),
        ShopProduct("CH062", "Oral B Medium Toothpaste", "Convenience Household", "Toothpaste", "Oral B", "Medium", "Tube", "666.67", "900", "Tube", "1", "CH062")
    )

    @Test
    fun numericCommasInsideAmountsAreNotSplitAsMultipleProducts() {
        val parsed = parser.parse("Kuda POS withdrawal 20,000 fee 400", sampleCatalog)
        assertEquals("POS / Transfer", parsed.commandType)
        assertEquals("Withdrawal", parsed.posType)
        assertEquals("20000", parsed.principal)
        assertEquals("400", parsed.fee)
        assertEquals("Kuda POS", parsed.account)
        assertTrue(parsed.lineItems.isEmpty())
    }

    @Test
    fun multiLineCommaAndAndSplittingWorksSafely() {
        val parsed = parser.parse("sell 2 coke 50cl, 1 rothmans pack via palmpay transfer", sampleCatalog)
        assertEquals("Sale", parsed.commandType)
        assertEquals("Bank/POS", parsed.paymentMethod)
        assertEquals("PalmPay POS", parsed.account)
        assertEquals("Incoming Transfer", parsed.paymentChannel)
        assertEquals(2, parsed.lineItems.size)
        assertNull(parsed.singleProduct)
        assertTrue(parsed.unresolvedChunks.isEmpty())
        assertEquals("DW005", parsed.lineItems[0].product.sku)
        assertEquals("2", parsed.lineItems[0].quantity)
        assertEquals("CG002", parsed.lineItems[1].product.sku)
        assertEquals("1", parsed.lineItems[1].quantity)
    }

    @Test
    fun multiLineTrailingPaymentAndProductWithAndDoNotBreakParsing() {
        val trailingCash = parser.parse("sell 2 coke 50cl, 1 fanta 50cl, cash", sampleCatalog)
        assertEquals(2, trailingCash.lineItems.size)
        assertTrue(trailingCash.unresolvedChunks.isEmpty())
        assertEquals("Cash", trailingCash.paymentMethod)

        val bensonAndHedges = parser.parse("sell 2 coke 50cl and 1 benson and hedges pack", sampleCatalog)
        assertEquals(2, bensonAndHedges.lineItems.size)
        assertTrue(bensonAndHedges.unresolvedChunks.isEmpty())
        assertEquals("CG012", bensonAndHedges.lineItems[1].product.sku)

        val continuous = parser.parse("sell 2 coke 50cl 3 fanta 50cl", sampleCatalog)
        assertEquals(2, continuous.lineItems.size)
        assertEquals("DW005", continuous.lineItems[0].product.sku)
        assertEquals("DW006", continuous.lineItems[1].product.sku)
    }

    @Test
    fun hardConstraintPreventsWrongOriginSubstitution() {
        val parsed = parser.parse("sell 2 origin 50cl cash", sampleCatalog)
        assertNull(parsed.singleProduct)
    }

    @Test
    fun rechargeVoucherDenominationIsNotExtractedAsQuantity() {
        val parsed = parser.parse("sell 3 MTN 200 cash", sampleCatalog)
        assertEquals("EI006", parsed.singleProduct?.sku)
        assertEquals("3", parsed.quantityText)
    }

    @Test
    fun speechNormalizerHandlesObservedShopPosVariants() {
        val norm = SpeechNormalizer.normalize("pierce withdrawal 20,000 free 300 pompeii")
        assertTrue(norm.startsWith("pos withdrawal 20000 fee 300"))
        assertEquals("PalmPay POS", parser.detectAccount(norm))
    }

    @Test
    fun promoPricingComputesExpectedGroups() {
        val rothmansUnit = sampleCatalog.first { it.sku == "CG001" }
        assertEquals(80.0, PromoEngine.promotionTotal(rothmansUnit, 1.0)!!, 0.01)
        assertEquals(150.0, PromoEngine.promotionTotal(rothmansUnit, 2.0)!!, 0.01)
        assertEquals(200.0, PromoEngine.promotionTotal(rothmansUnit, 3.0)!!, 0.01)
        assertEquals(280.0, PromoEngine.promotionTotal(rothmansUnit, 4.0)!!, 0.01)

        val vicks = sampleCatalog.first { it.sku == "RS019" }
        assertEquals(100.0, PromoEngine.promotionTotal(vicks, 3.0)!!, 0.01)
        assertEquals(150.0, PromoEngine.promotionTotal(vicks, 4.0)!!, 0.01)
    }
}
