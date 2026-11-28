package com.machrui.devicestool.updater

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.ui.util.AppDialog
import com.machrui.devicestool.ui.util.LocalAppDialogDismiss
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 有新版本：版本号 + changelog + 「下载并安装」/「取消」。
 *
 * 外壳是任务 1 改造过的官方 [AppDialog]：OS4 下带弹性上滑进 / 出场、蒙层跟进度、
 * 跟手预测性返回；OS3 下仍是窗口对话框。按钮通过 [LocalAppDialogDismiss] 请求关闭，
 * 这样 OS4 的退场动画不会被「立即移除组合」截断。
 */
@Composable
fun UpdateNotesDialog(
    release: ReleaseInfo,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
) {
    val dismiss = LocalAppDialogDismiss.current ?: onDismiss
    AppDialog(
        show = true,
        title = stringResource(R.string.update_available_title),
        summary = stringResource(R.string.update_version_summary, release.versionName),
        onDismissRequest = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                text = release.notes.ifBlank { stringResource(R.string.update_notes_empty) },
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState()),
            )
            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    text = stringResource(R.string.update_cancel),
                    onClick = { dismiss() },
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onDownload,
                    modifier = Modifier.weight(1f),
                    enabled = release.apkUrl != null,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(stringResource(R.string.update_download_install))
                }
            }
        }
    }
}

/**
 * 下载中：LinearProgressIndicator 的**确定值**进度（未知总量时传 null → 不定长）+ 百分比。
 *
 * 关闭按钮取消下载（ApkUpdater.cancel），不是只把弹窗藏起来。
 */
@Composable
fun UpdateProgressDialog(
    release: ReleaseInfo,
    progress: Float?,
    onCancel: () -> Unit,
) {
    val dismiss = LocalAppDialogDismiss.current ?: onCancel
    AppDialog(
        show = true,
        title = stringResource(R.string.update_downloading),
        summary = stringResource(R.string.update_version_summary, release.versionName),
        onDismissRequest = onCancel,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(
                    progress = progress,
                    modifier = Modifier.weight(1f),
                    height = 4.dp,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = progress?.let { (it * 100).toInt().coerceIn(0, 100) }
                        ?.let { stringResource(R.string.update_percent, it) } ?: "",
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.height(20.dp))
            TextButton(
                text = stringResource(R.string.update_cancel_download),
                onClick = {
                    onCancel()
                    dismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 一句话结果（已是最新 / 检查失败 / 下载失败 / 需要允许安装）。 */
@Composable
fun UpdateMessageDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit,
) {
    val dismiss = LocalAppDialogDismiss.current ?: onDismiss
    AppDialog(
        show = true,
        title = title,
        onDismissRequest = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                text = message,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
            )
            Spacer(Modifier.height(20.dp))
            TextButton(
                text = stringResource(R.string.update_close),
                onClick = { dismiss() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
