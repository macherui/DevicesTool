package com.machrui.devicestool.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.machrui.devicestool.R
import com.machrui.devicestool.data.AppSettings
import com.machrui.devicestool.data.PaletteStyle
import com.machrui.devicestool.data.ThemeMode
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.logging.LogLevel
import com.machrui.devicestool.ui.component.GroupCard
import com.machrui.devicestool.ui.component.SettingRow
import com.machrui.devicestool.ui.component.SettingsRowPadding
import com.machrui.devicestool.ui.component.SettingsText
import com.machrui.devicestool.ui.component.SwitchSettingRow
import com.machrui.devicestool.ui.util.AppTabRow
import com.machrui.devicestool.ui.util.FoldUnder
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.pageColumn
import top.yukonga.miuix.kmp.basic.ColorPalette
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/** 背景图片链路的日志 tag（与 AppBackground 的 tag 一致，便于 adb logcat 一起看）。 */
private const val TAG = "background"

/** 可选主色（Monet 种子色）。注意 0xFF…… 字面量超出 Int 范围，需显式 toInt()。 */
private val KEY_COLORS = listOf(
    0xFF3482FF.toInt(), // MIUI 蓝
    0xFF2E8B57.toInt(), // 森绿
    0xFFE94634.toInt(), // 朱红
    0xFFB8860B.toInt(), // 赤金
    0xFF7B5BD6.toInt(), // 藤紫
    0xFF00838F.toInt(), // 石青
)

