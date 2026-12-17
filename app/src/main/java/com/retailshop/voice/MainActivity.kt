package com.retailshop.voice

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.retailshop.voice.data.CounterpartyEntity
import com.retailshop.voice.data.NewTransactionLineRequest
import com.retailshop.voice.data.NewTransactionRequest
import com.retailshop.voice.data.SaveTxResult
import com.retailshop.voice.data.SessionManager
import com.retailshop.voice.data.ShopRepository
import com.retailshop.voice.data.StaffProfileEntity
import com.retailshop.voice.databinding.ActivityMainBinding
import com.retailshop.voice.domain.ApprovalPolicy
import com.retailshop.voice.domain.CounterpartyType
import com.retailshop.voice.domain.ExpenseCategory
import com.retailshop.voice.domain.MoneyFormat
import com.retailshop.voice.domain.PackagingConversionResult
import com.retailshop.voice.domain.PackagingConverter
import com.retailshop.voice.domain.ParsedLineItem
import com.retailshop.voice.domain.ProductMatcher
import com.retailshop.voice.domain.PromoEngine
import com.retailshop.voice.domain.ShopProduct
import com.retailshop.voice.domain.SpeechNormalizer
import com.retailshop.voice.domain.UserRole
import com.retailshop.voice.domain.VoiceCommandParser
import com.retailshop.voice.domain.WorkflowStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity(), RecognitionListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: ShopRepository
    private lateinit var recognizer: SpeechRecognizer

    private val matcher = ProductMatcher()
    private val parser = VoiceCommandParser(matcher)

    private val products = mutableListOf<ShopProduct>()
    private val customers = mutableListOf<CounterpartyEntity>()
    private val suppliers = mutableListOf<CounterpartyEntity>()
    private var selectedProduct: ShopProduct? = null
    private var parsedLineItems: List<ParsedLineItem> = emptyList()
    private var unresolvedChunks: List<String> = emptyList()

    private var confirmedRequest: NewTransactionRequest? = null
    private var confirmedExpectedNormalTotal: Double = 0.0
    private var lastSuggestedPosFee: Double? = null

    private var listeningForQuantity = false
    private var accumulatedVoiceText = ""
    private var suppressConfirmationInvalidation = false
    private var explicitSalePriceOverride = false

    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startListening()
            else binding.status.text = "Microphone permission is required."
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = ShopRepository(this)
        setupPaymentMethods()
        setupExpenseCategories()
        setupProductSelector()
        setupSpeechRecognizer()
        setupConfirmationInvalidation()
        setupButtons()

        lifecycleScope.launch {
            val migrationReport = withContext(Dispatchers.IO) {
                repository.initializeOfflineStore()
            }
            reloadCatalogAndParties()
            refreshPendingCount()

            if (migrationReport.importedTransactions > 0 || migrationReport.importedPendingProducts > 0) {
                binding.status.text =
                    "Migrated ${migrationReport.importedTransactions} legacy transactions and ${migrationReport.importedPendingProducts} pending products into offline database."
            }

            if (SessionManager.currentStaff == null) {
                showStaffLoginDialog(cancelable = false)
            } else {
                applyRoleUi()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::repository.isInitialized) {
            lifecycleScope.launch {
                reloadCatalogAndParties()
                refreshPendingCount()
                applyRoleUi()
            }
        }
    }

    private suspend fun reloadCatalogAndParties() {
        val loaded = withContext(Dispatchers.IO) { repository.getActiveCatalog() }
        val loadedCustomers = withContext(Dispatchers.IO) { repository.getCounterparties(CounterpartyType.CUSTOMER) }
        val loadedSuppliers = withContext(Dispatchers.IO) { repository.getCounterparties(CounterpartyType.SUPPLIER) }
        products.clear()
        products.addAll(loaded)
        customers.clear()
        customers.addAll(loadedCustomers)
        suppliers.clear()
        suppliers.addAll(loadedSuppliers)
        setProductSelectorChoices(products)
        refreshCounterpartyChoices()
    }

    private suspend fun refreshPendingCount() {
        val pending = withContext(Dispatchers.IO) { repository.countPendingTransactions() }
        binding.btnQueue.text = "QUEUE ($pending)"
    }

    private fun currentRole(): UserRole? {
        val staff = SessionManager.currentStaff ?: return null
        return UserRole.valueOf(staff.role)
    }

    private fun applyRoleUi() {
        val staff = SessionManager.currentStaff
        val role = currentRole()
        if (staff == null || role == null) {
            binding.staffBanner.text = "Locked — Tap Switch Staff to sign in"
            binding.btnProducts.visibility = View.GONE
            binding.btnStaff.visibility = View.GONE
            binding.btnFinance.visibility = View.GONE
            return
        }

        binding.staffBanner.text = "Signed in: ${staff.name} (${role.displayName})"
        binding.btnProducts.visibility = if (role.canManageSkusAndSuppliers()) View.VISIBLE else View.GONE
        binding.btnStaff.visibility = if (role.canManageStaff()) View.VISIBLE else View.GONE
        binding.btnFinance.visibility = if (role.canApproveOrRefund()) View.VISIBLE else View.GONE

        setupTransactionTypes(role)
        updateProductDisplay()
        updateContextualRows()
    }

    private fun setupButtons() {
        binding.btnSwitchStaff.setOnClickListener {
            showStaffLoginDialog(cancelable = SessionManager.currentStaff != null)
        }

        binding.btnQueue.setOnClickListener {
            if (SessionManager.currentStaff == null) {
                showStaffLoginDialog(cancelable = false)
                return@setOnClickListener
            }
            startActivity(Intent(this, QueueActivity::class.java))
        }

        binding.btnProducts.setOnClickListener {
            if (currentRole()?.canManageSkusAndSuppliers() == true) {
                startActivity(Intent(this, ProductCatalogActivity::class.java))
            }
        }

        binding.btnStaff.setOnClickListener {
            if (currentRole()?.canManageStaff() == true) {
                startActivity(Intent(this, StaffActivity::class.java))
            }
        }

        binding.btnPosRecon.setOnClickListener {
            if (SessionManager.currentStaff == null) {
                showStaffLoginDialog(cancelable = false)
                return@setOnClickListener
            }
            startActivity(Intent(this, PosReconciliationActivity::class.java))
        }

        binding.btnSettlements.setOnClickListener {
            if (SessionManager.currentStaff == null) {
                showStaffLoginDialog(cancelable = false)
                return@setOnClickListener
            }
            startActivity(Intent(this, SettlementsActivity::class.java))
        }

        binding.btnFinance.setOnClickListener {
            if (currentRole()?.canApproveOrRefund() == true) {
                startActivity(Intent(this, FinanceDashboardActivity::class.java))
            }
        }

        binding.speakQuantity.setOnClickListener {
            clearConfirmation()
            listeningForQuantity = true
            requestMicAndListen()
        }

        binding.speak.setOnClickListener {
            listeningForQuantity = false
            clearConfirmation()
            requestMicAndListen()
        }

        binding.speak.setOnLongClickListener {
            resetCurrentCommand()
            true
        }

        binding.btnClearCurrent.setOnClickListener {
            resetCurrentCommand()
        }

        binding.parse.setOnClickListener {
            clearConfirmation()
            interpretCommand(binding.raw.text.toString())
        }

        binding.confirm.setOnClickListener {
            confirmTransaction()
        }

        binding.save.setOnClickListener {
            saveConfirmedTransaction()
        }
    }

    private fun requestMicAndListen() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startListening()
        } else {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun showStaffLoginDialog(cancelable: Boolean) {
        lifecycleScope.launch {
            val activeStaff = withContext(Dispatchers.IO) { repository.getActiveStaff() }
            if (activeStaff.isEmpty()) return@launch

            val labels = activeStaff.map { "${it.name} (${UserRole.valueOf(it.role).displayName})" }
                .toTypedArray()

            val container = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(40, 20, 40, 8)
            }
            val spinner = android.widget.Spinner(this@MainActivity).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    labels
                )
            }
            val pinInput = EditText(this@MainActivity).apply {
                hint = "Enter PIN (default Admin PIN: 1234)"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            }
            container.addView(spinner)
            container.addView(pinInput)

            val dialog = AlertDialog.Builder(this@MainActivity)
                .setTitle("Staff Sign In")
                .setView(container)
                .setCancelable(cancelable)
                .setPositiveButton("UNLOCK", null)
                .apply {
                    if (cancelable) setNegativeButton("CANCEL", null)
                }
                .create()

            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val chosen = activeStaff[spinner.selectedItemPosition]
                    val pin = pinInput.text.toString()
                    lifecycleScope.launch {
                        val authed = withContext(Dispatchers.IO) {
                            repository.authenticateStaff(chosen.id, pin)
                        }
                        if (authed != null) {
                            SessionManager.currentStaff = authed
                            applyRoleUi()
                            resetCurrentCommand()
                            binding.status.text = if (pin == "1234" && authed.role == UserRole.ADMIN.name) {
                                "Signed in as ${authed.name}. Tip: change default PIN 1234 under STAFF."
                            } else {
                                "Signed in as ${authed.name}."
                            }
                            dialog.dismiss()
                        } else {
                            pinInput.error = "Invalid PIN"
                        }
                    }
                }
            }
            dialog.show()
        }
    }

    private fun setupTransactionTypes(role: UserRole) {
        val types = if (role.canRecordPurchaseOrExpense()) {
            listOf("Sale", "Purchase", "Expense", "POS / Transfer")
        } else {
            listOf("Sale", "POS / Transfer")
        }
        val currentSelection = binding.typeSpinner.selectedItem?.toString()
        binding.typeSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            types
        )
        if (currentSelection != null) {
            selectSpinnerValue(binding.typeSpinner, currentSelection)
        }
    }

    private fun setupPaymentMethods() {
        val methods = listOf("Cash", "Bank/POS", "Credit")
        binding.paymentSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            methods
        )
    }

    private fun setupExpenseCategories() {
        binding.expenseCategorySpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            ExpenseCategory.labels()
        )
    }

    private fun refreshCounterpartyChoices() {
        val type = binding.typeSpinner.selectedItem?.toString() ?: "Sale"
        val list = if (type == "Purchase") suppliers else customers
        val names = list.map { it.name }
        binding.counterpartySelector.threshold = 0
        binding.counterpartySelector.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, names)
        )
        binding.counterpartySelector.setOnClickListener { binding.counterpartySelector.showDropDown() }
    }

    private fun updateContextualRows() {
        val type = binding.typeSpinner.selectedItem?.toString() ?: "Sale"
        val payment = binding.paymentSpinner.selectedItem?.toString() ?: "Cash"

        binding.expenseCategoryRow.visibility = if (type == "Expense") View.VISIBLE else View.GONE
        binding.posFeeHintRow.visibility = if (type == "POS / Transfer") View.VISIBLE else View.GONE

        val showParty = type == "Purchase" || (type == "Sale" && payment == "Credit")
        binding.counterpartyRow.visibility = if (showParty) View.VISIBLE else View.GONE
        binding.counterpartyLabel.text = when {
            type == "Purchase" -> "Supplier (required for Credit purchase)"
            else -> "Customer / Debtor (required for Credit sale)"
        }
        refreshCounterpartyChoices()
    }

    private fun setProductSelectorChoices(candidates: List<ShopProduct>) {
        val productNames = candidates.map { productDisplayName(it) }
        binding.productSelector.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, productNames)
        )
    }

    private fun setupProductSelector() {
        setProductSelectorChoices(products)
        binding.productSelector.threshold = 0
        binding.productSelector.setOnClickListener { binding.productSelector.showDropDown() }
        binding.productSelector.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) binding.productSelector.showDropDown()
        }
        binding.productSelector.setOnItemClickListener { parent, _, position, _ ->
            val selectedText = parent.getItemAtPosition(position).toString()
            val sku = selectedText.substringAfterLast("—").trim()
            selectedProduct = products.firstOrNull { it.sku.equals(sku, ignoreCase = true) }

            val hadConfirm = confirmedRequest != null
            suppressConfirmationInvalidation = true
            val type = binding.typeSpinner.selectedItem?.toString().orEmpty()
            val defaultAmt = if (type == "Purchase") selectedProduct?.unitCost else selectedProduct?.sellPrice
            if (!defaultAmt.isNullOrBlank() && defaultAmt != "0") {
                binding.amountInput.setText(defaultAmt)
            }
            suppressConfirmationInvalidation = false

            updateProductDisplay()
            clearConfirmation()
            if (hadConfirm) {
                binding.status.text = "CHANGED AFTER CONFIRMATION: Review and confirm again."
            }
        }
    }

    private fun invalidateConfirmationAfterManualEdit() {
        if (!suppressConfirmationInvalidation && confirmedRequest != null) {
            confirmedRequest = null
            binding.status.text = "CHANGED AFTER CONFIRMATION: Review and confirm the transaction again."
        }
    }

    private fun setupConfirmationInvalidation() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                invalidateConfirmationAfterManualEdit()
            }
            override fun afterTextChanged(s: Editable?) {}
        }
        val amountWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!suppressConfirmationInvalidation) explicitSalePriceOverride = true
                invalidateConfirmationAfterManualEdit()
            }
            override fun afterTextChanged(s: Editable?) {}
        }

        binding.quantityInput.addTextChangedListener(watcher)
        binding.discountInput.addTextChangedListener(watcher)
        binding.amountInput.addTextChangedListener(amountWatcher)
        binding.counterpartySelector.addTextChangedListener(watcher)

        fun invalidatingSpinnerListener(onChanged: (() -> Unit)? = null): AdapterView.OnItemSelectedListener {
            return object : AdapterView.OnItemSelectedListener {
                private var firstSelection = true
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    onChanged?.invoke()
                    if (firstSelection) firstSelection = false
                    else invalidateConfirmationAfterManualEdit()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        binding.paymentSpinner.onItemSelectedListener = invalidatingSpinnerListener { updateContextualRows() }
        binding.typeSpinner.onItemSelectedListener = invalidatingSpinnerListener { updateContextualRows() }
        binding.expenseCategorySpinner.onItemSelectedListener = invalidatingSpinnerListener()
    }

    private fun setupSpeechRecognizer() {
        val offlineAvailable = SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        binding.mode.text = if (offlineAvailable) {
            "Retail Voice — Offline recognizer available"
        } else {
            "Retail Voice — System recognizer"
        }
        recognizer = if (offlineAvailable) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        } else {
            SpeechRecognizer.createSpeechRecognizer(this)
        }
        recognizer.setRecognitionListener(this)
    }

    private fun startListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        recognizer.startListening(intent)
        binding.status.text = if (listeningForQuantity) "Listening for quantity..." else "Listening for transaction..."
    }

    private fun interpretCommand(originalText: String) {
        val role = currentRole() ?: return
        suppressConfirmationInvalidation = true
        setProductSelectorChoices(products)

        val result = parser.parse(originalText, products)
        explicitSalePriceOverride = result.explicitUnitPriceOverride
        parsedLineItems = result.lineItems
        unresolvedChunks = result.unresolvedChunks

        if (!role.canRecordPurchaseOrExpense() &&
            (result.commandType == "Purchase" || result.commandType == "Expense")
        ) {
            binding.status.text = "⚠ ${result.commandType} requires Admin or Supervisor role."
            suppressConfirmationInvalidation = false
            return
        }

        selectSpinnerValue(binding.typeSpinner, result.commandType)
        selectSpinnerValue(binding.paymentSpinner, result.paymentMethod)
        selectSpinnerValue(binding.expenseCategorySpinner, result.expenseCategory)
        if (result.reference.isNotBlank()) {
            binding.counterpartySelector.setText(result.reference, false)
        }
        updateContextualRows()

        if (result.singleProduct != null) {
            selectedProduct = result.singleProduct
            binding.productSelector.setText(productDisplayName(result.singleProduct), false)
            updateProductDisplay()
        } else {
            selectedProduct = null
            if (result.familyHint.isNotBlank()) {
                val narrowed = matcher.narrowedProductsForHint(result.familyHint, products)
                if (narrowed.isNotEmpty()) setProductSelectorChoices(narrowed)
                binding.productSelector.setText("", false)
                binding.productSelector.post {
                    binding.productSelector.requestFocus()
                    binding.productSelector.showDropDown()
                }
            } else {
                binding.productSelector.setText("", false)
            }

            binding.productMatch.text = when (result.commandType) {
                "Expense" -> "Expense (${result.expenseCategory}) — no stock SKU required."
                "POS / Transfer" -> "POS / Transfer — no stock SKU required."
                else -> when {
                    unresolvedChunks.isNotEmpty() ->
                        "⚠ Unresolved product line(s): ${unresolvedChunks.joinToString(" | ")}"
                    result.familyHint.isNotBlank() ->
                        "⚠ Choose exact ${result.familyHint} from the filtered list."
                    else -> "⚠ Product unclear — search and select the correct product."
                }
            }
        }

        binding.quantityInput.setText(result.quantityText)
        binding.amountInput.setText(result.amountText)
        binding.discountInput.setText("")

        if (result.commandType == "POS / Transfer") {
            val principalVal = result.principal.replace(",", "").toDoubleOrNull() ?: 0.0
            lifecycleScope.launch {
                val suggested = withContext(Dispatchers.IO) {
                    repository.lookupSuggestedPosFee(result.posType, principalVal)
                }
                lastSuggestedPosFee = suggested
                binding.posFeeHintText.text = if (suggested != null) {
                    "Fee-Band Suggestion (${result.posType}, ₦${MoneyFormat.format(principalVal)}): ₦${MoneyFormat.format(suggested)}"
                } else {
                    "Fee-Band Suggestion: No matching band"
                }
                binding.parsed.text = buildSingleReviewText(suggested)
            }
        } else {
            lastSuggestedPosFee = null
        }

        binding.parsed.text = if (parsedLineItems.size >= 2) {
            buildMultiLineReview(
                result.commandType, parsedLineItems,
                binding.paymentSpinner.selectedItem.toString(),
                result.account, result.paymentChannel,
                binding.counterpartySelector.text.toString().ifBlank { result.reference }
            )
        } else {
            buildSingleReviewText(lastSuggestedPosFee)
        }

        binding.status.text = when (result.commandType) {
            "Expense" -> "Expense captured (${result.expenseCategory}). Check description and amount before confirming."
            "POS / Transfer" -> "POS / Transfer captured. Check type, principal, fee & account."
            else -> when {
                parsedLineItems.size >= 2 -> "${parsedLineItems.size} product lines captured. Review before confirming."
                result.singleProduct != null -> "Catalogue match found. Check quantity before confirming."
                else -> "No safe catalogue match. Select product manually."
            }
        }
        suppressConfirmationInvalidation = false
    }

    private fun confirmTransaction() {
        val staff = SessionManager.currentStaff ?: run {
            showStaffLoginDialog(cancelable = false)
            return
        }
        val role = UserRole.valueOf(staff.role)
        val type = binding.typeSpinner.selectedItem.toString()
        val payment = binding.paymentSpinner.selectedItem.toString()
        val speech = binding.raw.text.toString()
        val account = parser.detectAccount(speech)
        val detectedChannel = parser.detectPaymentChannel(speech, products)
        val channel = if (
            detectedChannel.isBlank() && payment == "Bank/POS" && account.isNotBlank() &&
            (type == "Purchase" || type == "Expense")
        ) "Outgoing Transfer" else detectedChannel

        val partyText = binding.counterpartySelector.text.toString().trim()
        val reference = partyText.ifBlank { parser.extractReference(speech) }
        val matchedPartyId = when (type) {
            "Purchase" -> suppliers.firstOrNull { it.name.equals(reference, ignoreCase = true) }?.id
            "Sale" -> customers.firstOrNull { it.name.equals(reference, ignoreCase = true) }?.id
            else -> null
        }

        if (!role.canRecordPurchaseOrExpense() && (type == "Purchase" || type == "Expense")) {
            binding.status.text = "NOT CONFIRMED: $type requires Admin or Supervisor profile."
            return
        }

        if ((type == "Sale" || type == "Purchase") && payment == "Credit" && reference.isBlank()) {
            val needed = if (type == "Sale") "Customer" else "Supplier"
            binding.status.text = "NOT CONFIRMED: $needed name is required for Credit $type."
            return
        }

        if (payment == "Bank/POS" && type != "POS / Transfer" && account.isBlank()) {
            binding.status.text = "NOT CONFIRMED: Name account/provider (PalmPay, OPay, Kuda, Warpspeed/Moniepoint)."
            return
        }
        if (payment == "Bank/POS" && type != "POS / Transfer" && channel.isBlank()) {
            binding.status.text = "NOT CONFIRMED: Payment channel required for Bank/POS."
            return
        }

        val req: NewTransactionRequest
        var expectedNormalTotal = 0.0

        when {
            (type == "Sale" || type == "Purchase") && parsedLineItems.size >= 2 -> {
                val builtLines = mutableListOf<NewTransactionLineRequest>()
                var grossSum = 0.0
                for (line in parsedLineItems) {
                    val qty = line.quantity.replace(",", "").toDoubleOrNull() ?: 0.0
                    when (val conv = PackagingConverter.resolve(line.product, qty, line.spokenUnit, type, null)) {
                        is PackagingConversionResult.Blocked -> {
                            binding.status.text = "NOT CONFIRMED: ${conv.reason}"
                            return
                        }
                        is PackagingConversionResult.Converted -> {
                            val lineTotal = if (type == "Sale" && line.spokenUnit.isBlank()) {
                                PromoEngine.promotionTotal(line.product, qty)
                                    ?: MoneyFormat.round2(qty * conv.unitPriceOrCost)
                            } else {
                                MoneyFormat.round2(qty * conv.unitPriceOrCost)
                            }
                            val effectiveUnit = if (qty > 0) MoneyFormat.round2(lineTotal / qty) else conv.unitPriceOrCost
                            grossSum += lineTotal
                            builtLines.add(
                                NewTransactionLineRequest(
                                    sku = line.product.sku,
                                    productName = line.product.name,
                                    quantity = qty,
                                    unitLabel = line.spokenUnit.ifBlank { line.product.saleUnit },
                                    baseQty = conv.baseQty,
                                    stockGroupSku = conv.stockGroupSku,
                                    unitPriceOrCost = effectiveUnit,
                                    lineTotal = lineTotal,
                                    unitCostSnapshot = line.product.costDouble()
                                )
                            )
                        }
                    }
                }
                val explicitDiscount = binding.discountInput.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                expectedNormalTotal = MoneyFormat.round2(grossSum)
                val netTotal = MoneyFormat.round2((grossSum - explicitDiscount).coerceAtLeast(0.0))

                req = NewTransactionRequest(
                    commandType = type,
                    paymentMethod = payment,
                    accountProvider = account,
                    paymentChannel = channel,
                    counterpartyRef = reference,
                    counterpartyId = matchedPartyId,
                    description = "${builtLines.size} items",
                    discountAmount = explicitDiscount,
                    totalAmount = netTotal,
                    rawText = speech,
                    lines = builtLines
                )
            }

            type == "Sale" || type == "Purchase" -> {
                val product = selectedProduct ?: run {
                    binding.status.text = "NOT CONFIRMED: Select the correct product first."
                    return
                }
                val qty = binding.quantityInput.text.toString().trim().replace(",", "").toDoubleOrNull()
                if (qty == null || qty <= 0.0) {
                    binding.status.text = "NOT CONFIRMED: Enter a valid quantity."
                    return
                }
                val typedAmount = binding.amountInput.text.toString().trim().replace(",", "").toDoubleOrNull()
                val spokenUnit = parser.detectSpokenUnit(speech)
                val conv = PackagingConverter.resolve(
                    product = product,
                    quantity = qty,
                    spokenUnit = spokenUnit,
                    commandType = type,
                    explicitUnitAmount = typedAmount
                )
                if (conv is PackagingConversionResult.Blocked) {
                    binding.status.text = "NOT CONFIRMED: ${conv.reason}"
                    return
                }
                val converted = conv as PackagingConversionResult.Converted

                val promoTotal = if (type == "Sale" && !explicitSalePriceOverride && spokenUnit.isBlank()) {
                    PromoEngine.promotionTotal(product, qty)
                } else null

                val normalLineTotal = if (type == "Sale") {
                    PromoEngine.promotionTotal(product, qty)
                        ?: MoneyFormat.round2(qty * product.priceDouble())
                } else {
                    MoneyFormat.round2(qty * converted.unitPriceOrCost)
                }
                expectedNormalTotal = normalLineTotal

                val grossTotal = promoTotal ?: MoneyFormat.round2(qty * converted.unitPriceOrCost)
                val explicitDiscount = binding.discountInput.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                val priceOverrideDiscount = if (type == "Sale" && explicitSalePriceOverride) {
                    (normalLineTotal - grossTotal).coerceAtLeast(0.0)
                } else 0.0
                val totalDiscount = MoneyFormat.round2(explicitDiscount + priceOverrideDiscount)
                val netTotal = MoneyFormat.round2((grossTotal - explicitDiscount).coerceAtLeast(0.0))
                val effectiveUnit = MoneyFormat.round2(netTotal / qty)

                req = NewTransactionRequest(
                    commandType = type,
                    paymentMethod = payment,
                    accountProvider = account,
                    paymentChannel = channel,
                    counterpartyRef = reference,
                    counterpartyId = matchedPartyId,
                    description = product.name,
                    discountAmount = totalDiscount,
                    totalAmount = netTotal,
                    rawText = speech,
                    lines = listOf(
                        NewTransactionLineRequest(
                            sku = product.sku,
                            productName = product.name,
                            quantity = qty,
                            unitLabel = spokenUnit.ifBlank { product.saleUnit },
                            baseQty = converted.baseQty,
                            stockGroupSku = converted.stockGroupSku,
                            unitPriceOrCost = effectiveUnit,
                            lineTotal = netTotal,
                            unitCostSnapshot = product.costDouble()
                        )
                    )
                )
            }

            type == "Expense" -> {
                val desc = parser.extractExpenseDescription(speech)
                val amt = binding.amountInput.text.toString().trim().replace(",", "").toDoubleOrNull()
                if (desc.isBlank() || amt == null || amt <= 0.0) {
                    binding.status.text = "NOT CONFIRMED: Expense description and amount are required."
                    return
                }
                val category = binding.expenseCategorySpinner.selectedItem?.toString()
                    ?: ExpenseCategory.MISCELLANEOUS.label
                expectedNormalTotal = amt
                req = NewTransactionRequest(
                    commandType = type,
                    paymentMethod = payment,
                    accountProvider = account,
                    paymentChannel = channel,
                    counterpartyRef = reference,
                    expenseCategory = category,
                    description = desc,
                    totalAmount = MoneyFormat.round2(amt),
                    rawText = speech
                )
            }

            else -> {
                val posType = parser.detectPosType(speech)
                val principal = parser.extractPosPrincipal(speech).replace(",", "").toDoubleOrNull() ?: 0.0
                val spokenFee = parser.extractPosFee(speech).replace(",", "").toDoubleOrNull()
                val fee = spokenFee ?: lastSuggestedPosFee ?: 0.0
                val providerCharge = parser.extractProviderCharge(speech).replace(",", "").toDoubleOrNull() ?: 0.0
                if (posType.isBlank() || principal <= 0.0 || account.isBlank() || channel.isBlank()) {
                    binding.status.text = "NOT CONFIRMED: POS type, principal, account/provider & channel required."
                    return
                }
                expectedNormalTotal = principal
                req = NewTransactionRequest(
                    commandType = type,
                    paymentMethod = payment,
                    accountProvider = account,
                    paymentChannel = channel,
                    counterpartyRef = reference,
                    description = posType,
                    posType = posType,
                    principalAmount = MoneyFormat.round2(principal),
                    feeCharged = MoneyFormat.round2(fee),
                    providerCharge = MoneyFormat.round2(providerCharge),
                    totalAmount = MoneyFormat.round2(fee - providerCharge),
                    rawText = speech
                )
            }
        }

        val decision = ApprovalPolicy.evaluate(
            actorRole = role,
            commandType = req.commandType,
            posType = req.posType,
            paymentChannel = req.paymentChannel,
            expectedNormalTotal = expectedNormalTotal,
            discountAmount = req.discountAmount
        )

        confirmedRequest = req
        confirmedExpectedNormalTotal = expectedNormalTotal

        val reviewBody = if (parsedLineItems.size >= 2) {
            buildMultiLineReview(type, parsedLineItems, payment, account, channel, reference)
        } else {
            buildSingleReviewText(lastSuggestedPosFee)
        }

        val approvalNote = if (decision.requiresSupervisorApproval) {
            "\n\n⚠ SUPERVISOR APPROVAL NEEDED: ${decision.reason}"
        } else {
            "\n\n✓ TRANSACTION CONFIRMED (Auto-Approved)"
        }
        binding.parsed.text = reviewBody + approvalNote
        binding.status.text = if (decision.requiresSupervisorApproval) {
            "Confirmed — Save will submit as Pending or ask for Supervisor PIN."
        } else {
            "Confirmed. Tap SAVE CONFIRMED TRANSACTION."
        }
    }

    private fun saveConfirmedTransaction() {
        val staff = SessionManager.currentStaff ?: run {
            showStaffLoginDialog(cancelable = false)
            return
        }
        val req = confirmedRequest ?: run {
            binding.status.text = "NOT SAVED: Confirm the transaction first."
            return
        }
        val role = UserRole.valueOf(staff.role)
        val decision = ApprovalPolicy.evaluate(
            actorRole = role,
            commandType = req.commandType,
            posType = req.posType,
            paymentChannel = req.paymentChannel,
            expectedNormalTotal = confirmedExpectedNormalTotal,
            discountAmount = req.discountAmount
        )

        if (decision.requiresSupervisorApproval && !role.canApproveOrRefund()) {
            AlertDialog.Builder(this)
                .setTitle("Supervisor Approval Required")
                .setMessage("${decision.reason}\n\nSubmit as Pending for later review, or have a Supervisor/Admin enter their PIN now to authorize immediately.")
                .setPositiveButton("SUPERVISOR PIN NOW") { _, _ ->
                    promptSupervisorOverrideAndSave(staff, req)
                }
                .setNeutralButton("SAVE AS PENDING") { _, _ ->
                    executeSave(staff, req, overrideApprover = null, forceDuplicate = false)
                }
                .setNegativeButton("CANCEL", null)
                .show()
        } else {
            executeSave(staff, req, overrideApprover = null, forceDuplicate = false)
        }
    }

    private fun promptSupervisorOverrideAndSave(cashier: StaffProfileEntity, req: NewTransactionRequest) {
        lifecycleScope.launch {
            val approvers = withContext(Dispatchers.IO) {
                repository.getActiveStaff().filter { UserRole.valueOf(it.role).canApproveOrRefund() }
            }
            if (approvers.isEmpty()) {
                executeSave(cashier, req, null, false)
                return@launch
            }
            val layout = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(40, 16, 40, 8)
            }
            val spinner = android.widget.Spinner(this@MainActivity).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    approvers.map { "${it.name} (${UserRole.valueOf(it.role).displayName})" }
                )
            }
            val pinInput = EditText(this@MainActivity).apply {
                hint = "Supervisor / Admin PIN"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            }
            layout.addView(spinner)
            layout.addView(pinInput)

            AlertDialog.Builder(this@MainActivity)
                .setTitle("Supervisor Authorization")
                .setView(layout)
                .setPositiveButton("APPROVE & SAVE") { _, _ ->
                    val chosen = approvers[spinner.selectedItemPosition]
                    val pin = pinInput.text.toString()
                    lifecycleScope.launch {
                        val authed = withContext(Dispatchers.IO) { repository.authenticateStaff(chosen.id, pin) }
                        if (authed != null) {
                            executeSave(cashier, req, overrideApprover = authed, forceDuplicate = false)
                        } else {
                            binding.status.text = "NOT SAVED: Invalid Supervisor PIN."
                        }
                    }
                }
                .setNegativeButton("CANCEL", null)
                .show()
        }
    }

    private fun executeSave(
        actor: StaffProfileEntity,
        req: NewTransactionRequest,
        overrideApprover: StaffProfileEntity?,
        forceDuplicate: Boolean
    ) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                repository.saveTransaction(
                    actor = actor,
                    req = req,
                    expectedNormalTotal = confirmedExpectedNormalTotal,
                    overrideApprover = overrideApprover,
                    forceDuplicate = forceDuplicate
                )
            }
            when (result) {
                is SaveTxResult.DuplicateBlocked -> {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Possible Duplicate Transaction")
                        .setMessage("An identical transaction (#${result.existingTxId}) was saved within the last 5 minutes. Save anyway?")
                        .setPositiveButton("SAVE ANYWAY") { _, _ ->
                            executeSave(actor, req, overrideApprover, forceDuplicate = true)
                        }
                        .setNegativeButton("CANCEL", null)
                        .show()
                }
                is SaveTxResult.Saved -> {
                    reloadCatalogAndParties()
                    refreshPendingCount()
                    resetCurrentCommand()
                    binding.status.text = if (result.status == WorkflowStatus.PENDING) {
                        "SAVED AS PENDING (#${result.txId}): Awaiting Supervisor approval."
                    } else {
                        "SAVED & APPROVED (#${result.txId}): Posted to offline ledger."
                    }
                }
            }
        }
    }

    private fun updateProductDisplay() {
        val product = selectedProduct
        if (product == null) {
            binding.productMatch.text = "No product selected"
            return
        }
        val canViewCosts = currentRole()?.canViewCosts() == true
        val priceText = if (product.sellPrice.isNotBlank() && product.sellPrice != "0") " | Sell ₦${product.sellPrice}" else ""
        val costText = if (canViewCosts && product.unitCost.isNotBlank() && product.unitCost != "0") " | Cost ₦${product.unitCost}" else ""
        binding.productMatch.text = "Selected: ${product.name} | ${product.size} | ${product.saleUnit} | SKU ${product.sku}$priceText$costText"
    }

    private fun productDisplayName(product: ShopProduct): String =
        "${product.name} ${product.size} ${product.saleUnit} — ${product.sku}".replace(Regex("\\s+"), " ").trim()

    private fun buildMultiLineReview(
        type: String,
        lines: List<ParsedLineItem>,
        payment: String,
        account: String,
        channel: String,
        reference: String
    ): String {
        var grandTotal = 0.0
        val body = lines.mapIndexed { index, line ->
            val qty = line.quantity.toDoubleOrNull() ?: 0.0
            val conv = PackagingConverter.resolve(line.product, qty, line.spokenUnit, type, null)
            val lineTotalStr = when (conv) {
                is PackagingConversionResult.Blocked -> conv.reason
                is PackagingConversionResult.Converted -> {
                    val total = if (type == "Sale" && line.spokenUnit.isBlank()) {
                        PromoEngine.promotionTotal(line.product, qty) ?: (qty * conv.unitPriceOrCost)
                    } else qty * conv.unitPriceOrCost
                    grandTotal += total
                    "₦${MoneyFormat.format(total)} (${conv.note})"
                }
            }
            "${index + 1}. ${line.product.sku} | ${line.product.name} → $lineTotalStr"
        }.joinToString("\n")

        val discount = binding.discountInput.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
        val net = (grandTotal - discount).coerceAtLeast(0.0)
        return """
            REVIEW MULTI-LINE TRANSACTION
            Type: $type | Lines: ${lines.size}
            $body
            Discount: ₦${MoneyFormat.format(discount)}
            GRAND TOTAL: ₦${MoneyFormat.format(net)}
            Payment: $payment | Account: ${account.ifBlank { "n/a" }} | Channel: ${channel.ifBlank { "n/a" }}
            Party/Ref: ${reference.ifBlank { "n/a" }}
        """.trimIndent()
    }

    private fun buildSingleReviewText(suggestedPosFee: Double? = null): String {
        val type = binding.typeSpinner.selectedItem?.toString() ?: "Sale"
        val product = selectedProduct
        val speech = binding.raw.text.toString()
        val payment = binding.paymentSpinner.selectedItem?.toString() ?: "Cash"
        val account = parser.detectAccount(speech)
        val channel = parser.detectPaymentChannel(speech, products)
        val partyRef = binding.counterpartySelector.text.toString().trim().ifBlank { parser.extractReference(speech) }

        return when (type) {
            "Expense" -> """
                REVIEW EXPENSE
                Category: ${binding.expenseCategorySpinner.selectedItem ?: ExpenseCategory.MISCELLANEOUS.label}
                Description: ${parser.extractExpenseDescription(speech).ifBlank { "NOT CAPTURED" }}
                Amount: ₦${binding.amountInput.text}
                Payment: $payment | Account: ${account.ifBlank { "n/a" }}
            """.trimIndent()

            "POS / Transfer" -> {
                val spokenFee = parser.extractPosFee(speech)
                val feeDisplay = when {
                    spokenFee.isNotBlank() -> spokenFee
                    suggestedPosFee != null -> "${MoneyFormat.format(suggestedPosFee)} (Fee-Band)"
                    else -> "0"
                }
                """
                    REVIEW POS / TRANSFER
                    Transaction: ${parser.detectPosType(speech).ifBlank { "NOT CAPTURED" }}
                    Principal: ₦${parser.extractPosPrincipal(speech).ifBlank { "NOT CAPTURED" }}
                    Fee Charged: ₦$feeDisplay
                    Provider Charge: ₦${parser.extractProviderCharge(speech).ifBlank { "0" }}
                    Account: ${account.ifBlank { "NOT CAPTURED" }}
                    Channel: ${channel.ifBlank { "NOT CAPTURED" }}
                """.trimIndent()
            }

            else -> {
                val qty = binding.quantityInput.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                val unitAmt = binding.amountInput.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                val discount = binding.discountInput.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0
                val promo = if (type == "Sale" && !explicitSalePriceOverride) PromoEngine.promotionTotal(product, qty) else null
                val gross = promo ?: (qty * unitAmt)
                val net = (gross - discount).coerceAtLeast(0.0)
                """
                    REVIEW TRANSACTION
                    Type: $type | SKU: ${product?.sku ?: "NOT SELECTED"}
                    Product: ${product?.name ?: "NOT SELECTED"} (${product?.size.orEmpty()})
                    Qty: ${binding.quantityInput.text} ${parser.detectSpokenUnit(speech).ifBlank { product?.saleUnit.orEmpty() }}
                    Unit Price/Cost: ₦${binding.amountInput.text} | Discount: ₦${MoneyFormat.format(discount)}
                    Total: ₦${MoneyFormat.format(net)}
                    Payment: $payment | Account: ${account.ifBlank { "n/a" }} | Channel: ${channel.ifBlank { "n/a" }}
                    Party/Ref: ${partyRef.ifBlank { "n/a" }}
                """.trimIndent()
            }
        }
    }

    private fun selectSpinnerValue(spinner: android.widget.Spinner, value: String) {
        for (i in 0 until spinner.count) {
            if (spinner.getItemAtPosition(i).toString() == value) {
                spinner.setSelection(i)
                return
            }
        }
    }

    private fun clearConfirmation() {
        confirmedRequest = null
    }

    private fun resetCurrentCommand() {
        try { recognizer.cancel() } catch (_: Exception) {}
        suppressConfirmationInvalidation = true
        confirmedRequest = null
        parsedLineItems = emptyList()
        unresolvedChunks = emptyList()
        accumulatedVoiceText = ""
        explicitSalePriceOverride = false
        listeningForQuantity = false
        lastSuggestedPosFee = null

        binding.raw.setText("")
        binding.parsed.text = ""
        selectedProduct = null
        binding.productSelector.setText("", false)
        binding.productMatch.text = ""
        binding.quantityInput.setText("")
        binding.amountInput.setText("")
        binding.discountInput.setText("")
        binding.counterpartySelector.setText("", false)
        binding.posFeeHintText.text = "Suggested POS fee: —"
        selectSpinnerValue(binding.typeSpinner, "Sale")
        selectSpinnerValue(binding.paymentSpinner, "Cash")
        selectSpinnerValue(binding.expenseCategorySpinner, ExpenseCategory.MISCELLANEOUS.label)
        updateContextualRows()
        suppressConfirmationInvalidation = false
    }

    override fun onResults(results: Bundle) {
        val alternatives = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
        if (listeningForQuantity) {
            listeningForQuantity = false
            clearConfirmation()
            var qty = ""
            var heard = ""
            for (c in alternatives) {
                val p = SpeechNormalizer.parseSpokenQuantity(c)
                if (p.isNotBlank()) { qty = p; heard = c; break }
            }
            if (qty.isNotBlank()) {
                binding.quantityInput.setText(qty)
                binding.parsed.text = buildSingleReviewText(lastSuggestedPosFee)
                binding.status.text = "Quantity heard as \"$heard\" → $qty."
            } else {
                binding.status.text = "Quantity not understood: \"${alternatives.firstOrNull().orEmpty()}\""
            }
            return
        }

        val latest = alternatives.firstOrNull()?.trim().orEmpty()
        if (latest.isNotBlank()) {
            accumulatedVoiceText = listOf(accumulatedVoiceText.trim(), latest)
                .filter { it.isNotBlank() }.joinToString(" ").trim()
        }
        binding.raw.setText(accumulatedVoiceText)
        clearConfirmation()
        interpretCommand(accumulatedVoiceText)
    }

    override fun onPartialResults(partialResults: Bundle) {
        if (listeningForQuantity) return
        partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { partial ->
            val preview = listOf(accumulatedVoiceText.trim(), partial.trim())
                .filter { it.isNotBlank() }.joinToString(" ").trim()
            binding.raw.setText(preview)
        }
    }

    override fun onError(error: Int) {
        listeningForQuantity = false
        binding.status.text = "Speech error $error. You can type manually."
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
