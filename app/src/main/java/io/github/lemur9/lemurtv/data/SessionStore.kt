package io.github.lemur9.lemurtv.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class Session(val server: String, val cookie: String, val account: String)

internal class SessionStore(context: Context, bucket: String = "connection") {
    private val prefs = context.getSharedPreferences(bucket, Context.MODE_PRIVATE)
    val server get() = prefs.getString("server", "").orEmpty()

    private fun key(): SecretKey {
        val alias = "lemurtv.account"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
                generateKey()
            }
    }

    @Synchronized
    fun save(session: Session) {
        val data = JSONObject().put("cookie", session.cookie).put("account", session.account)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(session.server.toByteArray())
        val bytes = cipher.iv + cipher.doFinal(data.toString().toByteArray())
        check(prefs.edit().putString("server", session.server)
            .putString("session", Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }

    @Synchronized
    fun read(): Session? {
        val raw = prefs.getString("session", null) ?: return null
        return try {
            val bytes = Base64.decode(raw, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(server.toByteArray())
            val data = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12)))
            Session(server, data.getString("cookie"), data.getString("account"))
        } catch (_: Exception) {
            clear()
            null
        }
    }

    @Synchronized
    fun clear() = prefs.edit().remove("session").commit()
}
