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
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
import top.yukonga.miuix.kmp.basic.TextField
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
 * 备份列表的「过滤后视图」（**纯数据 + 纯函数，无 Android / Compose 依赖**）。
 *
 * @property visible 过滤后仍然显示的分区（顺序与入参一致，空查询 = 原样全量）
 * @property selection 已勾选集合（**原样带过来：过滤只影响显示，永远不改它**）
 * @property selectableForAll 「全选（当前 N 项）」会并入的分区 = 当前可见里还没勾的那些
 */
data class BackupPartitionView(
    val visible: List<String>,
    val selection: Set<String>,
    val selectableForAll: List<String>,
) {
    /** 当前显示几个（「全选（当前 N 项）」里的 N）。 */
    val visibleCount: Int get() = visible.size

    /** 过滤后没有任何分区（页面显示「没有匹配的分区」）。 */
    val isEmpty: Boolean get() = visible.isEmpty()
}

/**
 * 备份分区列表的搜索（纯逻辑，单测直接打这几个函数）。
 *
 * 三条约定，也是这组用例的断言点：
 *  1. **忽略大小写**的子串匹配（system 能搜到 system_a / SYSTEM_B）；
 *  2. **空查询 = 不过滤**（返回原列表，顺序不变）；
 *  3. **过滤不改变已选集合**——[view] 把 selection 原样带出，
 *     所以「搜 vendor 时勾的 system_a」在清空搜索后仍然是勾着的；
 *     「全选」只并入 [BackupPartitionView.selectableForAll]（当前可见且未勾选的）。
 */
object PartitionSearch {

    /** 过滤：空查询原样返回，否则按忽略大小写的子串匹配。 */
    fun filter(partitions: List<String>, query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return partitions
        return partitions.filter { it.contains(trimmed, ignoreCase = true) }
    }

    /** 过滤 + 算出「全选」的候选（当前可见且尚未勾选的分区）。 */
    fun view(partitions: List<String>, query: String, selection: Set<String>): BackupPartitionView {
        val visible = filter(partitions, query)
        return BackupPartitionView(
            visible = visible,
            selection = selection,
            selectableForAll = visible.filterNot { selection.contains(it) },
        )
    }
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
    /** 备份列表搜索框的初值（截图 / 单测用；生产为空串）。 */
    initialSearchQuery: String = "",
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
                    initialSearchQuery = initialSearchQuery,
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
    initialSearchQuery: String = "",
) {
    val running = state.running
    // ———— v2.7：搜索框只影响显示 ————
    // TextFieldState 由本段自己持有：切到「刷写」再切回来，搜索条件随之清空；
    // 已勾选集合由调用方（MainScreen）持有，过滤永远不碰它。
    val searchState = rememberTextFieldState(initialSearchQuery)
    val query = searchState.text.toString()
    val view = PartitionSearch.view(partitions, query, selection)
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
                // 文案把作用范围写出来：只作用于「当前过滤结果」里的 N 项
                TextButton(
                    text = stringResource(R.string.backup_select_all_filtered, view.visibleCount),
                    onClick = {
                        if (query.isBlank()) {
                            // 没有过滤条件：还是原来那条路（一次性把整份分区列表并入已选集合）
                            onSelectAll()
                        } else {
                            // 有过滤条件：只补「当前可见且未勾选」的那些，已选的其它分区不受影响
                            view.selectableForAll.forEach(onTogglePartition)
                        }
                    },
                    enabled = !running && view.visibleCount > 0,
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

    // 分区多选：官方 CheckboxPreference（点哪儿都能勾），列表来自与刷写段同一份 partitions。
    // v2.7：搜索框和列表放在同一张卡里——整页是 pageColumn 里的单个 item，
    // 所以搜索框天然跟着列表一起滚，不会被固定在顶部压住内容。
    if (partitions.isNotEmpty()) {
        SmallTitle(text = stringResource(R.string.backup_pick_list_title))
        AppCard(modifier = Modifier.nextCard().testTag(BACKUP_LIST_CARD_TAG)) {
            Column(Modifier.fillMaxWidth()) {
                // 搜索框：输入即过滤（忽略大小写）；有内容时右侧出现「清除」
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextField(
                        state = searchState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        enabled = !running,
                        label = stringResource(R.string.backup_search_hint),
                        useLabelAsPlaceholder = true,
                        modifier = Modifier.weight(1f),
                    )
                    if (query.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            text = stringResource(R.string.backup_search_clear),
                            onClick = { searchState.edit { replace(0, length, "") } },
                            enabled = !running,
                        )
                    }
                }
                if (query.isNotBlank()) {
                    Text(
                        // 计数与总数在调用点拼成一个参数（资源里只留一个占位符，
                        // 与 backup_selected_count 同一套写法，见 RomLoginErrorTextTest 的约定）
                        text = stringResource(
                            R.string.backup_search_count,
                            view.visibleCount.toString() + " / " + partitions.size,
                        ),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 6.dp),
                    )
                }
                if (view.isEmpty) {
                    // 过滤后一个都不剩：明确说「没有匹配的分区」，不留一片空白
                    Text(
                        text = stringResource(R.string.backup_search_empty),
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    view.visible.forEach { partition ->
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

/** 备份分区列表卡（搜索框 + 勾选列表）的 testTag：截图测试先滚到它再单独截图。 */
internal const val BACKUP_LIST_CARD_TAG: String = "partition-backup-list-card"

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
