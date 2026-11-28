package com.machrui.devicestool.temproot

import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.os.Build
import android.os.Process
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * 临时 Root 的 Android 侧实现：设备事实读取、assets 读取、真实进程执行。
 *
 * 纯逻辑（profile 比对 / 导出 / 命令拼装 / 结果判定 / 状态机）都在同包其它文件里，
 * 那几份不依赖 Android，单测直接跑；本文件只做「和系统打交道」的部分。
 */

/** 读设备事实（只读接口，不采集任何用户数据，也不上传）。 */
object AndroidDeviceFacts {

    /** 当前设备的 uname -r / build id / 机型 / 平台 / 页大小 / ABI。 */
    fun read(): DeviceFacts = DeviceFacts(
        // Android 上 System.getProperty("os.version") 就是 uname -r
        kernelRelease = System.getProperty("os.version").orEmpty().trim(),
        buildId = Build.ID.orEmpty(),
        productDevice = Build.DEVICE.orEmpty(),
        boardPlatform = boardPlatform(),
        pageSize = runCatching {
            android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE).toInt()
        }.getOrDefault(4096),
        abi = Build.SUPPORTED_ABIS?.firstOrNull().orEmpty(),
    )

    /** `ro.board.platform`（Build 没有直接字段，读一次 getprop）。 */
    private fun boardPlatform(): String = runCatching {
        val p = ProcessBuilder("getprop", "ro.board.platform").redirectErrorStream(true).start()
        if (!p.waitFor(2, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            ""
        } else {
            p.inputStream.bufferedReader().use { it.readText() }.trim()
        }
    }.getOrDefault("")

    /** 本进程的 SELinux 上下文（`u:r:...:s0`）；读不到返回空串。 */
    fun selinuxContext(): String = runCatching {
        File("/proc/self/attr/current").readText().trim().trimEnd('\u0000')
    }.getOrDefault("")

    /**
     * `su -c id` 的输出；设备上没有 su 时返回 null。
     *
     * 只在**执行前**判断「是否已经有 root」（有 root 就不打这一发）与**执行后**取结论用。
     * 找不到 su 说明设备本来就没 root，这是本功能的正常前置状态。
     */
    fun suId(): String? {
        val su = SU_CANDIDATES.firstOrNull { File(it).exists() } ?: return null
        return runCatching {
            val p = ProcessBuilder(su, "-c", "id").redirectErrorStream(true).start()
            val text = if (p.waitFor(SU_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.inputStream.bufferedReader().use { it.readText() }
            } else {
                p.destroyForcibly()
                ""
            }
            text.trim().ifEmpty { null }
        }.getOrNull()
    }

    /** su 的常见位置（KernelSU / Magisk / 系统自带）。 */
    private val SU_CANDIDATES = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/data/adb/ksu/bin/su",
        "/debug_ramdisk/su",
    )

    /** su 探测的等待上限：没授权的 su 会停在授权提示上，不能无限等。 */
    private const val SU_TIMEOUT_SECONDS = 15L
}

/** assets 读取（生产实现）。 */
class AssetManagerTempRootAssetSource(private val assets: AssetManager) : TempRootAssetSource {

    override fun list(dir: String): List<String> = runCatching {
        assets.list(dir)?.toList().orEmpty()
    }.getOrDefault(emptyList())

    override fun read(path: String): ByteArray = assets.open(path).use(InputStream::readBytes)
}

/**
 * 真实进程执行：ProcessBuilder + 双线程读流 + 超时强杀。
 *
 * 超时按需求 180s（[TempRootRunner.DEFAULT_TIMEOUT_MS]）；到点先 destroy，宽限 2s 后
 * destroyForcibly —— 利用链跑在子进程里，主进程被反杀不影响应用本身。
 */
class SystemTempRootProcessHost(private val graceMs: Long = 2_000L) : TempRootProcessHost {

