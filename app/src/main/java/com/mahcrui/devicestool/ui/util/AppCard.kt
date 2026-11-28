package com.mahcrui.devicestool.ui.util

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import com.mahcrui.devicestool.ui.component.LocalGlassBackdrop
import com.mahcrui.devicestool.ui.component.LocalHasCustomBackground
import com.mahcrui.devicestool.ui.theme.isInDarkTheme
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardColors
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassShadows

/**
 * 「有自定义背景时，卡片 / 底栏透出背景」这个功能的开关。
 *
 * 由 [com.mahcrui.devicestool.ui.MainScreen] 从设置
 * ([com.mahcrui.devicestool.data.AppSettings.glassOverBackground]) provide 下来；
 * 默认 true（功能可用），但**崩溃自愈**会在下一次启动把它置 false ——
 * 见 [com.mahcrui.devicestool.data.GlassCrashRecovery]。
 *
 * 关掉之后这里走的完全是**改动前**那条渲染路径（不透明卡面 + 不透明底栏），
 * 所以它同时是一个「降级启动开关」：真机出问题，用户能在设置里一键退回。
 */
val LocalGlassOverBackground = staticCompositionLocalOf { true }

/**
 * 有自定义背景时，卡片自身填充的不透明度。
 *
 * 0.78：背景图的颜色 / 明暗透得上来（一眼能看出「卡片后面有图」），
 * 正文与图标仍然压得住（对比度不会掉到看不清）。**不走 RuntimeShader**，
 * 只是把 Card 的填充色加个 alpha —— 没有任何 AGSL 编译 / 绘制风险。
 */
const val CARD_ALPHA_OVER_BACKGROUND: Float = 0.78f

/**
 * 是否允许把根层记录层（[LocalGlassBackdrop]）交给 [glassPanel] 去**采样**。
 *
 * **当前恒为 false（上一轮闪退的修复结论），是有意为之，别再随手打开：**
 *
 *  - 上一轮的实现就是把非空 backdrop 传给 glassPanel，于是真机上第一次真正去编 / 跑
 *    玻璃材质的模糊 shader（Backdrop 采样链），启动即闪退；
 *  - 没有设备可以把这条路径验证完（[com.mahcrui.devicestool.ui.GlassMaterialCapabilityTest]
 *    只能在软件光栅下证明它「编不过」，真机反而恒为 true，闸门形同虚设）；
 *  - 现在改用「半透明卡面 + 不采样的 glassPanel（描边 / 阴影）」达成同一视觉目标，
 *    见 [planCardGlass]。
 *
 * 真要重新启用，必须先有真机上的崩溃 / 日志证据（tag = glass 的
 * 「玻璃面板绘制失败」那条），且同时把 [GlassPanelGuard] 的兜底留在原地。
 */
const val GLASS_BACKDROP_SAMPLING_ENABLED: Boolean = false

/**
 * 卡片玻璃的**决策结果** —— 纯数据，单测直接断言（[planCardGlass] 是纯函数）。
 *
 * @param drawGlassPanel 是否用 [glassPanel] 包一层（描边 + 阴影 + 兜底填充）
 * @param sampleBackdrop 是否把记录层交给 glassPanel 采样（= 真玻璃；当前恒 false）
 * @param cardAlpha 卡片自身填充的不透明度（1f = 完全不透明，与改动前一致）
 * @param reason 便于日志 / 断言阅读的原因说明
 */
data class CardGlassPlan(
    val drawGlassPanel: Boolean,
    val sampleBackdrop: Boolean,
    val cardAlpha: Float,
    val reason: String,
)

/**
 * 「这张卡该怎么画」 —— **纯函数**，把上一轮闪退涉及的每个变量都摊开：
 *
 *  - 抛过异常（failure）或本进程已降级（degraded）→ 一律回到不透明兜底；
 *  - 没有自定义背景 → alpha 1f，与改动前逐像素一致（基线用例钉着这一点）；
 *  - 有自定义背景且功能开着 → alpha [CARD_ALPHA_OVER_BACKGROUND]，且仍然不采样记录层
 *    （[GLASS_BACKDROP_SAMPLING_ENABLED] 恒 false）。
 */
