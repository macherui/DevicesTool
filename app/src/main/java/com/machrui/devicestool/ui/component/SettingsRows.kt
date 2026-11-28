package com.machrui.devicestool.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.nextCard
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置页统一排版标尺。
 *
 * 字号**不写字面量**，直接取官方偏好项（SwitchPreference / ArrowPreference）内部用的那两套
 * textStyles（见 miuix 的 Component.kt：标题 headline1、摘要 body2）。自绘行（主色、百分比、
 * 背景图片…）引用这里，于是「官方行」与「自绘行」的标题、摘要一定同高同档，
 * 不会再出现有的 17sp 有的 15sp、摘要有的 14sp 有的 12sp 的混排。
 */
object SettingsText {

    /** 行标题：官方偏好项标题 = headline1（17sp）+ Medium。 */
    @Composable
    fun title(): TextStyle = MiuixTheme.textStyles.headline1.copy(fontWeight = FontWeight.Medium)

    /** 行摘要：官方偏好项摘要 = body2（14sp）。 */
    @Composable
    fun summary(): TextStyle = MiuixTheme.textStyles.body2
}

/** 卡片内每一行的统一内边距（官方偏好项的 insideMargin 与自绘行共用这一份）。 */
val SettingsRowPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp)

/**
 * 信息行：上方标签（正常字色），下方取值（弱色小字）。用于设备信息等只读展示。
 */
@Composable
fun InfoRow(label: String, value: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(SettingsRowPadding),
    ) {
        Text(
            text = label,
            style = SettingsText.title(),
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = value,
            style = SettingsText.summary(),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/**
 * 设置行：标题 + 副标题，右侧尾部内容；有 onClick 且没有自定义尾部时走 miuix 的
 * [ArrowPreference]（自带箭头，与 MIUIX 示例一致）。
 *
 * 标题 / 摘要 / 内边距全部走官方偏好项的同一套 token（见 [SettingsText] 与 [SettingsRowPadding]），
 * 与相邻的 SwitchPreference 行逐像素对齐。
 */
@Composable
fun SettingRow(
    title: String,
    summary: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    if (onClick != null && trailing == null) {
        ArrowPreference(
            title = title,
            summary = summary,
            onClick = onClick,
            enabled = enabled,
            startAction = icon?.let { { SettingIcon(it) } },
            insideMargin = SettingsRowPadding,
        )
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null && enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(SettingsRowPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            SettingIcon(icon)
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = SettingsText.title(),
                color = MiuixTheme.colorScheme.onSurface,
            )
            if (summary != null) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = summary,
                    style = SettingsText.summary(),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

/** 设置行左侧图标：与 miuix 偏好项同一套配色（主题色，不加大色块底）。 */
@Composable
private fun SettingIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier.size(20.dp),
        tint = MiuixTheme.colorScheme.primary,
    )
}

/** 带开关的设置行（便捷重载），走 miuix 的 [SwitchPreference]。 */
@Composable
fun SwitchSettingRow(
    title: String,
    summary: String? = null,
    icon: ImageVector? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    SwitchPreference(
        checked = checked,
        onCheckedChange = onCheckedChange,
        title = title,
        summary = summary,
        enabled = enabled,
        startAction = icon?.let { { SettingIcon(it) } },
        insideMargin = SettingsRowPadding,
    )
}

/**
 * 分组卡片：标题用 miuix 的 [SmallTitle]，内容放进玻璃卡片 [AppCard]。
 *
 * 卡片间距由 [nextCard] 统一提供（左右 12、下方 12），SmallTitle 自带上方留白。
 */
@Composable
fun GroupCard(
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (title != null) {
            SmallTitle(text = title)
        }
        AppCard(modifier = Modifier.nextCard()) {
            content()
        }
    }
}

/** 分组卡片内的分隔线。 */
@Composable
fun RowDivider() {
    HorizontalDivider(
        thickness = 0.5.dp,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.15f),
    )
}
