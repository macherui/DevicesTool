package com.machrui.devicestool.ui.screen

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.ui.component.miuix.effect.BgEffectBackground
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.BlurredBar
import com.machrui.devicestool.ui.util.GlassPageBar
import com.machrui.devicestool.ui.util.LocalOs4Ui
import com.machrui.devicestool.ui.util.LocalPageBackdrop
import com.machrui.devicestool.ui.util.PageBackButton
import com.machrui.devicestool.ui.util.nextCard
import com.machrui.devicestool.ui.util.pageColumn
import com.machrui.devicestool.ui.util.pageScrollModifiers
import com.machrui.devicestool.ui.util.rememberBlurBackdrop
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Next
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.sin
import kotlin.random.Random

private const val AUTHOR_NAME = "machrui"
private const val AUTHOR_PROFILE_URL = "https://www.coolapk.com/u/39573437"
private const val AUTHOR_PROFILE_DISPLAY = "www.coolapk.com/u/39573437"

private fun openUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/** 卡片配色：半透明 surfaceContainer，让底下的流动背景透出来（对齐参考项目 aboutCardColors）。 */
@Composable
private fun aboutCardColors() = CardDefaults.defaultColors(
    MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f),
)

/**
 * 「关于」页 —— 版式对齐 HyperMusicCover（main 分支）的 AboutPage：
 *
 *  - 背景是移植回来的 HyperOS 设置页同款流动 AGSL 背景（[BgEffectBackground]），整页铺满，
 *    卡片半透明，滚动时背景随之移动；
 *  - 顶栏按 OS4 / OS3 分成玻璃顶栏与渐进模糊顶栏，返回按钮仍走 [onBack]
 *    （与 [com.machrui.devicestool.ui.util.PageScaffold] 的 onBack 同一个出口）；
 *  - 品牌头（logo + 应用名 + 版本号）—— logo 连点 10 次 / 版本连点 5 次出彩带；
 *  - 作者卡、许可、致谢三组卡片，点击跳转对应页面；
 *  - 底部版权行。
 */