    override fun run(
        argv: List<String>,
        timeoutMs: Long,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult = run(argv, timeoutMs, emptyMap(), onLine)

    /**
     * 带环境变量的执行。
     *
     * JANUS-KSU 的 exploit 用 KSU_MODULE / KSU_LABEL / KSUD_SRC 覆盖模块与 ksud 路径
     * （默认去读 /data/local/tmp，普通应用写不进去），所以这里必须真的把 env 传给子进程。
     */
    override fun run(
        argv: List<String>,
        timeoutMs: Long,
        env: Map<String, String>,
        onLine: (TempRootStream, String) -> Unit,
    ): TempRootRunResult {
        val process = try {
            val builder = ProcessBuilder(argv)
            if (env.isNotEmpty()) builder.environment().putAll(env)
            builder.start()
        } catch (t: Throwable) {
            return TempRootRunResult(
                exitCode = 127,
                startError = t.message ?: t.javaClass.simpleName,
            )
        }

        val readers = listOf(
            drainThread(process.inputStream, TempRootStream.Stdout, onLine),
            drainThread(process.errorStream, TempRootStream.Stderr, onLine),
        )
        readers.forEach { it.isDaemon = true; it.start() }

        val finished = runCatching { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }
            .getOrDefault(false)
        if (!finished) {
            runCatching { process.destroy() }
            if (!runCatching { process.waitFor(graceMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)) {
                runCatching { process.destroyForcibly() }
            }
            readers.forEach { runCatching { it.join(500L) } }
            return TempRootRunResult(exitCode = TIMEOUT_EXIT_CODE, timedOut = true)
        }

        readers.forEach { runCatching { it.join(1_000L) } }
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        return TempRootRunResult(exitCode = exit)
    }

    private fun drainThread(
        stream: InputStream,
        kind: TempRootStream,
        onLine: (TempRootStream, String) -> Unit,
    ): Thread = Thread {
        runCatching {
            stream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    runCatching { onLine(kind, line) }
                }
            }
        }
    }

    private companion object {
        /** 超时时的约定退出码（与终端执行器一致，方便日志里一眼认出）。 */
        const val TIMEOUT_EXIT_CODE = 124
    }
}

/** 链路包清单的生产存储（SharedPreferences，键前缀）。 */
class TempRootPrefsPackStore(private val prefs: SharedPreferences) : TempRootPackStore {

    override fun read(key: String): String? = prefs.getString(key, null)

    override fun write(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    override fun keys(prefix: String): List<String> = prefs.all.keys.filter { it.startsWith(prefix) }
}

/** 链路包目录 / 文件的权限收紧（目录 700、可执行文件 755）。 */
object TempRootPackChmod {

    /** 目录 700（只有本应用能列 / 进）。 */
    fun restrictDir(dir: File) {
        runCatching { dir.setReadable(true, true); dir.setWritable(true, true); dir.setExecutable(true, true) }
        nativeChmod(TempRootPackFormat.DIR_MODE, dir)
    }

    /** 可执行文件 755（兜底：File.setExecutable 在某些 FUSE 语义下不生效）。 */
    fun executable(file: File) {
        runCatching {
            file.setReadable(true, false)
            file.setExecutable(true, false)
        }
        nativeChmod(TempRootPackFormat.EXEC_MODE, file)
    }

    /** 普通文件 600。 */
    fun regular(file: File) {
        runCatching { file.setReadable(true, true); file.setWritable(true, true) }
        nativeChmod(TempRootPackFormat.FILE_MODE, file)
    }

    private fun nativeChmod(mode: String, file: File) {
        runCatching {
            val p = ProcessBuilder("chmod", mode, file.absolutePath)
                .redirectErrorStream(true)
                .start()
            p.waitFor(2, TimeUnit.SECONDS)
        }
    }
}

/** 生产环境的执行器工厂。 */
object TempRootRunnerFactory {

    /** 建一个执行器：assets 走 AssetManager、执行走 ProcessBuilder、chmod 走 `chmod 755`。 */
    fun create(context: Context): TempRootRunner {
        val stageRoot = File(context.filesDir, TempRootAssets.ROOT_DIR)
        return TempRootRunner(
            assetSource = AssetManagerTempRootAssetSource(context.assets),
            host = SystemTempRootProcessHost(),
            stageRoot = stageRoot,
            factsProvider = { AndroidDeviceFacts.read() },
            uidProvider = { Process.myUid() },
            selinuxProvider = { AndroidDeviceFacts.selinuxContext() },
            suProbe = { AndroidDeviceFacts.suId() },
            afterChmod = { file -> TempRootPackChmod.executable(file) },
            packRoot = packRoot(context),
        )
    }

    /** 已导入链路包目录：`filesDir/temproot/packs`。 */
    fun packRoot(context: Context): File = File(File(context.filesDir, TempRootAssets.ROOT_DIR), "packs")
}
