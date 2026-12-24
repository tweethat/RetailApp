package com.retailshop.voice

import com.retailshop.voice.domain.CsvUtils
import com.retailshop.voice.domain.PackagingConversionResult
import com.retailshop.voice.domain.PackagingConverter
import com.retailshop.voice.domain.ProductMatcher
import com.retailshop.voice.domain.PromoEngine
import com.retailshop.voice.domain.ShopProduct
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PackagingConverterTest {

    private fun loadCatalogFromAssets(): List<ShopProduct> {
        val file = listOf(
            File("src/main/assets/products_v18_android_catalog.csv"),
            File("app/src/main/assets/products_v18_android_catalog.csv")
        ).firstOrNull { it.exists() }
        assertNotNull("Catalog CSV must exist for full packaging audit", file)

        return file!!.readLines().drop(1).filter { it.isNotBlank() }.map { line ->
            val f = CsvUtils.parseCsvLine(line)
            ShopProduct(
                sku = f[0].trim(),
                name = f[1].trim(),
                category = f[2].trim(),
                subcategory = f[3].trim(),
                brand = f[4].trim(),
                size = f[5].trim(),
                saleUnit = f[6].trim(),
                unitCost = f[7].trim(),
                sellPrice = f[8].trim(),
                baseStockUnit = f[9].trim(),
                unitsPerPack = f[10].trim(),
                parentSku = f[11].trim(),
                aliases = f[12].split("|").map { it.trim() }.filter { it.isNotBlank() }
            )
        }
    }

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
    fun cigaretteStickAndDiverseSingleUnitsConvertCleanly() {
        val rothmansUnit = ShopProduct(
            sku = "CG001", name = "Rothmans Cigarette - Unit",
            saleUnit = "Unit", unitCost = "43", sellPrice = "66.67",
            baseStockUnit = "Stick", unitsPerPack = "1", parentSku = "CG001"
        )
        val stickSale = PackagingConverter.resolve(rothmansUnit, 3.0, "Stick", "Sale", null)
        assertTrue(stickSale is PackagingConversionResult.Converted)
        assertEquals(3.0, (stickSale as PackagingConversionResult.Converted).baseQty, 0.001)

        val glassBottle = ShopProduct(
            sku = "DW070", name = "1960 Glass Bottle",
            saleUnit = "Glass bottle", unitCost = "3500", sellPrice = "4000",
            baseStockUnit = "Glass bottle", unitsPerPack = "1", parentSku = "DW070"
        )
        assertTrue(PackagingConverter.resolve(glassBottle, 1.0, "Bottle", "Sale", null) is PackagingConversionResult.Converted)
        assertTrue(PackagingConverter.resolve(glassBottle, 1.0, "Unit", "Sale", null) is PackagingConversionResult.Converted)

        val dorcoMultipack = ShopProduct(
            sku = "CH004", name = "Dorco Shaving Stick 5 in 1",
            saleUnit = "Multipack", unitCost = "450", sellPrice = "600",
            baseStockUnit = "Stick", unitsPerPack = "5", parentSku = "CH004"
        )
        val packSale = PackagingConverter.resolve(dorcoMultipack, 2.0, "Pack", "Sale", null)
        assertTrue(packSale is PackagingConversionResult.Converted)
        assertEquals(10.0, (packSale as PackagingConversionResult.Converted).baseQty, 0.001)
    }

    @Test
    fun sachetWaterLinkedParentAndPromosWorkForColdAndRoomTemp() {
        val catalog = loadCatalogFromAssets()
        val matcher = ProductMatcher()

        val coldUnit = matcher.findProduct("sell 3 sachet water cold unit", catalog)
        assertEquals("coldUnit sku mismatch (check ProductMatcher.kt)", "DW067", coldUnit?.sku)
        assertEquals("DW067 parentSku mismatch (check products_v18_android_catalog.csv)", "DW065", coldUnit?.effectiveParentSku())
        assertEquals(100.0, PromoEngine.promotionTotal(coldUnit, 3.0)!!, 0.01)
        assertEquals(150.0, PromoEngine.promotionTotal(coldUnit, 4.0)!!, 0.01)

        val roomUnit = matcher.findProduct("sell 4 pure water sachets", catalog)
        assertEquals("roomUnit sku mismatch (check ProductMatcher.kt)", "DW068", roomUnit?.sku)
        assertEquals("DW068 parentSku mismatch (check products_v18_android_catalog.csv)", "DW066", roomUnit?.effectiveParentSku())
        assertEquals(100.0, PromoEngine.promotionTotal(roomUnit, 4.0)!!, 0.01)

        val coldBag = matcher.findProduct("sell 2 sachet water cold", catalog)
        assertEquals("coldBag sku mismatch (check ProductMatcher.kt)", "DW065", coldBag?.sku)
        val bagConv = PackagingConverter.resolve(coldBag!!, 2.0, "", "Sale", null) as PackagingConversionResult.Converted
        assertEquals(40.0, bagConv.baseQty, 0.001)
        assertEquals("DW065", bagConv.stockGroupSku)
    }

    @Test
    fun singleBottleSkuWithCartonMetadataDeductsSingleBottleOnUnitSale() {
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

    @Test
    fun all344CatalogSkusResolveDefaultSaleUnitAndCartonPurchasesSafely() {
        val catalog = loadCatalogFromAssets()
        assertEquals(344, catalog.size)

        for (product in catalog) {
            val defaultSale = PackagingConverter.resolve(product, 1.0, "", "Sale", null)
            assertTrue("${product.sku} default sale blocked: $defaultSale", defaultSale is PackagingConversionResult.Converted)

            val explicitSaleUnit = PackagingConverter.resolve(product, 1.0, product.saleUnit, "Sale", null)
            assertTrue("${product.sku} explicit saleUnit '${product.saleUnit}' blocked", explicitSaleUnit is PackagingConversionResult.Converted)

            val defaultPurchase = PackagingConverter.resolve(product, 1.0, "", "Purchase", null)
            assertTrue("${product.sku} default purchase blocked", defaultPurchase is PackagingConversionResult.Converted)

            // Every single-unit SKU with carton metadata (unitsPerPack > 1) must convert Carton purchases
            if (!PackagingConverter.isBulkSaleUnit(product) && product.packSizeDouble() > 1.0) {
                val cartonPurchase = PackagingConverter.resolve(product, 1.0, "Carton", "Purchase", null)
                assertTrue("${product.sku} carton purchase blocked", cartonPurchase is PackagingConversionResult.Converted)
                val conv = cartonPurchase as PackagingConversionResult.Converted
                assertEquals(product.packSizeDouble(), conv.baseQty, 0.001)
            }
        }
    }
}
