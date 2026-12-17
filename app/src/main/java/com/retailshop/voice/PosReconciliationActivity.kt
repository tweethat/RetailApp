package com.retailshop.voice

import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.retailshop.voice.data.PosFeeTierEntity
import com.retailshop.voice.data.PosReconciliationEntity
import com.retailshop.voice.data.SessionManager
import com.retailshop.voice.data.ShopRepository
import com.retailshop.voice.data.StaffProfileEntity
import com.retailshop.voice.data.TransactionWithLines
import com.retailshop.voice.databinding.ActivityPosReconciliationBinding
import com.retailshop.voice.databinding.ItemSimpleCardBinding
import com.retailshop.voice.domain.AccountingEngine
import com.retailshop.voice.domain.FinancialReportBundle
import com.retailshop.voice.domain.MoneyFormat
import com.retailshop.voice.domain.PosFeeEngine
import com.retailshop.voice.domain.PosResultStatus
import com.retailshop.voice.domain.ProviderBalanceSummary
import com.retailshop.voice.domain.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class PosReconciliationActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPosReconciliationBinding
    private lateinit var repository: ShopRepository
    private var currentTab = "BALANCES"
    private var latestReport: FinancialReportBundle? = null

    data class CardRow(
        val title: String,
        val badge: String,
        val subtitle: String,
        val details: String,
        val primaryLabel: String? = null,
        val onPrimary: (() -> Unit)? = null,
        val secondaryLabel: String? = null,
        val onSecondary: (() -> Unit)? = null
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (SessionManager.currentStaff == null) {
            finish()
            return
        }
        binding = ActivityPosReconciliationBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repository = ShopRepository(this)
        binding.posReconRecycler.layoutManager = LinearLayoutManager(this)

        binding.btnTabBalances.setOnClickListener { currentTab = "BALANCES"; loadTab() }
        binding.btnTabPosTx.setOnClickListener { currentTab = "POS_TX"; loadTab() }
        binding.btnTabFeeBands.setOnClickListener { currentTab = "FEE_BANDS"; loadTab() }
        binding.btnTabCloseCheck.setOnClickListener { currentTab = "CHECK_ZERO"; loadTab() }

        binding.btnPosSecondaryAction.setOnClickListener {
            if (currentTab == "FEE_BANDS" && canApprove()) {
                showFeeTierDialog(null)
            } else {
                showFeeLookupDialog()
            }
        }
        binding.btnPosPrimaryAction.setOnClickListener {
            if (canApprove()) {
                showRunCheckZeroDialog()
            } else {
                Toast.makeText(this, "Supervisor or Admin required to close Check = 0.", Toast.LENGTH_SHORT).show()
            }
        }

        loadTab()
    }

    private fun canApprove(): Boolean {
        val role = SessionManager.currentStaff?.let { UserRole.valueOf(it.role) } ?: return false
        return role.canApproveOrRefund()
    }

    private fun isAdmin(): Boolean {
        val role = SessionManager.currentStaff?.let { UserRole.valueOf(it.role) } ?: return false
        return role.canManageSetupAndReports()
    }

    private fun loadTab() {
        val staff = SessionManager.currentStaff ?: return
        binding.btnPosSecondaryAction.text = if (currentTab == "FEE_BANDS" && canApprove()) "+ ADD FEE BAND" else "FEE LOOKUP"
        binding.btnPosPrimaryAction.visibility = if (canApprove()) View.VISIBLE else View.GONE

        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) { repository.buildFinancialReport() }
            latestReport = report
            val bs = report.balanceSheet
            binding.posSummaryBanner.text = buildString {
                append("Cash on Hand: ₦${MoneyFormat.format(bs.cashOnHand)}")
                append(" | Total Bank & POS: ₦${MoneyFormat.format(bs.totalBankAndPos)}")
                append("\nNet POS Fee Income: ₦${MoneyFormat.format(report.periodPnl.netPosIncome)}")
                append(" | Failed/Reversed POS: ${report.failedOrReversedPosCount}")
            }

            val rows: List<CardRow> = when (currentTab) {
                "BALANCES" -> buildProviderRows(report.providerBalances)
                "POS_TX" -> buildPosTxRows(staff, withContext(Dispatchers.IO) { repository.getPosTransactions() })
                "FEE_BANDS" -> buildFeeBandRows(withContext(Dispatchers.IO) { repository.getAllFeeTiers() })
                else -> buildCheckHistoryRows(withContext(Dispatchers.IO) { repository.getRecentReconciliations() })
            }
            binding.posReconRecycler.adapter = SimpleCardAdapter(rows)
        }
    }

    private fun buildProviderRows(list: List<ProviderBalanceSummary>): List<CardRow> {
        return list.map { p ->
            CardRow(
                title = p.providerName,
                badge = p.accountType,
                subtitle = "Opening: ₦${MoneyFormat.format(p.openingBalance)} | OK: ${p.successfulPosCount} | Fail/Rev: ${p.failedOrReversedPosCount}",
                details = "Inflows: ₦${MoneyFormat.format(p.totalInflows)} | Outflows: ₦${MoneyFormat.format(p.totalOutflows)}\nClosing Balance: ₦${MoneyFormat.format(p.closingBalance)}",
                primaryLabel = if (isAdmin()) "EDIT OPENING" else null,
                onPrimary = if (isAdmin()) ({ showEditProviderOpeningDialog(p) }) else null
            )
        }
    }

    private fun buildPosTxRows(actor: StaffProfileEntity, txs: List<TransactionWithLines>): List<CardRow> {
        return txs.map { item ->
            val tx = item.transaction
            val posStatus = PosResultStatus.fromString(tx.posResultStatus)
            val net = MoneyFormat.format(tx.feeCharged - tx.providerCharge)
            CardRow(
                title = "#${tx.id} • ${tx.posType} • ₦${MoneyFormat.format(tx.principalAmount)}",
                badge = "${posStatus.label} (${tx.status})",
                subtitle = "${tx.date} | ${tx.accountProvider} | ${tx.paymentChannel}",
                details = "Fee: ₦${MoneyFormat.format(tx.feeCharged)} | Provider Charge: ₦${MoneyFormat.format(tx.providerCharge)} | Net: ₦$net" +
                    if (tx.statusNote.isNotBlank()) "\nNote: ${tx.statusNote}" else "",
                primaryLabel = if (canApprove() && posStatus != PosResultStatus.REVERSED) "MARK REVERSED" else if (canApprove()) "MARK OK" else null,
                onPrimary = if (canApprove()) ({
                    val target = if (posStatus == PosResultStatus.REVERSED) PosResultStatus.SUCCESSFUL else PosResultStatus.REVERSED
                    promptStatusNote(actor, tx.id, target)
                }) else null,
                secondaryLabel = if (canApprove() && posStatus != PosResultStatus.FAILED) "MARK FAILED" else null,
                onSecondary = if (canApprove() && posStatus != PosResultStatus.FAILED) ({
                    promptStatusNote(actor, tx.id, PosResultStatus.FAILED)
                }) else null
            )
        }
    }

    private fun buildFeeBandRows(tiers: List<PosFeeTierEntity>): List<CardRow> {
        return tiers.map { tier ->
            CardRow(
                title = "${tier.transactionType}: ₦${MoneyFormat.format(tier.fromAmount)} – ₦${MoneyFormat.format(tier.toAmount)}",
                badge = "Fee ₦${MoneyFormat.format(tier.suggestedFee)}",
                subtitle = "Tier #${tier.id}",
                details = "Suggested customer fee for principal in this range.",
                primaryLabel = if (canApprove()) "EDIT" else null,
                onPrimary = if (canApprove()) ({ showFeeTierDialog(tier) }) else null,
                secondaryLabel = if (canApprove()) "DELETE" else null,
                onSecondary = if (canApprove()) ({
                    val actor = SessionManager.currentStaff ?: return@CardRow
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) { repository.deleteFeeTier(actor, tier.id) }
                        loadTab()
                    }
                }) else null
            )
        }
    }

    private fun buildCheckHistoryRows(recs: List<PosReconciliationEntity>): List<CardRow> {
        return recs.map { r ->
            val ok = kotlin.math.abs(r.checkVariance) < 0.01
            CardRow(
                title = "${r.date} • Check = ₦${MoneyFormat.format(r.checkVariance)}",
                badge = if (ok) "CHECK = 0 ✓" else "VARIANCE",
                subtitle = "Closed by ${r.closedByName}",
                details = "Cash: Counted ₦${MoneyFormat.format(r.countedCash)} vs Expected ₦${MoneyFormat.format(r.expectedCash)}\n" +
                    "Providers: Counted ₦${MoneyFormat.format(r.countedProviderTotal)} vs Expected ₦${MoneyFormat.format(r.expectedProviderTotal)}\n" +
                    r.providerBreakdownSummary +
                    if (r.notes.isNotBlank()) "\nNotes: ${r.notes}" else ""
            )
        }
    }

    private fun promptStatusNote(actor: StaffProfileEntity, txId: Long, targetStatus: PosResultStatus) {
        val input = EditText(this).apply { hint = "Reason / bank reversal reference" }
        AlertDialog.Builder(this)
            .setTitle("Mark POS #$txId as ${targetStatus.label}")
            .setView(input)
            .setPositiveButton("CONFIRM") { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        repository.updatePosResultStatus(actor, txId, targetStatus, input.text.toString())
                    }
                    loadTab()
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun showFeeLookupDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 16, 36, 8)
        }
        val typeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@PosReconciliationActivity, android.R.layout.simple_spinner_dropdown_item, PosFeeEngine.supportedPosTypes)
        }
        val principalIn = EditText(this).apply {
            hint = "Principal Amount (₦)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val resultView = TextView(this).apply {
            setPadding(0, 12, 0, 0)
            text = "Enter principal and tap CHECK FEE"
        }
        layout.addView(typeSpinner)
        layout.addView(principalIn)
        layout.addView(resultView)

        val dialog = AlertDialog.Builder(this)
            .setTitle("POS Fee-Band Lookup")
            .setView(layout)
            .setPositiveButton("CHECK FEE", null)
            .setNegativeButton("CLOSE", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val posType = PosFeeEngine.supportedPosTypes[typeSpinner.selectedItemPosition]
                val principal = principalIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                lifecycleScope.launch {
                    val fee = withContext(Dispatchers.IO) { repository.lookupSuggestedPosFee(posType, principal) }
                    resultView.text = if (fee != null) {
                        "Suggested Fee: ₦${MoneyFormat.format(fee)}"
                    } else {
                        "No fee band configured for ₦${MoneyFormat.format(principal)}"
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showFeeTierDialog(existing: PosFeeTierEntity?) {
        val actor = SessionManager.currentStaff ?: return
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 16, 36, 8)
        }
        val typeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@PosReconciliationActivity, android.R.layout.simple_spinner_dropdown_item, PosFeeEngine.supportedPosTypes)
            existing?.let {
                val idx = PosFeeEngine.supportedPosTypes.indexOf(PosFeeEngine.canonicalPosType(it.transactionType))
                if (idx >= 0) setSelection(idx)
            }
        }
        val fromIn = EditText(this).apply {
            hint = "From Amount (₦)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(existing?.fromAmount?.let { MoneyFormat.format(it) }.orEmpty())
        }
        val toIn = EditText(this).apply {
            hint = "To Amount (₦)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(existing?.toAmount?.let { MoneyFormat.format(it) }.orEmpty())
        }
        val feeIn = EditText(this).apply {
            hint = "Suggested Fee (₦)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(existing?.suggestedFee?.let { MoneyFormat.format(it) }.orEmpty())
        }
        layout.addView(typeSpinner)
        layout.addView(fromIn)
        layout.addView(toIn)
        layout.addView(feeIn)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add Fee Band" else "Edit Fee Band #${existing.id}")
            .setView(layout)
            .setPositiveButton("SAVE") { _, _ ->
                val fromAmt = fromIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                val toAmt = toIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                val feeAmt = feeIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                if (toAmt < fromAmt || feeAmt < 0) {
                    Toast.makeText(this, "Invalid range or fee.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val entity = PosFeeTierEntity(
                    id = existing?.id ?: 0L,
                    transactionType = PosFeeEngine.supportedPosTypes[typeSpinner.selectedItemPosition],
                    fromAmount = fromAmt,
                    toAmount = toAmt,
                    suggestedFee = feeAmt
                )
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { repository.saveFeeTier(actor, entity) }
                    loadTab()
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun showEditProviderOpeningDialog(summary: ProviderBalanceSummary) {
        val actor = SessionManager.currentStaff ?: return
        val input = EditText(this).apply {
            hint = "Opening Balance (₦)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(MoneyFormat.format(summary.openingBalance))
        }
        AlertDialog.Builder(this)
            .setTitle("Opening Balance: ${summary.providerName}")
            .setView(input)
            .setPositiveButton("SAVE") { _, _ ->
                val amt = input.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        repository.saveProviderOpeningBalance(actor, summary.providerName, summary.accountType, amt)
                    }
                    loadTab()
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun showRunCheckZeroDialog() {
        val actor = SessionManager.currentStaff ?: return
        val report = latestReport ?: return
        val expectedCash = report.balanceSheet.cashOnHand
        val providers = report.providerBalances

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 16, 36, 8)
        }
        val info = TextView(this).apply {
            text = "Expected Cash: ₦${MoneyFormat.format(expectedCash)}\nEnter actual physical Cash & each Provider wallet balance:"
        }
        layout.addView(info)

        val cashIn = EditText(this).apply {
            hint = "Counted Physical Cash (₦)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(MoneyFormat.format(expectedCash))
        }
        layout.addView(cashIn)

        val providerInputs = linkedMapOf<String, EditText>()
        for (p in providers) {
            val label = TextView(this).apply {
                text = "${p.providerName} (Expected: ₦${MoneyFormat.format(p.closingBalance)})"
                setPadding(0, 8, 0, 0)
            }
            val edit = EditText(this).apply {
                hint = "Actual ${p.providerName} (₦)"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
                setText(MoneyFormat.format(p.closingBalance))
            }
            layout.addView(label)
            layout.addView(edit)
            providerInputs[p.providerName] = edit
        }

        val notesIn = EditText(this).apply { hint = "Reconciliation notes (if any variance)" }
        layout.addView(notesIn)

        AlertDialog.Builder(this)
            .setTitle("Daily Cash & POS Check = 0")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("VERIFY & SAVE") { _, _ ->
                val countedCash = cashIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                val expMap = providers.associate { it.providerName to it.closingBalance }
                val cntMap = providerInputs.mapValues { (_, edit) ->
                    edit.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                }
                val check = AccountingEngine.computeReconciliationCheck(expectedCash, countedCash, expMap, cntMap)
                val summary = providers.joinToString("; ") { p ->
                    val actual = cntMap[p.providerName] ?: 0.0
                    "${p.providerName}: ${MoneyFormat.format(actual)}/${MoneyFormat.format(p.closingBalance)}"
                }
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        repository.savePosReconciliation(
                            actor = actor,
                            date = LocalDate.now().toString(),
                            check = check,
                            providerSummary = summary,
                            notes = notesIn.text.toString()
                        )
                    }
                    val msg = if (check.isBalancedZero) {
                        "Check = 0 ✓ Reconciled cleanly!"
                    } else {
                        "Saved with Variance Check = ₦${MoneyFormat.format(check.checkVariance)}"
                    }
                    Toast.makeText(this@PosReconciliationActivity, msg, Toast.LENGTH_LONG).show()
                    currentTab = "CHECK_ZERO"
                    loadTab()
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private class SimpleCardAdapter(private val items: List<CardRow>) :
        RecyclerView.Adapter<SimpleCardAdapter.VH>() {

        class VH(val b: ItemSimpleCardBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemSimpleCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val row = items[position]
            holder.b.cardTitle.text = row.title
            holder.b.cardBadge.text = row.badge
            holder.b.cardSubtitle.text = row.subtitle
            holder.b.cardDetails.text = row.details

            val hasPrimary = row.primaryLabel != null && row.onPrimary != null
            val hasSecondary = row.secondaryLabel != null && row.onSecondary != null
            holder.b.cardActionRow.visibility = if (hasPrimary || hasSecondary) View.VISIBLE else View.GONE
            holder
