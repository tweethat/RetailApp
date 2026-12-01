package com.retailshop.voice.data

import android.content.Context
import androidx.room.withTransaction
import com.retailshop.voice.domain.CsvUtils
import com.retailshop.voice.domain.MoneyFormat
import com.retailshop.voice.domain.SecurityUtils
import com.retailshop.voice.domain.ShopProduct
import com.retailshop.voice.domain.UserRole
import com.retailshop.voice.domain.WorkflowStatus
import com.retailshop.voice.domain.ApprovalPolicy
import java.io.File
import java.time.LocalDate

data class NewTransactionLineRequest(
    val sku: String,
    val productName: String,
    val quantity: Double,
    val unitLabel: String,
    val baseQty: Double,
    val stockGroupSku: String,
    val unitPriceOrCost: Double,
    val lineTotal: Double,
    val unitCostSnapshot: Double
)

data class NewTransactionRequest(
    val date: String = LocalDate.now().toString(),
    val commandType: String,
    val paymentMethod: String,
    val accountProvider: String = "",
    val paymentChannel: String = "",
    val counterpartyRef: String = "",
    val expenseCategory: String = "",
    val description: String = "",
    val posType: String = "",
    val principalAmount: Double = 0.0,
    val feeCharged: Double = 0.0,
    val providerCharge: Double = 0.0,
    val discountAmount: Double = 0.0,
    val totalAmount: Double = 0.0,
    val rawText: String = "",
    val lines: List<NewTransactionLineRequest> = emptyList()
)

sealed class SaveTxResult {
    data class Saved(val txId: Long, val status: WorkflowStatus) : SaveTxResult()
    data class DuplicateBlocked(val existingTxId: Long) : SaveTxResult()
}

class ShopRepository(private val context: Context) {

    private val db = AppDatabase.getInstance(context)

    suspend fun initializeOfflineStore(): MigrationReport {
        seedDefaultsIfEmpty()
        seedCatalogFromAssetsIfEmpty()

        val prefs = context.getSharedPreferences("retail_shop_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("legacy_csv_migrated_v1", false)) {
            val report = LegacyCsvMigrator(db).migrateIfNeeded(
                voiceQueueCsv = File(context.filesDir, "voice_queue.csv"),
                pendingProductsCsv = File(context.filesDir, "pending_products.csv")
            )
            prefs.edit().putBoolean("legacy_csv_migrated_v1", true).apply()
            return report
        }
        return MigrationReport(0, 0, 0)
    }

    private suspend fun seedDefaultsIfEmpty() = db.withTransaction {
        if (db.staffDao().countActive() == 0) {
            val salt = SecurityUtils.generateSalt()
            db.staffDao().insert(
                StaffProfileEntity(
                    name = "Owner (Admin)",
                    role = UserRole.ADMIN.name,
                    pinHash = SecurityUtils.hashPin("1234", salt),
                    pinSalt = salt,
                    isActive = true
                )
            )
        }
        if (db.setupDao().getSetup() == null) {
            db.setupDao().upsertSetup(ShopSetupEntity())
        }
        if (db.setupDao().countFeeTiers() == 0) {
            val types = listOf("Cash Withdrawal", "Cash Back", "Cash Deposit / Instant Transfer")
            val tiers = types.flatMap { type ->
                listOf(
                    PosFeeTierEntity(transactionType = type, fromAmount = 0.0, toAmount = 5000.0, suggestedFee = 100.0),
                    PosFeeTierEntity(transactionType = type, fromAmount = 5000.01, toAmount = 10000.0, suggestedFee = 200.0),
                    PosFeeTierEntity(transactionType = type, fromAmount = 10000.01, toAmount = 20000.0, suggestedFee = 300.0),
                    PosFeeTierEntity(transactionType = type, fromAmount = 20000.01, toAmount = 50000.0, suggestedFee = 500.0),
                    PosFeeTierEntity(transactionType = type, fromAmount = 50000.01, toAmount = 100000.0, suggestedFee = 1000.0)
                )
            }
            db.setupDao().insertFeeTiers(tiers)
        }
    }

