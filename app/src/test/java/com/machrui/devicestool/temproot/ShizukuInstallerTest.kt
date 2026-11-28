package com.machrui.devicestool.temproot

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 内置 Shizuku 安装器的纯 JVM 部分：内置版本、版本比较、asset 拷贝 + sha256 校验、体积文案。
 *
 * 这一组不依赖 Robolectric：被测函数只碰 java.io 与字符串。需要 PackageManager /
 * FileProvider 的两组断言在同文件的 [ShizukuInstallerAndroidTest] 里。
 */
class ShizukuInstallerTest {

    /** "hello" 的 sha256（公开测试向量，与被测实现无关，避免自证）。 */
    private val hello = "hello".toByteArray(StandardCharsets.UTF_8)
    private val helloSha256 = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"

    private fun tempDir(tag: String): File =
        File(System.getProperty("java.io.tmpdir"), "shizuku-" + tag + "-" + System.nanoTime())
            .apply { mkdirs() }

    // ———— 内置版本（与 assets 里的文件一一对应）————

    @Test
    fun bundledVersionAndAssetPathArePinned() {
        assertEquals("13.6.0", ShizukuInstaller.bundledVersion())
        assertEquals("13.6.0", ShizukuInstaller.BUNDLED_VERSION)
        assertEquals("shizuku/shizuku-v13.6.0.apk", ShizukuInstaller.ASSET_PATH)
        assertEquals("shizuku", ShizukuInstaller.CACHE_SUBDIR)
        assertEquals(2_571_773L, ShizukuInstaller.bundledSizeBytes())
        assertEquals("2.5 MB", ShizukuInstaller.bundledSizeLabel())
        assertEquals(64, ShizukuInstaller.EXPECTED_SHA256.length)
    }

    // ———— asset 拷贝 + 校验（假的 asset 流）————

    @Test
    fun copyAssetWritesTheExactBytesAndPassesVerification() {
        val target = File(tempDir("ok"), "shizuku-v13.6.0.apk")
        val written = ShizukuInstaller.copyAsset(
            ByteArrayInputStream(hello),
            target,
            hello.size.toLong(),
            helloSha256,
        )
        assertEquals(target, written)
        assertTrue(target.isFile)
        assertArrayEquals(hello, target.readBytes())
        assertEquals(helloSha256, ShizukuInstaller.sha256Hex(target))
    }

    @Test
    fun copyAssetCreatesTheCacheSubdirectory() {
        val target = File(File(tempDir("mkdir"), "cache/shizuku"), "shizuku-v13.6.0.apk")
        ShizukuInstaller.copyAsset(ByteArrayInputStream(hello), target, hello.size.toLong(), helloSha256)
        assertTrue(target.isFile)
    }

    @Test
    fun copyAssetRejectsWrongSizeAndDeletesTheFile() {
        val target = File(tempDir("size"), "shizuku-v13.6.0.apk")
        var failure: ShizukuInstallError? = null
        try {
            ShizukuInstaller.copyAsset(ByteArrayInputStream(hello), target, hello.size.toLong() + 1, helloSha256)
        } catch (t: ShizukuInstallError) {
            failure = t
        }
        assertNotNull("大小不符必须报错", failure)
        assertTrue(failure!!.message!!.contains("大小"))
        assertFalse("校验失败要删掉半截文件", target.exists())
    }

    @Test
    fun copyAssetRejectsWrongChecksumAndDeletesTheFile() {
        val target = File(tempDir("sha"), "shizuku-v13.6.0.apk")
        var failure: ShizukuInstallError? = null
        try {
            ShizukuInstaller.copyAsset(
                ByteArrayInputStream(hello),
                target,
                hello.size.toLong(),
                "0000000000000000000000000000000000000000000000000000000000000000",
            )
        } catch (t: ShizukuInstallError) {
            failure = t
        }
        assertNotNull("sha256 不符必须报错", failure)
        assertTrue(failure!!.message!!.contains("sha256"))
        assertFalse(target.exists())
    }

    @Test
    fun verifyRejectsMissingFile() {
        var failure: ShizukuInstallError? = null
        try {
            ShizukuInstaller.verify(File(tempDir("missing"), "nope.apk"))
        } catch (t: ShizukuInstallError) {
            failure = t
        }
        assertNotNull(failure)
    }

    @Test
    fun sha256MatchesThePublicVector() {
        val file = File(tempDir("vector"), "hello.txt").apply { writeBytes(hello) }
        assertEquals(helloSha256, ShizukuInstaller.sha256Hex(file))
    }

    // ———— 版本比较（未安装 / 相同 / 更旧 / 更新）————