fun planCardGlass(
    os4Ui: Boolean,
    cardGlass: Boolean,
    hasCustomBackground: Boolean,
    backdropAvailable: Boolean,
    overBackgroundEnabled: Boolean,
    materialRenderable: Boolean,
    degraded: Boolean,
    failure: Throwable?,
): CardGlassPlan {
    if (!os4Ui || !cardGlass) {
        return CardGlassPlan(
            drawGlassPanel = false,
            sampleBackdrop = false,
            cardAlpha = 1f,
            reason = "非 OS4 玻璃界面或已关掉卡片高光：普通 Card，与改动前一致",
        )
    }
    val broken = failure != null || degraded
    val sample = GLASS_BACKDROP_SAMPLING_ENABLED &&
        backdropAvailable &&
        materialRenderable &&
        !broken &&
        hasCustomBackground &&
        overBackgroundEnabled
    return when {
        broken -> CardGlassPlan(
            drawGlassPanel = true,
            sampleBackdrop = false,
            cardAlpha = 1f,
            reason = "玻璃材质这一步抛过异常（" + (failure?.javaClass?.simpleName ?: "已熔断") + "）：回到不透明兜底",
        )
        !hasCustomBackground -> CardGlassPlan(
            drawGlassPanel = true,
            sampleBackdrop = sample,
            cardAlpha = 1f,
            reason = "没有自定义背景：不透明度 1f，与改动前逐像素一致",
        )
        !overBackgroundEnabled -> CardGlassPlan(
            drawGlassPanel = true,
            sampleBackdrop = sample,
            cardAlpha = 1f,
            reason = "「玻璃叠背景」已关闭（含崩溃自愈）：不透明兜底",
        )
        else -> CardGlassPlan(
            drawGlassPanel = true,
            sampleBackdrop = sample,
            cardAlpha = CARD_ALPHA_OVER_BACKGROUND,
            reason = "有自定义背景：卡面半透明（不走 RuntimeShader）",
        )
    }
}

/**
 * 玻璃面板的**运行期闸门**（上一轮闪退的核心修复）。
 *
 * 两件事：
 *  1. [failureOrNull] 把「拿 backdrop + 建玻璃面板」这一步包在 runCatching 里 ——
 *     任何异常都变成「回退到不透明兜底」，而不是让异常冒到 Compose 的绘制循环（那会直接闪退）；
 *  2. [degraded] 是**进程级熔断**：失败一次之后本进程永久走兜底，不再反复尝试，
 *     也不会每帧刷一条日志。
 *
 * [injectedFailure] 只给单测用：注入一个异常来验证「AppCard 会退回不透明」。
 */
object GlassPanelGuard {

    /** 测试注入：非 null 时 [failureOrNull] 必然把它抛出来（模拟真机 shader 编译失败）。 */
    var injectedFailure: Throwable? = null

    /** 本进程是否已经熔断（失败一次即置位；Compose 状态，置位会触发一次重组）。 */
    var degraded by mutableStateOf(false)
        private set

    /** 记录一次失败并熔断；日志只打第一条（不刷屏）。 */
    fun markDegraded(error: Throwable) {
        if (degraded) return
        degraded = true
        GlassDiagnostics.logPanelFailureOnce(error)
    }

    /**
     * 用 runCatching 包住玻璃材质这一步，返回捕获到的异常（null = 正常）。
     *
     * 注入的异常、以及将来真机上抛出的异常，都会从这里变成「返回值」而不是崩溃。
     */
    fun failureOrNull(): Throwable? = runCatching {
        injectedFailure?.let { throw it }
    }.exceptionOrNull()

    /** 单测用：清掉注入与熔断状态。 */
    fun resetForTests() {
        injectedFailure = null
        degraded = false
    }
}

