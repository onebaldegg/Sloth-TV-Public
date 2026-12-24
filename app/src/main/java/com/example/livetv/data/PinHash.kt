package com.example.livetv.data

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * How the 4-digit PIN is kept: salted and stretched, so the stored text does not give the PIN away at once. (Only
 * 10,000 PINs exist, so the real protection is [PinGuard], which limits wrong tries.) A PIN saved by an earlier version
 * is a plain SHA-256; it still works and is re-saved in the new form the next time it is entered.
 */
object PinHash {
    private const val PREFIX = "v2:"
    private const val ROUNDS = 60_000

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun stretch(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, ROUNDS, 256)).encoded

    fun legacy(pin: String): String = hex(MessageDigest.getInstance("SHA-256").digest("sloth-pin:$pin".toByteArray()))

    fun make(pin: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return PREFIX + hex(salt) + ":" + hex(stretch(pin, salt))
    }

    fun isLegacy(stored: String) = stored.isNotEmpty() && !stored.startsWith(PREFIX)

    fun verify(pin: String, stored: String): Boolean {
        if (stored.isEmpty()) return false
        if (!stored.startsWith(PREFIX)) return MessageDigest.isEqual(legacy(pin).toByteArray(), stored.toByteArray())
        val parts = stored.removePrefix(PREFIX).split(':')
        if (parts.size != 2) return false
        return runCatching { MessageDigest.isEqual(stretch(pin, unhex(parts[0])), unhex(parts[1])) }.getOrDefault(false)
    }
}
