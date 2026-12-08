package dev.hooky.android.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps resumable upload capabilities encrypted and bound to their source project. */
class UploadCheckpointStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun read(projectId: String, sourceUri: String, sizeBytes: Long?, mimeType: String): String? {
        val key = storageKey(projectId)
        val encodedIv = preferences.getString("$key.iv", null) ?: return null
        val encodedCiphertext = preferences.getString("$key.ciphertext", null) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(TAG_BITS, Base64.decode(encodedIv, Base64.NO_WRAP)),
            )
            cipher.updateAAD(sourceIdentity(projectId, sourceUri, sizeBytes, mimeType))
            String(cipher.doFinal(Base64.decode(encodedCiphertext, Base64.NO_WRAP)), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            clear(projectId)
            null
        }
    }

    fun write(projectId: String, sourceUri: String, sizeBytes: Long?, mimeType: String, checkpointJson: String) {
        require(checkpointJson.isNotBlank()) { "Upload checkpoint is empty." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(sourceIdentity(projectId, sourceUri, sizeBytes, mimeType))
        val ciphertext = cipher.doFinal(checkpointJson.toByteArray(StandardCharsets.UTF_8))
        val key = storageKey(projectId)
        check(
            preferences.edit()
                .putString("$key.iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString("$key.ciphertext", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .commit(),
        ) { "Upload checkpoint could not be saved." }
    }

    fun clear(projectId: String) {
        val key = storageKey(projectId)
        preferences.edit().remove("$key.iv").remove("$key.ciphertext").commit()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun storageKey(projectId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(projectId.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "$KEY_PREFIX$digest"
    }

    private fun sourceIdentity(projectId: String, sourceUri: String, sizeBytes: Long?, mimeType: String): ByteArray =
        listOf(projectId, sourceUri, sizeBytes?.toString() ?: "unknown-size", mimeType.trim().lowercase())
            .joinToString("\u0000")
            .toByteArray(StandardCharsets.UTF_8)

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "hooky.upload-checkpoint.v1"
        const val KEY_PREFIX = "upload_checkpoint_"
        const val PREFERENCES = "hooky_secrets"
        const val TAG_BITS = 128
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
