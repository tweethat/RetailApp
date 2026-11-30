package com.retailshop.voice.domain

import java.util.Locale

object SpeechNormalizer {

    fun normalize(original: String): String {
        var text = original
            .lowercase(Locale.US)
            // Preserve spoken/displayed thousands such as 20,000 before
            // commas are treated as punctuation.
            .replace(Regex("""(?<=\d),(?=\d{3}\b)"""), "")
            .replace(",", " ")
            .replace(".", " ")
            .replace("-", " ")
            .replace("/", " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        text = text
            .replace(Regex("""^cell\s+"""), "sell ")
            .replace(Regex("""\b(cook|cookie|cookies)\b"""), "coke ")
            .replace(
                Regex("""\b(rothman(?:s|'s)?|oris(?: red| choco)?|edge|rothmans london|benson(?: & hedges)?|benson & hedges switch|chesterfield|aspen)\s+park\b""")
            ) { match ->
                match.value.replace(Regex("""park\b"""), "pack")
            }
            .replace(Regex("""\b(35|40|50|60|75)\s+(sale|seal|cell)\b"""), "$1cl")
            .replace(Regex("""\bprinciple\b"""), "principal")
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

    fun wordToNumber(word: String): String {
        return when (word.lowercase(Locale.US)) {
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

    fun parseSpokenQuantity(original: String): String {
        val text = original
            .lowercase(Locale.US)
            .trim()
            .replace(Regex("[^a-z0-9.]"), " ")
            .replace(Regex("\\s+"), " ")

        Regex("""\b\d+(?:\.\d+)?\b""").find(text)?.value?.let { return it }

        for (word in text.split(" ")) {
            val converted = wordToNumber(word)
            if (converted.matches(Regex("""\d+(?:\.\d+)?"""))) {
                return converted
            }
        }
        return ""
    }
}
