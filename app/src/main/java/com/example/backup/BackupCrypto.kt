package com.example.backup

import com.example.data.security.LocalCryptoManager
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class WrongRecoveryPassphraseException(
    message: String = "Recovery passphrase does not match this encrypted backup."
) : Exception(message)

class CorruptedBackupException(
    message: String = "Backup file is corrupted or failed integrity verification."
) : Exception(message)

class UnsupportedBackupVersionException(
    val version: Int
) : Exception("Unsupported backup format version $version. Please update MOB before restoring.")

/**
 * Client-side AES-256-GCM + PBKDF2-HMAC-SHA256 envelope cryptography for MOB backups.
 *
 * Security invariants:
 * - Each backup generates a fresh random 256-bit DEK and distinct 12-byte GCM IVs for DEK wrap
 *   and payload encryption.
 * - Header metadata (version, backupId, createdAtMs, kdfSaltBase64) is bound via GCM AAD so
 *   tampering with header fields or ciphertexts fails authentication.
 * - Cross-device recovery derives KEK from user passphrase via RFC 8018 PBKDF2-HMAC-SHA256 using
 *   JCE Mac("HmacSHA256") (API 24+ compatible; SecretKeyFactory PBKDF2WithHmacSHA256 requires API 26+).
 * - Plaintext DEKs and recovery passphrases are never stored in backups or uploaded to Google Drive.
 */
