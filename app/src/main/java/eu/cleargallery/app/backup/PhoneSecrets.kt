package eu.cleargallery.app.backup

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.core.content.edit
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val KEYS = "AndroidKeyStore"
private const val ALIAS = "cloud"
private const val IV_BYTES = 12

/** Encrypted with a key that never leaves the phone. What cannot be read any more counts as not there. */
class PhoneSecrets(context: Context) : Secrets {
    private val store = context.getSharedPreferences("cloud", Context.MODE_PRIVATE)

    @Synchronized
    private fun key(): SecretKey {
        val keys = KeyStore.getInstance(KEYS).apply { load(null) }
        (keys.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYS).apply { init(spec) }.generateKey()
    }

    override fun read(name: String): String? {
        val stored = store.getString(name, null) ?: return null
        return try {
            val bytes = Base64.getDecoder().decode(stored)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            cipher.updateAAD(name.toByteArray())
            cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).toString(Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            Log.w("PhoneSecrets", "Unreadable: ${e.javaClass.simpleName}")
            null
        } catch (e: IllegalArgumentException) {
            Log.w("PhoneSecrets", "Damaged: ${e.javaClass.simpleName}")
            null
        }
    }

    override fun write(name: String, value: String?) {
        if (value == null) return store.edit(commit = true) { remove(name) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(name.toByteArray())
        val bytes = cipher.iv + cipher.doFinal(value.toByteArray())
        store.edit(commit = true) { putString(name, Base64.getEncoder().encodeToString(bytes)) }
    }
}
