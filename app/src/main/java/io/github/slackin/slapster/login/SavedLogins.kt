package io.github.slackin.slapster.login

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.slackin.slapster.source.Server
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONException
import org.json.JSONObject

private const val KEYSTORE = "AndroidKeyStore"
private const val KEY_ALIAS = "server-logins"
private const val CIPHER = "AES/GCM/NoPadding"
private const val IV_LENGTH = 12
private const val TAG_BITS = 128

/**
 * Remembers logins, encrypted with a key that can't be taken off the device.
 * Failing to save or read one only means the user has to type it again.
 */
class SavedLogins(context: Context) {
    private val preferences = context.getSharedPreferences("server-logins", Context.MODE_PRIVATE)

    fun save(server: Server, login: Login) {
        val name = server.nameForLogin
        try {
            val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
            cipher.updateAAD(name.toByteArray())
            val plain = when (login) {
                Login.Guest -> JSONObject().put("guest", true)
                is Login.Account -> JSONObject()
                    .put("username", login.username)
                    .put("password", login.password)
                is Login.Key -> JSONObject()
                    .put("username", login.username)
                    .put("key", login.key)
                    .put("passphrase", login.passphrase)
            }.toString()
            val stored = cipher.iv + cipher.doFinal(plain.toByteArray())
            preferences.edit().putString(name, Base64.encodeToString(stored, Base64.NO_WRAP)).apply()
        } catch (_: GeneralSecurityException) {
            forget(server)
        }
    }

    fun load(server: Server): Login? {
        val name = server.nameForLogin
        val stored = preferences.getString(name, null) ?: return null
        return try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_LENGTH))
            cipher.updateAAD(name.toByteArray())
            val plain = JSONObject(String(cipher.doFinal(bytes, IV_LENGTH, bytes.size - IV_LENGTH)))
            when {
                plain.optBoolean("guest") -> Login.Guest
                plain.has("key") ->
                    Login.Key(plain.getString("username"), plain.getString("key"), plain.getString("passphrase"))
                else -> Login.Account(plain.getString("username"), plain.getString("password"))
            }
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: JSONException) {
            null
        }
    }

    /** Where these servers are. */
    val addresses: List<String> get() = preferences.all.keys.map { it.substringAfter('/') }

    fun forget(server: Server) = preferences.edit().remove(server.nameForLogin).apply()

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }
}
