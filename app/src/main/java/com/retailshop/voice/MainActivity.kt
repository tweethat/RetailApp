// Android checkpoint v4.8.3.2 — catalogue conversion corrections and numeric-comma-safe multi-line parsing
package com.retailshop.voice

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.*
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.time.LocalDate
import java.util.Locale
import kotlin.math.min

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
    val aliases: List<String> = emptyList()
)

data class ParsedLineItem(
    val product: ShopProduct,
    val quantity: String,
    val spokenUnit: String = "",
    val sourceText: String = ""
)

data class Transaction(
    val date: String = LocalDate.now().toString(),
    val type: String = "",
    val sku: String = "",
    val description: String = "",
    val quantity: String = "",
    val amount: String = "",
    val totalAmount: String = "",
    val payment: String = "",
    val posType: String = "",
    val principal: String = "",
    val fee: String = "",
    val providerCharge: String = "",
    val account: String = "",
    val paymentChannel: String = "",
    val reference: String = "",
    val rawText: String = "",
    val status: String = "Approved"
) {
    fun csv(): String {
        return listOf(
            date, type, sku, description, quantity,
            amount, totalAmount, payment, posType, principal,
            fee, providerCharge, account, paymentChannel,
            reference, rawText, status
        ).joinToString(",") {
            "\"" + it.replace("\"", "\"\"") + "\""
        }
    }
}