    @Test
    fun normalizeVersionStripsBuildSuffix() {
        assertEquals("13.6.0", ShizukuInstaller.normalizeVersion("13.6.0.r1086.2650830c"))
        assertEquals("13.6", ShizukuInstaller.normalizeVersion("13.6"))
        assertEquals("13.6.0", ShizukuInstaller.normalizeVersion(" 13.6.0 "))
        assertNull(ShizukuInstaller.normalizeVersion(null))
        assertNull(ShizukuInstaller.normalizeVersion("   "))
        assertNull(ShizukuInstaller.normalizeVersion("nightly"))
    }

    @Test
    fun compareVersionsOrdersNumericSegments() {
        assertTrue(ShizukuInstaller.compareVersions("13.5.0", "13.6.0") < 0)
        assertTrue(ShizukuInstaller.compareVersions("13.6.0", "13.5.0") > 0)
        assertEquals(0, ShizukuInstaller.compareVersions("13.6.0", "13.6.0"))
        assertEquals(0, ShizukuInstaller.compareVersions("13.6", "13.6.0"))
        assertEquals(0, ShizukuInstaller.compareVersions("13.6.0.r1086.2650830c", "13.6.0"))
        // 数字段比较，不是字典序：13.10 > 13.9
        assertTrue(ShizukuInstaller.compareVersions("13.10.0", "13.9.0") > 0)
        assertTrue(ShizukuInstaller.compareVersions("14", "13.99.99") > 0)
    }

    @Test
    fun shouldOfferUpdateMatrix() {
        assertFalse("没装不算「可更新」", ShizukuInstaller.shouldOfferUpdate(null))
        assertTrue("更旧 -> 可更新", ShizukuInstaller.shouldOfferUpdate("13.5.0"))
        assertFalse("同版本（带构建后缀）-> 不提示", ShizukuInstaller.shouldOfferUpdate("13.6.0.r1086.2650830c"))
        assertFalse("同版本 -> 不提示", ShizukuInstaller.shouldOfferUpdate("13.6.0"))
        assertFalse("设备上更新 -> 不提示", ShizukuInstaller.shouldOfferUpdate("13.7.0"))
    }

    @Test
    fun formatBytesIsHumanReadable() {
        assertEquals("512 B", ShizukuInstaller.formatBytes(512))
        assertEquals("12 KB", ShizukuInstaller.formatBytes(12_288))
        assertEquals("2.5 MB", ShizukuInstaller.formatBytes(2_571_773))
    }

    // ———— FileProvider 配置（只暴露 cache/shizuku，不扩大范围）————

    /** 从 user.dir 向上找模块根（含 src/main/res/values/strings.xml 的目录）。 */
    private fun moduleRoot(): File {
        var dir: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (dir != null) {
            if (File(dir, "src/main/res/values/strings.xml").isFile) return dir
            dir = dir.parentFile
        }
        error("找不到模块根：从 user.dir=" + System.getProperty("user.dir") + " 向上没有 src/main/res/values/strings.xml")
    }

    @Test
    fun filePathsExposeOnlyTheTwoCacheSubdirectories() {
        val xml = File(moduleRoot(), "src/main/res/xml/file_paths.xml")
            .readText(StandardCharsets.UTF_8)
        val declared = Regex("""<cache-path\s+name="([^"]+)"\s+path="([^"]+)"\s*/>""")
            .findAll(xml)
            .map { it.groupValues[1] to it.groupValues[2] }
            .toList()
        assertEquals(
            listOf("updates" to "updates/", "shizuku" to "shizuku/"),
            declared,
        )
        // 只允许 cache-path：files-path / external-* / root-path 都会把暴露范围放大
        assertFalse("不能暴露 filesDir", xml.contains("<files-path"))
        assertFalse("不能暴露外部存储", xml.contains("<external-path"))
        assertFalse("不能暴露外部缓存", xml.contains("<external-cache-path"))
        assertFalse("不能暴露 / 根目录", xml.contains("<root-path"))
    }

    @Test
    fun manifestDeclaresTheFileProvider() {
        val manifest = File(moduleRoot(), "src/main/AndroidManifest.xml")
            .readText(StandardCharsets.UTF_8)
        assertTrue("Manifest 必须声明 FileProvider", manifest.contains("androidx.core.content.FileProvider"))
        assertTrue("authority 必须是 <applicationId>.fileprovider", manifest.contains(".fileprovider"))
        assertTrue("FileProvider 必须指向 @xml/file_paths", manifest.contains("@xml/file_paths"))
        assertEquals(".fileprovider", ShizukuInstaller.FILE_PROVIDER_SUFFIX)
    }
}

