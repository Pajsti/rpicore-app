package cz.rpicore.app.core.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Heslo rpicore + session cookies, šifrované AES-256-GCM klíčem v Android Keystore (ARCHITECTURE §5.1).
 * Klíč nevyžaduje autentizaci uživatele (služby na pozadí se musí umět přihlásit).
 * Nic z toho se nezálohuje (allowBackup=false, dataExtractionRules vylučují vše).
 */
class CredentialStore(context: Context) {
    private val prefs = context.getSharedPreferences("cred", Context.MODE_PRIVATE)
    private val lock = Any()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(enc: String): String? = runCatching {
        val all = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12)) }
        String(c.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
    }.getOrNull()

    private fun put(k: String, v: String?) = synchronized(lock) {
        prefs.edit().apply { if (v == null) remove(k) else putString(k, encrypt(v)) }.apply()
    }

    private fun get(k: String): String? = synchronized(lock) { prefs.getString(k, null)?.let(::decrypt) }

    var password: String?
        get() = get("pw")
        set(v) = put("pw", v)

    fun cookie(hostKey: String): String? = get("ck:$hostKey")
    fun setCookie(hostKey: String, value: String?) = put("ck:$hostKey", value)

    fun clearCookies() = synchronized(lock) {
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith("ck:") }.forEach(::remove) }.apply()
    }

    fun clearAll() = synchronized(lock) { prefs.edit().clear().apply() }

    private companion object {
        const val ALIAS = "rpicore_cred_v1"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
