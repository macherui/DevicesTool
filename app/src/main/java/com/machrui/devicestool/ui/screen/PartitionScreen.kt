package com.machrui.devicestool.ui.screen

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.flash.BackupErrorKind
import com.machrui.devicestool.flash.BackupProgress
import com.machrui.devicestool.flash.BackupResult
import com.machrui.devicestool.flash.BackupUiState
import com.machrui.devicestool.flash.FlashStep
import com.machrui.devicestool.flash.FlashUiState
import com.machrui.devicestool.flash.ImageInfo
import com.machrui.devicestool.flash.PartitionBackupArchive
import com.machrui.devicestool.ui.FlashLog
import com.machrui.devicestool.ui.component.MiuixDropdown
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.AppTabRow
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.firstCard
import com.machrui.devicestool.ui.util.nextCard
import com.machrui.devicestool.ui.util.pageColumn
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 分区页的两个分段。
 *
 * 刷写与备份共用同一份分区列表、同一个页面、同一套顶栏，只在分段里换内容：
 *  - [FLASH]：原有刷写 UI（目标分区 / 镜像 / 回读校验 / 开始刷写 / 二次确认）；
 *  - [BACKUP]：新增分区备份（多选分区 / 进度 / 保存路径）。
 */
enum class PartitionSection {
    /** 刷写（默认，保持改动前的行为）。 */
    FLASH,

    /** 备份。 */
    BACKUP,
}

/**
 * 分区页：标题「分区」，内部用官方 [AppTabRow]（OS4 玻璃分段控件 / OS3 TabRow）分「刷写」「备份」两段。
 *
 * 两个分段共用 [partitions] 与当前选中的刷写分区 [selectedPartition]：
 * 切分段不会丢掉已选分区——状态全部由调用方（MainScreen）持有，本页只读不算。
 *
 * @param initialSection 初始分段（截图测试直接指定「备份」段）
 */
