package com.retailshop.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.time.LocalDate
import java.util.Locale

data class Transaction(
    val date: String = LocalDate.now().toString(),
    val type: String = "",
    val sku: String = "",
    val description: String = "",
    val quantity: String = "",
    val amount: String = "",
    val payment: String = "",
    val posType: String = "",
    val principal: String = "",
    val fee: String = "",
    val providerCharge: String = "",
    val reference: String = "",
    val rawText: String = "",
    val status: String = "Pending"
) {
    fun csv(): String {
        return listOf(
            date, type, sku, description, quantity,
            amount, payment, posType, principal,
            fee, providerCharge, reference,
            rawText, status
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

    private var currentTransaction: Transaction? = null

    private val microphonePermission =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->

            if (granted) {
                startListening()
            } else {
                statusText.text =
                    "Microphone permission is required for voice entry."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_main)

        rawText = findViewById(R.id.raw)
        parsedText = findViewById(R.id.parsed)
        statusText = findViewById(R.id.status)

        val modeText: TextView = findViewById(R.id.mode)

        val offlineAvailable =
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)

        modeText.text =
            if (offlineAvailable) {
                "Recognition mode: Offline/on-device available"
            } else {
                "Recognition mode: System recognizer"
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

        findViewById<Button>(R.id.speak)
            .setOnClickListener {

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

        findViewById<Button>(R.id.parse)
            .setOnClickListener {

                currentTransaction =
                    parseCommand(rawText.text.toString())

                showTransaction(currentTransaction!!)
            }

        findViewById<Button>(R.id.save)
            .setOnClickListener {

                currentTransaction =
                    parseCommand(rawText.text.toString())

                saveTransaction(currentTransaction!!)

                statusText.text =
                    "Transaction saved to offline queue."
            }

        findViewById<Button>(R.id.export)
            .setOnClickListener {
                exportCsv()
            }
    }

    private fun startListening() {

        val intent =
            Intent(
                RecognizerIntent.ACTION_RECOGNIZE_SPEECH
            ).apply {

                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )

                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE,
                    Locale.getDefault().toLanguageTag()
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

        statusText.text = "Listening..."
    }

    private fun numberAfter(
        text: String,
        vararg words: String
    ): String {

        for (word in words) {

            val regex =
                Regex(
                    """\b${Regex.escape(word)}\s+(?:naira\s+)?([\d,]+(?:\.\d+)?)""",
                    RegexOption.IGNORE_CASE
                )

            val match = regex.find(text)

            if (match != null) {
                return match
                    .groupValues[1]
                    .replace(",", "")
            }
        }

        return ""
    }

    private fun parseCommand(
        text: String
    ): Transaction {

        val speech = text.trim()

        val type =
            when {

                speech.contains(
                    "purchase",
                    ignoreCase = true
                ) ||
                speech.contains(
                    "bought",
                    ignoreCase = true
                ) ->
                    "Purchase"

                speech.contains(
                    "expense",
                    ignoreCase = true
                ) ->
                    "Expense"

                speech.contains(
                    "pos",
                    ignoreCase = true
                ) ||
                speech.contains(
                    "withdrawal",
                    ignoreCase = true
                ) ||
                speech.contains(
                    "cash back",
                    ignoreCase = true
                ) ||
                speech.contains(
                    "deposit",
                    ignoreCase = true
                ) ->
                    "POS / Transfer"

                else ->
                    "Sale"
            }

        val payment =
            when {

                speech.contains(
                    "bank",
                    ignoreCase = true
                ) ||
                speech.contains(
                    "transfer",
                    ignoreCase = true
                ) ->
                    "Bank/POS"

                speech.contains(
                    "credit",
                    ignoreCase = true
                ) ->
                    "Credit"

                else ->
                    "Cash"
            }

        val posType =
            when {

                speech.contains(
                    "deposit",
                    ignoreCase = true
                ) ->
                    "Cash Deposit / Instant Transfer"

                speech.contains(
                    "cash back",
                    ignoreCase = true
                ) ->
                    "Cash Back"

                speech.contains(
                    "withdraw",
                    ignoreCase = true
                ) ->
                    "Cash Withdrawal"

                else ->
                    ""
            }

        val quantity =
            numberAfter(
                speech,
                "quantity",
                "qty"
            )

        val principal =
            numberAfter(
                speech,
                "principal",
                "withdrawal",
                "withdraw",
                "deposit"
            )

        val fee =
            numberAfter(
                speech,
                "fee",
                "charge"
            )

        val providerCharge =
            numberAfter(
                speech,
                "provider charge",
                "bank charge"
            )

        return Transaction(
            type = type,
            description = speech,
            quantity = quantity,
            payment = payment,
            posType = posType,
            principal = principal,
            fee = fee,
            providerCharge = providerCharge,
            rawText = speech
        )
    }

    private fun showTransaction(
        transaction: Transaction
    ) {

        parsedText.text =
            """
            Type: ${transaction.type}
            Description: ${transaction.description}
            Quantity: ${transaction.quantity}
            Payment: ${transaction.payment}
            POS type: ${transaction.posType}
            Principal: ${transaction.principal}
            Fee: ${transaction.fee}
            Provider charge: ${transaction.providerCharge}
            """.trimIndent()
    }

    private fun queueFile(): File {
        return File(
            filesDir,
            "voice_queue.csv"
        )
    }

    private fun saveTransaction(
        transaction: Transaction
    ) {

        val file = queueFile()

        if (!file.exists()) {

            file.writeText(
                "Date,Command Type,Product ID / SKU," +
                "Product / Description,Quantity," +
                "Unit Price / Cost (₦),Payment Method," +
                "POS Transaction Type," +
                "Principal Amount (₦)," +
                "Fee Charged (₦)," +
                "Provider Charge (₦)," +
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

            statusText.text =
                "No transactions have been saved yet."

            return
        }

        val destination =
            File(
                getExternalFilesDir(null),
                "Voice_Inbox_Import.csv"
            )

        source.copyTo(
            destination,
            overwrite = true
        )

        statusText.text =
            "Voice Inbox CSV exported:\n" +
            destination.absolutePath
    }

    override fun onResults(results: Bundle) {

        val text =
            results.getStringArrayList(
                SpeechRecognizer.RESULTS_RECOGNITION
            )?.firstOrNull() ?: ""

        rawText.setText(text)

        currentTransaction =
            parseCommand(text)

        showTransaction(
            currentTransaction!!
        )

        statusText.text =
            "Recognition complete. Review before saving."
    }

    override fun onPartialResults(
        partialResults: Bundle
    ) {

        partialResults
            .getStringArrayList(
                SpeechRecognizer.RESULTS_RECOGNITION
            )
            ?.firstOrNull()
            ?.let {
                rawText.setText(it)
            }
    }

    override fun onError(error: Int) {

        statusText.text =
            "Speech recognition error $error. " +
            "You can type the command manually."
    }

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onDestroy() {
        recognizer.destroy()
        super.onDestroy()
    }
}
