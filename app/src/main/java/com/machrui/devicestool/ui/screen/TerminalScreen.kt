package com.machrui.devicestool.ui.screen

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.flash.TerminalRunner
import com.machrui.devicestool.logging.AppLog
import com.machrui.devicestool.logging.LogLevel
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 终端里的一行输出。 */
internal data class TerminalLine(val text: String, val kind: Kind) {
    enum class Kind { Output, Command, Error, Hint }
}

/**
 * 终端 → 日志页 的写入规则（纯逻辑，无 Android 依赖）。
 *
 * 终端页显示原文；写进日志页的内容统一经 [AppLog]，由它负责脱敏与级别过滤
 * （token / 长串打码、800 条环形缓冲），这里只管格式与截断。
 */
internal object TerminalLog {

    /** 日志页里的来源 tag：terminal。 */
    const val TAG: String = "terminal"

    /** 命令日志里保留的最大字符数（更长的命令截断）。 */
    const val COMMAND_MAX_LENGTH: Int = 200

    /** 单行输出日志里保留的最大字符数（更长的行截断）。 */
    const val OUTPUT_MAX_LENGTH: Int = 500

    /** 单条命令最多记多少行输出：再多只记一行省略提示，避免刷爆 800 条环形缓冲。 */
    const val OUTPUT_MAX_LINES: Int = 200

    /** 命令日志：terminal $ <命令>（多行脚本的换行折成 ⏎，日志页一条一行）。 */
    fun commandMessage(command: String): String =
        "terminal $ " + truncate(
            command.trim().replace("\r\n", "\n").replace('\n', '⏎'),
            COMMAND_MAX_LENGTH,
        )

    /** 单行输出日志：原文，超 [OUTPUT_MAX_LENGTH] 截断。 */
    fun outputMessage(line: String): String = truncate(line, OUTPUT_MAX_LENGTH)

    /** 省略提示：…（已省略 N 行）。 */
    fun omittedMessage(omitted: Int): String = "…（已省略 " + omitted + " 行）"

    /** 正常结束：terminal exit=<code> 耗时=<ms>ms。 */
    fun exitMessage(exitCode: Int, elapsedMs: Long): String =
        "terminal exit=" + exitCode + " 耗时=" + elapsedMs + "ms"

    /** 超时：terminal exit=<code> timeout。 */
    fun timeoutMessage(exitCode: Int): String = "terminal exit=" + exitCode + " timeout"

    /** 超长截断（补一个省略号，让人一眼看出后面还有）。 */
    fun truncate(text: String, max: Int): String =
        if (text.length <= max) text else text.substring(0, max) + "…"
}

/**
 * 一次命令执行的日志会话：命令 → 逐行输出（超 200 行只记前 200 行）→ 省略提示 → 退出码。
 *
 * 所有写入都经 [AppLog]（AppLog.log），不绕过它直接 Log.d：
 * 于是级别设置（Info / Verbose 等）对终端日志同样生效，脱敏也由 [AppLog] 负责。
 *
 * @param command 正在执行的命令原文
 * @param write 写入落点，默认进 [AppLog]；单测替换成记录器即可断言逐行写入
 */
internal class TerminalLogSession(
    private val command: String,
    private val write: (LogLevel, String) -> Unit = { level, message ->
        AppLog.log(level, TerminalLog.TAG, message)
    },
) {
    private var loggedLines = 0
    private var totalLines = 0

    /** 命令刚开始执行：先记一行命令原文。 */
    fun start() {
        write(LogLevel.Info, TerminalLog.commandMessage(command))
    }

    /** 收到一行输出：逐行记；超过 [TerminalLog.OUTPUT_MAX_LINES] 之后只计数、不再写。 */
    fun output(line: String) {
        totalLines++
        if (loggedLines >= TerminalLog.OUTPUT_MAX_LINES) return
        write(LogLevel.Info, TerminalLog.outputMessage(line))
        loggedLines++
    }

    /** 命令结束：先补省略提示（如果有），再记退出码与耗时。 */
    fun finish(exitCode: Int, elapsedMs: Long, timedOut: Boolean) {
        val omitted = totalLines - loggedLines
        if (omitted > 0) write(LogLevel.Info, TerminalLog.omittedMessage(omitted))
        if (timedOut) {
            write(LogLevel.Error, TerminalLog.timeoutMessage(exitCode))
        } else {
            write(LogLevel.Info, TerminalLog.exitMessage(exitCode, elapsedMs))
        }
    }
}

