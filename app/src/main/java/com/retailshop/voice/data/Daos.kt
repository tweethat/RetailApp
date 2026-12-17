package com.retailshop.voice.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Update

data class TransactionWithLines(
    @Embedded val transaction: LedgerTransactionEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "transactionId"
    )
    val lines: List<LedgerLineEntity>
)

@Dao
interface StaffDao {
    @Query("SELECT * FROM staff_profiles WHERE isActive = 1 ORDER BY id ASC")
    suspend fun getActiveStaff(): List<StaffProfileEntity>

    @Query("SELECT * FROM staff_profiles ORDER BY isActive DESC, id ASC")
    suspend fun getAllStaff(): List<StaffProfileEntity>

    @Query("SELECT * FROM staff_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): StaffProfileEntity?

    @Query("SELECT COUNT(*) FROM staff_profiles WHERE isActive = 1")
    suspend fun countActive(): Int

    @Query("SELECT COUNT(*) FROM staff_profiles WHERE isActive = 1 AND role = 'ADMIN'")
    suspend fun countActiveAdmins(): Int

    @Insert
    suspend fun insert(staff: StaffProfileEntity): Long

    @Update
    suspend fun update(staff: StaffProfileEntity)
}

@Dao
interface SetupDao {
    @Query("SELECT * FROM shop_setup WHERE id = 1 LIMIT 1")
    suspend fun getSetup(): ShopSetupEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSetup(setup: ShopSetupEntity)

    @Query("SELECT COUNT(*) FROM pos_fee_tiers")
    suspend fun countFeeTiers(): Int

    @Query("SELECT * FROM pos_fee_tiers ORDER BY transactionType ASC, fromAmount ASC")
    suspend fun getAllFeeTiers(): List<PosFeeTierEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFeeTier(tier: PosFeeTierEntity): Long

    @Insert
    suspend fun insertFeeTiers(tiers: List<PosFeeTierEntity>)

    @Query("DELETE FROM pos_fee_tiers WHERE id = :id")
    suspend fun deleteFeeTier(id: Long)

    @Query("SELECT suggestedFee FROM pos_fee_tiers WHERE transactionType = :posType AND :principal >= fromAmount AND :principal <= toAmount LIMIT 1")
    suspend fun findSuggestedFee(posType: String, principal: Double): Double?
}

@Dao
interface ProductDao {
    @Query("SELECT * FROM products WHERE isActive = 1 AND isPendingApproval = 0 ORDER BY sku ASC")
    suspend fun getActiveCatalog(): List<ProductEntity>

    @Query("SELECT * FROM products ORDER BY sku ASC")
    suspend fun getAllProducts(): List<ProductEntity>

    @Query("SELECT * FROM products WHERE sku = :sku LIMIT 1")
    suspend fun getBySku(sku: String): ProductEntity?

    @Query("SELECT COUNT(*) FROM products")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(products: List<ProductEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(product: ProductEntity)

    @Query(
        """
        SELECT COALESCE(SUM(l.baseQty), 0.0)
        FROM ledger_lines l
        INNER JOIN ledger_transactions t ON t.id = l.transactionId
        WHERE l.stockGroupSku = :stockGroupSku
          AND t.commandType = :commandType
          AND t.status = 'Approved'
        """
    )
    suspend fun sumApprovedBaseQty(stockGroupSku: String, commandType: String): Double
}

@Dao
interface TransactionDao {
    @androidx.room.Transaction
    @Query("SELECT * FROM ledger_transactions ORDER BY id DESC LIMIT :limit")
    suspend fun getRecentWithLines(limit: Int = 200): List<TransactionWithLines>

    @androidx.room.Transaction
    @Query("SELECT * FROM ledger_transactions ORDER BY id ASC")
    suspend fun getAllWithLines(): List<TransactionWithLines>

    @androidx.room.Transaction
    @Query("SELECT * FROM ledger_transactions WHERE status = :status ORDER BY id DESC")
    suspend fun getByStatusWithLines(status: String): List<TransactionWithLines>

