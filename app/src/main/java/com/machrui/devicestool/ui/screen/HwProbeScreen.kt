package com.machrui.devicestool.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Resources
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.machrui.devicestool.R
import com.machrui.devicestool.hwprobe.HwCapacity
import com.machrui.devicestool.hwprobe.HwCapacityInfo
import com.machrui.devicestool.hwprobe.HwCapacityKind
import com.machrui.devicestool.hwprobe.HwField
import com.machrui.devicestool.hwprobe.HwMissingReason
import com.machrui.devicestool.hwprobe.HwProbeAttempt
import com.machrui.devicestool.hwprobe.HwProbeDiagnostics
import com.machrui.devicestool.hwprobe.HwProbeFieldText
import com.machrui.devicestool.hwprobe.HwProbeKind
import com.machrui.devicestool.hwprobe.HwProbeStrings
import com.machrui.devicestool.hwprobe.HwProbeReport
import com.machrui.devicestool.hwprobe.HwRomInfo
import com.machrui.devicestool.hwprobe.HwVendor
import com.machrui.devicestool.hwprobe.HwVendorBasis
import com.machrui.devicestool.hwprobe.HwVendorCodes
import com.machrui.devicestool.hwprobe.HwVendorPrefixes
import com.machrui.devicestool.ui.component.InfoRow
import com.machrui.devicestool.ui.component.SettingsRowPadding
import com.machrui.devicestool.ui.component.SettingsText
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.FoldUnder
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.nextCard
import com.machrui.devicestool.ui.util.pageColumn
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Next
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 缺失原因 / 失败原文在页面上最多显示多少字符（完整原文在「探测明细」与诊断文本里）。 */
private const val DETAIL_LIMIT = 400

/**
 * 「RAM/ROM 厂商」识别页（功能 → 工具 → RAM/ROM 厂商）。
 *
 * 全部内容来自 [HwProbeReport]（由 [com.machrui.devicestool.hwprobe.HwProbeRunner] 探测得到），
 * 页面本身**不做任何探测、也不猜任何值**：取不到就显示「未获取」并写明原因。
 *
 * 分块（结果前置）：顶部「刷新」→ RAM → ROM → 数据来源（**默认收起**，标题带条数）→
 * 原始内容（可复制，**默认收起**，标题带段数）→ 探测明细（**默认收起**，标题带条数；
 * 每个试过的路径 × 执行域：是否存在 / 是否可读 / 错误原文 / 前 200 字符）→ 底部「复制诊断信息」。
 * 折叠只影响页面显示：展开后的内容与改动前一字不差，诊断文本始终包含完整数据来源与原始内容。
 *
 * @param report 探测报告；null = 还没探测过
 * @param loading 是否正在探测（「刷新」禁用）
 * @param onRefresh 重新探测
 * @param error 探测本身抛异常时的原文（没有报告时显示）
 */
