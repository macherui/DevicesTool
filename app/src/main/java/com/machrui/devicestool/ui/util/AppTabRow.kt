package com.machrui.devicestool.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import com.machrui.devicestool.ui.theme.isInDarkTheme
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import top.yukonga.miuix.kmp.material.GlassDefaults

/**
 * 页面里使用的分段标签行：OS4 下是玻璃分段控件，OS3 下是 miuix 的 [TabRow]。
 *
 * 玻璃采样的是「只画页面底色」的 backdrop，而不是页面记录层——
 * 这一行本身就在记录层内部，采样记录层会把这一行的上一帧糊进来。
 *
 * ## 为什么整行要包在 `key(isDark)` 里
 *
 * 「设置页里只有这个分段控件的底色不跟着明暗变」（浅→深 / 深→浅都会，重进页面才恢复）。
 * 页面其它部分都换了，说明 `MiuixTheme` 的配色确实换了；出问题的只有这一行的**轨道底色**。
 * 这一行的底色完全来自两个库内缓存点：
 *
 *  1. 参数的默认值——`GlassSegmentedTabRow` 的 `trackColor` / `indicatorColor` / `material`
 *     默认值都是在**被调方里**求值的（读 `MiuixTheme.colorScheme`）。Compose 的默认参数
 *     只有在该 composable **真的执行**时才会被求值：只要它判定可以跳过（参数"没变"），
 *     默认值就一次都不会重算，轨道颜色会一直停在第一次组合时的那个值上。
 *  2. 玻璃管线自己的采样 / 绘制缓存（`SurfaceBackdrop.isCoordinatesDependent = false`，
 *     最容易被 `drawWithCache` 缓存的那一类）。
 *
 * 这两处都不在我们能改的范围里，但都可以用**同一个**手段绕过：让这一行在明暗切换时
 * 变成一棵**全新的**子树。`key(isDark)` 换的是 composition 的 key，旧分组连同它的
 * 参数缓存 / 绘制缓存一起被丢弃，新分组必然重新求值默认参数、重建玻璃节点。
 * 这比去猜库内部哪些 remember 有没有 key 更可靠：只要缓存挂在 `remember` / `drawWithCache`
 * 上就一定失效（这两者的存储都在 composition 的分组里）。
 */
@Composable
fun <T> AppTabRow(
    items: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val index = items.indexOfFirst { it.first == selected }.coerceIn(0, items.lastIndex)
    val tabs = items.map { it.second }
    val isDark = isInDarkTheme()

    key(isDark) {
        if (LocalOs4Ui.current) {
            GlassSegmentedTabRow(
                tabs = tabs,
                selectedIndex = index,
                onSelect = { onSelect(items[it].first) },
                backdrop = rememberSurfaceBackdrop(),
                modifier = modifier,
                style = GlassDefaults.style(isDark),
            )
        } else {
            TabRow(
                tabs = tabs,
                selectedTabIndex = index,
                onTabSelected = { onSelect(items[it].first) },
                modifier = modifier,
            )
        }
    }
}
