package com.machrui.devicestool.temproot

import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/**
 * Shizuku 状态（**纯数据，不依赖 Android**，所以判定矩阵可以在 JVM 单测里穷举）。
 *
 * 四态是需求给定的，顺序也就是判定的先后：
 *
 * ```
 * 装了 manager ? ──否──> NotInstalled
 *      │是
 * binder 活着 ? ──否──> NotRunning        （Shizuku 服务没起来：需要用户用 ADB 启动一次）
 *      │是
 * 已授权 ?      ──否──> PermissionDenied   （服务在跑，但本应用还没拿到 shell 身份）
 *      │是
 *      └──────────────> Authorized
 * ```
 *
 * 注意 `NotInstalled` 必须排在 `NotRunning` 前面：没装 manager 时 binder 必然也拿不到，
 * 只按 binder 判断会把「没装」误报成「没运行」，页面上就会给出错误的操作建议
 * （让用户去 ADB 启动一个根本不存在的 Shizuku）。
 */
sealed interface ShizukuStatus {

    /** 设备上没有装 Shizuku（manager APK 不存在）。 */
    data object NotInstalled : ShizukuStatus

    /** 装了，但 Shizuku 服务没在跑（binder 拿不到）。 */
    data object NotRunning : ShizukuStatus

    /** 服务在跑，但本应用还没被授权。 */
    data object PermissionDenied : ShizukuStatus

    /** 服务在跑且已授权：可以用 shell（uid 2000）身份执行。 */
    data object Authorized : ShizukuStatus

    /** 是否可用（只有 [Authorized] 为 true）。 */
    val isAuthorized: Boolean get() = this is Authorized

    /** 日志 / 失败详情用的固定短说明（页面文案走 string 资源，这里只给日志）。 */
    val logText: String
        get() = when (this) {
            NotInstalled -> "未安装 Shizuku"
            NotRunning -> "Shizuku 未运行"
            PermissionDenied -> "未授权 Shizuku"
            Authorized -> "已授权"
        }
}

