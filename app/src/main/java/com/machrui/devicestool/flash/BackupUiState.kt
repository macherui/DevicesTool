package com.machrui.devicestool.flash

/** 备份失败在 UI 上的分类（映射到本地化文案，而不是甩一句「备份失败」）。 */
enum class BackupErrorKind {
    /** 没有 root。 */
    NO_ROOT,

    /** 没选分区。 */
    NO_PARTITIONS,

    /** 分区名非法。 */
    INVALID_NAME,

    /** 读分区失败。 */
    READ_FAILED,

    /** 写文件失败。 */
    WRITE_FAILED,

    /** 用户取消。 */
    CANCELLED,

    /** 其它未分类错误。 */
    UNKNOWN,
}

/**
 * 备份页的完整状态。
 *
 * @param running 正在备份
 * @param progress 实时进度（分区、已读字节、总字节、速率）
 * @param result 成功结果（路径 / 大小 / 回退原因 / 条目）
 * @param error 失败分类
 * @param errorDetail 具体原因（可空，追加在分类文案后面）
 * @param log 过程日志（与刷写日志同一个面板）
 */
data class BackupUiState(
    val running: Boolean = false,
    val progress: BackupProgress = BackupProgress(),
    val result: BackupResult? = null,
    val error: BackupErrorKind? = null,
    val errorDetail: String? = null,
    val log: String = "",
) {

    /** 备份成功且已停下。 */
    val succeeded: Boolean get() = !running && result != null
}
