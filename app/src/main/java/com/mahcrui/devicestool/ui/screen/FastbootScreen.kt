package com.mahcrui.devicestool.ui.screen

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mahcrui.devicestool.R
import com.mahcrui.devicestool.flash.UsbFastbootClient
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import com.mahcrui.devicestool.ui.util.AppCard
import top.yukonga.miuix.kmp.basic.SmallTitle
import com.mahcrui.devicestool.ui.util.firstCard
import com.mahcrui.devicestool.ui.util.nextCard
import com.mahcrui.devicestool.ui.util.PageScaffold
import com.mahcrui.devicestool.ui.util.pageColumn
import com.mahcrui.devicestool.ui.component.InfoRow
import com.mahcrui.devicestool.ui.component.RowDivider
import com.mahcrui.devicestool.ui.SectionLabel
import com.mahcrui.devicestool.ui.component.SettingRow
import com.mahcrui.devicestool.ui.component.GroupCard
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
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * USB 线刷（C-to-C）：本机作为 USB Host，直连处于 bootloader 模式的目标机，
 * 以 fastboot 协议刷写分区。无需 PC，无需 adb / fastboot 二进制。
 */
@Composable
fun FastbootScreen(
    onBack: () -> Unit,
    onPickImage: () -> Unit,
    imageUri: android.net.Uri?,
    imageName: String?,
    bottomPadding: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val context = LocalContext.current
    val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    // 厂商判断：仅小米系机型（Xiaomi / Redmi / POCO）开放 C-to-C 线刷
    val isXiaomi = remember { com.mahcrui.devicestool.flash.DeviceCompatibility.isXiaomiFamily() }

    var device by remember { mutableStateOf<UsbDevice?>(null) }
    var hasPermission by remember { mutableStateOf(false) }
    var deviceInfo by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var log by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    // 分区名输入框迁到 MIUIX 的状态版 TextField（String 版已废弃）：文本与插入点都在 state 里
    val partitionState = rememberTextFieldState()
    val partition = partitionState.text.toString()

    // 轮询目标设备（插入 C2C 线、目标机进 bootloader 后出现）
    LaunchedEffect(Unit) {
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

private const val ACTION_USB_PERMISSION = "com.mahcrui.devicestool.USB_PERMISSION"
