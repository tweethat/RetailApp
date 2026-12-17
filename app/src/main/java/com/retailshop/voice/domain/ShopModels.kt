package com.retailshop.voice.domain

import java.util.Locale
import kotlin.math.roundToLong

enum class UserRole(val displayName: String) {
    ADMIN("Admin"),
    SUPERVISOR("Supervisor"),
    CASHIER("Cashier");

    fun canManageStaff(): Boolean = this == ADMIN
    fun canManageSetupAndReports(): Boolean = this == ADMIN
    fun canManageSkusAndSuppliers(): Boolean = this == ADMIN || this == SUPERVISOR
    fun canApproveOrRefund(): Boolean = this == ADMIN || this == SUPERVISOR
    fun canViewCosts(): Boolean = this == ADMIN || this == SUPERVISOR
    fun canRecordPurchaseOrExpense(): Boolean = this == ADMIN || this == SUPERVISOR
}

enum class WorkflowStatus(val label: String) {
    PENDING("Pending"),
    APPROVED("Approved"),
    DECLINED("Declined"),
    REFUNDED("Refunded");

    companion object {
        fun fromString(raw: String?): WorkflowStatus {
            return entries.firstOrNull {
                it.label.equals(raw?.trim(), ignoreCase = true) ||
                    it.name.equals(raw?.trim(), ignoreCase = true)
            } ?: APPROVED
        }
    }
}

enum class PosResultStatus(val label: String) {
    SUCCESSFUL("Successful"),
    FAILED("Failed"),
    REVERSED("Reversed");

    companion object {
        fun fromString(raw: String?): PosResultStatus {
            return entries.firstOrNull {
                it.label.equals(raw?.trim(), ignoreCase = true) ||
                    it.name.equals(raw?.trim(), ignoreCase = true)
            } ?: SUCCESSFUL
        }
    }
}

enum class ExpenseCategory(val label: String) {
    TRANSPORT("Transport"),
    POWER_FUEL("Power / Fuel"),
    RENT("Rent"),
    STAFF_WAGES("Staff / Wages"),
    DATA_AIRTIME("Data / Airtime"),
    REPAIRS_SUPPLIES("Repairs / Supplies"),
    BANK_CHARGES("Bank Charges"),
    MISCELLANEOUS("Miscellaneous");

    companion object {
        fun labels(): List<String> = entries.map { it.label }

        fun fromString(raw: String?): ExpenseCategory {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.label.equals(clean, ignoreCase = true) || it.name.equals(clean, ignoreCase = true)
            } ?: MISCELLANEOUS
        }
    }
}

enum class CounterpartyType { CUSTOMER, SUPPLIER }

enum class SettlementType(val label: String) {
    CUSTOMER_RECEIPT("Customer Receipt"),
    SUPPLIER_PAYMENT("Supplier Payment")
}

data class ShopProduct(
    val sku: String,
    val name: String,
    val category: String = "",
    val subcategory: String = "",
    val brand: String = "",
    val size: String = "",
    val saleUnit: String = "",
    val unitCost: String = "",
    val sellPrice: String = "",
    val baseStockUnit: String = "",
    val unitsPerPack: String = "",
    val parentSku: String = "",
    val aliases: List<String> = emptyList(),
    val openingQty: Double = 0.0,
    val reorderLevel: Double = 0.0,
    val isActive: Boolean = true,
    val isPendingApproval: Boolean = false
) {
    fun costDouble(): Double = unitCost.replace(",", "").toDoubleOrNull() ?: 0.0
    fun priceDouble(): Double = sellPrice.replace(",", "").toDoubleOrNull() ?: 0.0
    fun packSizeDouble(): Double = unitsPerPack.replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 } ?: 1.0
    fun effectiveParentSku(): String = parentSku.ifBlank { sku }
}

data class ParsedLineItem(
    val product: ShopProduct,
    val quantity: String,
    val spokenUnit: String = "",
    val sourceText: String = ""
)

data class ParsedCommandResult(
    val commandType: String,
    val paymentMethod: String,
    val lineItems: List<ParsedLineItem>,
    val unresolvedChunks: List<String>,
    val singleProduct: ShopProduct?,
    val familyHint: String,
    val quantityText: String,
    val amountText: String,
    val explicitUnitPriceOverride: Boolean,
    val expenseDescription: String,
    val expenseCategory: String = ExpenseCategory.MISCELLANEOUS.label,
    val posType: String,
    val principal: String,
    val fee: String,
    val providerCharge: String,
    val account: String,
    val paymentChannel: String,
    val reference: String
)

object MoneyFormat {
    fun round2(value: Double): Double = (value * 100.0).roundToLong() / 100.0

    fun format(value: Double): String {
        val rounded = round2(value)
        return if (rounded % 1.0 == 0.0) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.2f", rounded).trimEnd('0').trimEnd('.')
        }
    }
}