/**
 * 常用命令：点一下只把命令**填进输入行**，不自动执行（执行仍然要按「运行」）。
 *
 * 这些是排查刷写问题时最常敲的几条；命令本身就是英文命令，不需要翻译，
 * 无障碍描述走 `terminal_quick_fill`（「将 … 填入输入行」）。
 */
private val QuickCommands = listOf(
    "adb devices",
    "adb shell getprop ro.product.model",
    "fastboot devices",
    "id",
    "getprop ro.serialno",
    "ls /dev/block/by-name",
    "df -h",
    "dmesg | tail -50",
)

/**
 * 测试注入的键盘 inset（截图用例用）：非 null 时替代 [WindowInsets.ime]。
 *
 * 生产环境永远是 null。有这个入口，JVM 截图测试才能「把键盘举起来」量一遍几何，
 * 而页面里用的仍然是生产那同一套修饰符。
 */
internal val LocalTerminalImeInsets = compositionLocalOf<WindowInsets?> { null }

/**
 * 测试注入的「平台是否已经把键盘高度从窗口里扣掉」开关（截图用例用）。
 *
 * null = 生产环境，走 [rememberKeyboardSpace] 的自动探测。
 */
internal val LocalImeAccountedByWindow = compositionLocalOf<Boolean?> { null }

/**
 * 测试注入的初始输出行（截图 / 复制用例用）。
 *
 * 生产环境永远是 null：输出区从欢迎语开始，命令输出按行追加。
 * 有它，JVM 用例才能拍到「有真实输出」的终端页（长按选词 / 拖选的目标），
 * 也不用在测试里真的去执行 shell 命令。
 */
internal val LocalTerminalSeedLines = compositionLocalOf<List<TerminalLine>?> { null }

/**
 * 底部被键盘占掉多少（px），以及平台是不是已经把这段高度从窗口里扣掉了。
 */
internal data class KeyboardSpace(
    /** 键盘实际占掉的底部高度（px）。0 表示键盘不可见。 */
    val occupiedPx: Int,
    /** 平台已经把这段高度从窗口里扣掉：本页**不能**再补 ime 留白。 */
    val accountedByWindow: Boolean,
) {
    val visible: Boolean get() = occupiedPx > 0
}

/** 窗口「明显缩小」的判定下限：小于这个比例只当状态栏 / 手势条抖动，不当键盘。 */
private const val KEYBOARD_MIN_SHRINK_RATIO = .12f

/** [TerminalRunner] 超时终止时回传的提示里稳定的一段文字（它随后返回 124）。 */
private const val TERMINAL_TIMEOUT_HINT = "未结束，已终止"

/** [TerminalRunner] 超时终止时的退出码。 */
private const val TERMINAL_TIMEOUT_EXIT_CODE = 124

/**
 * 输入行最多长到几行（超过就在框内滚动）。
 *
 * 输入行**不能**再是单行：Compose 的 `TextFieldLineLimits.SingleLine` 会把换行符改写成空格，
 * 多行粘贴在进到执行器之前就被压成一行（`for …; do …; done` 必然语法错误）。
 * 现在换行原样保留，整段文本作为一个脚本交给 [TerminalRunner]。
 */
private const val TERMINAL_INPUT_MAX_LINES = 6

/**
 * 「键盘占了多少底部空间」的**唯一**判据（纯函数，可直接验证）。
 *
 * 两个可观测量取大者：
 *  1. [imeBottomPx]：`WindowInsets.ime` 报的键盘高度；
 *  2. **窗口缩小量**：窗口当前高度比「见过的最大高度」少了多少。
 *     平台走 adjustResize 把 Activity 缩到键盘之上时，`ime` 有可能压根不报（0），
 *     此时只有窗口高度能看出来键盘已经升起。
 *
 * 「平台已经替我们扣过」的判据：窗口缩小量 ≥ ime 报的高度。
 * 这时窗口底边本身就是键盘上沿，页面再补一份 ime 就是「键盘上方多一条和键盘一样高的空白」；
 * 反过来，键盘占着位置却判定为「不可见」时，页面会把底栏留白（[bottomPadding]）加上去，
 * 键盘上方就多出一条**固定的**空白——和 ime 那一份完全无关，上一轮只修 ime 双算自然没变化。
 *
 * @param plainHeightPx 见过的最大窗口高度（键盘不可见时的基准）
 * @param heightPx 当前窗口高度
 * @param accountedOverride 测试注入的「平台是否已扣过」；null 走自动判定
 */
