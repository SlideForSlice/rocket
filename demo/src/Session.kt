package dev.rocket.demo

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Remembers the sign-in the way real apps do: encrypted with a key that never leaves the phone. */
class Session(context: Context) {
    private val saved = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun save() {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key() ?: newKey()) }
        saved.edit().putString("user", encode(cipher.doFinal("anna".toByteArray()))).putString("iv", encode(cipher.iv)).apply()
    }

    fun isSaved(): Boolean {
        val user = saved.getString("user", null) ?: return false
        val key = key() ?: return false
        val iv = GCMParameterSpec(128, decode(saved.getString("iv", null)!!))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, iv) }
        return String(cipher.doFinal(decode(user))) == "anna"
    }

    private fun key() = keys.getKey("session", null) as SecretKey?

    private fun newKey() = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(
            KeyGenParameterSpec.Builder("session", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
    }.generateKey()

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(text: String) = Base64.decode(text, Base64.NO_WRAP)
}
