package io.github.lemur9.lemurtv

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import java.io.IOException
import javax.net.ssl.SSLException

internal class Account(app: Application) : AndroidViewModel(app) {
    private val cache = HomeCache(app)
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
    var scope by mutableStateOf("preview")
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
        val client = MoonApi(address, store)
        if (scan) client.scan { qr = it } else client.login(username, password)
        qr = ""
        api = client
        address = client.server
        load()
    }

    private suspend fun load() {
        val client = api ?: return
        val started = android.os.SystemClock.elapsedRealtime()
        val session = withContext(Dispatchers.IO) { store.read() } ?: throw Expired()
        scope = "${client.server}|${session.account}"
        val owner = scope
        if (sync == null) {
            sync = HistorySync(getApplication(), owner, client, viewModelScope) { recent, full ->
                val current = catalog
                if (api === client && current != null) {
                    val rows = current.rows.toMutableMap()
                    rows["继续观看"] = if (full) recent else (recent + rows["继续观看"].orEmpty())
                        .sortedByDescending { it.savedAt }
                        .distinctBy { it.titleKey() to it.year() }.take(50)
                    catalog = current.copy(rows = rows)
                }
            }
        }
        val cached = withContext(Dispatchers.IO) { cache.read(owner) }
        var first = true
        val previous = catalog?.rows?.get("继续观看").orEmpty()
        val fresh = HomeRepository(client).load(cached) update@{ rows, missing, historyArrived ->
            if (api !== client) return@update
            val existing = catalog?.rows?.get("继续观看").orEmpty()
            val recent = when {
                !historyArrived || "继续观看" in missing -> existing
                existing == previous && sync?.hasPending() != true -> rows["继续观看"].orEmpty()
                else -> (existing + rows["继续观看"].orEmpty()).sortedByDescending { it.savedAt }
                    .distinctBy { it.titleKey() to it.year() }.take(50)
            }
            val updated = Catalog(rows + ("继续观看" to recent), missing)
            if (updated.all.isNotEmpty()) {
                catalog = updated
                busy = false
                if (first) {
                    android.util.Log.i("LemurHome","first data=${android.os.SystemClock.elapsedRealtime()-started}ms cached=${cached.isNotEmpty()}")
                    first = false
                }
            }
        }
        android.util.Log.i("LemurHome","finished=${android.os.SystemClock.elapsedRealtime()-started}ms rows=${fresh.size}")
        if (first) error = "暂未加载到片单，请检查站点后重试"
        if (sync?.hasPending() == true) sync?.refresh()
        if (fresh.keys.any { it != "继续观看" }) withContext(Dispatchers.IO) {
            runCatching { cache.save(owner, fresh) }
        }
    }

    fun searchService() = api?.let { VideoSearch(it) }

    fun sessionExpired() {
        signOut()
        error = "会话已失效，请重新登录"
    }

    fun retry() = runTask { load() }

    fun preview() {
        scope = "preview"
        catalog = samples
    }

    fun cancelScan() { task?.cancel(); busy = false; qr = "" }

    fun signOut() {
        task?.cancel()
        busy = false
        cache.clear()
        sync?.close()
        sync = null
        api = null
        catalog = null
        error = ""
        store.clear()
    }
}
