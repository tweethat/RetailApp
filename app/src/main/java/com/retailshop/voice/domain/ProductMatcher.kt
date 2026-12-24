package com.retailshop.voice.domain

class ProductMatcher {

    fun productFamilyHint(speech: String): String {
        val text = SpeechNormalizer.normalize(speech)
        if (Regex("""\boral\s*b\b.*\btoothpaste\b""").containsMatchIn(text)) return "oral b toothpaste"
        if (Regex("""\bpocket\s+perfume\b""").containsMatchIn(text)) return "pocket perfume"
        val families = listOf(
            "toothpaste", "chin chin", "blackwood",
            "bread", "cigarette", "sachet water", "pure water"
        )
        return families.firstOrNull { text.contains(it) }.orEmpty()
    }

    fun narrowedProductsForHint(familyHint: String, products: List<ShopProduct>): List<ShopProduct> {
        if (familyHint.isBlank()) return products
        return when (familyHint) {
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
    }

    fun findProduct(speech: String, products: List<ShopProduct>): ShopProduct? {
        if (products.isEmpty()) return null
        val text = SpeechNormalizer.normalize(speech)

        // 1. Exact SKU spoken or typed.
        products.firstOrNull { text.contains(it.sku.lowercase()) }?.let { return it }

        // 2. Cigarette brand + pack/unit resolver.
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

        // 3. Hard product-family discriminators.
        fun sku(id: String): ShopProduct? = products.firstOrNull { it.sku.equals(id, ignoreCase = true) }
        when {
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
                return if (matches.size == 1) matches.first() else null
            }
            Regex("""\bchin\s+chin\b""").containsMatchIn(text) -> return null
            Regex("""\bcway\b.*\brefill\b|\brefill\b.*\bcway\b|^\s*(?:one|two|three|four|five|\d+)?\s*refill\s*$""").containsMatchIn(text) ->
                sku("DW002")?.let { return it }
            Regex("""\bviju\b.*\b(choco|chocolate)\b""").containsMatchIn(text) -> sku("DW029")?.let { return it }
            Regex("""\bmalta\s+guinness\b""").containsMatchIn(text) -> sku("DW020")?.let { return it }
            Regex("""\boral\s*b\b.*\bmedium\b""").containsMatchIn(text) -> sku("CH062")?.let { return it }
            Regex("""\boral\s*b\b.*\bbig\b""").containsMatchIn(text) -> sku("CH065")?.let { return it }
            Regex("""\bcolgate\b.*\bsachet""").containsMatchIn(text) -> sku("CH058")?.let { return it }
            Regex("""\bcolgate\b.*\bmedium\b""").containsMatchIn(text) -> sku("CH061")?.let { return it }
            Regex("""\bsweet\s+me\b.*\bmedium\b""").containsMatchIn(text) -> sku("RS002")?.let { return it }
            Regex("""\bsachet\s+water\b|\bpure\s+water\b""").containsMatchIn(text) -> {
                val isCold = Regex("""\bcold\b""").containsMatchIn(text)
                val isBag = Regex("""\b(bag|bags)\b""").containsMatchIn(text)
                val isSingleUnit = !isBag && Regex(
                    """\b(unit|units|sachets|piece|pieces|for\s+100)\b|\bsachet\b(?!\s+water\b)"""
                ).containsMatchIn(text)
                when {
                    isCold && isSingleUnit -> sku("DW067")?.let { return it }
                    isCold -> sku("DW065")?.let { return it }
                    isSingleUnit -> sku("DW068")?.let { return it }
                    else -> sku("DW066")?.let { return it }
                }
            }
            Regex("""\bnutri\s*choco\b|\bnutrichoco\b""").containsMatchIn(text) ->
                products.firstOrNull { it.name.contains("nutrichoco", true) || it.aliases.any { a -> a.contains("nutrichoco", true) } }?.let { return it }
            Regex("""\bblackwood\b""").containsMatchIn(text) ->
                products.firstOrNull {
                    (it.name.contains("blackwood", true) || it.brand.contains("blackwood", true) || it.aliases.any { a -> a.contains("blackwood", true) }) &&
                        (!text.contains("pet") || it.name.contains("pet", true) || it.subcategory.contains("pet", true) || it.aliases.any { a -> a.contains("pet", true) })
                }?.let { return it }
            Regex("""\b(?:origin|orijin)\b.*\b50cl\b|\b50cl\b.*\b(?:origin|orijin)\b""").containsMatchIn(text) ->
                return products.firstOrNull {
                    (it.name.contains("origin", true) || it.name.contains("orijin", true) || it.brand.contains("origin", true) || it.brand.contains("orijin", true)) &&
                        it.size.equals("50cl", true)
                }
            Regex("""\borigin\b.*\bpet\b|\borijin\b.*\bpet\b""").containsMatchIn(text) -> sku("DW039")?.let { return it }
            Regex("""\borigin\b.*\b75cl\b|\borigin\b.*\bglass\b|\borijin\b.*\b75cl\b|\borijin\b.*\bglass\b""").containsMatchIn(text) -> sku("DW038")?.let { return it }
        }

        // 4. Recharge voucher network + denomination hard discriminator.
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

        // 5. Most specific alias/name match.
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
                val normalized = SpeechNormalizer.normalize(candidate)
                if (normalized.length >= 3 && text.contains(normalized) && normalized.length > exactLength) {
                    exactProduct = product
                    exactLength = normalized.length
                }
            }
        }
        if (exactProduct != null) return exactProduct

        // 6. Unique bare brand match.
        val brandMatches = products.filter { product ->
            val brand = SpeechNormalizer.normalize(product.brand)
            brand.length >= 3 && Regex("""\b${Regex.escape(brand)}\b""").containsMatchIn(text)
        }
        if (brandMatches.size == 1) return brandMatches.first()

        // 7. Shop defaults & recognizer sweets corrections.
        if (Regex("""\bcolgate\b""").containsMatchIn(text)) sku("CH058")?.let { return it }

        if ((text.contains("cook") || text.contains("cookie") || text.contains("cookies")) && text.contains("50cl")) {
            products.firstOrNull {
                it.brand.equals("Coke", ignoreCase = true) && it.size.equals("50cl", ignoreCase = true)
            }?.let { return it }
        }

        if (
            Regex("""\btum\s+tum\b""").containsMatchIn(text) ||
            Regex("""\btell\s+tomtom\b""").containsMatchIn(text) ||
            Regex("""\bcell\s+tomtom\b""").containsMatchIn(text) ||
            Regex("""\btom\s+tom\b""").containsMatchIn(text)
        ) {
            sku("RS023")?.let { return it }
        }

        if (Regex("""\bcelvix\s+blue\b|\bvicks\s+blue\b""").containsMatchIn(text)) {
            sku("RS019")?.let { return it }
        }

        return findBestProductByTokens(text, products)
    }

    private fun findBestProductByTokens(speech: String, products: List<ShopProduct>): ShopProduct? {
        val speechTokens = SpeechNormalizer.normalize(speech)
            .split(" ")
            .filter {
                it.length >= 2 && it !in setOf(
                    "sell", "sale", "sold", "buy", "purchase", "quantity", "qty",
                    "cash", "bank", "credit", "pack", "park", "unit", "small",
                    "medium", "large", "the", "and"
                )
            }
            .toSet()

        if (speechTokens.isEmpty()) return null

        var bestProduct: ShopProduct? = null
        var bestScore = 0

        for (product in products) {
            val catalogueText = listOf(
                product.name, product.brand, product.size, product.saleUnit, product.subcategory
            ).plus(product.aliases).joinToString(" ")

            val productTokens = SpeechNormalizer.normalize(catalogueText)
                .split(" ")
                .filter { it.length >= 2 }
                .toSet()

            var score = 0
            for (token in speechTokens) {
                if (token in productTokens) score += 2
                if (token.endsWith("cl") && token in productTokens) score += 3
            }

            if (score > bestScore) {
                bestScore = score
                bestProduct = product
            }
        }

        return if (bestScore >= 4) bestProduct else null
    }
}
