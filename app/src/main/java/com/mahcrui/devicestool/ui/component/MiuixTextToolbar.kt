package com.mahcrui.devicestool.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mahcrui.devicestool.R
import com.mahcrui.devicestool.ui.util.LocalOs4Ui
import com.mahcrui.devicestool.ui.util.LocalPageBackdrop
import top.yukonga.miuix.kmp.basic.FloatingToolbar
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbar
import kotlin.math.roundToInt

/**
 * 全应用统一的**文本选择工具条**（长按选词 / 拖选之后弹出的「复制 / 剪切 / 粘贴 / 全选」）。
 *
 * ## 为什么要自己实现
 *
 * MIUIX 0.9.5-rc02 **没有**提供 `androidx.compose.ui.platform.TextToolbar` 的实现
 *（在 miuix 仓库里搜不到 `TextToolbar` / `LocalTextToolbar` / selection toolbar；
 * miuix 只提供**容器**：基础胶囊 [FloatingToolbar] 与玻璃胶囊 [GlassFloatingToolbar]，
 * 两者都是「由父级负责定位的浮动工具条」）。所以：
 *
 *  - **接口**用 Compose 官方的 [TextToolbar]，通过 [LocalTextToolbar] 注入，
 *    这样 BasicTextField / SelectionContainer 的选区逻辑完全不用改；
 *  - **外观**用 miuix 官方的胶囊容器（OS4 玻璃 / OS3 实底），与卡片、弹窗同一套材质与阴影；
 *  - **动作**只渲染「此刻有效」的那几项：Compose 只为可用的操作传回调
 *    （剪贴板为空时 `onPasteRequested == null`），所以「有剪贴板内容才显示粘贴」是天然成立的。
 *
 * ## 无障碍与手柄
 *
 * 每个动作都是真正的按钮（[TextButton] 自己带 `role = Button` 与点击指示），
 * 位置、层级按 [TextToolbar.showMenu] 收到的选区矩形摆放；工具条不做焦点抢占，
 * 因此手柄 / 键盘仍能在输入框与工具条之间正常移动焦点。
 */
@Immutable
data class MiuixTextToolbarMenu(
    /** 选区矩形（窗口坐标，与 `TextToolbar.showMenu(rect, …)` 收到的同一个坐标系）。 */
    val rect: Rect,
    val onCopyRequested: (() -> Unit)? = null,
    val onPasteRequested: (() -> Unit)? = null,
    val onCutRequested: (() -> Unit)? = null,
    val onSelectAllRequested: (() -> Unit)? = null,
    val onAutofillRequested: (() -> Unit)? = null,
)

/**
 * [TextToolbar] 的 miuix 实现：只存「现在要显示哪几个动作 / 在哪个矩形上」，
 * 真正的界面由 [MiuixTextToolbarOverlay] 画（见 [MiuixTextToolbarProvider]）。
 *
 * 状态是 Compose 的 [mutableStateOf]，所以 [showMenu] / [hide] 可以从任意线程调用
 *（Compose 的选区管理器就是这么用的），界面会在下一帧跟着变。
 */
class MiuixTextToolbar : TextToolbar {

    /** 当前要显示的菜单；null = 不显示。 */
    var menu: MiuixTextToolbarMenu? by mutableStateOf<MiuixTextToolbarMenu?>(null)
        private set

    override var status: TextToolbarStatus by mutableStateOf(TextToolbarStatus.Hidden)
        private set

    /** 旧签名（无自动填充）：仍要显式实现——它在 1.13 的接口里是 abstract 成员。 */
    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        showMenu(rect, onCopyRequested, onPasteRequested, onCutRequested, onSelectAllRequested, null)
    }

    /** 当前签名（多一个自动填充回调；工具条不展示自动填充，收到就忽略）。 */
    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
        onAutofillRequested: (() -> Unit)?,
    ) {
        menu = MiuixTextToolbarMenu(
            rect = rect,
            onCopyRequested = onCopyRequested,
            onPasteRequested = onPasteRequested,
            onCutRequested = onCutRequested,
            onSelectAllRequested = onSelectAllRequested,
            onAutofillRequested = onAutofillRequested,
        )
        status = TextToolbarStatus.Shown
    }

    override fun hide() {
        menu = null
        status = TextToolbarStatus.Hidden
    }
}

/** 具体类型的工具条实例（[LocalTextToolbar] 是接口；测试 / 截图用例需要拿到实例直接驱动）。 */
val LocalMiuixTextToolbar = staticCompositionLocalOf<MiuixTextToolbar?> { null }

/** 工具条容器的测试标签。 */
const val MIUIX_TEXT_TOOLBAR_TAG = "miuix-text-toolbar"