@Composable
fun PartitionScreen(
    // —— 共用 ——
    partitions: List<String>,
    partitionsLoading: Boolean,
    onReloadPartitions: () -> Unit,
    bottomPadding: Dp,
    onBack: () -> Unit = {},
    onCopyLog: () -> Unit = {},
    // —— 刷写分段 ——
    flashState: FlashUiState,
    log: String,
    running: Boolean,
    selectedPartition: String,
    onSelectPartition: (String) -> Unit,
    imageUri: Uri?,
    imageInfo: ImageInfo?,
    onPickImage: () -> Unit,
    verifyAfterFlash: Boolean,
    onVerifyChange: (Boolean) -> Unit,
    onRequestFlash: () -> Unit,
    // —— 备份分段 ——
    backupState: BackupUiState,
    backupSelection: Set<String>,
    onToggleBackupPartition: (String) -> Unit,
    onSelectAllPartitions: () -> Unit,
    onClearBackupSelection: () -> Unit,
    onStartBackup: () -> Unit,
    onCancelBackup: () -> Unit,
    onCopyBackupPath: () -> Unit = {},
    onOpenBackupFolder: () -> Unit = {},
    // —— 分段 ——
    initialSection: PartitionSection = PartitionSection.FLASH,
) {
    var section by rememberSaveable { mutableStateOf(initialSection) }
    val showLog = running || log.isNotBlank() || flashState.error != null

    PageScaffold(
        title = stringResource(R.string.partition_page_title),
        subtitle = stringResource(R.string.subtitle_partition),
        extraBottomPadding = bottomPadding,
        onBack = onBack,
    ) {
        pageColumn {
            // 官方分段控件：OS4 是玻璃分段（自己带指示器滑动动画），OS3 是 TabRow。
            // 这里不叠任何自绘动画，切换只看官方组件的表现。
            AppTabRow(
                items = listOf(
                    PartitionSection.FLASH to stringResource(R.string.partition_section_flash),
                    PartitionSection.BACKUP to stringResource(R.string.partition_section_backup),
                ),
                selected = section,
                onSelect = { section = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            )

            when (section) {
                PartitionSection.FLASH -> FlashSection(
                    partitions = partitions,
                    partitionsLoading = partitionsLoading,
                    onReloadPartitions = onReloadPartitions,
                    running = running,
                    selectedPartition = selectedPartition,
                    onSelectPartition = onSelectPartition,
                    imageUri = imageUri,
                    imageInfo = imageInfo,
                    onPickImage = onPickImage,
                    verifyAfterFlash = verifyAfterFlash,
                    onVerifyChange = onVerifyChange,
                    onRequestFlash = onRequestFlash,
                )

                PartitionSection.BACKUP -> BackupSection(
                    partitions = partitions,
                    partitionsLoading = partitionsLoading,
                    onReloadPartitions = onReloadPartitions,
                    state = backupState,
                    selection = backupSelection,
                    onTogglePartition = onToggleBackupPartition,
                    onSelectAll = onSelectAllPartitions,
                    onClearSelection = onClearBackupSelection,
                    onStartBackup = onStartBackup,
                    onCancelBackup = onCancelBackup,
                    onCopyPath = onCopyBackupPath,
                    onOpenFolder = onOpenBackupFolder,
                )
            }

            if (showLog) {
                SmallTitle(text = stringResource(R.string.log_title))
                FlashLog(
                    log = log,
                    running = running,
                    step = flashState.step,
                    error = flashState.error,
                    onCopyLog = onCopyLog,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

// —————————————————————————— 刷写分段 ——————————————————————————

/** 刷写分段：目标分区 + 镜像 + 回读校验 + 开始刷写（与改动前逐项一致）。 */
@Composable
private fun FlashSection(
    partitions: List<String>,
    partitionsLoading: Boolean,
    onReloadPartitions: () -> Unit,
    running: Boolean,
    selectedPartition: String,
    onSelectPartition: (String) -> Unit,
    imageUri: Uri?,
    imageInfo: ImageInfo?,
    onPickImage: () -> Unit,
    verifyAfterFlash: Boolean,
    onVerifyChange: (Boolean) -> Unit,
    onRequestFlash: () -> Unit,
) {
    val name = selectedPartition.trim()
    val unknownPartition = name.isNotEmpty() && partitions.isNotEmpty() && name !in partitions

    SmallTitle(text = stringResource(R.string.section_partition))
    // 目标分区只有一个来源：下拉选择（不再同时放一个自由输入框）
    AppCard(modifier = Modifier.nextCard()) {
        PartitionDropdown(
            items = partitions,
            selected = name,
            loading = partitionsLoading,
            enabled = !running,
            onSelect = onSelectPartition,
            onReload = onReloadPartitions,
        )
    }
    if (unknownPartition) {
        // 官方 Card + 语义色，替代自研 WarningCard
        Card(
            modifier = Modifier.nextCard(),
            colors = CardDefaults.defaultColors(
                color = MiuixTheme.colorScheme.errorContainer,
                contentColor = MiuixTheme.colorScheme.onErrorContainer,
            ),
        ) {
            Text(
                text = stringResource(R.string.partition_unknown_warning),
                fontSize = 15.sp,
                modifier = Modifier.padding(16.dp),
            )
        }
    }

    SmallTitle(text = stringResource(R.string.section_image))
    ImageRow(
        modifier = Modifier.nextCard(),
        imageInfo = imageInfo,
        enabled = !running,
        onPick = onPickImage,
    )

    AppCard(modifier = Modifier.nextCard()) {
        VerifyToggle(
            checked = verifyAfterFlash,
            enabled = !running,
            onCheckedChange = onVerifyChange,
        )
    }

    PrimaryActionButton(
        text = stringResource(R.string.action_start_flash),
        enabled = imageUri != null && name.isNotEmpty() && !running,
        onClick = onRequestFlash,
        modifier = Modifier.nextCard(),
    )

    SafetyHintCard()
}

// —————————————————————————— 备份分段 ——————————————————————————

/** 备份分段：多选分区 + 开始 / 取消 + 进度 + 结果（路径 / 大小 / 回退原因）。 */
@Composable
private fun BackupSection(
    partitions: List<String>,
    partitionsLoading: Boolean,
    onReloadPartitions: () -> Unit,
    state: BackupUiState,
    selection: Set<String>,
    onTogglePartition: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onStartBackup: () -> Unit,
    onCancelBackup: () -> Unit,
    onCopyPath: () -> Unit,
    onOpenFolder: () -> Unit,
) {
    val running = state.running
    SmallTitle(text = stringResource(R.string.backup_section_partitions))
    AppCard(modifier = Modifier.nextCard()) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.backup_select_title),
                        style = MiuixTheme.textStyles.headline1.copy(fontWeight = FontWeight.Medium),
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = when {
                            partitionsLoading -> stringResource(R.string.partition_picker_loading)
                            partitions.isEmpty() -> stringResource(R.string.backup_no_partitions)
                            selection.isEmpty() -> stringResource(R.string.backup_selected_none)
                            // 计数与总数在调用点拼成一个参数：资源里只有一个占位符，
                            // 免得和「占位符审计」那组用例（每次只喂一个参数）打架
                            else -> stringResource(
                                R.string.backup_selected_count,
                                selection.size.toString() + " / " + partitions.size,
                            )
                        },
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                TextButton(
                    text = stringResource(R.string.backup_select_all),
                    onClick = onSelectAll,
                    enabled = !running && partitions.isNotEmpty(),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    text = stringResource(R.string.backup_clear),
                    onClick = onClearSelection,
                    enabled = !running && selection.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = stringResource(R.string.partition_picker_reload),
                    onClick = onReloadPartitions,
                    enabled = !running && !partitionsLoading,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    // 进度 / 结果 / 失败（放在长列表之前：真机上分区动辄 40+ 个，
    // 进度条与「取消」必须先看到，不能埋在列表底部）
    BackupStatusCard(
        state = state,
        running = running,
        onCancel = onCancelBackup,
        onCopyPath = onCopyPath,
        onOpenFolder = onOpenFolder,
    )

    PrimaryActionButton(
        text = stringResource(R.string.backup_action_start),
        enabled = !running && selection.isNotEmpty(),
        onClick = onStartBackup,
        modifier = Modifier.nextCard(),
    )

    // 分区多选：官方 CheckboxPreference（点哪儿都能勾），列表来自与刷写段同一份 partitions
    if (partitions.isNotEmpty()) {
        SmallTitle(text = stringResource(R.string.backup_pick_list_title))
        AppCard(modifier = Modifier.nextCard()) {
            Column(Modifier.fillMaxWidth()) {
                partitions.forEach { partition ->
                    CheckboxPreference(
                        partition,
                        selection.contains(partition),
                        { checked ->
                            // 备份进行中不允许改选择（改也没用，本次已经在按旧选择读了）
                            if (!running && checked != selection.contains(partition)) {
                                onTogglePartition(partition)
                            }
                        },
                    )
                }
            }
        }
    }

    BackupHintCard()
}

/** 备份状态卡：运行中显示确定 / 不定长进度 + 速率 + 已写入字节；结束后显示路径或失败原因。 */
@Composable
private fun BackupStatusCard(
    state: BackupUiState,
    running: Boolean,
    onCancel: () -> Unit,
    onCopyPath: () -> Unit,
    onOpenFolder: () -> Unit,
) {
    val progress = state.progress
    val result = state.result
    val error = state.error
    if (!running && result == null && error == null) return

    AppCard(modifier = Modifier.nextCard()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            when {
                running -> RunningBackupContent(progress = progress, onCancel = onCancel)
                result != null -> FinishedBackupContent(
                    result = result,
                    onCopyPath = onCopyPath,
                    onOpenFolder = onOpenFolder,
                )
                else -> FailedBackupContent(kind = error ?: BackupErrorKind.UNKNOWN, detail = state.errorDetail)
            }
        }
    }
}

@Composable
private fun RunningBackupContent(progress: BackupProgress, onCancel: () -> Unit) {
    Text(
        text = stringResource(R.string.backup_running_title),
        style = MiuixTheme.textStyles.headline1.copy(fontWeight = FontWeight.Medium),
        color = MiuixTheme.colorScheme.onSurfaceContainer,
    )
    Spacer(Modifier.height(10.dp))
    // 总量已知 → 确定进度；未知 → progress = null（官方组件的不定长动画）
    LinearProgressIndicator(
        modifier = Modifier.fillMaxWidth(),
        progress = progress.fraction,
        height = 6.dp,
    )
    Spacer(Modifier.height(10.dp))
    if (progress.partition.isNotEmpty()) {
        Text(
            text = stringResource(
                R.string.backup_progress_partition,
                progress.partition + " (" + progress.partitionIndex + "/" + progress.partitionCount + ")",
            ),
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
        )
        Spacer(Modifier.height(4.dp))
    }
    Text(
        text = if (progress.hasKnownTotal) {
            stringResource(
                R.string.backup_progress_bytes,
                PartitionBackupArchive.formatBytes(progress.bytesRead) + " / " +
                    PartitionBackupArchive.formatBytes(progress.totalBytes),
            )
        } else {
            stringResource(
                R.string.backup_progress_bytes_unknown,
                PartitionBackupArchive.formatBytes(progress.bytesRead),
            )
        },
        fontSize = 13.sp,
        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = stringResource(
            R.string.backup_progress_rate,
            PartitionBackupArchive.formatRate(progress.bytesPerSecond),
        ),
        fontSize = 13.sp,
        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
    )
    Spacer(Modifier.height(14.dp))
    TextButton(
        text = stringResource(R.string.backup_action_cancel),
        onClick = onCancel,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun FinishedBackupContent(
    result: BackupResult,
    onCopyPath: () -> Unit,
    onOpenFolder: () -> Unit,
) {
    Text(
        text = stringResource(R.string.backup_done_title),
        style = MiuixTheme.textStyles.headline1.copy(fontWeight = FontWeight.Medium),
        color = MiuixTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text = stringResource(R.string.backup_path_label),
        fontSize = 12.sp,
        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
    )
    Spacer(Modifier.height(2.dp))
    Text(
        text = result.displayPath,
        fontSize = 13.sp,
        color = MiuixTheme.colorScheme.onSurfaceContainer,
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(
            R.string.backup_done_size,
            PartitionBackupArchive.formatBytes(result.sizeBytes),
        ),
        fontSize = 13.sp,
        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
    )
    result.fallbackReason?.let { reason ->
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.backup_fallback_prefix, reason),
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.error,
        )
    }
    Spacer(Modifier.height(12.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TextButton(
            text = stringResource(R.string.backup_action_copy_path),
            onClick = onCopyPath,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            text = stringResource(R.string.backup_action_open_folder),
            onClick = onOpenFolder,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun FailedBackupContent(kind: BackupErrorKind, detail: String?) {
    val message = stringResource(
        when (kind) {
            BackupErrorKind.NO_ROOT -> R.string.backup_error_no_root
            BackupErrorKind.NO_PARTITIONS -> R.string.backup_error_no_partitions
            BackupErrorKind.INVALID_NAME -> R.string.backup_error_invalid_name
            BackupErrorKind.READ_FAILED -> R.string.backup_error_read_failed
            BackupErrorKind.WRITE_FAILED -> R.string.backup_error_write_failed
            BackupErrorKind.CANCELLED -> R.string.backup_error_cancelled
            BackupErrorKind.UNKNOWN -> R.string.backup_error_unknown
        },
    )
    Text(
        text = message,
        style = MiuixTheme.textStyles.headline1.copy(fontWeight = FontWeight.Medium),
        color = MiuixTheme.colorScheme.error,
    )
    if (!detail.isNullOrBlank()) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = detail,
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
        )
    }
}

/** 备份说明卡：告诉用户 zip 里是什么、能不能刷回去、怎么校验。 */
@Composable
private fun BackupHintCard() {
    AppCard(modifier = Modifier.nextCard()) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.backup_hint_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurfaceContainer,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.backup_hint_body),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }
    }
}

// —————————————————————————— 共用小组件 ——————————————————————————

/** 分区下拉：复用公共下拉组件 [MiuixDropdown]（与 ROM 查询页同一份实现）。 */
@Composable
private fun PartitionDropdown(
    items: List<String>,
    selected: String,
    loading: Boolean,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    onReload: () -> Unit,
) {
    val title = stringResource(R.string.partition_field_label)
    val summary = when {
        loading -> stringResource(R.string.partition_picker_loading)
        selected.isNotEmpty() -> selected
        items.isEmpty() -> stringResource(R.string.partition_picker_empty)
        else -> stringResource(R.string.partition_picker_none)
    }
    val reloadAction: @Composable () -> Unit = {
        TextButton(
            text = stringResource(R.string.partition_picker_reload),
            onClick = onReload,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
        )
    }
    MiuixDropdown(
        title = title,
        summary = summary,
        items = items,
        selectedIndex = items.indexOf(selected),
        enabled = enabled,
        onSelect = onSelect,
        bottomAction = reloadAction,
    )
}

/** 镜像选择行：整行可点，展示文件名与大小，右侧为动作提示。 */
@Composable
private fun ImageRow(
    imageInfo: ImageInfo?,
    enabled: Boolean,
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 22.5.dp,
        onClick = { if (enabled) onPick() },
        showIndication = enabled,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = imageInfo?.name?.takeIf { it.isNotEmpty() }
                        ?: stringResource(R.string.image_unset),
                    color = if (imageInfo != null) {
                        MiuixTheme.colorScheme.onSurfaceContainer
                    } else {
                        MiuixTheme.colorScheme.onSurfaceContainerVariant
                    },
                )
                imageInfo?.readableSize?.let { size ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = size,
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(
                    if (imageInfo != null) R.string.action_change else R.string.action_choose,
                ),
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.primary,
            )
        }
    }
}

/** 「刷写后校验」开关（官方 SwitchPreference）。 */
@Composable
private fun VerifyToggle(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    SwitchPreference(
        checked = checked,
        onCheckedChange = onCheckedChange,
        title = stringResource(R.string.verify_after_flash),
        summary = stringResource(R.string.verify_after_flash_summary),
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        enabled = enabled,
    )
}

/** 主行动按钮：整宽、加高，视觉上明显高于次级操作。 */
@Composable
private fun PrimaryActionButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp),
        enabled = enabled,
        colors = ButtonDefaults.buttonColorsPrimary(),
    ) {
        Text(text, fontSize = 16.sp)
    }
}

/** 分区页的安全提示卡（低强调，用于提醒高风险操作的注意事项）。 */
@Composable
private fun SafetyHintCard() {
    AppCard(modifier = Modifier.nextCard()) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.hint_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurfaceContainer,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.hint_body),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }
    }
}
