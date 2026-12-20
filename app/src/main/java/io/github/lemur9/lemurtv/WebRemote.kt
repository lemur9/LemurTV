package io.github.lemur9.lemurtv

import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import java.net.*
import kotlinx.coroutines.*

/** Local, opt-in and restricted to navigation while this activity is foreground. */
internal class WebRemote(private val activity:MainActivity) {
    var link by mutableStateOf("")
        private set
    var message by mutableStateOf("")
        private set
    private var job: Job?=null
    private val keys=mapOf("up" to 19,"down" to 20,"left" to 21,"right" to 22,
        "select" to 23,"back" to 4,"play" to 85,"menu" to 82)

    fun stop() {
        job?.cancel()
        job=null
        link=""
        message=""
    }

    fun start(address:String) {
        stop()
        message="正在启动…"
        job=activity.lifecycleScope.launch {
            try {
                withTimeout(30*60*1000L) {
                    withContext(Dispatchers.IO) {
                        val token=java.util.UUID.randomUUID().toString()
                        val host=InetAddress.getByName(address)
                        require(host.isSiteLocalAddress)
                        ServerSocket(0,4,host).use { server ->
                            server.soTimeout=800
                            val origin="http://$address:${server.localPort}"
                            withContext(Dispatchers.Main) {
                                link="$origin/#$token"
                                message="仅限可信局域网，30 分钟后或退到后台时关闭"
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
                                        val request=lines.first()
                                        val body=if (request=="GET / HTTP/1.1") page else {
                                            if (!request.startsWith("POST /") || "Origin: $origin" !in lines ||
                                                lines.none { it.substringBefore(":").equals("X-Remote",true) && it.substringAfter(":").trim()==token }) return@use
                                            val code=keys[request.removePrefix("POST /").substringBefore(" ")] ?: return@use
                                            withContext(Dispatchers.Main) {
                                                if (activity.hasWindowFocus() && link.endsWith(token)) {
                                                    if (code==4) activity.onBackPressedDispatcher.onBackPressed()
                                                    else {
                                                        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,code))
                                                        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP,code))
                                                    }
                                                }
                                            }
                                            "OK"
                                        }
                                        socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nCache-Control: no-store\r\n"+
                                            "Content-Type: text/html; charset=utf-8\r\nX-Frame-Options: DENY\r\n"+
                                            "Referrer-Policy: no-referrer\r\nConnection: close\r\n\r\n"+body).toByteArray())
                                    }
                                } catch (_:java.io.IOException) { ensureActive() }
                            }
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) { link=""; message="遥控已到期" }
            catch (e:CancellationException) { throw e }
            catch (_:Exception) { link=""; message="无法启动遥控，请检查局域网" }
        }
    }

    private val page="""<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>LemurTV</title><style>body{background:#101b23;color:#54dac8;text-align:center;font:18px sans-serif}
        main{display:grid;grid-template-columns:repeat(3,1fr);gap:12px;margin:10vh auto;max-width:490px}
        button{border:0;border-radius:16px;background:#253845;color:white;height:15vh;font-size:21px}
        button:active,#select{background:#54dac8;color:#101b23}</style>
        <h2>LemurTV</h2><main><span></span><button id=up>↑</button><span></span>
        <button id=left>←</button><button id=select>确认</button><button id=right>→</button>
        <span></span><button id=down>↓</button><span></span>
        <button id=back>返回</button><button id=play>播放/暂停</button><button id=menu>菜单</button></main>
        <script>for(const b of document.querySelectorAll('button')) b.onclick=()=>fetch('/'+b.id,
        {method:'POST',headers:{'X-Remote':location.hash.slice(1)}}).catch(()=>document.querySelector('h2').textContent='请重新扫码')</script>"""
}
