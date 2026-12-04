package com.machrui.devicestool.ui.util

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.machrui.devicestool.R
import com.machrui.devicestool.ui.component.LocalHasCustomBackground
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.machrui.devicestool.ui.theme.isInDarkTheme

/**
 * 每个页面共用的框架。
 *
 * 两套实现：OS4 用玻璃顶栏（[GlassTopAppBar] + 渐进模糊），OS3 用 miuix 的
 * [TopAppBar] 加一层渐进模糊条（[BlurredBar]）。两者共用同一套列表、inset 与记录层，
 * 所以切换界面时页面内容不会错位。
 *
 * 顶栏采样的是「内容层」（`layerBackdrop` 记录），顶栏自己不在记录里——
 * 否则模糊会把自己画进去，形成反馈。
 */
@Composable
fun PageScaffold(
    title: String,
    subtitle: String = "",
    isBlurEnabled: Boolean = true,
    extraBottomPadding: Dp = 0.dp,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    if (LocalOs4Ui.current) {
        PageScaffoldOs4(
            title = title,
            subtitle = subtitle,
            extraBottomPadding = extraBottomPadding,
            onBack = onBack,
            actions = actions,
            floatingActionButton = floatingActionButton,
            content = content,
        )
    } else {
        PageScaffoldOs3(
            title = title,
            subtitle = subtitle,
            isBlurEnabled = isBlurEnabled,
            extraBottomPadding = extraBottomPadding,
            onBack = onBack,
            actions = actions,
            floatingActionButton = floatingActionButton,
            content = content,
        )
    }
}

/**
 * 页面根容器的底色。
 *
 * - 有自定义背景：[Color.Transparent] —— 图由 AppBackground 铺在整棵树下面，页面不再盖一层纯色；
 * - 没有自定义背景：miuix [Scaffold] 的默认 surface —— **显式传同一个值**，所以未开启背景时
 *   渲染结果与改动前逐像素一致。
 */
@Composable
private fun pageContainerColor(): Color =
    if (LocalHasCustomBackground.current) Color.Transparent else MiuixTheme.colorScheme.surface

@Composable
private fun PageScaffoldOs4(
    title: String,
    subtitle: String,
    extraBottomPadding: Dp,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit,
    floatingActionButton: @Composable () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val backdrop = rememberBlurBackdrop()

    CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
        Scaffold(
            // 有自定义背景时这层整页底色必须让开，否则 PageScaffold 自己就会把 AppBackground 的图挡住；
            // 没有自定义背景时仍是 miuix Scaffold 的默认 surface —— 逐像素与改动前一致。
            containerColor = pageContainerColor(),
            floatingActionButton = floatingActionButton,
            topBar = {
                GlassPageBar(
                    title = title,
                    subtitle = subtitle,
                    backdrop = backdrop,
                    scrollBehavior = scrollBehavior,
                    onBack = onBack,
                    actions = actions,
                )
            },
            contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Horizontal),
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
            ) {
                PageList(
                    scrollBehavior = scrollBehavior,
                    contentPadding = PaddingValues(
                        top = innerPadding.calculateTopPadding(),
                        // 底栏是悬浮胶囊，页面再留 12dp 呼吸位，最后一张卡不会顶到栏边
                        bottom = innerPadding.calculateBottomPadding() + extraBottomPadding + 12.dp,
                    ),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun PageScaffoldOs3(
    title: String,
    subtitle: String,
    isBlurEnabled: Boolean,
    extraBottomPadding: Dp,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit,
    floatingActionButton: @Composable () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val backdrop = rememberBlurBackdrop()
    val blurActive = isBlurEnabled && backdrop != null
    val barColor = if (blurActive) Color.Transparent else MiuixTheme.colorScheme.surface

    Scaffold(
        containerColor = pageContainerColor(),
        floatingActionButton = floatingActionButton,
        topBar = {
            BlurredBar(backdrop = backdrop, blurEnabled = blurActive, scrollBehavior = scrollBehavior) {
                TopAppBar(
                    title = title,
                    subtitle = subtitle,
                    color = barColor,
                    scrollBehavior = scrollBehavior,
                    navigationIcon = { if (onBack != null) PageBackButton(onBack) },
                    actions = actions,
                )
            }
        },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        // 记录层为空（API<33 / 画不了 RuntimeShader）时不挂记录修饰符，
        // 这里用安全取值而不是 backdrop!! —— 空指针会让整页闪退。
        Box(
            modifier = if (blurActive) {
                // blurActive 已经蕴含 backdrop != null（K2 会做智能转换），直接取用：
                // 既不必 ?. 也不必 !!（旧的安全调用已被编译器判成「多余」）。
                Modifier.layerBackdrop(backdrop)
            } else {
                Modifier
            },
        ) {
            PageList(
                scrollBehavior = scrollBehavior,
                contentPadding = PaddingValues(
                    top = innerPadding.calculateTopPadding(),
                    bottom = innerPadding.calculateBottomPadding() + extraBottomPadding,
                ),
                content = content,
            )
        }
    }
}

@Composable
private fun PageList(
    scrollBehavior: ScrollBehavior,
    contentPadding: PaddingValues,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        overscrollEffect = null,
        modifier = Modifier
            .fillMaxSize()
            .pageScrollModifiers(
                showTopAppBar = true,
                topAppBarScrollBehavior = scrollBehavior,
                // 独立窗口里关掉阻尼回弹，避免抢走系统侧滑返回手势
                enableOverscroll = !LocalInFeatureWindow.current,
            ),
        contentPadding = contentPadding,
        content = content,
    )
}

/**
 * 页面主体：整页一个 item 里的 Column，内部按 SmallTitle + 卡片排布。
 *
 * 内容不多，不需要逐项回收；放进单个 item 也让「整页当成一张图记录」更省，
 * 顶栏玻璃采样时不会因为列表回收而抖动。
 */
fun LazyListScope.pageColumn(content: @Composable ColumnScope.() -> Unit) {
    item(key = "page") {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.Top,
            content = content,
        )
    }
}