    @androidx.room.Transaction
    @Query("SELECT * FROM ledger_transactions WHERE commandType = 'POS / Transfer' ORDER BY id DESC LIMIT :limit")
    suspend fun getPosTransactions(limit: Int = 200): List<TransactionWithLines>

    @androidx.room.Transaction
    @Query("SELECT * FROM ledger_transactions WHERE id = :id LIMIT 1")
    suspend fun getByIdWithLines(id: Long): TransactionWithLines?

    @Query("SELECT COUNT(*) FROM ledger_transactions WHERE status = 'Pending'")
    suspend fun countPending(): Int

    @Query("SELECT * FROM ledger_transactions WHERE idempotencyHash = :hash AND createdAt >= :sinceMillis LIMIT 1")
    suspend fun findRecentDuplicate(hash: String, sinceMillis: Long): LedgerTransactionEntity?

    @Query("SELECT * FROM ledger_transactions WHERE idempotencyHash = :hash LIMIT 1")
    suspend fun findByHash(hash: String): LedgerTransactionEntity?

    @Insert
    suspend fun insertHeader(tx: LedgerTransactionEntity): Long

    @Insert
    suspend fun insertLines(lines: List<LedgerLineEntity>)

    @Update
    suspend fun updateHeader(tx: LedgerTransactionEntity)
}

@Dao
interface AuditDao {
    @Insert
    suspend fun insert(log: AuditLogEntity)

    @Query("SELECT * FROM audit_logs ORDER BY id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 150): List<AuditLogEntity>
}

@Dao
interface CounterpartyDao {
    @Query("SELECT * FROM counterparties WHERE isActive = 1 ORDER BY name ASC")
    suspend fun getActive(): List<CounterpartyEntity>

    @Query("SELECT * FROM counterparties ORDER BY type ASC, name ASC")
    suspend fun getAll(): List<CounterpartyEntity>

    @Query("SELECT * FROM counterparties WHERE type = :type AND isActive = 1 ORDER BY name ASC")
    suspend fun getByType(type: String): List<CounterpartyEntity>

    @Query("SELECT * FROM counterparties WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): CounterpartyEntity?

    @Query("SELECT * FROM counterparties WHERE type = :type AND LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun findByNameAndType(name: String, type: String): CounterpartyEntity?

    @Insert
    suspend fun insert(counterparty: CounterpartyEntity): Long

    @Update
    suspend fun update(counterparty: CounterpartyEntity)
}

@Dao
interface SettlementDao {
    @Query("SELECT * FROM settlements ORDER BY id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 200): List<SettlementEntity>

    @Query("SELECT * FROM settlements ORDER BY id ASC")
    suspend fun getAll(): List<SettlementEntity>

    @Query("SELECT * FROM settlements WHERE counterpartyId = :counterpartyId ORDER BY id DESC")
    suspend fun getForCounterparty(counterpartyId: Long): List<SettlementEntity>

    @Query("SELECT * FROM settlements WHERE idempotencyHash = :hash AND createdAt >= :sinceMillis LIMIT 1")
    suspend fun findRecentDuplicate(hash: String, sinceMillis: Long): SettlementEntity?

    @Insert
    suspend fun insert(settlement: SettlementEntity): Long
}

@Dao
interface ProviderAccountDao {
    @Query("SELECT * FROM provider_accounts WHERE isActive = 1 ORDER BY providerName ASC")
    suspend fun getAll(): List<ProviderAccountEntity>

    @Query("SELECT COUNT(*) FROM provider_accounts")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(accounts: List<ProviderAccountEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: ProviderAccountEntity)
}

@Dao
interface PosReconciliationDao {
    @Query("SELECT * FROM pos_reconciliations ORDER BY id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 100): List<PosReconciliationEntity>

    @Insert
    suspend fun insert(rec: PosReconciliationEntity): Long
}