class MainActivity :
    AppCompatActivity(),
    RecognitionListener {

    private lateinit var recognizer: SpeechRecognizer

    private lateinit var rawText: EditText
    private lateinit var parsedText: TextView
    private lateinit var statusText: TextView
    private lateinit var typeSpinner: Spinner
    private lateinit var productSelector: AutoCompleteTextView
    private lateinit var productMatch: TextView
    private lateinit var quantityInput: EditText
    private lateinit var amountInput: EditText
    private lateinit var paymentSpinner: Spinner

    private val products =
        mutableListOf<ShopProduct>()

    private var selectedProduct: ShopProduct? = null
    private var confirmedTransaction: Transaction? = null
    private var confirmedTransactions: List<Transaction> = emptyList()
    private var parsedLineItems: List<ParsedLineItem> = emptyList()
    private var multiLineUnresolvedChunks: List<String> = emptyList()
    private var listeningForQuantity = false
    private var accumulatedVoiceText = ""
    private var suppressConfirmationInvalidation = false
    private var explicitSalePriceOverride = false

    private val createCsvDocument =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument("text/csv")
        ) { uri: Uri? ->

            if (uri == null) {
                statusText.text = "Export cancelled."
                return@registerForActivityResult
            }

            val source = queueFile()

            if (!source.exists()) {
                statusText.text = "No transactions have been saved yet."
                return@registerForActivityResult
            }

            try {
                contentResolver.openOutputStream(uri)?.use { output ->
                    source.inputStream().use { input ->
                        input.copyTo(output)
                    }
                } ?: throw IllegalStateException("Could not open the selected save location.")

                statusText.text =
                    "EXPORTED: Voice Inbox CSV saved to the location you selected."

            } catch (e: Exception) {
                statusText.text = "EXPORT ERROR: ${e.message}"
            }
        }

    private val createPendingProductsDocument =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument("text/csv")
        ) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            val source = File(filesDir, "pending_products.csv")
            if (!source.exists()) {
                statusText.text = "No pending new products have been captured yet."
                return@registerForActivityResult
            }
            try {
                contentResolver.openOutputStream(uri)?.use { output ->
                    source.inputStream().use { input -> input.copyTo(output) }
                } ?: throw IllegalStateException("Could not open the selected save location.")
                statusText.text = "EXPORTED: Pending new-product requests saved for Windows/Excel validation."
            } catch (e: Exception) {
                statusText.text = "NEW PRODUCT EXPORT ERROR: ${e.message}"
            }
        }

    private val microphonePermission =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->

            if (granted) {
                startListening()
            } else {
                statusText.text =
                    "Microphone permission is required."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_main)

        rawText = findViewById(R.id.raw)
        parsedText = findViewById(R.id.parsed)
        statusText = findViewById(R.id.status)

        typeSpinner = findViewById(R.id.typeSpinner)
        productSelector = findViewById(R.id.productSelector)
        productMatch = findViewById(R.id.productMatch)
        quantityInput = findViewById(R.id.quantityInput)
        amountInput = findViewById(R.id.amountInput)
        paymentSpinner = findViewById(R.id.paymentSpinner)

        setupTransactionTypes()
        setupPaymentMethods()

        loadProductCatalogue()
        setupProductSelector()
        setupSpeechRecognizer()
        setupConfirmationInvalidation()

        findViewById<Button>(R.id.speakQuantity)
            .setOnClickListener {

                clearConfirmation()
                listeningForQuantity = true

                if (
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.RECORD_AUDIO
                    ) ==
                    PackageManager.PERMISSION_GRANTED
                ) {
                    startListening()
                } else {
                    microphonePermission.launch(
                        Manifest.permission.RECORD_AUDIO
                    )
                }

                statusText.text =
                    "Listening for quantity..."
            }

        val speakButton =
            findViewById<Button>(R.id.speak)

        speakButton.setOnClickListener {

            listeningForQuantity = false
            clearConfirmation()

            if (
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                startListening()
            } else {
                microphonePermission.launch(
                    Manifest.permission.RECORD_AUDIO
                )
            }
        }

        // Long-press Speak remains available as a shortcut.
        speakButton.setOnLongClickListener {
            resetCurrentCommand()
            true
        }

        // Add a visible CLEAR CURRENT button without requiring an XML/layout edit.
        // It clears only the unsaved working command; saved queue rows remain intact.
        val speakParent =
            speakButton.parent as? ViewGroup

        if (speakParent != null) {
            val clearCurrentButton =
                Button(this).apply {
                    text = "CLEAR CURRENT"
                    setOnClickListener {
                        resetCurrentCommand()
                    }
                }

            val insertAt =
                (speakParent.indexOfChild(speakButton) + 1)
                    .coerceAtMost(speakParent.childCount)

            speakParent.addView(
                clearCurrentButton,
                insertAt
            )
        }

        // v4.8.2: controlled new-product capture without assigning a permanent SKU.
        // Windows/Excel remains authoritative for duplicate validation and permanent SKU assignment.
        if (speakParent != null) {
            val addNewProductButton =
                Button(this).apply {
                    text = "ADD NEW PRODUCT"
                    setOnClickListener { showAddNewProductDialog() }
                }
            speakParent.addView(addNewProductButton)

            val exportNewProductsButton =
                Button(this).apply {
                    text = "EXPORT NEW PRODUCTS"
                    setOnClickListener { exportPendingProducts() }
                }
            speakParent.addView(exportNewProductsButton)
        }

        findViewById<Button>(R.id.parse)
            .setOnClickListener {

                clearConfirmation()
                interpretCommand(
                    rawText.text.toString()
                )
            }

        findViewById<Button>(R.id.confirm)
            .setOnClickListener {
                confirmTransaction()
            }

        findViewById<Button>(R.id.save)
            .setOnClickListener {
                saveConfirmedTransaction()
            }

        findViewById<Button>(R.id.export)
            .setOnClickListener {
                exportCsv()
            }
    }

    private fun invalidateConfirmationAfterManualEdit() {
        if (!suppressConfirmationInvalidation && (confirmedTransaction != null || confirmedTransactions.isNotEmpty())) {
            confirmedTransaction = null
            confirmedTransactions = emptyList()
            statusText.text =
                "CHANGED AFTER CONFIRMATION: Review and confirm the transaction again."
        }
    }

    private fun setupConfirmationInvalidation() {
        val quantityWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                invalidateConfirmationAfterManualEdit()
            }
            override fun afterTextChanged(s: Editable?) {}
        }

        val amountWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!suppressConfirmationInvalidation) {
                    explicitSalePriceOverride = true
                }
                invalidateConfirmationAfterManualEdit()
            }
            override fun afterTextChanged(s: Editable?) {}
        }

        quantityInput.addTextChangedListener(quantityWatcher)
        amountInput.addTextChangedListener(amountWatcher)

        fun invalidatingSpinnerListener(): AdapterView.OnItemSelectedListener {
            return object : AdapterView.OnItemSelectedListener {
                private var firstSelection = true

                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    if (firstSelection) {
                        firstSelection = false
                    } else {
                        invalidateConfirmationAfterManualEdit()
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {
                    // No action required.
                }
            }
        }

        paymentSpinner.onItemSelectedListener =
            invalidatingSpinnerListener()

        typeSpinner.onItemSelectedListener =
            invalidatingSpinnerListener()
    }

    /*
     * -----------------------------
     * CATALOGUE
     * -----------------------------
     */

    private fun loadProductCatalogue() {

        products.clear()

        try {

            assets.open(
                "products_v18_android_catalog.csv"
            ).bufferedReader().useLines { lines ->

                lines.drop(1).forEach { line ->

                    val fields =
                        parseCsvLine(line)

                    if (fields.size >= 13) {

                        val aliases =
                            fields[12]
                                .split("|")
                                .map { it.trim() }
                                .filter { it.isNotBlank() }

                        products.add(
                            ShopProduct(
                                sku = fields[0].trim(),
                                name = fields[1].trim(),
                                category = fields[2].trim(),
                                subcategory = fields[3].trim(),
                                brand = fields[4].trim(),
                                size = fields[5].trim(),
                                saleUnit = fields[6].trim(),
                                unitCost = fields[7].trim(),
                                sellPrice = fields[8].trim(),
                                baseStockUnit = fields[9].trim(),
                                unitsPerPack = fields[10].trim(),
                                parentSku = fields[11].trim(),
                                aliases = aliases
                            )
                        )
                    }
                }
            }

            statusText.text =
                "${products.size} shop products loaded."

        } catch (e: Exception) {

            statusText.text =
                "CATALOGUE ERROR: ${e.message}"
        }
    }

    /*
     * Simple CSV parser that respects quoted fields.
     */
    private fun parseCsvLine(
        line: String
    ): List<String> {

        val result =
            mutableListOf<String>()

        val current =
            StringBuilder()

        var insideQuotes = false
        var i = 0

        while (i < line.length) {

            val c = line[i]

            when {

                c == '"' &&
                insideQuotes &&
                i + 1 < line.length &&
                line[i + 1] == '"' -> {

                    current.append('"')
                    i++
                }

                c == '"' -> {
                    insideQuotes = !insideQuotes
                }

                c == ',' &&
                !insideQuotes -> {

                    result.add(
                        current.toString()
                    )

                    current.clear()
                }

                else -> {
                    current.append(c)
                }
            }

            i++
        }

        result.add(
            current.toString()
        )

        return result
    }

    private fun setProductSelectorChoices(candidates: List<ShopProduct>) {
        val productNames = candidates.map {
            "${it.name} ${it.size} ${it.saleUnit} — ${it.sku}"
                .replace(Regex("\\s+"), " ")
                .trim()
        }
        productSelector.setAdapter(
            ArrayAdapter(
                this,
                android.R.layout.simple_dropdown_item_1line,
                productNames
            )
        )
    }

    private fun setupProductSelector() {

        setProductSelectorChoices(products)

        productSelector.threshold = 0

        productSelector.setOnClickListener {
            productSelector.showDropDown()
        }

        productSelector.setOnFocusChangeListener {
                _, hasFocus ->

            if (hasFocus) {
                productSelector.showDropDown()
            }
        }

        productSelector.setOnItemClickListener {
                parent, _, position, _ ->

            val selectedText =
                parent
                    .getItemAtPosition(position)
                    .toString()

            val sku =
                selectedText
                    .substringAfterLast("—")
                    .trim()

            selectedProduct =
                products.firstOrNull {
                    it.sku.equals(
                        sku,
                        ignoreCase = true
                    )
                }

            val hadConfirmation = confirmedTransaction != null
            updateProductDisplay()
            clearConfirmation()
            if (hadConfirmation) {
                statusText.text =
                    "CHANGED AFTER CONFIRMATION: Review and confirm the transaction again."
            }
        }
    }

    /*
     * -----------------------------
     * TRANSACTION OPTIONS
     * -----------------------------
     */

    private fun setupTransactionTypes() {

        val types = listOf(
            "Sale",
            "Purchase",
            "Expense",
            "POS / Transfer"
        )

        typeSpinner.adapter =
            ArrayAdapter(
                this,
                android.R.layout
                    .simple_spinner_dropdown_item,
                types
            )
    }

    private fun setupPaymentMethods() {

        val methods = listOf(
            "Cash",
            "Bank/POS",
            "Credit"
        )

        paymentSpinner.adapter =
            ArrayAdapter(
                this,
                android.R.layout
                    .simple_spinner_dropdown_item,
                methods
            )
    }

    /*
     * -----------------------------
     * SPEECH RECOGNITION
     * -----------------------------
     */

    private fun setupSpeechRecognizer() {

        val modeText: TextView =
            findViewById(R.id.mode)

        val offlineAvailable =
            SpeechRecognizer
                .isOnDeviceRecognitionAvailable(this)

        modeText.text =
            if (offlineAvailable) {
                "Retail Voice — Offline recognizer available"
            } else {
                "Retail Voice — System recognizer"
            }

        recognizer =
            if (offlineAvailable) {
                SpeechRecognizer
                    .createOnDeviceSpeechRecognizer(this)
            } else {
                SpeechRecognizer
                    .createSpeechRecognizer(this)
            }

        recognizer.setRecognitionListener(this)
    }

    private fun startListening() {

        val intent =
            Intent(
                RecognizerIntent.ACTION_RECOGNIZE_SPEECH
            ).apply {

                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent
                        .LANGUAGE_MODEL_FREE_FORM
                )

                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE,
                    Locale.getDefault()
                        .toLanguageTag()
                )

                putExtra(
                    RecognizerIntent.EXTRA_PARTIAL_RESULTS,
                    true
                )

                putExtra(
                    RecognizerIntent.EXTRA_PREFER_OFFLINE,
                    true
                )
            }

        recognizer.startListening(intent)

        statusText.text =
            if (listeningForQuantity) {
                "Listening for quantity..."
            } else {
                "Listening for transaction..."
            }
    }

    /*
     * -----------------------------
     * SPEECH NORMALISATION
     * -----------------------------
     */

    private fun normalizeSpeech(
        original: String
    ): String {

        var text =
            original
                .lowercase(Locale.getDefault())
                // Preserve spoken/displayed thousands such as 20,000 before
                // commas are otherwise treated as punctuation.
                .replace(Regex("""(?<=\d),(?=\d{3}\b)"""), "")
                .replace(",", " ")
                .replace(".", " ")
                .replace("-", " ")
                .replace("/", " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        text = text
            // Android speech corrections observed during shop testing.
            // Keep these context-aware so ordinary words such as "sale"
            // are not globally rewritten.
            .replace(Regex("""^cell\s+"""), "sell ")
            .replace(Regex("""\b(cook|cookie|cookies)\b"""), "coke ")
            // Speech recognizers often hear cigarette "pack" as "park".
            // Restrict this correction to known cigarette-brand context.
            .replace(
                Regex("""\b(rothman(?:s|'s)?|oris(?: red| choco)?|edge|rothmans london|benson(?: & hedges)?|benson & hedges switch|chesterfield|aspen)\s+park\b""")
            ) { match ->
                match.value.replace(Regex("""park\b"""), "pack")
            }
            .replace(Regex("""\b(35|40|50|60|75)\s+(sale|seal|cell)\b"""), "$1cl")
            // POS corrections observed during live shop testing.
            .replace(Regex("""\bprinciple\b"""), "principal")
            // More POS recognition variants observed during live testing.
            .replace(Regex("""^pierce\s+(?=withdrawal|withdraw|cashback|cash back|deposit)"""), "pos ")
            .replace(Regex("""\bfree\s+(?=\d)"""), "fee ")
            .replace(Regex("""^private\s+(withdrawal|withdraw|cashback|cash back|deposit)\b"""), "pos $1")
            .replace(Regex("""\bft\s+(?=\d)"""), "fee ")
            .replace("fifty c l", "50cl")
            .replace("fifty cl", "50cl")
            .replace("50 c l", "50cl")
            .replace("50 cl", "50cl")

            .replace("sixty c l", "60cl")
            .replace("sixty cl", "60cl")
            .replace("60 c l", "60cl")
            .replace("60 cl", "60cl")

            .replace("seventy five c l", "75cl")
            .replace("seventy five cl", "75cl")
            .replace("75 c l", "75cl")
            .replace("75 cl", "75cl")

            .replace("seven up", "7up")
            .replace("7 up", "7up")

        return text
    }

    private fun wordToNumber(
        word: String
    ): String {

        return when (
            word.lowercase(Locale.getDefault())
        ) {
            "one", "a", "an", "won" -> "1"
            "two", "to", "too" -> "2"
            "three", "tree" -> "3"
            "four", "for" -> "4"
            "five" -> "5"
            "six" -> "6"
            "seven" -> "7"
            "eight", "ate" -> "8"
            "nine" -> "9"
            "ten" -> "10"
            "eleven" -> "11"
            "twelve" -> "12"
            "thirteen" -> "13"
            "fourteen" -> "14"
            "fifteen" -> "15"
            "sixteen" -> "16"
            "seventeen" -> "17"
            "eighteen" -> "18"
            "nineteen" -> "19"
            "twenty" -> "20"
            "half" -> "0.5"
            else -> word
        }
    }

    private fun parseSpokenQuantity(
        original: String
    ): String {

        val text =
            original
                .lowercase(Locale.getDefault())
                .trim()
                .replace(
                    Regex("[^a-z0-9.]"),
                    " "
                )
                .replace(
                    Regex("\\s+"),
                    " "
                )

        Regex("""\b\d+(?:\.\d+)?\b""")
            .find(text)
            ?.value
            ?.let {
                return it
            }

        for (word in text.split(" ")) {

            val converted =
                wordToNumber(word)

            if (
                converted.matches(
                    Regex("""\d+(?:\.\d+)?""")
                )
            ) {
                return converted
            }
        }

        return ""
    }

    private fun extractQuantity(
        original: String,
        product: ShopProduct? = null
    ): String {
        val text = normalizeSpeech(original)

        // Explicit qty always wins.
        Regex("""\b(?:quantity|qty)\s+([a-z]+|\d+(?:\.\d+)?)\b""")
            .findAll(text).toList().asReversed().forEach { match ->
                val converted = wordToNumber(match.groupValues[1])
                if (converted.matches(Regex("""\d+(?:\.\d+)?"""))) return converted
            }

        // Remove values that are clearly prices/costs/amounts, sizes or denominations.
        var candidateText = text
            .replace(Regex("""\b(?:price|cost|amount|fee|principal|charge)\s+(?:naira\s+)?[\d,]+(?:\.\d+)?\b"""), " ")
            .replace(Regex("""\b\d+(?:\.\d+)?\s*(?:cl|ml|l|g|kg)\b"""), " ")

        // Recharge-voucher denomination belongs to the SKU, not quantity.
        if (product?.subcategory?.contains("Recharge Paper Voucher", ignoreCase = true) == true) {
            product.size.filter { it.isDigit() }.takeIf { it.isNotBlank() }?.let { denomination ->
                candidateText = candidateText.replace(Regex("""(?<!\d)$denomination(?!\d)"""), " ")
            }
        }

        val words = candidateText.split(Regex("""\s+""")).filter { it.isNotBlank() }
        val numberWords = setOf("one","won","two","to","too","three","tree","four","for","five","six","seven","eight","ate","nine","ten","eleven","twelve","thirteen","fourteen","fifteen","sixteen","seventeen","eighteen","nineteen","twenty","half")

        // Prefer a number next to a product/package phrase. This supports
        // "two coke", "coke two", "one pack", and recognizer homophones.
        for ((index, word) in words.withIndex()) {
            val clean = word.replace(",", "")
            val converted = wordToNumber(clean)
            val numeric = converted.matches(Regex("""\d+(?:\.\d+)?"""))
            if (!numeric || (clean !in numberWords && !clean.matches(Regex("""\d+(?:\.\d+)?""")))) continue

            val previous = words.getOrNull(index - 1).orEmpty()
            val next = words.getOrNull(index + 1).orEmpty()
            if (previous in setOf("price","cost","amount","fee","principal","charge")) continue
            if (next.matches(Regex("""(?:cl|ml|l|g|kg)"""))) continue
            return converted
        }

        return ""
    }

    private fun extractNumberAfter(
        text: String,
        vararg labels: String
    ): String {

        for (label in labels) {

            val match =
                Regex(
                    """\b${Regex.escape(label)}\s+(?:naira\s+)?([a-z]+|[\d,]+(?:\.\d+)?)\b"""
                ).find(text)

            if (match != null) {

                return wordToNumber(
                    match.groupValues[1]
                        .replace(",", "")
                )
            }
        }

        return ""
    }

    private fun extractExpenseDescription(
        speech: String
    ): String {

        val text = normalizeSpeech(speech)

        val match =
            Regex(
                """\b(?:expense|spent)\s+(.+?)(?=\s+(?:amount|price|cost)\b|$)"""
            ).find(text)

        val captured = match
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.getDefault())
                else it.toString()
            }
            .orEmpty()

        if (captured.isNotBlank()) return captured
        if (Regex("""\btransport(?:ation)?\b""").containsMatchIn(text)) return "Transport"
        return ""
    }

    private fun detectPosType(
        speech: String
    ): String {

        val text = normalizeSpeech(speech)

        return when {
            text.contains("cashback") ||
            text.contains("cash back") ->
                "Cash Back"

            text.contains("withdrawal") ||
            text.contains("withdraw") ||
            text.contains("we draw") ->
                "Withdrawal"

            text.contains("deposit") ->
                "Cash Deposit / Instant Transfer"

            text.contains("transfer") ->
                "Transfer"

            else -> ""
        }
    }

    private fun extractPosPrincipal(
        speech: String
    ): String {

        val text = normalizeSpeech(speech)

        // Accumulated speech may contain interim recognizer guesses such as
        // "principal 20, principal 20,000". Always prefer the LAST principal.
        val principalMatches =
            Regex(
                """\b(?:principal|principle)\s+(?:naira\s+)?([\d,]+(?:\.\d+)?)\b"""
            ).findAll(text).toList()

        if (principalMatches.isNotEmpty()) {
            return principalMatches
                .last()
                .groupValues[1]
                .replace(",", "")
        }

        // Incoming/outgoing transfer commands do not have to say "principal".
        // Several interim amounts can occur; use the last amount heard before
        // the provider/account words.
        val transferTail =
            Regex(
                """(?:incoming transfer|outgoing transfer|receive transfer|received transfer|send transfer|sent transfer)(.*)"""
            )
                .find(text)
                ?.groupValues
                ?.getOrNull(1)
                .orEmpty()

        val amounts =
            Regex("""\b[\d,]+(?:\.\d+)?\b""")
                .findAll(transferTail)
                .map { it.value.replace(",", "") }
                .toList()

        if (amounts.isNotEmpty()) {
            return amounts.last()
        }

        // Natural POS cash-service commands often omit the word "principal",
        // e.g. "Kuda POS withdrawal 20000 fee 400".
        // Take the first numeric amount after the POS action, but stop before
        // fee/provider-charge wording so the customer fee is never mistaken
        // for the principal.
        val posActionTail =
            Regex(
                """(?:withdrawal|withdraw|we draw|cashback|cash back|cash deposit|instant transfer)(.*)"""
            )
                .find(text)
                ?.groupValues
                ?.getOrNull(1)
                .orEmpty()
                .split(
                    Regex(
                        """\b(?:fee|provider\s+charge|charge)\b"""
                    ),
                    limit = 2
                )
                .firstOrNull()
                .orEmpty()

        return Regex("""\b[\d,]+(?:\.\d+)?\b""")
            .find(posActionTail)
            ?.value
            ?.replace(",", "")
            ?: ""
    }

    private fun extractPosFee(
        speech: String
    ): String {
        val text = normalizeSpeech(speech)

        extractNumberAfter(text, "fee").let {
            if (it.isNotBlank()) return it
        }

        // Speech recognizers sometimes compress "fee 300" into "v300".
        return Regex("""\bv\s*([\d,]+(?:\.\d+)?)\b""")
            .find(text)
            ?.groupValues
            ?.getOrNull(1)
            ?.replace(",", "")
            ?: ""
    }

    private fun extractProviderCharge(
        speech: String
    ): String {

        val text = normalizeSpeech(speech)

        return Regex(
            """\bprovider\s+charge\s+(?:naira\s+)?([\d,]+(?:\.\d+)?)\b"""
        ).find(text)
            ?.groupValues
            ?.getOrNull(1)
            ?.replace(",", "")
            ?: ""
    }


    private fun detectAccount(
        speech: String
    ): String {

        val text = normalizeSpeech(speech)

        return when {
            text.contains("palmpay") ||
            text.contains("palm pay") ||
            text.contains("pompeii") ||
            text.contains("pompey") ||
            text.contains("pompe") ||
            text.contains("pompay") ||
            text.contains("pound pee") ||
            text.contains("pumpy") ->
                "PalmPay POS"

            text.contains("opay") ||
            text.contains("o pay") ||
            text.contains("open") ||
            text.contains("opie") ||
            text.contains("ope") ||
            Regex("""\btransfer\s+to\s+op\b""").containsMatchIn(text) ||
            Regex("""\b(?:account|provider|terminal)\s+op\b""").containsMatchIn(text) ->
                "OPay POS"

            text.contains("warpspeed") ||
            text.contains("warp speed") ||
            text.contains("wap speed") ||
            text.contains("wapspeed") ||
            text.contains("moniepoint") ||
            text.contains("monie point") ||
            text.contains("moneypoint") ||
            text.contains("money point") ||
            text.contains("monu point") ||
            text.contains("monu points") ->
                "Warpspeed/Moniepoint"

            text.contains("kuda pos") ||
            text.contains("cuda pos") ->
                "Kuda POS"

            text.contains("kuda") ||
            text.contains("cuda") ->
                if (detectTransactionType(text) == "POS / Transfer") {
                    "Kuda POS"
                } else {
                    "Kuda Shop Account"
                }

            else -> ""
        }
    }

    private fun detectPaymentChannel(
        speech: String
    ): String {

        val text = normalizeSpeech(speech)

        return when {
            text.contains("card swipe") ||
            text.contains("cat swipe") ||
            text.contains("swipe card") ||
            text.contains("swipe") ->
                "Card Swipe"

            text.contains("incoming transfer") ||
            text.contains("receive transfer") ||
            text.contains("received transfer") ||
            text.contains("customer transfer") ->
                "Incoming Transfer"

            text.contains("outgoing transfer") ||
            text.contains("send transfer") ||
            text.contains("sent transfer") ||
            (
                (detectTransactionType(text) == "Purchase" ||
                 detectTransactionType(text) == "Expense") &&
                text.contains("transfer")
            ) ||
            (
                detectTransactionType(text) == "POS / Transfer" &&
                (
                    detectPosType(text) == "Withdrawal" ||
                    detectPosType(text) == "Cash Deposit / Instant Transfer"
                )
            ) ->
                "Outgoing Transfer"

            // For ordinary customer sales paid by transfer, treat the
            // destination as an incoming transfer to the named shop account.
            (
                detectTransactionType(text) == "Sale" &&
                text.contains("transfer")
            ) ->
                "Incoming Transfer"

            else -> ""
        }
    }

    /*
     * -----------------------------
     * PRODUCT MATCHING
     * -----------------------------
     */

    private fun productFamilyHint(speech: String): String {
        val text = normalizeSpeech(speech)
        if (Regex("""\boral\s*b\b.*\btoothpaste\b""").containsMatchIn(text)) return "oral b toothpaste"
        if (Regex("""\bpocket\s+perfume\b""").containsMatchIn(text)) return "pocket perfume"
        val families = listOf(
            "toothpaste", "chin chin", "blackwood",
            "bread", "cigarette", "sachet water", "pure water"
        )
        return families.firstOrNull { text.contains(it) }.orEmpty()
    }

    private fun findProduct(
        speech: String
    ): ShopProduct? {

        if (products.isEmpty()) {
            return null
        }

        val text =
            normalizeSpeech(speech)

        /*
         * 1. Exact SKU spoken or typed.
         */
        products.firstOrNull {
            text.contains(
                it.sku.lowercase()
            )
        }?.let {
            return it
        }

        /*
         * 2. Cigarette brand + pack/unit resolver. Runs before generic matching.
         */
        val cigarettePack = Regex("""\b(pack|park|spark)\b""").containsMatchIn(text)
        val cigaretteUnit = Regex("""\b(stick|sticks|piece|pieces|unit|units)\b""").containsMatchIn(text)
        fun cigaretteSku(unitSku: String, packSku: String): ShopProduct? {
            val target = if (cigarettePack) packSku else if (cigaretteUnit) unitSku else return null
            return products.firstOrNull { it.sku.equals(target, ignoreCase = true) }
        }
        when {
            Regex("""\b(rotman|rothman|rothmans|rothman's|romantics|romance|ruffman)\b""").containsMatchIn(text) ->
                cigaretteSku("CG001", "CG002")?.let { return it }
            Regex("""\boris\s+red\b|\bor\s+is\s+red\b|\borris\s+red\b""").containsMatchIn(text) ->
                cigaretteSku("CG003", "CG004")?.let { return it }
            Regex("""\boris\s+choco\b|\bor\s+is\s+choco\b|\borris\s+choco\b""").containsMatchIn(text) ->
                cigaretteSku("CG005", "CG006")?.let { return it }
            Regex("""\bedge\b""").containsMatchIn(text) ->
                cigaretteSku("CG007", "CG008")?.let { return it }
            Regex("""\brothmans\s+london\b|\brothman\s+london\b|\brotman\s+london\b""").containsMatchIn(text) ->
                cigaretteSku("CG009", "CG010")?.let { return it }
            Regex("""\bbenson(?:\s*&?\s*hedges)?\s+switch\b""").containsMatchIn(text) ->
                cigaretteSku("CG013", "CG014")?.let { return it }
            Regex("""\bbenson(?:\s*&?\s*hedges)?\b""").containsMatchIn(text) ->
                cigaretteSku("CG011", "CG012")?.let { return it }
            Regex("""\baspen\b|\baspirin\b""").containsMatchIn(text) ->
                cigaretteSku("CG058", "CG059")?.let { return it }
        }

        // Hard product-family discriminators run before generic aliases.
        fun sku(id: String): ShopProduct? = products.firstOrNull { it.sku.equals(id, ignoreCase = true) }
        when {
            // Explicit product family/size words are hard constraints, never soft fuzzy hints.
            Regex("""\bcoke\b.*\b35cl\b|\b35cl\b.*\bcoke\b""").containsMatchIn(text) ->
                products.firstOrNull { it.brand.equals("Coke", true) && it.size.equals("35cl", true) }?.let { return it }
            Regex("""\bcoke\b.*\b50cl\b|\b50cl\b.*\bcoke\b""").containsMatchIn(text) ->
                products.firstOrNull { it.brand.equals("Coke", true) && it.size.equals("50cl", true) }?.let { return it }
            Regex("""\boral\s*b\b.*\btoothpaste\b""").containsMatchIn(text) &&
                !Regex("""\b(medium|big|large|sachet)\b""").containsMatchIn(text) -> return null
            Regex("""\bpocket\s+perfume\b""").containsMatchIn(text) -> {
                val matches = products.filter {
                    it.subcategory.contains("perfume", true) ||
                    it.name.contains("perfume", true) ||
                    it.aliases.any { alias -> alias.contains("perfume", true) }
                }
                if (matches.size == 1) return matches.first()
                return null
            }
            Regex("""\bchin\s+chin\b""").containsMatchIn(text) -> return null
            Regex("""\bcway\b.*\brefill\b|\brefill\b.*\bcway\b|^\s*(?:one|two|three|four|five|\d+)?\s*refill\s*$""").containsMatchIn(text) -> sku("DW002")?.let { return it }
            Regex("""\bviju\b.*\b(choco|chocolate)\b""").containsMatchIn(text) -> sku("DW029")?.let { return it }
            Regex("""\bmalta\s+guinness\b""").containsMatchIn(text) -> sku("DW020")?.let { return it }
            Regex("""\boral\s*b\b.*\bmedium\b""").containsMatchIn(text) -> sku("CH062")?.let { return it }
            Regex("""\boral\s*b\b.*\bbig\b""").containsMatchIn(text) -> sku("CH065")?.let { return it }
            Regex("""\bcolgate\b.*\bsachet""").containsMatchIn(text) -> sku("CH058")?.let { return it }
            Regex("""\bcolgate\b.*\bmedium\b""").containsMatchIn(text) -> sku("CH061")?.let { return it }
            Regex("""\bsweet\s+me\b.*\bmedium\b""").containsMatchIn(text) -> sku("RS002")?.let { return it }
            Regex("""\bsachet\s+water\b|\bpure\s+water\b""").containsMatchIn(text) -> {
                if (Regex("""\bcold\b""").containsMatchIn(text)) sku("DW065")?.let { return it }
                else sku("DW066")?.let { return it }
            }
            Regex("""\bnutri\s*choco\b|\bnutrichoco\b""").containsMatchIn(text) ->
                products.firstOrNull { it.name.contains("nutrichoco", true) || it.aliases.any { a -> a.contains("nutrichoco", true) } }?.let { return it }
            Regex("""\bblackwood\b""").containsMatchIn(text) ->
                products.firstOrNull {
                    (it.name.contains("blackwood", true) || it.brand.contains("blackwood", true) || it.aliases.any { a -> a.contains("blackwood", true) }) &&
                    (!text.contains("pet") || it.name.contains("pet", true) || it.subcategory.contains("pet", true) || it.aliases.any { a -> a.contains("pet", true) })
                }?.let { return it }
            // Explicit Origin sizes/variants are hard constraints. Never substitute a different known Origin item.
            Regex("""\b(?:origin|orijin)\b.*\b50cl\b|\b50cl\b.*\b(?:origin|orijin)\b""").containsMatchIn(text) ->
                products.firstOrNull {
                    (it.name.contains("origin", true) || it.name.contains("orijin", true) || it.brand.contains("origin", true) || it.brand.contains("orijin", true)) &&
                    it.size.equals("50cl", true)
                }?.let { return it } ?: return null
            Regex("""\borigin\b.*\bpet\b|\borijin\b.*\bpet\b""").containsMatchIn(text) -> sku("DW039")?.let { return it }
            Regex("""\borigin\b.*\b75cl\b|\borigin\b.*\bglass\b|\borijin\b.*\b75cl\b|\borijin\b.*\bglass\b""").containsMatchIn(text) -> sku("DW038")?.let { return it }
        }

        // Recharge voucher: network + denomination is a hard SKU discriminator.
        val voucherMap = mapOf(
            "glo" to mapOf("100" to "EI001", "200" to "EI002", "500" to "EI003", "1000" to "EI004"),
            "mtn" to mapOf("100" to "EI005", "200" to "EI006", "500" to "EI007", "1000" to "EI008"),
            "airtel" to mapOf("100" to "EI009", "200" to "EI010", "500" to "EI011", "1000" to "EI012")
        )
        for ((network, denominations) in voucherMap) {
            if (Regex("""\b$network\b""").containsMatchIn(text)) {
                for ((denomination, id) in denominations) {
                    if (Regex("""(?<!\d)$denomination(?!\d)""").containsMatchIn(text)) sku(id)?.let { return it }
                }
            }
        }

        /*
         * 3. Exact catalogue aliases. Prefer the MOST SPECIFIC matching
         * phrase instead of the first generic brand hit. This prevents
         * "Viju choco" -> Viju Wheat and "refill Cway" -> Cway Water.
         */
        var exactProduct: ShopProduct? = null
        var exactLength = 0
        for (product in products) {
            val searchable = buildList {
                add(product.name)
                add("${product.brand} ${product.size}")
                add("${product.name} ${product.size}")
                addAll(product.aliases)
            }
            for (candidate in searchable) {
                val normalized = normalizeSpeech(candidate)
                if (normalized.length >= 3 && text.contains(normalized) && normalized.length > exactLength) {
                    exactProduct = product
                    exactLength = normalized.length
                }
            }
        }
        if (exactProduct != null) return exactProduct

        // A bare brand is safe only when that brand maps to exactly one SKU.
        val brandMatches = products.filter { product ->
            val brand = normalizeSpeech(product.brand)
            brand.length >= 3 && Regex("""\b${Regex.escape(brand)}\b""").containsMatchIn(text)
        }
        if (brandMatches.size == 1) return brandMatches.first()

        // Shop default established by testing: bare Colgate means the sachet SKU;
        // an explicit medium request is handled by the hard discriminator above.
        if (Regex("""\bcolgate\b""").containsMatchIn(text)) sku("CH058")?.let { return it }

        /*
         * 3. Known Android recognizer correction.
         *
         * Our Android 12 test repeatedly heard
         * "Coke" as "cook".
         *
         * Still requires user confirmation.
         */
        if (
            (
                text.contains("cook") ||
                text.contains("cookie") ||
                text.contains("cookies")
            ) &&
            text.contains("50cl")
        ) {

            products.firstOrNull {
                it.brand.equals(
                    "Coke",
                    ignoreCase = true
                ) &&
                it.size.equals(
                    "50cl",
                    ignoreCase = true
                )
            }?.let {
                return it
            }
        }

        /*
         * 4. Common sweets recognizer aliases.
         */
        if (
            Regex("""\btum\s+tum\b""").containsMatchIn(text) ||
            Regex("""\btell\s+tomtom\b""").containsMatchIn(text) ||
            Regex("""\bcell\s+tomtom\b""").containsMatchIn(text) ||
            Regex("""\btom\s+tom\b""").containsMatchIn(text)
        ) {
            products.firstOrNull {
                it.sku.equals("RS023", ignoreCase = true)
            }?.let { return it }
        }

        if (
            Regex("""\bcelvix\s+blue\b""").containsMatchIn(text) ||
            Regex("""\bvicks\s+blue\b""").containsMatchIn(text)
        ) {
            products.firstOrNull {
                it.sku.equals("RS019", ignoreCase = true)
            }?.let { return it }
        }

        /* 5. Token-score fallback. */
        return findBestProductByTokens(text)
    }

    private fun findBestProductByTokens(
        speech: String
    ): ShopProduct? {

        val speechTokens =
            normalizeSpeech(speech)
                .split(" ")
                .filter {
                    it.length >= 2 &&
                    it !in setOf(
                        "sell",
                        "sale",
                        "sold",
                        "buy",
                        "purchase",
                        "quantity",
                        "qty",
                        "cash",
                        "bank",
                        "credit",
                        "pack",
                        "park",
                        "unit",
                        "small",
                        "medium",
                        "large",
                        "the",
                        "and"
                    )
                }
                .toSet()

        if (speechTokens.isEmpty()) {
            return null
        }

        var bestProduct: ShopProduct? = null
        var bestScore = 0

        for (product in products) {

            val catalogueText =
                listOf(
                    product.name,
                    product.brand,
                    product.size,
                    product.saleUnit,
                    product.subcategory
                )
                    .plus(product.aliases)
                    .joinToString(" ")

            val productTokens =
                normalizeSpeech(catalogueText)
                    .split(" ")
                    .filter {
                        it.length >= 2
                    }
                    .toSet()

            var score = 0

            for (token in speechTokens) {

                if (token in productTokens) {
                    score += 2
                }

                if (
                    token.endsWith("cl") &&
                    token in productTokens
                ) {
                    score += 3
                }
            }

            if (score > bestScore) {
                bestScore = score
                bestProduct = product
            }
        }

        /*
         * Avoid selecting a product from
         * extremely weak evidence.
         */
        return if (bestScore >= 4) {
            bestProduct
        } else {
            null
        }
    }

    /*
     * -----------------------------
     * TRANSACTION INTERPRETATION
     * -----------------------------
     */

    private fun hasProductIntentEvidence(speech: String): Boolean {
        val text = normalizeSpeech(speech)
        if (productFamilyHint(text).isNotBlank()) return true
        if (Regex("""\b(coke|fanta|sprite|pepsi|7up|cway|viju|ribena|lucozade|malta\s+guinness|origin|orijin|blackwood|loaded|long\s+jack|power\s+oil|gino|toothpaste|perfume|bread|water)\b""").containsMatchIn(text)) return true
        return findProduct(text) != null
    }

    private fun detectTransactionType(
        speech: String
    ): String {
        val text = normalizeSpeech(speech)

        // Purpose first. Account/provider/payment words must never turn a
        // Sale/Purchase/Expense into POS / Transfer.
        if (Regex("""\b(purchase|purchased|bought|buy|portuguese|portraits|patricias|portrays|poor chase|for cheese)\b""").containsMatchIn(text)) {
            return "Purchase"
        }
        if (Regex("""\b(expense|spent|transport|transportation)\b""").containsMatchIn(text)) {
            return "Expense"
        }
        if (Regex("""\b(sale|sell|sold|sewed)\b""").containsMatchIn(text)) {
            return "Sale"
        }

        // POS / Transfer requires a genuine cash-service action, not merely a
        // provider name, the word POS in an account name, or payment routing.
        if (Regex("""\b(withdrawal|withdraw|cashback|cash back|cash deposit|deposit|instant transfer)\b""").containsMatchIn(text)) {
            return "POS / Transfer"
        }

        // A standalone transfer with no product evidence is a POS/Transfer.
        if (text.contains("transfer") && !hasProductIntentEvidence(text)) {
            return "POS / Transfer"
        }

        return "Sale"
    }

    private fun detectPayment(
        speech: String
    ): String {

        val text =
            normalizeSpeech(speech)

        return when {

            text.contains("credit") ->
                "Credit"

            /*
             * Named electronic accounts/providers are themselves explicit
             * Bank/POS payment instructions. This keeps Payment Method aligned
             * with Account / Provider even when the user says e.g.
             * "paid via PalmPay" without also saying "transfer" or "POS".
             */
            detectAccount(text).isNotBlank() ||
            text.contains("transfer") ||
            text.contains("bank") ||
            text.contains("pos") ||
            text.contains("card swipe") ||
            text.contains("cat swipe") ||
            text.contains("swipe") ->
                "Bank/POS"

            else ->
                "Cash"
        }
    }

    private fun selectSpinnerValue(
        spinner: Spinner,
        value: String
    ) {

        for (
            i in 0 until spinner.count
        ) {

            if (
                spinner
                    .getItemAtPosition(i)
                    .toString() == value
            ) {

                spinner.setSelection(i)
                return
            }
        }
    }

    private fun detectSpokenUnit(segment: String): String {
        val text = normalizeSpeech(segment)
        return when {
            Regex("""\b(carton|cartons|cartoon|cartoons)\b""").containsMatchIn(text) -> "Carton"
            Regex("""\b(pack|packs|park|parks)\b""").containsMatchIn(text) -> "Pack"
            Regex("""\b(bag|bags)\b""").containsMatchIn(text) -> "Bag"
            Regex("""\b(crate|crates)\b""").containsMatchIn(text) -> "Crate"
            Regex("""\b(stick|sticks)\b""").containsMatchIn(text) -> "Stick"
            Regex("""\b(piece|pieces|unit|units)\b""").containsMatchIn(text) -> "Unit"
            Regex("""\b(bottle|bottles)\b""").containsMatchIn(text) -> "Bottle"
            Regex("""\b(sachet|sachets)\b""").containsMatchIn(text) -> "Sachet"
            else -> ""
        }
    }

    private fun parseMultipleProductLines(originalText: String): List<ParsedLineItem> {
        // Split comma-separated product phrases without splitting thousands-formatted numbers
        // such as 20,000. "and" is also supported, but we only accept multi-line mode when
        // at least two independent chunks resolve to catalogue products.
        val chunks = originalText
            .replace(Regex("""(?<!\d)\s*,\s*(?!\d)"""), " | ")
            .replace(Regex("""\s+\band\b\s+""", RegexOption.IGNORE_CASE), " | ")
            .split("|")
            .map { it.trim() }
            .filter { it.isNotBlank() }

        multiLineUnresolvedChunks = emptyList()
        if (chunks.size < 2) return emptyList()

        val found = mutableListOf<ParsedLineItem>()
        val unresolved = mutableListOf<String>()
        for (chunk in chunks) {
            val product = findProduct(chunk)
            if (product == null) {
                unresolved.add(chunk)
                continue
            }
            val quantity = extractQuantity(chunk, product)
            if (quantity.isBlank()) {
                unresolved.add(chunk)
                continue
            }
            found.add(
                ParsedLineItem(
                    product = product,
                    quantity = quantity,
                    spokenUnit = detectSpokenUnit(chunk),
                    sourceText = chunk
                )
            )
        }

        multiLineUnresolvedChunks = unresolved
        return if (found.size >= 2) found else emptyList()
    }

    private fun buildMultiLineReview(
        type: String,
        lines: List<ParsedLineItem>,
        payment: String,
        account: String,
        channel: String,
        transactions: List<Transaction> = emptyList()
    ): String {
        var grandTotal = 0.0
        val body = lines.mapIndexed { index, line ->
            val tx = transactions.getOrNull(index)
            val unitAmount = tx?.amount ?: if (type == "Purchase") line.product.unitCost else line.product.sellPrice
            val lineTotal = tx?.totalAmount ?: run {
                val q = line.quantity.toDoubleOrNull()
                val a = unitAmount.replace(",", "").toDoubleOrNull()
                if (q != null && a != null &&
                    (line.spokenUnit.isBlank() || line.spokenUnit.equals(line.product.saleUnit, true)))
                    formatMoneyNumber(if (type == "Sale") promotionTotal(line.product, q) ?: q * a else q * a)
                else "PENDING CONVERSION"
            }
            lineTotal.toDoubleOrNull()?.let { grandTotal += it }
            val unitNote = line.spokenUnit.ifBlank { line.product.saleUnit }
            val baseNote = if (line.spokenUnit.isNotBlank() && !line.spokenUnit.equals(line.product.saleUnit, true))
                " | Conversion/Base Qty: PENDING VERIFICATION" else ""
            "${index + 1}. ${line.product.sku} | ${line.product.name}\n" +
                "   Qty: ${line.quantity} $unitNote | ${if (type == "Purchase") "Unit Cost" else "Unit Price"}: ₦$unitAmount | Line Total: ${if (lineTotal == "PENDING CONVERSION") lineTotal else "₦$lineTotal"}$baseNote"
        }.joinToString("\n")

        val grand = if (transactions.isNotEmpty() && transactions.size == lines.size)
            "₦${formatMoneyNumber(transactions.sumOf { it.totalAmount.toDoubleOrNull() ?: 0.0 })}"
        else if (body.contains("PENDING CONVERSION")) "PENDING CONVERSION"
        else "₦${formatMoneyNumber(grandTotal)}"

        return """
            REVIEW MULTI-LINE TRANSACTION

            Type: $type
            Lines: ${lines.size}
            $body

            GRAND TOTAL: $grand
            Payment: $payment
            Account: ${account.ifBlank { if (payment == "Bank/POS") "NOT CAPTURED" else "n/a" }}
            Payment Channel: ${channel.ifBlank { if (payment == "Bank/POS") "NOT CAPTURED" else "n/a" }}
            Reference: ${extractReference(rawText.text.toString()).ifBlank { "n/a" }}
        """.trimIndent()
    }

    private fun extractReference(speech: String): String {
        val text = normalizeSpeech(speech)
        return Regex("""\b(?:reference|ref|supplier|customer)\s+(.+?)(?=\s+(?:cash|bank|pos|transfer|palmpay|opay|kuda|warpspeed|moniepoint)\b|$)""")
            .find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun confirmMultiLineTransaction(
        type: String,
        lines: List<ParsedLineItem>,
        speech: String,
        payment: String
    ) {
        val account = detectAccount(speech)
        val detectedChannel = detectPaymentChannel(speech)
        val channel = if (
            detectedChannel.isBlank() && payment == "Bank/POS" && account.isNotBlank() && type == "Purchase"
        ) "Outgoing Transfer" else detectedChannel

        if (payment == "Bank/POS" && account.isBlank()) {
            statusText.text = "NOT CONFIRMED: Name the account/provider for this multi-line transaction."
            return
        }
        if (payment == "Bank/POS" && channel.isBlank()) {
            statusText.text = "NOT CONFIRMED: Payment channel is required for this multi-line transaction."
            return
        }

        val transactions = mutableListOf<Transaction>()
        for (line in lines) {
            val product = line.product
            val quantity = line.quantity.replace(",", "").toDoubleOrNull()
            if (quantity == null || quantity <= 0.0) {
                statusText.text = "NOT CONFIRMED: Invalid quantity for ${product.name}."
                return
            }

            // v4.8.1 safely supports multiple product lines. If speech explicitly
            // requests a packaging unit different from the catalogue sale unit,
            // hold instead of silently inventing a conversion or price.
            if (line.spokenUnit.isNotBlank() &&
                !line.spokenUnit.equals(product.saleUnit, ignoreCase = true) &&
                !(line.spokenUnit == "Unit" && product.saleUnit.equals("Piece", ignoreCase = true))
            ) {
                statusText.text =
                    "NOT CONFIRMED: ${product.name} was requested as ${line.spokenUnit}, but catalogue sale unit is ${product.saleUnit}. Packaging conversion must be confirmed."
                return
            }

            val defaultAmount = if (type == "Purchase") product.unitCost else product.sellPrice
            val unitAmount = defaultAmount.replace(",", "").toDoubleOrNull()
            if (unitAmount == null || unitAmount <= 0.0) {
                statusText.text = "NOT CONFIRMED: ${product.name} has no usable default price/cost."
                return
            }

            val total = if (type == "Sale") {
                promotionTotal(product, quantity) ?: (quantity * unitAmount)
            } else quantity * unitAmount
            val effectiveUnit = if (type == "Sale") {
                val promo = promotionTotal(product, quantity)
                if (promo != null) promo / quantity else unitAmount
            } else unitAmount

            transactions.add(
                Transaction(
                    type = type,
                    sku = product.sku,
                    description = product.name,
                    quantity = formatMoneyNumber(quantity),
                    amount = formatMoneyNumber(effectiveUnit),
                    totalAmount = formatMoneyNumber(total),
                    payment = payment,
                    account = account,
                    paymentChannel = channel,
                    reference = extractReference(speech),
                    rawText = speech,
                    status = "Approved"
                )
            )
        }

        confirmedTransactions = transactions
        confirmedTransaction = transactions.firstOrNull()
        parsedText.text = buildMultiLineReview(type, lines, payment, account, channel, transactions) +
            "\n\n✓ ${transactions.size} TRANSACTION LINES CONFIRMED"
        statusText.text = "Confirmed ${transactions.size} lines. Save will add all lines to the offline queue."
    }

    private fun interpretCommand(
        originalText: String
    ) {

        suppressConfirmationInvalidation = true
        explicitSalePriceOverride = false

        val text =
            normalizeSpeech(originalText)

        // Every new command starts from the complete catalogue; ambiguous-family
        // handling below may temporarily narrow the dropdown.
        setProductSelectorChoices(products)

        val type =
            detectTransactionType(text)

        parsedLineItems =
            if (type == "Sale" || type == "Purchase") parseMultipleProductLines(originalText)
            else emptyList()

        selectSpinnerValue(
            typeSpinner,
            type
        )

        val detectedPayment =
            if (type == "POS / Transfer") {
                when (detectPosType(text)) {
                    "Withdrawal",
                    "Cash Deposit / Instant Transfer" -> "Cash"
                    else -> detectPayment(text)
                }
            } else {
                detectPayment(text)
            }

        selectSpinnerValue(
            paymentSpinner,
            detectedPayment
        )

        /*
         * Only Sale/Purchase transactions are allowed to match catalogue SKUs.
         * Expense and POS/Transfer must never accidentally select shop stock.
         */
        val suggestedProduct =
            if (
                type == "Sale" ||
                type == "Purchase"
            ) {
                if (multiLineUnresolvedChunks.isNotEmpty()) null else findProduct(text)
            } else {
                null
            }

        if (suggestedProduct != null) {

            selectedProduct =
                suggestedProduct

            productSelector.setText(
                productDisplayName(
                    suggestedProduct
                ),
                false
            )

            updateProductDisplay()

        } else {

            selectedProduct = null

            val familyHint =
                if (type == "Sale" || type == "Purchase") productFamilyHint(text) else ""

            if (familyHint.isNotBlank()) {
                val narrowed = when (familyHint) {
                    "oral b toothpaste" -> products.filter { p ->
                        (p.brand.contains("oral", true) || p.name.contains("oral b", true) || p.aliases.any { it.contains("oral b", true) }) &&
                        (p.name.contains("toothpaste", true) || p.subcategory.contains("toothpaste", true) || p.aliases.any { it.contains("toothpaste", true) })
                    }
                    "pocket perfume" -> products.filter { p ->
                        (p.name.contains("perfume", true) || p.subcategory.contains("perfume", true) || p.aliases.any { it.contains("perfume", true) }) &&
                        !p.name.contains("gas", true) && !p.name.contains("lighter", true)
                    }
                    else -> products.filter { p ->
                        p.name.contains(familyHint, true) || p.subcategory.contains(familyHint, true) ||
                        p.brand.contains(familyHint, true) || p.aliases.any { it.contains(familyHint, true) }
                    }
                }
                if (narrowed.isNotEmpty()) setProductSelectorChoices(narrowed)
                productSelector.setText("", false)
            } else {
                productSelector.setText("", false)
            }

            productMatch.text =
                when (type) {
                    "Expense" ->
                        "Expense — no stock SKU required."
                    "POS / Transfer" ->
                        "POS / Transfer — no stock SKU required."
                    else ->
                        if (multiLineUnresolvedChunks.isNotEmpty())
                            "⚠ Unresolved product line(s): ${multiLineUnresolvedChunks.joinToString(" | ")}. Resolve every requested product before confirmation."
                        else if (familyHint.isNotBlank())
                            "⚠ Choose the exact $familyHint product from the filtered list; if it is absent, it needs to be added to the catalogue."
                        else
                            "⚠ Product unclear — search and select the correct product."
                }

            if (familyHint.isNotBlank()) {
                productSelector.post {
                    productSelector.requestFocus()
                    productSelector.showDropDown()
                }
            }
        }

        quantityInput.setText(
            if (
                type == "Sale" ||
                type == "Purchase"
            ) {
                extractQuantity(text, suggestedProduct)
            } else {
                ""
            }
        )

        val spokenAmount =
            if (type == "POS / Transfer") {
                ""
            } else {
                val labelled = extractNumberAfter(text, "amount", "price", "cost")
                if (labelled.isNotBlank()) labelled
                else if (type == "Expense") {
                    Regex("""\b[\d,]+(?:\.\d+)?\b""").find(text)?.value?.replace(",", "").orEmpty()
                } else ""
            }

        if (
            type == "Sale" &&
            extractNumberAfter(text, "price").isNotBlank()
        ) {
            explicitSalePriceOverride = true
        }

        val catalogueAmount =
            when (type) {
                "Sale" -> suggestedProduct?.sellPrice.orEmpty()
                "Purchase" -> suggestedProduct?.unitCost.orEmpty()
                else -> ""
            }

        amountInput.setText(
            spokenAmount.ifBlank { catalogueAmount }
        )

        parsedText.text =
            if (parsedLineItems.size >= 2) {
                buildMultiLineReview(
                    type,
                    parsedLineItems,
                    paymentSpinner.selectedItem.toString(),
                    detectAccount(originalText),
                    detectPaymentChannel(originalText)
                )
            } else {
                buildReviewText()
            }

        statusText.text =
            when (type) {
                "Expense" ->
                    "Expense captured. Check description and amount before confirming."
                "POS / Transfer" ->
                    "POS / Transfer captured. Check transaction type, principal, fee and provider charge."
                else ->
                    if (parsedLineItems.size >= 2) {
                        "${parsedLineItems.size} product lines captured. Review all lines before confirming."
                    } else if (suggestedProduct != null) {
                        "Catalogue match found. Check product and quantity before confirming."
                    } else {
                        "No safe catalogue match. Select the product manually."
                    }
            }
        suppressConfirmationInvalidation = false
    }

    private fun productDisplayName(
        product: ShopProduct
    ): String {

        return "${product.name} ${product.size} ${product.saleUnit} — ${product.sku}"
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun updateProductDisplay() {

        val product =
            selectedProduct

        if (product == null) {

            productMatch.text =
                "No product selected"

            return
        }

        val priceText =
            if (
                product.sellPrice.isNotBlank() &&
                product.sellPrice != "0"
            ) {
                " | Sell ₦${product.sellPrice}"
            } else {
                ""
            }

        val costText =
            if (
                product.unitCost.isNotBlank() &&
                product.unitCost != "0"
            ) {
                " | Cost ₦${product.unitCost}"
            } else {
                ""
            }

        productMatch.text =
            "Selected: ${product.name}" +
            " | ${product.size}" +
            " | ${product.saleUnit}" +
            " | SKU ${product.sku}" +
            priceText +
            costText
    }

    private fun promotionTotal(product: ShopProduct?, quantity: Double): Double? {
        if (product == null || quantity < 0 || quantity % 1.0 != 0.0) return null
        val q = quantity.toInt()

        return when (product.sku.uppercase(Locale.US)) {
            // Rothmans Unit and Benson & Hedges Switch Unit:
            // 1 = ₦80, 2 = ₦150, 3 = ₦200; repeat by groups of three.
            "CG001", "CG013" -> {
                val groups = q / 3
                val remainder = q % 3
                groups * 200.0 + when (remainder) {
                    1 -> 80.0
                    2 -> 150.0
                    else -> 0.0
                }
            }

            // Vicks Blue and Tom Tom:
            // ₦100 per complete group of three + ₦50 per remainder piece.
            "RS019", "RS023" -> {
                val groups = q / 3
                val remainder = q % 3
                groups * 100.0 + remainder * 50.0
            }

            else -> null
        }
    }

    private fun formatMoneyNumber(value: Double): String {
        return if (value % 1.0 == 0.0) value.toLong().toString()
        else String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
    }

    private fun calculateTotalAmount(): String {
        val quantity = quantityInput.text.toString().trim().replace(",", "").toDoubleOrNull()
        val unitPrice = amountInput.text.toString().trim().replace(",", "").toDoubleOrNull()
        if (quantity == null || unitPrice == null) return ""

        // Promotions apply only while the Sale is using catalogue/default pricing.
        // A spoken or manually edited unit price always takes priority.
        if (
            typeSpinner.selectedItem.toString() == "Sale" &&
            !explicitSalePriceOverride
        ) {
            promotionTotal(selectedProduct, quantity)?.let {
                return formatMoneyNumber(it)
            }
        }

        return formatMoneyNumber(quantity * unitPrice)
    }

    private fun promotionReview(product: ShopProduct?, quantityText: String): String {
        val quantity = quantityText.trim().replace(",", "").toDoubleOrNull() ?: return ""
        val total = promotionTotal(product, quantity) ?: return ""

        if (explicitSalePriceOverride) {
            return "Promo overridden by explicit unit price"
        }

        val rule = when (product?.sku?.uppercase(Locale.US)) {
            "CG001", "CG013" -> "Promo: 1=₦80, 2=₦150, 3=₦200"
            "RS019", "RS023" -> "Promo: 1=₦50, 3=₦100"
            else -> return ""
        }
        return "$rule | Promo Total: ₦${formatMoneyNumber(total)}"
    }

    private fun buildReviewText(): String {

        val type =
            typeSpinner.selectedItem
                .toString()

        val product =
            selectedProduct

        val speech =
            rawText.text.toString()

        // Preserve an explicitly spoken package in the review. A requested
        // carton/pack/bag/crate must never be silently displayed or priced as
        // the catalogue's ordinary Bottle/Unit sale unit. Conversion remains
        // blocked until the catalogue conversion is explicitly verified.
        val requestedUnit =
            if (type == "Sale" || type == "Purchase") detectSpokenUnit(speech) else ""
        val packageMismatch =
            product != null && requestedUnit.isNotBlank() &&
                !requestedUnit.equals(product.saleUnit, ignoreCase = true) &&
                !(requestedUnit == "Unit" && product.saleUnit.equals("Piece", ignoreCase = true))

        return when (type) {

            "Expense" -> """
                REVIEW BEFORE CONFIRMING

                Type: Expense
                Description: ${extractExpenseDescription(speech).ifBlank { "NOT CAPTURED" }}
                Amount: ${amountInput.text}
                Payment: ${paymentSpinner.selectedItem}
                Account: ${detectAccount(speech).ifBlank { if (paymentSpinner.selectedItem == "Bank/POS") "NOT CAPTURED" else "n/a" }}
                Payment Channel: ${detectPaymentChannel(speech).ifBlank { if (paymentSpinner.selectedItem == "Bank/POS" && (typeSpinner.selectedItem == "Purchase" || typeSpinner.selectedItem == "Expense") && detectAccount(speech).isNotBlank()) "Outgoing Transfer" else if (paymentSpinner.selectedItem == "Bank/POS") "NOT CAPTURED" else "n/a" }}
            """.trimIndent()

            "POS / Transfer" -> """
                REVIEW BEFORE CONFIRMING

                Type: POS / Transfer
                Transaction: ${detectPosType(speech).ifBlank { "NOT CAPTURED" }}
                Principal: ${extractPosPrincipal(speech).ifBlank { "NOT CAPTURED" }}
                Fee Charged: ${extractPosFee(speech).ifBlank { "0" }}
                Provider Charge (spoken/manual): ${extractProviderCharge(speech).ifBlank { "AUTO IN EXCEL" }}
                Account: ${detectAccount(speech).ifBlank { "NOT CAPTURED" }}
                Payment Channel: ${detectPaymentChannel(speech).ifBlank { "NOT CAPTURED" }}
                Payment: ${paymentSpinner.selectedItem}
                SKU/Product: none
            """.trimIndent()

            else -> """
                REVIEW BEFORE CONFIRMING

                Type: ${typeSpinner.selectedItem}
                SKU: ${product?.sku ?: "NOT SELECTED"}
                Product: ${product?.name ?: "NOT SELECTED"}
                Size: ${product?.size ?: ""}
                Unit: ${if (requestedUnit.isNotBlank()) requestedUnit else product?.saleUnit ?: ""}
                ${if (packageMismatch) "Catalogue Sale Unit: ${product?.saleUnit ?: ""}\nPackaging Conversion: PENDING VERIFICATION" else ""}
                Quantity: ${quantityInput.text}
                Unit Price/Cost: ${amountInput.text}
                ${if (type == "Sale" && !packageMismatch) promotionReview(product, quantityInput.text.toString()) else ""}
                Total Amount: ${if (packageMismatch) "PENDING CONVERSION" else calculateTotalAmount()}
                Payment: ${paymentSpinner.selectedItem}
                Account: ${detectAccount(speech).ifBlank { if (paymentSpinner.selectedItem == "Bank/POS") "NOT CAPTURED" else "n/a" }}
                Payment Channel: ${detectPaymentChannel(speech).ifBlank { if (paymentSpinner.selectedItem == "Bank/POS" && (typeSpinner.selectedItem == "Purchase" || typeSpinner.selectedItem == "Expense") && detectAccount(speech).isNotBlank()) "Outgoing Transfer" else if (paymentSpinner.selectedItem == "Bank/POS") "NOT CAPTURED" else "n/a" }}
            """.trimIndent()
        }
    }

    /*
     * -----------------------------
     * CONFIRMATION
     * -----------------------------
     */

    private fun confirmTransaction() {
        val confirmedPaymentMethod = paymentSpinner.selectedItem?.toString()?.trim().orEmpty()

        val type =
            typeSpinner.selectedItem
                .toString()

        if ((type == "Sale" || type == "Purchase") && parsedLineItems.size >= 2) {
            confirmMultiLineTransaction(
                type = type,
                lines = parsedLineItems,
                speech = rawText.text.toString(),
                payment = confirmedPaymentMethod
            )
            return
        }

        if (
            (
                type == "Sale" ||
                type == "Purchase"
            ) &&
            selectedProduct == null
        ) {

            statusText.text =
                "NOT CONFIRMED: Select the correct product first."

            return
        }

        if (
            (
                type == "Sale" ||
                type == "Purchase"
            ) &&
            quantityInput.text
                .toString()
                .isBlank()
        ) {

            statusText.text =
                "NOT CONFIRMED: Enter the quantity."

            return
        }

        val product =
            selectedProduct

        val speech =
            rawText.text.toString()

        if ((type == "Sale" || type == "Purchase") && product != null) {
            val requestedUnit = detectSpokenUnit(speech)
            if (requestedUnit.isNotBlank() &&
                !requestedUnit.equals(product.saleUnit, ignoreCase = true) &&
                !(requestedUnit == "Unit" && product.saleUnit.equals("Piece", ignoreCase = true))
            ) {
                statusText.text =
                    "NOT CONFIRMED: ${product.name} was requested as $requestedUnit, but catalogue sale unit is ${product.saleUnit}. Packaging conversion must be confirmed."
                return
            }
        }

        val expenseDescription =
            if (type == "Expense") {
                extractExpenseDescription(speech)
            } else {
                ""
            }

        val posType =
            if (type == "POS / Transfer") {
                detectPosType(speech)
            } else {
                ""
            }

        val principal =
            if (type == "POS / Transfer") {
                extractPosPrincipal(speech)
            } else {
                ""
            }

        val fee =
            if (type == "POS / Transfer") {
                extractPosFee(speech)
            } else {
                ""
            }

        val providerCharge =
            if (type == "POS / Transfer") {
                extractProviderCharge(speech)
            } else {
                ""
            }

        val account = detectAccount(speech)
        val detectedPaymentChannel = detectPaymentChannel(speech)
        val paymentChannel =
            if (
                detectedPaymentChannel.isBlank() &&
                confirmedPaymentMethod == "Bank/POS" &&
                account.isNotBlank() &&
                (type == "Purchase" || type == "Expense")
            ) {
                "Outgoing Transfer"
            } else {
                detectedPaymentChannel
            }

        if (
            type == "Expense" &&
            (
                expenseDescription.isBlank() ||
                amountInput.text.toString().trim().isBlank()
            )
        ) {
            statusText.text =
                "NOT CONFIRMED: Expense description and amount are required."
            return
        }

        if (
            type == "POS / Transfer" &&
            (
                posType.isBlank() ||
                principal.isBlank() ||
                account.isBlank() ||
                paymentChannel.isBlank()
            )
        ) {
            statusText.text =
                "NOT CONFIRMED: POS type, principal, account/provider and payment channel are required."
            return
        }

        if (
            confirmedPaymentMethod == "Bank/POS" &&
            type != "POS / Transfer" &&
            account.isBlank()
        ) {
            statusText.text =
                "NOT CONFIRMED: Name the account/provider (PalmPay, OPay, Kuda, Warpspeed/Moniepoint or Kuda POS)."
            return
        }

        if (
            confirmedPaymentMethod == "Bank/POS" &&
            type != "POS / Transfer" &&
            paymentChannel.isBlank()
        ) {
            statusText.text =
                "NOT CONFIRMED: Payment channel is required for Bank/POS transactions."
            return
        }

        var amount =
            amountInput.text
                .toString()
                .trim()

        /*
         * If the user did not speak/type a price,
         * use the catalogue default.
         */
        if (
            amount.isBlank() &&
            product != null
        ) {

            amount =
                if (type == "Purchase") {
                    product.unitCost
                } else {
                    product.sellPrice
                }
        }

        /*
         * Do not silently use zero as a real price.
         */
        if (
            (
                type == "Sale" ||
                type == "Purchase"
            ) &&
            (
                amount.isBlank() ||
                amount == "0" ||
                amount == "0.0"
            )
        ) {

            statusText.text =
                "NOT CONFIRMED: This SKU has no usable default price. Enter the actual unit price/cost."

            return
        }

        val confirmedAmount =
            if (
                type == "Sale" &&
                !explicitSalePriceOverride &&
                product != null
            ) {
                val confirmedQuantity =
                    quantityInput.text.toString()
                        .trim()
                        .replace(",", "")
                        .toDoubleOrNull()

                val promoTotal =
                    if (confirmedQuantity != null) {
                        promotionTotal(product, confirmedQuantity)
                    } else {
                        null
                    }

                if (
                    confirmedQuantity != null &&
                    confirmedQuantity > 0.0 &&
                    promoTotal != null
                ) {
                    formatMoneyNumber(promoTotal / confirmedQuantity)
                } else {
                    amount
                }
            } else {
                amount
            }

        val authoritativeTotal =
            when (type) {
                "Sale", "Purchase" -> calculateTotalAmount()
                "Expense" -> amount
                else -> ""
            }

        confirmedTransaction =
            Transaction(
                type = type,
                sku = product?.sku ?: "",
                description =
                    when (type) {
                        "Expense" ->
                            expenseDescription
                        "POS / Transfer" ->
                            posType
                        else ->
                            product?.name ?: ""
                    },
                quantity =
                    if (
                        type == "Sale" ||
                        type == "Purchase"
                    ) {
                        quantityInput.text.toString()
                    } else {
                        ""
                    },
                amount =
                    if (type == "POS / Transfer") "" else confirmedAmount,
                totalAmount = authoritativeTotal,
                payment = confirmedPaymentMethod,
                posType = posType,
                principal = principal,
                fee = fee,
                providerCharge = providerCharge,
                account = account,
                paymentChannel = paymentChannel,
                rawText = speech,
                status = "Approved"
            )

        suppressConfirmationInvalidation = true
        amountInput.setText(amount)
        suppressConfirmationInvalidation = false

        parsedText.text =
            buildReviewText() +
            "\n\n✓ TRANSACTION CONFIRMED"

        statusText.text =
            "Confirmed. You may now save this transaction."
    }

    private fun clearConfirmation() {
        confirmedTransaction = null
        confirmedTransactions = emptyList()
    }

    private fun resetCurrentCommand() {
        // Stop/cancel any active recognition first. Without this, Android can
        // deliver a late partial/final result after the UI has been cleared,
        // which makes an old command appear to "come back".
        try {
            recognizer.cancel()
        } catch (_: Exception) {
        }

        suppressConfirmationInvalidation = true

        confirmedTransaction = null
        confirmedTransactions = emptyList()
        parsedLineItems = emptyList()
        accumulatedVoiceText = ""
        explicitSalePriceOverride = false
        listeningForQuantity = false

        rawText.setText("")
        parsedText.text = ""
        selectedProduct = null
        productSelector.setText("", false)
        productMatch.text = ""
        quantityInput.setText("")
        amountInput.setText("")

        selectSpinnerValue(typeSpinner, "Sale")
        selectSpinnerValue(paymentSpinner, "Cash")

        suppressConfirmationInvalidation = false

        statusText.text =
            "CURRENT COMMAND CLEARED. Saved queue transactions were not deleted."
    }

    private fun showAddNewProductDialog() {
        val fields = listOf(
            "Product Name", "Category", "Subcategory", "Brand", "Size",
            "Sale Unit", "Unit Cost", "Selling Price", "Base Stock Unit",
            "Units per Pack/Bag/Carton", "Aliases"
        )
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 8, 32, 8)
        }
        val inputs = fields.map { label ->
            EditText(this).apply { hint = label; layout.addView(this) }
        }
        AlertDialog.Builder(this)
            .setTitle("ADD NEW PRODUCT — PENDING VALIDATION")
            .setMessage("Android will create a temporary product request only. Windows/Excel must check duplicates and assign the permanent SKU.")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("SAVE PENDING") { _, _ ->
                val values = inputs.map { it.text.toString().trim() }
                if (values[0].isBlank()) {
                    statusText.text = "NEW PRODUCT NOT SAVED: Product Name is required."
                } else {
                    savePendingProduct(values)
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun savePendingProduct(values: List<String>) {
        val file = File(filesDir, "pending_products.csv")
        if (!file.exists()) {
            file.writeText("Temporary ID,Product Name,Category,Subcategory,Brand,Size,Sale Unit,Unit Cost,Selling Price,Base Stock Unit,Units per Pack/Bag/Carton,Aliases,Status\n")
        }
        val tempId = "TEMP-" + System.currentTimeMillis().toString()
        val row = (listOf(tempId) + values + listOf("PENDING WINDOWS VALIDATION"))
            .joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }
        file.appendText(row + "\n")
        statusText.text = "NEW PRODUCT CAPTURED: $tempId. Permanent SKU must be assigned by Windows/Excel after duplicate validation."
    }

    private fun exportPendingProducts() {
        val source = File(filesDir, "pending_products.csv")
        if (!source.exists()) {
            statusText.text = "No pending new products have been captured yet."
            return
        }
        createPendingProductsDocument.launch("Pending_New_Products.csv")
    }

    /*
     * -----------------------------
     * OFFLINE QUEUE
     * -----------------------------
     */

    private fun queueFile(): File {

        return File(
            filesDir,
            "voice_queue.csv"
        )
    }

    private fun saveConfirmedTransaction() {

        val transactions =
            if (confirmedTransactions.isNotEmpty()) confirmedTransactions
            else confirmedTransaction?.let { listOf(it) }.orEmpty()

        if (transactions.isEmpty()) {
            statusText.text = "NOT SAVED: Confirm the transaction first."
            return
        }

        transactions.forEach { saveTransaction(it) }

        statusText.text =
            if (transactions.size == 1)
                "SAVED: Confirmed transaction added to the offline queue."
            else
                "SAVED: ${transactions.size} transaction lines added to the offline queue."

        confirmedTransaction = null
        confirmedTransactions = emptyList()
        parsedLineItems = emptyList()
        accumulatedVoiceText = ""
        rawText.setText("")
    }

    private fun saveTransaction(
        transaction: Transaction
    ) {

        val file =
            queueFile()

        if (!file.exists()) {

            file.writeText(
                "Date,Command Type,Product ID / SKU," +
                "Product / Description,Quantity," +
                "Unit Price / Cost (₦),Total Amount (₦),Payment Method," +
                "POS Transaction Type," +
                "Principal Amount (₦)," +
                "Fee Charged (₦)," +
                "Provider Charge (₦)," +
                "Account / Provider,Payment Channel," +
                "Reference / Supplier / Customer," +
                "Raw Voice Text,Status\n"
            )
        }

        file.appendText(
            transaction.csv() + "\n"
        )
    }

    private fun exportCsv() {
        val source = queueFile()
        if (!source.exists()) {
            statusText.text = "No transactions have been saved yet."
            return
        }
        createCsvDocument.launch("Voice_Inbox_Import.csv")
    }

    /*
     * -----------------------------
     * RECOGNITION CALLBACKS
     * -----------------------------
     */

    override fun onResults(
        results: Bundle
    ) {

        val alternatives =
            results.getStringArrayList(
                SpeechRecognizer
                    .RESULTS_RECOGNITION
            ) ?: arrayListOf()

        /*
         * Quantity-only microphone.
         */
        if (listeningForQuantity) {

            var quantity = ""
            var heardText = ""

            for (candidate in alternatives) {

                val parsed =
                    parseSpokenQuantity(
                        candidate
                    )

                if (parsed.isNotBlank()) {

                    quantity = parsed
                    heardText = candidate
                    break
                }
            }

            listeningForQuantity = false
            clearConfirmation()

            if (quantity.isNotBlank()) {

                quantityInput.setText(
                    quantity
                )

                parsedText.text =
                    buildReviewText()

                statusText.text =
                    "Quantity heard as \"$heardText\" → $quantity. Check it before confirming."

            } else {

                val heard =
                    alternatives
                        .firstOrNull()
                        ?: "(nothing recognized)"

                statusText.text =
                    "Quantity not understood. Android heard: \"$heard\". Try again or type the quantity."
            }

            return
        }

        /*
         * Normal transaction microphone.
         */
        val latestPhrase =
            alternatives
                .firstOrNull()
                ?.trim()
                ?: ""

        if (latestPhrase.isNotBlank()) {
            accumulatedVoiceText =
                listOf(
                    accumulatedVoiceText.trim(),
                    latestPhrase
                )
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                    .trim()
        }

        rawText.setText(accumulatedVoiceText)

        clearConfirmation()

        interpretCommand(accumulatedVoiceText)
    }

    override fun onPartialResults(
        partialResults: Bundle
    ) {

        if (listeningForQuantity) {
            return
        }

        partialResults
            .getStringArrayList(
                SpeechRecognizer
                    .RESULTS_RECOGNITION
            )
            ?.firstOrNull()
            ?.let { partial ->
                val preview =
                    listOf(
                        accumulatedVoiceText.trim(),
                        partial.trim()
                    )
                        .filter { it.isNotBlank() }
                        .joinToString(" ")
                        .trim()

                rawText.setText(preview)
            }
    }

    override fun onError(
        error: Int
    ) {

        listeningForQuantity = false

        statusText.text =
            "Speech recognition error $error. You can type the command manually."
    }

    override fun onReadyForSpeech(
        params: Bundle?
    ) {}

    override fun onBeginningOfSpeech() {}

    override fun onRmsChanged(
        rmsdB: Float
    ) {}

    override fun onBufferReceived(
        buffer: ByteArray?
    ) {}

    override fun onEndOfSpeech() {}

    override fun onEvent(
        eventType: Int,
        params: Bundle?
    ) {}

    override fun onDestroy() {

        recognizer.destroy()

        super.onDestroy()
    }
}