/** 返回箭头（OS3）。 */
@Composable
fun PageBackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        val layoutDirection = LocalLayoutDirection.current
        Icon(
            modifier = Modifier.graphicsLayer {
                if (layoutDirection == LayoutDirection.Rtl) scaleX = -1f
            },
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
            contentDescription = stringResource(R.string.action_back),
            tint = MiuixTheme.colorScheme.onBackground,
        )
    }
}

/**
 * OS4 顶栏：玻璃 + 渐进模糊 + 玻璃返回按钮。
 *
 * 参数保持与 demo 一致（`progressiveBlur = true`、Middle 描边），
 * 手写模糊带总是差一点曲线和底部过渡，所以直接走库里的实现。
 */
@Composable
fun GlassPageBar(
    title: String,
    backdrop: LayerBackdrop?,
    scrollBehavior: ScrollBehavior?,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    expandable: Boolean = true,
    defaultWindowInsetsPadding: Boolean = true,
    titleAlpha: () -> Float = { 1f },
    actions: @Composable RowScope.() -> Unit = {},
) {
    GlassTopAppBar(
        title = title,
        subtitle = subtitle,
        expandable = expandable,
        scrollBehavior = scrollBehavior,
        backdrop = backdrop,
        progressiveBlur = true,
        style = GlassDefaults.style(isInDarkTheme()),
        stroke = GlassEdgeStrokes.forTheme(
            isDark = MiuixTheme.colorScheme.background.luminance() < 0.5f,
            light = GlassEdgeStrokes.MiddleLight,
            dark = GlassEdgeStrokes.MiddleDark,
        ),
        defaultWindowInsetsPadding = defaultWindowInsetsPadding,
        titleAlpha = titleAlpha,
        navigationIcon = { if (onBack != null) PageBackButtonOs4(onBack) },
        actions = actions,
    )
}

@Composable
private fun PageBackButtonOs4(onBack: () -> Unit) {
    GlassIconButton(onClick = onBack) {
        val layoutDirection = LocalLayoutDirection.current
        Icon(
            modifier = Modifier
                .size(24.dp)
                .graphicsLayer {
                    if (layoutDirection == LayoutDirection.Rtl) scaleX = -1f
                },
            // 旧的 miuix-glass-icons 细箭头（MiuixIcons.Glass.ChevronBackward）已随模块移除，
            // 改用符号库同名 ChevronBackward，并按玻璃图标的细线条取 Light 字重。
            painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronBackward, weight = SymbolWeights.Light),
            contentDescription = stringResource(R.string.action_back),
            tint = MiuixTheme.colorScheme.onSurface,
        )
    }
}
