package com.retailshop.voice

import com.retailshop.voice.domain.InvoiceData
import com.retailshop.voice.domain.InvoiceFormatter
import com.retailshop.voice.domain.InvoiceLine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InvoiceFormatterTest {

    @Test
    fun shareTextKeepsNairaSymbolAndEscPosUsesAsciiNgn() {
        val invoice = InvoiceData(
            shopName = "Ayo Retail Store",
            invoiceNo = "TX-15",
            date = "2026-05-01",
            title = "SALES INVOICE",
            paymentMethod = "Bank/POS",
            accountProvider = "OPay POS",
            counterpartyName = "Walk-in",
            lines = listOf(InvoiceLine("Coke PET 50cl", 2.0, "Unit", 500.0, 1000.0)),
            totalAmount = 1000.0
        )

        val share = InvoiceFormatter.formatShareText(invoice)
        assertTrue(share.contains("₦1000"))
        assertTrue(share.contains("Ayo Retail Store"))

        val escPos = InvoiceFormatter.buildEscPosBytes(invoice, 32)
        val ascii = String(escPos, Charsets.US_ASCII)
        assertFalse(ascii.contains("₦"))
        assertTrue(ascii.contains("NGN 1000"))
        assertTrue(escPos.isNotEmpty())
    }
}
