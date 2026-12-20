package com.cyril.workouttracker.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals the user's chosen Drive encryption key inside Android's Hardware-backed Keystore
 * so automatic background sync never stores the key in plaintext on disk and never prompts
 * during workouts.
 */
object KeystoreSecretStore {

  private const val ANDROID_KEYSTORE = "AndroidKeyStore"
  private const val KEY_ALIAS = "com.cyril.workouttracker.drive_vault_master_v1"
  private const val GCM_TAG_BITS = 128

  data class SealedBlob(
    val ciphertextBase64: String,
    val ivBase64: String
  )

  fun sealSecret(plainSecret: String): SealedBlob {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateHardwareKey())
    val encrypted = cipher.doFinal(plainSecret.toByteArray(Charsets.UTF_8))
    return SealedBlob(
      ciphertextBase64 = Base64.encodeToString(encrypted, Base64.NO_WRAP),
      ivBase64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
    )
  }

  fun unsealSecret(ciphertextBase64: String, ivBase64: String): String? {
    if (ciphertextBase64.isBlank() || ivBase64.isBlank()) return null
    return runCatching {
      val encrypted = Base64.decode(ciphertextBase64, Base64.NO_WRAP)
      val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, getOrCreateHardwareKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
      cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }.getOrNull()
  }

  private fun getOrCreateHardwareKey(): SecretKey {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
    if (existing != null) return existing

    val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    val spec = KeyGenParameterSpec.Builder(
      KEY_ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .build()
    keyGen.init(spec)
    return keyGen.generateKey()
  }
}
