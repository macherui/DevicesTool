package com.machrui.devicestool.ui.screen

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.flash.FlashScriptUiState
import com.machrui.devicestool.flash.ScriptTarget
import com.machrui.devicestool.flash.UsbFastbootClient
import com.machrui.devicestool.ui.component.MiuixDropdown
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import com.machrui.devicestool.ui.util.AppCard
import top.yukonga.miuix.kmp.basic.SmallTitle
import com.machrui.devicestool.ui.util.firstCard
import com.machrui.devicestool.ui.util.nextCard
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.pageColumn
import com.machrui.devicestool.ui.component.InfoRow
import com.machrui.devicestool.ui.component.RowDivider
import com.machrui.devicestool.ui.SectionLabel
import com.machrui.devicestool.ui.component.SettingRow
import com.machrui.devicestool.ui.component.GroupCard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * USB 线刷（C-to-C）：本机作为 USB Host，直连处于 bootloader 模式的目标机，
 * 以 fastboot 协议刷写分区。无需 PC，无需 adb / fastboot 二进制。
 *
 * v2.4 起这一页还提供「刷机脚本」两件事（对应目标机刷机脚本那套能力）：
 *  - **刷机脚本**：选一个 `.sh`，点「执行脚本」以 root 身份执行，输出逐行回显；
 *  - **生成刷机脚本**：选一个放 `*.img` 的目录，按目标机分区表生成 `flash_auto.sh`
 *    （跳过 `mi_` / 清数据 / 切换槽位 / 重启可选，「目标」可选本机 dd 或 fastboot 另一台机），
 *    生成后显示保存路径，并可一键「执行刚生成的脚本」。
 *
 * 页面只用现成组件（[AppCard] / 官方 [Button] / [SwitchPreference] / [MiuixDropdown]），
 * 不新增任何手写动画。
 */
