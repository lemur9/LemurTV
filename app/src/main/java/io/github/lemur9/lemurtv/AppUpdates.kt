package io.github.lemur9.lemurtv

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private const val releases = "https://github.com/lemur9/LemurTV/releases"
private const val maxApk = 200L * 1024 * 1024
private val assetLine = Regex("""([a-fA-F0-9]{64})\s+\*?(LemurTV-v(\d{1,6}\.\d{1,6}\.\d{1,6})-arm(-debug)?\.apk)""")

private data class Asset(val sha: String, val name: String, val version: String, val debug: Boolean)
private fun versionNumber(value: String) = value.split('.').fold(0L) { acc, n -> acc * 1000000 + n.toLong() }

@Suppress("DEPRECATION")
private val signatureFlags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

@Suppress("DEPRECATION")
private fun PackageInfo.signers() = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners?.toSet()
    else signatures?.toSet()

internal class AppUpdates(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("app-updates", 0)
    private val installed = app.packageManager.getPackageInfo(app.packageName, signatureFlags)
    val version = installed.versionName.orEmpty()
    val debug = app.packageName.endsWith(".debug")
    private val directory = File(app.filesDir, "updates")
    private val apk = File(directory, "install.apk")
    private val partial = File(directory, "pending.apk")
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.MINUTES).build()
    var automatic by mutableStateOf(prefs.getBoolean("auto", true))
        private set
    var status by mutableStateOf("尚未检查")
        private set
    var busy by mutableStateOf(false)
        private set
    private var ready by mutableStateOf<Asset?>(null)
    val canInstall get() = ready != null
    private var available by mutableStateOf<Asset?>(null)
    val action get() = when {
        busy -> "正在处理"
        canInstall -> "安装 v${ready?.version}"
        available != null -> "下载 v${available?.version}"
        else -> "检查更新"
    }

    fun toggle() {
        automatic = !automatic
        prefs.edit().putBoolean("auto", automatic).apply()
        if (automatic && !busy && !canInstall) check()
    }

    fun startup() {
        if (busy || ready != null) return
        val pending = prefs.getString("pending", null)
        val elapsed = System.currentTimeMillis() - prefs.getLong("checked", 0)
        if (pending == null && (!automatic || elapsed in 0 until 21600000L)) {
            if (elapsed in 0 until 21600000L && automatic && available == null) status = "已是最新版本"
            return
        }
        runTask {
            if (pending != null) {
                val item = parse(pending).singleOrNull()
                if (item != null && item.debug == debug && versionNumber(item.version) > versionNumber(version) &&
                    withContext(Dispatchers.IO) { valid(apk, item) }) {
                    prepared(item)
                    return@runTask
                }
                discard()
            }
            if (automatic) refresh()
        }
    }

    private fun check() = runTask { refresh() }

    private fun runTask(task: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { task() }
            catch (e: CancellationException) { throw e }
            catch (_: SecurityException) { status = "安装包校验失败，已停止更新" }
            catch (_: Exception) { status = "连接或下载失败，请稍后重试" }
            finally { busy = false }
        }
    }

    private fun parse(text: String) = text.lineSequence().mapNotNull { line ->
        val m = assetLine.matchEntire(line.trim()) ?: return@mapNotNull null
        Asset(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4].isNotEmpty())
    }.toList()

    private suspend fun refresh() {
        status = "正在检查新版本…"
        val items = withContext(Dispatchers.IO) {
            get("$releases/latest/download/SHA256SUMS.txt") { body ->
                require(!body.source().request(65537))
                parse(body.string())
            }
        }
        val latest = items.maxOfOrNull { versionNumber(it.version) } ?: error("Invalid release")
        if (latest <= versionNumber(version)) {
            available = null
            status = "已是最新版本"
            prefs.edit().putLong("checked", System.currentTimeMillis()).apply()
            return
        }
        val item = items.singleOrNull { versionNumber(it.version) == latest && it.debug == debug }
        if (item == null) {
            available = null
            status = if (debug) "新版本暂未提供调试包" else "新版本暂未提供正式包"
            return
        }
        available = item
        status = "发现新版本 v${item.version}"
        if (automatic) download(item)
    }

    private suspend fun download(item: Asset) {
        status = "正在下载 v${item.version}"
        withContext(Dispatchers.IO) {
            directory.mkdirs()
            try {
                get("$releases/download/v${item.version}/${item.name}") { body ->
                    val length = body.contentLength()
                    require(length <= maxApk)
                    val buffer = ByteArray(65536)
                    var total = 0L
                    var last = -1L
                    val input = body.byteStream()
                    partial.outputStream().use { out ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= maxApk)
                            out.write(buffer, 0, n)
                            val progress = if (length > 0) total * 100 / length else total / 1048576
                            if (last != progress) {
                                last = progress
                                status = "正在下载  $progress" + if (length > 0) "%" else " MB"
                            }
                        }
                    }
                }
                status = "正在校验安装包…"
                if (!valid(partial, item)) throw SecurityException()
                check(partial.renameTo(apk))
            } finally { partial.delete() }
        }
        prefs.edit().putString("pending", "${item.sha}  ${item.name}").apply()
        prepared(item)
    }

    private fun prepared(item: Asset) {
        ready = item
        status = "v${item.version} 已下载，可安装"
    }

    private fun discard() {
        ready = null
        prefs.edit().remove("pending").apply()
        apk.delete()
    }

    private fun valid(file: File, item: Asset): Boolean {
        if (!file.isFile || file.length() !in 1..maxApk) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        if (!digest.digest().joinToString("") { "%02x".format(it) }.equals(item.sha, true)) return false
        val info = app.packageManager.getPackageArchiveInfo(file.path, signatureFlags) ?: return false
        return info.packageName == app.packageName && info.versionName == item.version &&
            PackageInfoCompat.getLongVersionCode(info) > PackageInfoCompat.getLongVersionCode(installed) &&
            !installed.signers().isNullOrEmpty() && installed.signers() == info.signers()
    }

    fun activate(activity: Activity) {
        if (busy) return
        val item = ready
        if (item == null) {
            val candidate = available
            if (candidate == null) check() else runTask { download(candidate) }
            return
        }
        runTask {
            if (!withContext(Dispatchers.IO) { valid(apk, item) }) {
                discard()
                throw SecurityException()
            }
            if (activity.isFinishing || activity.isDestroyed) return@runTask
            try {
                if (!app.packageManager.canRequestPackageInstalls()) {
                    try {
                        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${app.packageName}")))
                        status = "请允许安装应用，返回后再点安装"
                        return@runTask
                    } catch (_: android.content.ActivityNotFoundException) {
                        // Some TV firmware delegates permission prompts to the system installer.
                    }
                }
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.updates", apk)
                activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                prepared(item)
            } catch (_: Exception) { status = "设备无法打开安装器，请手动安装" }
        }
    }

    private fun <T> get(address: String, read: (ResponseBody) -> T): T {
        var url = address.toHttpUrl()
        repeat(5) {
            require(url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
                url.host in setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"))
            val req = Request.Builder().url(url).header("User-Agent", "LemurTV/$version").build()
            client.newCall(req).execute().use { res ->
                if (res.isRedirect) url = requireNotNull(url.resolve(res.header("Location") ?: error("Missing redirect")))
                else {
                    require(res.code == 200)
                    return read(res.body)
                }
            }
        }
        error("Redirect limit")
    }
}