/** Shizuku 调用失败的统一异常：binder 断、权限异常、AIDL 反射链路异常都包成它。 */
class ShizukuError(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 「以 shell 身份起一个进程」的最小抽象。
 *
 * 抽出接口只为一件事：单测可以注入假实现，于是 [ShizukuShellHost] 的
 * 「发布 → 改写 argv → 读流 → 超时强杀」整条链路能在纯 JVM 里验证，不需要真机。
 */
interface ShizukuRuntime {

    /**
     * 起一个 shell 身份的进程。
     *
     * @param argv 命令行（argv[0] 为**设备上的绝对路径**）
     * @param env 环境变量（会原样传给子进程）
     * @param workDir 子进程工作目录（设备上的绝对路径）
     * @throws ShizukuError 起不来（binder 断 / 未授权 / AIDL 异常）
     */
    fun newShellProcess(argv: List<String>, env: Map<String, String>, workDir: String): Process
}

/**
 * Shizuku 的薄封装（**这一层只和系统 / 第三方库打交道，不含业务判断**）。
 *
 * ## 为什么不是 `Shizuku.newProcess(...)`
 *
 * 需求里写的是 `Shizuku.newProcess(argv, env, dir)`，但用 `javap` 直接核对
 * `dev.rikka.shizuku:api:13.1.5` 的真实签名后确认：**13.1.5 的 `rikka.shizuku.Shizuku`
 * 里没有 public 的 `newProcess`**（它是 `private static`，见下）。所以这里不反射私有的
 * 那个方法（R8 会把私有成员改名，release 包上必然失效），而是调用**它内部调用的同一个
 * 服务方法**：
 *
 * ```
 * // 13.1.5 里 Shizuku.newProcess 的字节码（javap -c）等价于：
 * private static ShizukuRemoteProcess newProcess(String[] cmd, String[] env, String dir) {
 *     return new ShizukuRemoteProcess(requireService().newProcess(cmd, env, dir));
 * }
 * // 而 requireService() 就是 onBinderReceived() 里赋的：
 * //   service = IShizukuService.Stub.asInterface(binder);
 * //   binder  = Shizuku.getBinder();
 * ```
 *
 * 也就是说 `IShizukuService.Stub.asInterface(Shizuku.getBinder()).newProcess(...)`
 * 与库自己的私有实现**逐字节等价**，但走的是公开 AIDL 接口，R8 不会改它的名字。
 * 唯一拿不到的是库私有的 `ShizukuRemoteProcess` 包装类（构造器是包私有），
 * 所以这里用 [ShizukuProcess] 自己包一层 [IRemoteProcess] —— 映射关系与
 * `ShizukuRemoteProcess` 完全一致（见该类的 KDoc）。
 */
object ShizukuBridge : ShizukuRuntime {

    /** Shizuku manager 的包名（官方文档里的 `moe.shizuku.privileged.api`）。 */
    const val MANAGER_PACKAGE: String = "moe.shizuku.privileged.api"

    /** `requestPermission` 的请求码（回调里按它认领，随便取但要稳定）。 */
    const val REQUEST_CODE: Int = 0x5348 // "SH"

    /**
     * 状态的**纯函数**版本：三个事实 → 四态。
     *
     * 单测直接穷举 2×2×2 = 8 组输入（其中 4 组落进 NotInstalled，
     * 与「没装就一定不是其它三态」这条规则一致）。
     */
    fun status(
        installed: Boolean,
        binderAvailable: Boolean,
        permissionGranted: Boolean,
    ): ShizukuStatus = when {
        !installed -> ShizukuStatus.NotInstalled
        !binderAvailable -> ShizukuStatus.NotRunning
        !permissionGranted -> ShizukuStatus.PermissionDenied
        else -> ShizukuStatus.Authorized
    }

    /**
     * 需求的签名形态：`status(context, binderAvailable, permissionGranted)`。
     *
     * 「有没有装」这一件事必须问 PackageManager，所以它只能是 [Context] 的薄包装；
     * 真正的判定逻辑在纯函数 [status] 里（单测打的是那个）。
     */
    fun status(
        context: Context?,
        binderAvailable: Boolean,
        permissionGranted: Boolean,
    ): ShizukuStatus = status(
        installed = context != null && isInstalled(context),
        binderAvailable = binderAvailable,
        permissionGranted = permissionGranted,
    )

    /** 设备上是否装了 Shizuku manager（查不到包即视为没装）。 */
    fun isInstalled(context: Context): Boolean = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(MANAGER_PACKAGE, 0)
        true
    } catch (t: Throwable) {
        false
    }

    /** `Shizuku.pingBinder()`；任何异常都吞掉并返回 false（服务没起来是常态，不是错误）。 */
    fun isBinderAvailable(): Boolean = try {
        Shizuku.pingBinder()
    } catch (t: Throwable) {
        false
    }

    /**
     * `Shizuku.checkSelfPermission() == PERMISSION_GRANTED`。
     *
     * 13.1.5 的字节码里它返回 `0`（= `PackageManager.PERMISSION_GRANTED`）或 `-1`，
     * 所以这里直接和常量比。
     */
    fun hasPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (t: Throwable) {
        false
    }

    /**
     * 发起授权请求。
     *
     * 必须在 Activity 环境里调用（Shizuku 会弹它自己的授权对话框）；
     * 失败（binder 已断）时静默返回 false，由调用方刷新状态。
     */
    fun requestPermission(requestCode: Int = REQUEST_CODE): Boolean = try {
        Shizuku.requestPermission(requestCode)
        true
    } catch (t: Throwable) {
        false
    }

    /** 授权被永久拒绝后，是否该先解释理由再请求（与 Android 运行时权限的语义一致）。 */
    fun shouldShowRequestRationale(): Boolean = try {
        Shizuku.shouldShowRequestPermissionRationale()
    } catch (t: Throwable) {
        false
    }

    /** 授权结果回调（由 Activity 的 listener 转发）。 */
    fun addPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener): Boolean = try {
        Shizuku.addRequestPermissionResultListener(listener)
        true
    } catch (t: Throwable) {
        false
    }

    /** 移除授权结果回调。 */
    fun removePermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener): Boolean = try {
        Shizuku.removeRequestPermissionResultListener(listener)
        true
    } catch (t: Throwable) {
        false
    }

    /** binder 到达通知（Shizuku 在后台起来时用它刷新页面状态）。 */
    fun addBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener): Boolean = try {
        Shizuku.addBinderReceivedListener(listener)
        true
    } catch (t: Throwable) {
        false
    }

    /** 移除 binder 到达通知。 */
    fun removeBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener): Boolean = try {
        Shizuku.removeBinderReceivedListener(listener)
        true
    } catch (t: Throwable) {
        false
    }

    /**
     * 注册「授权结果」回调，返回**取消注册**的闭包。
     *
     * 页面在 `DisposableEffect` 里这样用：
     * `val off = ShizukuBridge.observePermission { _, _ -> refresh() }`。
     * 好处是 UI 层不用直接引用 `rikka.shizuku.Shizuku.*Listener` 这些类型。
     */
    fun observePermission(onResult: (requestCode: Int, grantResult: Int) -> Unit): () -> Unit {
        val listener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            onResult(requestCode, grantResult)
        }
        addPermissionResultListener(listener)
        return { removePermissionResultListener(listener) }
    }

    /** 注册「binder 到达」回调（Shizuku 在后台起来时刷新页面状态），返回取消注册的闭包。 */
    fun observeBinder(onReceived: () -> Unit): () -> Unit {
        val listener = Shizuku.OnBinderReceivedListener { onReceived() }
        addBinderReceivedListener(listener)
        return { removeBinderReceivedListener(listener) }
    }

    /**
     * 当前的 `IShizukuService`（与库内部 `service` 字段同一个来源）；拿不到返回 null。
     *
     * 先 `pingBinder()` 再 `asInterface`：binder 已经死了的时候直接 asInterface
     * 也能拿到一个 Proxy，但它只会在第一次 transact 时抛异常 —— 提前判掉更清楚。
     */
    fun serviceOrNull(): IShizukuService? = try {
        val binder = Shizuku.getBinder()
        if (binder == null || !binder.pingBinder()) {
            null
        } else {
            IShizukuService.Stub.asInterface(binder)
        }
    } catch (t: Throwable) {
        null
    }

    /**
     * 以 shell（uid 2000）身份起进程。
     *
     * 与 `Shizuku.newProcess(cmd, env, dir)` 等价（依据见本对象 KDoc）。所有异常
     * （binder 断、权限拒绝、AIDL 反射失败、RemoteException）统一包成 [ShizukuError]，
     * 上层只需要处理一种失败类型。
     */
    override fun newShellProcess(
        argv: List<String>,
        env: Map<String, String>,
        workDir: String,
    ): Process {
        if (argv.isEmpty()) throw ShizukuError("argv 为空，无法启动进程")
        val service = serviceOrNull()
            ?: throw ShizukuError("Shizuku 服务未连接（binder 为空或已断开）")
        val remote = try {
            service.newProcess(
                argv.toTypedArray(),
                envToArray(env),
                workDir,
            )
        } catch (t: Throwable) {
            throw ShizukuError("Shizuku.newProcess 失败：" + describe(t), t)
        } ?: throw ShizukuError("Shizuku.newProcess 返回空进程")
        return ShizukuProcess(remote)
    }

    /** `Map` → `String[]`（`KEY=VALUE`，AIDL 的 env 形态）。 */
    fun envToArray(env: Map<String, String>): Array<String> =
        env.entries.map { it.key + "=" + it.value }.toTypedArray()

    /** 异常 → 一行可读文本（不含设备标识，日志可以直接打）。 */
    fun describe(t: Throwable): String = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
}

