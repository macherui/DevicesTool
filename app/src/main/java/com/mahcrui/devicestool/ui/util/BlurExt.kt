package com.mahcrui.devicestool.ui.util

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mahcrui.devicestool.logging.AppLog
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** 顶栏渐进模糊（Progressive Blur）统一参数。 */
object TopBarBlurConfig {
    /** 模糊半径（dp），模糊最强处的强度。 */
    const val BlurRadius: Float = 15f

    /** 渐变曲线指数：1 = 线性；>1 让模糊更快衰减到清晰端。 */
    const val GradientCurve: Float = 10f

    /** 顶栏 surface 背景混合透明度（0~1），越大栏越实。 */
    const val SurfaceAlpha: Float = 0.3f

    /** 滚动渐显距离（dp）；0 = 顶栏常驻完整模糊。 */
    val ScrollFadeDistance: Dp = 0.dp
}

/**
 * 软件光栅环境（Robolectric 的 `captureToImage`、无 GPU 的容器）。
 *
 * 这类环境里 AGSL 走 SkSL 的 SkVM 后端：**不支持数组构造**。miuix 玻璃面板的模糊
 * shader 正是用 `const float2 kVogel[25] = float2[25](...)` 写的，绘制期会抛
 * `IllegalArgumentException: construction of array type 'float2[25]' is not supported`，
 * 整帧都画不出来。真机（HWUI / GPU 后端）没有这个问题。
 *
 * 判据与 [com.mahcrui.devicestool.ui.component.miuix.effect.BgEffectBackground] 里的
 * `isJvmScreenshotTest` 同一套（Robolectric 的 Build 指纹）。
 */
internal val isSoftwareRasterEnvironment: Boolean =
    Build.FINGERPRINT.contains("robolectric", ignoreCase = true) ||
        Build.HARDWARE.contains("robolectric", ignoreCase = true)

/**
 * OS4 玻璃材质在这台设备 / 这个渲染后端上**真的画得出来**吗。
 *
 * 三道闸，缺一不可：
 *  1. API >= 33（系统没有 `android.graphics.RuntimeShader` 时连试都不试）；
 *  2. [isRuntimeShaderSupported]（MIUIX 只判版本号）；
 *  3. 不是软件光栅（见 [isSoftwareRasterEnvironment]）。
 *
 * 返回 false 时调用方退回不透明兜底（[com.mahcrui.devicestool.ui.util.AppCard] 的 fallback），
 * 界面照常可用，绝不会在绘制期崩。
 */
fun isGlassMaterialRenderable(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    if (isSoftwareRasterEnvironment) return false
    return runCatching { isRuntimeShaderSupported() }.getOrDefault(false)
}

/**
 * [isRuntimeShaderSupported] 的**不抛异常**版本。
 *
 * MIUIX 的实现只是判个版本号，但它在绘制 / 组合期被反复调用，万一将来抛了，
 * 整个界面都会跟着崩 —— 这里统一吞掉，返回 false（= 走不透明兜底）。
 */
fun isRuntimeShaderAvailable(): Boolean = runCatching { isRuntimeShaderSupported() }.getOrDefault(false)

/**
 * 玻璃链路的诊断日志（tag = glass），真机排障用。
 *
 * 启动时**一行**把四件事说清（用户 / 支持同学一眼就能判断该查什么）：
 *
 *  - glBackdrop   = null | obj：根层那份记录层（背景图 + scrim）有没有建起来；
 *  - runtimeShader = true | false：这台设备能不能编 RuntimeShader（决定走不走玻璃）；
 *  - api           = 系统 API level（< 33 一定拿不到 RuntimeShader）；
 *  - glassOverBackground = 设置里的「玻璃叠背景」开关（崩溃自愈会把它关掉）。
 *
 * 失败日志**只打第一条**（异常全文 + 堆栈摘要），后续只累加计数，不会每帧刷屏。
 */
object GlassDiagnostics {

    /** 日志 tag：与应用内日志页 / adb 过滤保持一致。 */
    const val TAG: String = "glass"

    /** 失败详情只打一次（避免每帧一条把环形缓冲冲掉）。 */
    private val failureReported = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 失败总次数（打第二条日志时带上）。 */
    private val failureCount = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * 启动时打一行诊断（由 MainScreen 在有自定义背景时调用）。
     *
     * 保留旧格式里的「记录层=on|off 背景=on」，截图 / 回归用例按它断言，别改。
     */
    fun logStartup(
        glBackdrop: Any?,
        runtimeShader: Boolean,
        api: Int,
        glassOverBackground: Boolean,
    ) {
        val layer = if (glBackdrop != null) "on" else "off"
        val objectText = if (glBackdrop != null) "obj" else "null"
        AppLog.info(
            TAG,
            "记录层=" + layer + " 背景=on glBackdrop=" + objectText +
                " runtimeShader=" + runtimeShader + " api=" + api +
                " glassOverBackground=" + glassOverBackground,
        )
        if (glBackdrop == null) {
            AppLog.info(
                TAG,
                "记录层=off 原因=「玻璃叠背景」关闭或 RuntimeShader 不可用（api=" + api +
                    " runtimeShader=" + runtimeShader + "），卡片与底栏走不透明兜底",
            )
        }
    }

