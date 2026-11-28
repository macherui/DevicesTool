package com.machrui.devicestool.ui.component

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.ui.theme.isInDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 背景解码链路的日志 tag（与 AppLog 的其它模块一致，一行一句）。 */
private const val TAG = "background"

/**
 * 「当前有没有自定义背景」——往下传的**只读信号**，不再是一份替换掉的配色。
 *
 * 以前 AppBackgroundHost 会在内容子树里换一份 `Colors`（background alpha 0 / surface 0.88）
 * 让页面「透出背景」，副作用是 miuix 的 Colors 重载不携带 ColorSchemeMode：
 * `MiuixTheme.isDynamicColor`（动态取色判定）失效、卡片表面被整体压暗。
 *
 * 现在只传这个布尔值，由页面自己决定「那层不透明底要不要画」：
 * [com.machrui.devicestool.ui.util.PageScaffold]、[com.machrui.devicestool.ui.util.FeatureWindow]、
 * MainScreen 的根 Scaffold 在它为 true 时画透明底，否则维持原样。
 * 玻璃材质（AppCard 的 glassPanel、玻璃顶栏 / 底栏、对话框）画在内容之上，一行都不用改。
 */
val LocalHasCustomBackground = staticCompositionLocalOf { false }

/**
 * 全应用**唯一**的内容采样层（玻璃的「背景源」）。
 *
 * 由 [AppBackground] 在根层用 `Modifier.layerBackdrop` 记录下来（见该 Composable 的 backdrop 参数），
 * 里面只有**背景图 + scrim**：卡片（[com.machrui.devicestool.ui.util.AppCard]）与底栏玻璃从这里采样，
 * 于是它们看到的是「自己身下那块被模糊的壁纸」，而不是一块不透明兜底色。
 *
 * 为什么记录层里**不含页面内容与玻璃面板本身**：
 *  1. 玻璃面板一旦落在被记录的子树里，采样结果就会包含它自己（自采样）——面板边缘出现自身模糊、
 *     逐帧叠加后是一圈发脏的光晕；官方示例里采样者永远在记录层之外；
 *  2. 这个应用里「页面内容」几乎全是有玻璃材质的卡片，把内容录进来等于把玻璃录进来，
 *     与第 1 条直接冲突；
 *  3. 只录背景图时，记录层的尺寸 / 内容都稳定（页面滚动不会让录制内容抖动），采样更省也更稳。
 *
 * 为 null（没有自定义背景 / 设备画不了 RuntimeShader / API < 33）时，
 * 卡片与底栏都退回改动前的行为：[com.machrui.devicestool.ui.util.AppCard] 走不透明兜底填充，
 * 底栏继续用页面记录层（[com.machrui.devicestool.ui.util.LocalPageBackdrop] 那条链路）。
 */
val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** 自定义背景成功解码并绘制出来时，这张图的测试 tag（截图测试用来等解码完成）。 */
const val BACKGROUND_IMAGE_TEST_TAG: String = "app-custom-background-image"

/** 压在图片上的那层 scrim 的测试 tag（用来断言「强度 0 时这层根本没画」）。 */
const val BACKGROUND_SCRIM_TEST_TAG: String = "app-custom-background-scrim"

/**
 * 计算压在图上的 scrim 颜色 —— **纯函数**，单测直接跑。
 *
 *  - 亮色主题用 surface（近白）：正文是深色，压在浅色 scrim 上最稳；
 *  - 暗色主题用 background（近黑）：同理保证浅色文字可读；
 *  - 透明度就是用户选的「遮挡强度」：0 = 全透明（调用方据此跳过这一层），1 = 完全盖住。
 */
fun backgroundScrimColor(
    light: Boolean,
    surface: Color,
    background: Color,
    scrimAlpha: Float,
): Color = (if (light) surface else background).copy(alpha = scrimAlpha.coerceIn(0f, 1f))

/**
 * 自定义背景（选一张图片铺满整屏）的「回退判定」与「下采样参数」——**纯函数**，单测直接跑。
 *
 * 抽出来是因为这几件事决定「画不画图」：功能没开 / uri 是空串 / uri 根本取不到（损坏或权限丢失），
 * 三种情况都必须**静默回退纯色背景**，不能崩、也不能画成一块黑。
 */
object BackgroundImageSupport {

    /** 允许打开的文件来源：SAF 选图给 content://，测试 / 旧数据可能是 file: 或资源 uri。 */
    private val SUPPORTED_SCHEMES = setOf("content", "file", "android.resource")

