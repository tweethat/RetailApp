package com.retailshop.voice.domain

import java.io.ByteArrayOutputStream

data class InvoiceLine(
    val name: String,
    val quantity: Double,
    val unit: String,
    val unitPrice: Double,
    val lineTotal: Double
)

data class InvoiceData(
    val shopName: String,
    val invoiceNo: String,
    val date: String,
    val title: String,
    val paymentMethod: String,
    val accountProvider: String = "",
    val counterpartyName: String = "",
    val cashierName: String = "",
    val status: String = "Approved",
    val lines: List<InvoiceLine> = emptyList(),
    val discount: Double = 0.0,
    val totalAmount: Double = 0.0,
    val notes: String = ""
)

object InvoiceFormatter {

    fun formatShareText(data: InvoiceData): String {
        val sb = StringBuilder()
        sb.append("*${data.shopName}*\n")
        sb.append("${data.title} • #${data.invoiceNo}\n")
        sb.append("Date: ${data.date} | Status: ${data.status}\n")
        if (data.counterpartyName.isNotBlank()) sb.append("Customer/Party: ${data.counterpartyName}\n")
        if (data.cashierName.isNotBlank()) sb.append("Staff: ${data.cashierName}\n")
        sb.append("--------------------------------\n")

        if (data.lines.isNotEmpty()) {
            for (line in data.lines) {
                sb.append("${line.name}\n")
                sb.append("  ${MoneyFormat.format(line.quantity)} ${line.unit} x ₦${MoneyFormat.format(line.unitPrice)} = ₦${MoneyFormat.format(line.lineTotal)}\n")
            }
        } else if (data.notes.isNotBlank()) {
            sb.append("${data.notes}\n")
        }

        sb.append("--------------------------------\n")
        if (data.discount > 0.0) {
            sb.append("Discount: -₦${MoneyFormat.format(data.discount)}\n")
        }
        sb.append("*TOTAL: ₦${MoneyFormat.format(data.totalAmount)}*\n")
        val payInfo = listOf(data.paymentMethod, data.accountProvider).filter { it.isNotBlank() }.joinToString(" - ")
        sb.append("Payment: $payInfo\n")
        sb.append("Thank you for your patronage!")
        return sb.toString()
    }

    /**
     * Generates standard ESC/POS command bytes compatible with generic 58mm (32 cols)
     * and 80mm (48 cols) Bluetooth/Wi-Fi thermal printers.
     */
    fun buildEscPosBytes(data: InvoiceData, paperCols: Int = 32): ByteArray {
        val cols = if (paperCols >= 48) 48 else 32
        val sep = "-".repeat(cols)
        val out = ByteArrayOutputStream()

        fun writeAscii(text: String) {
            val safe = text.replace("₦", "NGN ")
                .map { ch -> if (ch.code in 32..126 || ch == '\n') ch else ' ' }
                .joinToString("")
            out.write(safe.toByteArray(Charsets.US_ASCII))
        }
        fun cmd(vararg bytes: Int) {
            for (b in bytes) out.write(b)
        }
        fun lr(left: String, right: String): String {
            val maxLeft = (cols - right.length - 1).coerceAtLeast(1)
            val l = if (left.length > maxLeft) left.take(maxLeft) else left
            val spaces = (cols - l.length - right.length).coerceAtLeast(1)
            return l + " ".repeat(spaces) + right + "\n"
        }

        // ESC @ Initialize
        cmd(0x1B, 0x40)
        // Center + Bold
        cmd(0x1B, 0x61, 0x01)
        cmd(0x1B, 0x45, 0x01)
        writeAscii("${data.shopName}\n")
        cmd(0x1B, 0x45, 0x00)
        writeAscii("${data.title}\n")
        writeAscii("Invoice #${data.invoiceNo}\n")
        writeAscii("${data.date} [${data.status}]\n")

        // Left align
        cmd(0x1B, 0x61, 0x00)
        if (data.counterpartyName.isNotBlank()) writeAscii("Party: ${data.counterpartyName}\n")
        if (data.cashierName.isNotBlank()) writeAscii("Staff: ${data.cashierName}\n")
        writeAscii("$sep\n")

        if (data.lines.isNotEmpty()) {
            for (line in data.lines) {
                writeAscii("${line.name.take(cols)}\n")
                val left = " ${MoneyFormat.format(line.quantity)} ${line.unit} x ${MoneyFormat.format(line.unitPrice)}"
                val right = "NGN ${MoneyFormat.format(line.lineTotal)}"
                writeAscii(lr(left, right))
            }
        } else if (data.notes.isNotBlank()) {
            writeAscii("${data.notes}\n")
        }

        writeAscii("$sep\n")
        if (data.discount > 0.0) {
            writeAscii(lr("Discount", "-NGN ${MoneyFormat.format(data.discount)}"))
        }
        cmd(0x1B, 0x45, 0x01)
        writeAscii(lr("TOTAL", "NGN ${MoneyFormat.format(data.totalAmount)}"))
        cmd(0x1B, 0x45, 0x00)

        val payInfo = listOf(data.paymentMethod, data.accountProvider).filter { it.isNotBlank() }.joinToString(" ")
        writeAscii("Paid: $payInfo\n")
        cmd(0x1B, 0x61, 0x01)
        writeAscii("\nThank you for your patronage!\n")
        // Feed 4 lines & partial cut (GS V 66 0)
        cmd(0x1B, 0x64, 0x04)
        cmd(0x1D, 0x56, 0x42, 0x00)
        return out.toByteArray()
    }
}
