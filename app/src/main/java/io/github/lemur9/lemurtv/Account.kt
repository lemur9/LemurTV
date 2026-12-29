package io.github.lemur9.lemurtv

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.net.IDN
import javax.net.ssl.SSLException

private fun loginAddress(input: String): String {
    val value = input.trim()
    if (value.isEmpty()) throw ApiFailure("请输入服务域名或 HTTPS 地址")
    if (value.contains("://")) return value
    val host = runCatching { IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES) }.getOrNull()
    if (host == null || host.length > 253 || '.' !in host || host.substringAfterLast('.').firstOrNull()?.isLetter() != true) {
        throw ApiFailure("请输入域名，或填写完整的 HTTPS 地址")
    }
    return "https://$host"
}

internal class Account(app: Application) : AndroidViewModel(app) {
    val cache = HomeCache(app)
    private val store = SessionStore(app)
    private var api: MoonApi? = null
    var sync: HistorySync? = null
        private set
    private var task: Job? = null
    var catalog by mutableStateOf<Catalog?>(null)
        private set
    var busy by mutableStateOf(true)
        private set
    var error by mutableStateOf("")
        private set
    var qr by mutableStateOf("")
        private set
    var address by mutableStateOf(store.server)
    val connected get() = api != null
    var displayName by mutableStateOf("")
        private set
    var scope by mutableStateOf("")
        private set

    init {
        runTask {
            val saved = withContext(Dispatchers.IO) { store.read() }
            if (saved != null) {
                api = MoonApi(saved.server, store, saved)
                load()
            }
        }
    }

    private fun runTask(block: suspend () -> Unit) {
        if (task?.isActive == true) {
            if (busy) return
            task?.cancel()
        }
        task = viewModelScope.launch {
            busy = catalog == null
            error = ""
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Expired) {
                signOut()
                error = "会话已失效，请重新登录"
            } catch (e: ApiFailure) {
                error = e.reason
            } catch (_: SSLException) {
                error = "TLS 连接失败，请检查证书和设备时间"
            } catch (_: IOException) {
                error = "连接失败，请检查网络和服务地址"
            } catch (_: Exception) {
                error = "服务响应不兼容或设备无法保存会话"
            } finally {
                if (isActive) busy = false
                qr = ""
            }
        }
    }

    fun connect(username: String, password: String, scan: Boolean) = runTask {
        val client = MoonApi(loginAddress(address), store)
        if (scan) client.scan { qr = it } else client.login(username, password)
        qr = ""
        api = client
        address = client.server
        load()
    }

    suspend fun phoneLogin(server: String): String {
        require(!busy && !connected && server.length in 1..2048)
        address = server
        connect("", "", true)
        snapshotFlow { qr.isNotEmpty() || !busy }.first { it }
        if (qr.isEmpty()) throw ApiFailure(error.ifBlank { "请重新扫码" })
        return qr
    }

    private var recoveryPending = false

    private suspend fun load() {
        val client = api ?: return
        val started = android.os.SystemClock.elapsedRealtime()
        val session = withContext(Dispatchers.IO) { store.read() } ?: throw Expired()
        withContext(Dispatchers.IO) { Services.migrateRoutes(client.server) }
        Tmdb.bind(client)
        displayName = cookieUsername(session.cookie).ifBlank {
            session.account.takeUnless { runCatching { java.util.UUID.fromString(it) }.isSuccess }
                ?.takeIf { it.isNotBlank() } ?: "已登录"
        }
        scope = "${client.server}|${session.account}"
        val owner = scope
        if (sync == null) {
            sync = HistorySync(getApplication(), owner, client, viewModelScope,
                { if (api === client) sessionExpired() }) { recent ->
                val current = catalog
                if (api === client && current != null) {
                    catalog = current.copy(rows = current.rows + ("继续观看" to recent))
                }
            }
        }
        val library = checkNotNull(sync)
        val cached = coroutineScope {
            val rows = async(Dispatchers.IO) { cache.read(owner) }
            library.history.restore()
            rows.await()
        }
        if (api !== client) return
        var first = true
        val fresh = HomeRepository(client).load(cached, {
            withContext(Dispatchers.Main.immediate) {
                library.history.refresh()
                library.history.films
            }
        }) update@{ rows, missing, _ ->
            if (api !== client) return@update
            val recent = library.history.films
            val updated = Catalog(rows + ("继续观看" to recent), missing)
            if (updated.all.isNotEmpty()) {
                catalog = updated
                busy = false
                if (first) {
                    diagnostic { android.util.Log.i("LemurHome","first data=${android.os.SystemClock.elapsedRealtime()-started}ms cached=${cached.isNotEmpty()}") }
                    first = false
                }
            }
        }
        diagnostic { android.util.Log.i("LemurHome","finished=${android.os.SystemClock.elapsedRealtime()-started}ms rows=${fresh.size}") }
        if (first) catalog = Catalog(emptyMap(), HomeRepository(client).charts().keys.toList())
        recoveryPending = catalog?.missing?.isNotEmpty() == true
        if (fresh.keys.any { it != "继续观看" }) withContext(Dispatchers.IO) {
            runCatching { cache.save(owner, fresh) }
        }
    }

    suspend fun checkConnection(report: (String, String) -> Unit) {
        val client = api ?: return
        val owner = scope
        val recovered = checkHomeServices(client, report)
        if (client !== api || recovered.isEmpty()) return
        val current = catalog ?: return
        catalog = current.copy(rows = current.rows + recovered, missing = current.missing - recovered.keys)
        withContext(Dispatchers.IO) { runCatching { cache.save(owner, recovered) } }
    }

    fun searchService() = api?.let { VideoSearch(it) }

    fun sessionExpired() {
        signOut()
        error = "会话已失效，请重新登录"
    }

    fun recoverHome() {
        if (!recoveryPending || task?.isActive == true) return
        val client = api ?: return
        val owner = scope
        val missing = catalog?.missing.orEmpty()
        recoveryPending = false
        runTask {
            val charts = HomeRepository(client).charts().filterKeys { it in missing }
            val restored = supervisorScope {
                charts.map { (name, load) ->
                    async(Dispatchers.IO) {
                        try {
                            withTimeoutOrNull(8000) { name to load() }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Expired) { throw e }
                        catch (_: Exception) { null }
                    }
                }.awaitAll().filterNotNull().toMap()
            }
            if (client !== api || restored.isEmpty()) return@runTask
            val current = catalog ?: return@runTask
            catalog = current.copy(rows = current.rows + restored, missing = current.missing - restored.keys)
            withContext(Dispatchers.IO) { runCatching { cache.save(owner, restored) } }
        }
    }

    fun retry() = runTask { load() }

    fun cancelScan() { task?.cancel(); busy = false; qr = "" }

    fun signOut() {
        task?.cancel()
        busy = false
        cache.clear()
        sync?.close()
        sync = null
        viewModelScope.launch { io.github.lemur9.lemurtv.player.clearComments(getApplication()) }
        io.github.lemur9.lemurtv.player.VodManifest.clear()
        Services.artwork.evictAll()
        Tmdb.bind(null)
        api = null
        catalog = null
        error = ""
        store.clear()
    }
}
