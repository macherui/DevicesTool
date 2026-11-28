package com.machrui.devicestool.data

/**
 * 主题色彩模式。
 *
 * 与 MIUIX 的 `ColorSchemeMode` 对应，但只暴露用户需要的三种静态模式；
 * 是否启用 Monet 取色由 [AppSettings.monetEnabled] 单独控制，两者正交组合。
 */
enum class ThemeMode(val id: Int) {
    System(0),
    Light(1),
    Dark(2);

    companion object {
        fun fromId(id: Int): ThemeMode = entries.find { it.id == id } ?: System
    }
}

/**
 * Monet 调色板风格。
 *
 * 对应 MIUIX 0.9.5 的 `ThemePaletteStyle`：同一颗种子色经不同风格算法可得到气质不同的配色。
 * [Cmf] 是 0.9.5 新增的 Material Color Matcher 风格，内部会自动使用 Spec 2026 色彩规范。
 */
enum class PaletteStyle(val id: Int) {
    TonalSpot(0),
    Vibrant(1),
    Expressive(2),
    Cmf(3);

    companion object {
        fun fromId(id: Int): PaletteStyle = entries.find { it.id == id } ?: TonalSpot
    }
}

/**
 * 应用设置。
 *
 * @param themeMode 明暗模式
 * @param monetEnabled 是否启用 Monet：开启则以 [keyColor] 为种子生成整套配色；
 *   关闭则使用 MIUIX 内置的静态 MIUI 调色板（更鲜艳、更「MIUI」）
 * @param keyColor Monet 取色的种子色（ARGB）
 * @param paletteStyle Monet 调色板风格（MIUIX 0.9.5 新增 Vibrant / Expressive / Cmf 等）
 * @param blurEnabled 是否启用顶栏 / 底栏的毛玻璃模糊（需系统支持 RenderEffect）
 * @param uiScale 全局界面缩放比例（0.9 / 1.0 / 1.1）
 * @param os4Ui 是否使用 OS4 玻璃界面（顶栏 / 底栏 / 卡片描边）；设备不支持着色器时自动退回 OS3
 * @param cardGlass OS4 卡片是否绘制「绽放边框」（描边 + 阴影）
 * @param glassOverBackground 有自定义背景时，卡片 / 底栏是否半透明地透出背景（默认 true，
 *   只用 alpha 混合、**不走 RuntimeShader**）。关掉 = 完全回到改动前的渲染（不透明卡面 / 底栏），
 *   所以它同时是一个「降级启动开关」：真机出问题，用户能在设置里一键退回。
 *   **崩溃自愈**会在检测到「上次启动未完成」时自动把它置 false，见
 *   [com.machrui.devicestool.data.GlassCrashRecovery]。
 * @param seamlessAnimation 是否启用「一镜到底」转场：从主页快捷行点击时页面由那一行连续放大成整页；
 *   关闭则走原来的滑入 / 滑出转场
 * @param predictiveBackEnabled 是否启用预测性返回动画：侧滑返回时页面跟手缩放 / 位移 / 收圆角
 * @param predictiveBackProgress 预测性返回的最大进度（百分比 10..100，映射为 maxProgress = value / 100f）
 * @param logLevel 应用内日志级别（持久化编码：Off=0、Error=1、Info=2、Warn=3、Debug=4、Verbose=5，
 *   见 [com.machrui.devicestool.logging.LogLevel]）。默认 2 = Info。
 * @param customBackgroundUri 自定义背景图片的 URI（SAF 选图得到的 content:// 或测试用的 file://）。
 *   **null = 不启用自定义背景**，沿用纯色 / 渐变默认背景；非空时由
 *   [com.machrui.devicestool.ui.component.AppBackground] 解码后铺满整屏，解码失败 / 权限失效
 *   时静默回退默认背景（见该组件的 `decodeBackgroundBitmap`）。
 * @param backgroundScrim 自定义背景的「遮挡强度」（0f = 图片原样透出，1f = 完全遮住）。
 *   只在设置了背景图时生效：AppBackground 直接把它当作 scrim 那一层的 alpha。
 *   默认 0.45 —— 比旧的写死 0.72 明显更透，图片看得见、正文仍压得住。
 */
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.System,
    val monetEnabled: Boolean = false,
    val keyColor: Int = DEFAULT_KEY_COLOR,
    val paletteStyle: PaletteStyle = PaletteStyle.TonalSpot,
    val blurEnabled: Boolean = true,
    val uiScale: Float = 1.0f,
    val os4Ui: Boolean = true,
    val cardGlass: Boolean = true,
    val glassOverBackground: Boolean = true,
    val seamlessAnimation: Boolean = true,
    val predictiveBackEnabled: Boolean = true,
    val predictiveBackProgress: Int = DEFAULT_PREDICTIVE_BACK_PROGRESS,
    /** 日志级别（2 = Info）：只影响 AppLog 记不记，不影响任何业务逻辑。 */
    val logLevel: Int = DEFAULT_LOG_LEVEL,
    /** 自定义背景图片 URI；null = 用主题纯色背景。 */
    val customBackgroundUri: String? = null,
    /**
     * 自定义背景的遮挡强度（0f..0.95f）：0 = 图片原样透出，越大越盖住图片。
     *
     * 只影响「压在图上的那层 scrim」，不改变任何配色，也不影响玻璃材质。
     */
    val backgroundScrim: Float = DEFAULT_BACKGROUND_SCRIM,
) {
    companion object {
        /** 品牌蓝，同时是 MIUIX 静态调色板的 primary。 */
        const val DEFAULT_KEY_COLOR: Int = 0xFF3482FF.toInt()

        /** 界面缩放的候选档位。 */
        val SCALE_STEPS = listOf(0.9f, 1.0f, 1.1f)

        /** 预测性返回最大进度的取值范围（百分比）。 */
        const val PREDICTIVE_BACK_MIN: Int = 10
        const val PREDICTIVE_BACK_MAX: Int = 100

        /** 预测性返回最大进度的默认值（与 HyperChanger 一致：100%，手势可走满全程）。 */
        const val DEFAULT_PREDICTIVE_BACK_PROGRESS: Int = 100

        /**
         * 日志级别默认值：**2 = Info**（与 LogLevel.id 的持久化编码一致）。
         *
         * 默认只记 Error / Warn / Info：拦障信息够用，又不会把 Verbose 的逐行回传塞满环形缓冲。
         */
        const val DEFAULT_LOG_LEVEL: Int = 2

        /** 自定义背景遮挡强度的默认值：0.45 —— 比旧的写死 0.72 透，图片看得见、正文仍压得住。 */
        const val DEFAULT_BACKGROUND_SCRIM: Float = 0.45f

        /** 遮挡强度的取值范围：0 = 图片原样透出，0.95 = 几乎完全盖住（100% 等于没有背景图）。 */
        const val BACKGROUND_SCRIM_MIN: Float = 0f
        const val BACKGROUND_SCRIM_MAX: Float = 0.95f

        /**
         * 低于这个遮挡强度就提示「背景过透可能影响文字可读性」。
         *
         * 只提示、**不阻止**：用户可以自己要更透的观感（见设置页的背景行摘要）。
         */
        const val BACKGROUND_SCRIM_READABILITY_WARNING_BELOW: Float = 0.25f

        /** 「背景遮挡强度」滑杆的吸附档位（0%..95%）。 */
        val BACKGROUND_SCRIM_KEY_POINTS = listOf(0f, 0.2f, 0.4f, 0.6f, 0.8f, 0.95f)

        /**
         * 把任意来源的遮挡强度夹到合法区间（[BACKGROUND_SCRIM_MIN]..[BACKGROUND_SCRIM_MAX]）。
         *
         * 读盘（老版本没有这个 key、手改过 prefs）、滑杆写入都要过这一层；
         * NaN 退回默认值 —— 让 alpha 是 NaN 的话那一层根本画不出来。
         */
        fun sanitizeBackgroundScrim(value: Float): Float {
            if (value.isNaN()) return DEFAULT_BACKGROUND_SCRIM
            return value.coerceIn(BACKGROUND_SCRIM_MIN, BACKGROUND_SCRIM_MAX)
        }

        /** 预测性返回滑杆的吸附档位（百分比）。 */
        val PREDICTIVE_BACK_KEY_POINTS = listOf(10f, 25f, 50f, 75f, 100f)

        /** 百分比设置值 → 手势进度上限（0.1f..1f）。 */
        fun predictiveBackMaxProgress(progress: Int): Float =
            progress.coerceIn(PREDICTIVE_BACK_MIN, PREDICTIVE_BACK_MAX) / 100f
    }
}
