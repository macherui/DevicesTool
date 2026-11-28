package com.machrui.devicestool.ui.util

import android.os.Build
import android.view.RoundedCorner
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 一镜到底的无缝转场（移植自 HyperChanger 1.2.2 `app/src/main/java/btm/m/os4/systemuihook/
 * SharedViewTransitions.kt` + `SeamlessCard.kt`，github.com/ColdP/HyperChanger，AGPL-3.0-or-later；
 * 这里去掉了 HyperChanger 自己的
 * squircle / 截图授权判断，改成适配本项目的「快捷操作行 → 功能页」）。
 *
 * 做法和原版一致，全程没有截图、没有第二个 Window：
 *
 *  1. 被点的那一行每帧把自己的绘制内容录进一个 [GraphicsLayer]（[rememberSeamlessRow]）；
 *  2. 点击时把这一行的窗口坐标（[Rect]）交给 [SeamlessNavigationState.pendingSource]；
 *  3. 新页面由 [SeamlessPageFrame] 画出来：从这一行的矩形**连续长成整屏**——
 *     裁剪路径的四角半径从卡片圆角插值到屏幕圆角，内容按 `rect.width / 屏宽` 缩放、
 *     位移到该矩形左上角，同时把首帧的模糊收掉；行自身的快照在起点原位淡出，
 *     所以看起来是「这一行展开成了这一页」，而不是翻页。
 *  4. 关闭时 [SeamlessEntry.close] 反向跑同一个 spring（临界阻尼），页面缩回那一行。
 */
private const val SEAMLESS_STIFFNESS = 170f

// Progress maps to a screen-sized rect. The default 0.01 threshold can snap tens of pixels.
private const val SEAMLESS_VISIBILITY_THRESHOLD = .0001f

// 与源行快照交叉淡化的进度窗口：只在首尾这 18% 里对换，中间全程不透明。
private const val SEAMLESS_CROSSFADE = .18f

private val seamlessSpring = spring<Float>(
    dampingRatio = 1f,
    stiffness = SEAMLESS_STIFFNESS,
    visibilityThreshold = SEAMLESS_VISIBILITY_THRESHOLD,
)

// 关闭专用的收尾阈值：只改「什么时候算结束」，不改运动曲线。
//
// 打开沿用 1e-4：它决定「长到整页」的最后一帧，越晚结束越不会在落定那一帧抖。
// 关闭不能沿用：临界阻尼在 stiffness = 170 下从 1 落到 1e-4 要 **约 0.95 s**，
// 而画面在 ~0.35 s 时就已经缩回源行——进度 1% 时页面矩形与那一行只差屏幕尺寸的 1%，
// 内容层不透明度已经降到 2% 以下（见 SeamlessPageFrame 的交叉淡化窗口），谁也看不见。
// 那 0.6 s 的「看不见的尾巴」里覆盖层仍然留在组合里（兜底层、页面内容的 pointerInput 都在），
// 用户看到的却是「已经回到主页、点什么都没反应」——这就是关闭后约 1 秒不可交互的时长来源。
// 1e-2 让记录在视觉结束的同一段时刻落定，尾巴从 0.6 s 收到 ~0.1 s 以内。
private const val SEAMLESS_CLOSE_THRESHOLD = .01f

private val seamlessCloseSpring = spring<Float>(
    dampingRatio = 1f,
    stiffness = SEAMLESS_STIFFNESS,
    visibilityThreshold = SEAMLESS_CLOSE_THRESHOLD,
)

/** 一行「可以长成整页」的源：它在窗口里的矩形 + 每帧录好的绘制层 + 卡片圆角。 */
class SeamlessSource(
    val bounds: () -> Rect?,
    val layer: GraphicsLayer,
    val cornerRadius: Float,
)

/**
 * 记住最后一次有效的源行矩形。
 *
 * 源行来自下层主页，坐标在重组 / 切 tab 时可能短暂脱离（[LayoutCoordinates.isAttached] 为 false）；
 * 这时不能把画面甩回初始矩形，否则会看到一帧跳变。
 */
private class SourceBoundsTracker(initial: Rect) {
    private var last: Rect = initial

    fun track(live: Rect?): Rect {
        if (live != null && live.width > 0f && live.height > 0f) last = live
        return last
    }
}

private data class SeamlessCorners(
    val topLeft: Float,
    val topRight: Float,
    val bottomRight: Float,
    val bottomLeft: Float,
) {
    constructor(radius: Float) : this(radius, radius, radius, radius)
}

