package io.github.lemur9.lemurtv

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal object RemoteSettings {
    private val secrets = setOf("token","key","proxy")
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(6,TimeUnit.SECONDS).retryOnConnectionFailure(false).build()

    fun form(): JSONObject {
        val groups = JSONArray()
        for ((title,keys) in sections) {
            if (keys.isEmpty()) continue
            val items = JSONArray()
            for (key in keys) {
                if (Services.usesOfficialAddress(key)) continue
                val list = choices[key]
                val saved = Services[key]
                val secret = key in secrets
                val value = saved.ifBlank { list?.first() ?: defaults[key].orEmpty() }
                val seconds = Services["seekSeconds"].toIntOrNull() ?: 10
                val item = JSONObject().put("id",key).put("name",labels.getValue(key).substringBefore(" ·"))
                    .put("value",if (secret) "" else value).put("secret",secret).put("set",saved.isNotEmpty())
                    .put("url",key in urls).put("number",key in ranges)
                if (list != null && FOLLOW_SITE in list) item.put("follow", FOLLOW_SITE)
                condition(key)?.let { (parent,allowed) ->
                    item.put("parent",parent).put("allowed",JSONArray(allowed))
                }
                ranges[key]?.let { item.put("min",it.first).put("max",it.last) }
                if (list != null) item.put("options",JSONObject(list.associateWith {
                    if (key=="accelerate") (if (it=="开启") "逐步加大" else "固定秒数") else display(key,it,seconds)
                }))
                items.put(item)
            }
            groups.put(JSONObject().put("title",title).put("items",items))
        }
        return JSONObject().put("groups",groups)
    }

    fun changes(raw: JSONObject): Map<String,String> {
        require(raw.length() in 1..labels.size)
        return raw.keys().asSequence().associateWith { key ->
            require(key in labels)
            val text = (raw.get(key) as String).trim()
            require(text.length <= 2048 && text.none { it.isISOControl() })
            val list = choices[key]
            if (list != null) require(text in list)
            else require(validateInput(key,text)==null)
            if (key in urls && key != "proxy") text.trimEnd('/') else text
        }
    }

    // An endpoint change must not silently forward an existing credential to a new host.
    fun save(raw: JSONObject): JSONObject = synchronized(Services) {
        val values = changes(raw)
        for ((address,secret) in listOf("tmdb" to "key","dan" to "token")) {
            if (address in values && values[address]!=Services[address] &&
                Services[secret].isNotBlank() && secret !in values) {
                return@synchronized JSONObject().put("error","更换服务地址时，请重新填写或清除对应的密钥或令牌")
            }
        }
        Services.update(values)
        JSONObject().put("ok",true)
    }

    fun test(key: String, text: String): JSONObject {
        require(key in urls && text.isNotBlank() && text.length <= 2048 && validateInput(key,text)==null)
        val url = requireNotNull(text.toHttpUrlOrNull())
        // Probe just the configured host. Never include query strings, tokens or account cookies.
        val target = url.newBuilder().encodedPath("/").query(null).build()
        val start = android.os.SystemClock.elapsedRealtime()
        val result = try {
            client.newCall(Request.Builder().url(target).head().build()).execute().use {
                val elapsed = android.os.SystemClock.elapsedRealtime()-start
                "服务器可达 · ${elapsed} ms · HTTP ${it.code}"
            }
        } catch (_:javax.net.ssl.SSLException) { "证书或安全连接异常" }
        catch (_:java.net.UnknownHostException) { "找不到服务器，请检查域名" }
        catch (_:java.io.InterruptedIOException) { "连接超时" }
        catch (_:java.io.IOException) { "无法连接服务器" }
        return JSONObject().put("result",result)
    }
}