/**
 * 需要 Android 环境的部分（Robolectric 提供 PackageManager / Intent）。
 *
 * 覆盖两件事：
 *  1. [ShizukuInstaller.installedVersion] 的四种情形（未安装 / 相同 / 更旧 / 更新）；
 *  2. 安装 intent 的 action / type / flags，以及「安装未知应用」跳转与项目主页链接。
 *
 * FileProvider.getUriForFile 在 Robolectric 下不可用（cacheDir 与测试进程不一致，
 * 既有 updates 根同样失败），所以「只暴露 cache/shizuku」由纯 JVM 的配置断言覆盖。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShizukuInstallerAndroidTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun installManager(
        versionName: String,
        packageName: String = "moe.shizuku.privileged.api",
    ) {
        val info = PackageInfo().apply {
            this.packageName = packageName
            this.versionName = versionName
            this.versionCode = 1086
            this.applicationInfo = ApplicationInfo().apply {
                this.packageName = packageName
                this.flags = 0
            }
        }
        shadowOf(context.packageManager).installPackage(info)
    }

    // ———— installedVersion：未安装 / 相同 / 更旧 / 更新 ————

    @Test
    fun notInstalledGivesNull() {
        assertNull(ShizukuInstaller.installedVersion(context))
        assertFalse(ShizukuInstaller.shouldOfferUpdate(ShizukuInstaller.installedVersion(context)))
    }

    @Test
    fun sameVersionIsNormalizedFromTheBuildSuffix() {
        installManager("13.6.0.r1086.2650830c")
        assertEquals("13.6.0", ShizukuInstaller.installedVersion(context))
        assertFalse(ShizukuInstaller.shouldOfferUpdate(ShizukuInstaller.installedVersion(context)))
    }

    @Test
    fun olderVersionOffersAnUpdate() {
        installManager("13.5.2")
        assertEquals("13.5.2", ShizukuInstaller.installedVersion(context))
        assertTrue(ShizukuInstaller.shouldOfferUpdate(ShizukuInstaller.installedVersion(context)))
    }

    @Test
    fun newerVersionDoesNotOfferAnUpdate() {
        installManager("13.7.0")
        assertEquals("13.7.0", ShizukuInstaller.installedVersion(context))
        assertFalse(ShizukuInstaller.shouldOfferUpdate(ShizukuInstaller.installedVersion(context)))
    }

    @Test
    fun legacyManagerPackageNameIsAlsoRecognized() {
        installManager("13.4.0", "moe.shizuku.manager")
        assertEquals("13.4.0", ShizukuInstaller.installedVersion(context))
    }

    // ———— 安装 intent ————

    /**
     * 兜底 intent：与 [ShizukuInstaller.installIntentFor] 同一个 uri，只换 action。
     *
     * 说明：`installIntent(context, apk)` / `installIntents(...)` 里的
     * FileProvider.getUriForFile 在 Robolectric 下必然抛 IllegalArgumentException
     * （它解析出的 cacheDir 与测试进程的 cacheDir 不是同一个，连既有的 updates 根也一样），
     * 属于测试环境限制而不是配置错误。所以「FileProvider 只暴露 cache/shizuku」这条改用
     * 配置断言覆盖：见 [ShizukuInstallerTest.filePathsExposeOnlyTheTwoCacheSubdirectories]
     * 与 [ShizukuInstallerTest.manifestDeclaresTheFileProvider]。
     */
    @Test
    fun fallbackInstallIntentKeepsActionTypeAndFlags() {
        val uri = android.net.Uri.parse("content://com.machrui.devicestool.fileprovider/shizuku/x.apk")
        @Suppress("DEPRECATION")
        val intent = ShizukuInstaller.fallbackInstallIntentFor(uri)
        @Suppress("DEPRECATION")
        assertEquals(Intent.ACTION_INSTALL_PACKAGE, intent.action)
        assertEquals(ShizukuInstaller.MIME_APK, intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(uri, intent.data)
    }

    @Test
    fun installIntentForKeepsActionTypeAndFlagsWithoutFileProvider() {
        val uri = android.net.Uri.parse("content://com.machrui.devicestool.fileprovider/shizuku/x.apk")
        val intent = ShizukuInstaller.installIntentFor(uri)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(ShizukuInstaller.MIME_APK, intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(uri, intent.data)
    }

    @Test
    fun unknownSourcesIntentOpensThisAppsSwitch() {
        val intent = ShizukuInstaller.unknownSourcesIntent(context)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
        assertEquals("package:" + context.packageName, intent.data.toString())
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun projectIntentOpensTheUpstreamRepository() {
        val intent = ShizukuInstaller.projectIntent()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://github.com/RikkaApps/Shizuku", intent.data.toString())
    }
}