/** Insets are already adjusted for the current window; do not reuse one top corner for all four. */
@Composable
private fun rememberScreenCorners(): SeamlessCorners {
    val view = LocalView.current
    val fallback = with(LocalDensity.current) { 28.dp.toPx() }
    fun read(): SeamlessCorners {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return SeamlessCorners(fallback)
        val insets = view.rootWindowInsets ?: return SeamlessCorners(fallback)
        fun radius(position: Int) = insets.getRoundedCorner(position)?.radius?.toFloat() ?: 0f
        return SeamlessCorners(
            radius(RoundedCorner.POSITION_TOP_LEFT),
            radius(RoundedCorner.POSITION_TOP_RIGHT),
            radius(RoundedCorner.POSITION_BOTTOM_RIGHT),
            radius(RoundedCorner.POSITION_BOTTOM_LEFT),
        )
    }
    var corners by remember(view, fallback) { mutableStateOf(read()) }
    DisposableEffect(view, fallback) {
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener { corners = read() }
        val observer = view.viewTreeObserver
        observer.addOnGlobalLayoutListener(listener)
        corners = read()
        onDispose { if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener) }
    }
    return corners
}

/**
 * 设备圆角半径（像素）：API 31+ 从 [RoundedCorner] 读，低版本回落 28dp。
 *
 * 功能页盖住主页时，下层的内容要收成「设备圆角」的圆角矩形：只做缩放 / 模糊、不裁圆角，
 * 屏幕上就会露出一圈直角边界（看起来是个长方形）。HyperChanger 1.2.2 同样用 RoundedCorner
 * 做这件事，见其 MainActivity 的 ordinaryBaseCoveredBlur 一带。
 */
@Composable
fun rememberDeviceCornerPx(): Float {
    val corners = rememberScreenCorners()
    return maxOf(
        maxOf(corners.topLeft, corners.topRight),
        maxOf(corners.bottomRight, corners.bottomLeft),
    )
}

private fun mix(start: Float, end: Float, progress: Float) = start + (end - start) * progress

private fun mix(start: Rect, end: Rect, progress: Float) = Rect(
    mix(start.left, end.left, progress),
    mix(start.top, end.top, progress),
    mix(start.right, end.right, progress),
    mix(start.bottom, end.bottom, progress),
)