/**
 * 把 Shizuku 的 [IRemoteProcess] 包成标准的 `java.lang.Process`。
 *
 * 映射关系照抄库自己的 `ShizukuRemoteProcess`（jadx/javap 可核对）：
 *
 * | `Process` | `IRemoteProcess` |
 * |---|---|
 * | `getOutputStream()`（写子进程 stdin） | `AutoCloseOutputStream(getOutputStream())` |
 * | `getInputStream()`（读子进程 stdout） | `AutoCloseInputStream(getInputStream())` |
 * | `getErrorStream()` | `AutoCloseInputStream(getErrorStream())` |
 * | `waitFor()` / `exitValue()` / `destroy()` | 同名方法 |
 *
 * `waitFor(timeout, unit)` 用 `alive()` 轮询实现，而不是调 `exitValue()` 试探：
 * 服务端 `exitValue()` 在进程还活着时抛 `IllegalThreadStateException`，而 Binder 线程里
 * 抛未捕获的运行时异常可能把服务端 stub 打挂 —— 轮询只读一个布尔值，安全得多。
 */
private class ShizukuProcess(private val remote: IRemoteProcess) : Process() {

    private var stdinWriter: OutputStream? = null
    private var stdoutReader: InputStream? = null
    private var stderrReader: InputStream? = null

    @Synchronized
    override fun getOutputStream(): OutputStream {
        val cached = stdinWriter
        if (cached != null) return cached
        val stream = ParcelFileDescriptor.AutoCloseOutputStream(remote.outputStream)
        stdinWriter = stream
        return stream
    }

    @Synchronized
    override fun getInputStream(): InputStream {
        val cached = stdoutReader
        if (cached != null) return cached
        val stream = ParcelFileDescriptor.AutoCloseInputStream(remote.inputStream)
        stdoutReader = stream
        return stream
    }

    @Synchronized
    override fun getErrorStream(): InputStream {
        val cached = stderrReader
        if (cached != null) return cached
        val stream = ParcelFileDescriptor.AutoCloseInputStream(remote.errorStream)
        stderrReader = stream
        return stream
    }

    override fun waitFor(): Int = try {
        remote.waitFor()
    } catch (t: Throwable) {
        throw RuntimeException(ShizukuBridge.describe(t), t)
    }

    override fun exitValue(): Int = try {
        remote.exitValue()
    } catch (t: Throwable) {
        throw IllegalThreadStateException("进程仍在运行或已失联：" + ShizukuBridge.describe(t))
    }

    override fun destroy() {
        try {
            remote.destroy()
        } catch (t: Throwable) {
            // 进程可能已经退出 / 服务端已回收：销毁失败没有补救动作，忽略
        }
    }

    override fun isAlive(): Boolean = try {
        remote.alive()
    } catch (t: Throwable) {
        false
    }

    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
        val deadline = System.nanoTime() + unit.toNanos(timeout)
        while (true) {
            if (!isAlive()) return true
            if (System.nanoTime() >= deadline) return false
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return !isAlive()
            }
        }
    }

    private companion object {
        /** 轮询间隔：链路跑几十秒，50ms 的粒度足够，也不会把 binder 打满。 */
        const val POLL_INTERVAL_MS = 50L
    }
}
