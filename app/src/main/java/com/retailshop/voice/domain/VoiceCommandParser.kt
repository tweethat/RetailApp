package com.retailshop.voice.domain

import java.util.Locale

class VoiceCommandParser(
    private val matcher: ProductMatcher = ProductMatcher()
) {

    fun parse(originalText: String, products: List<ShopProduct>): ParsedCommandResult {
        val text = SpeechNormalizer.normalize(originalText)
        val type = detectTransactionType(text, products)

        val multiParse = if (type == "Sale" || type == "Purchase") {
            parseMultipleProductLines(originalText, products)
        } else {
            MultiLineParse(emptyList(), emptyList())
        }

        val isMultiLine = multiParse.items.size >= 2

        val payment = if (type == "POS / Transfer") {
            when (detectPosType(originalText)) {
                "Withdrawal", "Cash Deposit / Instant Transfer" -> "Cash"
                else -> detectPayment(originalText)
            }
        } else {
            detectPayment(originalText)
        }

        val suggestedProduct = if (!isMultiLine && (type == "Sale" || type == "Purchase")) {
            if (multiParse.unresolvedChunks.isNotEmpty()) null
            else matcher.findProduct(text, products)
        } else {
            null
        }

        val familyHint = if (!isMultiLine && suggestedProduct == null && (type == "Sale" || type == "Purchase")) {
            matcher.productFamilyHint(text)
        } else {
            ""
        }

        val quantityText = if (!isMultiLine && (type == "Sale" || type == "Purchase")) {
            extractQuantity(text, suggestedProduct)
        } else {
            ""
        }

        val explicitPriceOverride = !isMultiLine && type == "Sale" && extractNumberAfter(text, "price").isNotBlank()

        val spokenAmount = if (type == "POS / Transfer" || isMultiLine) {
            ""
        } else {
            val labelled = extractNumberAfter(text, "amount", "price", "cost")
            if (labelled.isNotBlank()) labelled
            else if (type == "Expense") {
                Regex("""\b[\d,]+(?:\.\d+)?\b""").find(text)?.value?.replace(",", "").orEmpty()
            } else ""
        }

        val catalogueAmount = when {
            isMultiLine -> ""
            type == "Sale" -> suggestedProduct?.sellPrice.orEmpty()
            type == "Purchase" -> suggestedProduct?.unitCost.orEmpty()
            else -> ""
        }

        return ParsedCommandResult(
            commandType = type,
            paymentMethod = payment,
            lineItems = multiParse.items,
            unresolvedChunks = multiParse.unresolvedChunks,
            singleProduct = suggestedProduct,
            familyHint = familyHint,
            quantityText = quantityText,
            amountText = spokenAmount.ifBlank { catalogueAmount },
            explicitUnitPriceOverride = explicitPriceOverride,
            expenseDescription = if (type == "Expense") extractExpenseDescription(originalText) else "",
            expenseCategory = if (type == "Expense") detectExpenseCategory(originalText) else ExpenseCategory.MISCELLANEOUS.label,
            posType = if (type == "POS / Transfer") detectPosType(originalText) else "",
            principal = if (type == "POS / Transfer") extractPosPrincipal(originalText) else "",
            fee = if (type == "POS / Transfer") extractPosFee(originalText) else "",
            providerCharge = if (type == "POS / Transfer") extractProviderCharge(originalText) else "",
            account = detectAccount(originalText),
            paymentChannel = detectPaymentChannel(originalText, products),
            reference = extractReference(originalText)
        )
    }

    private data class MultiLineParse(
        val items: List<ParsedLineItem>,
        val unresolvedChunks: List<String>
    )

    private fun protectProductAndPhrases(text: String): String {
        return text
            .replace(Regex("""\bbenson\s+and\s+hedges\b""", RegexOption.IGNORE_CASE), "benson & hedges")
            .replace(Regex("""\bpepper\s+and\s+onion\b""", RegexOption.IGNORE_CASE), "pepper & onion")
            .replace(Regex("""\bm\s+and\s+b\b""", RegexOption.IGNORE_CASE), "m & b")
    }

    private fun isModifierOnlyChunk(chunk: String): Boolean {
        val norm = SpeechNormalizer.normalize(chunk)
            .replace(Regex("""\b(via|by|with|on|to|for|paid|pay|using)\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (norm.isBlank()) return true
        val modifierRegex = Regex(
            """^(?:cash|bank|pos|credit|transfer|incoming transfer|outgoing transfer|card swipe|swipe|palmpay|palm pay|opay|o pay|kuda|warpspeed|moniepoint|discount\s+\d+(?:\.\d+)?|(?:customer|supplier|ref|reference)\s+.+)$"""
        )
        return modifierRegex.matches(norm)
    }

    private fun parseMultipleProductLines(originalText: String, products: List<ShopProduct>): MultiLineParse {
        val protectedText = protectProductAndPhrases(originalText)
        val rawChunks = protectedText
            .replace(Regex("""(?<!\d)\s*,\s*(?!\d)"""), " | ")
            .replace(Regex("""\s+\band\b\s+""", RegexOption.IGNORE_CASE), " | ")
            .split("|")
            .map { it.trim() }
            .filter { it.isNotBlank() && !isModifierOnlyChunk(it) }

        if (rawChunks.size >= 2) {
            return resolveChunks(rawChunks, products)
        }

        // Fallback for continuous speech without commas or "and" (e.g., "sell 2 coke 50cl 3 fanta 50cl")
        val normWithoutVerb = SpeechNormalizer.normalize(protectedText)
            .replace(Regex("""^(?:sell|sale|sold|buy|bought|purchase|purchased)\s+"""), "")
        val boundaryRegex = Regex(
            """(?<=[a-z])\s+(?=(?:\d+|one|won|two|to|too|three|tree|four|for|five|six|seven|eight|ate|nine|ten|eleven|twelve|half)\s+(?!cl\b|ml\b|l\b|g\b|kg\b|in\b|for\b|naira\b|cash\b|bank\b|pos\b|credit\b|transfer\b)[a-z])"""
        )
        val autoChunks = normWithoutVerb.split(boundaryRegex)
            .map { it.trim() }
            .filter { it.isNotBlank() && !isModifierOnlyChunk(it) }

        if (autoChunks.size >= 2) {
            val autoResult = resolveChunks(autoChunks, products)
            if (autoResult.items.size >= 2 && autoResult.unresolvedChunks.isEmpty()) {
                return autoResult
            }
        }

        return MultiLineParse(emptyList(), emptyList())
    }

    private fun resolveChunks(chunks: List<String>, products: List<ShopProduct>): MultiLineParse {
        val found = mutableListOf<ParsedLineItem>()
        val unresolved = mutableListOf<String>()
        for (chunk in chunks) {
            val product = matcher.findProduct(chunk, products)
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

        return if (found.size >= 2) MultiLineParse(found, unresolved)
        else MultiLineParse(emptyList(), emptyList())
    }

    fun detectSpokenUnit(segment: String): String {
        val text = SpeechNormalizer.normalize(segment)
        return when {
            Regex("""\b(carton|cartons|cartoon|cartoons)\b""").containsMatchIn(text) -> "Carton"
            Regex("""\b(multipack|multipacks|multi pack)\b""").containsMatchIn(text) -> "Multipack"
            Regex("""\b(pack|packs|park|parks)\b""").containsMatchIn(text) -> "Pack"
            Regex("""\b(bag|bags)\b""").containsMatchIn(text) -> "Bag"
            Regex("""\b(crate|crates)\b""").containsMatchIn(text) -> "Crate"
            Regex("""\b(stick|sticks)\b""").containsMatchIn(text) -> "Stick"
            Regex("""\b(piece|pieces|unit|units)\b""").containsMatchIn(text) -> "Unit"
            Regex("""\b(bottle|bottles)\b""").containsMatchIn(text) -> "Bottle"
            Regex("""\b(sachet|sachets)\b""").containsMatchIn(text) -> "Sachet"
            Regex("""\b(tin|tins)\b""").containsMatchIn(text) -> "Tin"
            Regex("""\b(cans)\b|\bcan\b(?!\s+(?:i|you|we|he|she|they)\b)""").containsMatchIn(text) -> "Can"
            Regex("""\b(tube|tubes)\b""").containsMatchIn(text) -> "Tube"
            Regex("""\b(bar|bars)\b""").containsMatchIn(text) -> "Bar"
            Regex("""\b(pair|pairs)\b""").containsMatchIn(text) -> "Pair"
            Regex("""\b(ring|rings)\b""").containsMatchIn(text) -> "Ring"
            Regex("""\b(refill|refills)\b""").containsMatchIn(text) -> "Refill"
            Regex("""\b(roll|rolls)\b""").containsMatchIn(text) -> "Roll"
            else -> ""
        }
    }

    fun extractQuantity(original: String, product: ShopProduct? = null): String {
        val text = SpeechNormalizer.normalize(original)

        Regex("""\b(?:quantity|qty)\s+([a-z]+|\d+(?:\.\d+)?)\b""")
            .findAll(text).toList().asReversed().forEach { match ->
                val converted = SpeechNormalizer.wordToNumber(match.groupValues[1])
                if (converted.matches(Regex("""\d+(?:\.\d+)?"""))) return converted
            }

        var candidateText = text
            .replace(Regex("""\b(?:price|cost|amount|fee|principal|charge)\s+(?:naira\s+)?[\d,]+(?:\.\d+)?\b"""), " ")
            .replace(Regex("""\b\d+(?:\.\d+)?\s*(?:cl|ml|l|g|kg)\b"""), " ")

        if (product?.subcategory?.contains("Recharge Paper Voucher", ignoreCase = true) == true) {
            product.size.filter { it.isDigit() }.takeIf { it.isNotBlank() }?.let { denomination ->
                candidateText = candidateText.replace(Regex("""(?<!\d)$denomination(?!\d)"""), " ")
            }
        }

        val words = candidateText.split(Regex("""\s+""")).filter { it.isNotBlank() }
        val numberWords = setOf(
            "one", "won", "two", "to", "too", "three", "tree", "four", "for",
            "five", "six", "seven", "eight", "ate", "nine", "ten", "eleven",
            "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
            "eighteen", "nineteen", "twenty", "half"
        )

        for ((index, word) in words.withIndex()) {
            val clean = word.replace(",", "")
            val converted = SpeechNormalizer.wordToNumber(clean)
            val numeric = converted.matches(Regex("""\d+(?:\.\d+)?"""))
            if (!numeric || (clean !in numberWords && !clean.matches(Regex("""\d+(?:\.\d+)?""")))) continue

            val previous = words.getOrNull(index - 1).orEmpty()
            val next = words.getOrNull(index + 1).orEmpty()
            if (previous in setOf("price", "cost", "amount", "fee", "principal", "charge")) continue
            if (next.matches(Regex("""(?:cl|ml|l|g|kg)"""))) continue
            return converted
        }
        return ""
    }

    fun extractNumberAfter(text: String, vararg labels: String): String {
        for (label in labels) {
            val match = Regex("""\b${Regex.escape(label)}\s+(?:naira\s+)?([a-z]+|[\d,]+(?:\.\d+)?)\b""")
                .find(text)
            if (match != null) {
                return SpeechNormalizer.wordToNumber(match.groupValues[1].replace(",", ""))
            }
        }
        return ""
    }

    fun extractExpenseDescription(speech: String): String {
        val text = SpeechNormalizer.normalize(speech)
        val match = Regex("""\b(?:expense|spent)\s+(.+?)(?=\s+(?:amount|price|cost)\b|$)""").find(text)
        val captured = match?.groupValues?.getOrNull(1)?.trim()
            ?.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
            .orEmpty()
        if (captured.isNotBlank()) return captured
        if (Regex("""\btransport(?:ation)?\b""").containsMatchIn(text)) return "Transport"
        return ""
    }

    fun detectExpenseCategory(speech: String): String {
        val text = SpeechNormalizer.normalize(speech)
        return when {
            Regex("""\b(transport|transportation|okada|bike|bus|uber|bolt|fare|delivery|waybill)\b""").containsMatchIn(text) ->
                ExpenseCategory.TRANSPORT.label
            Regex("""\b(fuel|petrol|diesel|generator|gen|nepa|phcn|electricity|power|light|solar|inverter)\b""").containsMatchIn(text) ->
                ExpenseCategory.POWER_FUEL.label
            Regex("""\b(rent|shop rent|lease)\b""").containsMatchIn(text) ->
                ExpenseCategory.RENT.label
            Regex("""\b(salary|salaries|wages|wage|staff pay|allowance|bonus)\b""").containsMatchIn(text) ->
                ExpenseCategory.STAFF_WAGES.label
            Regex("""\b(data|airtime|internet|wifi|subscription|recharge)\b""").containsMatchIn(text) ->
                ExpenseCategory.DATA_AIRTIME.label
            Regex("""\b(repair|repairs|maintenance|nylon|polythene|bag|cleaning|bulb|broom|stationery|supplies)\b""").containsMatchIn(text) ->
                ExpenseCategory.REPAIRS_SUPPLIES.label
            Regex("""\b(bank charge|sms charge|stamp duty|maintenance fee|cot)\b""").containsMatchIn(text) ->
                ExpenseCategory.BANK_CHARGES.label
            else -> ExpenseCategory.MISCELLANEOUS.label
        }
    }

    fun detectPosType(speech: String): String {
        val text = SpeechNormalizer.normalize(speech)
        return when {
            text.contains("cashback") || text.contains("cash back") -> "Cash Back"
            text.contains("withdrawal") || text.contains("withdraw") || text.contains("we draw") -> "Withdrawal"
            text.contains("deposit") -> "Cash Deposit / Instant Transfer"
            text.contains("transfer") -> "Transfer"
            else -> ""
        }
    }

    fun extractPosPrincipal(speech: String): String {
        val text = SpeechNormalizer.normalize(speech)
        val principalMatches = Regex("""\b(?:principal|principle)\s+(?:naira\s+)?([\d,]+(?:\.\d+)?)\b""")
            .findAll(text).toList()
        if (principalMatches.isNotEmpty()) {
            return principalMatches.last().groupValues[1].replace(",", "")
        }

        val transferTail = Regex("""(?:incoming transfer|outgoing transfer|receive transfer|received transfer|send transfer|sent transfer)(.*)""")
            .find(text)?.groupValues?.getOrNull(1).orEmpty()
        val amounts = Regex("""\b[\d,]+(?:\.\d+)?\b""").findAll(transferTail)
            .map { it.value.replace(",", "") }.toList()
        if (amounts.isNotEmpty()) return amounts.last()

        val posActionTail = Regex("""(?:withdrawal|withdraw|we draw|cashback|cash back|cash deposit|instant transfer)(.*)""")
            .find(text)?.groupValues?.getOrNull(1).orEmpty()
            .split(Regex("""\b(?:fee|provider\s+charge|charge)\b"""), limit = 2)
            .firstOrNull().orEmpty()

        return Regex("""\b[\d,]+(?:\.\d+)?\b""").find(posActionTail)?.value?.replace(",", "") ?: ""
    }

    fun extractPosFee(speech: String): String {
        val text = SpeechNormalizer.normalize(speech)
        extractNumberAfter(text, "fee").let { if (it.isNotBlank()) return it }
        return Regex("""\bv\s*([\d,]+(?:\.\d+)?)\b""").find(text)?.groupValues?.getOrNull(1)?.replace(",", "") ?: ""
    }

    fun extractProviderCharge(speech: String): String {
        val text = SpeechNormalizer.normalize(speech)
        return Regex("""\bprovider\s+charge\s+(?:naira\s+)?([\d,]+(?:\.\d+)?)\b""")
            .find(text)?.groupValues?.getOrNull(1)?.replace(",", "") ?: ""
    }

    fun detectAccount(speech: String): String {
        val text = SpeechNormalizer.normalize(speech)
        return when {
            text.contains("palmpay") || text.contains("palm pay") || text.contains("pompeii") ||
                text.contains("pompey") || text.contains("pompe") || text.contains("pompay") ||
                text.contains("pound pee") || text.contains("pumpy") -> "PalmPay POS"

            text.contains("opay") || text.contains("o pay") || text.contains("open") ||
                text.contains("opie") || text.contains("ope") ||
                Regex("""\btransfer\s+to\s+op\b""").containsMatchIn(text) ||
                Regex("""\b(?:account|provider|terminal)\s+op\b""").containsMatchIn(text) -> "OPay POS"

            text.contains("warpspeed") || text.contains("warp speed") || text.contains("wap speed") ||
                text.contains("wapspeed") || text.contains("moniepoint") || text.contains("monie point") ||
                text.contains("moneypoint") || text.contains("money point") ||
                text.contains("monu point") || text.contains("monu points") -> "Warpspeed/Moniepoint"

            text.contains("kuda pos") || text.contains("cuda pos") -> "Kuda POS"

            text.contains("kuda") || text.contains("cuda") ->
                if (detectTransactionType(text, emptyList()) == "POS / Transfer") "Kuda POS"
                else "Kuda Shop Account"

            else -> ""
        }
    }

    fun detectPaymentChannel(speech: String, products: List<ShopProduct> = emptyList()): String {
        val text = SpeechNormalizer.normalize(speech)
        val type = detectTransactionType(text, products)
        return when {
            text.contains("card swipe") || text.contains("cat swipe") ||
                text.contains("swipe card") || text.contains("swipe") -> "Card Swipe"

            text.contains("incoming transfer") || text.contains("receive transfer") ||
                text.contains("received transfer") || text.contains("customer transfer") -> "Incoming Transfer"

            text.contains("outgoing transfer") || text.contains("send transfer") ||
                text.contains("sent transfer") ||
                ((type == "Purchase" || type == "Expense") && text.contains("transfer")) ||
                (type == "POS / Transfer" && (detectPosType(text) == "Withdrawal" || detectPosType(text) == "Cash Deposit / Instant Transfer")) ->
                "Outgoing Transfer"

            type == "Sale" && text.contains("transfer") -> "Incoming Transfer"
            else -> ""
        }
    }

    fun detectTransactionType(speech: String, products: List<ShopProduct>): String {
        val text = SpeechNormalizer.normalize(speech)
        if (Regex("""\b(purchase|purchased|bought|buy|portuguese|portraits|patricias|portrays|poor chase|for cheese)\b""").containsMatchIn(text)) {
            return "Purchase"
        }
        if (Regex("""\b(expense|spent|transport|transportation)\b""").containsMatchIn(text)) {
            return "Expense"
        }
        if (Regex("""\b(sale|sell|sold|sewed)\b""").containsMatchIn(text)) {
            return "Sale"
        }
        if (Regex("""\b(withdrawal|withdraw|cashback|cash back|cash deposit|deposit|instant transfer)\b""").containsMatchIn(text)) {
            return "POS / Transfer"
        }
        if (text.contains("transfer") && !hasProductIntentEvidence(text, products)) {
            return "POS / Transfer"
        }
        return "Sale"
    }

    private fun hasProductIntentEvidence(speech: String, products: List<ShopProduct>): Boolean {
        val text = SpeechNormalizer.normalize(speech)
        if (matcher.productFamilyHint(text).isNotBlank()) return true
        if (Regex("""\b(coke|fanta|sprite|pepsi|7up|cway|viju|ribena|lucozade|malta\s+guinness|origin|orijin|blackwood|loaded|long\s+jack|power\s+oil|gino|toothpaste|perfume|bread|water)\b""").containsMatchIn(text)) {
            return true
        }
        return matcher.findProduct(text, products) != null
    }

    fun detectPayment(speech: String): String {
        val text = SpeechNormalizer.normalize(speech)
        return when {
            text.contains("credit") -> "Credit"
            detectAccount(text).isNotBlank() ||
                text.contains("transfer") || text.contains("bank") ||
                text.contains("pos") || text.contains("card swipe") ||
                text.contains("cat swipe") || text.contains("swipe") -> "Bank/POS"
            else -> "Cash"
        }
    }

    fun extractReference(speech: String): String {
        val text = SpeechNormalizer.normalize(speech)
        return Regex("""\b(?:reference|ref|supplier|customer)\s+(.+?)(?=\s+(?:cash|bank|pos|transfer|palmpay|opay|kuda|warpspeed|moniepoint)\b|$)""")
            .find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }
}