    private suspend fun seedCatalogFromAssetsIfEmpty() {
        if (db.productDao().countAll() > 0) return
        val entities = mutableListOf<ProductEntity>()
        context.assets.open("products_v18_android_catalog.csv").bufferedReader().useLines { lines ->
            lines.drop(1).forEach { line ->
                val fields = CsvUtils.parseCsvLine(line)
                if (fields.size >= 13) {
                    val sku = fields[0].trim()
                    if (sku.isNotBlank()) {
                        entities.add(
                            ProductEntity(
                                sku = sku,
                                name = fields[1].trim(),
                                category = fields[2].trim(),
                                subcategory = fields[3].trim(),
                                brand = fields[4].trim(),
                                size = fields[5].trim(),
                                saleUnit = fields[6].trim(),
                                unitCost = fields[7].trim().replace(",", "").toDoubleOrNull() ?: 0.0,
                                sellPrice = fields[8].trim().replace(",", "").toDoubleOrNull() ?: 0.0,
                                baseStockUnit = fields[9].trim(),
                                unitsPerPack = fields[10].trim().replace(",", "").toDoubleOrNull() ?: 1.0,
                                parentSku = fields[11].trim().ifBlank { sku },
                                aliasesJoined = fields[12].trim(),
                                isActive = true,
                                isPendingApproval = false
                            )
                        )
                    }
                }
            }
        }
        db.productDao().insertIgnore(entities)
    }

    // --- STAFF & AUTH ---

    suspend fun getActiveStaff(): List<StaffProfileEntity> = db.staffDao().getActiveStaff()
    suspend fun getAllStaff(): List<StaffProfileEntity> = db.staffDao().getAllStaff()

    suspend fun authenticateStaff(staffId: Long, pin: String): StaffProfileEntity? {
        val staff = db.staffDao().getById(staffId) ?: return null
        if (!staff.isActive) return null
        return if (SecurityUtils.verifyPin(pin, staff.pinSalt, staff.pinHash)) staff else null
    }

    suspend fun createStaff(actor: StaffProfileEntity, name: String, role: UserRole, pin: String): Long {
        require(UserRole.valueOf(actor.role).canManageStaff()) { "Only Admin can create staff profiles." }
        val salt = SecurityUtils.generateSalt()
        val id = db.staffDao().insert(
            StaffProfileEntity(
                name = name.trim(),
                role = role.name,
                pinHash = SecurityUtils.hashPin(pin, salt),
                pinSalt = salt,
                isActive = true
            )
        )
        logAudit(actor, "ADD_STAFF", "StaffProfile", id.toString(), "Created ${role.displayName} profile '$name'")
        return id
    }

    suspend fun resetStaffPin(actor: StaffProfileEntity, targetId: Long, newPin: String) {
        val actorRole = UserRole.valueOf(actor.role)
        require(actorRole.canManageStaff() || actor.id == targetId) { "Permission denied." }
        val target = db.staffDao().getById(targetId) ?: return
        val salt = SecurityUtils.generateSalt()
        db.staffDao().update(target.copy(pinSalt = salt, pinHash = SecurityUtils.hashPin(newPin, salt)))
        logAudit(actor, "RESET_PIN", "StaffProfile", targetId.toString(), "Updated PIN for '${target.name}'")
    }

    suspend fun setStaffActive(actor: StaffProfileEntity, targetId: Long, active: Boolean): Boolean {
        require(UserRole.valueOf(actor.role).canManageStaff()) { "Only Admin can deactivate/activate staff." }
        val target = db.staffDao().getById(targetId) ?: return false
        if (!active && target.role == UserRole.ADMIN.name && db.staffDao().countActiveAdmins() <= 1) {
            return false // Never allow locking out the last active Admin
        }
        db.staffDao().update(target.copy(isActive = active))
        val action = if (active) "ACTIVATE_STAFF" else "DEACTIVATE_STAFF"
        logAudit(actor, action, "StaffProfile", targetId.toString(), "${if (active) "Activated" else "Deactivated"} '${target.name}'")
        return true
    }

    // --- PRODUCTS & STOCK ---

    suspend fun getActiveCatalog(): List<ShopProduct> = db.productDao().getActiveCatalog().map { it.toDomain() }
    suspend fun getAllProducts(): List<ProductEntity> = db.productDao().getAllProducts()