@Composable
fun FastbootScreen(
    onBack: () -> Unit,
    onPickImage: () -> Unit,
    imageUri: android.net.Uri?,
    imageName: String?,
    bottomPadding: androidx.compose.ui.unit.Dp = 0.dp,
    /**
     * 是否轮询 USB 上的目标机。
     *
     * 界面上永远是 true；截图测试里关掉——那边没有真机，`while (true) { delay(1s) }`
     * 的轮询会一直占着测试时钟，页面就没法等 idle。
     */
    usbPollingEnabled: Boolean = true,
    // —— 刷机脚本（v2.4）：执行 .sh / 按目录里的镜像生成 flash_auto.sh ——
    scriptState: FlashScriptUiState = FlashScriptUiState(),
    onPickScript: () -> Unit = {},
    onRunScript: () -> Unit = {},
    onRunGenerated: () -> Unit = {},
    onClearScriptLog: () -> Unit = {},
    onPickImageDirectory: () -> Unit = {},
    onToggleSkipMi: () -> Unit = {},
    onToggleEraseData: () -> Unit = {},
    onSlotChange: (String?) -> Unit = {},
    onToggleReboot: () -> Unit = {},
    onTargetChange: (ScriptTarget) -> Unit = {},
    onGenerateScript: () -> Unit = {},
) {
    val context = LocalContext.current
    val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    // 厂商判断：仅小米系机型（Xiaomi / Redmi / POCO）开放 C-to-C 线刷
    val isXiaomi = remember { com.machrui.devicestool.flash.DeviceCompatibility.isXiaomiFamily() }

    var device by remember { mutableStateOf<UsbDevice?>(null) }
    var hasPermission by remember { mutableStateOf(false) }
    var deviceInfo by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var log by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    // 分区名输入框迁到 MIUIX 的状态版 TextField（String 版已废弃）：文本与插入点都在 state 里
    val partitionState = rememberTextFieldState()
    val partition = partitionState.text.toString()

    // 刷机脚本的两个下拉：槽位（不切换 / a / b）与目标（本机 dd / fastboot 另一台机）。
    // 选项文本在这里取好，onSelect 里只做「文本 → 值」的映射（Composable 调用不能进 lambda）。
    val slotA = stringResource(R.string.fastboot_gen_slot_a)
    val slotB = stringResource(R.string.fastboot_gen_slot_b)
    val slotItems = listOf(stringResource(R.string.fastboot_gen_slot_none), slotA, slotB)
    val slotIndex = when (scriptState.options.slot) {
        "a" -> 1
        "b" -> 2
        else -> 0
    }
    val slotSummary = slotItems[slotIndex]
    val targetFastboot = stringResource(R.string.fastboot_script_target_fastboot)
    val targetItems = listOf(stringResource(R.string.fastboot_script_target_local), targetFastboot)
    val targetIndex = if (scriptState.options.target == ScriptTarget.FASTBOOT) 1 else 0

    // 轮询目标设备（插入 C2C 线、目标机进 bootloader 后出现）
    LaunchedEffect(usbPollingEnabled) {
        if (!usbPollingEnabled) return@LaunchedEffect
        while (true) {
            val found = usbManager.deviceList.values.firstOrNull { UsbFastbootClient.isFastbootDevice(it) }
            device = found
            hasPermission = found != null && usbManager.hasPermission(found)
            delay(1_000)
        }
    }

    // 有权限时读取目标机信息
    LaunchedEffect(device, hasPermission) {
        val d = device ?: return@LaunchedEffect
        if (!hasPermission) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val client = UsbFastbootClient.open(usbManager, d) ?: return@withContext
            runCatching {
                deviceInfo = listOf(
                    "product" to (client.getVar("product").ifBlank { "unknown" }),
                    "serialno" to (client.getVar("serialno").ifBlank { "unknown" }),
                    "max-download-size" to (client.getVar("max-download-size").ifBlank { "unknown" }),
                    "current-slot" to (client.getVar("current-slot").ifBlank { "n/a" }),
                )
            }
            client.close()
        }
    }

    fun appendLog(line: String) {
        log = log + line + "\n"
    }

    fun startFlash() {
        val d = device ?: return
        val uri = imageUri ?: return
        if (partition.isBlank() || running) return
        running = true
        appendLog("> fastboot flash ${partition.trim()} ($imageName)")
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            val client = UsbFastbootClient.open(usbManager, d)
            if (client == null) {
                appendLog("!! 无法打开 USB 设备")
                running = false
                return@launch
            }
            try {
                val maxSize = client.getVar("max-download-size")
                    .removePrefix("0x").toLongOrNull(16) ?: -1L
                val resolver = context.contentResolver
                val size = withContext(Dispatchers.IO) {
                    resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                }
                if (size <= 0) throw UsbFastbootClient.FastbootException("无法读取镜像文件")
                if (maxSize in 1 until size) {
                    throw UsbFastbootClient.FastbootException(
                        "镜像 $size B 超过目标机单次下载上限 $maxSize B",
                    )
                }
                resolver.openInputStream(uri)?.use { stream ->
                    withContext(Dispatchers.Main) {
                        appendLog(">> download $size B")
                    }
                    client.flashFromStream(stream, size, partition.trim()) { written, total ->
                        if (written % (4L * 1024 * 1024) == 0L || written == total) {
                            appendLog("   $written / $total")
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    appendLog("== 刷写完成 ==")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    appendLog("!! ${e.message}")
                }
            } finally {
                client.close()
                kotlinx.coroutines.withContext(Dispatchers.Main) { running = false }
            }
        }
    }

    PageScaffold(
        title = stringResource(R.string.fastboot_title),
        subtitle = stringResource(R.string.fastboot_subtitle),
        extraBottomPadding = bottomPadding,
        onBack = onBack,
    ) {
        pageColumn {
        // 厂商判断：非小米机型禁用线刷
        if (!isXiaomi) {
            // 官方 Card + 语义色，替代自研 WarningCard
            // 页面首块：firstCard() 四边 12dp，与其它页面的首块留白对齐
            Card(
                modifier = Modifier.firstCard(),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.errorContainer,
                    contentColor = MiuixTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text(
                    text = stringResource(R.string.fastboot_not_xiaomi_title) + " — " +
                        stringResource(R.string.fastboot_not_xiaomi_desc),
                    fontSize = 15.sp,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        // 目标设备状态
        GroupCard(title = stringResource(R.string.fastboot_device_section)) {
            when {
                device == null -> {
                    InfoRow(
                        stringResource(R.string.fastboot_no_device),
                        stringResource(R.string.fastboot_no_device_hint),
                    )
                }
                !hasPermission -> {
                    SettingRow(
                        title = stringResource(R.string.fastboot_need_permission),
                        summary = device?.productName ?: device?.deviceName?.substringAfterLast('/') ?: "",
                        onClick = {
                            device?.let {
                                val pi = android.app.PendingIntent.getBroadcast(
                                    context,
                                    0,
                                    android.content.Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
                                    android.app.PendingIntent.FLAG_MUTABLE,
                                )
                                usbManager.requestPermission(it, pi)
                            }
                        },
                    )
                }
                else -> {
                    deviceInfo.forEach { (key, value) ->
                        InfoRow(key, value)
                        if (key != deviceInfo.last().first) RowDivider()
                    }
                }
            }
        }

        SmallTitle(text = stringResource(R.string.fastboot_flash_section))
        // 刷写操作：输入框与镜像行各自保持 16dp 左右内边距
        // （SettingRow 自带 16dp，嵌进再加一层 16dp 的 Column 会变成 32dp）
        GroupCard {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            ) {
                // 输入框的 label 已经是「目标分区」，不再额外叠一行同名文字
                TextField(
                    state = partitionState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    enabled = !running,
                    label = stringResource(R.string.fastboot_target_partition),
                    useLabelAsPlaceholder = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingRow(
                title = imageName ?: stringResource(R.string.fastboot_pick_image),
                summary = stringResource(R.string.fastboot_image_hint),
                onClick = onPickImage,
            )
        }

        // 开始刷写：整宽主按钮，48dp 高，与卡片同一套 12dp 外间距
        Button(
            onClick = { startFlash() },
            enabled = isXiaomi && device != null && hasPermission && imageUri != null && partition.isNotBlank() && !running,
            colors = ButtonDefaults.buttonColorsPrimary(),
            modifier = Modifier.nextCard().fillMaxWidth().height(48.dp),
        ) {
            Text(
                text = if (running) stringResource(R.string.fastboot_flashing) else stringResource(R.string.fastboot_flash_start),
                color = MiuixTheme.colorScheme.onPrimary,
                fontWeight = FontWeight.SemiBold,
            )
        }

        // 目标机控制：两个次要操作等宽、等高、间距 12dp，收进同一张卡片，
        // 跟其它卡片一样吃 nextCard() 的（左右 12、下方 12）外间距
        SmallTitle(text = stringResource(R.string.fastboot_controls_section))
        AppCard(modifier = Modifier.nextCard()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = {
                        val d = device ?: return@Button
                        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                            UsbFastbootClient.open(usbManager, d)?.run {
                                runCatching { rebootTarget("") }
                                close()
                            }
                        }
                    },
                    enabled = device != null && hasPermission && !running,
                    modifier = Modifier.weight(1f).height(44.dp),
                ) {
                    Text(
                        text = stringResource(R.string.fastboot_reboot_target),
                        fontSize = 14.sp,
                        maxLines = 1,
                    )
                }
                Button(
                    onClick = {
                        val d = device ?: return@Button
                        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                            UsbFastbootClient.open(usbManager, d)?.run {
                                runCatching { rebootTarget("bootloader") }
                                close()
                            }
                        }
                    },
                    enabled = device != null && hasPermission && !running,
                    modifier = Modifier.weight(1f).height(44.dp),
                ) {
                    Text(
                        text = stringResource(R.string.fastboot_reboot_target_bootloader),
                        fontSize = 14.sp,
                        maxLines = 1,
                    )
                }
            }
        }

        // ———— 刷机脚本：选一个 .sh 执行（root shell，逐行回显） ————
        SmallTitle(text = stringResource(R.string.fastboot_script_section))
        AppCard(modifier = Modifier.nextCard()) {
            Column(Modifier.fillMaxWidth()) {
                SettingRow(
                    title = scriptState.scriptName ?: stringResource(R.string.fastboot_script_none),
                    summary = stringResource(R.string.fastboot_script_subtitle),
                    onClick = onPickScript,
                )
                RowDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = onRunScript,
                        enabled = scriptState.canRun,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.weight(1f).height(44.dp),
                    ) {
                        Text(
                            text = if (scriptState.running) {
                                stringResource(R.string.fastboot_script_running)
                            } else {
                                stringResource(R.string.fastboot_script_run)
                            },
                            color = MiuixTheme.colorScheme.onPrimary,
                            fontSize = 14.sp,
                            maxLines = 1,
                        )
                    }
                    // 刚生成的脚本也在这张卡里执行：不用再回到系统选择器里翻一遍目录
                    if (scriptState.generatedPath != null) {
                        Button(
                            onClick = onRunGenerated,
                            enabled = scriptState.canRun,
                            modifier = Modifier.weight(1f).height(44.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.fastboot_script_run_generated),
                                fontSize = 13.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        // ———— 生成刷机脚本：目录 → 分区匹配 → flash_auto.sh ————
        SmallTitle(text = stringResource(R.string.fastboot_gen_section))
        AppCard(modifier = Modifier.nextCard()) {
            Column(Modifier.fillMaxWidth()) {
                SettingRow(
                    title = scriptState.directoryName ?: stringResource(R.string.fastboot_gen_dir_none),
                    summary = when {
                        scriptState.images.isNotEmpty() -> stringResource(
                            R.string.fastboot_gen_dir_count,
                            scriptState.writableCount,
                        )
                        scriptState.directoryName != null -> stringResource(R.string.fastboot_gen_dir_empty)
                        else -> stringResource(R.string.fastboot_gen_subtitle)
                    },
                    onClick = onPickImageDirectory,
                )
                RowDivider()
                SwitchPreference(
                    checked = scriptState.options.skipMiImages,
                    onCheckedChange = { onToggleSkipMi() },
                    title = stringResource(R.string.fastboot_gen_skip_mi),
                    summary = stringResource(R.string.fastboot_gen_skip_mi_summary),
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    enabled = !scriptState.generating && !scriptState.running,
                )
                RowDivider()
                SwitchPreference(
                    checked = scriptState.options.eraseData,
                    onCheckedChange = { onToggleEraseData() },
                    title = stringResource(R.string.fastboot_gen_erase_data),
                    summary = stringResource(R.string.fastboot_gen_erase_data_summary),
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    enabled = !scriptState.generating && !scriptState.running,
                )
                RowDivider()
                MiuixDropdown(
                    title = stringResource(R.string.fastboot_gen_slot),
                    summary = slotSummary,
                    items = slotItems,
                    selectedIndex = slotIndex,
                    enabled = !scriptState.generating && !scriptState.running,
                    onSelect = { text ->
                        onSlotChange(
                            when (text) {
                                slotA -> "a"
                                slotB -> "b"
                                else -> null
                            },
                        )
                    },
                )
                RowDivider()
                SwitchPreference(
                    checked = scriptState.options.reboot,
                    onCheckedChange = { onToggleReboot() },
                    title = stringResource(R.string.fastboot_gen_reboot),
                    summary = stringResource(R.string.fastboot_gen_reboot_summary),
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    enabled = !scriptState.generating && !scriptState.running,
                )
                RowDivider()
                // 目标：本机 dd，还是通过 fastboot 刷另一台机（C-to-C 的典型场景）
                MiuixDropdown(
                    title = stringResource(R.string.fastboot_script_target),
                    summary = targetItems[targetIndex],
                    items = targetItems,
                    selectedIndex = targetIndex,
                    enabled = !scriptState.generating && !scriptState.running,
                    onSelect = { text ->
                        onTargetChange(
                            if (text == targetFastboot) ScriptTarget.FASTBOOT else ScriptTarget.LOCAL,
                        )
                    },
                )
                // 生成后把完整保存路径显示出来（Scoped Storage 下用户很难自己找到）
                if (scriptState.generatedPath != null) {
                    RowDivider()
                    InfoRow(
                        stringResource(R.string.backup_path_label),
                        scriptState.generatedPath,
                    )
                }
            }
        }

        Button(
            onClick = onGenerateScript,
            enabled = !scriptState.generating && !scriptState.running,
            colors = ButtonDefaults.buttonColorsPrimary(),
            modifier = Modifier.nextCard().fillMaxWidth().height(48.dp),
        ) {
            Text(
                text = if (scriptState.generating) {
                    stringResource(R.string.fastboot_gen_generating)
                } else {
                    stringResource(R.string.fastboot_gen_action)
                },
                color = MiuixTheme.colorScheme.onPrimary,
                fontWeight = FontWeight.SemiBold,
            )
        }

        // ———— 脚本日志：生成与执行的输出（可清空） ————
        SmallTitle(text = stringResource(R.string.fastboot_script_log_title))
        AppCard(modifier = Modifier.nextCard()) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 标题已经在卡外的 SmallTitle 上，这一行只放「空态提示 + 清空」
                    Text(
                        text = if (scriptState.log.isBlank()) {
                            stringResource(R.string.fastboot_script_log_empty)
                        } else {
                            ""
                        },
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = stringResource(R.string.fastboot_script_log_clear),
                        onClick = onClearScriptLog,
                        enabled = scriptState.log.isNotBlank() && !scriptState.running,
                    )
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                ) {
                    Text(
                        text = scriptState.log,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        // 日志
        if (log.isNotBlank()) {
            SmallTitle(text = stringResource(R.string.log_title))
            AppCard(modifier = Modifier.nextCard()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                ) {
                    Text(
                        text = log,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                }
            }
        }

            Spacer(Modifier.height(8.dp))
        }
    }
}

private const val ACTION_USB_PERMISSION = "com.machrui.devicestool.USB_PERMISSION"
