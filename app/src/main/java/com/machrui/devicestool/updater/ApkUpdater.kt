package com.machrui.devicestool.updater

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 下载 + 交给系统安装器的结果。 */
sealed interface InstallOutcome {
    /** 已经有安装器接管了这个 APK。 */
    data object HandedOff : InstallOutcome

    /** 没有 App 能处理 APK。 */
    data object NoInstaller : InstallOutcome

    /** 没被授予「安装未知应用」，已跳到系统开关页。 */
    data object PermissionRequired : InstallOutcome

    /** 下载或安装失败。 */
    data class Failed(val message: String) : InstallOutcome

    /** 用户取消。 */
    data object Cancelled : InstallOutcome
}

/**
 * APK 下载 + 安装。
 *
 * 下载到 cacheDir/updates/（FileProvider 只暴露这个子目录，见 res/xml/file_paths.xml），
 * 然后用 ACTION_VIEW + application/vnd.android.package-archive 交给系统安装器 —— 不指定
 * 具体安装器，交给用户自己的默认选择（参考实现用的是同一套：自建 PackageInstaller 会话
 * 在部分 ROM 上会被静默拒绝）。
 *
 * 状态放在 process 级单例里而不是 Composition 的 remember 里：旋转屏幕会重建组合，
 * 用 rememberCoroutineScope 起下载会留下半截 APK。
 */
object ApkUpdater {

    private const val MIME_APK = "application/vnd.android.package-archive"

    /** cacheDir 下的子目录；每次下载前清空，最多只留一个 APK。 */
    private const val DOWNLOAD_DIR = "updates"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var inFlight: Boolean = false
        private set

    /** 0..1；未知总量（服务端没给 Content-Length）时为 null。 */
    @Volatile
    var progress: Float? = null
        private set

    @Volatile
    var lastOutcome: InstallOutcome? = null
        private set

    @Volatile
    private var connection: HttpURLConnection? = null

    @Volatile
    private var cancelled = false

    /** 下载并安装。下载进行中重复调用会被忽略。 */
    fun start(context: Context, apkUrl: String, fileName: String) {
        if (inFlight) return
        inFlight = true
        cancelled = false
        progress = null
        lastOutcome = null
        val app = context.applicationContext
        scope.launch {
            val outcome = try {
                val file = download(app, apkUrl, fileName)
                install(app, file)
            } catch (t: Throwable) {
                if (cancelled) InstallOutcome.Cancelled
                else InstallOutcome.Failed(t.message ?: t.javaClass.simpleName)
            }
            lastOutcome = outcome
            inFlight = false
        }
    }

    /** 中断下载。协程以 InstallOutcome.Cancelled 收尾（不是错误）。 */
    fun cancel() {
        cancelled = true
        runCatching { connection?.disconnect() }
    }

    private fun download(context: Context, apkUrl: String, fileName: String): File {
        val dir = File(context.cacheDir, DOWNLOAD_DIR)
        dir.listFiles()?.forEach { it.delete() }
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, fileName)

        val urlConnection = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "DevicesTool-Android")
        }
        connection = urlConnection
        if (cancelled) urlConnection.disconnect()
        try {
            val code = urlConnection.responseCode
            if (code !in 200..299) throw IOException("HTTP " + code)
            val total = urlConnection.contentLengthLong
            urlConnection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(8 * 1024)
                    var written = 0L
                    while (true) {
                        if (cancelled) throw IOException("已取消")
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        progress = if (total > 0L) {
                            (written.toFloat() / total).coerceIn(0f, 1f)
                        } else {
                            null
                        }
                    }
                    output.flush()
                }
            }
            return target
        } catch (t: Throwable) {
            target.delete()
            throw t
        } finally {
            connection = null
            urlConnection.disconnect()
        }
    }

    /**
     * 交给系统安装器；必要时先申请「安装未知应用」开关。
     *
     * 兜底保留 [Intent.ACTION_INSTALL_PACKAGE]（已废弃）：个别 ROM 的 APK 处理者只认这个
     * action，删掉会让那些机器上「下载完点安装」直接没反应。常规路径仍是 ACTION_VIEW，
     * 所以行为不变，只按编译器要求标注抑制（不是新增用法）。
     */
    @Suppress("DEPRECATION")
    private fun install(context: Context, file: File): InstallOutcome {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            // REQUEST_INSTALL_PACKAGES 是普通权限，但 API 26+ 还要用户在系统设置里逐 App 打开。
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                .setData(Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return InstallOutcome.PermissionRequired
        }

        val uri: Uri = FileProvider.getUriForFile(
            context,
            context.packageName + ".fileprovider",
            file,
        )
        // ACTION_VIEW 是常规路径；个别 ROM 的 APK 处理者只认 ACTION_INSTALL_PACKAGE。
        val actions = listOf(Intent.ACTION_VIEW, Intent.ACTION_INSTALL_PACKAGE)
        for (action in actions) {
            val intent = Intent(action)
                .setDataAndType(uri, MIME_APK)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return InstallOutcome.HandedOff
            } catch (e: ActivityNotFoundException) {
                // 换下一个 action 再试
            } catch (e: SecurityException) {
                // 同上
            }
        }
        return InstallOutcome.NoInstaller
    }
}
