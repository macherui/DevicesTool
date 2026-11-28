package com.mahcrui.devicestool.romquery

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一条查询历史。
 *
 * 字段对应上游 `DataHelper.SearchHistoryEntry`（设备代号 / 机型名 / 区域 / 渠道 /
 * 安卓版本 / 系统版本号），并按本项目要求补上「查询时间」与「结果条数」。
 */
data class RomQueryHistoryEntry(
    val codeName: String = "",
    val deviceName: String = "",
    val regionLabel: String = RomCatalog.DEFAULT_REGION,
    val carrierLabel: String = RomCatalog.DEFAULT_CARRIER,
    val androidVersion: String = RomCatalog.DEFAULT_ANDROID,
    val systemVersion: String = "",
    /** 查询时间（毫秒时间戳）。 */
    val queriedAt: Long = 0L,
    /** 这次查询返回的结果条数。 */
    val resultCount: Int = 0,
) {

    /**
     * 去重键：只看「查询参数」，与上游 `currentHistory.remove(newEntry)` 的 data class 相等一致。
     * 机型名 / 时间 / 结果条数不参与，同参数以最新一次为准。
     */
    val dedupKey: String
        get() = codeName.lowercase() + "|" + regionLabel + "|" + carrierLabel + "|" +
            androidVersion + "|" + systemVersion.uppercase()

    fun toJson(): JSONObject = JSONObject().apply {
        put("codeName", codeName)
        put("deviceName", deviceName)
        put("regionLabel", regionLabel)
        put("carrierLabel", carrierLabel)
        put("androidVersion", androidVersion)
        put("systemVersion", systemVersion)
        put("queriedAt", queriedAt)
        put("resultCount", resultCount)
    }

    companion object {

        fun fromJson(o: JSONObject): RomQueryHistoryEntry? {
            val codeName = o.optString("codeName")
            if (codeName.isEmpty()) return null
            return RomQueryHistoryEntry(
                codeName = codeName,
                deviceName = o.optString("deviceName"),
                regionLabel = o.optString("regionLabel").ifEmpty { RomCatalog.DEFAULT_REGION },
                carrierLabel = o.optString("carrierLabel").ifEmpty { RomCatalog.DEFAULT_CARRIER },
                androidVersion = o.optString("androidVersion").ifEmpty { RomCatalog.DEFAULT_ANDROID },
                systemVersion = o.optString("systemVersion"),
                queriedAt = o.optLong("queriedAt", 0L),
                resultCount = o.optInt("resultCount", 0),
            )
        }
    }
}

/**
 * 查询历史存储。
 *
 * 上游用 PreferencesStorage 存一段 JSON（`searchHistory` key，最多 8 条，同参数去重后
 * 插到表头）。本项目不引入 Room / DataStore，落成 SharedPreferences 里的一段
 * `org.json` 数组，结构一一对应：
 *
 * ```
 * { "entries": [ { codeName, deviceName, regionLabel, carrierLabel,
 *                  androidVersion, systemVersion, queriedAt, resultCount }, … ] }
 * ```
 *
 * 保留最近 [MAX_ENTRIES] 条；同参数（[RomQueryHistoryEntry.dedupKey]）去重，保留最新。
 */
class RomQueryHistoryStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 读出全部历史（新的在前）。损坏的条目直接跳过，不影响其它条目。 */
    fun load(): List<RomQueryHistoryEntry> {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        // 存的是 { "entries": [...] }，读的时候要连外壳一起解（直接 JSONArray(raw) 会解析失败）
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("entries") ?: return emptyList()
        val out = ArrayList<RomQueryHistoryEntry>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            RomQueryHistoryEntry.fromJson(o)?.let { out.add(it) }
        }
        return out
    }

    /**
     * 记录一次成功查询。
     *
     * 与上游 `updateSearchHistory` 同一套顺序：先删掉同参数的旧条目，再插到表头，
     * 最后把长度裁到 [MAX_ENTRIES]。
     *
     * @return 更新后的整份历史（新的在前），调用方直接拿去刷新 UI。
     */
    fun record(
        form: RomQueryForm,
        resultCount: Int,
        queriedAt: Long = System.currentTimeMillis(),
    ): List<RomQueryHistoryEntry> {
        val entry = RomQueryHistoryEntry(
            codeName = form.codeName.trim().lowercase(),
            deviceName = form.deviceName.trim(),
            regionLabel = form.regionLabel,
            carrierLabel = form.carrierLabel,
            androidVersion = form.androidVersion,
            systemVersion = form.systemVersion.trim().uppercase(),
            queriedAt = queriedAt,
            resultCount = resultCount,
        )
        val list = load().toMutableList()
        list.removeAll { it.dedupKey == entry.dedupKey }
        list.add(0, entry)
        while (list.size > MAX_ENTRIES) list.removeAt(list.size - 1)
        save(list)
        return list
    }

    /** 清空历史。 */
    fun clear() {
        prefs.edit().remove(KEY_ENTRIES).apply()
    }

    private fun save(entries: List<RomQueryHistoryEntry>) {
        val array = JSONArray()
        entries.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_ENTRIES, JSONObject().put("entries", array).toString()).apply()
    }

    companion object {
        /** 保留条数（上游是 8，本项目要求 20）。 */
        const val MAX_ENTRIES: Int = 20

        private const val PREFS = "rom_query_history"
        private const val KEY_ENTRIES = "entries"
    }
}

/** 历史条目的时间标签（文案由 UI 侧映射到 strings，这里只做分段判定）。 */
sealed interface RomHistoryTimeLabel {

    data object JustNow : RomHistoryTimeLabel
    data class MinutesAgo(val minutes: Int) : RomHistoryTimeLabel
    data class HoursAgo(val hours: Int) : RomHistoryTimeLabel
    data object Yesterday : RomHistoryTimeLabel

    /** 更早：`yyyy-MM-dd HH:mm`。 */
    data class Absolute(val text: String) : RomHistoryTimeLabel
}

/**
 * 相对时间判定。
 *
 * 分段：1 分钟内「刚刚」→ 1 小时内「N 分钟前」→ 24 小时内「N 小时前」→
 * 48 小时内「昨天」→ 更早给绝对时间 `yyyy-MM-dd HH:mm`。
 */
object RomQueryHistoryTime {

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60 * MINUTE_MS
    private const val DAY_MS = 24 * HOUR_MS

    fun label(queriedAt: Long, now: Long = System.currentTimeMillis()): RomHistoryTimeLabel {
        val diff = (now - queriedAt).coerceAtLeast(0L)
        return when {
            diff < MINUTE_MS -> RomHistoryTimeLabel.JustNow
            diff < HOUR_MS -> RomHistoryTimeLabel.MinutesAgo((diff / MINUTE_MS).toInt())
            diff < DAY_MS -> RomHistoryTimeLabel.HoursAgo((diff / HOUR_MS).toInt())
            diff < 2 * DAY_MS -> RomHistoryTimeLabel.Yesterday
            else -> RomHistoryTimeLabel.Absolute(format(queriedAt))
        }
    }

    fun format(queriedAt: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(queriedAt))
}
