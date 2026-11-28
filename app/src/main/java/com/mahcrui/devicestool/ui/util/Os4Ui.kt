package com.mahcrui.devicestool.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import com.mahcrui.devicestool.ui.theme.isInDarkTheme
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 当前绘制的是不是 OS4（玻璃）界面。
 *
 * 由 [com.mahcrui.devicestool.ui.theme.DevicesToolTheme] 写入，已经与设备能力
 * （`isRuntimeShaderSupported()`）合并过——页面只问这一个开关，不再各自判断，
 * 也就不会出现「一半玻璃、一半实底」的界面。
 */
val LocalOs4Ui = staticCompositionLocalOf { false }

/**
 * 当前页面玻璃表面采样的内容层。
 *
 * 页面在 [com.mahcrui.devicestool.ui.util.PageScaffold] 里记录自己的内容；
 * 弹窗 / 下拉菜单渲染在这层记录之外，从这里取，避免采样到自己。
 */
val LocalPageBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * 当前内容是否渲染在独立窗口（[FeatureWindow]）里。
 *
 * 窗口内的页面要关掉 miuix 的阻尼回弹（overScrollVertical）：它会接管边缘手势，
 * 让系统的侧滑返回在手势结束后多等一拍，看起来像停顿。
 */
val LocalInFeatureWindow = staticCompositionLocalOf { false }

/** OS4 卡片是否绘制「绽放边框」（描边 + 阴影）。 [com.mahcrui.devicestool.ui.util.AppCard] 使用。 */
val LocalCardGlass = staticCompositionLocalOf { true }

/**
 * 只画页面底色的 backdrop。
 *
 * 给「无法采样真实记录、又需要玻璃材质」的表面用：记录层内部的标签行、
 * 页面框架外的弹窗。它仍然给玻璃管线一个可上色、可打光的主体，
 * 而不是退化成一块不透明面板。
 */
private class SurfaceBackdrop(private val color: Color) : Backdrop {

    override val isCoordinatesDependent: Boolean = false

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        downscaleFactor: Float,
    ) {
        drawRect(color)
    }
}

@Composable
fun rememberSurfaceBackdrop(): Backdrop {
    val surface = MiuixTheme.colorScheme.surface
    // 明暗也必须进 key。
    //
    // 只写 remember(surface) 时，「浅→深」能不能刷新取决于两件我们控制不了的事：
    //  1. MiuixTheme 的 ColorScheme 是不是同一个实例原地换色（那样 surface 的读取点
    //     不会失效，这里根本不会重组）；
    //  2. 玻璃库是否把 backdrop 的采样结果缓存在 drawWithCache 里（SurfaceBackdrop
    //     的 isCoordinatesDependent = false，正好是最容易被缓存的那一类）。
    // 把 isDark 放进 key，主题切换时一定拿到**新的 Backdrop 实例**，
    // 上面两条缓存都随之失效——分段控件的轨道底色不会再停在旧明暗上。
    val dark = isInDarkTheme()
    return remember(surface, dark) { SurfaceBackdrop(surface) }
}
