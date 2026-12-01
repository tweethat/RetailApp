package com.retailshop.voice.data

import com.retailshop.voice.domain.CsvUtils
import com.retailshop.voice.domain.MoneyFormat
import com.retailshop.voice.domain.PackagingConverter
import com.retailshop.voice.domain.SecurityUtils
import com.retailshop.voice.domain.ShopProduct
import com.retailshop.voice.domain.WorkflowStatus
import com.retailshop.voice.domain.PackagingConversionResult
import java.io.File
import java.time.LocalDate

data class MigrationReport(
    val importedTransactions: Int,
    val skippedDuplicates: Int,
    val importedPendingProducts: Int
)

class LegacyCsvMigrator(
    private val db: AppDatabase
) {
    suspend fun migrateIfNeeded(
        voiceQueueCsv: File,
        pendingProductsCsv: File
    ): MigrationReport {
        var importedTx = 0
        var skippedTx = 0
        var importedPending = 0

        val catalogBySku = db.productDao().getAllProducts()
            .associateBy { it.sku.uppercase() }

        if (voiceQueueCsv.exists()) {
            val lines = voiceQueueCsv.readLines().drop(1).filter { it.isNotBlank() }
            for ((index, rawLine) in lines.withIndex()) {
                val cols = CsvUtils.parseCsvLine(rawLine)
                if (cols.size < 14) continue

                // Supports v4.8.x 17-column voice_queue.csv layout (and 16-col older layout without Total Amount).
                val hasTotalAmountCol = cols.size >= 17
                val date = cols[0].trim().ifBlank { LocalDate.now().toString() }
                val commandType = cols[1].trim()
                val sku = cols[2].trim()
                val description = cols[3].trim()
                val qtyStr = cols[4].trim()
                val unitAmtStr = cols[5].trim()
                val totalAmtStr = if (hasTotalAmountCol) cols[6].trim() else ""
                val offset = if (hasTotalAmountCol) 1 else 0
                val paymentMethod = cols[6 + offset].trim().ifBlank { "Cash" }
                val posType = cols[7 + offset].trim()
                val principal = cols[8 + offset].trim().replace(",", "").toDoubleOrNull() ?: 0.0
                val fee = cols[9 + offset].trim().replace(",", "").toDoubleOrNull() ?: 0.0
                val providerCharge = cols[10 + offset].trim().replace(",", "").toDoubleOrNull() ?: 0.0
                val account = cols[11 + offset].trim()
                val channel = cols[12 + offset].trim()
                val reference = cols[13 + offset].trim()
                val rawVoice = cols.getOrNull(14 + offset)?.trim().orEmpty()
                val status = WorkflowStatus.fromString(cols.getOrNull(15 + offset)).label

                val qty = qtyStr.replace(",", "").toDoubleOrNull() ?: 0.0
                val unitAmt = unitAmtStr.replace(",", "").toDoubleOrNull() ?: 0.0
                val totalAmt = totalAmtStr.replace(",", "").toDoubleOrNull()
                    ?: if (commandType == "Expense") unitAmt else MoneyFormat.round2(qty * unitAmt)

                // Include legacy line index in hash so two genuinely distinct legacy rows on the same day aren't dropped,
                // while re-running the migrator remains 100% idempotent.
                val legacyHash = SecurityUtils.buildTransactionFingerprint(
                    date = "$date#legacy-$index",
                    commandType = commandType,
                    paymentMethod = paymentMethod,
                    account = account,
                    reference = reference,
                    posType = posType,
                    principal = principal.toString(),
                    fee = fee.toString(),
                    linesSummary = "$sku:$qty:$unitAmt:$totalAmt"
                )

                if (db.transactionDao().findByHash(legacyHash) != null) {
                    skippedTx++
                    continue
                }

                val txId = db.transactionDao().insertHeader(
                    LedgerTransactionEntity(
                        date = date,
                        commandType = commandType,
                        paymentMethod = paymentMethod,
                        accountProvider = account,
                        paymentChannel = channel,
                        counterpartyRef = reference,
                        description = description,
                        posType = posType,
                        principalAmount = principal,
                        feeCharged = fee,
                        providerCharge = providerCharge,
                        posResultStatus = if (commandType == "POS / Transfer") "Successful" else "",
                        totalAmount = totalAmt,
                        rawText = rawVoice,
                        status = status,
                        statusNote = "Imported from legacy voice_queue.csv",
                        idempotencyHash = legacyHash,
                        createdByName = "Legacy Import",
                        approvedByName = if (status == "Approved") "Legacy Import" else ""
                    )
                )

                if ((commandType == "Sale" || commandType == "Purchase") && sku.isNotBlank()) {
                    val product = catalogBySku[sku.uppercase()]?.toDomain()
                        ?: ShopProduct(sku = sku, name = description, saleUnit = "Unit", baseStockUnit = "Unit")
                    val conv = PackagingConverter.resolve(product, if (qty > 0) qty else 1.0, "", commandType, unitAmt)
                    val baseQty = when (conv) {
                        is PackagingConversionResult.Converted -> conv.baseQty
                        is PackagingConversionResult.Blocked -> qty
                    }
                    val stockGroup = product.effectiveParentSku()

                    db.transactionDao().insertLines(
                        listOf(
                            LedgerLineEntity(
                                transactionId = txId,
                                sku = sku,
                                productName = description.ifBlank { product.name },
                                quantity = qty,
                                unitLabel = product.saleUnit.ifBlank { "Unit" },
                                baseQty = baseQty,
                                stockGroupSku = stockGroup,
                                unitPriceOrCost = unitAmt,
                                lineTotal = totalAmt,
                                unitCostSnapshot = product.costDouble()
                            )
                        )
                    )
                }
                importedTx++
            }
        }

        if (pendingProductsCsv.exists()) {
            val lines = pendingProductsCsv.readLines().drop(1).filter { it.isNotBlank() }
            for (line in lines) {
                val cols = CsvUtils.parseCsvLine(line)
                if (cols.size < 12) continue
                val tempId = cols[0].trim()
                if (tempId.isBlank() || db.productDao().getBySku(tempId) != null) continue
                db.productDao().upsert(
                    ProductEntity(
                        sku = tempId,
                        name = cols[1].trim(),
                        category = cols[2].trim(),
                        subcategory = cols[3].trim(),
                        brand = cols[4].trim(),
                        size = cols[5].trim(),
                        saleUnit = cols[6].trim().ifBlank { "Unit" },
                        unitCost = cols[7].trim().replace(",", "").toDoubleOrNull() ?: 0.0,
                        sellPrice = cols[8].trim().replace(",", "").toDoubleOrNull() ?: 0.0,
                        baseStockUnit = cols[9].trim().ifBlank { "Unit" },
                        unitsPerPack = cols[10].trim().replace(",", "").toDoubleOrNull() ?: 1.0,
                        parentSku = tempId,
                        aliasesJoined = cols[11].trim(),
                        isActive = true,
                        isPendingApproval = true
                    )
                )
                importedPending++
            }
        }

        if (importedTx > 0 || importedPending > 0) {
            db.auditDao().insert(
                AuditLogEntity(
                    actorStaffId = 0L,
                    actorName = "System",
                    actorRole = "SYSTEM",
                    action = "MIGRATE_CSV",
                    targetType = "Database",
                    targetId = "legacy_csv",
                    summary = "Migrated $importedTx legacy transactions ($skippedTx skipped) and $importedPending pending products."
                )
            )
        }

        return MigrationReport(importedTx, skippedTx, importedPending)
    }
}
