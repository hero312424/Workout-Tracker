package com.cyril.workouttracker.data

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class VaultDecryptionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Self-contained authenticated encryption for `.wtenc` Google Drive vault files.
 *
 * Binary layout:
 * - Bytes 0..3: Magic ASCII "WTV1"
 * - Byte  4   : Format version (1)
 * - Bytes 5..20 : 16-byte SecureRandom PBKDF2 salt
 * - Bytes 21..32: 12-byte SecureRandom AES-GCM IV (nonce)
 * - Bytes 33..N : AES-256-GCM ciphertext + 128-bit authentication tag (AAD = bytes 0..32)
 */
object VaultCrypto {

  private val MAGIC = byteArrayOf('W'.code.toByte(), 'T'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())
  internal const val FORMAT_VERSION: Byte = 1
  private const val SALT_BYTES = 16
  private const val IV_BYTES = 12
  private const val HEADER_BYTES = 4 + 1 + SALT_BYTES + IV_BYTES // 33 bytes
  private const val GCM_TAG_BITS = 128
  internal const val MIN_VAULT_BYTES = HEADER_BYTES + (GCM_TAG_BITS / 8)
  private const val PBKDF2_ITERATIONS = 210_000
  private const val KEY_BITS = 256
  private const val MAX_PLAINTEXT_BYTES = MAX_BACKUP_READ_BYTES - MIN_VAULT_BYTES

  internal fun hasWtv1Magic(bytes: ByteArray): Boolean =
    bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

  private val secureRandom = SecureRandom()
  private val vaultJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
  }

  private const val KEY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

  fun generateStrongKey(): String {
    return (1..4).joinToString("-") {
      buildString(5) {
        repeat(5) {
          append(KEY_ALPHABET[secureRandom.nextInt(KEY_ALPHABET.length)])
        }
      }
    }
  }

  fun encryptState(state: PersistedAppState, userKey: String): ByteArray {
    val cleanKey = userKey.trim()
    require(cleanKey.length >= 4) { "Encryption key must be at least 4 characters." }
    val plaintext = vaultJson.encodeToString(state).toByteArray(Charsets.UTF_8)
    return encryptBytes(plaintext, cleanKey)
  }

  fun decryptState(vaultBytes: ByteArray, userKey: String): PersistedAppState {
    val cleanKey = userKey.trim()
    require(cleanKey.isNotEmpty()) { "Enter your encryption key first." }
    val plaintext = decryptBytes(vaultBytes, cleanKey)
    return try {
      SessionStateReducer.parseImportJson(plaintext.toString(Charsets.UTF_8))
    } catch (e: Exception) {
      throw VaultDecryptionException("Decrypted file is not a valid Workout Tracker vault.", e)
    }
  }

  fun encryptBytes(plaintext: ByteArray, passphrase: String): ByteArray {
    val cleanPassphrase = passphrase.trim()
    require(cleanPassphrase.length >= 4) { "Encryption key must be at least 4 characters." }
    require(plaintext.size <= MAX_PLAINTEXT_BYTES) { "Vault payload exceeds maximum supported size." }
    val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
    val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
    val secretKey = deriveAesKey(cleanPassphrase, salt)

    val header = ByteBuffer.allocate(HEADER_BYTES)
      .put(MAGIC)
      .put(FORMAT_VERSION)
      .put(salt)
      .put(iv)
      .array()

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
    cipher.updateAAD(header)
    val ciphertext = cipher.doFinal(plaintext)

    return ByteBuffer.allocate(header.size + ciphertext.size)
      .put(header)
      .put(ciphertext)
      .array()
  }

  fun decryptBytes(vaultBytes: ByteArray, passphrase: String): ByteArray {
    val cleanPassphrase = passphrase.trim()
    require(cleanPassphrase.isNotEmpty()) { "Enter your encryption key first." }
    if (vaultBytes.size <= MIN_VAULT_BYTES) {
      throw VaultDecryptionException("Vault file is empty or truncated.")
    }
    if (vaultBytes.size > MAX_BACKUP_READ_BYTES) {
      throw VaultDecryptionException("Vault file exceeds maximum supported size.")
    }
    if (!hasWtv1Magic(vaultBytes)) {
      throw VaultDecryptionException("File is not an encrypted Workout Tracker (.wtenc) vault.")
    }
    val version = vaultBytes[4]
    if (version != FORMAT_VERSION) {
      throw VaultDecryptionException("Unsupported vault format version: $version")
    }

    val header = vaultBytes.copyOfRange(0, HEADER_BYTES)
    val salt = vaultBytes.copyOfRange(5, 5 + SALT_BYTES)
    val iv = vaultBytes.copyOfRange(5 + SALT_BYTES, HEADER_BYTES)
    val ciphertext = vaultBytes.copyOfRange(HEADER_BYTES, vaultBytes.size)

    val secretKey = deriveAesKey(cleanPassphrase, salt)
    return try {
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
      cipher.updateAAD(header)
      cipher.doFinal(ciphertext)
    } catch (badTag: AEADBadTagException) {
      throw VaultDecryptionException("Wrong encryption key (or modified vault file).", badTag)
    } catch (sec: GeneralSecurityException) {
      throw VaultDecryptionException("Decryption failed: ${sec.message}", sec)
    }
  }

  private fun deriveAesKey(passphrase: String, salt: ByteArray): SecretKeySpec {
    val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
    var keyBytes: ByteArray? = null
    return try {
      val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
      keyBytes = factory.generateSecret(spec).encoded
      SecretKeySpec(keyBytes, "AES")
    } finally {
      spec.clearPassword()
      keyBytes?.fill(0)
    }
  }
}
