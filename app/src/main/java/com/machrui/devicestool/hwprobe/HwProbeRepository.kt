package com.machrui.devicestool.hwprobe

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** 页面状态：报告 + 是否正在探测 + 探测本身抛异常时的原文。 */
data class HwProbeUiState(
    val report: HwProbeReport? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

/**
 * 进程级探测仓库：主页摘要与「RAM/ROM 厂商」页共用同一份报告。
 *
 * 探测全程在 IO 线程跑（几十条 root / shell 命令），页面只读 [state]。
 */
object HwProbeRepository {

    private val _state = MutableStateFlow(HwProbeUiState())
    val state: StateFlow<HwProbeUiState> = _state.asStateFlow()

    private val running = AtomicBoolean(false)

    /**
     * 跑一次探测。
     *
     * @param force false = 已经有报告时不重跑（主页摘要用）；true = 总是重跑（「刷新」用）
     */
    suspend fun refresh(context: Context, force: Boolean = true) {
        if (!force && _state.value.report != null) return
        if (!running.compareAndSet(false, true)) return
        _state.update { it.copy(loading = true, error = null) }
        try {
            val report = withContext(Dispatchers.IO) {
                HwProbeRunner.run(HwProbeDomains.production(context))
            }
            _state.value = HwProbeUiState(report = report, loading = false)
        } catch (cancel: CancellationException) {
            _state.update { it.copy(loading = false) }
            throw cancel
        } catch (t: Throwable) {
            _state.update { it.copy(loading = false, error = t.message ?: t.javaClass.simpleName) }
        } finally {
            running.set(false)
        }
    }
}
