package com.retailshop.voice

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.retailshop.voice.data.AuditLogEntity
import com.retailshop.voice.data.InvoicePrinterAndSharer
import com.retailshop.voice.data.SessionManager
import com.retailshop.voice.data.ShopRepository
import com.retailshop.voice.data.TransactionWithLines
import com.retailshop.voice.databinding.ActivityQueueBinding
import com.retailshop.voice.databinding.ItemLedgerTxBinding
import com.retailshop.voice.domain.MoneyFormat
import com.retailshop.voice.domain.UserRole
import com.retailshop.voice.domain.WorkflowStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class QueueActivity : AppCompatActivity() {

    private lateinit var binding: ActivityQueueBinding
    private lateinit var repository: ShopRepository
    private var currentMode: String = "PENDING"
    private var pendingExportWindows: Boolean = true
    private var shopName: String = "My Retail Shop"

    private val btPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            Toast.makeText(
                this,
                if (granted) "Bluetooth permission granted. Tap PRINT / SHARE again." else "Bluetooth permission denied.",
                Toast.LENGTH_SHORT
            ).show()
        }

    private val exportDocumentLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch {
                val csv = withContext(Dispatchers.IO) {
                    if (pendingExportWindows) repository.buildWindowsVoiceInboxCsv()
                    else repository.buildFullLedgerCsv()
                }
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray()) }
                }
                Toast.makeText(this@QueueActivity, "CSV exported successfully.", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (SessionManager.currentStaff == null) {
            finish()
            return
        }
        binding = ActivityQueueBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repository = ShopRepository(this)
        binding.queueRecycler.layoutManager = LinearLayoutManager(this)

        binding.btnFilterPending.setOnClickListener { currentMode = "PENDING"; loadItems() }
        binding.btnFilterApproved.setOnClickListener { currentMode = "APPROVED"; loadItems() }
        binding.btnFilterDeclined.setOnClickListener { currentMode = "DECLINED"; loadItems() }
        binding.btnFilterAll.setOnClickListener { currentMode = "ALL"; loadItems() }
        binding.btnFilterAudit.setOnClickListener { currentMode = "AUDIT"; loadItems() }

        binding.btnExportWindowsCsv.setOnClickListener {
            pendingExportWindows = true
            exportDocumentLauncher.launch("Voice_Inbox_Import.csv")
        }
        binding.btnExportFullCsv.setOnClickListener {
            pendingExportWindows = false
            exportDocumentLauncher.launch("RetailShop_Full_Ledger.csv")
        }

        val staff = SessionManager.currentStaff!!
        val role = UserRole.valueOf(staff.role)
        if (!role.canApproveOrRefund()) {
            binding.btnFilterAudit.visibility = View.GONE
            binding.btnExportFullCsv.visibility = View.GONE
        }

        loadItems()
    }

    private fun loadItems() {
        val staff = SessionManager.currentStaff ?: return
        val role = UserRole.valueOf(staff.role)
        val canApprove = role.canApproveOrRefund()

        lifecycleScope.launch {
            shopName = withContext(Dispatchers.IO) { repository.getShopSetup().businessName }
            if (currentMode == "AUDIT") {
                val logs = withContext(Dispatchers.IO) { repository.getRecentAuditLogs() }
                binding.queueHeader.text = "Audit History (${logs.size})"
                binding.emptyQueueText.visibility = if (logs.isEmpty()) View.VISIBLE else View.GONE
                binding.queueRecycler.adapter = AuditAdapter(logs)
                return@launch
            }

            val list = withContext(Dispatchers.IO) {
                when (currentMode) {
                    "PENDING" -> repository.getTransactionsByStatus(WorkflowStatus.PENDING)
                    "APPROVED" -> repository.getTransactionsByStatus(WorkflowStatus.APPROVED)
                    "DECLINED" -> repository.getTransactionsByStatus(WorkflowStatus.DECLINED)
                    else -> repository.getRecentTransactions(300)
                }
            }
            binding.queueHeader.text = "$currentMode Transactions (${list.size})"
            binding.emptyQueueText.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            binding.queueRecycler.adapter = TxAdapter(
                list,
                canApprove,
                onInvoice = { item ->
                    val data = InvoicePrinterAndSharer.fromTransaction(shopName, item)
                    InvoicePrinterAndSharer.showInvoiceDialog(this@QueueActivity, data) {
                        if (ContextCompat.checkSelfPermission(this@QueueActivity, Manifest.permission.BLUETOOTH_CONNECT) !=
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        }
                    }
                },
                onApprove = { txId ->
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) { repository.approveTransaction(staff, txId) }
                        loadItems()
                    }
                },
                onDecline = { txId ->
                    promptReason("Decline #$txId") { reason ->
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) { repository.declineTransaction(staff, txId, reason) }
                            loadItems()
                        }
                    }
                },
                onRefund = { txId ->
                    promptReason("Refund #$txId") { reason ->
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) { repository.refundTransaction(staff, txId, reason) }
                            loadItems()
                        }
                    }
                }
            )
        }
    }

    private fun promptReason(title: String, onSubmit: (String) -> Unit) {
        val input = EditText(this).apply { hint = "Enter reason" }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("CONFIRM") { _, _ ->
                onSubmit(input.text.toString().ifBlank { "Supervisor action" })
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private class TxAdapter(
        private val items: List<TransactionWithLines>,
        private val canApprove: Boolean,
        private val onInvoice: (TransactionWithLines) -> Unit,
        private val onApprove: (Long) -> Unit,
        private val onDecline: (Long) -> Unit,
        private val onRefund: (Long) -> Unit
    ) : RecyclerView.Adapter<TxAdapter.VH>() {

        class VH(val b: ItemLedgerTxBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemLedgerTxBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val tx = item.transaction
            holder.b.txTitle.text = "#${tx.id} • ${tx.commandType} • ₦${MoneyFormat.format(tx.totalAmount)}"
            holder.b.txStatusBadge.text = tx.status.uppercase()
            holder.b.txMeta.text = "${tx.date} | ${tx.paymentMethod} ${tx.accountProvider} | By: ${tx.createdByName}"

            val linesText = if (item.lines.isNotEmpty()) {
                item.lines.joinToString("\n") {
                    "• ${it.sku} ${it.productName}: ${MoneyFormat.format(it.quantity)} ${it.unitLabel} = ₦${MoneyFormat.format(it.lineTotal)}"
                }
            } else {
                "${tx.description} (Principal: ₦${MoneyFormat.format(tx.principalAmount)}, Fee: ₦${MoneyFormat.format(tx.feeCharged)})"
            }
            val noteLine = if (tx.statusNote.isNotBlank()) "\nNote: ${tx.statusNote}" else ""
            holder.b.txDetails.text = linesText + noteLine

            holder.b.txActionRow.visibility = View.VISIBLE
            holder.b.btnInvoiceTx.visibility = View.VISIBLE
            holder.b.btnApproveTx.visibility = if (canApprove && tx.status == "Pending") View.VISIBLE else View.GONE
            holder.b.btnDeclineTx.visibility = if (canApprove && tx.status == "Pending") View.VISIBLE else View.GONE
            holder.b.btnRefundTx.visibility = if (canApprove && tx.status == "Approved") View.VISIBLE else View.GONE

            holder.b.btnInvoiceTx.setOnClickListener { onInvoice(item) }
            holder.b.btnApproveTx.setOnClickListener { onApprove(tx.id) }
            holder.b.btnDeclineTx.setOnClickListener { onDecline(tx.id) }
            holder.b.btnRefundTx.setOnClickListener { onRefund(tx.id) }
        }
    }

    private class AuditAdapter(private val logs: List<AuditLogEntity>) :
        RecyclerView.Adapter<AuditAdapter.VH>() {

        private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

        class VH(val b: ItemLedgerTxBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemLedgerTxBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = logs.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val log = logs[position]
            holder.b.txTitle.text = "${log.action} • ${log.targetType} #${log.targetId}"
            holder.b.txStatusBadge.text = log.actorRole
            holder.b.txMeta.text = "${fmt.format(Date(log.timestamp))} | ${log.actorName}"
            holder.b.txDetails.text = log.summary
            holder.b.txActionRow.visibility = View.GONE
        }
    }
}
