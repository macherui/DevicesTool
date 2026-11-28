package com.mahcrui.devicestool

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mahcrui.devicestool.data.LocalSettingsStore
import com.mahcrui.devicestool.data.SettingsStore
import com.mahcrui.devicestool.flash.FlasherRepository
import com.mahcrui.devicestool.flash.FlashingViewModel
import com.mahcrui.devicestool.ui.DevicesToolApp
import com.mahcrui.devicestool.ui.theme.DevicesToolTheme

/**
 * Devices Tool 入口 Activity。
 *
 * 启动流程：先注入设置存储与 [FlashingViewModel]，由 UI 层（[DevicesToolApp]）
 * 在启动时执行 root 权限检测，检测完成后进入主界面或权限引导界面。
 * [enableEdgeToEdge] 让内容延伸到状态栏 / 导航栏之后，实现全屏显示。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // ———— 崩溃自愈（第一步）：先自愈上一次的启动，再写本次的标记 ————
        // 顺序不能反：上一次的标记还在 → 说明上次启动没走完（闪退 / 被系统杀掉）→
        // 自动把「玻璃叠背景」关掉并记一条 Error（见 GlassCrashRecovery）。
        // 这条自愈与崩溃原因无关，保证「下次一定能打开」。每个进程只做一次。
        SettingsStore.beginLaunch(this)
        enableEdgeToEdge()
        setContent {
            val settingsStore = remember { SettingsStore(applicationContext) }

            // ———— 崩溃自愈（第二步）：首帧真的画完之后才清标记 ————
            // 首帧之前崩（最常见的就是首帧绘制里的 shader 编译）→ 标记留着 → 下次启动自愈。
            LaunchedEffect(Unit) {
                withFrameNanos { }
                withFrameNanos { }
                SettingsStore.finishLaunch(applicationContext)
            }

            CompositionLocalProvider(LocalSettingsStore provides settingsStore) {
                DevicesToolTheme(settings = settingsStore.settings) {
                    // 全局 DPI 等比缩放：以 392dp 屏宽为基准，所有 dp/sp 尺寸随设备
                    // 分辨率/密度等比显示（窄屏整体缩小、宽屏整体放大），钳制极值防过缩放。
                    val density = LocalDensity.current
                    val configuration = LocalConfiguration.current
                    val uiScale = (configuration.screenWidthDp / 392f).coerceIn(0.85f, 1.25f)
                    CompositionLocalProvider(
                        LocalDensity provides Density(
                            density = density.density * uiScale,
                            fontScale = density.fontScale,
                        ),
                    ) {
                        val viewModel: FlashingViewModel = viewModel {
                            FlashingViewModel(FlasherRepository(applicationContext))
                        }
                        DevicesToolApp(viewModel)
                    }
                }
            }
        }
    }
}
