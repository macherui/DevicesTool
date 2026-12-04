package com.machrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.machrui.devicestool.flash.BackupErrorKind
import com.machrui.devicestool.flash.BackupProgress
import com.machrui.devicestool.flash.BackupResult
import com.machrui.devicestool.flash.BackupUiState
import com.machrui.devicestool.flash.FlashUiState
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 分区页（刷写 / 备份两个分段）与 AK3 内核页的截图测试。
 *
 * 与其它截图用例一样：Robolectric 在 JVM 上真实渲染 Compose 并导出 PNG 到 app/build/screenshots/。
 * 备份状态全部由参数喂进去，所以「备份中（含进度）」「备份完成」「备份失败」都不需要 root、
 * 也不需要真的读分区。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class PartitionBackupScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    /** 不推进时钟直接拍（配合 mainClock.autoAdvance = false 拍中间帧）。 */
    private fun captureNow(name: String) {
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  mid " + bitmap.width + "x" + bitmap.height)
    }

    /** 只截一张卡（先滚到它）：搜索框与过滤结果都在「勾选要备份的分区」那张卡里。 */
    private fun captureNode(tag: String, name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val node = composeRule.onNodeWithTag(tag)
        node.performScrollTo()
        composeRule.waitForIdle()
        val bitmap = node.captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    /** 真机形态的分区表（a/b 槽位成对、20 个）：搜索要在它上面筛出结果。 */
    private fun manyPartitions(): List<String> = listOf(
        "boot_a", "boot_b",
        "dtbo_a", "dtbo_b",
        "init_boot_a", "init_boot_b",
        "vendor_boot_a", "vendor_boot_b",
        "system_a", "system_b",
        "system_ext_a", "system_ext_b",
        "vendor_a", "vendor_b",
        "product_a", "product_b",
        "super", "userdata", "metadata", "persist",
    )

    private fun partitions(): List<String> = listOf(
        "boot",
        "dtbo",
        "init_boot",
        "vendor_boot",
        "super",
        "system",
        "vendor",
        "product",
    )

    /** 分区页「刷写」段（默认分段，与改动前的分区页一致）。 */
    @Test
    fun partitionFlashSection() {
        composeRule.setContent {
            DevicesToolTheme {
                PartitionScreen(
                    partitions = partitions(),
                    partitionsLoading = false,
                    onReloadPartitions = {},
                    bottomPadding = 0.dp,
                    flashState = FlashUiState(),
                    log = "",
                    running = false,
                    selectedPartition = "boot",
                    onSelectPartition = {},
                    imageUri = null,
                    imageInfo = null,
                    onPickImage = {},
                    verifyAfterFlash = true,
                    onVerifyChange = {},
                    onRequestFlash = {},
                    backupState = BackupUiState(),
                    backupSelection = emptySet(),
                    onToggleBackupPartition = {},
                    onSelectAllPartitions = {},
                    onClearBackupSelection = {},
                    onStartBackup = {},
                    onCancelBackup = {},
                    initialSection = PartitionSection.FLASH,
                )
            }
        }
        capture("70-partition-flash")
    }

    /** 分区页「备份」段：已勾选分区、还没有开始。 */
    @Test
    fun partitionBackupSectionIdle() {
        composeRule.setContent {
            DevicesToolTheme {
                PartitionScreen(
                    partitions = partitions(),
                    partitionsLoading = false,
                    onReloadPartitions = {},
                    bottomPadding = 0.dp,
                    flashState = FlashUiState(),
                    log = "",
                    running = false,
                    selectedPartition = "boot",
                    onSelectPartition = {},
                    imageUri = null,
                    imageInfo = null,
                    onPickImage = {},
                    verifyAfterFlash = true,
                    onVerifyChange = {},
                    onRequestFlash = {},
                    backupState = BackupUiState(),
                    backupSelection = setOf("boot", "dtbo"),
                    onToggleBackupPartition = {},
                    onSelectAllPartitions = {},
                    onClearBackupSelection = {},
                    onStartBackup = {},
                    onCancelBackup = {},
                    initialSection = PartitionSection.BACKUP,
                )
            }
        }
        capture("71-partition-backup-select")
    }

    /** 分区页「备份」段：备份中——确定进度条 + 当前分区 + 已写入字节 + 速率 + 取消。 */
    @Test
    fun partitionBackupSectionProgress() {
        val progress = BackupProgress(
            partition = "super",
            partitionIndex = 2,
            partitionCount = 3,
            bytesRead = 1_342_177_280L,
            totalBytes = 3_221_225_472L,
            bytesPerSecond = 86_507_520L,
        )
        composeRule.setContent {
            DevicesToolTheme {
                PartitionScreen(
                    partitions = partitions(),
                    partitionsLoading = false,
                    onReloadPartitions = {},
                    bottomPadding = 0.dp,
                    flashState = FlashUiState(),
                    log = "[backup] boot -> /dev/block/by-name/boot (96.0 MB)\n" +
                        "[backup] 目标目录可写：/sdcard/DevicesTool/Backups\n" +
                        "[backup] 已写入 1.25 GB",
                    running = true,
                    selectedPartition = "boot",
                    onSelectPartition = {},
                    imageUri = null,
                    imageInfo = null,
                    onPickImage = {},
                    verifyAfterFlash = true,
                    onVerifyChange = {},
                    onRequestFlash = {},
                    backupState = BackupUiState(running = true, progress = progress),
                    backupSelection = setOf("boot", "dtbo", "super"),
                    onToggleBackupPartition = {},
                    onSelectAllPartitions = {},
                    onClearBackupSelection = {},
                    onStartBackup = {},
                    onCancelBackup = {},
                    initialSection = PartitionSection.BACKUP,
                )
            }
        }
        capture("72-partition-backup-progress")
    }

    /** 分区页「备份」段：完成后——实际保存路径 + 大小 + 复制路径 / 打开所在目录。 */
    @Test
    fun partitionBackupSectionDone() {
        val result = BackupResult(
            file = File("/sdcard/DevicesTool/Backups/DevicesTool-backup-20250102-030405.zip"),
            displayPath = "/sdcard/DevicesTool/Backups/DevicesTool-backup-20250102-030405.zip",
            sizeBytes = 1_073_741_824L,
            fallbackReason = null,
            entries = emptyList(),
        )
        composeRule.setContent {
            DevicesToolTheme {
                PartitionScreen(
                    partitions = partitions(),
                    partitionsLoading = false,
                    onReloadPartitions = {},
                    bottomPadding = 0.dp,
                    flashState = FlashUiState(),
                    log = "",
                    running = false,
                    selectedPartition = "boot",
                    onSelectPartition = {},
                    imageUri = null,
                    imageInfo = null,
                    onPickImage = {},
                    verifyAfterFlash = true,
                    onVerifyChange = {},
                    onRequestFlash = {},
                    backupState = BackupUiState(
                        running = false,
                        result = result,
                        progress = BackupProgress(
                            bytesRead = result.sizeBytes,
                            totalBytes = result.sizeBytes,
                        ),
                    ),
                    backupSelection = setOf("boot", "dtbo"),
                    onToggleBackupPartition = {},
                    onSelectAllPartitions = {},
                    onClearBackupSelection = {},
                    onStartBackup = {},
                    onCancelBackup = {},
                    initialSection = PartitionSection.BACKUP,
                )
            }
        }
        capture("73-partition-backup-done")
    }

    /** 分区页「备份」段：失败原因（无 root）。 */
    @Test
    fun partitionBackupSectionError() {
        composeRule.setContent {
            DevicesToolTheme {
                PartitionScreen(
                    partitions = partitions(),
                    partitionsLoading = false,
                    onReloadPartitions = {},
                    bottomPadding = 0.dp,
                    flashState = FlashUiState(),
                    log = "",
                    running = false,
                    selectedPartition = "boot",
                    onSelectPartition = {},
                    imageUri = null,
                    imageInfo = null,
                    onPickImage = {},
                    verifyAfterFlash = true,
                    onVerifyChange = {},
                    onRequestFlash = {},
                    backupState = BackupUiState(
                        error = BackupErrorKind.NO_ROOT,
                        errorDetail = "没有 root 权限，读不到 /dev/block/by-name",
                    ),
                    backupSelection = setOf("boot"),
                    onToggleBackupPartition = {},
                    onSelectAllPartitions = {},
                    onClearBackupSelection = {},
                    onStartBackup = {},
                    onCancelBackup = {},
                    initialSection = PartitionSection.BACKUP,
                )
            }
        }
        capture("74-partition-backup-error")
    }

    /**
     * 分区页「备份」段：搜索框里有内容 + 过滤结果（v2.7）。
     *
     * 输入 system 之后只剩 system_*（4 项），计数行写「4 of 20 partitions」；
     * 已勾选集合里的 vendor_a 仍勾着（只是被过滤掉了）——过滤只影响显示。
     */
    @Test
    fun partitionBackupSectionSearchFilter() {
        composeRule.setContent {
            DevicesToolTheme {
                PartitionScreen(
                    partitions = manyPartitions(),
                    partitionsLoading = false,
                    onReloadPartitions = {},
                    bottomPadding = 0.dp,
                    flashState = FlashUiState(),
                    log = "",
                    running = false,
                    selectedPartition = "boot_a",
                    onSelectPartition = {},
                    imageUri = null,
                    imageInfo = null,
                    onPickImage = {},
                    verifyAfterFlash = true,
                    onVerifyChange = {},
                    onRequestFlash = {},
                    backupState = BackupUiState(),
                    backupSelection = setOf("system_a", "vendor_a"),
                    onToggleBackupPartition = {},
                    onSelectAllPartitions = {},
                    onClearBackupSelection = {},
                    onStartBackup = {},
                    onCancelBackup = {},
                    initialSection = PartitionSection.BACKUP,
                    initialSearchQuery = "system",
                )
            }
        }
        composeRule.onNodeWithText("4 / 20 partitions").assertExists()
        composeRule.onNodeWithText("system_a").assertExists()
        composeRule.onNodeWithText("vendor_a").assertDoesNotExist()
        captureNode(BACKUP_LIST_CARD_TAG, "77-partition-backup-search")
    }

    /** 分区页「备份」段：搜索没有匹配 → 列表位置显示「没有匹配的分区」，不清空勾选。 */
    @Test
    fun partitionBackupSectionSearchNoMatch() {
        composeRule.setContent {
            DevicesToolTheme {
                PartitionScreen(
                    partitions = manyPartitions(),
                    partitionsLoading = false,
                    onReloadPartitions = {},
                    bottomPadding = 0.dp,
                    flashState = FlashUiState(),
                    log = "",
                    running = false,
                    selectedPartition = "boot_a",
                    onSelectPartition = {},
                    imageUri = null,
                    imageInfo = null,
                    onPickImage = {},
                    verifyAfterFlash = true,
                    onVerifyChange = {},
                    onRequestFlash = {},
                    backupState = BackupUiState(),
                    backupSelection = setOf("system_a"),
                    onToggleBackupPartition = {},
                    onSelectAllPartitions = {},
                    onClearBackupSelection = {},
                    onStartBackup = {},
                    onCancelBackup = {},
                    initialSection = PartitionSection.BACKUP,
                    initialSearchQuery = "zzz",
                )
            }
        }
        composeRule.onNodeWithText("No matching partition").assertExists()
        composeRule.onNodeWithText("0 / 20 partitions").assertExists()
        captureNode(BACKUP_LIST_CARD_TAG, "78-partition-backup-search-empty")
    }

    /** AK3 内核页：选中了非 zip → 页面给出「请选择 AnyKernel3 的 .zip 压缩包，镜像刷写请用分区刷写」。 */
    @Test
    fun ak3KernelRejectsNonZip() {
        composeRule.setContent {
            DevicesToolTheme {
                Ak3KernelScreen(
                    log = "",
                    running = false,
                    flashState = FlashUiState(),
                    bottomPadding = 0.dp,
                    archiveInfo = null,
                    rejected = true,
                )
            }
        }
        capture("75-ak3-kernel-reject")
    }

    /** 备份段（不含搜索状态）：给下面两条用例复用。 */
    @Composable
    private fun BackupPage(
        selection: Set<String> = setOf("system_a", "vendor_a"),
        onToggle: (String) -> Unit = {},
    ) {
        DevicesToolTheme {
            PartitionScreen(
                partitions = manyPartitions(),
                partitionsLoading = false,
                onReloadPartitions = {},
                bottomPadding = 0.dp,
                flashState = FlashUiState(),
                log = "",
                running = false,
                selectedPartition = "boot_a",
                onSelectPartition = {},
                imageUri = null,
                imageInfo = null,
                onPickImage = {},
                verifyAfterFlash = true,
                onVerifyChange = {},
                onRequestFlash = {},
                backupState = BackupUiState(),
                backupSelection = selection,
                onToggleBackupPartition = onToggle,
                onSelectAllPartitions = {},
                onClearBackupSelection = {},
                onStartBackup = {},
                onCancelBackup = {},
                initialSection = PartitionSection.BACKUP,
            )
        }
    }

    /**
     * 第 8 条：官方搜索浮层（GlassSearchOverlay）展开 / 输入过滤 / 收起。
     *
     * 收起靠点搜索栏右端的官方关闭图标（closeIcon）。
     */
    @Test
    fun backupSearchOverlayExpandFilterAndCollapse() {
        composeRule.setContent { BackupPage() }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        // 收起态的入口：点一下展开官方浮层
        composeRule.onAllNodesWithText("Search partitions").onFirst().performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(120)
        captureNow("79-backup-search-overlay-expand-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("80-backup-search-overlay-expanded")
        // 输入即过滤：浮层里只剩 system_*（4 项），计数行「4 / 20 partitions」
        composeRule.onNode(hasSetTextAction()).performTextInput("system")
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.waitForIdle()
        captureNow("81-backup-search-overlay-filtered")
        // 收起：点搜索栏右端的关闭图标
        val field = composeRule.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        composeRule.onRoot().performTouchInput {
            click(Offset(field.right + 48f, field.center.y))
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(120)
        captureNow("82-backup-search-overlay-collapse-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("83-backup-search-overlay-collapsed")
        composeRule.mainClock.autoAdvance = true
    }

    /** 收起态下官方浮层不能挡住卡片：勾选分区仍然生效。 */
    @Test
    fun collapsedSearchOverlayDoesNotBlockTheCard() {
        val toggled = mutableListOf<String>()
        composeRule.setContent { BackupPage(selection = emptySet(), onToggle = { toggled += it }) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("boot_a").performClick()
        composeRule.waitForIdle()
        assertEquals("收起态下勾选分区应当仍然生效", listOf("boot_a"), toggled)
    }
}
