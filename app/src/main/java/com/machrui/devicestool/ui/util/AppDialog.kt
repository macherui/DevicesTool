package com.machrui.devicestool.ui.util

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.layout.DialogMotion
import top.yukonga.miuix.kmp.layout.SheetMotion
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowBottomSheet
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
            // OS3 弹窗接官方玻璃动效（javap：WindowDialog 有 motion 形参，DialogMotion.Glass 存在）；
            // OS4 的 GlassDialog 没有 motion 形参，保持不变。
            motion = DialogMotion.Glass,
            content = dialogContent,
        )
    }
}

/**
 * 应用里的**底部弹层**：选择型弹窗（模式单选 / 配对码 / 登录）用它从底部展开。
 *
 *  - OS4：[miuix-glass] 的 [GlassBottomSheet]（玻璃面板 + 库内进出场动画；它内部固定用 Glass 动效，
 *    没有 motion 形参）；
 *  - OS3：[miuix] 的 [WindowBottomSheet] + [SheetMotion.Glass]。
 *
 * 与 [AppDialog] 同一套「动画播完才真正关掉」的排序：首帧把内部 show 从 false 拉到 true，
 * 关闭时先置 false，官方播完退场后通过 onDismissFinished 回调调用方的 onDismissRequest。
 * 内容里的「取消 / 关闭」继续用 [LocalAppDialogDismiss]。
 *
 * 内容默认**可滚动**（内容长的弹层不会被截断），并且带 [imePadding]：输入法弹出时弹层整体上移，
 * 不会把输入框挡住。
 *
 * @param show 调用方希望弹层可见
 * @param onDismissRequest 用户请求关闭（拖拽 / 点蒙层 / 返回键 / 内容按钮）；在官方退场动画播完后回调
 */
@Composable
fun AppBottomSheet(
    show: Boolean,
    title: String? = null,
    summary: String? = null,
    modifier: Modifier = Modifier,
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(show) { if (show) visible = true }
    val requestClose: () -> Unit = { visible = false }
    val onHideFinished: () -> Unit = { if (!visible) onDismissRequest() }
    val scrollState = rememberScrollState()
    val sheetContent: @Composable (PaddingValues) -> Unit = { padding ->
        CompositionLocalProvider(LocalAppDialogDismiss provides requestClose) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(padding)
                    .verticalScroll(scrollState)
                    .imePadding(),
            ) {
                if (!summary.isNullOrBlank()) {
                    Text(
                        text = summary,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                    )
                }
                content()
            }
        }
    }

    if (LocalOs4Ui.current) {
        GlassBottomSheet(
            onDismissRequest = requestClose,
            show = visible,
            backdrop = LocalPageBackdrop.current ?: rememberSurfaceBackdrop(),
            modifier = modifier,
            title = title.orEmpty(),
            onDismissFinished = onHideFinished,
            // 官方 progressiveBlur / scrollOffset 语义：scrollOffset 是**内容滚动偏移**（调用方提供），
            // 官方用它判断「内容是否已滚动」来决定头部渐进模糊。
            scrollOffset = { scrollState.value.toFloat() },
            content = sheetContent,
        )
    } else {
        WindowBottomSheet(
            show = visible,
            modifier = modifier,
            title = title.orEmpty(),
            onDismissRequest = requestClose,
            onDismissFinished = onHideFinished,
            motion = SheetMotion.Glass,
            content = { sheetContent(PaddingValues(0.dp)) },
        )
    }
}