/**
 * 页面里所有卡片的基础组件。
 *
 * OS4 下同一张卡画成玻璃面板：miuix 的 [Card] 仍然负责裁切、内容色与内边距，
 * 但自身填充变透明，由外面包一层 glassPanel（边缘高光 + 阴影 + 兜底填充）来画材质。
 * OS3 下完全不变：同一张 Card、同一套颜色。
 *
 * ## 「有自定义背景时卡片透出背景」怎么做的（上一轮闪退之后重做）
 *
 * 上一轮是把根层记录层（[LocalGlassBackdrop]，背景图 + scrim）交给 glassPanel 采样，
 * 结果真机启动即闪退：那是**唯一**会去编 / 跑玻璃材质模糊 shader 的新路径，
 * 而能证明它稳定的只有软件光栅下的「编不过」（真机反而恒为 true，闸门形同虚设）。
 *
 * 现在改成**完全不用 RuntimeShader** 的做法：卡面填充给一个 alpha
 * （[CARD_ALPHA_OVER_BACKGROUND]，0.78），背景图的颜色与明暗就透上来了；
 * 描边 / 阴影仍由 glassPanel(backdrop = null, ...) 画（这条路径改动前就在用）。
 *
 * 三道兜底，缺一不可：
 *  1. 决策走纯函数 [planCardGlass]：任何异常 / 熔断 → alpha 1f（不透明，= 改动前）；
 *  2. 玻璃材质这一步包在 [GlassPanelGuard] 的 runCatching 里；
 *  3. 绘制期还有一道 [glassPanelDrawGuard]（异常 → 本帧画兜底色 + 进程级熔断）。
 *
 * 没有自定义背景（[LocalHasCustomBackground] = false）时 alpha 恒为 1f、
 * 也不挂绘制期修饰符，渲染结果与改动前**逐像素一致**（基线用例钉着这一点）。
 */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = CardDefaults.CornerRadius,
    insideMargin: PaddingValues = CardDefaults.InsideMargin,
    colors: CardColors = CardDefaults.defaultColors(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val os4Ui = LocalOs4Ui.current
    val cardGlass = LocalCardGlass.current
    if (!os4Ui || !cardGlass) {
        Card(
            modifier = modifier,
            cornerRadius = cornerRadius,
            insideMargin = insideMargin,
            colors = colors,
            content = content,
        )
        return
    }
    val hasCustomBackground = LocalHasCustomBackground.current
    val overBackgroundEnabled = LocalGlassOverBackground.current
    // 记录层一律**安全取值**（这里禁止 !!）：没有自定义背景 / 画不了 shader /
    // 上一轮那种「记录层没建起来」的情况都是 null —— 下游只会在允许采样时才用它，且已恒为 false。
    val backdrop = LocalGlassBackdrop.current
    // 读一次熔断状态（Compose 状态）：熔断后自动重组，卡片立刻变成不透明兜底
    val degraded = GlassPanelGuard.degraded
    val failure = GlassPanelGuard.failureOrNull()
    // 真机排障：这一步抓到异常就记一条（只记第一条、带异常全文），本帧按不透明兜底画
    if (failure != null) GlassDiagnostics.logPanelFailureOnce(failure)
    val plan = planCardGlass(
        os4Ui = os4Ui,
        cardGlass = cardGlass,
        hasCustomBackground = hasCustomBackground,
        backdropAvailable = backdrop != null,
        overBackgroundEnabled = overBackgroundEnabled,
        materialRenderable = isGlassMaterialRenderable(),
        degraded = degraded,
        failure = failure,
    )
    val shape = remember(cornerRadius) { GlassShape(cornerRadius) }
    val fallbackShape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val isDark = isInDarkTheme()
    val cardColors = remember(colors, plan.cardAlpha) {
        if (plan.cardAlpha >= 1f) colors else colors.copy(color = colors.color.copy(alpha = plan.cardAlpha))
    }
    Box(
        modifier = modifier
            // 只在这张卡真的会「半透明」时才挂绘制期兜底：没有背景时修饰符链保持原样，
            // 基线用例（无背景首页逐像素一致）因此完全不受影响。
            .then(
                if (plan.cardAlpha >= 1f) {
                    Modifier
                } else {
                    Modifier.glassPanelDrawGuard(cardColors.color, cornerRadius)
                },
            )
            .glassPanel(
                // 恒为 null：见 GLASS_BACKDROP_SAMPLING_ENABLED 的说明（上一轮闪退的那条路径）
                backdrop = if (plan.sampleBackdrop) backdrop else null,
                shape = shape,
                style = GlassDefaults.style(isDark),
                stroke = GlassEdgeStrokes.forTheme(isDark),
                shadow = GlassShadows.Regular,
                fallback = Modifier.background(cardColors.color, fallbackShape),
            ),
    ) {
        Card(
            cornerRadius = cornerRadius,
            insideMargin = insideMargin,
            colors = cardColors.copy(color = Color.Transparent),
            content = content,
        )
    }
}

/**
 * 绘制期的最后一道防线（只在「卡片半透明」时挂，见 [AppCard]）。
 *
 * 为什么需要它：**组合期的 runCatching 抓不到绘制期抛的异常** ——
 * 真机上 shader 编不过是在 draw 阶段抛的，会直接冒到 Compose 的绘制循环里闪退。
 * 这里把整棵子树的绘制包在自己的 drawContent() 里，异常当场接住：
 * 本帧把卡片画成兜底圆角矩形，并置进程级熔断（[GlassPanelGuard.markDegraded]），
 * 之后重组时卡片已经换成不透明形态，界面照常可用。
 *
 * @param color 兜底色（= 卡片填充色）
 * @param cornerRadius 卡片圆角
 */
private fun Modifier.glassPanelDrawGuard(color: Color, cornerRadius: Dp): Modifier =
    this.drawWithContent {
        if (GlassPanelGuard.degraded) {
            // 已熔断：重组后玻璃面板本身已经是「不采样」的安全形态，照常画即可
            drawContent()
            return@drawWithContent
        }
        try {
            drawContent()
        } catch (error: Throwable) {
            GlassPanelGuard.markDegraded(error)
            val radius = if (cornerRadius == Dp.Unspecified) {
                CornerRadius.Zero
            } else {
                CornerRadius(cornerRadius.toPx())
            }
            drawRoundRect(
                color = color,
                topLeft = Offset.Zero,
                size = Size(size.width, size.height),
                cornerRadius = radius,
            )
        }
    }
