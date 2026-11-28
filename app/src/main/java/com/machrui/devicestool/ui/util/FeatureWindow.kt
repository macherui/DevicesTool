package com.machrui.devicestool.ui.util

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.machrui.devicestool.ui.component.LocalHasCustomBackground
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 功能页（分区 / 内核·Dtbo / USB 刷写）的 `Compose` 覆盖层。
 *
 * 这里**不再开第二个 Window**：页面直接画在主窗口的同一棵 Compose 树里。
 * 平台 Dialog 会额外开一个 Window，预测性返回（predictive back）的进度没有地方落地，
 * 关闭时还要再叠一次系统窗口动画与底层 tab 转场，侧滑返回因此有一秒左右的停顿。
 * 改成同窗口覆盖层后：
 *  1. 返回手势由 [rememberMomentumPredictiveBack]（内部走 PredictiveBackHandler）接管，
 *     手势进度落在本层的缩放 / 位移 / 圆角上，提交后才交给 [onDismiss] 关闭；
 *     关闭预测性返回时退回 [BackHandler] 立即关页；
 *  2. 不再需要在 SideEffect 里改窗口属性（透明背景、去 dim、statusBarColor、
 *     decorFitsSystemWindows、setWindowAnimations），这些随 Window 一起消失；
 *  3. 背景用 [MiuixTheme] 的 background 铺满整屏；状态栏避让由内容自己的
 *     [PageScaffold] 顶栏（`defaultWindowInsetsPadding = true`）消费系统 inset，
 *     这里再加 `systemBarsPadding()` 会重复留白。
 *
 * 与主导航共用同一个 `FlashingViewModel`（都挂在 MainActivity 上），
 * 刷写进度在功能页与主页之间同步。
 */
@Composable
fun FeatureWindow(
    onDismiss: () -> Unit,
    predictiveBackEnabled: Boolean = true,
    predictiveBackMaxProgress: Float = 1f,
    backEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    // 动量预测性返回（移植自 HyperChanger）：手势进行中由 PredictiveBackHandler 接管，
    // 页面跟手缩放 / 位移 / 收圆角，松手提交后才真正关页。
    // 返回键、以及不支持预测返回手势的设备也走这条路径（进度直接为 1，效果等同立即关页）。
    //
    // [backEnabled] 为 false 时两个返回处理器都**不再注册**：页面已经在退场（关闭动画正在跑），
    // 这时再收一次返回会让 closeFeature 重跑一遍（spring 被 stop 再重启，收尾又拖一帧），
    // 排在返回队列里的手势也会让下一次返回「要点两下」。
    val backState = rememberMomentumPredictiveBack(
        enabled = backEnabled && predictiveBackEnabled,
        maxProgress = predictiveBackMaxProgress,
        onBack = onDismiss,
    )
    // 关闭预测性返回时的兜底：普通 BackHandler 立即关页（HyperChanger 同样保留这条分支）
    BackHandler(enabled = backEnabled && !predictiveBackEnabled, onBack = onDismiss)
    Box(
        Modifier
            .fillMaxSize()
            // 变换加在背景之前：clip(RoundedCornerShape) 必须能把整页背景一起裁掉，
            // 否则缩放 / 圆角只有内容生效、底色仍是方角铺满。
            .momentumBackTransform(backState)
            // 有自定义背景时铺透明：图从底下的 AppBackground 透上来；
            // 没有自定义背景时还是主题 background（与改动前完全一致）。
            .background(
                if (LocalHasCustomBackground.current) {
                    Color.Transparent
                } else {
                    MiuixTheme.colorScheme.background
                },
            ),
    ) {
        CompositionLocalProvider(LocalInFeatureWindow provides true) {
            content()
        }
    }
}
