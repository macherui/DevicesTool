package com.mahcrui.devicestool.romquery

import android.os.Build

/**
 * 本机设备信息 → 查询参数的推断（移植自 YuKongA/Updater-KMP）。
 *
 * 判定逻辑逐段对应上游这三处，数值与分支顺序都不改：
 *
 *  1. `data/src/androidMain/kotlin/platform/Device.android.kt` 的 `getDeviceInfo()`：
 *     机型取 `Build.MODEL`、设备代号取 `Build.DEVICE`、系统版本取
 *     `Build.VERSION.INCREMENTAL`、安卓版本取 `Build.VERSION.RELEASE`，
 *     另读系统属性 `ro.product.marketname`（市场名，可能为空，只作为机型名的备选）。
 *  2. `data/.../repository/DeviceListRepositoryImpl.kt` 的 `decodeVersionInfo()`：
 *     从系统版本号**最后一段**反解「安卓字母 + 设备码 + 区域码(2) + 渠道码(2)」，
 *     从而推断安卓版本、区域、渠道——这是「区域推断」的唯一来源，不做网络/运营商判断。
 *  3. `app/shared/.../viewmodel/RomQueryViewModel.kt` 的 `applyCurrentDevice()` /
 *     `normalizeAndroidVersion()`：安卓版本的取值优先级是
 *     「版本号反解 → RELEASE 规范化 → 保持原值」，区域 / 渠道反解失败时保持原值。
 *
 * 与上游唯一的差异：上游 Android 端在非小米机型上直接返回 null（整个功能不可用）。
 * 本项目的「填入当前设备信息」要求「不在设备表里也要填系统代号」，所以这里**不再按
 * 厂商短路**，只把 `isXiaomi` 记下来给提示文案用。
 */
object RomDeviceInfo {

    /** 本机信息（对应上游 `platform.DeviceInfo`）。 */
    data class Info(
        /** `Build.MODEL`，如 2509FPN0BC。 */
        val model: String,
        /** `ro.product.marketname`，可能为空。 */
        val marketName: String,
        /** `Build.DEVICE`，裸设备代号，如 fuxi。 */
        val codeName: String,
        /** `Build.VERSION.RELEASE`，如 "16"。 */
        val androidRelease: String,
        /** `Build.VERSION.INCREMENTAL`，携带可反解的后缀，如 OS3.0.2.0.WGHCNXM。 */
        val incremental: String,
        /** `Build.MANUFACTURER`。 */
        val manufacturer: String,
    ) {
        val isXiaomi: Boolean get() = manufacturer.equals("Xiaomi", ignoreCase = true)
    }

    /** 从系统版本号反解出来的三个参数（对应上游 `DecodedDeviceVersion`）。 */
    data class Decoded(
        val androidVersion: String? = null,
        val regionLabel: String? = null,
        val carrierLabel: String? = null,
    )

    /** 一次「填入本机信息」算出来的表单字段。 */
    data class Fill(
        val codeName: String,
        val deviceName: String,
        val androidVersion: String,
        val regionLabel: String,
        val carrierLabel: String,
        val systemVersion: String,
        /** 设备代号是否命中内置 / 远端设备表（决定提示哪一种文案）。 */
        val knownDevice: Boolean,
    )

    /** 读本机信息。任何一项读不到都退化成空串，不抛异常。 */
    fun read(): Info = Info(
        model = Build.MODEL.orEmpty(),
        marketName = systemProperty("ro.product.marketname"),
        codeName = Build.DEVICE.orEmpty(),
        androidRelease = Build.VERSION.RELEASE.orEmpty(),
        incremental = Build.VERSION.INCREMENTAL.orEmpty(),
        manufacturer = Build.MANUFACTURER.orEmpty(),
    )

    /**
     * 系统版本号末段反解（上游 `decodeVersionInfo`）。
     *
     * 例：设备码 GH、系统版本号 `OS3.0.2.0.WGHCNXM` → 末段 `WGHCNXM` →
     * 安卓字母 `W`（16.0）、设备码 `GH`、区域 `CN`（Default (CN)）、
     * 渠道 `XM`（Default (Xiaomi)）。
     *
     * 设备不在表里、末段长度不足、设备码对不上时一律返回空推断（调用方保持原值）。
     */
    fun decode(device: RomDevice?, systemVersion: String): Decoded {
        if (device == null || device.deviceCode.isEmpty()) return Decoded()
        // 开发版会在末尾多一个 .DEV，先摘掉，免得它成为「最后一段」
        val core = systemVersion.uppercase().removeSuffix(".DEV")
        val token = core.substringAfterLast('.')
        val deviceCode = device.deviceCode.uppercase()
        if (token.length <= deviceCode.length) return Decoded()

        val letter = token.take(1)
        val afterLetter = token.drop(1)
        if (!afterLetter.startsWith(deviceCode)) return Decoded()
        // 剩下的是 区域码(2) + 渠道码(2)
        val tail = afterLetter.removePrefix(deviceCode)

        val androidVersion = RomCatalog.androidVersionOfLetter(letter)
        val regionLabel = if (tail.length >= 2) RomCatalog.regionOfCode(tail.take(2)) else null
        val carrierLabel = when {
            tail.length >= 4 -> RomCatalog.carrierOfCode(tail.substring(2, 4))
            // 只有区域码时，上游按「默认小米渠道」补
            tail.length == 2 -> RomCatalog.DEFAULT_CARRIER
            else -> null
        }
        return Decoded(androidVersion, regionLabel, carrierLabel)
    }

    /** "16" → "16.0"，且只有在下拉里确实存在时才返回（上游 `normalizeAndroidVersion`）。 */
    fun normalizeAndroidVersion(release: String): String? {
        if (release.isBlank()) return null
        val candidate = if (release.contains('.')) release else release + ".0"
        return RomCatalog.androidVersions.firstOrNull { it == candidate }
    }

    /**
     * 「填入当前设备信息」：把本机信息 + 设备表算成可直接写回表单的一组字段。
     *
     * 机型名的取值顺序与上游一致：设备表里的机型名 → 市场名 → `Build.MODEL` → 保持原值。
     */
    fun fill(
        devices: List<RomDevice>,
        info: Info = read(),
        current: RomQueryForm = RomQueryForm(),
    ): Fill {
        val codeName = info.codeName.trim().lowercase()
        val device = devices.firstOrNull { it.codeName.equals(codeName, ignoreCase = true) }
        val decoded = decode(device, info.incremental)
        val fallbackName = device?.name
            ?: info.marketName.ifBlank { info.model }
            ?: ""
        return Fill(
            codeName = codeName,
            deviceName = fallbackName.ifBlank { current.deviceName },
            androidVersion = decoded.androidVersion
                ?: normalizeAndroidVersion(info.androidRelease)
                ?: current.androidVersion,
            regionLabel = decoded.regionLabel ?: current.regionLabel,
            carrierLabel = decoded.carrierLabel ?: current.carrierLabel,
            systemVersion = info.incremental.ifBlank { current.systemVersion },
            knownDevice = device != null,
        )
    }

    /** 读系统属性：与上游同一做法（反射 android.os.SystemProperties，失败给空串）。 */
    private fun systemProperty(key: String): String = try {
        Class.forName("android.os.SystemProperties")
            .getMethod("get", String::class.java)
            .invoke(null, key) as? String
            ?: ""
    } catch (_: Throwable) {
        ""
    }
}
