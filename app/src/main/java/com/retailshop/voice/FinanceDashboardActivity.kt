package com.retailshop.voice

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.retailshop.voice.data.SessionManager
import com.retailshop.voice.data.ShopRepository
import com.retailshop.voice.data.ShopSetupEntity
import com.retailshop.voice.databinding.ActivityFinanceDashboardBinding
import com.retailshop.voice.domain.MoneyFormat
import com.retailshop.voice.domain.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class FinanceDashboardActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFinanceDashboardBinding
    private lateinit var repository: ShopRepository
    private var fromDate: String = LocalDate.now().withDayOfMonth(1).toString()
    private var toDate: String = LocalDate.now().toString()

    private val exportCsvLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch {
                val csv = withContext(Dispatchers.IO) { repository.buildFinancialReportCsv(fromDate, toDate) }
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray()) }
                }
                Toast.makeText(this@FinanceDashboardActivity, "Financial report exported.", Toast.LENGTH_SHORT).show()
            }
        }

    private val backupDbLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            val actor = SessionManager.currentStaff ?: return@registerForActivityResult
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            repository.backupDatabase(actor, out)
                        } ?: error("Could not open backup destination.")
                    }
                }
                Toast.makeText(
                    this@FinanceDashboardActivity,
                    result.fold(
                        onSuccess = { "Full database backup saved." },
                        onFailure = { "Backup failed: ${it.message}" }
                    ),
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    private val restoreDbLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            val actor = SessionManager.currentStaff ?: return@registerForActivityResult
            lifecycleScope.launch {
                val result: Result<Unit> = withContext(Dispatchers.IO) {
                    val stream = contentResolver.openInputStream(uri)
                    if (stream == null) {
                        Result.failure(IllegalStateException("Could not open selected backup file."))
                    } else {
                        stream.use { input ->
                            repository.restoreDatabase(actor, input)
                        }
                    }
                }
                result.fold(
                    onSuccess = {
                        Toast.makeText(
                            this@FinanceDashboardActivity,
                            "Database restored. Please sign in again.",
                            Toast.LENGTH_LONG
                        ).show()
                        val intent = Intent(this@FinanceDashboardActivity, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        }
                        startActivity(intent)
                    },
                    onFailure = { err ->
                        AlertDialog.Builder(this@FinanceDashboardActivity)
                            .setTitle("Restore Failed")
                            .setMessage(err.message ?: "Invalid database backup file.")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                )
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val actor = SessionManager.currentStaff
        if (actor == null || !UserRole.valueOf(actor.role).canApproveOrRefund()) {
            finish()
            return
        }
        binding = ActivityFinanceDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repository = ShopRepository(this)

        val isAdmin = UserRole.valueOf(actor.role).canManageSetupAndReports()
        binding.btnShopSetup.visibility = if (isAdmin) View.VISIBLE else View.GONE
        binding.dbBackupRow.visibility = if (isAdmin) View.VISIBLE else View.GONE

        binding.btnRangeToday.setOnClickListener {
            val today = LocalDate.now().toString()
            fromDate = today
            toDate = today
            refreshDashboard()
        }
        binding.btnRangeMonth.setOnClickListener {
            fromDate = LocalDate.now().withDayOfMonth(1).toString()
            toDate = LocalDate.now().toString()
            refreshDashboard()
        }
        binding.btnRangeAll.setOnClickListener {
            fromDate = "0000-00-00"
            toDate = LocalDate.now().toString()
            refreshDashboard()
        }
        binding.btnRangeCustom.setOnClickListener { showCustomRangeDialog() }
        binding.btnShopSetup.setOnClickListener { showShopSetupDialog() }
        binding.btnExportFinanceCsv.setOnClickListener {
            exportCsvLauncher.launch("Financial_Report_${fromDate}_to_${toDate}.csv")
        }
        binding.btnBackupDb.setOnClickListener {
            backupDbLauncher.launch("RetailShopBackup_${LocalDate.now()}.db")
        }
        binding.btnRestoreDb.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Restore Database Backup?")
                .setMessage("This will replace all current offline data on this device with the selected .db backup file and sign you out.")
                .setPositiveButton("CHOOSE .DB FILE") { _, _ ->
                    restoreDbLauncher.launch(arrayOf("*/*"))
                }
                .setNegativeButton("CANCEL", null)
                .show()
        }

        refreshDashboard()
    }

    private fun refreshDashboard() {
        lifecycleScope.launch {
            val setup = withContext(Dispatchers.IO) { repository.getShopSetup() }
            val report = withContext(Dispatchers.IO) { repository.buildFinancialReport(fromDate, toDate) }
            val pnl = report.periodPnl
            val bs = report.balanceSheet

            binding.financeHeader.text = "${setup.businessName} — Total View"
            binding.financePeriodLabel.text = "P&L Period: ${if (fromDate == "0000-00-00") "All Time" else fromDate} to $toDate | Balance Sheet As Of $toDate"

            val expLines = if (pnl.expensesByCategory.isEmpty()) {
                "  (No expenses in period)"
            } else {
                pnl.expensesByCategory.entries.joinToString("\n") { (cat, amt) ->
                    "  • $cat: ₦${MoneyFormat.format(amt)}"
                }
            }

            binding.pnlCardText.text = """
                PROFIT & LOSS (P&L)
                Gross Sales: ₦${MoneyFormat.format(pnl.grossSales)}
                Less Discounts: ₦${MoneyFormat.format(pnl.salesDiscounts)}
                Net Sales Revenue: ₦${MoneyFormat.format(pnl.netSales)}
                Cost of Goods Sold (COGS): ₦${MoneyFormat.format(pnl.cogs)}
                Gross Profit: ₦${MoneyFormat.format(pnl.grossProfit)}
                
                POS Fees Charged: ₦${MoneyFormat.format(pnl.posFeeCharged)}
                Less Provider Charges: ₦${MoneyFormat.format(pnl.posProviderCharges)}
                Net POS Income: ₦${MoneyFormat.format(pnl.netPosIncome)}
                
                Operating Expenses:
                $expLines
                Total Expenses: ₦${MoneyFormat.format(pnl.totalExpenses)}
                
                NET PROFIT: ₦${MoneyFormat.format(pnl.netProfit)}
            """.trimIndent()

            val checkStatus = if (kotlin.math.abs(bs.balanceCheck) < 0.01) "CHECK = 0 ✓ BALANCED"
            else "CHECK = ₦${MoneyFormat.format(bs.balanceCheck)} ⚠"

            binding.balanceSheetCardText.text = """
                BALANCE SHEET (AS OF ${bs.asOfDate})
                ASSETS
                Cash on Hand: ₦${MoneyFormat.format(bs.cashOnHand)}
                Bank & POS Providers: ₦${MoneyFormat.format(bs.totalBankAndPos)}
                Inventory (at Cost): ₦${MoneyFormat.format(bs.inventoryAtCost)}
                Accounts Receivable (Debtors): ₦${MoneyFormat.format(bs.accountsReceivable)}
                Other Assets: ₦${MoneyFormat.format(bs.otherAssets)}
                TOTAL ASSETS: ₦${MoneyFormat.format(bs.totalAssets)}
                
                LIABILITIES & EQUITY
                Accounts Payable (Suppliers): ₦${MoneyFormat.format(bs.accountsPayable)}
                Other Liabilities: ₦${MoneyFormat.format(bs.otherLiabilities)}
                Total Liabilities: ₦${MoneyFormat.format(bs.totalLiabilities)}
                Opening Capital: ₦${MoneyFormat.format(bs.openingCapital)}
                Cumulative Net Profit: ₦${MoneyFormat.format(bs.cumulativeNetProfit)}
                Total Equity: ₦${MoneyFormat.format(bs.totalEquity)}
                
                BALANCE SHEET $checkStatus
            """.trimIndent()

            binding.providerBreakdownCardText.text = buildString {
                append("BANK & POS PROVIDER BALANCES\n")
                for (p in report.providerBalances) {
                    append("• ${p.providerName}: ₦${MoneyFormat.format(p.closingBalance)} (In: ₦${MoneyFormat.format(p.totalInflows)}, Out: ₦${MoneyFormat.format(p.totalOutflows)})\n")
                }
            }.trimEnd()
        }
    }

    private fun showCustomRangeDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 16, 36, 8)
        }
        val fromIn = EditText(this).apply {
            hint = "From YYYY-MM-DD"
            setText(if (fromDate == "0000-00-00") LocalDate.now().withDayOfMonth(1).toString() else fromDate)
        }
        val toIn = EditText(this).apply {
            hint = "To YYYY-MM-DD"
            setText(toDate)
        }
        layout.addView(fromIn)
        layout.addView(toIn)
        AlertDialog.Builder(this)
            .setTitle("Custom Date Range")
            .setView(layout)
            .setPositiveButton("APPLY") { _, _ ->
                fromDate = fromIn.text.toString().trim().ifBlank { "0000-00-00" }
                toDate = toIn.text.toString().trim().ifBlank { LocalDate.now().toString() }
                refreshDashboard()
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun showShopSetupDialog() {
        val actor = SessionManager.currentStaff ?: return
        lifecycleScope.launch {
            val setup = withContext(Dispatchers.IO) { repository.getShopSetup() }
            val layout = LinearLayout(this@FinanceDashboardActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(36, 12, 36, 8)
            }
            fun field(label: String, value: String, decimal: Boolean = true): EditText {
                layout.addView(TextView(this@FinanceDashboardActivity).apply { text = label; setPadding(0, 6, 0, 0) })
                return EditText(this@FinanceDashboardActivity).apply {
                    setText(value)
                    if (decimal) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
                    layout.addView(this)
                }
            }
            val nameIn = field("Business Name", setup.businessName, decimal = false)
            val startIn = field("Book Start Date (YYYY-MM-DD)", setup.bookStartDate, decimal = false)
            val cashIn = field("Opening Cash (₦)", MoneyFormat.format(setup.openingCash))
            val recIn = field("Opening Receivables / Debtors (₦)", MoneyFormat.format(setup.openingReceivables))
            val payIn = field("Opening Payables / Suppliers (₦)", MoneyFormat.format(setup.openingPayables))
            val othAssetsIn = field("Opening Other Assets (₦)", MoneyFormat.format(setup.openingOtherAssets))
            val othLiabIn = field("Opening Other Liabilities (₦)", MoneyFormat.format(setup.openingOtherLiabilities))

            AlertDialog.Builder(this@FinanceDashboardActivity)
                .setTitle("Shop Setup & Opening Balances")
                .setView(ScrollView(this@FinanceDashboardActivity).apply { addView(layout) })
                .setPositiveButton("SAVE") { _, _ ->
                    val updated = ShopSetupEntity(
                        id = 1,
                        businessName = nameIn.text.toString().trim().ifBlank { "My Retail Shop" },
                        bookStartDate = startIn.text.toString().trim().ifBlank { setup.bookStartDate },
                        openingCash = cashIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0,
                        openingBankPos = setup.openingBankPos,
                        openingReceivables = recIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0,
                        openingPayables = payIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0,
                        openingOtherAssets = othAssetsIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0,
                        openingOtherLiabilities = othLiabIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                    )
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) { repository.saveShopSetup(actor, updated) }
                        refreshDashboard()
                    }
                }
                .setNegativeButton("CANCEL", null)
                .show()
        }
    }
}