/**
 * 设置页：**一张「外观与界面」卡片**（明暗 / OS4 玻璃 / 卡片高光 / Monet + 主色 + 调色板 /
 * 模糊 / 一镜到底 / 预测性返回 + 强度 / 缩放 / 背景图片）+ 日志 + 关于。
 *
 * 原来的「主题」「界面」两张卡片已合并：两组设置本来就互相影响（Monet 开关决定主色行与
 * 调色板行是否出现、OS4 玻璃决定卡片高光是否有意义），拆成两张卡反而要在两处来回找。
 * 合并后仍然是一屏可滚动的 LazyColumn（[pageColumn]），行数再多也只是往下滚。
 *
 * **字号与行距统一**：[SwitchSettingRow] / [SettingRow] / 自绘行都走 miuix 官方偏好项的
 * 同一套 token（标题 headline1 & 摘要 body2，见 [SettingsText]）与同一份内边距
 * （[SettingsRowPadding]），因此官方行与自绘行的标题逐像素同高。
 *
 * 开发者选项已搬到「功能」页（[DeveloperOptionsScreen]），本页不再持有 root 状态与那套写入逻辑。
 *
 * @param onChange 以「旧设置 → 新设置」的函数式方式提交改动，由上层负责持久化
 * @param onMessage 用 Snackbar 报一条结果（例如「已应用自定义背景」）
 * @param onOpenLog 打开全屏日志页（见 LogScreen）；级别切换在那一页里
 * @param appVersion 当前版本号（显示在「检查更新」的摘要里）
 * @param onCheckUpdate 手动检查更新（启动时的静默检查在 MainScreen 里）
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    onOpenAbout: () -> Unit,
    onOpenLog: () -> Unit = {},
    onMessage: (String) -> Unit = {},
    appVersion: String = "",
    onCheckUpdate: () -> Unit = {},
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 0.dp,
) {
    // 滑杆拖动期间用本地状态跟手，松手才写回设置（HyperChanger 的 onValueChangeFinished 范式）：
    // 否则每拖一帧都要写一次 SharedPreferences，还会让整棵树跟着重组。
    var predictiveProgress by remember(settings.predictiveBackProgress) {
        mutableFloatStateOf(settings.predictiveBackProgress.toFloat())
    }

    // 背景遮挡强度：与上面的预测性返回强度同一套写法 —— 拖动只更新本地状态跟手，
    // 松手（onValueChangeFinished）才写盘，避免每拖一帧写一次 SharedPreferences。
    var backgroundScrim by remember(settings.backgroundScrim) {
        mutableFloatStateOf(AppSettings.sanitizeBackgroundScrim(settings.backgroundScrim))
    }

    val context = LocalContext.current
    val backgroundUri = settings.customBackgroundUri

    // —— 背景图片：SAF 选图 + 持久化读权限 ——
    // OpenDocument 拿到的 content:// 只在「本次授权」内有效；takePersistableUriPermission 之后
    // 重启 App 仍然能读。权限持久化失败（个别 ROM / 文件提供方不支持）不影响当前会话使用，
    // 只记一条 Warn —— 下次启动解码失败会静默回退纯色背景。
    val pickBackground = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val persisted = runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        persisted.onFailure { error ->
            AppLog.warn(
                TAG,
                "背景图片读权限未能持久化：" + uri +
                    " (" + error.javaClass.simpleName + ": " + error.message + ")",
            )
        }
        onChange { it.copy(customBackgroundUri = uri.toString()) }
        onMessage(context.getString(R.string.settings_background_applied))
    }

    fun clearBackground() {
        val previous = backgroundUri ?: return
        onChange { it.copy(customBackgroundUri = null) }
        // 主动交还持久化权限：清了背景就不该继续持有用户照片的读权限
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(previous),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        onMessage(context.getString(R.string.settings_background_cleared))
    }

    PageScaffold(
        title = stringResource(R.string.tab_settings),
        subtitle = stringResource(R.string.subtitle_settings),
        extraBottomPadding = bottomPadding,
    ) {
        pageColumn {
            // ———— 外观与界面（原来「主题」「界面」两张卡合并成这一张）————
            // 行序：明暗 → OS4 玻璃 → 卡片高光 → Monet（+ 主色 + 调色板）→ 模糊 →
            //      一镜到底 → 预测性返回 + 强度 → 缩放 → 背景图片。
            GroupCard(title = stringResource(R.string.section_appearance)) {
                AppTabRow(
                    items = listOf(
                        ThemeMode.System to stringResource(R.string.theme_system),
                        ThemeMode.Light to stringResource(R.string.theme_light),
                        ThemeMode.Dark to stringResource(R.string.theme_dark),
                    ),
                    selected = settings.themeMode,
                    onSelect = { mode -> onChange { it.copy(themeMode = mode) } },
                    modifier = Modifier.padding(SettingsRowPadding),
                )

                // OS4 玻璃界面：设备不支持着色器时 Theme 层会自动退回 OS3，这里只表达用户意愿
                SwitchSettingRow(
                    title = stringResource(R.string.os4_ui_toggle),
                    summary = stringResource(R.string.os4_ui_summary),
                    checked = settings.os4Ui,
                    onCheckedChange = { enabled -> onChange { it.copy(os4Ui = enabled) } },
                )
                SwitchSettingRow(
                    title = stringResource(R.string.card_glass_toggle),
                    summary = stringResource(R.string.card_glass_summary),
                    checked = settings.cardGlass,
                    onCheckedChange = { enabled -> onChange { it.copy(cardGlass = enabled) } },
                )
                // 「玻璃叠背景」：有自定义背景时卡片 / 底栏半透明地透出背景。
                // 同时是**降级启动开关** —— 真机上玻璃出问题（或崩溃自愈已经把它关掉）时，
                // 用户在这里一键退回完全不透明的改动前外观，不用清数据。
                SwitchSettingRow(
                    title = stringResource(R.string.glass_over_background_toggle),
                    summary = stringResource(R.string.glass_over_background_summary),
                    checked = settings.glassOverBackground,
                    onCheckedChange = { enabled -> onChange { it.copy(glassOverBackground = enabled) } },
                )
                SwitchSettingRow(
                    title = stringResource(R.string.monet_toggle),
                    summary = stringResource(R.string.monet_summary),
                    checked = settings.monetEnabled,
                    onCheckedChange = { enabled -> onChange { it.copy(monetEnabled = enabled) } },
                )

                FoldUnder(visible = settings.monetEnabled) {
                    Column {
                        KeyColorRow(
                            selected = settings.keyColor,
                            onSelect = { color -> onChange { it.copy(keyColor = color) } },
                        )
                        // MIUIX 0.9.5 调色板风格：同一颗主色生成不同气质的配色（CMF 自动用 Spec 2026）
                        AppTabRow(
                            items = listOf(
                                PaletteStyle.TonalSpot to stringResource(R.string.palette_tonal),
                                PaletteStyle.Vibrant to stringResource(R.string.palette_vibrant),
                                PaletteStyle.Expressive to stringResource(R.string.palette_expressive),
                                PaletteStyle.Cmf to stringResource(R.string.palette_cmf),
                            ),
                            selected = settings.paletteStyle,
                            onSelect = { style -> onChange { it.copy(paletteStyle = style) } },
                            modifier = Modifier.padding(SettingsRowPadding),
                        )
                    }
                }

                SwitchSettingRow(
                    title = stringResource(R.string.blur_toggle),
                    summary = stringResource(R.string.blur_summary),
                    checked = settings.blurEnabled,
                    onCheckedChange = { enabled -> onChange { it.copy(blurEnabled = enabled) } },
                )
                // 一镜到底动画：开 = 从功能页入口行连续放大成整页（ui/util/SeamlessNavigation.kt），
                // 关 = 走原来的滑入 / 滑出转场。
                SwitchSettingRow(
                    title = stringResource(R.string.seamless_animation_toggle),
                    summary = stringResource(R.string.seamless_animation_summary),
                    checked = settings.seamlessAnimation,
                    onCheckedChange = { enabled -> onChange { it.copy(seamlessAnimation = enabled) } },
                )
                // 预测性返回动画（HyperChanger 移植）：侧滑返回时页面跟手缩放 / 位移 / 收圆角，
                // 松手越过阈值才关页；关闭后回到「返回键直接关页」的旧行为。
                SwitchSettingRow(
                    title = stringResource(R.string.predictive_back_toggle),
                    summary = stringResource(R.string.predictive_back_summary),
                    checked = settings.predictiveBackEnabled,
                    onCheckedChange = { enabled -> onChange { it.copy(predictiveBackEnabled = enabled) } },
                )
                SettingRow(
                    title = stringResource(R.string.predictive_back_progress),
                    summary = stringResource(R.string.predictive_back_progress_summary),
                    trailing = {
                        // 尾随百分比与摘要用同一档字号（SettingsText.summary），不做小一号的特例
                        Text(
                            text = "" + predictiveProgress.roundToInt() + "%",
                            style = SettingsText.summary(),
                            color = if (settings.predictiveBackEnabled) {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.4f)
                            },
                        )
                    },
                )
                Slider(
                    value = predictiveProgress,
                    onValueChange = { value -> predictiveProgress = value },
                    onValueChangeFinished = {
                        onChange { it.copy(predictiveBackProgress = predictiveProgress.roundToInt()) }
                    },
                    enabled = settings.predictiveBackEnabled,
                    valueRange = AppSettings.PREDICTIVE_BACK_MIN.toFloat()..
                        AppSettings.PREDICTIVE_BACK_MAX.toFloat(),
                    keyPoints = AppSettings.PREDICTIVE_BACK_KEY_POINTS,
                    showKeyPoints = settings.predictiveBackEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 14.dp),
                )

                SettingRow(
                    title = stringResource(R.string.ui_scale),
                    summary = stringResource(R.string.ui_scale_summary),
                    trailing = {
                        Text(
                            text = "" + (settings.uiScale * 100).roundToInt() + "%",
                            style = SettingsText.summary(),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    },
                )
                Slider(
                    value = settings.uiScale,
                    onValueChange = { value -> onChange { it.copy(uiScale = value) } },
                    valueRange = AppSettings.SCALE_STEPS.first()..AppSettings.SCALE_STEPS.last(),
                    steps = AppSettings.SCALE_STEPS.size - 2,
                    keyPoints = AppSettings.SCALE_STEPS,
                    showKeyPoints = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 14.dp),
                )

                // —— 背景图片（自定义背景）——
                // 未选择：「未选择」+ 点按打开系统选图器；已选择：「已选择」+ 右侧「清除」。
                BackgroundImageRow(
                    selected = backgroundUri != null,
                    scrim = backgroundScrim,
                    onPick = { pickBackground.launch(arrayOf("image/*")) },
                    onClear = { clearBackground() },
                )

                // —— 背景遮挡强度（只在有自定义背景时展开）——
                // 0% = 图片原样透出，95% = 几乎完全盖住（留 5%：100% 等于没有背景图）。
                // 默认 45%，比旧的写死 72% 透得多 —— 这正是用户反馈的「太不透」。
                FoldUnder(visible = backgroundUri != null) {
                    Column {
                        SettingRow(
                            title = stringResource(R.string.settings_background_scrim),
                            summary = stringResource(R.string.settings_background_scrim_summary),
                            trailing = {
                                // 尾随百分比：与摘要同一档字号，不做小一号的特例
                                Text(
                                    text = "" + (backgroundScrim * 100).roundToInt() + "%",
                                    style = SettingsText.summary(),
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            },
                        )
                        Slider(
                            value = backgroundScrim,
                            onValueChange = { value -> backgroundScrim = value },
                            onValueChangeFinished = {
                                onChange { it.copy(backgroundScrim = backgroundScrim) }
                            },
                            valueRange = AppSettings.BACKGROUND_SCRIM_MIN..
                                AppSettings.BACKGROUND_SCRIM_MAX,
                            keyPoints = AppSettings.BACKGROUND_SCRIM_KEY_POINTS,
                            showKeyPoints = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .padding(bottom = 14.dp),
                        )
                    }
                }
            }

            // ———— 日志 ————
            // 应用内日志：环形缓冲 + 级别 + 自动脱敏（logging/AppLog.kt）。
            // 「查看日志」进全屏页（ui/screen/LogScreen.kt），级别在那一页顶部切换；
            // 「记录详细日志」是 Debug 级的快捷开关：打开 = Debug，关闭 = 回到 Info。
            GroupCard(title = stringResource(R.string.section_log)) {
                ArrowPreference(
                    title = stringResource(R.string.log_view),
                    summary = stringResource(R.string.log_view_summary),
                    onClick = onOpenLog,
                    insideMargin = SettingsRowPadding,
                )
                SwitchPreference(
                    checked = LogLevel.fromId(settings.logLevel).ordinal >= LogLevel.Debug.ordinal,
                    onCheckedChange = { enabled ->
                        onChange {
                            it.copy(logLevel = if (enabled) LogLevel.Debug.id else LogLevel.Info.id)
                        }
                    },
                    title = stringResource(R.string.log_verbose_toggle),
                    summary = stringResource(R.string.log_verbose_summary),
                    insideMargin = SettingsRowPadding,
                )
            }

            GroupCard {
                // 自更新入口：摘要显示当前版本号，点一下向 GitHub Releases 查最新正式版
                // （启动时 MainScreen 另有一次静默检查，只有发现新版本才弹对话框）
                ArrowPreference(
                    title = stringResource(R.string.check_update),
                    summary = stringResource(R.string.check_update_summary, appVersion),
                    onClick = onCheckUpdate,
                    insideMargin = SettingsRowPadding,
                )
                SettingRow(
                    title = stringResource(R.string.about_title),
                    onClick = onOpenAbout,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/**
 * 「背景图片」行：与官方偏好项同字号、同内边距的自绘行。
 *
 * 未选择时整行可点（打开系统选图器）；已选择时右侧多一个「清除」文本按钮，
 * 整行仍可点（换一张）。选中状态只影响摘要与右侧按钮，行高不变 ——
 * 所以不会出现「选完图整页跳一下」。
 */
