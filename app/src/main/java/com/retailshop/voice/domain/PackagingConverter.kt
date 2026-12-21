package com.retailshop.voice.domain

sealed class PackagingConversionResult {
    data class Converted(
        val transactionQty: Double,
        val baseQty: Double,
        val stockGroupSku: String,
        val unitPriceOrCost: Double,
        val note: String
    ) : PackagingConversionResult()

    data class Blocked(val reason: String) : PackagingConversionResult()
}

data class PackagingAuditSummary(
    val hasPackOrLinkConversion: Boolean,
    val summaryText: String
)

object PackagingConverter {

    private val bulkUnits = setOf("pack", "bag", "multipack", "carton", "crate", "roll", "dozen")
    private val singleUnits = setOf(
        "unit", "piece", "bottle", "glass bottle", "can", "sachet", "stick",
        "tube", "bar", "voucher", "refill", "loaf", "sweet", "gum", "candy",
        "cube", "blade", "lighter", "battery", "handkerchief", "sponge",
        "pencil", "pen", "marker", "book", "envelope", "tape", "ball", "pair", "ring", "tin",
        "toothbrush"
    )

    fun isBulkSaleUnit(product: ShopProduct): Boolean {
        val saleUnitNorm = product.saleUnit.trim().lowercase()
        val baseUnitNorm = product.baseStockUnit.trim().lowercase()
        val packFactor = product.packSizeDouble()
        return saleUnitNorm in bulkUnits && baseUnitNorm !in bulkUnits && packFactor > 1.0
    }

    fun matchesSaleUnit(spokenUnit: String, product: ShopProduct): Boolean {
        val spokenNorm = spokenUnit.trim().lowercase()
        if (spokenNorm.isBlank()) return true

        val saleUnitNorm = product.saleUnit.trim().lowercase()
        val baseUnitNorm = product.baseStockUnit.trim().lowercase()

        if (spokenNorm == saleUnitNorm) return true
        if (saleUnitNorm == "multipack" && spokenNorm == "pack") return true

        if (saleUnitNorm in singleUnits) {
            if (spokenNorm in setOf("unit", "piece")) return true
            if (spokenNorm == baseUnitNorm) return true
            if (spokenNorm == "bottle" && (saleUnitNorm == "glass bottle" || baseUnitNorm == "glass bottle")) return true
        }
        return false
    }

    fun unitsEqual(a: String, b: String): Boolean {
        val normA = a.trim().lowercase()
        val normB = b.trim().lowercase()
        if (normA == normB) return true
        if (setOf(normA, normB) == setOf("unit", "piece")) return true
        if (setOf(normA, normB) == setOf("unit", "bottle")) return true
        if (setOf(normA, normB) == setOf("bottle", "glass bottle")) return true
        if (setOf(normA, normB) == setOf("multipack", "pack")) return true
        return false
    }

    fun describeConversion(product: ShopProduct): PackagingAuditSummary {
        val factor = product.packSizeDouble()
        val group = product.effectiveParentSku()
        val baseUnit = product.baseStockUnit.ifBlank { product.saleUnit }
        val saleUnit = product.saleUnit.ifBlank { "Unit" }
        val promo = PromoEngine.promotionRuleLabel(product.sku)
        val promoSuffix = if (promo.isNotBlank()) " | $promo" else ""

        return when {
            isBulkSaleUnit(product) -> PackagingAuditSummary(
                hasPackOrLinkConversion = true,
                summaryText = "1 $saleUnit → ${MoneyFormat.format(factor)} $baseUnit (Group: $group)$promoSuffix"
            )
            factor > 1.0 -> PackagingAuditSummary(
                hasPackOrLinkConversion = true,
                summaryText = "1 $saleUnit → 1 $baseUnit | Carton/Pack = ${MoneyFormat.format(factor)} $baseUnit$promoSuffix"
            )
            !group.equals(product.sku, ignoreCase = true) -> PackagingAuditSummary(
                hasPackOrLinkConversion = true,
                summaryText = "1 $saleUnit → 1 $baseUnit (Linked to $group)$promoSuffix"
            )
            else -> PackagingAuditSummary(
                hasPackOrLinkConversion = false,
                summaryText = "1 $saleUnit → 1 $baseUnit (No carton/pack size set)$promoSuffix"
            )
        }
    }