private fun seamlessSmoothStep(start: Float, end: Float, value: Float): Float {
    val t = ((value - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** 四角半径可分别插值的圆角矩形：起点是卡片圆角，终点是屏幕圆角。 */
private fun Path.seamlessMask(rect: Rect, corners: SeamlessCorners) {
    reset()
    val limit = min(rect.width, rect.height).coerceAtLeast(0f) / 2f
    val control = .5522848f
    val tl = corners.topLeft.coerceIn(0f, limit)
    val tr = corners.topRight.coerceIn(0f, limit)
    val br = corners.bottomRight.coerceIn(0f, limit)
    val bl = corners.bottomLeft.coerceIn(0f, limit)
    val l = rect.left
    val t = rect.top
    val r = rect.right
    val b = rect.bottom
    moveTo(l + tl, t)
    lineTo(r - tr, t)
    cubicTo(r - tr * (1f - control), t, r, t + tr * (1f - control), r, t + tr)
    lineTo(r, b - br)
    cubicTo(r, b - br * (1f - control), r - br * (1f - control), b, r - br, b)
    lineTo(l + bl, b)
    cubicTo(l + bl * (1f - control), b, l, b - bl * (1f - control), l, b - bl)
    lineTo(l, t + tl)
    cubicTo(l, t + tl * (1f - control), l + tl * (1f - control), t, l + tl, t)
    close()
}

/** 一次「行 → 页」的完整状态：进度 0 是那一行，1 是整页。 */
class SeamlessEntry(val source: SeamlessSource, val initialBounds: Rect) {
    val progress = Animatable(0f, visibilityThreshold = SEAMLESS_VISIBILITY_THRESHOLD)

    /** 返回手势正在驱动进度：几何跟手，视觉按「整页」处理，松手时不会先亮一下再暗下去。 */
    var gesturing by mutableStateOf(false)
    var closing by mutableStateOf(false)
    var returnBounds by mutableStateOf<Rect?>(null)

    /** 手势松手时的速度，作为反向 spring 的初速，保证松手后不顿一下。 */
    var releaseVelocity = 0f

    /** 手势松手时的进度（仅记录用：透明度不再按它归一化，见 [SeamlessPageFrame]）。 */
    var returnEffectOrigin by mutableStateOf<Float?>(null)

    /**
     * 反向跑一次 spring 缩回原位；调用方在它结束后再真正关页。
     *
     * 退场时页面**全程不透明**，一路缩到源行矩形上，只有最后 18% 才与源行快照交叉淡化：
     * 中途不会出现「页面先变透明、底下的主页透出来」的那一下。
     * 几何每帧现取源行矩形（[source] 的实时坐标），所以收尾帧与源行严丝合缝，
     * 覆盖层摘掉时画面不变。
     *
     * @param initialVelocity 手势松手时的速度（负值表示继续往回缩）
     * @param effectOrigin 手势松手时的进度（仅记录）
     */
    suspend fun close(initialVelocity: Float = 0f, effectOrigin: Float? = null) {
        // 仅作坐标脱离时的兜底；正常路径由 SeamlessPageFrame 每帧现取源行矩形。
        if (returnBounds == null) returnBounds = source.bounds()
        returnEffectOrigin = effectOrigin?.coerceAtLeast(.001f)
        closing = true
        progress.stop()
        // A critically damped spring can still cross its target with excessive initial velocity.
        val closingVelocity =
            initialVelocity.coerceIn(-sqrt(SEAMLESS_STIFFNESS) * progress.value.coerceAtLeast(0f), 0f)
        progress.animateTo(0f, seamlessCloseSpring, initialVelocity = closingVelocity)
        // spring 在 1e-2 就停了，这里补一个 snap：收尾帧的进度精确为 0（画的就是源行快照），
        // 覆盖层被摘掉的那一帧与下层主页严丝合缝，不会留一帧 1% 的错位。
        progress.snapTo(0f)
    }
}

/** 每个页面下标的转场状态；页面从哪一行长出来就记在这里。 */
class SeamlessNavigationState {
    private val entries = mutableStateMapOf<Int, SeamlessEntry>()
    var pendingSource: SeamlessSource? = null

    // 最后一次被清掉的记录（连同它的页面下标）。
    //
    // AnimatedVisibility 在 visible=false 之后还会**多组合一帧**才真正把内容摘掉；那一帧里
    // entries 已经清空，SeamlessPageFrame 若退回「不裁剪地画内容」，画面上就是一整页盖满全屏
    // ——这正是「一镜到底关闭到最后还是闪一下」。留住最后一次记录，让那一帧继续按进度 0 裁剪
    // （进度 0 时画的是源行快照，与主页那一行重合，看不出来），摘层就彻底无感了。
    private var retiredPage = -1
    private var retired: SeamlessEntry? = null

    fun entry(page: Int): SeamlessEntry? = entries[page]

    /** 覆盖层还在画、但记录已经清掉的那一帧用的兜底记录；不是同一页则为 null。 */
    fun lastDrawn(page: Int): SeamlessEntry? = if (retiredPage == page) retired else null

    /**
     * 打开某页时调用：有刚点过的源就从那一行长出来，没有就清掉旧记录（走普通转场）。
     * @return 是否真的以无缝动画打开。
     */
    fun open(page: Int): Boolean {
        val source = pendingSource
        val bounds = source?.bounds()
        retiredPage = -1
        retired = null
        return if (source != null && bounds != null && bounds.width > 0f && bounds.height > 0f) {
            entries[page] = SeamlessEntry(source, bounds)
            true
        } else {
            entries.remove(page)
            false
        }
    }

    fun clear(page: Int) {
        retiredPage = page
        retired = entries[page]
        entries.remove(page)
    }
}

@Composable
fun rememberSeamlessNavigation(): SeamlessNavigationState = remember { SeamlessNavigationState() }

val LocalSeamlessNavigation = compositionLocalOf<SeamlessNavigationState?> { null }

/** 一行转场源：把 [modifier] 加到那一行上，点击时用 [onClick]（会先登记源）。 */
class SeamlessRow(val modifier: Modifier, val onClick: () -> Unit)

/**
 * 让 [onClick] 变成「一镜到底」的起点。
 *
 * @param page 目标页面下标（与 MainScreen 的页面号一致）
 * @param navigation 由 MainScreen 持有的转场状态（为空表示不做无缝转场）
 * @param cornerRadius 卡片圆角，跟那一行所在的卡片一致
 * @param cardColor 录制快照时的兜底底色（卡片色），避免展开初期露出透明
 * @param onClick 原来的点击行为
 */
@Composable
fun rememberSeamlessRow(
    page: Int,
    cornerRadius: Dp,
    cardColor: Color,
    navigation: SeamlessNavigationState?,
    enabled: Boolean = true,
    onClick: () -> Unit,
): SeamlessRow {
    if (navigation == null || !enabled) return SeamlessRow(Modifier, onClick)

    val layer = rememberGraphicsLayer()
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val radiusPx = with(LocalDensity.current) { cornerRadius.toPx() }
    val source = remember(layer, radiusPx) {
        SeamlessSource(
            bounds = {
                coordinates?.takeIf { it.isAttached }
                    ?.boundsInWindow(clipBounds = false)
                    ?.takeIf { it.width > 0f && it.height > 0f }
            },
            layer = layer,
            cornerRadius = radiusPx,
        )
    }
    val modifier = Modifier
        .onGloballyPositioned { coordinates = it }
        .drawWithContent {
            // 每帧把这一行连同卡片底色录进图层：转场时直接把这个图层当作「起点画面」画出来，
            // 不需要异步截图，也不会因为 GPU 读回而掉帧。
            layer.record {
                drawRect(cardColor)
                this@drawWithContent.drawContent()
            }
            drawLayer(layer)
        }
    return SeamlessRow(modifier) {
        navigation.pendingSource = source
        onClick()
    }
}

/**
 * 把整页画成「从那一行连续放大」的过程。
 *
 * [entry] 为 null 时原样画 [content]；否则按 [SeamlessEntry.progress] 插值裁剪矩形、
 * 四角半径、缩放位移与模糊，并把起点行的快照在起始位置淡出。
 */
@Composable
fun SeamlessPageFrame(entry: SeamlessEntry?, content: @Composable () -> Unit) {
    if (entry == null) {
        content()
        return
    }
    var frameBounds by remember { mutableStateOf<Rect?>(null) }
    val progress = entry.progress.value.coerceIn(0f, 1f)
    val density = LocalDensity.current
    val screenCorners = rememberScreenCorners()
    val clipPath = remember { Path() }
    LaunchedEffect(entry) {
        // 已经处于退场（closing）的记录不要再往 1 跑：摘层兜底那一帧用的就是这种记录，
        // 重新放大等于把收尾又倒放一次。
        if (!entry.closing) entry.progress.animateTo(1f, seamlessSpring)
    }
    // 源行矩形每帧现取，而不是冻结在关闭开始时：下层主页的缩放 / 模糊与 progress 同步还原，
    // 源行的窗口矩形同时也在移动。冻结的旧矩形会让收尾帧落在「0.91 倍缩放时的位置」上，
    // 覆盖层一摘就跳一下——这是关闭时闪一下的第二个来源。
    val boundsTracker = remember(entry) { SourceBoundsTracker(entry.initialBounds) }
    val sourceBounds = boundsTracker.track(entry.source.bounds())
    val full = frameBounds
    val sourceLocalBounds = full?.let { sourceBounds.translate(Offset(-it.left, -it.top)) }
    val bounds = full?.let {
        Rect(
            (sourceBounds.left - it.left) * (1f - progress),
            (sourceBounds.top - it.top) * (1f - progress),
            (sourceBounds.right - it.left) * (1f - progress) + it.width * progress,
            (sourceBounds.bottom - it.top) * (1f - progress) + it.height * progress,
        )
    }
    val sourceRadius = entry.source.cornerRadius.takeIf { it > 0f } ?: with(density) { 18.dp.toPx() }
    val maskBounds = full?.let { mix(sourceBounds, it, progress).translate(Offset(-it.left, -it.top)) }
    val corners = SeamlessCorners(
        mix(sourceRadius, screenCorners.topLeft, progress),
        mix(sourceRadius, screenCorners.topRight, progress),
        mix(sourceRadius, screenCorners.bottomRight, progress),
        mix(sourceRadius, screenCorners.bottomLeft, progress),
    )
    // 视觉进度：手势进行中一律按「整页」算（几何跟手、透明度不跟手）；松手后由 spring 接管，
    // 直接跟着 progress 走。
    val effectProgress = if (entry.gesturing) 1f else progress
    // 交叉淡化收进首尾那一小段：页面在 0.18 以上完全不透明，一路缩到源行上；
    // 低于 0.18 才和源行快照对换（此时矩形已经和源行差不多大，看不出「换了一次图」）。
    val detailAlpha = seamlessSmoothStep(0f, SEAMLESS_CROSSFADE, effectProgress)
    val sourceAlpha =
        1f - seamlessSmoothStep(SEAMLESS_CROSSFADE * .1f, SEAMLESS_CROSSFADE, effectProgress)
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { frameBounds = it.boundsInWindow() }
            .drawWithContent {
                val rect = bounds ?: return@drawWithContent
                val mask = maskBounds ?: return@drawWithContent
                clipPath.seamlessMask(mask, corners)
                drawContext.canvas.save()
                drawContext.canvas.clipRect(rect.left, rect.top, rect.right, rect.bottom)
                drawContext.canvas.clipPath(clipPath)
                drawContent()
                drawContext.canvas.restore()
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val rect = bounds
                    if (rect != null && full.width > 0f) {
                        val scale = rect.width / full.width
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = scale
                        scaleY = scale
                        translationX = rect.left
                        translationY = rect.top
                    }
                    alpha = detailAlpha
                }
                .blur((14f * (1f - seamlessSmoothStep(0f, .35f, effectProgress))).dp),
        ) {
            content()
        }
        if (sourceAlpha > 0f) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = sourceAlpha }
                    .blur((5f * (1f - sourceAlpha)).dp),
            ) {
                // Crossfade in place with the real source row.
                val rect = sourceLocalBounds
                if (rect != null) {
                    val layer = entry.source.layer
                    if (layer.size.width > 0 && layer.size.height > 0 && !layer.isReleased) {
                        val scale = rect.width / layer.size.width
                        drawContext.canvas.save()
                        drawContext.canvas.translate(rect.left, rect.top)
                        drawContext.canvas.scale(scale, scale)
                        drawLayer(layer)
                        drawContext.canvas.restore()
                    }
                }
            }
        }
    }
}

