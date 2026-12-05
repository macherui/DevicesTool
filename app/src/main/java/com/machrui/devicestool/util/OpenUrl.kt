package com.machrui.devicestool.util

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 用系统处理器打开一个 URI（`Intent.ACTION_VIEW`）。
 *
 * 抽出来之前，「关于」页、ROM 查询页、临时 Root 页、主界面各写了一遍
 * `runCatching { context.startActivity(Intent(ACTION_VIEW, …)) }`。四处的**失败处理各不相同**，
 * 所以这里只统一「发起 + 返回成败」，提示文案与后续动作仍由调用方决定（不要统一成同一句）：
 *
 *  - 关于页：失败不提示（保持现状）；
 *  - ROM 查询：先过 `RomFormat.openableUrl`，失败给「无法打开链接」；
 *  - 临时 Root：`market://` 商店页，失败给「未安装 / 未启动 Shizuku」；
 *  - 主界面：打开备份所在目录（带 MIME 类型），失败退回「复制路径」。
 */
object OpenUrl {

    /**
     * 打开 [url]；成功返回 true。
     *
     * @param newTask 非 Activity 的 Context 必须带 `FLAG_ACTIVITY_NEW_TASK`。
     * @return 没有任何处理器（ActivityNotFoundException）或抛任何异常时返回 false，**不抛**。
     */
    fun open(context: Context, url: String, newTask: Boolean = false): Boolean =
        open(context, Uri.parse(url), mimeType = null, newTask = newTask)

    /**
     * 打开 [uri]；成功返回 true。
     *
     * @param mimeType 非空时走 `setDataAndType`（如「打开所在目录」）；为空时等价于 `Intent(ACTION_VIEW, uri)`。
     */
    fun open(context: Context, uri: Uri, mimeType: String? = null, newTask: Boolean = false): Boolean {
        val intent = if (mimeType == null) {
            Intent(Intent.ACTION_VIEW, uri)
        } else {
            Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, mimeType) }
        }
        if (newTask) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}
