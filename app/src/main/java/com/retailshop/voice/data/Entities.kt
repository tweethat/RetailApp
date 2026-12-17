package com.retailshop.voice.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.retailshop.voice.domain.ShopProduct

@Entity(tableName = "staff_profiles")
data class StaffProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val role: String, // ADMIN, SUPERVISOR, CASHIER
    val pinHash: String,
    val pinSalt: String,
    val isActive: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "shop_setup")
data class ShopSetupEntity(
    @PrimaryKey val id: Int = 1,
    val businessName: String = "My Retail Shop",
    val bookStartDate: String = "2026-01-01",
    val openingCash: Double = 0.0,
    val openingBankPos: Double = 0.0,
    val openingReceivables: Double = 0.0,
    val openingPayables: Double = 0.0,
    val openingOtherAssets: Double = 0.0,
    val openingOtherLiabilities: Double = 0.0
)

@Entity(tableName = "pos_fee_tiers")
data class PosFeeTierEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val transactionType: String,
    val fromAmount: Double,
    val toAmount: Double,
    val suggestedFee: Double
)

@Entity(
    tableName = "products",
    indices = [Index(value = ["parentSku"]), Index(value = ["category"])]
)
data class ProductEntity(
    @PrimaryKey val sku: String,
    val name: String,
    val category: String = "",
    val subcategory: String = "",
    val brand: String = "",
    val size: String = "",
    val saleUnit: String = "",
    val unitCost: Double = 0.0,
    val sellPrice: Double = 0.0,
    val baseStockUnit: String = "",
    val unitsPerPack: Double = 1.0,
    val parentSku: String = "",
    val aliasesJoined: String = "",
    val openingQty: Double = 0.0,
    val reorderLevel: Double = 0.0,
    val isActive: Boolean = true,
    val isPendingApproval: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun toDomain(): ShopProduct = ShopProduct(
        sku = sku,
        name = name,
        category = category,
        subcategory = subcategory,
        brand = brand,
        size = size,
        saleUnit = saleUnit,
        unitCost = if (unitCost == 0.0) "0" else unitCost.toString(),
        sellPrice = if (sellPrice == 0.0) "0" else sellPrice.toString(),
        baseStockUnit = baseStockUnit,
        unitsPerPack = unitsPerPack.toString(),
        parentSku = parentSku.ifBlank { sku },
        aliases = aliasesJoined.split("|").map { it.trim() }.filter { it.isNotBlank() },
        openingQty = openingQty,
        reorderLevel = reorderLevel,
        isActive = isActive,
        isPendingApproval = isPendingApproval
    )
}

@Entity(
    tableName = "ledger_transactions",
    indices = [Index(value = ["date"]), Index(value = ["status"]), Index(value = ["idempotencyHash"])]
)
data class LedgerTransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val date: String,
    val commandType: String, // Sale, Purchase, Expense, POS / Transfer
    val paymentMethod: String, // Cash, Bank/POS, Credit
    val accountProvider: String = "",
    val paymentChannel: String = "",
    val counterpartyRef: String = "",
    val expenseCategory: String = "",
    val description: String = "",
    val posType: String = "",
    val principalAmount: Double = 0.0,
    val feeCharged: Double = 0.0,
    val providerCharge: Double = 0.0,
    val posResultStatus: String = "", // Successful, Failed, Reversed
    val discountAmount: Double = 0.0,
    val totalAmount: Double = 0.0,
    val rawText: String = "",
    val status: String = "Approved", // Pending, Approved, Declined, Refunded
    val statusNote: String = "",
    val idempotencyHash: String,
    val createdByStaffId: Long = 0L,
    val createdByName: String = "",
    val approvedByStaffId: Long? = null,
    val approvedByName: String = "",
    val parentTransactionId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val counterpartyId: Long? = null
)

@Entity(
    tableName = "ledger_lines",
    indices = [Index(value = ["transactionId"]), Index(value = ["sku"]), Index(value = ["stockGroupSku"])]
)
data class LedgerLineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val transactionId: Long,
    val sku: String,
    val productName: String,
    val quantity: Double,
    val unitLabel: String,
    val baseQty: Double,
    val stockGroupSku: String,
    val unitPriceOrCost: Double,
    val lineTotal: Double,
    val unitCostSnapshot: Double = 0.0
)

@Entity(tableName = "audit_logs")
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
    val actorStaffId: Long,
    val actorName: String,
    val actorRole: String,
    val action: String,
    val targetType: String,
    val targetId: String,
    val summary: String
)

@Entity(
    tableName = "counterparties",
    indices = [Index(value = ["type"]), Index(value = ["name"])]
)
data class CounterpartyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val type: String, // CUSTOMER or SUPPLIER
    val phone: String = "",
    val openingBalance: Double = 0.0,
    val notes: String = "",
    val isActive: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "settlements",
    indices = [Index(value = ["date"]), Index(value = ["counterpartyId"]), Index(value = ["status"])]
)
data class SettlementEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val date: String,
    val settlementType: String, // CUSTOMER_RECEIPT or SUPPLIER_PAYMENT
    val counterpartyId: Long,
    val counterpartyName: String,
    val amount: Double,
    val paymentMethod: String, // Cash or Bank/POS
    val accountProvider: String = "",
    val paymentChannel: String = "",
    val reference: String = "",
    val linkedTransactionId: Long? = null,
    val status: String = "Approved",
    val statusNote: String = "",
    val idempotencyHash: String,
    val createdByStaffId: Long = 0L,
    val createdByName: String = "",
    val approvedByStaffId: Long? = null,
    val approvedByName: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "provider_accounts")
data class ProviderAccountEntity(
    @PrimaryKey val providerName: String,
    val accountType: String = "POS_WALLET", // POS_WALLET or BANK
    val openingBalance: Double = 0.0,
    val isActive: Boolean = true
)

@Entity(
    tableName = "pos_reconciliations",
    indices = [Index(value = ["date"])]
)
data class PosReconciliationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val date: String,
    val expectedCash: Double,
    val countedCash: Double,
    val expectedProviderTotal: Double,
    val countedProviderTotal: Double,
    val providerBreakdownSummary: String,
    val checkVariance: Double,
    val notes: String = "",
    val closedByStaffId: Long = 0L,
    val closedByName: String = "",
    val createdAt: Long = System.currentTimeMillis()
)
