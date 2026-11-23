package com.example.data.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class LocalEncryptionStatus {
    ACTIVE,
    KEY_INVALIDATED,
    UNAVAILABLE
}

sealed interface DecryptResult {
    data class Plaintext(val value: String) : DecryptResult
    data class PlaintextLegacy(val value: String) : DecryptResult
    data object KeyInvalidated : DecryptResult
    data object TagMismatchOrCorrupted : DecryptResult
}

internal interface AesKeyProvider {
    fun getOrCreateEncryptionKey(): SecretKey
    fun getExistingDecryptionKey(): SecretKey?
    fun needsExplicitIvOnEncrypt(): Boolean
}

internal class AndroidKeyStoreAesProvider(
    private val alias: String = DEFAULT_KEY_ALIAS
) : AesKeyProvider {

    private val lock = Any()

    override fun getOrCreateEncryptionKey(): SecretKey = synchronized(lock) {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (ks.containsAlias(alias)) {
            val existing = ks.getKey(alias, null) as? SecretKey
            if (existing != null) return existing
            throw UnrecoverableKeyException("Existing Keystore alias $alias could not be recovered.")
        }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        keyGenerator.generateKey()
    }

    override fun getExistingDecryptionKey(): SecretKey? = synchronized(lock) {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!ks.containsAlias(alias)) return null
        return ks.getKey(alias, null) as? SecretKey
    }

    override fun needsExplicitIvOnEncrypt(): Boolean = false

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "mob_local_data_aes256_v1"
    }
}

/**
 * Pure-Kotlin / JCE AES-256-GCM encryption manager backed by Android Keystore on device.
 *
 * - Uses AES-256-GCM with random 12-byte IVs and 128-bit authentication tags.
 * - Never logs plaintext, ciphertexts, or keys.
 * - Preserves backward compatibility with pre-encryption plaintext rows (`enc:v1:` envelope check).
 * - Never silently deletes or resets invalidated Keystore keys so existing ciphertext is not destroyed.
 */
