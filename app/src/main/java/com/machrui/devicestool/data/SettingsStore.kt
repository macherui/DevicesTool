package com.machrui.devicestool.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.machrui.devicestool.logging.AppLog

/**
 * 设置的读写与持有者。
 *
 * 用 Compose 的 [mutableStateOf] 持有当前设置，改动会立即触发界面重组；
 * 同时写入 [android.content.SharedPreferences] 以跨进程重启保留。
 *
 * 通过 [LocalSettingsStore] 向下传递，避免逐层透传参数。
 */
class SettingsStore(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var settings: AppSettings by mutableStateOf(load())
        private set

    // 日志级别是 AppSettings 的一部分（持久化在本 store 里），但真正生效的是纯 JVM 单例 AppLog：
    // 构造时先同步一次，之后每次 update 都跟着同步（见下）。默认 2 = Info。
    init {
        AppLog.setLevelById(settings.logLevel)
    }

    /** 首次启动引导（OOBE）是否已完成；完成后不再显示。 */
    var oobeCompleted: Boolean by mutableStateOf(prefs.getBoolean(KEY_OOBE_DONE, false))
        private set

    /** 标记 OOBE 已完成，此后启动直接进主界面。 */
    fun completeOobe() {
        if (oobeCompleted) return
        oobeCompleted = true
        prefs.edit().putBoolean(KEY_OOBE_DONE, true).apply()
    }

    private fun load(): AppSettings = AppSettings(
        themeMode = ThemeMode.fromId(prefs.getInt(KEY_THEME_MODE, ThemeMode.System.id)),
        monetEnabled = prefs.getBoolean(KEY_MONET, false),
        keyColor = prefs.getInt(KEY_KEY_COLOR, AppSettings.DEFAULT_KEY_COLOR),
        paletteStyle = PaletteStyle.fromId(prefs.getInt(KEY_PALETTE, PaletteStyle.TonalSpot.id)),
        blurEnabled = prefs.getBoolean(KEY_BLUR, true),
        uiScale = prefs.getFloat(KEY_UI_SCALE, 1.0f),
        os4Ui = prefs.getBoolean(KEY_OS4_UI, true),
        cardGlass = prefs.getBoolean(KEY_CARD_GLASS, true),
        // 崩溃自愈会在下次启动时把它写成 false（见 GlassCrashRecovery）
        glassOverBackground = prefs.getBoolean(KEY_GLASS_OVER_BACKGROUND, true),
        seamlessAnimation = prefs.getBoolean(KEY_SEAMLESS_ANIMATION, true),
        predictiveBackEnabled = prefs.getBoolean(KEY_PREDICTIVE_BACK, true),
        predictiveBackProgress = prefs.getInt(
            KEY_PREDICTIVE_BACK_PROGRESS,
            AppSettings.DEFAULT_PREDICTIVE_BACK_PROGRESS,
        ).coerceIn(AppSettings.PREDICTIVE_BACK_MIN, AppSettings.PREDICTIVE_BACK_MAX),
        logLevel = prefs.getInt(KEY_LOG_LEVEL, AppSettings.DEFAULT_LOG_LEVEL),
        // 没选过背景时这里是 null（SharedPreferences 里没有这个 key），与「默认背景」等价
        customBackgroundUri = prefs.getString(KEY_CUSTOM_BACKGROUND_URI, null),
        // 遮挡强度：老版本没有这个 key 时取默认 0.45；存进去的值一律夹到 0f..0.95f
        backgroundScrim = AppSettings.sanitizeBackgroundScrim(
            prefs.getFloat(KEY_CUSTOM_BACKGROUND_SCRIM, AppSettings.DEFAULT_BACKGROUND_SCRIM),
        ),
    )

    /** 以函数式方式更新设置并落盘。 */
    fun update(transform: (AppSettings) -> AppSettings) {
        // 遮挡强度在入口处夹一次：滑杆浮点误差 / 手改 prefs 给的越界值不能进内存，
        // 否则 AppBackground 那层的 alpha 会越界（>1 会被裁成 1，<0 直接看不见图）。
        val next = transform(settings).let { candidate ->
            candidate.copy(backgroundScrim = AppSettings.sanitizeBackgroundScrim(candidate.backgroundScrim))
        }
        if (next == settings) return
        val previousLogLevel = settings.logLevel
        settings = next
        // 级别改动立即作用于 AppLog（不用等下次冷启动），其余字段照旧只落盘
        if (next.logLevel != previousLogLevel) AppLog.setLevelById(next.logLevel)
        prefs.edit()
            .putInt(KEY_THEME_MODE, next.themeMode.id)
            .putBoolean(KEY_MONET, next.monetEnabled)
            .putInt(KEY_KEY_COLOR, next.keyColor)
            .putInt(KEY_PALETTE, next.paletteStyle.id)
            .putBoolean(KEY_BLUR, next.blurEnabled)
            .putFloat(KEY_UI_SCALE, next.uiScale)
            .putBoolean(KEY_OS4_UI, next.os4Ui)
            .putBoolean(KEY_CARD_GLASS, next.cardGlass)
            .putBoolean(KEY_GLASS_OVER_BACKGROUND, next.glassOverBackground)
            .putBoolean(KEY_SEAMLESS_ANIMATION, next.seamlessAnimation)
            .putBoolean(KEY_PREDICTIVE_BACK, next.predictiveBackEnabled)
            .putInt(KEY_PREDICTIVE_BACK_PROGRESS, next.predictiveBackProgress)
            .putInt(KEY_LOG_LEVEL, next.logLevel)
            // putString(key, null) 等价于 remove(key)：清除背景后 prefs 里不留空串
            .putString(KEY_CUSTOM_BACKGROUND_URI, next.customBackgroundUri)
            .putFloat(KEY_CUSTOM_BACKGROUND_SCRIM, next.backgroundScrim)
            .apply()
    }

    companion object {

        private const val PREFS_NAME = "flash_tools_settings"

        // 启动标记 key 在文件末尾（KEY_LAUNCH_IN_PROGRESS）：它同时被 GlassCrashRecovery 使用。

        /** 本进程是否已经检查过「上次启动有没有走完」（Activity 重建不会重复自愈）。 */
        private val launchChecked = java.util.concurrent.atomic.AtomicBoolean(false)

        /**
         * 启动第一步（在 setContent 之前调用）：**先自愈上次的启动，再写本次的标记**。
         *
         * 顺序很重要 —— 先写标记再自愈的话，刚写进去的标记会被自己当成「上次崩了」，
         * 于是每次启动都把「玻璃叠背景」关掉。每个进程只自愈一次（[launchChecked]），
         * 所以旋转屏幕 / Activity 重建也不会重复触发。
         *
         * @return true = 检测到上次启动未完成（本次已把玻璃叠背景关掉）
         */
        fun beginLaunch(context: Context): Boolean {
            val prefs = prefsOf(context)
            // 先把日志级别同步上：自愈那条 Error 必须真的能记下来（用户可能把级别调低过）
            AppLog.setLevelById(prefs.getInt(KEY_LOG_LEVEL, AppSettings.DEFAULT_LOG_LEVEL))
            val healed = launchChecked.compareAndSet(false, true) &&
                GlassCrashRecovery.recover(PrefsLaunchMarkStorage(prefs))
            prefs.edit().putBoolean(KEY_LAUNCH_IN_PROGRESS, true).apply()
            return healed
        }

        /** 启动第二步（首帧画完之后）：清标记 = 本次启动没崩。 */
        fun finishLaunch(context: Context) {
            prefsOf(context).edit().putBoolean(KEY_LAUNCH_IN_PROGRESS, false).apply()
        }

        /** 单测用：清掉「本进程已检查过」。 */
        internal fun resetLaunchStateForTests() {
            launchChecked.set(false)
        }

        private fun prefsOf(context: Context): SharedPreferences =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        const val KEY_OOBE_DONE = "oobe_completed"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_MONET = "monet_enabled"
        const val KEY_KEY_COLOR = "key_color"
        const val KEY_PALETTE = "palette_style"
        const val KEY_BLUR = "blur_enabled"
        const val KEY_UI_SCALE = "ui_scale"
        const val KEY_OS4_UI = "os4_ui"
        const val KEY_CARD_GLASS = "card_glass"
        const val KEY_SEAMLESS_ANIMATION = "seamless_animation"
        const val KEY_PREDICTIVE_BACK = "predictive_back_enabled"
        const val KEY_PREDICTIVE_BACK_PROGRESS = "predictive_back_progress"
        const val KEY_LOG_LEVEL = "log_level"
        const val KEY_CUSTOM_BACKGROUND_URI = "custom_background_uri"
        const val KEY_CUSTOM_BACKGROUND_SCRIM = "custom_background_scrim"
    }
}

