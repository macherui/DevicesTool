package com.machrui.devicestool.temproot

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/** 内置 Shizuku 安装器的失败类型：导出 / 校验 / 交给系统安装器时出问题都抛它。 */
class ShizukuInstallError(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * 内置 Shizuku 安装器（第三方 APK 原样打进 assets，本应用只负责「装」）。
 *
 * ## 为什么内置
 *
 * 上一版只能把用户丢给应用商店 / https://shizuku.rikka.app ：商店版本更新滞后、
 * 非 GMS 设备没有商店、网页下载要用户自己找对文件。三条链路（见 TempRootChannel）
 * 又都依赖 Shizuku，装不上就等于整页不可用。所以把官方 v13.6.0 的 APK 原样放进
 * assets/shizuku/，用户点一下就能装。
 *
 * ## 边界（写死在代码里，别在这里长功能）
 *
 *  - **不改包**：assets 里是官方原包，不重签名、不二次压缩、不塞 dex；导出时逐字节
 *    校验大小与 sha256（[EXPECTED_BYTES] / [EXPECTED_SHA256]），不符就报错、删掉
 *    半截文件——宁可装不上，也不装一个「来历不明」的包；
 *  - **不管运行时**：装完之后的启动（ADB）、授权、binder 生命周期全归 Shizuku 自己，
 *    本应用只读 [installedVersion] 与 [ShizukuBridge.status]；
 *  - **跳权限而不强装**：Android 8.0+ 要用户逐 App 打开「安装未知应用」，没开时先跳
 *    [unknownSourcesIntent] 对应的系统开关页，绝不循环弹安装器。
 *
 * ## 链路
 *
 *   assets/shizuku/shizuku-v13.6.0.apk
 *        │ exportApk()  复制 + 校验（大小 / sha256）
 *        ▼
 *   cacheDir/shizuku/shizuku-v13.6.0.apk
 *        │ FileProvider（authority = applicationId + ".fileprovider"；
 *        │ res/xml/file_paths.xml 里只暴露一条 <cache-path name="shizuku" path="shizuku/" />）
 *        ▼
 *   content://com.machrui.devicestool.fileprovider/shizuku/shizuku-v13.6.0.apk
 *        │ installIntent()  ACTION_VIEW + application/vnd.android.package-archive
 *        │                  + FLAG_GRANT_READ_URI_PERMISSION（ACTION_INSTALL_PACKAGE 兜底）
 *        ▼
 *   系统安装器（权限与运行状态由 Shizuku 自己管理）
 *
 * ## 包名
 *
 * Shizuku manager 的真实包名是 moe.shizuku.privileged.api（官方 APK 的 packageName，
 * 本仓库 [ShizukuBridge.MANAGER_PACKAGE] 用的就是它）。需求里写的 moe.shizuku.manager
 * 并不是官方 APK 的包名，但为了兼容那一路说法，[MANAGER_PACKAGES] 两个都查：
 * 真实包名优先，查不到再查 moe.shizuku.manager。
 */
object ShizukuInstaller {

    /** 内置的 Shizuku 版本（与 assets 里的文件名、[EXPECTED_SHA256] 一一对应）。 */
    const val BUNDLED_VERSION: String = "13.6.0"

    /** assets 下的目录与文件名（文件名带版本号：换版本时旧文件必然被删掉，不会残留）。 */
    const val ASSET_DIR: String = "shizuku"
    const val ASSET_NAME: String = "shizuku-v13.6.0.apk"
    const val ASSET_PATH: String = ASSET_DIR + "/" + ASSET_NAME

    /** 官方 APK 的字节数与 sha256（sha256sum shizuku-v13.6.0.apk 可复现）。 */
    const val EXPECTED_BYTES: Long = 2_571_773L
    const val EXPECTED_SHA256: String =
        "6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f"

    /** 导出的 APK 落在 cacheDir/shizuku/（FileProvider 只暴露这一个子目录）。 */
    const val CACHE_SUBDIR: String = "shizuku"

    /** 系统安装器认的 MIME。 */
    const val MIME_APK: String = "application/vnd.android.package-archive"

    /** FileProvider 的 authority 后缀，与 Manifest 里 provider 的 authorities 一致。 */
    const val FILE_PROVIDER_SUFFIX: String = ".fileprovider"

    /** Shizuku 项目主页（许可证与来源说明里的链接）。 */
    const val PROJECT_URL: String = "https://github.com/RikkaApps/Shizuku"

    /**
     * Shizuku manager 的包名候选（顺序即优先级）。
     *
     * 第一个是官方 APK 的真实包名（见本对象 KDoc）；第二个是需求里提到的写法，留着兼容。
     */
    val MANAGER_PACKAGES: List<String> = listOf("moe.shizuku.privileged.api", "moe.shizuku.manager")

    private const val BUFFER_BYTES: Int = 64 * 1024

    /** 版本号开头的数字段（13.6.0.r1086.2650830c -> 13.6.0）。 */
    private val VERSION_PREFIX = Regex("""^\d+(?:\.\d+)*""")

    // —————————————————————————— 版本 ——————————————————————————

    /** 内置版本号（13.6.0）。 */
    fun bundledVersion(): String = BUNDLED_VERSION

    /** 内置 APK 的字节数（报告 / 说明文案用）。 */
    fun bundledSizeBytes(): Long = EXPECTED_BYTES

    /** 内置 APK 的体积文案（2571773 -> "2.5 MB"）。 */
    fun bundledSizeLabel(): String = formatBytes(EXPECTED_BYTES)

    /**
     * 设备上 Shizuku 的版本；没装返回 null，装了但读不到 versionName 返回空串。
     *
     * 官方 manager 的 versionName 形如 13.6.0.r1086.2650830c（后缀是构建号与 commit），
     * 所以返回前先经 [normalizeVersion] 归一成 13.6.0——页面要显示「已安装 13.6.0」，
     * 比较也要拿数字段比。
     */
    fun installedVersion(context: Context): String? {
        for (pkg in MANAGER_PACKAGES) {
            val info = packageInfoOrNull(context, pkg) ?: continue
            val name = info.versionName
            return normalizeVersion(name) ?: name?.takeIf { it.isNotBlank() } ?: ""
        }
        return null
    }

    /** 13.6.0.r1086.2650830c / 13.6 -> 13.6.0 / 13.6（取开头的数字段）。 */
    fun normalizeVersion(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        return VERSION_PREFIX.find(text)?.value
    }

    /**
     * 数字段逐个比较：左 < 右 -> -1，相等 -> 0，左 > 右 -> 1。
     *
     * 段数不同时缺的段按 0 处理（13.6 == 13.6.0），这样归一前后的版本号可以互比。
     */
    fun compareVersions(left: String, right: String): Int {
        val a = versionSegments(left)
        val b = versionSegments(right)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0L }
            val y = b.getOrElse(i) { 0L }
            if (x != y) return if (x < y) -1 else 1
        }
        return 0
    }

    /** 内置版本比设备上的新（要求「可更新到 13.6.0」）；没装 / 同版本 / 设备上更新都为 false。 */
    fun shouldOfferUpdate(installed: String?, bundled: String = BUNDLED_VERSION): Boolean {
        val current = normalizeVersion(installed) ?: return false
        return compareVersions(bundled, current) > 0
    }

    /**
     * 是否已经授予「安装未知应用」。
     *
     * Android 8.0 之前没有这个开关（装 APK 只看「未知来源」全局开关），一律视为已授予。
     */
    fun hasInstallPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    // —————————————————————————— 导出（assets -> cache）——————————————————————————

    /**
     * 把内置 APK 复制到 cacheDir/shizuku/shizuku-v13.6.0.apk 并校验。
     *
     * 每次覆盖写（FileProvider 的 uri 不变，安装器读到的一定是刚校验过的那份）。
     *
     * @throws ShizukuInstallError asset 缺失 / 写失败 / 大小或 sha256 不符
     */
    fun exportApk(context: Context): File {
        val dir = File(context.cacheDir, CACHE_SUBDIR)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw ShizukuInstallError("无法创建缓存目录：" + dir.absolutePath)
        }
        val target = File(dir, ASSET_NAME)
        val input = try {
            context.assets.open(ASSET_PATH)
        } catch (t: Throwable) {
            throw ShizukuInstallError("内置安装包缺失（assets/" + ASSET_PATH + "）", t)
        }
        return input.use { copyAsset(it, target) }
    }

    /**
     * 拷贝 + 校验的纯 IO 部分（单测用假的 [InputStream] 打这条链路）。
     *
     * 校验失败会删掉目标文件：cacheDir 里的半截 APK 既不能装，也会被下次 [exportApk]
     * 当成「已导出」，留着只会让错误更难查。
     */
    fun copyAsset(
        input: InputStream,
        target: File,
        expectedBytes: Long = EXPECTED_BYTES,
        expectedSha256: String = EXPECTED_SHA256,
    ): File {
        target.parentFile?.let { parent ->
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                throw ShizukuInstallError("无法创建缓存目录：" + parent.absolutePath)
            }
        }
        try {
            target.outputStream().use { output -> input.copyTo(output, BUFFER_BYTES) }
            verify(target, expectedBytes, expectedSha256)
            return target
        } catch (t: Throwable) {
            target.delete()
            if (t is ShizukuInstallError) throw t
            throw ShizukuInstallError("写入内置安装包失败：" + describe(t), t)
        }
    }

    /** 校验文件的大小与 sha256；不符抛 [ShizukuInstallError]。 */
    fun verify(
        file: File,
        expectedBytes: Long = EXPECTED_BYTES,
        expectedSha256: String = EXPECTED_SHA256,
    ) {
        if (!file.isFile) throw ShizukuInstallError("内置安装包不存在：" + file.absolutePath)
        val size = file.length()
        if (size != expectedBytes) {
            throw ShizukuInstallError(
                "内置安装包大小不符：实际 " + size + " 字节，期望 " + expectedBytes + " 字节",
            )
        }
        val sha = sha256Hex(file)
        if (!sha.equals(expectedSha256, ignoreCase = true)) {
            throw ShizukuInstallError("内置安装包 sha256 不符：实际 " + sha + "，期望 " + expectedSha256)
        }
    }

    /** 文件 sha256（小写十六进制）。 */
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val out = StringBuilder()
        for (byte in digest.digest()) {
            out.append(String.format(Locale.US, "%02x", byte))
        }
        return out.toString()
    }

    // —————————————————————————— 安装 intent ——————————————————————————

    /**
     * 「安装未知应用」的系统开关页（Android 8.0+）；8.0 以下退到安全设置页。
     *
     * 带 package: 数据：部分 ROM 会直接把用户送到本应用那一行，而不是一长串 App 列表。
     */
    fun unknownSourcesIntent(context: Context): Intent {
        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
        } else {
            Settings.ACTION_SECURITY_SETTINGS
        }
        return Intent(action)
            .setData(Uri.parse("package:" + context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** 只按 uri 构造 intent（不碰 FileProvider；单测可以直接断言 action / type / flags）。 */
    fun installIntentFor(uri: Uri): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, MIME_APK)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * 兜底 intent（ACTION_INSTALL_PACKAGE 已废弃）。
     *
     * 个别 ROM 的 APK 处理者只认这个 action，删掉会让那些机器上「点安装」直接没反应；
     * 常规路径仍是 [installIntentFor] 的 ACTION_VIEW。与 updater/ApkUpdater.kt 的写法一致。
     */
    @Suppress("DEPRECATION")
    fun fallbackInstallIntentFor(uri: Uri): Intent = Intent(Intent.ACTION_INSTALL_PACKAGE)
        .setDataAndType(uri, MIME_APK)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * 交给系统安装器：FileProvider uri + ACTION_VIEW（首个）与 ACTION_INSTALL_PACKAGE（兜底）。
     *
     * @throws IllegalArgumentException 文件不在 FileProvider 暴露的目录里（配置错了就是 bug）
     */
    fun installIntents(context: Context, apk: File): List<Intent> {
        val uri = FileProvider.getUriForFile(
            context,
            context.packageName + FILE_PROVIDER_SUFFIX,
            apk,
        )
        return listOf(installIntentFor(uri), fallbackInstallIntentFor(uri))
    }

    /** 常规安装 intent（ACTION_VIEW）。 */
    fun installIntent(context: Context, apk: File): Intent = installIntents(context, apk).first()

    /** 打开 Shizuku 项目主页的 intent（许可证 / 来源说明那一行点它）。 */
    fun projectIntent(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(PROJECT_URL))

    // —————————————————————————— 小工具 ——————————————————————————

    /** 2571773 -> "2.5 MB"（1024 进制、1 位小数）。 */
    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return bytes.toString() + " B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
        return String.format(Locale.US, "%.1f MB", kb / 1024.0)
    }

    /** 异常 -> 一行可读文本（日志 / 提示用，不含设备标识）。 */
    fun describe(t: Throwable?): String {
        if (t == null) return "unknown"
        return t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
    }

    private fun packageInfoOrNull(context: Context, pkg: String): PackageInfo? = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(pkg, 0)
    } catch (t: Throwable) {
        // NameNotFoundException 是常态（没装），SecurityException 在个别 ROM 上也会出现
        null
    }

    private fun versionSegments(raw: String): List<Long> =
        normalizeVersion(raw)?.split(".")?.mapNotNull { it.toLongOrNull() } ?: emptyList()
}
