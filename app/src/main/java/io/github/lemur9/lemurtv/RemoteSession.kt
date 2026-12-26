package io.github.lemur9.lemurtv

import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** One key per QR session. Requests and responses use separate nonce prefixes. */
internal class RemoteSession {
    private val random = SecureRandom()
    private val key = SecretKeySpec(ByteArray(32).also(random::nextBytes),"AES")
    private val used = mutableSetOf<String>()
    val fragment = Base64.encodeToString(key.encoded, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)

    fun read(body: ByteArray): JSONObject {
        require(body.size >= 28 && body[0].toInt() == 0 && used.size < 8192)
        val nonce = body.copyOf(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,nonce))
        val plain = cipher.doFinal(body,12,body.size-12)
        require(used.add(Base64.encodeToString(nonce,Base64.NO_WRAP)))
        return JSONObject(String(plain,Charsets.UTF_8))
    }

    fun reply(request: ByteArray, response: JSONObject): ByteArray {
        val nonce = request.copyOf(12).apply { this[0] = 1 }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key,GCMParameterSpec(128,nonce))
        return cipher.doFinal(response.toString().toByteArray())
    }
}
