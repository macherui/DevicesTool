package com.machrui.devicestool.updater

/**
 * 更新源配置。
 *
 * **改一行就能换仓库**：只改 [OWNER] / [REPO] 两个常量即可（其余全部由 GitHub Releases
 * API 推导）。tag 建议用 "v2.2" 这类「v + 版本号」写法，解析时会自动去掉前导 v。
 *
 * 之所以不用第三方更新库：参考仓库 YuKongA/Updater-KMP 是一个**应用**（KMP + Compose
 * Multiplatform 的澎湃 ROM 查询器），没有发布任何 Maven 坐标，也没有可依赖的更新 API。
 * 这里用 Android 自带的 HttpURLConnection + org.json 实现，零新增依赖。
 */
object UpdateRepo {
    const val OWNER = "macherui"
    const val REPO = "DevicesTool"

    /** GitHub Releases API：latest 只返回正式版（跳过 draft / prerelease）。 */
    val LATEST_RELEASE_API: String
        get() = "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases/latest"

    /** Releases 页面，取不到 APK 资源时给用户一个出口。 */
    val RELEASES_PAGE: String
        get() = "https://github.com/" + OWNER + "/" + REPO + "/releases"
}

/** 一个可用的 release。 */
data class ReleaseInfo(
    /** 去掉前导 v 的版本名，例如 2.2。 */
    val versionName: String,
    /** 原始 tag，例如 v2.2。 */
    val tagName: String,
    /** release 正文（changelog，markdown 原文）。 */
    val notes: String,
    /** 第一个 .apk 资源的下载地址；没有资源时为 null（只提示去 Releases 页）。 */
    val apkUrl: String?,
    /** release 页面地址。 */
    val pageUrl: String,
    /** APK 体积（字节），未知为 null。 */
    val apkSize: Long?,
)

/** 检查更新的结果。 */
sealed interface UpdateUiState {
    /** 还没检查过。 */
    data object Idle : UpdateUiState

    /** 正在请求 GitHub。 */
    data object Checking : UpdateUiState

    /** 已是最新。 */
    data class Latest(val current: String) : UpdateUiState

    /** 有新版本。 */
    data class Available(val release: ReleaseInfo) : UpdateUiState

    /** 检查失败（网络 / 仓库无 release / 解析失败）。 */
    data class Failed(val message: String) : UpdateUiState

    /** 正在下载 APK；progress 为 0..1，未知总量时为 null（进度条走不定长）。 */
    data class Downloading(val release: ReleaseInfo, val progress: Float?) : UpdateUiState
}
