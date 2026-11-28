package com.machrui.devicestool.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.machrui.devicestool.data.ThemeMode
import com.machrui.devicestool.flash.RootUiState
import com.machrui.devicestool.ui.welcome.WelcomeScreen
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 首次启动引导（OOBE）——版式、光效与入场动效整体移植自 HyperMusicCover 的欢迎页
 * （[WelcomeScreen]，其上游是 HyperCeiler 的 provision 页与 Oolong 的 landing 页）。
 *
 * 本文件只做两件事，不动它的结构：
 *
 *  - 外层补一层主题底色：参考项目用圆形放大露出下面的主页；本项目 OOBE 是根界面，
 *    洞口下没有内容，补一层背景色让放大过程看起来是「被擦掉」而不是露出白底；
 *  - 圆形按钮的 [WelcomeScreen.onDone] 接 [onFinish]。
 *
 * 引导页**不再**出现「浅色 / 深色 / 跟随系统」选择器：主题跟随系统设置，由设置页负责。
 * [selectedTheme] / [onSelectTheme] 仅为对外签名兼容而保留，页内不再读取、也不再调用。
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun OobeScreen(
    rootState: RootUiState,
    selectedTheme: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    onFinish: () -> Unit,
    dynamicBackground: Boolean = true,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.background),
    ) {
        WelcomeScreen(
            dynamicBackground = dynamicBackground,
            modifier = Modifier.fillMaxSize(),
            onDone = onFinish,
        )
    }
}
