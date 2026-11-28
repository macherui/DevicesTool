package com.machrui.devicestool.flash

import android.os.Build

/**
 * 设备兼容性判断。
 */
object DeviceCompatibility {

    /** 当前设备是否为小米系机型（Xiaomi / Redmi / POCO）。 */
    fun isXiaomiFamily(): Boolean =
        listOf(Build.MANUFACTURER, Build.BRAND, Build.MODEL).any {
            it.contains("xiaomi", ignoreCase = true) ||
                it.contains("redmi", ignoreCase = true) ||
                it.contains("poco", ignoreCase = true)
        }
}
