package com.retailshop.voice

import com.retailshop.voice.domain.PackagingConversionResult
import com.retailshop.voice.domain.PackagingConverter
import com.retailshop.voice.domain.ShopProduct
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PackagingConverterTest {

    @Test
    fun packSkuConvertsToParentBaseUnits() {
        val rothmansPack = ShopProduct(
            sku = "CG002", name = "Rothmans Cigarette - Pack",
            saleUnit = "Pack", unitCost = "860", sellPrice = "1000",
            baseStockUnit = "Stick", unitsPerPack = "20", parentSku = "CG001"
        )
        val result = PackagingConverter.resolve(rothmansPack, 2.0, "Pack", "Sale", null)
        assertTrue(result is PackagingConversionResult.Converted)
        val converted = result as PackagingConversionResult.Converted
        assertEquals(40.0, converted.baseQty, 0.001)
        assertEquals("CG001", converted.stockGroupSku)
        assertEquals(1000.0, converted.unitPriceOrCost, 0.001)
    }

    @Test
    fun singleBottleSkuWithCartonMetadataDeductsSingleBottleOnUnitSale() {
        // v4.8.3.2: DW048 has unit sellPrice=600, unitCost=187.5, unitsPerPack=48 (carton size).
        val loadedBitters = ShopProduct(
            sku = "DW048", name = "Loaded Bitters PET",
            saleUnit = "Unit", unitCost = "187.5", sellPrice = "600",
            baseStockUnit = "Bottle", unitsPerPack = "48", parentSku = "DW048"
        )
        val unitSale = PackagingConverter.resolve(loadedBitters, 3.0, "", "Sale", null)
        assertTrue(unitSale is PackagingConversionResult.Converted)
        val c1 = unitSale as PackagingConversionResult.Converted
        assertEquals(3.0, c1.baseQty, 0.001)
        assertEquals(600.0, c1.unitPriceOrCost, 0.001)

        // Purchasing 2 cartons converts 2 * 48 = 96 bottles at 48 * 187.5 = 9000/carton.
        val cartonPurchase = PackagingConverter.resolve(loadedBitters, 2.0, "Carton", "Purchase", null)
        assertTrue(cartonPurchase is PackagingConversionResult.Converted)
        val c2 = cartonPurchase as PackagingConversionResult.Converted
        assertEquals(96.0, c2.baseQty, 0.001)
        assertEquals(9000.0, c2.unitPriceOrCost, 0.001)
    }

    @Test
    fun cartonSaleWithoutExplicitCartonPriceIsBlockedForSafety() {
        val loadedBitters = ShopProduct(
            sku = "DW048", name = "Loaded Bitters PET",
            saleUnit = "Unit", unitCost = "187.5", sellPrice = "600",
            baseStockUnit = "Bottle", unitsPerPack = "48", parentSku = "DW048"
        )
        val res = PackagingConverter.resolve(loadedBitters, 1.0, "Carton", "Sale", null)
        assertTrue(res is PackagingConversionResult.Blocked)
    }
}

