package com.machrui.devicestool.hwprobe

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * 一个执行域：把一行只读命令交给它，返回原始结果。
 *
 * 生产实现见 [HwProbeDomains]（su / Shizuku / 无线调试）；单测用假的实现按命令返回预设输出，
 * 于是整条探测链路都能在纯 JVM 里验证。
 */
interface HwProbeShell {

    val domain: HwProbeDomain

    /** 起进程之前先判一次通道是否可用：null = 可用；否则是「不可用」的原文（进探测明细）。 */
    fun preflight(): String? = null

    fun exec(command: String, timeoutMs: Long): HwShellResult
}

/**
 * 基于 [Process] 的执行域（su 与 Shizuku 都走这里：两者的区别只是「谁来 spawn」）。
 *
 * stdout / stderr 各起一个线程读——不读完管道会卡死子进程；每路最多留 [MAX_OUTPUT_CHARS]
 * 字符（dmesg 可能很大），超出后继续把管道读完但不再留内容，并标记 [HwShellResult.truncated]。
 */
class ProcessHwProbeShell(
    override val domain: HwProbeDomain,
    private val processFactory: (String) -> Process,
    private val preflightCheck: () -> String? = { null },
) : HwProbeShell {

    override fun preflight(): String? = preflightCheck()

    override fun exec(command: String, timeoutMs: Long): HwShellResult {
        val process = try {
            processFactory(command)
        } catch (t: Throwable) {
            return HwShellResult(launchError = describe(t))
        }
        return collect(process, timeoutMs)
    }

    companion object {

        /** 每路输出最多留多少字符。 */
        const val MAX_OUTPUT_CHARS: Int = 256 * 1024

        /** 跑完一个进程并收集结果；到点先 destroy，再 destroyForcibly。 */
        fun collect(process: Process, timeoutMs: Long): HwShellResult {
            val out = StreamPump(process.inputStream)
            val err = StreamPump(process.errorStream)
            out.start()
            err.start()
            // 不给 stdin：su 没授权时不会停在等口令上
            runCatching { process.outputStream.close() }
            val finished = try {
                process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
            if (!finished) {
                runCatching { process.destroy() }
                if (!runCatching { process.waitFor(500, TimeUnit.MILLISECONDS) }.getOrDefault(false)) {
                    runCatching { process.destroyForcibly() }
                }
                runCatching { process.waitFor(1, TimeUnit.SECONDS) }
            }
            out.join(1_000L)
            err.join(1_000L)
            return HwShellResult(
                exitCode = if (finished) runCatching { process.exitValue() }.getOrNull() else null,
                stdout = out.text(),
                stderr = err.text(),
                timedOut = !finished,
                truncated = out.truncated || err.truncated,
            )
        }

        private fun describe(t: Throwable): String =
            t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
    }
}

/** 应用内 root 域：`su -c <一整条命令>`（整条命令是一个 argv 元素，不会被再拆一次）。 */
fun suHwProbeShell(suBinary: String = "su"): HwProbeShell = ProcessHwProbeShell(HwProbeDomain.Su, processFactory = { command ->
    ProcessBuilder(suBinary, "-c", command).start()
})

/** 把一路输出读进字符串的线程（读满后继续排空管道，不再留内容）。 */
private class StreamPump(private val stream: InputStream) : Thread() {

    private val buffer = StringBuilder()

    @Volatile
    var truncated: Boolean = false
        private set

    init {
        isDaemon = true
        name = "hwprobe-pump"
    }

    override fun run() {
        try {
            stream.bufferedReader(Charsets.UTF_8).use { reader ->
                val chunk = CharArray(8 * 1024)
                while (true) {
                    val read = reader.read(chunk)
                    if (read < 0) break
                    val room = ProcessHwProbeShell.MAX_OUTPUT_CHARS - buffer.length
                    if (room > 0) {
                        val keep = minOf(read, room)
                        buffer.append(chunk, 0, keep)
                        if (keep < read) truncated = true
                    } else {
                        truncated = true
                    }
                }
            }
        } catch (ignored: IOException) {
            // 进程被强杀时管道会断：已经读到的内容照常返回
        }
    }

    fun text(): String = buffer.toString()
}