/**
 * 预测性返回：有无缝记录时由返回手势直接驱动 [SeamlessEntry.progress]。
 *
 * 与参考源码（HyperChanger 1.2.2 SharedViewTransitions.kt 的 `SeamlessPredictiveBack`）一致：
 *
 *  1. 手势进行中：进度按 `startProgress * (1 - .45 * maxProgress * 手势进度)` 跟手收缩，
 *     同时估算松手速度；
 *  2. 松手提交：交给 [onBack]，调用方用同一条速度跑 [SeamlessEntry.close]，
 *     页面以反向 spring 缩回源行，期间下层主页可见；
 *  3. 手势取消（回滑）：把同一页重新放大回整屏。
 *
 * 注册位置有讲究：返回分发按「后注册者优先」，所以本函数必须排在页面内容之后调用。
 */
@Composable
fun SeamlessPredictiveBack(
    entry: SeamlessEntry?,
    enabled: Boolean,
    maxProgress: Float,
    onBack: () -> Unit,
) {
    val currentBack by rememberUpdatedState(onBack)
    PredictiveBackHandler(enabled = enabled && entry != null && !entry.closing) { events ->
        val active = entry ?: return@PredictiveBackHandler
        active.progress.stop()
        val startProgress = active.progress.value
        active.releaseVelocity = 0f
        var lastProgress = startProgress
        var lastTime = 0L
        active.returnBounds = active.source.bounds()
        active.gesturing = true
        try {
            events.collect { event ->
                // Use the entire gesture range, reserving the final collapse for the commit.
                // Clamping raw gesture progress to maxProgress made the motion stop early.
                val next = startProgress *
                    (1f - .45f * maxProgress.coerceIn(.1f, 1f) * event.progress.coerceIn(0f, 1f))
                val now = System.nanoTime()
                if (lastTime != 0L) {
                    val seconds = (now - lastTime) / 1_000_000_000f
                    if (seconds > .001f) {
                        active.releaseVelocity = (active.releaseVelocity * .65f +
                            (next - lastProgress) / seconds * .35f).coerceIn(-3f, 3f)
                    }
                }
                lastTime = now
                lastProgress = next
                active.progress.snapTo(next)
            }
            currentBack()
        } catch (_: CancellationException) {
            // The gesture flow is cancelled on abort; the recovery still needs animation frames.
            withContext(NonCancellable) {
                if (!active.closing) {
                    active.progress.animateTo(
                        targetValue = 1f,
                        animationSpec = seamlessSpring,
                        initialVelocity = active.releaseVelocity,
                    )
                }
            }
        } finally {
            active.gesturing = false
        }
    }
}