    /** 功能开关 + uri 两者都成立时才去解码。 */
    fun isDrawable(enabled: Boolean, uri: String?): Boolean = enabled && !uri.isNullOrBlank()

    /**
     * uri 是否还「取得到」：空串 / 没有 scheme / scheme 后面没有内容 / scheme 不认识都算损坏。
     *
     * 刻意**不碰 android.net.Uri**（也不打日志）：这是纯字符串判定，所以能在纯 JVM 单测里
     * 直接覆盖「uri 为空 / 损坏 → 回退」这条路径；真正的失败原因在
     * [decodeBackgroundBitmap] 里统一打一条 Warn。
     */
    fun isSupportedUri(uri: String?): Boolean {
        val text = uri?.trim().orEmpty()
        if (text.isEmpty()) return false
        val separator = text.indexOf(':')
        // separator < 1：没有 scheme（分隔符在 0 位或根本没有）
        // separator == text.lastIndex：只有「content:」这种没有主体的半截 uri
        if (separator < 1 || separator == text.lastIndex) return false
        return text.substring(0, separator).lowercase() in SUPPORTED_SCHEMES
    }

    /**
     * 按目标宽度算 BitmapFactory.Options.inSampleSize / ImageDecoder.setTargetSampleSize 用的采样率。
     *
     * 判据是**像素预算**：解码后的像素数不超过 3 倍「屏宽²」（约 3 屏的像素量）。
     *
     *  - 手机壁纸 1080x2400（2.6MP）在 1080px 屏上**不降档**——再降铺满时就会糊；
     *  - 4000x3000 的 12MP 照片降到 2000x1500（3MP），4K 照片也不会整张进内存；
     *  - 8000x6000 的 48MP 原图降到 2000x1500：再大的图也落在同一条线上。
     *
     * 采样率取 2 的幂（BitmapFactory 只认 2 的幂）。
     *
     * @return 恒 >= 1（1 = 不采样），坏输入（0 / 负数）按 1 处理
     */
    fun sampleSize(sourceWidth: Int, sourceHeight: Int, targetWidth: Int): Int {
        val width = maxOf(sourceWidth, 1).toLong()
        val height = maxOf(sourceHeight, 1).toLong()
        val target = maxOf(targetWidth, 1).toLong()
        val budget = target * target * 3
        var sample = 1
        while ((width / sample) * (height / sample) > budget) {
            sample *= 2
        }
        return sample
    }
}

/**
 * 解码自定义背景图。
 *
 * - API 33+：先走 [ImageDecoder]（顺带按 EXIF 纠正方向），并强制软件位图
 *   （ALLOCATOR_SOFTWARE）—— 硬件位图不能直接交给 Compose 的 [Image] 画；它失败时
 *   退回 [BitmapFactory]；
 * - API 24..32：直接 [BitmapFactory]，先读 bounds 再按 [BackgroundImageSupport.sampleSize]
 *   下采样解码。
 *
 * 任何失败（uri 失效、权限被系统收回、文件不是图片、OOM）都返回 null 并打一条 Warn，
 * 调用方据此回退纯色背景 —— **不抛异常、不弹窗**。
 */
internal fun decodeBackgroundBitmap(context: Context, uriText: String, targetWidthPx: Int): Bitmap? {
    if (!BackgroundImageSupport.isSupportedUri(uriText)) {
        AppLog.warn(TAG, "自定义背景 uri 不可用，回退纯色背景：" + uriText)
        return null
    }
    val uri = Uri.parse(uriText)
    val target = maxOf(targetWidthPx, 1)
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // 先走 ImageDecoder（能按 EXIF 纠正方向）；个别文件 / 个别 ROM 上它可能直接抛，
            // 那一步失败就退回 BitmapFactory，而不是让整张背景就此消失。
            runCatching { decodeWithImageDecoder(context, uri, target) }.getOrNull()
                ?: decodeWithBitmapFactory(context, uri, target)
        } else {
            decodeWithBitmapFactory(context, uri, target)
        }
    }.onFailure { error ->
        AppLog.warn(
            TAG,
            "自定义背景解码失败，回退纯色背景：" + uriText +
                " (" + error.javaClass.simpleName + ": " + error.message + ")",
        )
    }.getOrNull()
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun decodeWithImageDecoder(context: Context, uri: Uri, targetWidthPx: Int): Bitmap? {
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        // 软件位图才能交给 Compose 画；硬件位图会在 Image() 里抛异常
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val sample = BackgroundImageSupport.sampleSize(info.size.width, info.size.height, targetWidthPx)
        if (sample > 1) decoder.setTargetSampleSize(sample)
    }
}

