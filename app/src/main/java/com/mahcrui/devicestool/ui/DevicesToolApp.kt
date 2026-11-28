package com.mahcrui.devicestool.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.mahcrui.devicestool.data.LocalSettingsStore
import com.mahcrui.devicestool.flash.FlashingViewModel
import com.mahcrui.devicestool.flash.RootUiState
import com.mahcrui.devicestool.ui.component.MiuixTextToolbarProvider
import com.mahcrui.devicestool.ui.screen.OobeScreen
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils

/**
 * 应用根 Composable：先走首次启动引导（OOBE），再根据 root 检测状态路由。
 *
 *  - 首次启动：显示 OOBE（欢迎页），完成或点圆形按钮后持久化标记；
 *  - [RootUiState.Checking]：显示加载中界面；
 *  - [RootUiState.Granted]：进入主界面（分区刷写 / 内核·Dtbo）；
 *  - [RootUiState.Denied]：显示 root 权限引导界面；
 *  - [RootUiState.Error]：同样处理（都属于「拿不到 root」）。
 *
 * 根部的 [MiuixPopupUtils.MiuixPopupHost] 是必填的一层：MIUIX 0.9.5 的 `OverlayDialog`
 * 只把对话框登记进 CompositionLocal，由宿主统一绘制；不提供宿主时弹窗全部不显示，
 * 页面会退化成一块空的窗口底色（浅色主题下就是「白屏」）。
 */
@Composable
fun DevicesToolApp(viewModel: FlashingViewModel) {
    val rootState by viewModel.rootState.collectAsState()
    val settingsStore = LocalSettingsStore.current

    // 文本选择工具条注入在**根部**：长按选词 / 拖选之后的「剪切 / 复制 / 粘贴 / 全选」
    // 全 App 共用一份 miuix 胶囊（OS4 玻璃 / OS3 实底），不再落到系统的原生
    // FloatingActionMode（那正是「复制粘贴是 Android 原生界面」的来源）。
    // 工具条画在内容之后，所以盖得住页面、覆盖层与弹窗。
    MiuixTextToolbarProvider {
        Box(Modifier.fillMaxSize()) {
            if (!settingsStore.oobeCompleted) {
                OobeScreen(
                    rootState = rootState,
                    selectedTheme = settingsStore.settings.themeMode,
                    onSelectTheme = { mode -> settingsStore.update { it.copy(themeMode = mode) } },
                    onFinish = { settingsStore.completeOobe() },
                )
            } else {
                // 不再按 root 状态决定能不能进主界面：终端 / ROM 查询 / USB 刷写（目标机侧）
                // 都不需要 root，只有「刷本机分区」需要（由 FlashingViewModel.flashBlockReason()
                // 在刷写入口处拦下并说明原因）。root 状态与 Bootloader 状态都作为普通状态传给主界面，
                // 由主页状态卡显示，不再是一个「黑屏 + 退出」的阻断页。
                MainScreen(viewModel)
            }
            // 弹窗宿主放在内容之后：它画在其余界面之上。
            MiuixPopupUtils.MiuixPopupHost()
        }
    }
}
