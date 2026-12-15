package com.aero.lanmessenger

import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Matches Python CryptoManager in lan_messenger.py byte-for-byte:
 * - PBKDF2-HMAC-SHA256 (100,000 iterations, 32-byte key)
 * - Salt: "ConfidentialBranchLAN2026Salt"
 * - AES-256-GCM with 12-byte random nonce prepended to ciphertext+tag
 */
class CryptoManager(passphrase: String = "AeroNetworkSecret") {

    companion object {
        private val SALT = "ConfidentialBranchLAN2026Salt".toByteArray(Charsets.UTF_8)
        private const val ITERATIONS = 100_000
        private const val KEY_LENGTH_BITS = 256
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
    }

    @Volatile
    private var secretKey: SecretKeySpec = deriveKey(passphrase)
    private val random = SecureRandom()

    fun setPassphrase(passphrase: String) {
        secretKey = deriveKey(passphrase)
    }

    private fun deriveKey(passphrase: String): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase.toCharArray(), SALT, ITERATIONS, KEY_LENGTH_BITS)
        val rawKey = factory.generateSecret(spec).encoded
        return SecretKeySpec(rawKey, "AES")
    }

    fun encryptBytes(data: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES)
        random.nextBytes(nonce)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(TAG_BITS, nonce))
        val ct = cipher.doFinal(data)
        return nonce + ct
    }

    fun decryptBytes(payload: ByteArray): ByteArray {
        if (payload.size < 28) {
            throw IllegalArgumentException("Payload too short for AES-GCM")
        }
        val nonce = payload.copyOfRange(0, NONCE_BYTES)
        val ct = payload.copyOfRange(NONCE_BYTES, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(TAG_BITS, nonce))
        return cipher.doFinal(ct)
    }

    fun encryptJson(obj: JSONObject): ByteArray {
        val payloadObj = JSONObject(obj.toString())
        if (!payloadObj.has("_ts")) {
            payloadObj.put("_ts", System.currentTimeMillis() / 1000.0)
        }
        return encryptBytes(payloadObj.toString().toByteArray(Charsets.UTF_8))
    }

    fun decryptJson(payload: ByteArray): JSONObject {
        val plain = decryptBytes(payload).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        if (obj.has("_ts")) {
            val pktTs = obj.optDouble("_ts", Double.NaN)
            if (pktTs.isNaN() || kotlin.math.abs((System.currentTimeMillis() / 1000.0) - pktTs) > 300.0) {
                throw IllegalArgumentException("Encrypted packet timestamp outside 5-minute replay window")
            }
        }
        return obj
    }
}
