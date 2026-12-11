package app.freebudsfinder.cloud

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.security.KeyStore

internal class SessionVault(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("huawei_session", Context.MODE_PRIVATE)

    fun read(): String? {
        val encoded = prefs.getString("session", null) ?: return null
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            require(bytes.size > nonceLength + 16)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, nonceLength))
            cipher.doFinal(bytes, nonceLength, bytes.size - nonceLength).toString(Charsets.UTF_8)
        }.getOrElse { clear(); null }
    }

    fun save(validCookieHeader: String): Boolean = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        check(cipher.iv.size == nonceLength)
        val sealed = cipher.iv + cipher.doFinal(validCookieHeader.toByteArray(Charsets.UTF_8))
        prefs.edit().putString("session", Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
        true
    }.getOrDefault(false)

    fun clear() {
        prefs.edit().remove("session").apply()
        runCatching { keyStore().deleteEntry(alias) }
    }

    private fun key(create: Boolean): SecretKey {
        (keyStore().getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private companion object {
        const val alias = "freebuds-finder-huawei-session-v1"
        const val nonceLength = 12
    }
}
