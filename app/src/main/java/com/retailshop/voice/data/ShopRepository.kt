package com.retailshop.voice.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.withTransaction
import com.retailshop.voice.domain.AccountingEngine
import com.retailshop.voice.domain.ApprovalPolicy
import com.retailshop.voice.domain.CounterpartySnapshot
import com.retailshop.voice.domain.CounterpartyType
import com.retailshop.voice.domain.CsvUtils
import com.retailshop.voice.domain.FeeBand
import com.retailshop.voice.domain.FinancialReportBundle
import com.retailshop.voice.domain.LedgerLineSnapshot
import com.retailshop.voice.domain.LedgerTxSnapshot
import com.retailshop.voice.domain.MoneyFormat
import com.retailshop.voice.domain.PosFeeEngine
import com.retailshop.voice.domain.PosResultStatus
import com.retailshop.voice.domain.ProviderOpening
import com.retailshop.voice.domain.ReconciliationCheckResult
import com.retailshop.voice.domain.SecurityUtils
import com.retailshop.voice.domain.SettlementSnapshot
import com.retailshop.voice.domain.SettlementType
import com.retailshop.voice.domain.SetupSnapshot
import com.retailshop.voice.domain.ShopProduct
import com.retailshop.voice.domain.UserRole
import com.retailshop.voice.domain.WorkflowStatus
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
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
    val counterpartyId: Long? = null,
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

    private val db: AppDatabase
        get() = AppDatabase.getInstance(context)

    suspend fun initializeOfflineStore(): MigrationReport {
        seedDefaultsIfEmpty()
        seedCatalogFromAssetsIfEmpty()

        suspend fun initializeOfflineStore(): MigrationReport {
        seedDefaultsIfEmpty()
        seedCatalogFromAssetsIfEmpty()
        syncSachetWaterParentLinksIfNeeded()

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

    private suspend fun syncSachetWaterParentLinksIfNeeded() {
        val prefs = context.getSharedPreferences("retail_shop_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("catalog_sync_sachet_parent_v1", false)) return
        db.withTransaction {
            db.productDao().getBySku("DW067")?.let {
                if (it.parentSku != "DW065") db.productDao().upsert(it.copy(parentSku = "DW065"))
            }
            db.productDao().getBySku("DW068")?.let {
                if (it.parentSku != "DW066") db.productDao().upsert(it.copy(parentSku = "DW066"))
            }
        }
        prefs.edit().putBoolean("catalog_sync_sachet_parent_v1", true).apply()
    }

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

    // --- FULL DATABASE BACKUP & RESTORE ---

    suspend fun backupDatabase(actor: StaffProfileEntity, out: OutputStream) {
        require(UserRole.valueOf(actor.role).canManageSetupAndReports()) {
            "Only Admin can back up the database."
        }
        logAudit(
            actor,
            "BACKUP_DB",
            "Database",
            "retail_shop_offline.db",
            "Exported full offline database backup"
        )
        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        val dbFile = context.getDatabasePath("retail_shop_offline.db")
        require(dbFile.exists()) { "Database file not found." }
        dbFile.inputStream().use { input -> input.copyTo(out) }
        out.flush()
    }

    suspend fun restoreDatabase(actor: StaffProfileEntity, input: InputStream): Result<Unit> = runCatching {
        require(UserRole.valueOf(actor.role).canManageSetupAndReports()) {
            "Only Admin can restore the database."
        }
        val tempFile = File(context.cacheDir, "restore_candidate.db")
        try {
            FileOutputStream(tempFile).use { out -> input.copyTo(out) }
            require(tempFile.length() >= 1024L) { "Selected file is too small to be a valid database." }

            val header = ByteArray(16)
            tempFile.inputStream().use { it.read(header) }
            require(String(header, Charsets.US_ASCII) == "SQLite format 3\u0000") {
                "Selected file is not a valid SQLite database (.db)."
            }

            SQLiteDatabase.openDatabase(tempFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { sqlite ->
                sqlite.rawQuery("PRAGMA quick_check", null).use { c ->
                    require(c.moveToFirst() && c.getString(0).equals("ok", ignoreCase = true)) {
                        "Database integrity check failed."
                    }
                }
                sqlite.rawQuery(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('staff_profiles','products','ledger_transactions')",
                    null
                ).use { c ->
                    require(c.moveToFirst() && c.getInt(0) == 3) {
                        "Selected database does not belong to Retail Shop Voice."
                    }
                }
            }

            AppDatabase.closeAndClearInstance()
            val dbFile = context.getDatabasePath("retail_shop_offline.db")
            dbFile.parentFile?.mkdirs()
            File(dbFile.absolutePath + "-wal").delete()
            File(dbFile.absolutePath + "-shm").delete()
            tempFile.inputStream().use { src ->
                FileOutputStream(dbFile).use { dst -> src.copyTo(dst) }
            }

            context.getSharedPreferences("retail_shop_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("legacy_csv_migrated_v1", true)
                .apply()

            SessionManager.currentStaff = null
        } finally {
            tempFile.delete()
        }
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
        val existingTiers = db.setupDao().getAllFeeTiers()
        if (existingTiers.isEmpty()) {
            db.setupDao().insertFeeTiers(
                PosFeeEngine.defaultFeeBands().map {
                    PosFeeTierEntity(
                        transactionType = it.transactionType,
                        fromAmount = it.fromAmount,
                        toAmount = it.toAmount,
                        suggestedFee = it.suggestedFee
                    )
                }
            )
        } else if (existingTiers.none { it.transactionType == "Withdrawal" }) {
            val withdrawalBands = PosFeeEngine.defaultFeeBands()
                .filter { it.transactionType == "Withdrawal" || it.transactionType == "Transfer" }
                .map {
                    PosFeeTierEntity(
                        transactionType = it.transactionType,
                        fromAmount = it.fromAmount,
                        toAmount = it.toAmount,
                        suggestedFee = it.suggestedFee
                    )
                }
            db.setupDao().insertFeeTiers(withdrawalBands)
        }

        if (db.providerAccountDao().countAll() == 0) {
            db.providerAccountDao().insertIgnore(
                PosFeeEngine.defaultProviders.map { (name, type) ->
                    ProviderAccountEntity(providerName = name, accountType = type, openingBalance = 0.0)
                }
            )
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
            return false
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

    // --- POS FEE TIERS & PROVIDERS ---

    suspend fun lookupSuggestedPosFee(posType: String, principal: Double): Double? {
        if (posType.isBlank() || principal <= 0.0) return null
        val bands = db.setupDao().getAllFeeTiers().map {
            FeeBand(it.id, it.transactionType, it.fromAmount, it.toAmount, it.suggestedFee)
        }
        return PosFeeEngine.lookupFee(posType, principal, bands)
    }

    suspend fun getAllFeeTiers(): List<PosFeeTierEntity> = db.setupDao().getAllFeeTiers()

    suspend fun saveFeeTier(actor: StaffProfileEntity, tier: PosFeeTierEntity) {
        require(UserRole.valueOf(actor.role).canApproveOrRefund()) { "Supervisor/Admin required." }
        db.setupDao().upsertFeeTier(tier)
        logAudit(
            actor,
            "SAVE_FEE_TIER",
            "PosFeeTier",
            tier.transactionType,
            "${tier.transactionType}: ₦${MoneyFormat.format(tier.fromAmount)}–₦${MoneyFormat.format(tier.toAmount)} => Fee ₦${MoneyFormat.format(tier.suggestedFee)}"
        )
    }

    suspend fun deleteFeeTier(actor: StaffProfileEntity, id: Long) {
        require(UserRole.valueOf(actor.role).canApproveOrRefund()) { "Supervisor/Admin required." }
        db.setupDao().deleteFeeTier(id)
        logAudit(actor, "DELETE_FEE_TIER", "PosFeeTier", id.toString(), "Deleted fee tier #$id")
    }

    suspend fun getProviderAccounts(): List<ProviderAccountEntity> = db.providerAccountDao().getAll()

    suspend fun saveProviderOpeningBalance(actor: StaffProfileEntity, providerName: String, accountType: String, openingBalance: Double) {
        require(UserRole.valueOf(actor.role).canManageSetupAndReports()) { "Admin required." }
        db.withTransaction {
            db.providerAccountDao().upsert(
                ProviderAccountEntity(
                    providerName = providerName.trim(),
                    accountType = accountType,
                    openingBalance = MoneyFormat.round2(openingBalance),
                    isActive = true
                )
            )
            val totalProviderOpening = db.providerAccountDao().getAll().sumOf { it.openingBalance }
            val setup = db.setupDao().getSetup() ?: ShopSetupEntity()
            db.setupDao().upsertSetup(setup.copy(openingBankPos = MoneyFormat.round2(totalProviderOpening)))
            logAudit(
                actor,
                "EDIT_PROVIDER_OPENING",
                "ProviderAccount",
                providerName,
                "Set opening balance for $providerName to ₦${MoneyFormat.format(openingBalance)}"
            )
        }
    }

    // --- COUNTERPARTIES (CUSTOMERS & SUPPLIERS) & SETTLEMENTS ---

    suspend fun getCounterparties(type: CounterpartyType? = null): List<CounterpartyEntity> {
        return if (type == null) db.counterpartyDao().getActive()
        else db.counterpartyDao().getByType(type.name)
    }

    suspend fun saveCounterparty(actor: StaffProfileEntity, entity: CounterpartyEntity): Long {
        val isNew = entity.id == 0L
        val id = if (isNew) {
            db.counterpartyDao().insert(entity)
        } else {
            db.counterpartyDao().update(entity)
            entity.id
        }
        logAudit(
            actor,
            if (isNew) "ADD_PARTY" else "EDIT_PARTY",
            "Counterparty",
            id.toString(),
            "${if (isNew) "Added" else "Updated"} ${entity.type} '${entity.name}' (Opening: ₦${MoneyFormat.format(entity.openingBalance)})"
        )
        return id
    }

    suspend fun recordSettlement(
        actor: StaffProfileEntity,
        settlementType: SettlementType,
        counterparty: CounterpartyEntity,
        amount: Double,
        paymentMethod: String,
        accountProvider: String,
        paymentChannel: String,
        reference: String,
        date: String = LocalDate.now().toString()
    ): Long = db.withTransaction {
        val role = UserRole.valueOf(actor.role)
        if (settlementType == SettlementType.SUPPLIER_PAYMENT) {
            require(role.canRecordPurchaseOrExpense()) { "Supplier payment requires Admin or Supervisor." }
        }
        require(amount > 0.0) { "Amount must be greater than zero." }
        if (paymentMethod == "Bank/POS") {
            require(accountProvider.isNotBlank()) { "Account/provider is required for Bank/POS." }
        }

        val hash = SecurityUtils.buildTransactionFingerprint(
            date = date,
            commandType = settlementType.name,
            paymentMethod = paymentMethod,
            account = accountProvider,
            reference = reference,
            posType = "",
            principal = MoneyFormat.format(amount),
            fee = "0",
            linesSummary = "${counterparty.id}:${counterparty.name}:$amount"
        )
        val fiveMinutesAgo = System.currentTimeMillis() - 5 * 60 * 1000L
        val dup = db.settlementDao().findRecentDuplicate(hash, fiveMinutesAgo)
        if (dup != null) return@withTransaction dup.id

        val id = db.settlementDao().insert(
            SettlementEntity(
                date = date,
                settlementType = settlementType.name,
                counterpartyId = counterparty.id,
                counterpartyName = counterparty.name,
                amount = MoneyFormat.round2(amount),
                paymentMethod = paymentMethod,
                accountProvider = accountProvider,
                paymentChannel = paymentChannel,
                reference = reference,
                status = WorkflowStatus.APPROVED.label,
                idempotencyHash = hash,
                createdByStaffId = actor.id,
                createdByName = actor.name,
                approvedByStaffId = actor.id,
                approvedByName = actor.name
            )
        )
        logAudit(
            actor,
            "RECORD_SETTLEMENT",
            "Settlement",
            id.toString(),
            "${settlementType.label} for ${counterparty.name}: ₦${MoneyFormat.format(amount)} via $paymentMethod ${accountProvider}".trim()
        )
        id
    }

    suspend fun getRecentSettlements(limit: Int = 200): List<SettlementEntity> =
        db.settlementDao().getRecent(limit)

    // --- POS RECONCILIATION (CHECK = 0) ---

    suspend fun getPosTransactions(limit: Int = 200): List<TransactionWithLines> =
        db.transactionDao().getPosTransactions(limit)

    suspend fun updatePosResultStatus(
        actor: StaffProfileEntity,
        txId: Long,
        newPosStatus: PosResultStatus,
        note: String
    ) = db.withTransaction {
        require(UserRole.valueOf(actor.role).canApproveOrRefund()) { "Supervisor/Admin required." }
        val item = db.transactionDao().getByIdWithLines(txId) ?: return@withTransaction
        val tx = item.transaction
        require(tx.commandType == "POS / Transfer") { "Only POS / Transfer transactions support POS status updates." }

        db.transactionDao().updateHeader(
            tx.copy(
                posResultStatus = newPosStatus.label,
                statusNote = note.trim().ifBlank { "POS status -> ${newPosStatus.label}" },
                updatedAt = System.currentTimeMillis()
            )
        )
        logAudit(
            actor,
            "UPDATE_POS_STATUS",
            "Transaction",
            txId.toString(),
            "POS #$txId marked ${newPosStatus.label}: $note"
        )
    }

    suspend fun savePosReconciliation(
        actor: StaffProfileEntity,
        date: String,
        check: ReconciliationCheckResult,
        providerSummary: String,
        notes: String
    ): Long = db.withTransaction {
        require(UserRole.valueOf(actor.role).canApproveOrRefund()) { "Supervisor/Admin required." }
        val id = db.posReconciliationDao().insert(
            PosReconciliationEntity(
                date = date,
                expectedCash = check.expectedCash,
                countedCash = check.countedCash,
                expectedProviderTotal = check.expectedProviderTotal,
                countedProviderTotal = check.countedProviderTotal,
                providerBreakdownSummary = providerSummary,
                checkVariance = check.checkVariance,
                notes = notes.trim(),
                closedByStaffId = actor.id,
                closedByName = actor.name
            )
        )
        logAudit(
            actor,
            "POS_RECONCILIATION",
            "PosReconciliation",
            id.toString(),
            "Reconciled $date | Check=${MoneyFormat.format(check.checkVariance)} | Cash=${MoneyFormat.format(check.countedCash)}/${MoneyFormat.format(check.expectedCash)}"
        )
        id
    }

    suspend fun getRecentReconciliations(limit: Int = 60): List<PosReconciliationEntity> =
        db.posReconciliationDao().getRecent(limit)

    // --- SHOP SETUP & TOTAL VIEW FINANCIAL DASHBOARD ---

    suspend fun getShopSetup(): ShopSetupEntity = db.setupDao().getSetup() ?: ShopSetupEntity()

    suspend fun saveShopSetup(actor: StaffProfileEntity, setup: ShopSetupEntity) {
        require(UserRole.valueOf(actor.role).canManageSetupAndReports()) { "Only Admin can update Shop Setup." }
        db.setupDao().upsertSetup(setup.copy(id = 1))
        logAudit(
            actor,
            "EDIT_SHOP_SETUP",
            "ShopSetup",
            "1",
            "Updated Shop Setup (${setup.businessName}, Start=${setup.bookStartDate}, Cash=₦${MoneyFormat.format(setup.openingCash)})"
        )
    }

    suspend fun buildFinancialReport(
        fromDate: String = "0000-00-00",
        toDate: String = LocalDate.now().toString()
    ): FinancialReportBundle {
        val setup = getShopSetup()
        val products = db.productDao().getAllProducts().map { it.toDomain() }
        val providers = db.providerAccountDao().getAll().map {
            ProviderOpening(it.providerName, it.accountType, it.openingBalance)
        }
        val parties = db.counterpartyDao().getAll().map {
            CounterpartySnapshot(it.id, it.name, it.type, it.phone, it.openingBalance, it.isActive)
        }
        val txs = db.transactionDao().getAllWithLines().map { item ->
            val t = item.transaction
            LedgerTxSnapshot(
                id = t.id,
                date = t.date,
                commandType = t.commandType,
                paymentMethod = t.paymentMethod,
                accountProvider = t.accountProvider,
                counterpartyId = t.counterpartyId,
                counterpartyRef = t.counterpartyRef,
                expenseCategory = t.expenseCategory,
                posType = t.posType,
                principalAmount = t.principalAmount,
                feeCharged = t.feeCharged,
                providerCharge = t.providerCharge,
                posResultStatus = t.posResultStatus,
                discountAmount = t.discountAmount,
                totalAmount = t.totalAmount,
                status = t.status,
                lines = item.lines.map { l ->
                    LedgerLineSnapshot(
                        sku = l.sku,
                        quantity = l.quantity,
                        baseQty = l.baseQty,
                        stockGroupSku = l.stockGroupSku,
                        lineTotal = l.lineTotal,
                        unitCostSnapshot = l.unitCostSnapshot
                    )
                }
            )
        }
        val settlements = db.settlementDao().getAll().map { s ->
            SettlementSnapshot(
                id = s.id,
                date = s.date,
                settlementType = s.settlementType,
                counterpartyId = s.counterpartyId,
                counterpartyName = s.counterpartyName,
                amount = s.amount,
                paymentMethod = s.paymentMethod,
                accountProvider = s.accountProvider,
                status = s.status
            )
        }

        return AccountingEngine.generateFinancialReport(
            setup = SetupSnapshot(
                businessName = setup.businessName,
                bookStartDate = setup.bookStartDate,
                openingCash = setup.openingCash,
                openingReceivables = setup.openingReceivables,
                openingPayables = setup.openingPayables,
                openingOtherAssets = setup.openingOtherAssets,
                openingOtherLiabilities = setup.openingOtherLiabilities
            ),
            products = products,
            providerOpenings = providers,
            counterparties = parties,
            transactions = txs,
            settlements = settlements,
            fromDate = fromDate,
            toDate = toDate
        )
    }

    suspend fun buildFinancialReportCsv(fromDate: String, toDate: String): String {
        val bundle = buildFinancialReport(fromDate, toDate)
        val pnl = bundle.periodPnl
        val bs = bundle.balanceSheet
        val rows = mutableListOf(
            CsvUtils.toCsvRow(listOf("Section", "Line Item", "Amount (₦)"))
        )
        rows.add(CsvUtils.toCsvRow(listOf("P&L ($fromDate..$toDate)", "Gross Sales", MoneyFormat.format(pnl.grossSales))))
        rows.add(CsvUtils.toCsvRow(listOf("P&L", "Sales Discounts", MoneyFormat.format(pnl.salesDiscounts))))
        rows.add(CsvUtils.toCsvRow(listOf("P&L", "Net Sales", MoneyFormat.format(pnl.netSales))))
        rows.add(CsvUtils.toCsvRow(listOf("P&L", "Cost of Goods Sold (COGS)", MoneyFormat.format(pnl.cogs))))
        rows.add(CsvUtils.toCsvRow(listOf("P&L", "Gross Profit", MoneyFormat.format(pnl.grossProfit))))
        rows.add(CsvUtils.toCsvRow(listOf("P&L", "POS Fees Charged", MoneyFormat.format(pnl.posFeeCharged))))
        rows.add(CsvUtils.toCsvRow(listOf("P&L", "POS Provider Charges", MoneyFormat.format(pnl.posProviderCharges))))
        rows.add(CsvUtils.toCsvRow(listOf("P&L", "Net POS Income", MoneyFormat.format(pnl.netPosIncome))))
        pnl.expensesByCategory.forEach { (cat, amt) ->
            rows.add(CsvUtils.toCsvRow(listOf("P&L Expense", cat, MoneyFormat.format(amt))))
        }
        rows.add(CsvUtils.toCsvRow(listOf("P&L", "Total Expenses", MoneyFormat.format(pnl.totalExpenses))))
        rows.add(CsvUtils.toCsvRow(listOf("P&L", "Net Profit", MoneyFormat.format(pnl.netProfit))))

        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet (As of ${bs.asOfDate})", "Cash on Hand", MoneyFormat.format(bs.cashOnHand))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Total Bank & POS Providers", MoneyFormat.format(bs.totalBankAndPos))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Inventory at Cost", MoneyFormat.format(bs.inventoryAtCost))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Accounts Receivable (Debtors)", MoneyFormat.format(bs.accountsReceivable))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Other Assets", MoneyFormat.format(bs.otherAssets))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Total Assets", MoneyFormat.format(bs.totalAssets))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Accounts Payable (Suppliers)", MoneyFormat.format(bs.accountsPayable))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Other Liabilities", MoneyFormat.format(bs.otherLiabilities))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Total Liabilities", MoneyFormat.format(bs.totalLiabilities))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Opening Capital", MoneyFormat.format(bs.openingCapital))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Cumulative Net Profit", MoneyFormat.format(bs.cumulativeNetProfit))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Total Equity", MoneyFormat.format(bs.totalEquity))))
        rows.add(CsvUtils.toCsvRow(listOf("Balance Sheet", "Check (Assets - L - E)", MoneyFormat.format(bs.balanceCheck))))

        bundle.providerBalances.forEach { p ->
            rows.add(CsvUtils.toCsvRow(listOf("Provider Balance", p.providerName, MoneyFormat.format(p.closingBalance))))
        }
        return rows.joinToString("\n") + "\n"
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

        var resolvedPartyId = req.counterpartyId
        val partyRef = req.counterpartyRef.trim()
        if (resolvedPartyId == null && partyRef.isNotBlank() &&
            (req.commandType == "Sale" || req.commandType == "Purchase") &&
            req.paymentMethod == "Credit"
        ) {
            val expectedType = if (req.commandType == "Sale") CounterpartyType.CUSTOMER.name else CounterpartyType.SUPPLIER.name
            val existingParty = db.counterpartyDao().findByNameAndType(partyRef, expectedType)
            resolvedPartyId = existingParty?.id ?: db.counterpartyDao().insert(
                CounterpartyEntity(name = partyRef, type = expectedType)
            )
        }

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
            reference = partyRef,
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
                counterpartyRef = partyRef,
                counterpartyId = resolvedPartyId,
                expenseCategory = req.expenseCategory,
                description = req.description,
                posType = req.posType,
                principalAmount = req.principalAmount,
                feeCharged = req.feeCharged,
                providerCharge = req.providerCharge,
                posResultStatus = if (req.commandType == "POS / Transfer") PosResultStatus.SUCCESSFUL.label else "",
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
            "Fee Charged (₦)", "Provider Charge (₦)", "POS Status", "Expense Category",
            "Account / Provider", "Payment Channel", "Reference", "Created By",
            "Approved By", "Status", "Note", "Raw Text"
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
                            MoneyFormat.format(tx.providerCharge), tx.posResultStatus, tx.expenseCategory,
                            tx.accountProvider, tx.paymentChannel, tx.counterpartyRef, tx.createdByName,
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
                                tx.paymentMethod, "", "", "", "", "", "", tx.accountProvider,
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
