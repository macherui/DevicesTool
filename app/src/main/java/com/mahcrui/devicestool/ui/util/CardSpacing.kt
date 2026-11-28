package com.mahcrui.devicestool.ui.util

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 页面里每个区块（卡片、标签行）统一的间距：
 * 第一个区块四边 12，其后的区块左右 12、下方 12。
 * SmallTitle 自带上方留白，所以标题下的卡片直接用 [nextCard]。
 */
fun Modifier.firstCard(): Modifier = padding(12.dp)

fun Modifier.nextCard(): Modifier = padding(horizontal = 12.dp).padding(bottom = 12.dp)