    suspend fun getStockOnHand(product: ProductEntity): Double {
        val groupSku = product.parentSku.ifBlank { product.sku }
        val allInGroup = db.productDao().getAllProducts().filter {
            it.parentSku.ifBlank { it.sku }.equals(groupSku, ignoreCase = true)
        }
        val openingBase = allInGroup.sumOf { p ->
            val factor = if (p.unitsPerPack > 0) p.unitsPerPack else 1.0
            val isBulk = p.saleUnit.lowercase() in setOf("pack", "bag", "multipack", "carton", "crate") &&
                p.baseStockUnit.lowercase() !in setOf("pack", "bag", "multipack", "carton", "crate")
            if (isBulk) p.openingQty * factor else p.openingQty
        }
        val purchasedBase = db.productDao().sumApprovedBaseQty(groupSku, "Purchase")
        val soldBase = db.productDao().sumApprovedBaseQty(groupSku, "Sale")
        return MoneyFormat.round2(openingBase + purchasedBase - soldBase)
    }

    suspend fun saveProduct(actor: StaffProfileEntity, entity: ProductEntity, isNew: Boolean) {
        require(UserRole.valueOf(actor.role).canManageSkusAndSuppliers()) { "Only Admin/Supervisor can save SKUs." }
        db.productDao().upsert(entity)
        logAudit(
            actor,
            if (isNew) "ADD_SKU" else "EDIT_SKU",
            "Product",
            entity.sku,
            "${if (isNew) "Added" else "Updated"} ${entity.name} (${entity.sku}) | Cost=₦${entity.unitCost}, Sell=₦${entity.sellPrice}"
        )
    }

    // --- TRANSACTIONS & WORKFLOW ---

    suspend fun saveTransaction(
        actor: StaffProfileEntity,
        req: NewTransactionRequest,
        expectedNormalTotal: Double = req.totalAmount + req.discountAmount,
        overrideApprover: StaffProfileEntity? = null,
        forceDuplicate: Boolean = false
    ): SaveTxResult = db.withTransaction {
        val actorRole = UserRole.valueOf(actor.role)
        val decision = ApprovalPolicy.evaluate(
            actorRole = actorRole,
            commandType = req.commandType,
            posType = req.posType,
            paymentChannel = req.paymentChannel,
            expectedNormalTotal = expectedNormalTotal,
            discountAmount = req.discountAmount
        )
        require(decision.allowedForActor) { decision.reason }

        val linesSummary = if (req.lines.isNotEmpty()) {
            req.lines.joinToString(";") { "${it.sku}:${it.quantity}:${it.unitPriceOrCost}:${it.lineTotal}" }
        } else {
            "${req.description}:${req.totalAmount}"
        }

        val hash = SecurityUtils.buildTransactionFingerprint(
            date = req.date,
            commandType = req.commandType,
            paymentMethod = req.paymentMethod,
            account = req.accountProvider,
            reference = req.counterpartyRef,
            posType = req.posType,
            principal = MoneyFormat.format(req.principalAmount),
            fee = MoneyFormat.format(req.feeCharged),
            linesSummary = linesSummary
        )

        if (!forceDuplicate) {
            val fiveMinutesAgo = System.currentTimeMillis() - 5 * 60 * 1000L
            val existing = db.transactionDao().findRecentDuplicate(hash, fiveMinutesAgo)
            if (existing != null) {
                return@withTransaction SaveTxResult.DuplicateBlocked(existing.id)
            }
        }

        val hasValidOverride = overrideApprover != null &&
            UserRole.valueOf(overrideApprover.role).canApproveOrRefund()

        val initialStatus = if (decision.requiresSupervisorApproval && !hasValidOverride) {
            WorkflowStatus.PENDING
        } else {
            WorkflowStatus.APPROVED
        }

        val effectiveApprover = when {
            initialStatus != WorkflowStatus.APPROVED -> null
            hasValidOverride -> overrideApprover
            else -> actor
        }

        val txId = db.transactionDao().insertHeader(
            LedgerTransactionEntity(
                date = req.date,
                commandType = req.commandType,
                paymentMethod = req.paymentMethod,
                accountProvider = req.accountProvider,
                paymentChannel = req.paymentChannel,
                counterpartyRef = req.counterpartyRef,
                expenseCategory = req.expenseCategory,
                description = req.description,
                posType = req.posType,
                principalAmount = req.principalAmount,
                feeCharged = req.feeCharged,
                providerCharge = req.providerCharge,
                posResultStatus = if (req.commandType == "POS / Transfer") "Successful" else "",
                discountAmount = req.discountAmount,
                totalAmount = req.totalAmount,
                rawText = req.rawText,
                status = initialStatus.label,
                statusNote = if (initialStatus == WorkflowStatus.PENDING) decision.reason else "",
                idempotencyHash = hash,
                createdByStaffId = actor.id,
                createdByName = actor.name,
                approvedByStaffId = effectiveApprover?.id,
                approvedByName = effectiveApprover?.name.orEmpty()
            )
        )

        if (req.lines.isNotEmpty()) {
            db.transactionDao().insertLines(
                req.lines.map { line ->
                    LedgerLineEntity(
                        transactionId = txId,
                        sku = line.sku,
                        productName = line.productName,
                        quantity = line.quantity,
                        unitLabel = line.unitLabel,
                        baseQty = line.baseQty,
                        stockGroupSku = line.stockGroupSku,
                        unitPriceOrCost = line.unitPriceOrCost,
                        lineTotal = line.lineTotal,
                        unitCostSnapshot = line.unitCostSnapshot
                    )
                }
            )
        }

        logAudit(
            actor,
            "CREATE_TX",
            "Transaction",
            txId.toString(),
            buildString {
                append("Created ${req.commandType} #${txId} (${initialStatus.label}) ₦${MoneyFormat.format(req.totalAmount)}")
                if (hasValidOverride && decision.requiresSupervisorApproval) {
                    append(" [Instant PIN override by ${overrideApprover?.name}]")
                } else if (decision.requiresSupervisorApproval) {
                    append(" [${decision.reason}]")
                }
            }
        )

        SaveTxResult.Saved(txId, initialStatus)
    }

