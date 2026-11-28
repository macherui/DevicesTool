package com.mahcrui.devicestool.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

/** 与 MIUIX 玻璃组件示例一致的边缘描边（Middle 一档，比库默认的 Small 更明显）。 */
@Composable
fun glassDialogStroke() = GlassEdgeStrokes.forTheme(
    isDark = MiuixTheme.colorScheme.background.luminance() < 0.5f,
    light = GlassEdgeStrokes.MiddleLight,
    dark = GlassEdgeStrokes.MiddleDark,
)

/**
 * 弹窗内容里请求关闭。
 *
 * 内容里的「取消 / 关闭」按钮用它：它只把官方弹窗的 show 置 false，让 **MIUIX 自己**播退场，
 * 退场播完（onDismissFinished）之后才回调调用方的 onDismissRequest。
 */
val LocalAppDialogDismiss = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * 应用里的对话框：**官方组件**，不再自绘。
 *
 *  - OS4：[miuix-glass] 的 [GlassDialog]（玻璃面板 + 库内进出场动画 + 库内蒙层 + 库内返回手势）；
 *  - OS3：[miuix] 的 [WindowDialog]（窗口级对话框 + 库内进出场动画）。
 *
 * 这里不再有任何 Animatable / graphicsLayer / 蒙层 / 手势进度代码：出现与消失动画全部由官方
 * 组件提供。本文件只做一件官方组件不管的事——**把「动画播完」和「调用方真正关掉」排好序**：
 * 官方组件只在 show 由 false→true 时播进场、true→false 时播退场，而调用处多数是
 * 「if (state) Dialog()」直接以显示态把它放进组合。所以：
 *
 *  1. 首帧把内部 show 从 false 拉到 true（[LaunchedEffect]），进场动画才真的由官方组件播出来；
 *  2. 关闭时先把内部 show 置 false（点蒙层 / 返回手势 / 内容里的「取消」都走这一条），
 *     官方组件播完退场后通过 onDismissFinished 回调调用方的 onDismissRequest；调用方再移除组合。
 *
 * OS4 分支的玻璃面板采样 [LocalPageBackdrop]（页面记录层），不会采样到弹窗自己的蒙层，
 * 因此打开时看到的是「页面被模糊」，而不是「弹窗模糊自己」；没有记录层时退回只画底色的
 * SurfaceBackdrop，玻璃材质仍然成立。
 *
 * 前置条件：[GlassDialog] 需要 [top.yukonga.miuix.kmp.basic.Scaffold] 提供的 popupHost，
 * 所以 AppDialog 必须写在某个 Scaffold 的 content 内（MainScreen 已按此放置）。
 *
 * @param show 调用方希望弹窗可见
 * @param onDismissRequest 用户请求关闭（返回手势 / 返回键 / 点蒙层 / 内容按钮）；在官方退场动画播完后回调
 */
@Composable
fun AppDialog(
    show: Boolean,
    title: String? = null,
    summary: String? = null,
    modifier: Modifier = Modifier,
    onDismissRequest: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    // 官方组件的「目标可见性」。首帧同步成 false，再由 show 拉到 true，进场动画才会播。
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(show) { if (show) visible = true }

    // 不可关闭的弹窗（刷写进度等）不接关闭请求：点蒙层 / 返回键都不动它。
    val dismissible = onDismissRequest != null
    val requestClose: () -> Unit = { if (dismissible) visible = false }
    // 官方退场播完才真正通知调用方；若退场被取消（又变回显示）则回调不会被触发。
    val onHideFinished: () -> Unit = { if (!visible) onDismissRequest?.invoke() }
    val dialogContent: @Composable () -> Unit = {
        CompositionLocalProvider(
            LocalAppDialogDismiss provides (if (dismissible) requestClose else null),
            content = content,
        )
    }

    if (LocalOs4Ui.current) {
        GlassDialog(
            onDismissRequest = requestClose,
            show = visible,
            backdrop = LocalPageBackdrop.current ?: rememberSurfaceBackdrop(),
            modifier = modifier,
            title = title,
            summary = summary,
            stroke = glassDialogStroke(),
            onDismissFinished = onHideFinished,
            content = dialogContent,
        )
    } else {
        WindowDialog(
            show = visible,
            modifier = modifier,
            title = title,
            summary = summary,
            onDismissRequest = if (dismissible) requestClose else null,
            onDismissFinished = onHideFinished,
            content = dialogContent,
        )
    }
}
