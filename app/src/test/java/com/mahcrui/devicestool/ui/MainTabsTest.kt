package com.mahcrui.devicestool.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 底栏三项的索引映射（纯 JVM，不渲染 Compose）。
 *
 * 底栏从「主页 / 设置」两项改成「主页 / 功能 / 设置」三项之后，
 * 下标映射与「关掉功能页回到哪一页」这两件事都必须在同一处定义、并且被钉住：
 * 原来散在调用处的 `selectTab(4)` / `NavEntries.lastIndex` 在改项数后全部会错位。
 */
class MainTabsTest {

    @Test
    fun bottomBarHasExactlyThreeTabsInOrder() {
        assertEquals(3, MainTabs.COUNT)
        assertEquals(0, MainTabs.HOME)
        assertEquals(1, MainTabs.FEATURES)
        assertEquals(2, MainTabs.SETTINGS)
        // 0 主页 / 1 功能 / 2 设置：底栏下标与页面下标一一对应，顺序不能变
        assertEquals(
            listOf(MainTabs.HOME, MainTabs.FEATURES, MainTabs.SETTINGS),
            (0 until MainTabs.COUNT).map(MainTabs::pageForBarIndex),
        )
    }

    @Test
    fun tappingEachBarItemSelectsItsOwnPage() {
        assertEquals(MainTabs.HOME, MainTabs.pageForBarIndex(0))
        assertEquals(MainTabs.FEATURES, MainTabs.pageForBarIndex(1))
        assertEquals(MainTabs.SETTINGS, MainTabs.pageForBarIndex(2))
    }

    @Test
    fun everyPageHighlightsItsOwnBarItem() {
        assertEquals(0, MainTabs.barIndexForPage(MainTabs.HOME))
        assertEquals(1, MainTabs.barIndexForPage(MainTabs.FEATURES))
        // 设置页高亮第三项（原来是「最后一项 = 5」的硬编码，改成三项后必须落在 2）
        assertEquals(2, MainTabs.barIndexForPage(MainTabs.SETTINGS))
    }

    @Test
    fun closingAFeatureReturnsToTheTabThatOpenedIt() {
        // 从功能页点进去的分区 / 内核 / 终端…：关掉后回到**功能页**，不是主页
        assertEquals(MainTabs.FEATURES, MainTabs.pageAfterFeatureClose(MainTabs.FEATURES))
        // 从主页 / 设置点进去的（日志页现在就挂在设置页上）：各自回到来源
        assertEquals(MainTabs.HOME, MainTabs.pageAfterFeatureClose(MainTabs.HOME))
        assertEquals(MainTabs.SETTINGS, MainTabs.pageAfterFeatureClose(MainTabs.SETTINGS))
    }

    @Test
    fun outOfRangeIndicesAreClampedInsteadOfCrashing() {
        assertEquals(MainTabs.HOME, MainTabs.pageForBarIndex(-3))
        assertEquals(MainTabs.SETTINGS, MainTabs.pageForBarIndex(9))
        assertEquals(MainTabs.HOME, MainTabs.barIndexForPage(-1))
        assertEquals(MainTabs.SETTINGS, MainTabs.barIndexForPage(6))
        // 覆盖层页面号（1..6）不该被当成 tab：夹到合法的三项之内
        assertEquals(MainTabs.SETTINGS, MainTabs.pageAfterFeatureClose(6))
    }
}