    suspend fun approveTransaction(actor: StaffProfileEntity, txId: Long) = db.withTransaction {
        require(UserRole.valueOf(actor.role).canApproveOrRefund()) { "Permission denied." }
        val item = db.transactionDao().getByIdWithLines(txId) ?: return@withTransaction
        if (item.transaction.status == WorkflowStatus.APPROVED.label) return@withTransaction

        db.transactionDao().updateHeader(
            item.transaction.copy(
                status = WorkflowStatus.APPROVED.label,
                approvedByStaffId = actor.id,
                approvedByName = actor.name,
                updatedAt = System.currentTimeMillis()
            )
        )
        logAudit(actor, "APPROVE_TX", "Transaction", txId.toString(), "Approved #${txId}")
    }

    suspend fun declineTransaction(actor: StaffProfileEntity, txId: Long, reason: String) = db.withTransaction {
        require(UserRole.valueOf(actor.role).canApproveOrRefund()) { "Permission denied." }
        val item = db.transactionDao().getByIdWithLines(txId) ?: return@withTransaction
        db.transactionDao().updateHeader(
            item.transaction.copy(
                status = WorkflowStatus.DECLINED.label,
                statusNote = reason.trim(),
                approvedByStaffId = actor.id,
                approvedByName = actor.name,
                updatedAt = System.currentTimeMillis()
            )
        )
        logAudit(actor, "DECLINE_TX", "Transaction", txId.toString(), "Declined #${txId}: $reason")
    }

    suspend fun refundTransaction(actor: StaffProfileEntity, txId: Long, reason: String) = db.withTransaction {
        require(UserRole.valueOf(actor.role).canApproveOrRefund()) { "Permission denied." }
        val item = db.transactionDao().getByIdWithLines(txId) ?: return@withTransaction
        if (item.transaction.status != WorkflowStatus.APPROVED.label) return@withTransaction

        db.transactionDao().updateHeader(
            item.transaction.copy(
                status = WorkflowStatus.REFUNDED.label,
                statusNote = reason.trim(),
                approvedByStaffId = actor.id,
                approvedByName = actor.name,
                updatedAt = System.currentTimeMillis()
            )
        )
        logAudit(actor, "REFUND_TX", "Transaction", txId.toString(), "Refunded #${txId}: $reason")
    }

    suspend fun getRecentTransactions(limit: Int = 200): List<TransactionWithLines> =
        db.transactionDao().getRecentWithLines(limit)

    suspend fun getTransactionsByStatus(status: WorkflowStatus): List<TransactionWithLines> =
        db.transactionDao().getByStatusWithLines(status.label)

    suspend fun countPendingTransactions(): Int = db.transactionDao().countPending()
    suspend fun getRecentAuditLogs(limit: Int = 150): List<AuditLogEntity> = db.auditDao().getRecent(limit)