@Composable
private fun BackgroundImageRow(
    selected: Boolean,
    scrim: Float,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPick)
            .padding(SettingsRowPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_background),
                style = SettingsText.title(),
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = stringResource(
                    if (selected) R.string.settings_background_selected else R.string.settings_background_none,
                ),
                style = SettingsText.summary(),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            // 可读性提示：遮挡强度太低时图片会很抢眼，正文对比度不够。
            // 只提示、**不阻止** —— 用户仍然可以把强度拉到 0（图片原样）。
            if (selected && scrim < AppSettings.BACKGROUND_SCRIM_READABILITY_WARNING_BELOW) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = stringResource(R.string.settings_background_scrim_warning),
                    style = SettingsText.summary(),
                    color = MiuixTheme.colorScheme.error,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.settings_background_clear),
                style = SettingsText.summary(),
                color = MiuixTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .clickable(onClick = onClear)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/**
 * 主色选择：6 个预设色圆点（一键选品牌蓝）+ 官方的 [ColorPalette] 自定义取色。
 *
 * 预设色保留原有的快速选择；「自定义」展开官方 HSV 网格（rows × hueColumns + 灰色列），
 * 选中的颜色直接写回 [AppSettings.keyColor]，Monet 会以它为新种子重算整套配色。
 */
@Composable
private fun KeyColorRow(selected: Int, onSelect: (Int) -> Unit) {
    var customExpanded by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(SettingsRowPadding)) {
            Text(
                text = stringResource(R.string.key_color),
                style = SettingsText.title(),
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                KEY_COLORS.forEach { argb ->
                    val isSelected = argb == selected
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .clickable { onSelect(argb) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            Box(
                                Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(Color.White),
                            )
                        }
                    }
                }
            }
        }

        // 「自定义」入口：展开官方 ColorPalette（这里用项目统一的 ArrowPreference 行）
        SettingRow(
            title = stringResource(R.string.key_color_custom),
            summary = stringResource(
                if (customExpanded) R.string.key_color_custom_hide else R.string.key_color_custom_summary,
            ),
            onClick = { customExpanded = !customExpanded },
        )

        if (customExpanded) {
            ColorPalette(
                color = Color(selected),
                onColorChanged = { color -> onSelect(color.toArgb()) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 4.dp, bottom = 14.dp),
                rows = 7,
                hueColumns = 12,
                includeGrayColumn = true,
            )
        }
    }
}
