package com.retailshop.voice.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.retailshop.voice.domain.InvoiceData
import com.retailshop.voice.domain.InvoiceFormatter
import com.retailshop.voice.domain.InvoiceLine
import com.retailshop.voice.domain.MoneyFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

object InvoicePrinterAndSharer {

    private const val PREFS_NAME = "printer_prefs"
    private const val KEY_BT_MAC = "bt_mac"
    private const val KEY_WIFI_IP = "wifi_ip"
    private const val KEY_WIFI_PORT = "wifi_port"
    private const val KEY_PAPER_COLS = "paper_cols"
    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    fun fromTransaction(shopName: String, item: TransactionWithLines): InvoiceData {
        val tx = item.transaction
        val title = when (tx.commandType) {
            "Sale" -> "SALES INVOICE"
            "Purchase" -> "PURCHASE RECEIPT"
            "Expense" -> "EXPENSE VOUCHER"
            else -> "POS / TRANSFER RECEIPT"
        }
        val lines = item.lines.map { l ->
            InvoiceLine(
                name = "${l.sku} ${l.productName}".trim(),
                quantity = l.quantity,
                unit = l.unitLabel,
                unitPrice = l.unitPriceOrCost,
                lineTotal = l.lineTotal
            )
        }
        val notes = if (lines.isEmpty()) {
            buildString {
                append(tx.description)
                if (tx.commandType == "POS / Transfer") {
                    append("\nPrincipal: ₦${MoneyFormat.format(tx.principalAmount)}")
                    append("\nFee: ₦${MoneyFormat.format(tx.feeCharged)}")
                    if (tx.posResultStatus.isNotBlank()) append(" (${tx.posResultStatus})")
                }
            }
        } else ""

        val total = if (tx.commandType == "POS / Transfer") tx.principalAmount + tx.feeCharged else tx.totalAmount
        return InvoiceData(
            shopName = shopName,
            invoiceNo = "TX-${tx.id}",
            date = tx.date,
            title = title,
            paymentMethod = tx.paymentMethod,
            accountProvider = tx.accountProvider,
            counterpartyName = tx.counterpartyRef,
            cashierName = tx.createdByName,
            status = tx.status,
            lines = lines,
            discount = tx.discountAmount,
            totalAmount = total,
            notes = notes
        )
    }

    fun fromSettlement(shopName: String, s: SettlementEntity): InvoiceData {
        val isReceipt = s.settlementType == "CUSTOMER_RECEIPT"
        return InvoiceData(
            shopName = shopName,
            invoiceNo = "SET-${s.id}",
            date = s.date,
            title = if (isReceipt) "DEBTOR PAYMENT RECEIPT" else "SUPPLIER PAYMENT VOUCHER",
            paymentMethod = s.paymentMethod,
            accountProvider = s.accountProvider,
            counterpartyName = s.counterpartyName,
            cashierName = s.createdByName,
            status = s.status,
            totalAmount = s.amount,
            notes = if (s.reference.isNotBlank()) "Reference: ${s.reference}" else "Account settlement"
        )
    }