/**
 * 把 [MiuixTextToolbar] 注入到 [LocalTextToolbar]，并把它画在内容之上。
 *
 * 包在 App 根（[com.mahcrui.devicestool.ui.DevicesToolApp]）就覆盖全 App 的输入框：
 * 任何 `BasicTextField` / `SelectionContainer` 的选区工具条都会走这一份实现，
 * 不再落到系统的 `FloatingActionMode`（那正是「复制/粘贴是 Android 原生样式」的来源）。
 *
 * 层级：内容之后画，所以盖得住页面与弹窗；容器本身没有指针输入，
 * 空白处不会吃掉输入框的点击（只有胶囊本体消费点击）。
 *
 * @param toolbar 工具条实例；默认本层新建一个，测试可以直接传自己的实例来驱动
 */
@Composable
fun MiuixTextToolbarProvider(
    modifier: Modifier = Modifier,
    toolbar: MiuixTextToolbar = remember { MiuixTextToolbar() },
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalTextToolbar provides toolbar,
        LocalMiuixTextToolbar provides toolbar,
    ) {
        Box(modifier.fillMaxSize()) {
            content()
            MiuixTextToolbarOverlay(toolbar)
        }
    }
}

/**
 * 工具条本体：按选区矩形定位（居中于选区、抬到选区上方 8dp），
 * 外观用官方胶囊（OS4 [GlassFloatingToolbar] / OS3 [FloatingToolbar]）。
 */
@Composable
private fun MiuixTextToolbarOverlay(toolbar: MiuixTextToolbar) {
    val menu = toolbar.menu ?: return
    val density = LocalDensity.current
    // 先摆一帧量真实尺寸，再按尺寸居中 / 上移：两次布局，不会闪（工具条本来就是这一帧才出现）。
    var barSize by remember(menu) { mutableStateOf(IntSize.Zero) }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .offset {
                    val gap = with(density) { TOOLBAR_GAP.toPx() }.roundToInt()
                    val w = barSize.width
                    val h = barSize.height
                    val x = if (w == 0) menu.rect.left.roundToInt() else (menu.rect.center.x - w / 2f).roundToInt()
                    val y = if (h == 0) {
                        (menu.rect.top - gap).roundToInt()
                    } else {
                        (menu.rect.top - h - gap).roundToInt()
                    }
                    IntOffset(x.coerceAtLeast(0), y.coerceAtLeast(0))
                }
                .onGloballyPositioned { barSize = it.size }
                .testTag(MIUIX_TEXT_TOOLBAR_TAG),
        ) {
            val buttons: @Composable () -> Unit = { MiuixTextToolbarButtons(menu) }
            if (LocalOs4Ui.current) {
                GlassFloatingToolbar(
                    backdrop = LocalPageBackdrop.current,
                    cornerRadius = TOOLBAR_CORNER,
                ) {
                    buttons()
                }
            } else {
                FloatingToolbar(cornerRadius = TOOLBAR_CORNER) {
                    buttons()
                }
            }
        }
    }
}

/**
 * 动作行：剪切 / 复制 / 粘贴 / 全选。
 *
 * 顺序按 HyperOS 的习惯（剪切在最前），每一项都只在**回调非空**时出现：
 * 没有选区时 Compose 不给 `onCopyRequested / onCutRequested`，剪贴板为空时不给
 * `onPasteRequested`——于是「有剪贴板内容才显示粘贴」不需要额外判断。
 */
@Composable
private fun MiuixTextToolbarButtons(menu: MiuixTextToolbarMenu) {
    Row(
        modifier = Modifier.padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiuixTextToolbarButton(R.string.text_toolbar_cut, menu.onCutRequested)
        MiuixTextToolbarButton(R.string.text_toolbar_copy, menu.onCopyRequested)
        MiuixTextToolbarButton(R.string.text_toolbar_paste, menu.onPasteRequested)
        MiuixTextToolbarButton(R.string.text_toolbar_select_all, menu.onSelectAllRequested)
    }
}

@Composable
private fun MiuixTextToolbarButton(labelRes: Int, action: (() -> Unit)?) {
    if (action == null) return
    TextButton(
        text = stringResource(labelRes),
        onClick = action,
        cornerRadius = TOOLBAR_CORNER,
        minWidth = 0.dp,
        minHeight = 0.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    )
}

/** 胶囊圆角（与 miuix 浮动工具条默认的胶囊观感一致）。 */
private val TOOLBAR_CORNER = 50.dp

/** 工具条与选区之间的间距。 */
private val TOOLBAR_GAP = 8.dp
