package com.retailshop.voice.domain

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

object SecurityUtils {
    private val random = SecureRandom()

    fun generateSalt(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun hashPin(pin: String, salt: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val input = "$salt:${pin.trim()}".toByteArray(Charsets.UTF_8)
        return digest.digest(input).joinToString("") { "%02x".format(it) }
    }

    fun verifyPin(pin: String, salt: String, expectedHash: String): Boolean {
        return hashPin(pin, salt) == expectedHash
    }

    fun buildTransactionFingerprint(
        date: String,
        commandType: String,
        paymentMethod: String,
        account: String,
        reference: String,
        posType: String,
        principal: String,
        fee: String,
        linesSummary: String
    ): String {
        val canonical = listOf(
            date.trim(),
            commandType.trim().lowercase(),
            paymentMethod.trim().lowercase(),
            account.trim().lowercase(),
            reference.trim().lowercase(),
            posType.trim().lowercase(),
            principal.trim(),
            fee.trim(),
            linesSummary.trim().lowercase()
        ).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
