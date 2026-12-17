package com.retailshop.voice

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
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
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.retailshop.voice.data.CounterpartyEntity
import com.retailshop.voice.data.InvoicePrinterAndSharer
import com.retailshop.voice.data.SessionManager
import com.retailshop.voice.data.SettlementEntity
import com.retailshop.voice.data.ShopRepository
import com.retailshop.voice.databinding.ActivitySettlementsBinding
import com.retailshop.voice.databinding.ItemSimpleCardBinding
import com.retailshop.voice.domain.CounterpartyBalanceSummary
import com.retailshop.voice.domain.CounterpartyType
import com.retailshop.voice.domain.MoneyFormat
import com.retailshop.voice.domain.PosFeeEngine
import com.retailshop.voice.domain.SettlementType
import com.retailshop.voice.domain.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettlementsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettlementsBinding
    private lateinit var repository: ShopRepository
    private var currentTab = "DEBTORS"
    private var shopName = "My Retail Shop"

    private val btPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            Toast.makeText(
                this,
                if (granted) "Bluetooth permission granted. Tap PRINT again." else "Bluetooth permission denied.",
                Toast.LENGTH_SHORT
            ).show()
        }

    data class Row(
        val title: String,
        val badge: String,
        val subtitle: String,
        val details: String,
        val actionLabel: String? = null,
        val onAction: (() -> Unit)? = null
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (SessionManager.currentStaff == null) {
            finish()
            return
        }
        binding = ActivitySettlementsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repository = ShopRepository(this)
        binding.settlementsRecycler.layoutManager = LinearLayoutManager(this)

        binding.btnTabDebtors.setOnClickListener { currentTab = "DEBTORS"; loadTab() }
        binding.btnTabSuppliers.setOnClickListener { currentTab = "SUPPLIERS"; loadTab() }
        binding.btnTabSettlementHistory.setOnClickListener { currentTab = "HISTORY"; loadTab() }

        binding.btnAddCounterparty.setOnClickListener { showAddPartyDialog() }
        binding.btnNewSettlement.setOnClickListener { showRecordSettlementDialog(null, null) }

        loadTab()
    }

    private fun loadTab() {
        val role = SessionManager.currentStaff?.let { UserRole.valueOf(it.role) } ?: return
        lifecycleScope.launch {
            shopName = withContext(Dispatchers.IO) { repository.getShopSetup().businessName }
            val report = withContext(Dispatchers.IO) { repository.buildFinancialReport() }
            val settlements = withContext(Dispatchers.IO) { repository.getRecentSettlements() }
            val bs = report.balanceSheet

            binding.settlementsSummaryBanner.text =
                "Total Receivables (Debtors): ₦${MoneyFormat.format(bs.accountsReceivable)}\n" +
                    "Total Payables (Suppliers): ₦${MoneyFormat.format(bs.accountsPayable)}"

            val rows: List<Row> = when (currentTab) {
                "DEBTORS" -> buildPartyRows(report.customerBalances, SettlementType.CUSTOMER_RECEIPT, canSettle = true)
                "SUPPLIERS" -> buildPartyRows(report.supplierBalances, SettlementType.SUPPLIER_PAYMENT, canSettle = role.canRecordPurchaseOrExpense())
                else -> buildSettlementHistoryRows(settlements)
            }
            binding.settlementsRecycler.adapter = CardAdapter(rows)
        }
    }

    private fun buildPartyRows(
        list: List<CounterpartyBalanceSummary>,
        settlementType: SettlementType,
        canSettle: Boolean
    ): List<Row> = list.map { s ->
        val label = if (settlementType == SettlementType.CUSTOMER_RECEIPT) "RECEIVE PAYMENT" else "PAY SUPPLIER"
        val party = CounterpartyEntity(
            id = s.counterparty.id,
            name = s.counterparty.name,
            type = s.counterparty.type,
            phone = s.counterparty.phone,
            openingBalance = s.counterparty.openingBalance,
            isActive = s.counterparty.isActive
        )
        Row(
            title = s.counterparty.name,
            badge = "Bal ₦${MoneyFormat.format(s.currentBalance)}",
            subtitle = s.counterparty.phone.ifBlank { s.counterparty.type },
            details = "Opening: ₦${MoneyFormat.format(s.openingBalance)} | Credit: ₦${MoneyFormat.format(s.creditActivity)} | Settled: ₦${MoneyFormat.format(s.settlementsTotal)}",
            actionLabel = if (canSettle) label else null,
            onAction = if (canSettle) ({ showRecordSettlementDialog(settlementType, party) }) else null
        )
    }

    private fun buildSettlementHistoryRows(list: List<SettlementEntity>): List<Row> = list.map { s ->
        val typeLabel = if (s.settlementType == SettlementType.CUSTOMER_RECEIPT.name) "Receipt" else "Supplier Pay"
        Row(
            title = "#${s.id} • $typeLabel • ₦${MoneyFormat.format(s.amount)}",
            badge = s.status,
            subtitle = "${s.date} | ${s.counterpartyName} | ${s.paymentMethod} ${s.accountProvider}".trim(),
            details = "Ref: ${s.reference.ifBlank { "n/a" }} | By: ${s.createdByName}",
            actionLabel = "INVOICE / SHARE",
            onAction = {
                val data = InvoicePrinterAndSharer.fromSettlement(shopName, s)
                InvoicePrinterAndSharer.showInvoiceDialog(this, data) {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                }
            }
        )
    }

    private fun showAddPartyDialog() {
        val actor = SessionManager.currentStaff ?: return
        val role = UserRole.valueOf(actor.role)
        val types = if (role.canManageSkusAndSuppliers()) {
            listOf(CounterpartyType.CUSTOMER.name, CounterpartyType.SUPPLIER.name)
        } else {
            listOf(CounterpartyType.CUSTOMER.name)
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 16, 36, 8)
        }
        val typeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@SettlementsActivity, android.R.layout.simple_spinner_dropdown_item, types)
            if (currentTab == "SUPPLIERS" && types.size > 1) setSelection(1)
        }
        val nameIn = EditText(this).apply { hint = "Name" }
        val phoneIn = EditText(this).apply { hint = "Phone (optional)"; inputType = InputType.TYPE_CLASS_PHONE }
        val openingIn = EditText(this).apply {
            hint = "Opening Balance (₦)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText("0")
        }
        val notesIn = EditText(this).apply { hint = "Notes (optional)" }
        layout.addView(typeSpinner)
        layout.addView(nameIn)
        layout.addView(phoneIn)
        layout.addView(openingIn)
        layout.addView(notesIn)

        AlertDialog.Builder(this)
            .setTitle("Add Customer or Supplier")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("SAVE") { _, _ ->
                val name = nameIn.text.toString().trim()
                if (name.isBlank()) {
                    Toast.makeText(this, "Name is required.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val entity = CounterpartyEntity(
                    name = name,
                    type = types[typeSpinner.selectedItemPosition],
                    phone = phoneIn.text.toString().trim(),
                    openingBalance = openingIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0,
                    notes = notesIn.text.toString().trim()
                )
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { repository.saveCounterparty(actor, entity) }
                    loadTab()
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun showRecordSettlementDialog(preselectedType: SettlementType?, preselectedParty: CounterpartyEntity?) {
        val actor = SessionManager.currentStaff ?: return
        val role = UserRole.valueOf(actor.role)
        val allowedTypes = if (role.canRecordPurchaseOrExpense()) {
            listOf(SettlementType.CUSTOMER_RECEIPT, SettlementType.SUPPLIER_PAYMENT)
        } else {
            listOf(SettlementType.CUSTOMER_RECEIPT)
        }

        lifecycleScope.launch {
            val customers = withContext(Dispatchers.IO) { repository.getCounterparties(CounterpartyType.CUSTOMER) }
            val suppliers = withContext(Dispatchers.IO) { repository.getCounterparties(CounterpartyType.SUPPLIER) }

            val layout = LinearLayout(this@SettlementsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(36, 16, 36, 8)
            }
            val typeSpinner = Spinner(this@SettlementsActivity).apply {
                adapter = ArrayAdapter(this@SettlementsActivity, android.R.layout.simple_spinner_dropdown_item, allowedTypes.map { it.label })
                preselectedType?.let {
                    val idx = allowedTypes.indexOf(it)
                    if (idx >= 0) setSelection(idx)
                }
            }
            val partySpinner = Spinner(this@SettlementsActivity)

            fun updatePartySpinner(stType: SettlementType) {
                val list = if (stType == SettlementType.CUSTOMER_RECEIPT) customers else suppliers
                partySpinner.adapter = ArrayAdapter(
                    this@SettlementsActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    list.map { it.name }.ifEmpty { listOf("No ${stType.label} parties yet") }
                )
                preselectedParty?.let { p ->
                    val idx = list.indexOfFirst { it.id == p.id }
                    if (idx >= 0) partySpinner.setSelection(idx)
                }
            }
            updatePartySpinner(preselectedType ?: allowedTypes.first())

            typeSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    updatePartySpinner(allowedTypes[position])
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }

            val amountIn = EditText(this@SettlementsActivity).apply {
                hint = "Settlement Amount (₦)"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            }
            val methodSpinner = Spinner(this@SettlementsActivity).apply {
                adapter = ArrayAdapter(this@SettlementsActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Cash", "Bank/POS"))
            }
            val providerSpinner = Spinner(this@SettlementsActivity).apply {
                adapter = ArrayAdapter(
                    this@SettlementsActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    PosFeeEngine.defaultProviders.map { it.first }
                )
            }
            val refIn = EditText(this@SettlementsActivity).apply { hint = "Reference / Note (optional)" }

            layout.addView(typeSpinner)
            layout.addView(partySpinner)
            layout.addView(amountIn)
            layout.addView(methodSpinner)
            layout.addView(providerSpinner)
            layout.addView(refIn)

            AlertDialog.Builder(this@SettlementsActivity)
                .setTitle("Record Settlement")
                .setView(ScrollView(this@SettlementsActivity).apply { addView(layout) })
                .setPositiveButton("SAVE") { _, _ ->
                    val chosenType = allowedTypes[typeSpinner.selectedItemPosition]
                    val list = if (chosenType == SettlementType.CUSTOMER_RECEIPT) customers else suppliers
                    val party = list.getOrNull(partySpinner.selectedItemPosition) ?: run {
                        Toast.makeText(this@SettlementsActivity, "Create a customer/supplier first.", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    val amt = amountIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                    if (amt <= 0.0) {
                        Toast.makeText(this@SettlementsActivity, "Enter a valid amount.", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    val method = methodSpinner.selectedItem.toString()
                    val provider = if (method == "Bank/POS") providerSpinner.selectedItem.toString() else ""
                    val channel = when {
                        method != "Bank/POS" -> ""
                        chosenType == SettlementType.CUSTOMER_RECEIPT -> "Incoming Transfer"
                        else -> "Outgoing Transfer"
                    }
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            repository.recordSettlement(
                                actor = actor,
                                settlementType = chosenType,
                                counterparty = party,
                                amount = amt,
                                paymentMethod = method,
                                accountProvider = provider,
                                paymentChannel = channel,
                                reference = refIn.text.toString().trim()
                            )
                        }
                        Toast.makeText(this@SettlementsActivity, "Settlement saved.", Toast.LENGTH_SHORT).show()
                        loadTab()
                    }
                }
                .setNegativeButton("CANCEL", null)
                .show()
        }
    }

    private class CardAdapter(private val items: List<Row>) : RecyclerView.Adapter<CardAdapter.VH>() {
        class VH(val b: ItemSimpleCardBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemSimpleCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val r = items[position]
            holder.b.cardTitle.text = r.title
            holder.b.cardBadge.text = r.badge
            holder.b.cardSubtitle.text = r.subtitle
            holder.b.cardDetails.text = r.details
            holder.b.cardActionRow.visibility = if (r.actionLabel != null && r.onAction != null) View.VISIBLE else View.GONE
            holder.b.btnCardSecondary.visibility = View.GONE
            holder.b.btnCardPrimary.text = r.actionLabel.orEmpty()
            holder.b.btnCardPrimary.setOnClickListener { r.onAction?.invoke() }
        }
    }
}