class LocalCryptoManager internal constructor(
    private val keyProvider: AesKeyProvider,
    private val secureRandom: SecureRandom = SecureRandom()
) {
    constructor() : this(AndroidKeyStoreAesProvider())

    private val _status = MutableStateFlow(LocalEncryptionStatus.ACTIVE)
    val status: StateFlow<LocalEncryptionStatus> = _status.asStateFlow()

    fun isEncryptedEnvelope(value: String?): Boolean =
        value != null && value.startsWith(ENVELOPE_PREFIX)

    fun encrypt(plaintext: String): String {
        val key = try {
            keyProvider.getOrCreateEncryptionKey()
        } catch (e: KeyPermanentlyInvalidatedException) {
            _status.value = LocalEncryptionStatus.KEY_INVALIDATED
            safeLogW("Local encryption key permanently invalidated", e)
            throw IllegalStateException("Local encryption key was invalidated by the system.", e)
        } catch (e: UnrecoverableKeyException) {
            _status.value = LocalEncryptionStatus.KEY_INVALIDATED
            safeLogW("Local encryption key unrecoverable", e)
            throw IllegalStateException("Local encryption key is unrecoverable.", e)
        } catch (e: Exception) {
            _status.value = LocalEncryptionStatus.UNAVAILABLE
            safeLogW("Local encryption unavailable", e)
            throw IllegalStateException("Local encryption key unavailable.", e)
        }

        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        if (keyProvider.needsExplicitIvOnEncrypt()) {
            val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        }
        val iv = cipher.iv
        require(iv != null && iv.size == GCM_IV_BYTES) {
            "Expected 12-byte GCM IV from cipher."
        }
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, packed, 0, iv.size)
        System.arraycopy(ciphertext, 0, packed, iv.size, ciphertext.size)
        _status.value = LocalEncryptionStatus.ACTIVE
        return ENVELOPE_PREFIX + encodeBase64PureKotlin(packed)
    }

    fun encryptNullable(plaintext: String?): String? =
        plaintext?.let { encrypt(it) }

    fun decrypt(stored: String): DecryptResult {
        if (!stored.startsWith(ENVELOPE_PREFIX)) {
            return DecryptResult.PlaintextLegacy(stored)
        }
        val encoded = stored.removePrefix(ENVELOPE_PREFIX)
        val packed = decodeBase64PureKotlin(encoded)
            ?: return DecryptResult.TagMismatchOrCorrupted
        if (packed.size <= GCM_IV_BYTES + 16) {
            return DecryptResult.TagMismatchOrCorrupted
        }

        val key = try {
            keyProvider.getExistingDecryptionKey()
        } catch (e: KeyPermanentlyInvalidatedException) {
            _status.value = LocalEncryptionStatus.KEY_INVALIDATED
            safeLogW("Decryption key permanently invalidated", e)
            return DecryptResult.KeyInvalidated
        } catch (e: UnrecoverableKeyException) {
            _status.value = LocalEncryptionStatus.KEY_INVALIDATED
            safeLogW("Decryption key unrecoverable", e)
            return DecryptResult.KeyInvalidated
        } catch (e: Exception) {
            _status.value = LocalEncryptionStatus.UNAVAILABLE
            safeLogW("Failed to access decryption key", e)
            return DecryptResult.KeyInvalidated
        }

        if (key == null) {
            _status.value = LocalEncryptionStatus.KEY_INVALIDATED
            return DecryptResult.KeyInvalidated
        }

        return try {
            val iv = packed.copyOfRange(0, GCM_IV_BYTES)
            val cipherBytes = packed.copyOfRange(GCM_IV_BYTES, packed.size)
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            val plainBytes = cipher.doFinal(cipherBytes)
            _status.value = LocalEncryptionStatus.ACTIVE
            DecryptResult.Plaintext(String(plainBytes, Charsets.UTF_8))
        } catch (_: AEADBadTagException) {
            DecryptResult.TagMismatchOrCorrupted
        } catch (e: KeyPermanentlyInvalidatedException) {
            _status.value = LocalEncryptionStatus.KEY_INVALIDATED
            safeLogW("Cipher failed due to invalidated key", e)
            DecryptResult.KeyInvalidated
        } catch (_: Exception) {
            DecryptResult.TagMismatchOrCorrupted
        }
    }

    fun decryptDisplayOrPlaceholder(
        stored: String,
        invalidatedPlaceholder: String = "[Encrypted locally — Keystore key invalidated]",
        corruptedPlaceholder: String = "[Encrypted locally — could not verify data]"
    ): String = when (val res = decrypt(stored)) {
        is DecryptResult.Plaintext -> res.value
        is DecryptResult.PlaintextLegacy -> res.value
        DecryptResult.KeyInvalidated -> invalidatedPlaceholder
        DecryptResult.TagMismatchOrCorrupted -> corruptedPlaceholder
    }

    fun decryptStrict(stored: String): String = when (val res = decrypt(stored)) {
        is DecryptResult.Plaintext -> res.value
        is DecryptResult.PlaintextLegacy -> res.value
        DecryptResult.KeyInvalidated ->
            throw IllegalStateException("Local encryption key is unavailable or invalidated.")
        DecryptResult.TagMismatchOrCorrupted ->
            throw IllegalStateException("Local encrypted data failed integrity verification.")
    }

    private fun safeLogW(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.w(TAG, msg, t) else Log.w(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "LocalCryptoManager"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val ENVELOPE_PREFIX = "enc:v1:"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128

        fun createInMemoryForTesting(
            initialKey: SecretKey? = null
        ): LocalCryptoManager {
            val provider = object : AesKeyProvider {
                @Volatile
                private var key: SecretKey? = initialKey ?: run {
                    val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
                    javax.crypto.spec.SecretKeySpec(bytes, "AES")
                }

                override fun getOrCreateEncryptionKey(): SecretKey =
                    key ?: throw UnrecoverableKeyException("Test key invalidated.")

                override fun getExistingDecryptionKey(): SecretKey? = key

                override fun needsExplicitIvOnEncrypt(): Boolean = true
            }
            return LocalCryptoManager(provider)
        }

        fun encodeBase64PureKotlin(bytes: ByteArray): String {
            if (bytes.isEmpty()) return ""
            val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            val out = StringBuilder(((bytes.size + 2) / 3) * 4)
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xFF
                val hasB1 = i + 1 < bytes.size
                val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
                val hasB2 = i + 2 < bytes.size
                val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0
                val triple = (b0 shl 16) or (b1 shl 8) or b2
                out.append(table[(triple ushr 18) and 0x3F])
                out.append(table[(triple ushr 12) and 0x3F])
                out.append(if (hasB1) table[(triple ushr 6) and 0x3F] else '=')
                out.append(if (hasB2) table[triple and 0x3F] else '=')
                i += 3
            }
            return out.toString()
        }

        fun decodeBase64PureKotlin(input: String): ByteArray? {
            val clean = input.trim()
            if (clean.isEmpty()) return ByteArray(0)
            if (clean.length % 4 != 0) return null
            val padding = when {
                clean.endsWith("==") -> 2
                clean.endsWith("=") -> 1
                else -> 0
            }
            val outLen = (clean.length / 4) * 3 - padding
            val out = ByteArray(outLen)
            var outIdx = 0
            var i = 0
            while (i < clean.length) {
                val c0 = base64CharIndex(clean[i])
                val c1 = base64CharIndex(clean[i + 1])
                val c2 = if (clean[i + 2] == '=') 0 else base64CharIndex(clean[i + 2])
                val c3 = if (clean[i + 3] == '=') 0 else base64CharIndex(clean[i + 3])
                if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) return null
                val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
                if (outIdx < outLen) out[outIdx++] = ((triple ushr 16) and 0xFF).toByte()
                if (outIdx < outLen) out[outIdx++] = ((triple ushr 8) and 0xFF).toByte()
                if (outIdx < outLen) out[outIdx++] = (triple and 0xFF).toByte()
                i += 4
            }
            return out
        }

        private fun base64CharIndex(ch: Char): Int = when (ch) {
            in 'A'..'Z' -> ch - 'A'
            in 'a'..'z' -> ch - 'a' + 26
            in '0'..'9' -> ch - '0' + 52
            '+' -> 62
            '/' -> 63
            else -> -1
        }
    }
}