private fun decodeWithBitmapFactory(context: Context, uri: Uri, targetWidthPx: Int): Bitmap? {
    // 第一遍只读尺寸（inJustDecodeBounds 不解码像素，几乎不占内存）
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, bounds)
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply {
        inSampleSize = BackgroundImageSupport.sampleSize(bounds.outWidth, bounds.outHeight, targetWidthPx)
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, options)
    }
}

/**
 * 应用背景层：**铺满整屏的图片 + 一层主题色 scrim**，内容画在它们之上。
 *
 * 三件事按需求固定下来：
 *  1. 图用 [ContentScale.Crop] 铺满（[Modifier.fillMaxSize]），不留黑边、不拉伸变形；
 *  2. scrim 用主题色 + **用户可调的遮挡强度**（设置页「背景遮挡强度」）：亮色主题 surface、
 *     暗色主题 background，alpha 就是用户选的值 —— 图片再怎么花，标题与正文依旧可读；
 *     强度为 0 时这一层**根本不画**（图片原样透出）；
 *  3. 解码在下采样后完成（目标宽度 = 屏宽像素），4K 原图不会因为「先整张解码再缩」而 OOM。
 *
 * 解码失败 / uri 失效 / 功能关闭：只画一层主题底色（= 原来的纯色背景），静默回退。
 *
 * 另外这里也是全应用**唯一**的内容采样层：图 + scrim 被 [layerBackdrop] 记录进 [backdrop]，
 * 卡片 / 底栏玻璃都从它采样（见 [LocalGlassBackdrop]）。
 *
 * @param enabled 是否启用自定义背景（MainScreen 传「设置里有 uri」）
 * @param uri 图片 uri（content:// / file://）；null 或空串等同未设置
 * @param scrimAlpha 遮挡强度 = 设置里的「背景遮挡强度」（0f..0.95f；0 = 不画这一层）
 * @param backdrop 玻璃采样源；null = 不记录（没有自定义背景 / 设备画不了 RuntimeShader）
 * @param content 页面内容
 */
@Composable
fun AppBackground(
    enabled: Boolean,
    uri: String?,
    scrimAlpha: Float,
    backdrop: LayerBackdrop? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val dark = isInDarkTheme()
    // 就是外层（DevicesToolTheme）那份配色：MainScreen 不再往内容子树里换 Colors
    // （那份「背景透明化」的 hack 已删除），所以这里读到的一直是原样、不透明的主题色。
    val scheme = MiuixTheme.colorScheme

    // 目标解码宽度 = 屏宽像素（4K 图按它下采样，见 BackgroundImageSupport.sampleSize）
    val density = LocalDensity.current
    val screenWidthPx = with(density) {
        LocalConfiguration.current.screenWidthDp.dp.roundToPx()
    }
    val drawable = BackgroundImageSupport.isDrawable(enabled, uri)
    val uriText = uri

    // 解码放 produceState 里：换图 / 旋转（屏宽变了）都会重新解码一次
    val bitmap by produceState<Bitmap?>(
        initialValue = null,
        drawable,
        uriText,
        screenWidthPx,
    ) {
        value = if (!drawable || uriText == null) {
            null
        } else {
            withContext(Dispatchers.IO) { decodeBackgroundBitmap(context, uriText, screenWidthPx) }
        }
    }

    val scrimStrength = scrimAlpha.coerceIn(0f, 1f)
    val scrimColor = backgroundScrimColor(
        light = !dark,
        surface = scheme.surface,
        background = scheme.background,
        scrimAlpha = scrimStrength,
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(scheme.background),
    ) {
        // —— 唯一的记录层：只有「背景图 + scrim」 ——
        // 卡片与底栏玻璃从这一层采样（LocalGlassBackdrop）。它们自己**不在**这一层里，
        // 所以采样到的永远是身下的壁纸，不会把自己模糊进去（自采样）。
        // backdrop == null（没有自定义背景 / API<33 / 画不了 RuntimeShader）时不挂记录修饰符：
        // 连这一层的录制开销都不发生，卡片与底栏退回改动前的不透明兜底。
        Box(
            Modifier
                .fillMaxSize()
                .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
        ) {
            val image = bitmap
            if (image != null) {
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(BACKGROUND_IMAGE_TEST_TAG),
                )
                // 强度 0 = 用户要「图片原样」：这一层直接不组合（而不是画一个全透明的 Box）
                if (scrimStrength > 0f) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(scrimColor)
                            .testTag(BACKGROUND_SCRIM_TEST_TAG),
                    )
                }
            }
        }
        content()
    }
}
