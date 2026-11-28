package com.machrui.devicestool.ui.util

import android.os.Build
import android.view.RoundedCorner
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.math.min

/** 设备圆角读不到时的回落值：API < 31 没有 WindowInsets.getRoundedCorner。 */
private val FALLBACK_CORNER_RADIUS: Dp = 28.dp

/**
 * 动量预测性返回（momentum predictive back）——移植自 HyperChanger 的
 * btm.m.liquidglass.MomentumPredictiveBack。
 *
 * 与系统预测性返回的区别：系统只给「返回手势的进度」，页面要不要跟着动由我们自己决定。
 * 这里把进度接到缩放 / 位移 / 圆角上，做出「页面被手指推走」的跟手手感：
 *
 *  - [rememberMomentumPredictiveBack]：注册手势并持有状态（PredictiveBackHandler，
 *    activity-compose 1.13 自带，不新增依赖）；
 *  - [momentumBackTransform]：把状态变成缩放 0.88 + 位移 48dp/16dp + 设备圆角裁剪。
 *
 * 手势进行中由 [rememberMomentumPredictiveBack] 持续写入。
 *
 * @param progress 手势进度（0..1，已被 maxProgress 截断）
 * @param gestureProgress 跟手进度：被覆盖页的模糊等「跟手」效果应直接用它（不要加 tween，
 *   否则会滞后于手指）
 * @param swipeEdge 手势从左 / 右边缘起手（左右方向决定位移符号）
 */
@Stable
internal class MomentumBackState {
    var progress by mutableFloatStateOf(0f)
        private set
    var gestureProgress by mutableFloatStateOf(0f)
        private set
    var isSwiping by mutableStateOf(false)
        private set
    var swipeEdge by mutableIntStateOf(BackEventCompat.EDGE_LEFT)
        private set
    private var hasGestureEvent = false

    /**
     * 退场方向：手势从左侧起手为 +1（内容向右让开），其余情况 -1。
     *
     * 返回键 / 硬件返回可能以「空事件流」提交，这时不能沿用上一次手势的边缘，
     * 否则退场会朝着上一次的方向滑。
     */
    val exitDirection: Int
        get() = if (isSwiping && hasGestureEvent && swipeEdge == BackEventCompat.EDGE_LEFT) 1 else -1

    internal fun reset() {
        progress = 0f
        gestureProgress = 0f
        isSwiping = false
        hasGestureEvent = false
    }

    internal fun begin() {
        hasGestureEvent = false
        isSwiping = true
    }

    internal fun update(event: BackEventCompat, maxProgress: Float) {
        hasGestureEvent = true
        progress = min(event.progress, maxProgress)
        gestureProgress = progress
        swipeEdge = event.swipeEdge
    }

    internal fun commit() {
        progress = 1f
    }
}

/**
 * 注册动量预测性返回手势，并返回可驱动 [momentumBackTransform] 的状态。
 *
 * @param enabled 是否接管返回：false 时手势交还给上层（通常配一个普通 BackHandler）
 * @param onBack 手势提交（松手越过阈值）后执行；被取消（回滑）不会执行
 * @param maxProgress 进度上限：设置里的百分比 → 手势最多能把页面推到多远
 * @param resetDelayMillis 关闭后延迟复位，避免动画中途被硬切
 */
@Composable
internal fun rememberMomentumPredictiveBack(
    enabled: Boolean,
    onBack: () -> Unit,
    maxProgress: Float = 0.9f,
    resetDelayMillis: Long = 280L,
): MomentumBackState {
    val state = remember { MomentumBackState() }
    MomentumPredictiveBackEffect(
        state = state,
        enabled = enabled,
        maxProgress = maxProgress,
        onBack = onBack,
        resetDelayMillis = resetDelayMillis,
    )
    return state
}

/**
 * 只注册手势、不创建状态：用于「状态要更早创建、但 handler 必须在子级之后注册」的场景。
 *
 * 返回分发（OnBackPressedDispatcher）按「后注册者优先」，所以覆盖页内部自带的
 * BackHandler 会抢在外层的预测手势之前。把本函数放在内容之后调用，
 * 本层才能拿到手势进度。
 */
@Composable
internal fun MomentumPredictiveBackEffect(
    state: MomentumBackState,
    enabled: Boolean,
    maxProgress: Float = 0.9f,
    onBack: () -> Unit,
    resetDelayMillis: Long = 280L,
) {
    val latestOnBack by rememberUpdatedState(onBack)

    PredictiveBackHandler(enabled = enabled) { events ->
        state.begin()
        var committed = false
        try {
            events.collect { event -> state.update(event, maxProgress.coerceIn(0.1f, 1f)) }
            committed = true
            state.commit()
            latestOnBack()
        } catch (_: CancellationException) {
            state.reset()
        } finally {
            if (!committed) state.reset()
        }
    }
    LaunchedEffect(enabled) {
        if (!enabled) {
            delay(resetDelayMillis)
            state.reset()
        }
    }
}

/**
 * 读取设备屏幕圆角，用于返回手势的 clip(RoundedCornerShape(...))。
 *
 * WindowInsets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT) 是 API 31 才有的接口，
 * 低版本（minSdk 24）直接回落 [FALLBACK_CORNER_RADIUS]，不会触发 NoSuchMethodError。
 */
@Composable
private fun rememberDeviceCornerRadius(): Dp {
    val view = LocalView.current
    val density = LocalDensity.current
    var radius by remember { mutableStateOf(FALLBACK_CORNER_RADIUS) }
    LaunchedEffect(view) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@LaunchedEffect
        // 首帧 rootWindowInsets 可能尚未下发，稍等一帧再取；Robolectric 等环境里
        // 取不到也不算错误，保持回落值即可。
        val pixels = runCatching {
            var insets = view.rootWindowInsets
            if (insets == null) {
                delay(100)
                insets = view.rootWindowInsets
            }
            insets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0
        }.getOrDefault(0)
        if (pixels > 0) radius = with(density) { pixels.toDp() }
    }
    return radius
}

/**
 * 返回手势的跟手变换：缩放 0.88 + 水平位移 48dp + 垂直位移 16dp + 设备圆角。
 *
 * 数值与 HyperChanger 一致：scale = 1 - progress * 0.12、translationX = direction * progress * 48dp、
 * translationY = progress * 16dp、corner = deviceCorner * progress。
 */
@Composable
internal fun Modifier.momentumBackTransform(state: MomentumBackState): Modifier {
    val density = LocalDensity.current
    val deviceCorner = rememberDeviceCornerRadius()
    val progress = if (state.isSwiping) state.progress.coerceIn(0f, 1f) else 0f
    val direction = if (state.swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
    val scale = 1f - progress * 0.12f

    val transformed = this.graphicsLayer {
        scaleX = scale
        scaleY = scale
        translationX = direction * progress * with(density) { 48.dp.toPx() }
        translationY = progress * with(density) { 16.dp.toPx() }
    }
    // 静止时（progress == 0）不挂 clip：这里承载的是整页玻璃界面（backdrop / RenderEffect），
    // 常驻裁剪层会多一次离屏合成；圆角为 0 时与不裁剪视觉上完全等价。
    return if (progress > 0f) {
        transformed.clip(RoundedCornerShape(deviceCorner * progress))
    } else {
        transformed
    }
}