/** 全局设置访问入口；未提供时取默认值（便于 Preview / 测试）。 */
val LocalSettingsStore = staticCompositionLocalOf<SettingsStore> {
    error("SettingsStore not provided")
}

/**
 * 启动标记的持久化 key：onCreate 写 true，首页首帧之后清 false。
 *
 * 下次启动发现它**还是 true** → 判定上次没走完（崩了 / 被系统杀了）。
 */
internal const val KEY_LAUNCH_IN_PROGRESS: String = "launch_in_progress"

/** 「玻璃叠背景」开关的持久化 key（崩溃自愈直接写它）。 */
internal const val KEY_GLASS_OVER_BACKGROUND: String = "glass_over_background"

/**
 * 启动标记的最小存储面（只读写布尔）。
 *
 * 抽成接口是为了让崩溃自愈**纯 JVM 可测**：单测给一个内存实现，不用 Robolectric / SharedPreferences。
 */
interface LaunchMarkStorage {
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
}

/** [LaunchMarkStorage] 的 SharedPreferences 实现（生产用）。 */
internal class PrefsLaunchMarkStorage(private val prefs: SharedPreferences) : LaunchMarkStorage {
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        prefs.getBoolean(key, defaultValue)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }
}

/**
 * **崩溃自愈**：上次启动没走完 → 自动关掉「玻璃叠背景」。
 *
 * 为什么要有它：真机闪退的现场往往拿不到（这台 ROM 的 logcat 可能是关的），用户装完新版本、
 * 点开、闪退、再点开 —— 如果每次都崩，就等于「装完不可用」。所以这条自愈**与崩溃原因无关**：
 * 只要上次启动没走完，就把最可疑的视觉增强关掉，保证下一次一定能进去，
 * 并在应用内日志里留一条 Error 说明「已自动关闭玻璃叠背景以恢复启动」。
 *
 * 三段式：
 *  1. [markLaunchInProgress]：onCreate（setContent 之前）写标记；
 *  2. [markLaunchFinished]：首页首帧画完之后清标记；
 *  3. [recover]：下次启动时标记还在 → 关开关 + 记一条 Error。
 *
 * 纯逻辑，单测直接跑（[LaunchMarkStorage] 可注入）。
 */
