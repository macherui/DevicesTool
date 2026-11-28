package com.machrui.devicestool.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.logging.LogEntry
import com.machrui.devicestool.logging.LogLevel
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.AppDialog
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.firstCard
import com.machrui.devicestool.ui.util.nextCard
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 警告色：MIUIX 的 error 是红色（给 Error 用），Warn 单独取一个橙色。 */
private val WarnOrange = Color(0xFFFF8A00)

/**
 * 全屏日志页（设置页「查看日志」的入口）。
 *
 * 三块内容：
 *  1. **顶部**官方 ArrowPreference：显示当前级别，点开用 [AppDialog] + 单选列表切换；
 *  2. **中间**日志列表：等宽字体、按级别着色（Error 红 / Warn 橙 / 其余 onSurface），可滚动；
 *  3. **底部**固定两个按钮「复制全部」「清空」；页面末尾另有一个「关闭」按钮（顶栏返回同样退出）。
 *
 * 关闭页面**不会**清日志：日志属于 [AppLog] 单例，退出再进来还在。
 *
 * 级别本身由 settings 持有（AppSettings.logLevel → SettingsStore → AppLog.setLevel），
 * 本页只负责「显示当前值 + 把用户的选择回调出去」，不自己存状态。
 *
 * @param level 当前日志级别（来自设置）
 * @param onLevelChange 用户选了新级别；调用方负责写回设置（SettingsStore 会同步给 AppLog）
 * @param onBack 退出本页
 * @param onMessage 用顶部 Snackbar 报一条结果（复制成功 / 已清空）
 */
@Composable
fun LogScreen(
    level: LogLevel,
    onLevelChange: (LogLevel) -> Unit,
    onBack: () -> Unit,
    onMessage: (String) -> Unit = {},
    bottomPadding: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showLevelDialog by remember { mutableStateOf(false) }
    var entries by remember { mutableStateOf(AppLog.snapshot()) }

    // AppLog 是普通对象（没有 Compose State），日志又是 IO / su 线程写的：
    // 页面可见期间轮询一次快照就够（400ms，人眼不可感知，也不会让列表抖）。
    LaunchedEffect(Unit) {
        while (true) {
            entries = AppLog.snapshot()
            delay(400)
        }
    }

    fun copyAll() {
        val text = AppLog.dump()
        if (text.isEmpty()) {
            onMessage(context.getString(R.string.log_copy_empty))
            return
        }
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        manager?.setPrimaryClip(ClipData.newPlainText("Devices Tool log", text))
        onMessage(context.getString(R.string.log_copied))
    }

    Box(modifier.fillMaxSize()) {
        PageScaffold(
            title = stringResource(R.string.log_page_title),
            subtitle = stringResource(R.string.log_subtitle),
            // 底部固定按钮是浮在内容之上的，列表末尾多留一块，最后一行不会被盖住
            extraBottomPadding = bottomPadding + 76.dp,
            onBack = onBack,
        ) {
            item(key = "log-level") {
                Column(Modifier.fillMaxWidth()) {
                    AppCard(modifier = Modifier.firstCard()) {
                        ArrowPreference(
                            title = stringResource(R.string.log_level),
                            summary = stringResource(R.string.log_level_summary, levelLabel(level)),
                            onClick = { showLevelDialog = true },
                            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                    // 单选列表：弹窗写在同一个 item 里，跟随「级别行」一起在组合里
                    if (showLevelDialog) {
                        AppDialog(
                            show = true,
                            title = stringResource(R.string.log_level_dialog_title),
                            onDismissRequest = { showLevelDialog = false },
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                LogLevel.entries.forEach { candidate ->
                                    LogLevelRow(
                                        label = levelLabel(candidate),
                                        selected = candidate == level,
                                        onClick = {
                                            onLevelChange(candidate)
                                            showLevelDialog = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (entries.isEmpty()) {
                item(key = "log-empty") {
                    AppCard(modifier = Modifier.nextCard()) {
                        Text(
                            text = stringResource(R.string.log_page_empty),
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                        )
                    }
                }
            } else {
                item(key = "log-count") {
                    Text(
                        text = stringResource(R.string.log_count, entries.size),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                items(count = entries.size, key = { index -> "log-" + index }) { index ->
                    // 快照按「旧 → 新」排（与 logcat 一致，滚到底看最新的）；getOrNull 兜住
                    // 「轮询正好把列表缩短了」的那一帧，不让 LazyColumn 越界
                    entries.getOrNull(index)?.let { entry -> LogLine(entry) }
                }
            }

            // 页面内「关闭」：与顶栏返回等效，退出不清日志
            item(key = "log-close") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(top = 12.dp, bottom = 4.dp),
                ) {
                    TextButton(
                        text = stringResource(R.string.log_close),
                        onClick = onBack,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(R.string.log_close_summary),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }

        // 底部固定按钮（浮在列表之上，不随滚动走）
        AppCard(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp + bottomPadding),
            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = { copyAll() },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(stringResource(R.string.log_copy_all))
                }
                TextButton(
                    text = stringResource(R.string.log_clear),
                    onClick = {
                        AppLog.clear()
                        entries = AppLog.snapshot()
                        onMessage(context.getString(R.string.log_cleared))
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** 一条日志：等宽字体 + 级别着色（Error 红 / Warn 橙 / 其余 onSurface）。 */
@Composable
private fun LogLine(entry: LogEntry) {
    Text(
        text = entry.line(),
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        color = when (entry.level) {
            LogLevel.Error -> MiuixTheme.colorScheme.error
            LogLevel.Warn -> WarnOrange
            else -> MiuixTheme.colorScheme.onSurface
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
    )
}

/** 级别单选列表里的一行：选中项用主题色 + 勾。 */
@Composable
private fun LogLevelRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceContainer,
        )
        Spacer(Modifier.width(8.dp))
        if (selected) {
            Text(text = "✓", fontSize = 15.sp, color = MiuixTheme.colorScheme.primary)
        }
    }
}

/** 级别 → 文案。 */
@Composable
private fun levelLabel(level: LogLevel): String = stringResource(
    when (level) {
        LogLevel.Off -> R.string.log_level_off
        LogLevel.Error -> R.string.log_level_error
        LogLevel.Warn -> R.string.log_level_warn
        LogLevel.Info -> R.string.log_level_info
        LogLevel.Debug -> R.string.log_level_debug
        LogLevel.Verbose -> R.string.log_level_verbose
    },
)