internal fun keyboardSpaceOf(
    imeBottomPx: Int,
    plainHeightPx: Int,
    heightPx: Int,
    accountedOverride: Boolean?,
): KeyboardSpace {
    val shrink = (plainHeightPx - heightPx).coerceAtLeast(0)
    val significantShrink =
        if (plainHeightPx > 0 && shrink > plainHeightPx * KEYBOARD_MIN_SHRINK_RATIO) shrink else 0
    val occupied = maxOf(imeBottomPx.coerceAtLeast(0), significantShrink)
    val accounted = accountedOverride
        ?: (significantShrink > 0 && significantShrink >= imeBottomPx)
    return KeyboardSpace(occupied, accounted && occupied > 0)
}

/**
 * 观察窗口高度，得到 [KeyboardSpace]。
 *
 * 基准（[plainHeightPx]）只在两个时候更新：**宽度变化**（旋屏 / 分屏，换了一套窗口尺寸）、
 * 或者出现**更大的高度**。绝不被「变小」覆盖——上一轮是在 layout 回调里直接覆盖基准，
 * 一旦这个回调比 inset 回调早到，基准就被写成了「已经缩小后」的高度，缩小量恒为 0，
 * 平台已经扣过的那份永远发现不了。
 */
@Composable
private fun rememberKeyboardSpace(imeBottomPx: Int): KeyboardSpace {
    val override = LocalImeAccountedByWindow.current
    val view = LocalView.current
    var heightPx by remember { mutableIntStateOf(0) }
    var widthPx by remember { mutableIntStateOf(0) }
    var plainHeightPx by remember { mutableIntStateOf(0) }
    DisposableEffect(view) {
        fun record(w: Int, h: Int) {
            if (w <= 0 || h <= 0) return
            if (w != widthPx) plainHeightPx = h
            widthPx = w
            heightPx = h
            if (h > plainHeightPx) plainHeightPx = h
        }
        val listener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            record(right - left, bottom - top)
        }
        view.addOnLayoutChangeListener(listener)
        record(view.width, view.height)
        onDispose { view.removeOnLayoutChangeListener(listener) }
    }
    return keyboardSpaceOf(imeBottomPx, plainHeightPx, heightPx, override)
}

/**
 * 终端页：执行本机 shell / adb / fastboot 命令。
 *
 * ## 底部留白规则（键盘弹起时不能留任何多余空白）
 *
 * 底部只有两处可能留白，而且**互斥**，判据只有 [keyboardSpaceOf] 一个：
 *
 *  1. 键盘可见时：只补「平台没有替我们扣掉的那一份」ime 留白（[KeyboardSpace.accountedByWindow]
 *     为真就补 0），并且底栏 / 导航条留白一律为 0；
 *  2. 键盘不可见时：不补 ime，只留底栏（或导航条）那一份。
 *
 * 版式（自上而下）：顶栏 → 输出区 `weight(1f)`（内部滚动、SelectionContainer 可长按选中 /
 * 拖选 / 系统复制菜单，这是**唯一**的复制方式）→ 常用命令 chips → 输入行 → 清空，
 * 最底下一行是清空按钮，它下面除了自己的内边距之外**没有任何 padding**，所以
 * 「清空按钮底边 → 键盘顶边」就是按钮那 6dp 内边距 + 清空行的 4dp = 10dp。
 *
 * 命令执行走 [TerminalRunner]，输出按行实时追加，长任务不会卡住 UI。
 */