    /**
     * 玻璃面板这一步抛异常时的日志：第一条写**异常全文 + 堆栈摘要**，之后只累加计数。
     *
     * 之所以要打印异常：真机上闪退的现场往往只有这一条线索（这台 ROM 的 logcat 可能是关的），
     * 应用内日志页能直接看到消息、以及「文件名:行号」级别的定位（见 [frames]）。
     */
    fun logPanelFailureOnce(error: Throwable) {
        val total = failureCount.incrementAndGet()
        if (!failureReported.compareAndSet(false, true)) {
            if (total % 200 == 0) {
                AppLog.error(TAG, "玻璃面板绘制失败已发生 " + total + " 次，仍在用不透明兜底（同一进程不再尝试玻璃）")
            }
            return
        }
        AppLog.error(
            TAG,
            "玻璃面板绘制失败，已回退不透明兜底（本进程不再尝试玻璃）：" +
                error.toString() + "\n" + frames(error),
        )
    }

    /**
     * 堆栈摘要：只留「文件名:行号  短类名.方法名」（最多 6 帧）。
     *
     * 为什么自己拼一份而不是直接 stackTraceToString()：应用内日志默认**脱敏**，
     * 连续 ≥ 24 个字母数字会被打码成 `<隐藏:24>` —— 直接塞原始堆栈的话，
     * 包名 / 长类名（例如 IllegalArgumentException 正好 24 个字符）都会被吃掉，反而不剩线索。
     * 「文件名:行号」既短又不含长串，脱敏之后仍然一眼能定位到哪一行。
     */
    private fun frames(error: Throwable, limit: Int = 6): String =
        error.stackTrace.take(limit).joinToString("\n") { frame ->
            "  at " + (frame.fileName ?: "?") + ":" + frame.lineNumber + "  " +
                frame.className.substringAfterLast('.') + "." + frame.methodName
        }

    /** 单测用：重置「只打一次」的状态。 */
    fun resetForTests() {
        failureReported.set(false)
        failureCount.set(0)
    }
}


/**
 * 页面内容层采样源：先铺一层 surface 底色，再记录内容。
 *
 * OS4 顶栏 / 底栏的玻璃都从这里采样，设备不支持 RuntimeShader 时返回 null，
 * 调用方退回不透明表面。
 */
@Composable
fun rememberBlurBackdrop(enableBlur: Boolean = true): LayerBackdrop? {
    if (!enableBlur || !isRuntimeShaderAvailable()) {
        return null
    }
    val surfaceColor = MiuixTheme.colorScheme.surface
    return rememberLayerBackdrop {
        drawRect(surfaceColor)
        drawContent()
    }
}

/**
 * OS3 顶栏：对内容层做渐进模糊（顶部实、向下渐弱），并混合一层 surface。
 */
@Composable
fun BlurredBar(
    backdrop: LayerBackdrop?,
    blurEnabled: Boolean,
    scrollBehavior: ScrollBehavior? = null,
    tint: Color = MiuixTheme.colorScheme.surface,
    tintAlpha: Float = TopBarBlurConfig.SurfaceAlpha,
    content: @Composable () -> Unit,
) {
    val blurActive = blurEnabled && backdrop != null
    val scrollFadePx = with(LocalDensity.current) { TopBarBlurConfig.ScrollFadeDistance.toPx() }
    Box {
        if (blurActive) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        alpha = if (scrollFadePx > 0f) {
                            scrollBehavior?.state
                                ?.let { (-it.contentOffset / scrollFadePx).coerceIn(0f, 1f) }
                                ?: 1f
                        } else {
                            1f
                        }
                    }
                    .progressiveTextureBlur(
                        backdrop = backdrop,
                        shape = RectangleShape,
                        gradient = ProgressiveBlur.Top.copy(curve = TopBarBlurConfig.GradientCurve),
                        blurRadius = TopBarBlurConfig.BlurRadius,
                        colors = BlurDefaults.blurColors(
                            blendColors = if (tintAlpha > 0f) {
                                listOf(BlendColorEntry(color = tint.copy(alpha = tintAlpha)))
                            } else {
                                emptyList()
                            },
                        ),
                    ),
            )
        }
        content()
    }
}

/**
 * 页面列表共用的滚动行为：miuix 阻尼回弹 + 滚动到底震动 + 顶栏折叠联动。
 *
 * `overScrollVertical` 会**取代** Compose 自带 overscroll，因此每个调用方
 * 都必须给列表传 `overscrollEffect = null`，否则两者会互相打架。
 * 阻尼位移回写给 `TopAppBarState.overscrollOffset`，玻璃顶栏据此让按钮浮起。
 */
@Composable
fun Modifier.pageScrollModifiers(
    showTopAppBar: Boolean,
    topAppBarScrollBehavior: ScrollBehavior,
    enableOverscroll: Boolean = true,
): Modifier {
    val state = topAppBarScrollBehavior.state
    val onOffsetChanged: (Float) -> Unit = remember(state) { { state.overscrollOffset = it } }
    return this
        .scrollEndHaptic()
        .then(
            if (enableOverscroll) {
                Modifier.overScrollVertical(onOffsetChanged = if (showTopAppBar) onOffsetChanged else null)
            } else {
                Modifier
            },
        )
        .then(if (showTopAppBar) Modifier.nestedScroll(topAppBarScrollBehavior.nestedScrollConnection) else Modifier)
}
