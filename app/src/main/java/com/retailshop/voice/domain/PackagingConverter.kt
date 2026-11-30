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

object PackagingConverter {

    private val bulkUnits = setOf("pack", "bag", "multipack", "carton", "crate", "roll", "dozen")
    private val singleUnits = setOf(
        "unit", "piece", "bottle", "glass bottle", "can", "sachet", "stick",
        "tube", "bar", "voucher", "refill", "loaf", "sweet", "gum", "candy",
        "cube", "blade", "lighter", "battery", "handkerchief", "sponge",
        "pencil", "pen", "marker", "book", "envelope", "tape", "ball", "pair", "ring", "tin"
    )

    fun unitsEqual(a: String, b: String): Boolean {
        val normA = a.trim().lowercase()
        val normB = b.trim().lowercase()
        if (normA == normB) return true
        if ((normA == "unit" && normB == "piece") || (normA == "piece" && normB == "unit")) return true
        if ((normA == "unit" && normB == "bottle") || (normA == "bottle" && normB == "unit")) return true
        return false
    }

    /**
     * Resolves how a transaction line affects base stock on `parentSku` and what unit price/cost applies.
     *
     * Case 1: Product's `saleUnit` is itself a bulk unit (e.g., CG002 Pack -> 20 Sticks on CG001,
     *         DW065 Sachet Water Bag -> 20 Sachets on DW065). Here, the catalog `sellPrice`/`unitCost`
     *         is already for 1 bulk unit, and `baseQty = qty * unitsPerPack`.
     *
     * Case 2: Product's `saleUnit` is a single unit (`Unit`/`Bottle`/etc.), and `unitsPerPack > 1`
     *         represents carton/pack size (e.g., DW041 12/carton, DW048 48/carton, DW056 24/carton, DW072 50/carton).
     *         - If sold/bought in the normal `saleUnit`, `baseQty = qty * 1` and price is the single-unit price.
     *         - If explicitly requested as `Carton` / `Pack` on a Purchase (or Sale with explicit price),
     *           `baseQty = qty * unitsPerPack` and default carton cost = `unitCost * unitsPerPack`.
     */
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
        val baseUnitNorm = product.baseStockUnit.trim().lowercase()
        val spokenNorm = spokenUnit.trim().lowercase()
        val packFactor = product.packSizeDouble()
        val stockGroup = product.effectiveParentSku()

        val catalogUnitAmount = explicitUnitAmount ?: if (commandType == "Purchase") {
            product.costDouble()
        } else {
            product.priceDouble()
        }

        val saleUnitIsBulk = saleUnitNorm in bulkUnits && baseUnitNorm !in bulkUnits && packFactor > 1.0
        val effectiveUnitMatchesSale = spokenNorm.isBlank() || unitsEqual(spokenNorm, saleUnitNorm)

        if (effectiveUnitMatchesSale) {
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

        // Spoken unit differs from catalogue saleUnit (e.g., "carton" spoken for a single-unit bottle SKU).
        if (spokenNorm in setOf("carton", "pack") && saleUnitNorm in singleUnits && packFactor > 1.0) {
            val baseQty = quantity * packFactor
            if (explicitUnitAmount != null && explicitUnitAmount > 0.0) {
                return PackagingConversionResult.Converted(
                    transactionQty = quantity,
                    baseQty = baseQty,
                    stockGroupSku = stockGroup,
                    unitPriceOrCost = explicitUnitAmount,
                    note = "${MoneyFormat.format(quantity)} $spokenUnit ($packFactor/${spokenUnit}) = ${MoneyFormat.format(baseQty)} ${product.baseStockUnit}"
                )
            }
            if (commandType == "Purchase" && product.costDouble() > 0.0) {
                val cartonCost = MoneyFormat.round2(product.costDouble() * packFactor)
                return PackagingConversionResult.Converted(
                    transactionQty = quantity,
                    baseQty = baseQty,
                    stockGroupSku = stockGroup,
                    unitPriceOrCost = cartonCost,
                    note = "${MoneyFormat.format(quantity)} $spokenUnit ($packFactor × ₦${MoneyFormat.format(product.costDouble())}) = ${MoneyFormat.format(baseQty)} ${product.baseStockUnit}"
                )
            }
            return PackagingConversionResult.Blocked(
                "${product.name} was requested as $spokenUnit ($packFactor/${spokenUnit}), enter the actual $spokenUnit price to confirm."
            )
        }

        return PackagingConversionResult.Blocked(
            "${product.name} was requested as $spokenUnit, but catalogue sale unit is ${product.saleUnit}. Packaging conversion must be confirmed."
        )
    }
}
