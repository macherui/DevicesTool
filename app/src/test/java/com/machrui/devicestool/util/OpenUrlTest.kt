package com.machrui.devicestool.util

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [OpenUrl] 的发起行为（Robolectric）。
 *
 * 四个调用点的失败提示文案各不相同（由调用方决定），这里只钉住共享的那部分：
 * ACTION_VIEW、data / MIME、`FLAG_ACTIVITY_NEW_TASK` 只在要求时加、失败返回 false 而不是抛。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenUrlTest {

    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun opensUrlWithActionViewAndNoExtraFlags() {
        assertTrue(OpenUrl.open(activity, "https://example.com/a?b=1&c=2"))
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(Uri.parse("https://example.com/a?b=1&c=2"), intent.data)
        assertNull(intent.type)
        assertEquals(0, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test
    fun newTaskFlagIsAddedOnlyWhenRequested() {
        assertTrue(OpenUrl.open(app, "market://details?id=moe.shizuku.privileged.api", newTask = true))
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("market://details?id=moe.shizuku.privileged.api", intent.data.toString())
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun mimeTypeGoesThroughSetDataAndType() {
        val uri = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ABackup")
        assertTrue(OpenUrl.open(activity, uri, mimeType = "vnd.android.document/directory", newTask = true))
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals("vnd.android.document/directory", intent.type)
        assertEquals(uri, intent.data)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun failureReturnsFalseInsteadOfThrowing() {
        val failing = object : ContextWrapper(activity) {
            override fun startActivity(intent: Intent) {
                throw ActivityNotFoundException("no handler")
            }
        }
        assertFalse(OpenUrl.open(failing, "https://example.com"))
        assertFalse(OpenUrl.open(failing, Uri.parse("content://x"), mimeType = "vnd.android.document/directory", newTask = true))
    }
}