@Composable
fun HwProbeScreen(
    report: HwProbeReport?,
    loading: Boolean,
    onRefresh: () -> Unit,
    onBack: () -> Unit = {},
    onMessage: (String) -> Unit = {},
    bottomPadding: Dp = 0.dp,
    error: String? = null,
) {
    val context = LocalContext.current
    val deviceHeader = remember {
        Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE +
            " (API " + Build.VERSION.SDK_INT + ")"
    }
    // 「数据来源」「原始内容」「探测明细」三块默认收起：全摊开会把页面撑得很长
    // （两张映射表 + 20+ 行明细）。页面内状态即可，不持久化（与设置页 FoldUnder 同一套写法）。
    var sourcesExpanded by remember { mutableStateOf(false) }
    var rawExpanded by remember { mutableStateOf(false) }
    var detailExpanded by remember { mutableStateOf(false) }

    fun copy(label: String, text: String, messageRes: Int) {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        manager?.setPrimaryClip(ClipData.newPlainText(label, text))
        onMessage(context.getString(messageRes))
    }

    PageScaffold(
        title = stringResource(R.string.hwprobe_title),
        subtitle = stringResource(R.string.hwprobe_subtitle),
        onBack = onBack,
        extraBottomPadding = bottomPadding,
    ) {
        pageColumn {
            Spacer(Modifier.height(12.dp))

            // —— 顶部：刷新（独立成一张卡，永远在结果卡之上、首屏可见）——
            AppCard(modifier = Modifier.nextCard()) {
                ArrowPreference(
                    title = stringResource(R.string.hwprobe_refresh),
                    summary = if (loading) {
                        stringResource(R.string.hwprobe_loading)
                    } else {
                        stringResource(R.string.hwprobe_refresh_summary)
                    },
                    enabled = !loading,
                    onClick = onRefresh,
                    insideMargin = SettingsRowPadding,
                )
            }

            // 还没有报告（正在探测 / 探测抛异常 / 从没探测过）：没有可折叠的内容，直接说清原因
            if (report == null) {
                AppCard(modifier = Modifier.nextCard()) {
                    InfoRow(
                        stringResource(R.string.hwprobe_sources_label),
                        when {
                            loading -> stringResource(R.string.hwprobe_loading)
                            !error.isNullOrBlank() -> error
                            else -> stringResource(R.string.hwprobe_no_report)
                        },
                    )
                    InfoRow(stringResource(R.string.hwprobe_hint_label), stringResource(R.string.hwprobe_hint))
                }
            }

            if (report != null) {
                // —— RAM ——
                SmallTitle(text = stringResource(R.string.hwprobe_section_ram))
                AppCard(modifier = Modifier.nextCard()) {
                    InfoRow(stringResource(R.string.hwprobe_field_vendor), vendorText(report.ram.vendor))
                    InfoRow(stringResource(R.string.hwprobe_field_code), codeText(report.ram.vendor))
                    InfoRow(stringResource(R.string.hwprobe_field_capacity), capacityText(report.ram.capacity))
                }

                // —— ROM ——
                SmallTitle(text = stringResource(R.string.hwprobe_section_rom))
                AppCard(modifier = Modifier.nextCard()) {
                    InfoRow(stringResource(R.string.hwprobe_field_vendor), romVendorText(report))
                    InfoRow(stringResource(R.string.hwprobe_field_code), codeText(report.rom.vendor))
                    InfoRow(stringResource(R.string.hwprobe_field_capacity), romCapacityText(report.rom))
                    InfoRow(stringResource(R.string.hwprobe_field_model), fieldText(report.rom.model))
                    InfoRow(stringResource(R.string.hwprobe_field_firmware), fieldText(report.rom.firmware))
                }

                // —— 数据来源（默认收起；标题行带条数，点按展开 / 收起）——
                AppCard(modifier = Modifier.nextCard()) {
                    DetailToggleRow(
                        title = stringResource(R.string.hwprobe_section_sources_count, report.sources.size),
                        summary = stringResource(
                            if (sourcesExpanded) R.string.hwprobe_detail_collapse else R.string.hwprobe_detail_expand,
                        ),
                        expanded = sourcesExpanded,
                        onClick = { sourcesExpanded = !sourcesExpanded },
                    )
                    FoldUnder(visible = sourcesExpanded) {
                        Column {
                            InfoRow(
                                stringResource(R.string.hwprobe_sources_label),
                                if (report.sources.isEmpty()) {
                                    stringResource(R.string.hwprobe_sources_none)
                                } else {
                                    report.sources.joinToString("\n")
                                },
                            )
                            InfoRow(stringResource(R.string.hwprobe_domains_label), domainsText(report))
                            InfoRow(
                                stringResource(R.string.hwprobe_hint_label),
                                stringResource(R.string.hwprobe_hint),
                            )
                            InfoRow(
                                stringResource(R.string.hwprobe_vendor_table_label),
                                stringResource(R.string.hwprobe_vendor_table, HwVendorCodes.compactTableText()),
                            )
                            InfoRow(
                                stringResource(R.string.hwprobe_prefix_table_label),
                                HwVendorPrefixes.tableText(),
                            )
                        }
                    }
                }

                // —— 原始内容（可复制；默认收起，标题行带段数）——
                AppCard(modifier = Modifier.nextCard()) {
                    DetailToggleRow(
                        title = stringResource(R.string.hwprobe_section_raw_count, report.rawTexts.size),
                        summary = stringResource(
                            if (rawExpanded) R.string.hwprobe_detail_collapse else R.string.hwprobe_detail_expand,
                        ),
                        expanded = rawExpanded,
                        onClick = { rawExpanded = !rawExpanded },
                    )
                    FoldUnder(visible = rawExpanded) {
                        Column {
                            val raw = report.rawText()
                            Text(
                                text = raw.ifBlank { stringResource(R.string.hwprobe_raw_empty) },
                                style = SettingsText.summary(),
                                fontFamily = FontFamily.Monospace,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(SettingsRowPadding),
                            )
                            ArrowPreference(
                                title = stringResource(R.string.hwprobe_copy_raw),
                                enabled = raw.isNotBlank(),
                                onClick = { copy("hwprobe-raw", raw, R.string.hwprobe_raw_copied) },
                                insideMargin = SettingsRowPadding,
                            )
                        }
                    }
                }

                // —— 探测明细（默认收起；标题行可点，展开动画与设置页 FoldUnder 完全一致）——
                AppCard(modifier = Modifier.nextCard()) {
                    DetailToggleRow(
                        title = stringResource(R.string.hwprobe_section_detail_count, report.attempts.size),
                        summary = stringResource(
                            if (detailExpanded) R.string.hwprobe_detail_collapse else R.string.hwprobe_detail_expand,
                        ),
                        expanded = detailExpanded,
                        onClick = { detailExpanded = !detailExpanded },
                    )
                    FoldUnder(visible = detailExpanded) {
                        Column {
                            report.attempts.forEach { attempt -> AttemptRow(attempt) }
                        }
                    }
                }

                // —— 底部：复制诊断信息（全部探测结果拼成一段文本，不含敏感信息）——
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(top = 4.dp, bottom = 12.dp),
                ) {
                    Button(
                        onClick = {
                            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                            val text = HwProbeDiagnostics.build(report, deviceHeader, timestamp)
                            copy("hwprobe-diagnostics", text, R.string.hwprobe_diag_copied)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(stringResource(R.string.hwprobe_copy_diag))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** 执行域一行一个：可用（uid=N）/ 不可用（原因）。 */
@Composable
private fun domainsText(report: HwProbeReport): String {
    val lines = report.domains.map { status ->
        status.domain.label + "：" + if (status.available) {
            stringResource(R.string.hwprobe_domain_ok, status.detail)
        } else {
            stringResource(R.string.hwprobe_domain_unavailable, status.detail)
        }
    }
    return lines.joinToString("\n")
}

@Composable
private fun vendorText(vendor: HwVendor): String = when {
    vendor.name != null -> {
        // 按型号前缀推断的名字必须标出来：它不是代码表那样有出处的结论
        val inferred = if (vendor.basis == HwVendorBasis.ModelPrefix) {
            "\n" + stringResource(R.string.hwprobe_vendor_inferred) +
                "\n" + stringResource(R.string.hwprobe_vendor_inferred_note, vendor.rawCode ?: "")
        } else {
            ""
        }
        vendor.name + "\n" + stringResource(R.string.hwprobe_source_line, vendor.source.orEmpty()) + inferred
    }

    vendor.rawCode != null && vendor.code != null ->
        stringResource(R.string.hwprobe_unknown_vendor, vendor.rawCode) + "\n" +
            stringResource(R.string.hwprobe_source_line, vendor.source.orEmpty())

    vendor.rawCode != null -> missingText(HwMissingReason.ParseFailed, vendor.rawCode)
    else -> missingText(vendor.reason, vendor.detail)
}

/** ROM 厂商：优先映射表名字；代码未知 / 没有代码时退回 sysfs vendor 原值（并注明它是原值）。 */
@Composable
private fun romVendorText(report: HwProbeReport): String {
    val vendor = report.rom.vendor
    val text = report.rom.vendorText.value
    return when {
        vendor.name != null || (vendor.rawCode != null && vendor.code != null) -> {
            val sysfs = if (text != null) {
                "\n" + stringResource(R.string.hwprobe_sysfs_vendor_line, text)
            } else {
                ""
            }
            vendorText(vendor) + sysfs
        }

        text != null ->
            text + "\n" + stringResource(R.string.hwprobe_source_line, report.rom.vendorText.source.orEmpty())

        else -> missingText(vendor.reason, vendor.detail)
    }
}

@Composable
private fun codeText(vendor: HwVendor): String = when {
    vendor.rawCode != null && vendor.code != null -> {
        val normalized = HwVendorCodes.hex(vendor.code)
        // 只给规范化写法；原文不同时另起一行标「原值」，不用「=」并列
        val raw = if (vendor.rawCode == normalized) {
            ""
        } else {
            "\n" + stringResource(R.string.hwprobe_code_raw_line, vendor.rawCode)
        }
        normalized + raw + "\n" + stringResource(R.string.hwprobe_source_line, vendor.source.orEmpty())
    }

    vendor.rawCode != null ->
        vendor.rawCode + "（" + stringResource(R.string.hwprobe_reason_parse_failed) + "）"

    else -> missingText(vendor.reason, vendor.detail)
}

/** 容量：精确字节数同时给出 10^9 与 2^30 两种换算；文本原值不替它选口径，两种都列出来。 */
@Composable
private fun capacityText(field: HwField<HwCapacityInfo>): String =
    HwProbeFieldText.capacity(strings(), field)

/** ROM 容量：U: 行给的是标称值时，把块设备的实际字节数也列出来（各注来源）。 */
@Composable
private fun romCapacityText(rom: HwRomInfo): String =
    HwProbeFieldText.romCapacity(strings(), rom)

@Composable
private fun fieldText(field: HwField<String>): String =
    HwProbeFieldText.field(strings(), field)

/** 「未获取（原因）」+ 失败原文（截断到 [DETAIL_LIMIT]）。 */
@Composable
private fun missingText(reason: HwMissingReason?, detail: String): String =
    HwProbeFieldText.missing(strings(), reason, detail)

/**
 * 页面侧文案：全部来自 string 资源。
 *
 * `stringResource(id, args)` 的实现就是 `LocalContext.current.resources.getString(id, args)`；
 * 共享结构 [HwProbeFieldText] 是纯函数、接不了 @Composable lambda，所以这里先拿 resources 再注入 ——
 * 仍是同一份资源，文案不写死。
 */
private class ResourceStrings(private val res: Resources) : HwProbeStrings {

    override fun notAvailable(): String = res.getString(R.string.hwprobe_not_available)

    override fun reason(reason: HwMissingReason?): String = when (reason) {
        HwMissingReason.NoRoot -> res.getString(R.string.hwprobe_reason_no_root)
        HwMissingReason.NodeMissing -> res.getString(R.string.hwprobe_reason_missing)
        HwMissingReason.ReadEnoent -> res.getString(R.string.hwprobe_reason_enoent)
        HwMissingReason.ReadFailed -> res.getString(R.string.hwprobe_reason_read_failed)
        HwMissingReason.Empty -> res.getString(R.string.hwprobe_reason_empty)
        HwMissingReason.Timeout -> res.getString(R.string.hwprobe_reason_timeout)
        HwMissingReason.LaunchFailed -> res.getString(R.string.hwprobe_reason_launch_failed)
        HwMissingReason.NotProvided -> res.getString(R.string.hwprobe_reason_not_provided)
        HwMissingReason.ParseFailed -> res.getString(R.string.hwprobe_reason_parse_failed)
        null -> res.getString(R.string.hwprobe_reason_unknown)
    }

    override fun detailSuffix(detail: String): String = if (detail.isBlank()) "" else "\n" + clip(detail)

    override fun capacityExact(decimalGb: String, binaryGib: String, bytes: String): String =
        res.getString(R.string.hwprobe_capacity_gb, decimalGb) + " · " +
            res.getString(R.string.hwprobe_capacity_gib, binaryGib) + " · " +
            res.getString(R.string.hwprobe_capacity_bytes, bytes)

    override fun capacityNominal(
        nominalGb: String,
        kind: HwCapacityKind,
        decimalBytes: Long?,
        binaryBytes: Long?,
    ): String =
        res.getString(R.string.hwprobe_capacity_nominal_label) + " " +
            res.getString(R.string.hwprobe_capacity_nominal, nominalGb) + "；" +
            res.getString(R.string.hwprobe_capacity_nominal_decimal, HwCapacity.formatBytes(decimalBytes ?: 0L)) + "，" +
            res.getString(R.string.hwprobe_capacity_nominal_binary, HwCapacity.formatBytes(binaryBytes ?: 0L))

    override fun capacitySource(source: String, kind: HwCapacityKind): String {
        val note = if (kind == HwCapacityKind.MemTotal) {
            "\n" + res.getString(R.string.hwprobe_memtotal_note)
        } else {
            ""
        }
        return note + "\n" + res.getString(R.string.hwprobe_source_line, source)
    }

    override fun blockLabel(): String = res.getString(R.string.hwprobe_capacity_block_label)

    override fun fieldSource(source: String?): String =
        "\n" + res.getString(R.string.hwprobe_source_line, source.orEmpty())
}

/** 当前组合的文案注入。 */
@Composable
private fun strings(): HwProbeStrings = ResourceStrings(LocalContext.current.resources)

/**
 * 「探测明细」标题行：点一下展开 / 收起（默认收起，状态在 [HwProbeScreen] 里用 `remember` 保存）。
 *
 * - 行本体是官方 [BasicComponent]：[ArrowPreference] 就是它再加一个**固定朝右**的箭头，
 *   而那个箭头画死在组件内部、既拿不到也转不动；要让箭头随状态转，就只能自己放这一枚。
 * - 箭头不是自绘的：用的是 [ArrowPreference] 内部画的那个官方符号（`MiuixIcons.Symbol.Next` +
 *   `SymbolWeights.Light`），盒子尺寸也照它的写法（外 12 × 32、内 10 × 16），所以收起时与
 *   相邻的 [ArrowPreference] 行（「刷新」「复制原始内容」）逐像素一致。
 * - 箭头随展开状态转 90°（收起 › → 展开 ⌄）。旋转用官方 [GlassMotion.default] token
 *   （javap 核对：spring(dampingRatio = 0.95, stiffness = (2π/0.35)² ≈ 322)，比 Compose 默认弹簧更软）；
 *   内容的展开 / 收起交给 [FoldUnder]（设置页 Monet 那一组用的同一个组件）。
 * - 行内边距仍是 [SettingsRowPadding]，标题 / 摘要字号由官方组件按 `MiuixTheme.textStyles` 取。
 */
@Composable
private fun DetailToggleRow(
    title: String,
    summary: String,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val arrowDegrees by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = GlassMotion.default(),
    )
    BasicComponent(
        title = title,
        summary = summary,
        insideMargin = SettingsRowPadding,
        onClick = onClick,
        endActions = {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Next, weight = SymbolWeights.Light),
                contentDescription = null,
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier
                    .size(12.dp, 32.dp)
                    .align(Alignment.CenterVertically)
                    .rotate(arrowDegrees)
                    .wrapContentSize()
                    .size(10.dp, 16.dp),
            )
        },
    )
}

/** 探测明细的一行：路径 · 读法 · 执行域 / 是否存在 / 是否可读 / 退出码 / 错误原文 / 前 200 字符。 */
@Composable
private fun AttemptRow(attempt: HwProbeAttempt) {
    val exists = when (attempt.exists) {
        true -> stringResource(R.string.hwprobe_attempt_exists)
        false -> stringResource(R.string.hwprobe_attempt_missing)
        null -> stringResource(R.string.hwprobe_attempt_unknown)
    }
    val readable = if (attempt.readable) {
        stringResource(R.string.hwprobe_attempt_readable)
    } else {
        stringResource(R.string.hwprobe_attempt_unreadable)
    }
    val error = attempt.errorText.ifBlank { stringResource(R.string.hwprobe_attempt_no_error) }
    val output = HwProbeDiagnostics.outputPreview(attempt)
        ?: stringResource(R.string.hwprobe_attempt_hidden, attempt.stdout.trim().length)
    val status = stringResource(R.string.hwprobe_attempt_exists_line, exists) + " · " +
        stringResource(R.string.hwprobe_attempt_readable_line, readable) + " · " +
        stringResource(R.string.hwprobe_attempt_exit_line, attempt.exitCode?.toString() ?: "-")
    val errorLine = stringResource(R.string.hwprobe_attempt_error, error)
    val outputLine = stringResource(
        R.string.hwprobe_attempt_output,
        output.ifBlank { stringResource(R.string.hwprobe_attempt_output_empty) },
    )
    val detail = status + "\n" + errorLine + "\n" + outputLine
    val domain = if (attempt.kind == HwProbeKind.Root) "" else " · " + attempt.domain.label
    val note = if (attempt.note.isEmpty()) {
        ""
    } else {
        "\n" + stringResource(R.string.hwprobe_attempt_note, attempt.note)
    }
    InfoRow(
        "[" + attempt.kind.label + "] " + attempt.displayPath + " · " + attempt.method.label + domain,
        detail + note,
    )
}

private fun clip(text: String): String =
    if (text.length <= DETAIL_LIMIT) text else text.take(DETAIL_LIMIT) + "…"