object GlassCrashRecovery {

    /** 日志 tag：与玻璃链路其它日志一致（应用内日志页按它过滤）。 */
    const val TAG: String = "glass"

    /** 写「本次启动开始」标记。 */
    fun markLaunchInProgress(storage: LaunchMarkStorage) {
        storage.putBoolean(KEY_LAUNCH_IN_PROGRESS, true)
    }

    /** 写「本次启动成功画完」标记。 */
    fun markLaunchFinished(storage: LaunchMarkStorage) {
        storage.putBoolean(KEY_LAUNCH_IN_PROGRESS, false)
    }

    /** 上次启动是否没走完（只读判定，不写任何东西）。 */
    fun isLastLaunchUnfinished(storage: LaunchMarkStorage): Boolean =
        storage.getBoolean(KEY_LAUNCH_IN_PROGRESS, false)

    /**
     * 检查并自愈。
     *
     * @return true = 检测到上次启动未完成（本次已把「玻璃叠背景」关掉）
     */
    fun recover(storage: LaunchMarkStorage): Boolean {
        if (!isLastLaunchUnfinished(storage)) return false
        storage.putBoolean(KEY_GLASS_OVER_BACKGROUND, false)
        AppLog.error(
            TAG,
            "已自动关闭「玻璃叠背景」以恢复启动：检测到上次启动未完成（启动标记没有被清除）。" +
                "卡片与底栏已回到不透明兜底；可在「设置 → 外观与界面 → 玻璃叠背景」重新打开。",
        )
        return true
    }
}