    suspend fun buildWindowsVoiceInboxCsv(): String {
        val header = listOf(
            "Date", "Command Type", "Product ID / SKU", "Product / Description",
            "Quantity", "Unit Price / Cost (₦)", "Payment Method", "POS Transaction Type",
            "Principal Amount (₦)", "Fee Charged (₦)", "Provider Charge (₦)",
            "Reference / Supplier / Customer", "Raw Voice Text", "Status"
        )
        val rows = mutableListOf(CsvUtils.toCsvRow(header))
        val items = db.transactionDao().getRecentWithLines(5000).reversed()
        for (item in items) {
            val tx = item.transaction
            if (item.lines.isEmpty()) {
                rows.add(
                    CsvUtils.toCsvRow(
                        listOf(
                            tx.date, tx.commandType, "", tx.description, "",
                            if (tx.commandType == "Expense") MoneyFormat.format(tx.totalAmount) else "",
                            tx.paymentMethod, tx.posType,
                            if (tx.principalAmount > 0) MoneyFormat.format(tx.principalAmount) else "",
                            if (tx.feeCharged > 0) MoneyFormat.format(tx.feeCharged) else "",
                            if (tx.providerCharge > 0) MoneyFormat.format(tx.providerCharge) else "",
                            tx.counterpartyRef, tx.rawText, tx.status
                        )
                    )
                )
            } else {
                for (line in item.lines) {
                    rows.add(
                        CsvUtils.toCsvRow(
                            listOf(
                                tx.date, tx.commandType, line.sku, line.productName,
                                MoneyFormat.format(line.quantity),
                                MoneyFormat.format(line.unitPriceOrCost),
                                tx.paymentMethod, "", "", "", "",
                                tx.counterpartyRef, tx.rawText, tx.status
                            )
                        )
                    )
                }
            }
        }
        return rows.joinToString("\n") + "\n"
    }

    suspend fun buildFullLedgerCsv(): String {
        val header = listOf(
            "Tx ID", "Date", "Command Type", "SKU", "Product / Description",
            "Qty", "Unit", "Base Qty", "Stock Group", "Unit Price/Cost (₦)",
            "Total Amount (₦)", "Payment Method", "POS Type", "Principal (₦)",
            "Fee Charged (₦)", "Provider Charge (₦)", "Account / Provider",
            "Payment Channel", "Reference", "Created By", "Approved By", "Status", "Note", "Raw Text"
        )
        val rows = mutableListOf(CsvUtils.toCsvRow(header))
        val items = db.transactionDao().getRecentWithLines(5000).reversed()
        for (item in items) {
            val tx = item.transaction
            if (item.lines.isEmpty()) {
                rows.add(
                    CsvUtils.toCsvRow(
                        listOf(
                            tx.id.toString(), tx.date, tx.commandType, "", tx.description,
                            "", "", "", "", "", MoneyFormat.format(tx.totalAmount),
                            tx.paymentMethod, tx.posType,
                            MoneyFormat.format(tx.principalAmount), MoneyFormat.format(tx.feeCharged),
                            MoneyFormat.format(tx.providerCharge), tx.accountProvider,
                            tx.paymentChannel, tx.counterpartyRef, tx.createdByName,
                            tx.approvedByName, tx.status, tx.statusNote, tx.rawText
                        )
                    )
                )
            } else {
                for (line in item.lines) {
                    rows.add(
                        CsvUtils.toCsvRow(
                            listOf(
                                tx.id.toString(), tx.date, tx.commandType, line.sku, line.productName,
                                MoneyFormat.format(line.quantity), line.unitLabel,
                                MoneyFormat.format(line.baseQty), line.stockGroupSku,
                                MoneyFormat.format(line.unitPriceOrCost), MoneyFormat.format(line.lineTotal),
                                tx.paymentMethod, "", "", "", "", tx.accountProvider,
                                tx.paymentChannel, tx.counterpartyRef, tx.createdByName,
                                tx.approvedByName, tx.status, tx.statusNote, tx.rawText
                            )
                        )
                    )
                }
            }
        }
        return rows.joinToString("\n") + "\n"
    }

    private suspend fun logAudit(
        actor: StaffProfileEntity,
        action: String,
        targetType: String,
        targetId: String,
        summary: String
    ) {
        db.auditDao().insert(
            AuditLogEntity(
                actorStaffId = actor.id,
                actorName = actor.name,
                actorRole = actor.role,
                action = action,
                targetType = targetType,
                targetId = targetId,
                summary = summary
            )
        )
    }
}