    fun resolve(
        product: ShopProduct,
        quantity: Double,
        spokenUnit: String,
        commandType: String,
        explicitUnitAmount: Double?
    ): PackagingConversionResult {
        if (quantity <= 0.0) {
            return PackagingConversionResult.Blocked("Quantity must be greater than zero.")
        }

        val saleUnitNorm = product.saleUnit.trim().lowercase()
        val spokenNorm = spokenUnit.trim().lowercase()
        val packFactor = product.packSizeDouble()
        val stockGroup = product.effectiveParentSku()

        val catalogUnitAmount = explicitUnitAmount ?: if (commandType == "Purchase") {
            product.costDouble()
        } else {
            product.priceDouble()
        }

        val saleUnitIsBulk = isBulkSaleUnit(product)

        if (matchesSaleUnit(spokenUnit, product)) {
            if (catalogUnitAmount <= 0.0) {
                return PackagingConversionResult.Blocked("${product.name} has no usable unit price/cost.")
            }
            val baseQty = if (saleUnitIsBulk) quantity * packFactor else quantity
            return PackagingConversionResult.Converted(
                transactionQty = quantity,
                baseQty = baseQty,
                stockGroupSku = stockGroup,
                unitPriceOrCost = catalogUnitAmount,
                note = if (saleUnitIsBulk) {
                    "${MoneyFormat.format(quantity)} ${product.saleUnit} = ${MoneyFormat.format(baseQty)} ${product.baseStockUnit}"
                } else {
                    "${MoneyFormat.format(quantity)} ${product.saleUnit}"
                }
            )
        }

        // Container / Carton / Pack purchase or priced sale for SKUs with unitsPerPack > 1
        if (spokenNorm in setOf("carton", "pack", "crate", "bag") &&
            !saleUnitIsBulk &&
            packFactor > 1.0 &&
            spokenNorm != saleUnitNorm
        ) {
            val baseQty = quantity * packFactor
            if (explicitUnitAmount != null && explicitUnitAmount > 0.0) {
                return PackagingConversionResult.Converted(
                    transactionQty = quantity,
                    baseQty = baseQty,
                    stockGroupSku = stockGroup,
                    unitPriceOrCost = explicitUnitAmount,
                    note = "${MoneyFormat.format(quantity)} $spokenUnit (${MoneyFormat.format(packFactor)}/$spokenUnit) = ${MoneyFormat.format(baseQty)} ${product.baseStockUnit}"
                )
            }
            if (commandType == "Purchase" && product.costDouble() > 0.0) {
                val cartonCost = MoneyFormat.round2(product.costDouble() * packFactor)
                return PackagingConversionResult.Converted(
                    transactionQty = quantity,
                    baseQty = baseQty,
                    stockGroupSku = stockGroup,
                    unitPriceOrCost = cartonCost,
                    note = "${MoneyFormat.format(quantity)} $spokenUnit (${MoneyFormat.format(packFactor)} × ₦${MoneyFormat.format(product.costDouble())}) = ${MoneyFormat.format(baseQty)} ${product.baseStockUnit}"
                )
            }
            return PackagingConversionResult.Blocked(
                "${product.name} was requested as $spokenUnit (${MoneyFormat.format(packFactor)}/$spokenUnit), enter the actual $spokenUnit price to confirm."
            )
        }

        return PackagingConversionResult.Blocked(
            "${product.name} was requested as $spokenUnit, but catalogue sale unit is ${product.saleUnit}. Packaging conversion must be confirmed."
        )
    }
}
