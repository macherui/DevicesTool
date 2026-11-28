package com.mahcrui.devicestool.ui.util

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * 挂在开关下面的行：开关打开时展开淡入，关闭时折叠淡出（而不是变灰）。
 *
 * [settled] 表示 [visible] 是否已经是最终值：页面刚打开时先按默认值布局，
 * 拿到真实值后再决定是否播放展开动画，避免每次进页面都「弹一下」。
 */
@Composable
fun FoldUnder(
    visible: Boolean,
    settled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val state = remember(settled, if (settled) Unit else visible) { MutableTransitionState(visible) }
    state.targetState = visible
    AnimatedVisibility(
        visibleState = state,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        content()
    }
}
