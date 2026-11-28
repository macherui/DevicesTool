package com.mahcrui.devicestool.ui.component

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 背景解码链路的回退行为（Robolectric：真实 ContentResolver + 真实图形栈）。
 *
 * 这里盯的是「**坏输入不许炸、只许安静地回退**」：uri 失效、文件不是图片、scheme 不认识，
 * 一律返回 null（调用方据此画纯色背景），而不是抛异常把整页带走。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AppBackgroundDecodeTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 生成一张 64x64 的洋红 / 青色棋盘 PNG（小而花的图，最容易看出有没有画上去）。 */
    private fun writePng(width: Int, height: Int, name: String = "bg.png"): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (x in 0 until width) {
            for (y in 0 until height) {
                bitmap.setPixel(x, y, if ((x / 8 + y / 8) % 2 == 0) Color.MAGENTA else Color.CYAN)
            }
        }
        val file = File(context.cacheDir, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    @Test
    fun decodesAFileUriWithoutUpscaling() {
        val file = writePng(64, 64)
        val bitmap = decodeBackgroundBitmap(context, Uri.fromFile(file).toString(), 1080)
        assertNotNull("合法的 file:// 图片必须能解码出来", bitmap)
        // 小图不放大：解码后仍是原尺寸（只有大图才按 sampleSize 降档）
        assertEquals(64, bitmap!!.width)
        assertEquals(64, bitmap.height)
    }

    @Test
    fun contentUriThatNoLongerExistsFallsBackToNull() {
        // 权限被收回 / 文件被删之后，SAF 的 content:// 就是这种「能 parse、打不开」
        assertNull(decodeBackgroundBitmap(context, "content://media/external/images/media/999999", 1080))
    }

    @Test
    fun fileThatIsNotAnImageFallsBackToNull() {
        val notAnImage = File(context.cacheDir, "not-an-image.png")
        notAnImage.writeText("this is definitely not a png")
        assertNull(decodeBackgroundBitmap(context, Uri.fromFile(notAnImage).toString(), 1080))
    }

    @Test
    fun unsupportedSchemeFallsBackToNull() {
        assertNull(decodeBackgroundBitmap(context, "https://example.com/bg.png", 1080))
        assertNull(decodeBackgroundBitmap(context, "", 1080))
        assertNull(decodeBackgroundBitmap(context, "content:", 1080))
    }

    @Test
    fun downsampleKeepsLargeImagesUnderControl() {
        // 4000x2000 的「4K 级」原图：屏宽 1080 时采样率必须是 2 档（否则就是整张解码进内存）
        assertEquals(2, BackgroundImageSupport.sampleSize(4000, 2000, 1080))
        val file = writePng(400, 200, "wide.png")
        val bitmap = decodeBackgroundBitmap(context, Uri.fromFile(file).toString(), 1080)
        assertNotNull(bitmap)
        assertTrue("解码结果不该被放大", bitmap!!.width <= 400)
    }
}