    fun showInvoiceDialog(
        context: Context,
        data: InvoiceData,
        onNeedBluetoothPermission: () -> Unit
    ) {
        val preview = InvoiceFormatter.formatShareText(data)
        val options = arrayOf(
            "Print via Bluetooth POS Printer",
            "Print via Wi-Fi / LAN POS Printer",
            "Share PDF via WhatsApp",
            "Share Text via WhatsApp",
            "Share PDF via Email",
            "Share via Other Apps (PDF)",
            "Printer Settings (58mm / 80mm, IP)"
        )

        AlertDialog.Builder(context)
            .setTitle("${data.title} #${data.invoiceNo}")
            .setMessage(preview)
            .setPositiveButton("PRINT / SHARE") { _, _ ->
                AlertDialog.Builder(context)
                    .setTitle("Choose Action")
                    .setItems(options) { _, which ->
                        when (which) {
                            0 -> promptBluetoothPrint(context, data, onNeedBluetoothPermission)
                            1 -> promptWifiPrint(context, data)
                            2 -> sharePdf(context, data, "com.whatsapp")
                            3 -> shareText(context, data, "com.whatsapp")
                            4 -> shareEmailWithPdf(context, data)
                            5 -> sharePdf(context, data, null)
                            6 -> showPrinterSettingsDialog(context)
                        }
                    }
                    .show()
            }
            .setNegativeButton("CLOSE", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun promptBluetoothPrint(
        context: Context,
        data: InvoiceData,
        onNeedBluetoothPermission: () -> Unit
    ) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            onNeedBluetoothPermission()
            return
        }
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            Toast.makeText(context, "Enable Bluetooth first and pair your POS printer.", Toast.LENGTH_LONG).show()
            return
        }
        val paired = adapter.bondedDevices.orEmpty().toList()
        if (paired.isEmpty()) {
            Toast.makeText(context, "No paired Bluetooth printers found. Pair in Android Settings first.", Toast.LENGTH_LONG).show()
            return
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cols = prefs.getInt(KEY_PAPER_COLS, 32)
        val labels = paired.map { "${it.name ?: "Printer"} (${it.address})" }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle("Select Bluetooth Printer")
            .setItems(labels) { _, index ->
                val device = paired[index]
                prefs.edit().putString(KEY_BT_MAC, device.address).apply()
                val owner = context as? LifecycleOwner
                owner?.lifecycleScope?.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                            socket.use { s ->
                                s.connect()
                                s.outputStream.write(InvoiceFormatter.buildEscPosBytes(data, cols))
                                s.outputStream.flush()
                            }
                        }
                    }
                    Toast.makeText(
                        context,
                        result.fold(
                            onSuccess = { "Printed to ${device.name}." },
                            onFailure = { "Bluetooth print failed: ${it.message}" }
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .show()
    }

    private fun promptWifiPrint(context: Context, data: InvoiceData) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 16, 36, 8)
        }
        val ipIn = EditText(context).apply {
            hint = "Printer IP (e.g., 192.168.1.100)"
            setText(prefs.getString(KEY_WIFI_IP, "192.168.1.100"))
        }
        val portIn = EditText(context).apply {
            hint = "Port (default 9100)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt(KEY_WIFI_PORT, 9100).toString())
        }
        layout.addView(ipIn)
        layout.addView(portIn)

        AlertDialog.Builder(context)
            .setTitle("Wi-Fi / LAN POS Printer")
            .setView(layout)
            .setPositiveButton("PRINT") { _, _ ->
                val ip = ipIn.text.toString().trim()
                val port = portIn.text.toString().toIntOrNull() ?: 9100
                val cols = prefs.getInt(KEY_PAPER_COLS, 32)
                prefs.edit().putString(KEY_WIFI_IP, ip).putInt(KEY_WIFI_PORT, port).apply()
                val owner = context as? LifecycleOwner
                owner?.lifecycleScope?.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            Socket().use { socket ->
                                socket.connect(InetSocketAddress(ip, port), 4000)
                                socket.getOutputStream().write(InvoiceFormatter.buildEscPosBytes(data, cols))
                                socket.getOutputStream().flush()
                            }
                        }
                    }
                    Toast.makeText(
                        context,
                        result.fold(
                            onSuccess = { "Sent invoice to $ip:$port." },
                            onFailure = { "Wi-Fi print failed: ${it.message}" }
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun showPrinterSettingsDialog(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 16, 36, 8)
        }
        val paperSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, listOf("58mm (32 chars)", "80mm (48 chars)"))
            setSelection(if (prefs.getInt(KEY_PAPER_COLS, 32) >= 48) 1 else 0)
        }
        val ipIn = EditText(context).apply {
            hint = "Default Wi-Fi Printer IP"
            setText(prefs.getString(KEY_WIFI_IP, "192.168.1.100"))
        }
        val portIn = EditText(context).apply {
            hint = "Default Port (9100)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt(KEY_WIFI_PORT, 9100).toString())
        }
        layout.addView(TextView(context).apply { text = "Thermal Paper Width" })
        layout.addView(paperSpinner)
        layout.addView(ipIn)
        layout.addView(portIn)

        AlertDialog.Builder(context)
            .setTitle("Printer Settings")
            .setView(ScrollView(context).apply { addView(layout) })
            .setPositiveButton("SAVE") { _, _ ->
                val cols = if (paperSpinner.selectedItemPosition == 1) 48 else 32
                prefs.edit()
                    .putInt(KEY_PAPER_COLS, cols)
                    .putString(KEY_WIFI_IP, ipIn.text.toString().trim())
                    .putInt(KEY_WIFI_PORT, portIn.text.toString().toIntOrNull() ?: 9100)
                    .apply()
                Toast.makeText(context, "Printer settings saved.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    fun shareText(context: Context, data: InvoiceData, targetPackage: String? = null) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "${data.shopName} - ${data.title} #${data.invoiceNo}")
            putExtra(Intent.EXTRA_TEXT, InvoiceFormatter.formatShareText(data))
            if (targetPackage != null) setPackage(targetPackage)
        }
        try {
            if (targetPackage != null) context.startActivity(intent)
            else context.startActivity(Intent.createChooser(intent, "Share Invoice"))
        } catch (_: Exception) {
            intent.setPackage(null)
            context.startActivity(Intent.createChooser(intent, "Share Invoice"))
        }
    }

    fun sharePdf(context: Context, data: InvoiceData, targetPackage: String? = null) {
        val pdfFile = generatePdfFile(context, data)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pdfFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "${data.shopName} - ${data.title} #${data.invoiceNo}")
            putExtra(Intent.EXTRA_TEXT, InvoiceFormatter.formatShareText(data))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (targetPackage != null) setPackage(targetPackage)
        }
        try {
            if (targetPackage != null) context.startActivity(intent)
            else context.startActivity(Intent.createChooser(intent, "Share Invoice PDF"))
        } catch (_: Exception) {
            intent.setPackage(null)
            context.startActivity(Intent.createChooser(intent, "Share Invoice PDF"))
        }
    }

    fun shareEmailWithPdf(context: Context, data: InvoiceData) {
        val pdfFile = generatePdfFile(context, data)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pdfFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "message/rfc822"
            putExtra(Intent.EXTRA_SUBJECT, "${data.shopName} - ${data.title} #${data.invoiceNo}")
            putExtra(Intent.EXTRA_TEXT, InvoiceFormatter.formatShareText(data))
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Send Invoice via Email"))
    }

    fun generatePdfFile(context: Context, data: InvoiceData): File {
        val dir = File(context.cacheDir, "invoices").apply { mkdirs() }
        val file = File(dir, "Invoice_${data.invoiceNo.replace(Regex("[^A-Za-z0-9_-]"), "_")}.pdf")

        val doc = PdfDocument()
        val pageWidth = 420
        val lineCount = data.lines.size.coerceAtLeast(3)
        val pageHeight = (340 + lineCount * 28).coerceAtLeast(520)
        val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create()
        val page = doc.startPage(pageInfo)
        val canvas = page.canvas

        val titlePaint = Paint().apply {
            color = Color.BLACK
            textSize = 16f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val boldPaint = Paint().apply {
            color = Color.BLACK
            textSize = 11f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint().apply {
            color = Color.DKGRAY
            textSize = 10.5f
        }
        val linePaint = Paint().apply {
            color = Color.LTGRAY
            strokeWidth = 1f
        }

        var y = 32f
        canvas.drawText(data.shopName, 24f, y, titlePaint)
        y += 20f
        canvas.drawText("${data.title}  #${data.invoiceNo}", 24f, y, boldPaint)
        y += 16f
        canvas.drawText("Date: ${data.date}   |   Status: ${data.status}", 24f, y, bodyPaint)
        y += 14f
        if (data.counterpartyName.isNotBlank()) {
            canvas.drawText("Customer/Party: ${data.counterpartyName}", 24f, y, bodyPaint)
            y += 14f
        }
        if (data.cashierName.isNotBlank()) {
            canvas.drawText("Staff: ${data.cashierName}", 24f, y, bodyPaint)
            y += 14f
        }
        canvas.drawLine(24f, y, (pageWidth - 24).toFloat(), y, linePaint)
        y += 18f

        if (data.lines.isNotEmpty()) {
            for (l in data.lines) {
                canvas.drawText(l.name.take(48), 24f, y, boldPaint)
                y += 13f
                canvas.drawText(
                    "  ${MoneyFormat.format(l.quantity)} ${l.unit} x ₦${MoneyFormat.format(l.unitPrice)}",
                    24f, y, bodyPaint
                )
                canvas.drawText("₦${MoneyFormat.format(l.lineTotal)}", 310f, y, boldPaint)
                y += 16f
            }
        } else if (data.notes.isNotBlank()) {
            for (line in data.notes.split("\n")) {
                canvas.drawText(line.take(54), 24f, y, bodyPaint)
                y += 15f
            }
        }

        y += 4f
        canvas.drawLine(24f, y, (pageWidth - 24).toFloat(), y, linePaint)
        y += 18f
        if (data.discount > 0.0) {
            canvas.drawText("Discount: -₦${MoneyFormat.format(data.discount)}", 24f, y, bodyPaint)
            y += 16f
        }
        canvas.drawText("TOTAL: ₦${MoneyFormat.format(data.totalAmount)}", 24f, y, titlePaint)
        y += 18f
        val payInfo = listOf(data.paymentMethod, data.accountProvider).filter { it.isNotBlank() }.joinToString(" - ")
        canvas.drawText("Payment: $payInfo", 24f, y, bodyPaint)
        y += 24f
        canvas.drawText("Thank you for your patronage!", 24f, y, bodyPaint)

        doc.finishPage(page)
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
        return file
    }
}
