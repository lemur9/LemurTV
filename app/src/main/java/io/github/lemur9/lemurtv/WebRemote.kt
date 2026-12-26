package io.github.lemur9.lemurtv

import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import java.net.*
import org.json.JSONObject
import kotlinx.coroutines.*

/** Local opt-in remote. Configuration is available only on the pairing screen. */
internal class WebRemote(private val activity:MainActivity) {
    var link by mutableStateOf("")
        private set
    var message by mutableStateOf("")
        private set
    @Volatile var configOpen = false
    var revision by mutableIntStateOf(0)
        private set
    var onSearch: ((String?) -> Unit)? = null
    var searchOnly = false
        private set
    private var job: Job?=null
    private val keys=mapOf("up" to 19,"down" to 20,"left" to 21,"right" to 22,
        "select" to 23,"back" to 4,"play" to 85,"menu" to 82)

    fun stop() {
        job?.cancel()
        job=null
        searchOnly=false
        link=""
        message=""
    }

    fun start(address:String, search:Boolean = false, login: (suspend (String) -> String)? = null) {
        stop()
        searchOnly=search
        message="正在启动…"
        job=activity.lifecycleScope.launch {
            try {
                withTimeout(if (login == null) 30*60*1000L else 5*60*1000L) {
                    withContext(Dispatchers.IO) {
                        val session=RemoteSession()
                        val page=activity.assets.open("phone.html").bufferedReader().use { it.readText() }
                            .replace("/*BUNDLE*/",activity.assets.open("phone-aes.js").bufferedReader().use { it.readText() })
                        val host=InetAddress.getByName(address)
                        require(host.isSiteLocalAddress)
                        ServerSocket(0,4,host).use { server ->
                            server.soTimeout=800
                            val origin="http://$address:${server.localPort}"
                            withContext(Dispatchers.Main) {
                                link="$origin/#${session.fragment}"
                                message="等待手机扫码"
                            }
                            while (isActive) {
                                try {
                                    server.accept().use { socket ->
                                        socket.soTimeout=1500
                                        if (!socket.inetAddress.isSiteLocalAddress) return@use
                                        val reader=socket.getInputStream().buffered()
                                        val header=StringBuilder()
                                        while (header.length<4096 && !header.endsWith("\r\n\r\n")) {
                                            val b=reader.read()
                                            if (b<0) return@use
                                            header.append(b.toChar())
                                        }
                                        val lines=header.toString().split("\r\n")
                                        if (!lines.any { it.equals("Host: "+origin.removePrefix("http://"),true) }) return@use
                                        val html = lines.first()=="GET / HTTP/1.1"
                                        val body = if (html) page.toByteArray() else {
                                            if (lines.first()!="POST /rpc HTTP/1.1" ||
                                                lines.none { it.equals("Origin: $origin",true) } ||
                                                lines.none { it.equals("Content-Type: application/octet-stream",true) }) return@use
                                            val size = lines.singleOrNull { it.startsWith("Content-Length:",true) }
                                                ?.substringAfter(':')?.trim()?.toIntOrNull() ?: return@use
                                            if (size !in 28..65536) return@use
                                            val bytes = ByteArray(size)
                                            java.io.DataInputStream(reader).readFully(bytes)
                                            val input = try { session.read(bytes) } catch (_:Exception) { return@use }
                                            ensureActive()
                                            val result = try {
                                                if (login == null) handle(input)
                                                else withContext(Dispatchers.Main) {
                                                    require(activity.hasWindowFocus() && input.optString("op") == "login")
                                                    val url = login(input.getString("address"))
                                                    JSONObject().put("url", url)
                                                }
                                            }
                                            catch (e: io.github.lemur9.lemurtv.data.ApiFailure) { JSONObject().put("error", e.reason) }
                                            catch (e:CancellationException) { throw e }
                                            catch (_:IllegalArgumentException) { JSONObject().put("error","请检查填写的地址或数值") }
                                            catch (_:Exception) { JSONObject().put("error","操作失败，请重试") }
                                            session.reply(bytes,result)
                                        }
                                        val type = if (html) "text/html; charset=utf-8" else "application/octet-stream"
                                        val out = socket.getOutputStream()
                                        out.write(("HTTP/1.1 200 OK\r\nCache-Control: no-store\r\n"+
                                            "Content-Type: $type\r\nX-Frame-Options: DENY\r\n"+
                                            "Content-Security-Policy: default-src 'none'; connect-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'\r\n"+
                                            "Referrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray())
                                        out.write(body)
                                    }
                                } catch (_:java.io.IOException) { ensureActive() }
                            }
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) { link=""; message=if (login == null) "遥控已到期" else "二维码已过期，请返回重试" }
            catch (e:CancellationException) { throw e }
            catch (_:Exception) { link=""; message="无法启动遥控，请检查局域网" }
        }
    }

    private suspend fun handle(input: JSONObject): JSONObject {
        val op = input.getString("op")
        if (op == "search" || op == "pairSearch") return withContext(Dispatchers.Main) {
            val sink = onSearch
            if (!activity.hasWindowFocus() || link.isBlank() || sink == null) {
                JSONObject().put("error","请先在电视上打开搜索页")
            } else {
                val text = if (op == "search") input.getString("text").take(100) else null
                sink(text)
                JSONObject().put("ok",true)
            }
        }
        if (searchOnly) return JSONObject().put("error","请重新扫码")
        val key = keys[op]
        val allowed = withContext(Dispatchers.Main) {
            if (!activity.hasWindowFocus() || link.isBlank()) false
            else if (key != null) {
                if (key==4) activity.onBackPressedDispatcher.onBackPressed()
                else {
                    activity.window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,key))
                    activity.window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,key))
                }
                true
            } else configOpen
        }
        if (!allowed) return JSONObject().put("error","请在电视上打开设置 → 手机配置")
        if (key != null) return JSONObject().put("ok",true)
        currentCoroutineContext().ensureActive()
        return when (op) {
            "form" -> {
                withContext(Dispatchers.Main) { message="手机已连接" }
                RemoteSettings.form()
            }
            "test" -> RemoteSettings.test(input.getString("key"),input.getString("value"))
            "save" -> {
                val result = RemoteSettings.save(input.getJSONObject("values"))
                if (result.optBoolean("ok")) withContext(Dispatchers.Main) {
                    revision++
                    message="已保存到电视"
                }
                result
            }
            else -> JSONObject().put("error","不支持的操作")
        }
    }
}
