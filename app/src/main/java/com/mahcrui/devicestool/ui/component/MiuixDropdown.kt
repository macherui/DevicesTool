package com.mahcrui.devicestool.ui.component

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mahcrui.devicestool.ui.util.LocalOs4Ui
import com.mahcrui.devicestool.ui.util.LocalPageBackdrop
import com.mahcrui.devicestool.ui.util.rememberSurfaceBackdrop
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.OverlaySpinnerPreference

/**
 * 全应用统一的「下拉选择」控件。
 *
 * ## 为什么要抽出来
 *
 * 分区页的「目标分区」用 OS4 玻璃下拉（[GlassDropdownPreference]，展开是玻璃弹层 + 展开动画，
 * 采样页面 backdrop 与整页玻璃联动），OS3 退回官方 [OverlaySpinnerPreference]（全屏覆盖层列表）。
 * 这个「同一个开关、两套实现」的封装原先写在 [com.mahcrui.devicestool.ui.MainScreen] 的
 * PartitionDropdown 里，ROM 查询页（设备 / 区域 / 渠道 / Android 版本）却直接用了
 * [OverlaySpinnerPreference]，于是同一台机器上两页的下拉动画不一样。
 *
 * 抽成这个组件后，**分区页与 ROM 查询页共用同一段实现**：展开动画、暗色 / 主题色、
 * 点击反馈、底部动作行（[bottomAction]）只有一份代码，不可能再走偏。
 *
 * ## 两套实现的约定
 *
 *  - OS4（[LocalOs4Ui] 为真）：[GlassDropdownPreference]，backdrop 取页面记录层
 *    [LocalPageBackdrop]（弹层由 Scaffold 的 popupHost 承载，不在记录层里，采样不到自己）；
 *    记录层缺失（极端情况）时退回「只画页面底色」的 [rememberSurfaceBackdrop]，玻璃材质仍然成立。
 *  - OS3：官方 [OverlaySpinnerPreference]，展开是全屏覆盖层列表。
 *
 * 两套实现都默认关掉行尾取值（[showValue] 默认 false）：当前选中项由 [summary] 展示，
 * 同一行里不重复第二次。
 *
 * @param title 行标题（左侧）
 * @param summary 行摘要（右侧），一般就是当前选中的那一项；未选时给提示文案
 * @param items 候选项（显示文本）
 * @param selectedIndex 当前选中项下标；-1 表示「什么都没选」
 * @param enabled 是否可点（不可点时两套实现都变灰、不响应）
 * @param onSelect 选中回调，参数是被选中的文本（不会回调非法下标）
 * @param bottomAction 展开列表底部的动作行（如分区页的「重新读取」）；null = 没有这一行
 * @param insideMargin 行内边距，默认与 miuix 偏好项 / 卡片内容一致的左右 16dp
 */
@Composable
fun MiuixDropdown(
    title: String,
    summary: String,
    items: List<String>,
    selectedIndex: Int,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    bottomAction: (@Composable () -> Unit)? = null,
    showValue: Boolean = false,
    insideMargin: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
) {
    if (LocalOs4Ui.current) {
        // 弹层由 Scaffold 的 popupHost 承载，不在页面记录层里，所以采样记录层不会采样到自己；
        // 记录层缺失时退回只画页面底色的 backdrop（见 rememberSurfaceBackdrop 的说明）。
        val pageBackdrop = LocalPageBackdrop.current
        val surfaceBackdrop = rememberSurfaceBackdrop()
        GlassDropdownPreference(
            onSelectedIndexChange = { index -> items.getOrNull(index)?.let(onSelect) },
            items = items,
            selectedIndex = selectedIndex,
            title = title,
            summary = summary,
            showValue = showValue,
            backdrop = pageBackdrop ?: surfaceBackdrop,
            // 行本身撑满卡片宽度（与改动前分区页里的写法一致）
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            insideMargin = insideMargin,
            bottomAction = bottomAction,
        )
    } else {
        val dropdownItems = remember(items, selectedIndex) {
            items.mapIndexed { index, text ->
                DropdownItem(
                    text = text,
                    selected = index == selectedIndex,
                    onClick = { onSelect(text) },
                )
            }
        }
        OverlaySpinnerPreference(
            items = dropdownItems,
            selectedIndex = selectedIndex,
            title = title,
            summary = summary,
            showValue = showValue,
            insideMargin = insideMargin,
            enabled = enabled && items.isNotEmpty(),
            bottomAction = bottomAction,
        )
    }
}