@Composable
fun TerminalScreen(
    onBack: () -> Unit,
    /** 是否已授予 root：无 root 时终端照常可用，只是命令以应用身份执行。 */
    rootAvailable: Boolean = false,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 0.dp,
) {
    val context = LocalContext.current
    val runner = remember(rootAvailable) {
        TerminalRunner(context.applicationContext, rootAvailable = { rootAvailable })
    }
    val scope = rememberCoroutineScope()

    // 测试注入的初始输出（截图 / 选中复制用例用）；生产环境为 null，输出区从欢迎语开始
    val seedLines = LocalTerminalSeedLines.current
    val lines = remember(seedLines) {
        mutableStateListOf<TerminalLine>().apply { seedLines?.let(::addAll) }
    }
    // 输入行改用 TextFieldState（Compose 1.13 起 String 版 BasicTextField 已废弃）：
    // 文本与插入点都在这一个状态里，状态自带 saver，旋转后内容仍在（等价于原来的 rememberSaveable）。
    val inputState = rememberTextFieldState()
    val input = inputState.text.toString()
    var running by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()

    // 首屏欢迎语（字符串在组合期取好，LaunchedEffect 里不能再调 @Composable）
    val welcomeText = stringResource(R.string.terminal_welcome)
    val helpText = stringResource(R.string.terminal_help_hint)
    val rootHintText = stringResource(
        if (rootAvailable) R.string.terminal_root_hint else R.string.terminal_no_root_hint,
    )
    LaunchedEffect(Unit) {
        if (lines.isEmpty()) {
            lines.add(TerminalLine(welcomeText, TerminalLine.Kind.Hint))
            lines.add(TerminalLine(rootHintText, TerminalLine.Kind.Hint))
            lines.add(TerminalLine(helpText, TerminalLine.Kind.Hint))
        }
    }

    fun execute(line: String) {
        if (running) return
        val cmd = line.trim()
        if (cmd.isEmpty()) return
        if (cmd == "clear" || cmd == "cls") {
            lines.clear()
            inputState.clearText()
            return
        }
        lines.add(TerminalLine("$ " + cmd, TerminalLine.Kind.Command))
        inputState.clearText()
        running = true
        // 终端 → 日志页：命令原文先记一行，之后每行输出实时记一行（tag = terminal，Info）。
        // 日志页看到的是 AppLog 脱敏后的内容；终端页仍然显示原文。
        val logSession = TerminalLogSession(cmd)
        logSession.start()
        val startedAtNs = System.nanoTime()
        scope.launch {
            var timedOut = false
            val code = runner.run(cmd) { text ->
                withContext(Dispatchers.Main) {
                    val kind = if (text.startsWith("无法") || text.contains("失败") || text.contains("找不到")) {
                        TerminalLine.Kind.Error
                    } else {
                        TerminalLine.Kind.Output
                    }
                    lines.add(TerminalLine(text, kind))
                    if (text.contains(TERMINAL_TIMEOUT_HINT)) timedOut = true
                    logSession.output(text)
                }
            }
            if (code != 0) {
                lines.add(TerminalLine("(exit $code)", TerminalLine.Kind.Hint))
            }
            // 正常结束记 Info「terminal exit=<code> 耗时=<ms>ms」；超时记 Error「terminal exit=<code> timeout」
            logSession.finish(
                exitCode = code,
                elapsedMs = (System.nanoTime() - startedAtNs) / 1_000_000L,
                timedOut = timedOut || code == TERMINAL_TIMEOUT_EXIT_CODE,
            )
            running = false
        }
    }

    // 输出变化后滚到底
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) {
            runCatching { scrollState.animateScrollTo(scrollState.maxValue) }
        }
    }

    val density = LocalDensity.current
    val imeInsets = LocalTerminalImeInsets.current ?: WindowInsets.ime
    val imeBottomPx = with(density) { imeInsets.getBottom(this) }
    // 键盘占了多少、平台扣没扣过：全页只用这一个判据（见 keyboardSpaceOf）。
    val keyboard = rememberKeyboardSpace(imeBottomPx)
    // ① 需要自己补的键盘留白：键盘可见、且平台没替我们扣过时才补，且只补这一份。
    val imeSpace =
        if (keyboard.visible && !keyboard.accountedByWindow) imeInsets else WindowInsets(0, 0, 0, 0)
    // ② 键盘不可见时的底部留白（底栏 / 导航条）。键盘可见时一律 0：键盘自己盖住导航条与底栏，
    //    再加一份就是「键盘上方多一条空白」——这一份和 ime 无关，所以只修 ime 是修不掉的。
    val restingBottom = if (keyboard.visible) {
        0.dp
    } else {
        maxOf(
            WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            bottomPadding,
        )
    }
    // 清空行底部留白：键盘可见时收到 4dp，加上按钮自己的 6dp 内边距 = 10dp（验收要求 ≤ 12dp）。
    val clearBottom = if (keyboard.visible) 4.dp else 10.dp

    Column(
        Modifier
            .fillMaxSize()
            // ① 唯一一处键盘留白（windowInsetsPadding 会把这些 inset 消费掉）
            .windowInsetsPadding(imeSpace)
            // ② 双保险：子树再读 ime 恒为 0
            .consumeWindowInsets(WindowInsets.ime)
            // ③ 导航条 / 底栏留白只在键盘不可见时加
            .padding(top = topPadding, bottom = restingBottom)
            .testTag("terminal-root"),
    ) {
        TerminalTopBar(onBack = onBack, running = running)


        // 输出区：吃掉顶栏与底部块之间的所有剩余空间，内部滚动。
        // 外层 Box 仍然 weight(1f)（键盘弹起时照旧收缩，底部留白规则一点不动），
        // 里面套官方 SelectionContainer：长按选词 / 拖选 / 系统复制菜单都走 Compose 文本选择。
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .testTag("terminal-output"),
        ) {
            SelectionContainer(Modifier.fillMaxSize()) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(
                            MiuixTheme.colorScheme.surface,
                            RoundedCornerShape(16.dp),
                        )
                        .verticalScroll(scrollState)
                        .padding(14.dp),
                ) {
                    lines.forEach { line ->
                        // 用官方 BasicText：SelectionContainer 只对 Compose 文本管线的文本生效，
                        // 这样长按才能选中、拖选与「复制」菜单才会出现；
                        // 等宽 / 字号 / 行高 / 颜色全部显式给出，视觉与原来的 Text 一致。
                        BasicText(
                            text = line.text,
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                color = when (line.kind) {
                                    TerminalLine.Kind.Command -> MiuixTheme.colorScheme.primary
                                    TerminalLine.Kind.Error -> MiuixTheme.colorScheme.error
                                    TerminalLine.Kind.Hint -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    TerminalLine.Kind.Output -> MiuixTheme.colorScheme.onSurface
                                },
                            ),
                        )
                    }
                    if (running) {
                        Spacer(Modifier.height(6.dp))
                        BasicText(
                            text = "…运行中",
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.5.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            ),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // 常用命令：横向滚动的一排 chips，点一下填进输入行（不自动执行）
        Text(
            text = stringResource(R.string.terminal_quick_title),
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(start = 14.dp, bottom = 6.dp),
        )
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("terminal-quick"),
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(QuickCommands, key = { it }) { command ->
                TextButton(
                    text = command,
                    onClick = { inputState.setTextAndPlaceCursorAtEnd(command) },
                    enabled = !running,
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(R.string.terminal_quick_fill, command)
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        // 输入行 + 运行
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .testTag("terminal-input"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .background(MiuixTheme.colorScheme.surface, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (input.isEmpty()) {
                        Text(
                            text = stringResource(R.string.terminal_input_hint),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    BasicTextField(
                        state = inputState,
                        lineLimits = TextFieldLineLimits.MultiLine(
                            minHeightInLines = 1,
                            maxHeightInLines = TERMINAL_INPUT_MAX_LINES,
                        ),
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !running,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { execute(input) },
                colors = ButtonDefaults.buttonColorsPrimary(),
                enabled = !running && input.isNotBlank(),
            ) {
                Text(stringResource(R.string.terminal_run))
            }
        }
        Spacer(Modifier.height(6.dp))
        // 清空按钮：底部留 10dp 就等于「清空按钮底边 → 键盘上沿」的距离（验收要求 ≤ 12dp）
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = clearBottom)
                .testTag("terminal-clear"),
            horizontalArrangement = Arrangement.End,
        ) {
            Text(
                text = stringResource(R.string.terminal_clear),
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(enabled = lines.isNotEmpty()) { lines.clear() }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun TerminalTopBar(onBack: () -> Unit, running: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIconButton(onClick = onBack) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
                contentDescription = stringResource(R.string.action_back),
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.terminal_title),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onBackground,
            )
            Text(
                text = if (running) stringResource(R.string.terminal_running) else stringResource(R.string.terminal_subtitle),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
