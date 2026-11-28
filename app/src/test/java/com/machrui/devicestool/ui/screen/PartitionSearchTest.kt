package com.machrui.devicestool.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 备份分区列表的搜索过滤（纯 JVM，不碰 Compose / Android）。
 *
 * 打的是 [PartitionSearch] 这两个纯函数。它们承载了三条产品约定，也正是本文件的分组：
 *  1. 过滤**只看名字**：忽略大小写的子串匹配，空查询等于不过滤；
 *  2. 过滤**只影响显示**：已勾选集合原样带出，换过滤条件不会把勾选弄丢；
 *  3. 「全选」**只作用于当前过滤结果**：候选 = 当前可见且尚未勾选的那些。
 */
class PartitionSearchTest {

    /** 与真机形态一致：上百个分区里 a/b 槽位成对出现。 */
    private fun partitions(): List<String> = listOf(
        "boot_a",
        "boot_b",
        "system_a",
        "system_b",
        "vendor_a",
        "vendor_b",
        "userdata",
    )

    // ———— 1. 过滤 ————

    @Test
    fun emptyQueryShowsEveryPartitionInOriginalOrder() {
        val view = PartitionSearch.view(partitions(), "", emptySet())
        assertEquals(partitions(), view.visible)
        assertEquals(7, view.visibleCount)
        assertFalse(view.isEmpty)
    }

    @Test
    fun blankQueryIsTreatedAsNoFilter() {
        // 只输入空格不该把列表清空（TextField 里很容易多敲一个空格）
        assertEquals(partitions(), PartitionSearch.view(partitions(), "   ", emptySet()).visible)
    }

    @Test
    fun queryIsTrimmedBeforeMatching() {
        assertEquals(
            listOf("system_a", "system_b"),
            PartitionSearch.view(partitions(), "  system  ", emptySet()).visible,
        )
    }

    @Test
    fun filterIgnoresCase() {
        assertEquals(
            listOf("system_a", "system_b"),
            PartitionSearch.view(partitions(), "SYSTEM", emptySet()).visible,
        )
        assertEquals(
            listOf("vendor_a", "vendor_b"),
            PartitionSearch.view(partitions(), "VeNdOr", emptySet()).visible,
        )
    }

    @Test
    fun filterMatchesSubstringAnywhereInTheName() {
        // 匹配的是子串，不是前缀：stem 也能命中 system_*
        assertEquals(
            listOf("system_a", "system_b"),
            PartitionSearch.view(partitions(), "stem", emptySet()).visible,
        )
    }

    @Test
    fun noMatchGivesEmptyViewInsteadOfFallingBackToEverything() {
        val view = PartitionSearch.view(partitions(), "zzz", emptySet())
        assertTrue(view.visible.isEmpty())
        assertTrue(view.isEmpty)
        assertEquals(0, view.visibleCount)
        assertTrue(view.selectableForAll.isEmpty())
    }

    // ———— 2. 过滤不改变已选集合 ————

    @Test
    fun filteringKeepsTheSelectionSetAsItIs() {
        val selection = setOf("system_a", "vendor_b")
        val view = PartitionSearch.view(partitions(), "system", selection)
        // 显示只剩 system_*，但选择集合一个字都没少（vendor_b 依然勾着）
        assertEquals(listOf("system_a", "system_b"), view.visible)
        assertEquals(setOf("system_a", "vendor_b"), view.selection)
    }

    @Test
    fun selectionSurvivesSwitchingBackAndForthBetweenFilters() {
        // 模拟 UI：勾一个 → 换过滤条件 → 再换回来，勾选必须还在
        var selection = emptySet<String>()
        selection = selection + "boot_a"                     // 在空查询下勾 boot_a
        val filtered = PartitionSearch.view(partitions(), "system", selection)
        assertEquals(listOf("system_a", "system_b"), filtered.visible)
        val restored = PartitionSearch.view(partitions(), "", selection)
        assertEquals(partitions(), restored.visible)
        assertTrue(restored.selection.contains("boot_a"))
    }

    @Test
    fun checkedStateOfVisibleRowsComesFromTheOriginalSelection() {
        val selection = setOf("system_b")
        val view = PartitionSearch.view(partitions(), "system", selection)
        assertEquals(listOf("system_a", "system_b"), view.visible)
        // 页面用 selection.contains(partition) 决定每个 CheckboxPreference 的勾选态
        assertEquals(listOf(false, true), view.visible.map { selection.contains(it) })
    }

    // ———— 3. 「全选」只作用于当前过滤结果 ————

    @Test
    fun selectAllCandidatesAreOnlyTheFilteredPartitions() {
        val view = PartitionSearch.view(partitions(), "system", emptySet())
        assertEquals(listOf("system_a", "system_b"), view.selectableForAll)
        // 关键断言：vendor_* / boot_* / userdata 一个都没有进来
        assertFalse(view.selectableForAll.contains("vendor_a"))
        assertFalse(view.selectableForAll.contains("boot_a"))
        assertFalse(view.selectableForAll.contains("userdata"))
    }

    @Test
    fun selectAllSkipsPartitionsThatAreAlreadyChecked() {
        val view = PartitionSearch.view(partitions(), "vendor", setOf("vendor_a"))
        assertEquals(listOf("vendor_a", "vendor_b"), view.visible)
        // 只剩没勾的那个是候选：重复勾会把已勾选的又切掉
        assertEquals(listOf("vendor_b"), view.selectableForAll)
    }

    @Test
    fun selectAllOnEmptyQueryStillCoversEveryPartition() {
        val view = PartitionSearch.view(partitions(), "", setOf("userdata"))
        assertEquals(6, view.selectableForAll.size)
        assertFalse(view.selectableForAll.contains("userdata"))
    }

    @Test
    fun selectAllOnNoMatchSelectsNothing() {
        val view = PartitionSearch.view(partitions(), "zzz", emptySet())
        assertTrue(view.selectableForAll.isEmpty())
    }
}