class BackupCrypto(
    private val secureRandom: SecureRandom = SecureRandom()
) {

    fun createRecoveryBundle(
        passphrase: String,
        iterations: Int = DEFAULT_PBKDF2_ITERATIONS
    ): LocalRecoveryCredentialBundle {
        val clean = passphrase.trim()
        require(clean.length >= MIN_PASSPHRASE_LENGTH) {
            "Recovery passphrase must be at least $MIN_PASSPHRASE_LENGTH characters."
        }
        require(iterations in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
            "Invalid PBKDF2 iteration count."
        }
        val salt = ByteArray(KDF_SALT_BYTES).also { secureRandom.nextBytes(it) }
        val kek = pbkdf2HmacSha256(clean, salt, iterations, AES_KEY_BYTES)
        return try {
            LocalRecoveryCredentialBundle(
                formatVersion = 1,
                kdfSaltBase64 = LocalCryptoManager.encodeBase64PureKotlin(salt),
                kdfIterations = iterations,
                kekBase64 = LocalCryptoManager.encodeBase64PureKotlin(kek)
            )
        } finally {
            Arrays.fill(kek, 0)
        }
    }

    fun encryptPayload(
        payload: MobBackupPayloadV1,
        recoveryBundle: LocalRecoveryCredentialBundle
    ): EncryptedBackupEnvelopeV1 {
        val kekBytes = LocalCryptoManager.decodeBase64PureKotlin(recoveryBundle.kekBase64)
            ?.takeIf { it.size == AES_KEY_BYTES }
            ?: throw IllegalStateException("Invalid local recovery credential bundle.")

        val dekBytes = ByteArray(AES_KEY_BYTES).also { secureRandom.nextBytes(it) }
        val keyWrapIv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val payloadIv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }

        return try {
            val aad = buildAad(
                formatVersion = payload.formatVersion,
                backupId = payload.backupId,
                createdAtMs = payload.createdAtMs,
                kdfSaltBase64 = recoveryBundle.kdfSaltBase64
            )

            val wrappedDek = aesGcmEncrypt(
                keyBytes = kekBytes,
                iv = keyWrapIv,
                plaintext = dekBytes,
                aad = aad
            )

            val payloadBytes = PureJsonCodec.serializePayload(payload).toByteArray(Charsets.UTF_8)
            val ciphertext = aesGcmEncrypt(
                keyBytes = dekBytes,
                iv = payloadIv,
                plaintext = payloadBytes,
                aad = aad
            )

            EncryptedBackupEnvelopeV1(
                formatVersion = payload.formatVersion,
                backupId = payload.backupId,
                createdAtMs = payload.createdAtMs,
                appVersionName = payload.appVersionName,
                conversationCount = payload.conversations.size,
                messageCount = payload.messages.size,
                kdfAlgorithm = EncryptedBackupEnvelopeV1.KDF_PBKDF2_HMAC_SHA256,
                kdfIterations = recoveryBundle.kdfIterations,
                kdfSaltBase64 = recoveryBundle.kdfSaltBase64,
                keyWrapIvBase64 = LocalCryptoManager.encodeBase64PureKotlin(keyWrapIv),
                wrappedDekBase64 = LocalCryptoManager.encodeBase64PureKotlin(wrappedDek),
                payloadIvBase64 = LocalCryptoManager.encodeBase64PureKotlin(payloadIv),
                ciphertextBase64 = LocalCryptoManager.encodeBase64PureKotlin(ciphertext)
            )
        } finally {
            Arrays.fill(kekBytes, 0)
            Arrays.fill(dekBytes, 0)
        }
    }

    fun decryptEnvelopeBytes(
        envelopeBytes: ByteArray,
        recoveryPassphrase: String? = null,
        localBundle: LocalRecoveryCredentialBundle? = null
    ): MobBackupPayloadV1 {
        val rawJson = try {
            String(envelopeBytes, Charsets.UTF_8)
        } catch (_: Exception) {
            throw CorruptedBackupException()
        }

        val envelope = PureJsonCodec.parseEnvelope(rawJson)
        if (envelope.kdfAlgorithm != EncryptedBackupEnvelopeV1.KDF_PBKDF2_HMAC_SHA256) {
            throw CorruptedBackupException("Unsupported key derivation algorithm.")
        }
        if (envelope.kdfIterations !in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
            throw CorruptedBackupException("Invalid backup key derivation iteration count.")
        }

        val salt = LocalCryptoManager.decodeBase64PureKotlin(envelope.kdfSaltBase64)
            ?.takeIf { it.size >= 16 }
            ?: throw CorruptedBackupException("Invalid backup KDF salt.")
        val keyWrapIv = LocalCryptoManager.decodeBase64PureKotlin(envelope.keyWrapIvBase64)
            ?.takeIf { it.size == GCM_IV_BYTES }
            ?: throw CorruptedBackupException("Invalid key wrap IV.")
        val wrappedDek = LocalCryptoManager.decodeBase64PureKotlin(envelope.wrappedDekBase64)
            ?.takeIf { it.size > GCM_TAG_BYTES }
            ?: throw CorruptedBackupException("Invalid wrapped key.")
        val payloadIv = LocalCryptoManager.decodeBase64PureKotlin(envelope.payloadIvBase64)
            ?.takeIf { it.size == GCM_IV_BYTES }
            ?: throw CorruptedBackupException("Invalid payload IV.")
        val ciphertext = LocalCryptoManager.decodeBase64PureKotlin(envelope.ciphertextBase64)
            ?.takeIf { it.size > GCM_TAG_BYTES }
            ?: throw CorruptedBackupException("Invalid encrypted payload.")

        val aad = buildAad(
            formatVersion = envelope.formatVersion,
            backupId = envelope.backupId,
            createdAtMs = envelope.createdAtMs,
            kdfSaltBase64 = envelope.kdfSaltBase64
        )

        val kekBytes: ByteArray = when {
            !recoveryPassphrase.isNullOrBlank() -> {
                pbkdf2HmacSha256(
                    passphrase = recoveryPassphrase.trim(),
                    salt = salt,
                    iterations = envelope.kdfIterations,
                    keyLengthBytes = AES_KEY_BYTES
                )
            }
            localBundle != null && localBundle.kdfSaltBase64 == envelope.kdfSaltBase64 -> {
                LocalCryptoManager.decodeBase64PureKotlin(localBundle.kekBase64)
                    ?.takeIf { it.size == AES_KEY_BYTES }
                    ?: throw WrongRecoveryPassphraseException()
            }
            else -> throw WrongRecoveryPassphraseException(
                "Enter your recovery passphrase to unlock this backup."
            )
        }

        var dekBytes: ByteArray? = null
        return try {
            dekBytes = try {
                aesGcmDecrypt(
                    keyBytes = kekBytes,
                    iv = keyWrapIv,
                    ciphertext = wrappedDek,
                    aad = aad
                )
            } catch (_: AEADBadTagException) {
                throw WrongRecoveryPassphraseException()
            }

            if (dekBytes.size != AES_KEY_BYTES) {
                throw CorruptedBackupException("Unwrapped key has invalid size.")
            }

            val plaintextBytes = try {
                aesGcmDecrypt(
                    keyBytes = dekBytes,
                    iv = payloadIv,
                    ciphertext = ciphertext,
                    aad = aad
                )
            } catch (_: AEADBadTagException) {
                throw CorruptedBackupException("Backup authentication tag mismatch or file tampered.")
            }

            val payloadJson = String(plaintextBytes, Charsets.UTF_8)
            PureJsonCodec.parsePayload(payloadJson)
        } finally {
            Arrays.fill(kekBytes, 0)
            dekBytes?.let { Arrays.fill(it, 0) }
        }
    }

    private fun buildAad(
        formatVersion: Int,
        backupId: String,
        createdAtMs: Long,
        kdfSaltBase64: String
    ): ByteArray = "$formatVersion|$backupId|$createdAtMs|$kdfSaltBase64".toByteArray(Charsets.UTF_8)

    private fun aesGcmEncrypt(
        keyBytes: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray
    ): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    private fun aesGcmDecrypt(
        keyBytes: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
        aad: ByteArray
    ): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv)
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    internal fun pbkdf2HmacSha256(
        passphrase: String,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        val passBytes = passphrase.toByteArray(Charsets.UTF_8)
        mac.init(SecretKeySpec(passBytes, "HmacSHA256"))

        val hLen = mac.macLength
        val blockCount = (keyLengthBytes + hLen - 1) / hLen
        val derived = ByteArray(blockCount * hLen)

        val intBytes = ByteArray(4)
        for (blockIdx in 1..blockCount) {
            intBytes[0] = ((blockIdx ushr 24) and 0xFF).toByte()
            intBytes[1] = ((blockIdx ushr 16) and 0xFF).toByte()
            intBytes[2] = ((blockIdx ushr 8) and 0xFF).toByte()
            intBytes[3] = (blockIdx and 0xFF).toByte()

            mac.reset()
            mac.update(salt)
            mac.update(intBytes)
            var u = mac.doFinal()
            var nextU = ByteArray(hLen)
            val t = u.copyOf()

            for (iter in 2..iterations) {
                mac.reset()
                mac.update(u)
                mac.doFinal(nextU, 0)
                val swap = u
                u = nextU
                nextU = swap
                for (j in t.indices) {
                    t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
            }
            Arrays.fill(u, 0)
            Arrays.fill(nextU, 0)
            System.arraycopy(t, 0, derived, (blockIdx - 1) * hLen, hLen)
        }
        Arrays.fill(passBytes, 0)
        return derived.copyOf(keyLengthBytes)
    }

    companion object {
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val AES_KEY_BYTES = 32
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = 16
        private const val KDF_SALT_BYTES = 16
        const val MIN_PASSPHRASE_LENGTH = 8
        const val DEFAULT_PBKDF2_ITERATIONS = 120_000
        const val MIN_PBKDF2_ITERATIONS = 10_000
        const val MAX_PBKDF2_ITERATIONS = 1_000_000
    }
}