@Composable
fun AboutScreen(
    dynamicBackground: Boolean = true,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val version = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
    }

    BackHandler(onBack = onBack)

    var iconTaps by remember { mutableIntStateOf(0) }
    var versionTaps by remember { mutableIntStateOf(0) }
    var confettiKey by remember { mutableIntStateOf(0) }

    val title = stringResource(R.string.about_title)
    val scrollBehavior = MiuixScrollBehavior()
    // 内容层采样源：OS4 玻璃顶栏 / OS3 渐进模糊条都从这里取样，背景本身也录进这一层
    val backdrop = rememberBlurBackdrop()
    val os4 = LocalOs4Ui.current

    CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
        Scaffold(
            // 页面底色交给流动背景，Scaffold 自己不再铺不透明底
            containerColor = Color.Transparent,
            topBar = {
                if (os4) {
                    GlassPageBar(
                        title = title,
                        backdrop = backdrop,
                        scrollBehavior = scrollBehavior,
                        onBack = onBack,
                    )
                } else {
                    BlurredBar(
                        backdrop = backdrop,
                        blurEnabled = backdrop != null,
                        scrollBehavior = scrollBehavior,
                    ) {
                        TopAppBar(
                            title = title,
                            color = Color.Transparent,
                            scrollBehavior = scrollBehavior,
                            navigationIcon = { PageBackButton(onBack) },
                        )
                    }
                }
            },
            contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Horizontal),
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
            ) {
                // HyperOS 设置页同款流动背景：整页铺满，内容层画在它上面
                BgEffectBackground(
                    dynamicBackground = dynamicBackground,
                    isFullSize = true,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    LazyColumn(
                        overscrollEffect = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .pageScrollModifiers(
                                showTopAppBar = true,
                                topAppBarScrollBehavior = scrollBehavior,
                            ),
                        contentPadding = PaddingValues(
                            top = innerPadding.calculateTopPadding(),
                            bottom = innerPadding.calculateBottomPadding() + 28.dp,
                        ),
                    ) {
                        pageColumn {
                            Column(verticalArrangement = Arrangement.Top) {
                                // 品牌头（logo / 版本连点彩蛋）
                                AboutBrandHeader(
                                    version = version,
                                    onLogoClick = {
                                        iconTaps++
                                        if (iconTaps >= 10) {
                                            iconTaps = 0
                                            confettiKey++
                                        }
                                    },
                                    onVersionClick = {
                                        versionTaps++
                                        if (versionTaps >= 5) {
                                            versionTaps = 0
                                            confettiKey++
                                        }
                                    },
                                )

                                // 作者卡：点击跳转酷安主页
                                SmallTitle(text = stringResource(R.string.about_section_author))
                                AboutGlassCard {
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable { openUrl(context, AUTHOR_PROFILE_URL) }
                                            .padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Image(
                                            painter = painterResource(R.drawable.about_avatar),
                                            contentDescription = null,
                                            modifier = Modifier
                                                .size(52.dp)
                                                .clip(CircleShape),
                                        )
                                        Column(Modifier.padding(start = 14.dp).weight(1f)) {
                                            Text(
                                                text = AUTHOR_NAME,
                                                style = MiuixTheme.textStyles.body1,
                                                fontWeight = FontWeight.Bold,
                                                color = MiuixTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                text = AUTHOR_PROFILE_DISPLAY,
                                                style = MiuixTheme.textStyles.body2,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                modifier = Modifier.padding(top = 3.dp),
                                            )
                                        }
                                        Icon(
                                            // 旧 MiuixIcons.Basic.ArrowRight（偏好项右箭头）在符号库里没有同名图标，
                                            // 库自身的 ArrowPreference 用的就是 Next + Light 字重，这里与之一致。
                                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Next, weight = SymbolWeights.Light),
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }

                                // 许可
                                SmallTitle(text = stringResource(R.string.about_section_license))
                                AboutGlassCard {
                                    ArrowPreference(
                                        title = "GNU General Public License v3.0",
                                        summary = "www.gnu.org/licenses/gpl-3.0.html",
                                        onClick = {
                                            openUrl(context, "https://www.gnu.org/licenses/gpl-3.0.html")
                                        },
                                    )
                                }

                                // 致谢
                                SmallTitle(text = stringResource(R.string.about_section_credits))
                                AboutGlassCard {
                                    ArrowPreference(
                                        title = "HyperMusicCover",
                                        summary = "github.com/zyl6932/HyperMusicCover",
                                        onClick = {
                                            openUrl(context, "https://github.com/zyl6932/HyperMusicCover")
                                        },
                                    )
                                    ArrowPreference(
                                        title = "HyperChanger",
                                        summary = "github.com/ColdP/HyperChanger",
                                        onClick = {
                                            openUrl(context, "https://github.com/ColdP/HyperChanger")
                                        },
                                    )
                                    ArrowPreference(
                                        title = "HyperCeiler",
                                        summary = "github.com/ReChronoRain/HyperCeiler",
                                        onClick = {
                                            openUrl(context, "https://github.com/ReChronoRain/HyperCeiler")
                                        },
                                    )
                                    ArrowPreference(
                                        title = "MIUIX",
                                        summary = "github.com/compose-miuix-ui/miuix",
                                        onClick = {
                                            openUrl(context, "https://github.com/compose-miuix-ui/miuix")
                                        },
                                    )
                                    ArrowPreference(
                                        title = "KernelSU Manager",
                                        summary = "github.com/tiann/KernelSU",
                                        onClick = {
                                            openUrl(context, "https://github.com/tiann/KernelSU")
                                        },
                                    )
                                    ArrowPreference(
                                        title = "AnyKernel3",
                                        summary = "github.com/osm0sis/AnyKernel3",
                                        onClick = {
                                            openUrl(context, "https://github.com/osm0sis/AnyKernel3")
                                        },
                                    )
                                    ArrowPreference(
                                        title = "Horizon Kernel Flasher",
                                        summary = "github.com/libxzr/HorizonKernelFlasher",
                                        onClick = {
                                            openUrl(context, "https://github.com/libxzr/HorizonKernelFlasher")
                                        },
                                    )
                                }

                                // 版权行
                                Text(
                                    text = "© 2026 machrui",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = .56f),
                                    modifier = Modifier.padding(start = 12.dp),
                                )

                                Spacer(Modifier.height(16.dp))
                            }
                        }
                    }

                    // 版本连点彩带（对齐参考项目 CompletionConfetti）
                    if (confettiKey > 0) {
                        CompletionConfetti(
                            playKey = confettiKey,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

/** 品牌头：方角 logo + 应用名 + 版本号（对齐参考项目 AboutPage 的 logo 区）。 */
@Composable
private fun AboutBrandHeader(
    version: String,
    onLogoClick: () -> Unit,
    onVersionClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 44.dp, bottom = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_about_logo),
            contentDescription = null,
            modifier = Modifier
                .size(100.dp)
                .clip(RoundedCornerShape(26.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onLogoClick,
                ),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.app_name),
            fontSize = 34.sp,
            lineHeight = 40.sp,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onBackground,
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onVersionClick,
            ),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = version,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/** 半透明卡片（流动背景透出）：与页面其它卡统一走 [nextCard] 间距。 */
@Composable
private fun AboutGlassCard(content: @Composable () -> Unit) {
    AppCard(modifier = Modifier.nextCard(), colors = aboutCardColors()) {
        Column(Modifier.fillMaxWidth()) { content() }
    }
}

// ---------- 彩带（对齐参考项目 CompletionConfetti：200 片 / 7s） ----------

private data class ConfettiPiece(
    val xFraction: Float,
    val delay: Float,
    val drift: Float,
    val frequency: Float,
    val phase: Float,
    val width: Float,
    val height: Float,
    val rotation: Float,
    val rotationTurns: Float,
    val color: Color,
    val round: Boolean,
    val restingProgress: Float?,
)

@Composable
private fun CompletionConfetti(
    playKey: Int,
    modifier: Modifier = Modifier,
    pieceCount: Int = 200,
    restingCountRange: IntRange = 3..7,
    durationMillis: Int = 7_000,
) {
    val progress = remember { Animatable(0f) }
    val pieces = remember(playKey) {
        val random = Random(System.nanoTime())
        val count = pieceCount.coerceAtLeast(1)
        val restingCount = random.nextInt(
            restingCountRange.first.coerceAtLeast(0),
            restingCountRange.last.coerceAtLeast(restingCountRange.first) + 1,
        ).coerceAtMost(count)
        val palette = listOf(
            Color(0xFFFF3B30),
            Color(0xFFFFCC00),
            Color(0xFF34C759),
            Color(0xFF00A7FF),
            Color(0xFF5856D6),
            Color(0xFFFF2D8D),
        )
        List(count) { index ->
            ConfettiPiece(
                xFraction = random.nextFloat(),
                delay = random.nextFloat() * .3f,
                drift = 18f + random.nextFloat() * 54f,
                frequency = 1.5f + random.nextFloat() * 2.5f,
                phase = random.nextFloat() * 6.28318f,
                width = 5f + random.nextFloat() * 6f,
                height = 9f + random.nextFloat() * 9f,
                rotation = random.nextFloat() * 360f,
                rotationTurns = 1.5f + random.nextFloat() * 3.5f,
                color = palette[random.nextInt(palette.size)],
                round = random.nextInt(5) == 0,
                restingProgress = if (index < restingCount) .52f + random.nextFloat() * .2f else null,
            )
        }
    }
    LaunchedEffect(playKey) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis, easing = LinearEasing))
    }
    Canvas(modifier) {
        val timeline = progress.value
        val overlayAlpha = when {
            timeline < .08f -> timeline / .08f
            timeline > .82f -> ((1f - timeline) / .18f).coerceIn(0f, 1f)
            else -> 1f
        }
        pieces.forEach { piece ->
            val localProgress = ((timeline - piece.delay) / (1f - piece.delay)).coerceIn(0f, 1f)
            if (localProgress <= 0f || overlayAlpha <= 0f) return@forEach
            val fallProgress = piece.restingProgress?.let { localProgress.coerceAtMost(it) } ?: localProgress
            val x = size.width * piece.xFraction +
                sin(fallProgress * piece.frequency * 6.28318f + piece.phase) * piece.drift.dp.toPx()
            val pieceHeight = piece.height.dp.toPx()
            val y = -pieceHeight + (size.height + pieceHeight * 2f) * fallProgress
            val alpha = overlayAlpha * (localProgress * 9f).coerceAtMost(1f)
            rotate(
                degrees = piece.rotation + localProgress * 360f * piece.rotationTurns,
                pivot = Offset(x, y),
            ) {
                if (piece.round) {
                    drawCircle(piece.color.copy(alpha = alpha), radius = piece.width.dp.toPx() * .58f, center = Offset(x, y))
                } else {
                    val w = piece.width.dp.toPx()
                    drawRect(
                        color = piece.color.copy(alpha = alpha),
                        topLeft = Offset(x - w / 2f, y - pieceHeight / 2f),
                        size = Size(w, pieceHeight),
                    )
                }
            }
        }
    }
}
