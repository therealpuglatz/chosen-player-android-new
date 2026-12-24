package com.chosenplayer.tv.backup

import kotlinx.serialization.Serializable
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class LockedBackup(
    val format: String = "",
    val version: Int = 0,
    val createdAtMs: Long = 0L,
    val iterations: Int = 0,
    val salt: String = "",
    val iv: String = "",
    val data: String = ""
)

/**
 * The Android Keystore key is lost when the app is uninstalled and never leaves the device, so a backup
 * is locked with a password chosen by the user instead: PBKDF2-HMAC-SHA256 and AES-256-GCM.
 */
object BackupVault {
    const val FORMAT = "ChosenPlayerTvBackup"
    const val VERSION = 3
    const val MIN_PASSWORD_LENGTH = 6

    // A TV box has a slow processor: this takes a few seconds there
    private const val ITERATIONS = 200_000
    private const val MAX_ITERATIONS = 2_000_000 // a damaged file must not hang the app

    fun lock(plain: String, password: String, createdAtMs: Long): LockedBackup {
        val random = SecureRandom()
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val box = LockedBackup(
            format = FORMAT,
            version = VERSION,
            createdAtMs = createdAtMs,
            iterations = ITERATIONS,
            salt = salt.toByteString().base64(),
            iv = iv.toByteString().base64()
        )
        val data = cipher(Cipher.ENCRYPT_MODE, box, password, salt, iv).doFinal(plain.toByteArray(Charsets.UTF_8))
        return box.copy(data = data.toByteString().base64())
    }

    /** Returns null when the password is wrong or the file is damaged. */
    fun open(box: LockedBackup, password: String): String? {
        if (password.isEmpty() || box.iterations !in 1..MAX_ITERATIONS) return null
        return try {
            val salt = box.salt.decodeBase64()?.toByteArray() ?: return null
            val iv = box.iv.decodeBase64()?.toByteArray() ?: return null
            val data = box.data.decodeBase64()?.toByteArray() ?: return null
            String(cipher(Cipher.DECRYPT_MODE, box, password, salt, iv).doFinal(data), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun cipher(mode: Int, box: LockedBackup, password: String, salt: ByteArray, iv: ByteArray): Cipher {
        // The same letters can be typed in more than one form
        val secret = Normalizer.normalize(password, Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)
        val key = pbkdf2Sha256(secret, salt, box.iterations)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            updateAAD("${box.format}|${box.version}|${box.createdAtMs}|${box.iterations}".toByteArray(Charsets.UTF_8))
        }
    }

    // SecretKeyFactory offers PBKDF2 with SHA-256 only from Android 8, and the app supports Android 7
    internal fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        mac.update(salt)
        val block = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val result = block.copyOf()
        for (i in 1 until iterations) {
            mac.update(block)
            mac.doFinal(block, 0)
            for (k in result.indices) result[k] = (result[k].toInt() xor block[k].toInt()).toByte()
        }
        return result
    }
}
