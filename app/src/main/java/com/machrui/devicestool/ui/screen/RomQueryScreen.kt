package com.machrui.devicestool.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.machrui.devicestool.romquery.RomFormat
import com.machrui.devicestool.romquery.RomOtaMetaState
import com.machrui.devicestool.romquery.RomXmsApp
import com.machrui.devicestool.romquery.RomXmsInfo
import com.machrui.devicestool.romquery.RomXmsState
import top.yukonga.miuix.kmp.icon.symbol.Next
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import com.machrui.devicestool.romquery.RomCatalog
import com.machrui.devicestool.romquery.RomDevice
import com.machrui.devicestool.romquery.RomDownload
import com.machrui.devicestool.romquery.RomEntry
import com.machrui.devicestool.romquery.RomEntryKind
import com.machrui.devicestool.romquery.RomErrorKind
import com.machrui.devicestool.romquery.RomLoginError
import com.machrui.devicestool.romquery.RomHistoryTimeLabel
import com.machrui.devicestool.romquery.RomLoginStage
import com.machrui.devicestool.romquery.RomLoginState
import com.machrui.devicestool.romquery.RomLoginUiState
import com.machrui.devicestool.romquery.RomQueryHistoryEntry
import com.machrui.devicestool.romquery.RomQueryHistoryTime
import com.machrui.devicestool.romquery.RomQueryForm
import com.machrui.devicestool.romquery.RomQueryNotice
import com.machrui.devicestool.romquery.RomQueryState
import com.machrui.devicestool.ui.component.MiuixDropdown
import com.machrui.devicestool.ui.util.AppCard
import com.machrui.devicestool.ui.util.AppBottomSheet
import com.machrui.devicestool.ui.util.AppDialog
import com.machrui.devicestool.ui.util.PageScaffold
import com.machrui.devicestool.ui.util.firstCard
import com.machrui.devicestool.ui.util.nextCard
import com.machrui.devicestool.ui.util.pageColumn
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * ROM 查询页（澎湃 / 小米官方 ROM 信息）。
 *
 * 交互：填设备代号（可选设备列表反查）→ 选区域 / 渠道 / Android 版本 → 填当前系统版本号
 * → 查询 → 结果卡片列表（版本号、大小、渠道、MD5、四条下载线路，可复制 / 用浏览器打开）。
 *
 * 从 Updater-KMP 移植的两块能力（见 romquery/RomDeviceInfo.kt、romquery/RomQueryHistory.kt）：
 *  - 表单第一行「填入当前设备信息」：读本机型号 / 代号 / 系统版本号，推断区域、渠道、
 *    Android 版本并写回表单，结果用 Snackbar 提示（[onFillCurrentDevice]）；
 *  - 页面底部「查询历史」：每次成功查询记一条，点某条回填表单并自动重新查询（[onSelectHistory]）。
 *
 * 三个非成功态各有独立呈现：加载中（[LinearProgressIndicator]）、空结果、错误（错误色卡片）。
 *
 * 注意：小米账号登录弹窗**不在本页**渲染，见下方 [RomLoginDialog] 的说明。
 */
@Composable
fun RomQueryScreen(
    form: RomQueryForm,
    state: RomQueryState,
    devices: List<RomDevice>,
    onBack: () -> Unit,
    onQuery: () -> Unit,
    onCodeNameChange: (String) -> Unit,
    onSelectDevice: (String) -> Unit,
    onRegionChange: (String) -> Unit,
    onCarrierChange: (String) -> Unit,
    onAndroidChange: (String) -> Unit,
    onSystemVersionChange: (String) -> Unit,
    onMessage: (String) -> Unit = {},
    deviceTableSource: String = "",
    bottomPadding: Dp = 0.dp,
    // —— 小米账号登录态（与 Updater-KMP 的 LoginCardView / LoginDialog 等价） ——
    //
    // 登录弹窗**不在本页渲染**：本页整页画在覆盖层里（FeatureWindow → SeamlessPageFrame），
    // 而 OS4 的 AppDialog 是同窗口自绘的全屏 Box、只盖得住排在它后面的内容。放在本页时它排在
    // PageScaffold 之前，页面一铺满就把它整块盖掉——组合、语义树都在，屏幕上却一个像素都没有，
    // 这就是「点登录没反应」。所以弹窗由 MainScreen 的根层承载（[RomLoginDialog]，与
    // ConfirmFlashDialog / RebootDialog 同级），本页只留入口回调 [onOpenLogin]。
    loginState: RomLoginState = RomLoginState.NotLoggedIn,
    notice: RomQueryNotice? = null,
    onClearNotice: () -> Unit = {},
    onOpenLogin: () -> Unit = {},
    onLogout: () -> Unit = {},
    // —— 本机信息 / 查询历史（移植自 Updater-KMP） ——
    history: List<RomQueryHistoryEntry> = emptyList(),
    onFillCurrentDevice: () -> Unit = {},
    onSelectHistory: (RomQueryHistoryEntry) -> Unit = {},
    onClearHistory: () -> Unit = {},
    // —— 结果卡片的补充数据：查询成功后异步补（见 RomQueryViewModel.loadDetails）——
    //   otaMeta：每个条目的 SDK 版本 / 安全补丁 / 指纹 / 构建时间（按条目 id 索引）
    //   xms：XMS 安装包区块
    otaMeta: Map<String, RomOtaMetaState> = emptyMap(),
    xms: RomXmsState = RomXmsState.Idle,
    onRetryXms: () -> Unit = {},
) {
    val context = LocalContext.current
    val copiedText = stringResource(R.string.rom_copied)
    val openFailedText = stringResource(R.string.rom_open_failed)

    // 登录 / 过期 / 发送验证码这些一次性提示统一走 Snackbar（与其它页面一致）
    val noticeText = notice?.let { romNoticeText(it) }
    LaunchedEffect(notice) {
        if (notice != null && noticeText != null) {
            onMessage(noticeText)
            onClearNotice()
        }
    }

    PageScaffold(
        title = stringResource(R.string.rom_query_title),
        subtitle = stringResource(R.string.rom_query_subtitle),
        extraBottomPadding = bottomPadding,
        onBack = onBack,
    ) {
        pageColumn {
            Spacer(Modifier.height(12.dp))

            // —— 小米账号（登录后才会下发内测通道 / 部分跨版本包）——
            AccountCard(
                loginState = loginState,
                onOpenLogin = onOpenLogin,
                onLogout = onLogout,
            )

            // —— 设备 ——
            AppCard(modifier = Modifier.nextCard()) {
                // 表单第一行：读本机型号 / 代号 / 系统版本号并推断区域、渠道、Android 版本
                // （移植自上游 getDeviceInfo + decodeVersionInfo + applyCurrentDevice）
                ArrowPreference(
                    title = stringResource(R.string.rom_fill_current),
                    summary = stringResource(R.string.rom_fill_current_summary),
                    onClick = onFillCurrentDevice,
                )
                RomDivider()
                RomTextField(
                    label = stringResource(R.string.rom_field_code_name),
                    value = form.codeName,
                    placeholder = stringResource(R.string.rom_field_code_name_placeholder),
                    hint = stringResource(R.string.rom_field_code_name_hint),
                    onValueChange = onCodeNameChange,
                )
                RomDivider()
                DeviceSpinner(
                    devices = devices,
                    current = form,
                    onSelect = onSelectDevice,
                )
            }

            // —— 区域 / 渠道 / Android 版本 / 系统版本号 ——
            SmallTitle(text = stringResource(R.string.rom_section_version))
            AppCard(modifier = Modifier.nextCard()) {
                RomDropdown(
                    title = stringResource(R.string.rom_field_region),
                    options = RomCatalog.regions.map { it.label },
                    selected = form.regionLabel,
                    onSelect = onRegionChange,
                )
                RomDivider()
                RomDropdown(
                    title = stringResource(R.string.rom_field_carrier),
                    options = RomCatalog.carriers.map { it.label },
                    selected = form.carrierLabel,
                    onSelect = onCarrierChange,
                )
                RomDivider()
                RomDropdown(
                    title = stringResource(R.string.rom_field_android),
                    options = RomCatalog.androidVersions,
                    selected = form.androidVersion,
                    onSelect = onAndroidChange,
                )
                RomDivider()
                RomTextField(
                    label = stringResource(R.string.rom_field_system_version),
                    value = form.systemVersion,
                    placeholder = stringResource(R.string.rom_field_system_version_placeholder),
                    hint = stringResource(R.string.rom_field_system_version_hint),
                    onValueChange = onSystemVersionChange,
                )
            }

            Button(
                onClick = onQuery,
                enabled = state != RomQueryState.Loading,
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier
                    .nextCard()
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(
                    text = stringResource(
                        if (state is RomQueryState.Loading) R.string.rom_state_loading_short else R.string.rom_action_query,
                    ),
                    fontSize = 16.sp,
                )
            }

            // —— 状态区 ——
            when (state) {
                is RomQueryState.Loading -> LoadingCard()
                is RomQueryState.Error -> RomErrorCard(state)
                is RomQueryState.Empty -> RomEmptyCard()
                is RomQueryState.Success -> RomResultSection(
                    entries = state.entries,
                    notice = state.notice,
                    otaMeta = otaMeta,
                    xms = xms,
                    onCopy = { url ->
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(ClipData.newPlainText("rom-url", url))
                        onMessage(copiedText)
                    },
                    onOpen = { url ->
                        // 只把 http(s) 交给浏览器：数据不对时给提示，而不是抛 ActivityNotFoundException
                        val target = RomFormat.openableUrl(url)
                        val ok = target != null && runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                        }.isSuccess
                        if (!ok) onMessage(openFailedText)
                    },
                    onRetryXms = onRetryXms,
                )

                RomQueryState.Idle -> RomIdleCard(deviceTableSource)
            }

            // —— 查询历史（对应上游 searchHistory；SharedPreferences + org.json）——
            SmallTitle(text = stringResource(R.string.rom_history_title))
            AppCard(modifier = Modifier.nextCard()) {
                if (history.isEmpty()) {
                    Text(
                        text = stringResource(R.string.rom_history_empty),
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    )
                } else {
                    history.forEach { entry ->
                        RomHistoryRow(entry = entry, onClick = { onSelectHistory(entry) })
                        RomDivider()
                    }
                    TextButton(
                        text = stringResource(R.string.rom_history_clear),
                        onClick = onClearHistory,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp)
                            .padding(vertical = 6.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

// ———— 表单控件 ————

/**
 * 登录弹窗里输入框的测试标签。
 *
 * 截图 / 输入回归用例按标签定位，不依赖文案：文案随语言、随产品改，
 * 标签只在组件里出现一次。
 */
internal object RomLoginTags {
    const val Account = "rom-login-account"
    const val Password = "rom-login-password"
    const val Ticket = "rom-login-ticket"
}

/**
 * 带标签 / 占位符 / 提示的输入框（用 BasicTextField 自绘，避免新增依赖）。
 *
 * ## 为什么状态是 [TextFieldValue] 而不是 [String]（光标乱跳的根因）
 *
 * 原来写的是 `BasicTextField(value = value, onValueChange = onValueChange)`——即 **String 重载**。
 * 这个重载只带文本、**不带 selection**：文本经调用方（这里的 ViewModel StateFlow + State）绕一圈
 * 回来之后，输入框内部要重新从 String 造一个 `TextFieldValue`，而 `TextFieldValue(text)` 的默认
 * selection 是 `TextRange(0)`。于是「输入一个字符 → 插入点回到开头」，下一个字符插到最前面，
 * 用户看到的就是「光标自动前移 / 跳到末尾」，中文输入法的组合态也跟着被清掉。
 * 实测（RomLoginInputCursorTest，修之前）：输入 "1" 之后语义树里
 * `TextSelectionRange = TextRange(0, 0)`，文本是 "1"——插入点在**开头**。
 *
 * 现在 selection 与 composition 都由输入框自己在 [TextFieldValue] 里持有：
 *
 *  1. `onValueChange` 只把**文本**（经长度上限后）回调出去，不 trim、不过滤、不格式化；
 *  2. 只有「外部真的改了文本」（自动填充 / 切换账号 / 载入已保存密码）才回灌，
 *     输入过程中 `value == fieldValue.text`，回灌一次都不会发生；
 *  3. 组合态（`composition != null`）期间不写 selection：只有超长截断时才收敛 selection，
 *     其余情况把拿到的 [TextFieldValue] **原样**交回去（同一个对象，一个字段都不碰）。
 *
 * @param value 外部持有的**文本**（唯一真源）；selection / composition 不出这个组件
 * @param onValueChange 文本变化回调（只在文本真的变了时触发）
 * @param password 是否用 [PasswordVisualTransformation]（只影响显示，不影响输入点）
 * @param maxLength 长度上限；超出部分直接截掉，不做任何字符过滤
 * @param testTag 测试标签（截图 / 输入回归用例按标签定位，不依赖文案）
 */
// 为什么这里保留 String / TextFieldValue 版输入框、只抑制告警（而不是迁到 TextFieldState）：
//  1. 密码框的掩码目前只能靠 VisualTransformation / PasswordVisualTransformation 提供。Compose 推荐的
//     BasicSecureTextField 不发布 EditableText 的掩码文本，而 RomLoginInputCursorTest 的 5 条用例正是用
//     「掩码个数 + TextSelectionRange」钉住「每输入一个字符都追加在末尾」的（断言不许改）。
//  2. 本组件的 reportedText / fieldValue 回灌闸门是为线上那个「输入一个字符光标前移」的 bug 修的。
//     TextFieldState 能天然省掉这层状态机，但组合态（中文 IME）与自动填充回灌在 Robolectric 下无法
//     证明等价——宁可保留已被用例验证的实现，也不引入未验证的输入行为。
//  3. 账号框与密码框必须一起换（同一个弹窗里不能两套实现），所以整组保留。
@Suppress("DEPRECATION")
@Composable
private fun RomTextField(
    label: String,
    value: String,
    placeholder: String,
    hint: String,
    onValueChange: (String) -> Unit,
    password: Boolean = false,
    maxLength: Int = 64,
    testTag: String? = null,
) {
    // 输入框自己持有 TextFieldValue（selection / composition 都在这），外部只拿文本。
    var fieldValue by remember {
        mutableStateOf(TextFieldValue(text = value, selection = TextRange(value.length)))
    }
    // 上一次「由本组件报告出去 / 外部给进来」的文本——回灌的闸门。
    //
    // 只有 value 与它不同（自动填充 / 切换账号 / 恢复已保存密码）才回灌；
    // 输入过程中 value 只是我们自己刚发出去的回声（还可能晚一帧才到），绝不回灌。
    //
    // 为什么不能直接写 `if (value != fieldValue.text)`：一次输入之后，本组件会先因为**自己的**
    // state 变化重组一帧，此时父级（ViewModel → StateFlow → State）还没重组，这一帧拿到的
    // value 是**旧的**。用旧值去比就会把刚输入的内容回滚、并把 selection 甩到末尾——
    // 实测（RomLoginInputCursorTest）：输入 "aXbc" 后先回滚成 "abc"，再跳回末尾 (4,4)。
    // 用 LaunchedEffect(value) 当闸门还顺带避开这一帧：key 没变就不会重启；
    // 等父级真的把新值送进来时 reportedText 已经等于它，于是什么都不做。
    var reportedText by remember { mutableStateOf(value) }
    LaunchedEffect(value) {
        if (value != reportedText) {
            reportedText = value
            val text = value.take(maxLength)
            fieldValue = TextFieldValue(text = text, selection = TextRange(text.length))
        }
    }
    // 每帧新建 VisualTransformation 会让输入框每帧重做一次文本变换（密码框尤其明显），按开关 remember。
    val visualTransformation = remember(password) {
        if (password) PasswordVisualTransformation() else VisualTransformation.None
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(text = label, fontSize = 15.sp, color = MiuixTheme.colorScheme.onSurface)
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value = fieldValue,
            onValueChange = { new ->
                // 只做长度上限：不 trim / 不 filter / 不格式化（密码里任何字符都可能是有效的）。
                // selection / composition 原样留下（capToMaxLength 在没超长时同一个对象返回）。
                val capped = capToMaxLength(new, maxLength)
                fieldValue = capped
                // 记下「这是我自己发出去的文本」：父级把它作为 value 送回来时不回灌、不重置 selection。
                reportedText = capped.text
                if (capped.text != value) onValueChange(capped.text)
            },
            singleLine = true,
            visualTransformation = visualTransformation,
            textStyle = TextStyle(
                fontSize = 15.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainer,
            ),
            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
            modifier = Modifier
                .fillMaxWidth()
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
            decorationBox = { innerTextField ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            MiuixTheme.colorScheme.surfaceContainer,
                            RoundedCornerShape(12.dp),
                        )
                        // 浅色主题下 surfaceContainer 与卡片底色几乎同色，加一圈淡描边
                        // 才能看出这是一个输入框而不是一行普通文本
                        .border(
                            width = 1.dp,
                            color = MiuixTheme.colorScheme.onSurfaceContainerVariant.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(12.dp),
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (fieldValue.text.isEmpty()) {
                        Text(
                            text = placeholder,
                            fontSize = 15.sp,
                            color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                        )
                    }
                    innerTextField()
                }
            },
        )
        if (hint.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = hint,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }
    }
}

/**
 * 只做长度上限：不 trim、不过滤、不格式化。
 *
 * 文本没超长时**原样返回同一个对象**——selection / composition / 组合态一个字段都不碰；
 * 超长时才截断，并把 selection 收进新长度内（composition 随之丢弃：被截断的组合区间已经不可能合法）。
 */
private fun capToMaxLength(value: TextFieldValue, maxLength: Int): TextFieldValue {
    if (value.text.length <= maxLength) return value
    val text = value.text.take(maxLength)
    val start = value.selection.start.coerceIn(0, text.length)
    val end = value.selection.end.coerceIn(0, text.length)
    return TextFieldValue(text = text, selection = TextRange(start, end))
}

/** 卡片内分隔线（左右与偏好项同 16dp）。 */
@Composable
private fun RomDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(0.5.dp)
            .background(MiuixTheme.colorScheme.surfaceContainer),
    )
}

/** 设备列表下拉：按机型名反查设备代号（内置 224 台 + 远端刷新）。 */
@Composable
private fun DeviceSpinner(
    devices: List<RomDevice>,
    current: RomQueryForm,
    onSelect: (String) -> Unit,
) {
    val names = remember(devices) { devices.map { it.name } }
    // 与分区页的「目标分区」同一个组件：OS4 玻璃下拉的展开动画、OS3 覆盖层列表都由它决定
    MiuixDropdown(
        title = stringResource(R.string.rom_field_device),
        summary = current.deviceName.ifEmpty { stringResource(R.string.rom_field_device_empty) },
        items = names,
        selectedIndex = names.indexOf(current.deviceName),
        enabled = devices.isNotEmpty(),
        onSelect = onSelect,
    )
}

/** 通用下拉。 */
@Composable
private fun RomDropdown(
    title: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    // 区域 / 渠道 / Android 版本与分区页的下拉走同一个组件，动画与主题色一致
    MiuixDropdown(
        title = title,
        summary = selected,
        items = options,
        selectedIndex = options.indexOf(selected),
        enabled = true,
        onSelect = onSelect,
    )
}

// ———— 状态卡片 ————

@Composable
private fun LoadingCard() {
    AppCard(modifier = Modifier.nextCard()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                progress = null,
                height = 3.dp,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.rom_state_loading),
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }
    }
}

@Composable
private fun RomEmptyCard() {
    AppCard(modifier = Modifier.nextCard()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Text(
                text = stringResource(R.string.rom_state_empty_title),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurfaceContainer,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.rom_state_empty_body),
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }
    }
}

@Composable
private fun RomIdleCard(deviceTableSource: String) {
    AppCard(modifier = Modifier.nextCard()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Text(
                text = stringResource(R.string.rom_state_idle),
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainer,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.rom_query_hint),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
            if (deviceTableSource.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.rom_device_table, deviceTableSource),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                )
            }
        }
    }
}

@Composable
private fun RomErrorCard(state: RomQueryState.Error) {
    Card(
        modifier = Modifier.nextCard(),
        colors = CardDefaults.defaultColors(
            color = MiuixTheme.colorScheme.errorContainer,
            contentColor = MiuixTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Text(
                text = stringResource(R.string.rom_state_error_title),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(6.dp))
            Text(text = romErrorText(state.kind), fontSize = 13.sp)
            if (state.detail.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(text = state.detail, fontSize = 12.sp)
            }
        }
    }
}

/** 错误类别 → 文案（不把异常原文当主文案，原文只作为补充的 detail）。 */
@Composable
private fun romErrorText(kind: RomErrorKind): String = stringResource(
    when (kind) {
        RomErrorKind.Network -> R.string.rom_error_network
        RomErrorKind.EmptyResponse -> R.string.rom_error_empty_response
        RomErrorKind.Parse -> R.string.rom_error_parse
        RomErrorKind.UnknownDevice -> R.string.rom_error_unknown_device
        RomErrorKind.BadInput -> R.string.rom_error_bad_input
    },
)

// ———— 结果 ————

/**
 * 结果区：每个 ROM 节点一张卡片 + 服务端整体注意事项 + XMS 安装包区块。
 *
 * 字段清单对齐官方 Updater 的结果卡片：设备代号 / 分支版本 / 系统版本 / 主要版本 /
 * 安卓版本 / 包类型 / SDK 版本 / 安全补丁 / 指纹信息 / 构建时间 / 文件名称 /
 * 文件校验(MD5) / 文件大小 / 四条下载链接（各带「复制」与「打开」）/ 更新日志 / 注意事项。
 *
 * 其中「SDK 版本 / 安全补丁 / 指纹信息 / 构建时间」**不在 miotaV3 的响应里**，是对 ROM 包
 * 做 HTTP Range 读取 META-INF/com/android/metadata.pb 得到的（见 romquery/RomOtaMeta.kt）。
 * 这几行按 [RomOtaMetaState] 显示「加载中 / 成功 / 失败（原因）」，不会留空白。
 */
@Composable
private fun RomResultSection(
    entries: List<RomEntry>,
    notice: String,
    otaMeta: Map<String, RomOtaMetaState>,
    xms: RomXmsState,
    onCopy: (String) -> Unit,
    onOpen: (String) -> Unit,
    onRetryXms: () -> Unit,
) {
    SmallTitle(text = stringResource(R.string.rom_result_title))
    entries.forEach { entry ->
        RomEntryCard(
            entry = entry,
            otaMeta = otaMeta[entry.id] ?: RomOtaMetaState.Idle,
            onCopy = onCopy,
            onOpen = onOpen,
        )
    }
    // 服务端下发的整体注意事项（miotaV3 的 gentleNotice），可能很长，给折叠 + 复制
    if (notice.isNotEmpty()) {
        SmallTitle(text = stringResource(R.string.rom_notice_title))
        AppCard(modifier = Modifier.nextCard()) {
            RomTextSection(
                lines = notice.split("\n").filter { it.isNotBlank() },
                copyText = notice,
                onCopy = onCopy,
            )
        }
    }
    // XMS 安装包区块（对应官方 App 的 xmsUpdateInfo + getXmsVer）
    RomXmsSection(state = xms, onCopy = onCopy, onOpen = onOpen, onRetry = onRetryXms)
}

/** 折叠状态下更新日志 / 注意事项最多显示多少行。 */
private const val ROM_COLLAPSED_LINES = 12

@Composable
private fun RomEntryCard(
    entry: RomEntry,
    otaMeta: RomOtaMetaState,
    onCopy: (String) -> Unit,
    onOpen: (String) -> Unit,
) {
    val betaTag = stringResource(R.string.rom_tag_beta)
    val govTag = stringResource(R.string.rom_tag_gov)
    AppCard(modifier = Modifier.nextCard()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.version,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurfaceContainer,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                KindBadge(entry.kind)
            }

            Spacer(Modifier.height(2.dp))

            // —— 与官方 App 一致的「标签 : 值」行；长值（指纹 / MD5 / 文件名）自动换行 ——
            RomInfoRow(stringResource(R.string.rom_label_device), entry.device)
            RomInfoRow(stringResource(R.string.rom_label_branch), branchLabel(entry.branch))
            RomInfoRow(stringResource(R.string.rom_label_system_version), entry.version)
            RomInfoRow(stringResource(R.string.rom_label_big_version), entry.bigVersion)
            RomInfoRow(stringResource(R.string.rom_label_android), entry.androidBase)
            RomInfoRow(stringResource(R.string.rom_label_type), packageTypeLabel(entry.packageType))
            OtaMetaRows(otaMeta = otaMeta, hasDownload = entry.downloads.isNotEmpty())
            RomInfoRow(stringResource(R.string.rom_label_file), entry.fileName, monospace = true)
            if (entry.md5.isNotEmpty()) {
                RomInfoRow(
                    label = stringResource(R.string.rom_label_md5),
                    value = RomFormat.md5Text(entry.md5),
                    monospace = true,
                    onCopy = { onCopy(RomFormat.md5Text(entry.md5)) },
                )
            }
            RomInfoRow(stringResource(R.string.rom_label_size), RomFormat.humanFileSize(entry.fileSize))
            val tags = ArrayList<String>(2)
            if (entry.isBeta) tags.add(betaTag)
            if (entry.isGov) tags.add(govTag)
            if (tags.isNotEmpty()) {
                RomInfoRow(stringResource(R.string.rom_label_tags), tags.joinToString(" · "))
            }

            // —— 下载链接：四条，每条都带「复制」与「打开」两个图标 ——
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.rom_label_downloads),
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
            if (entry.downloads.isEmpty()) {
                RomMutedText(stringResource(R.string.rom_no_downloads))
            } else {
                entry.downloads.forEach { download ->
                    DownloadRow(download = download, onCopy = onCopy, onOpen = onOpen)
                }
                // RNA 的 _xiaomi_official()：官方直链不可用时只保留 CDN 两条
                if (!entry.officialAvailable) {
                    RomMutedText(stringResource(R.string.rom_official_unavailable))
                }
                RomMutedText(stringResource(R.string.rom_download_hint))
            }

            // —— 更新日志：可折叠 + 限高滚动 + 复制 ——
            if (entry.changelog.isNotEmpty()) {
                RomTextSection(
                    title = stringResource(R.string.rom_changelog_title),
                    lines = entry.changelog,
                    copyText = RomFormat.joinLines(entry.changelog),
                    onCopy = onCopy,
                )
            }
        }
    }
}

/**
 * SDK 版本 / 安全补丁 / 指纹信息 / 构建时间四行。
 *
 * 这四项来自 ROM 包的 metadata.pb（Range 读取），是**异步**补的，所以三种状态都要说得出话：
 * 加载中显示「获取中…」，失败显示原因（HTTP 403 / 不支持 Range / 包里没有 metadata），
 * 成功但某个字段服务端没给时显示 [R.string.rom_value_unknown]，绝不渲染空白行。
 */
@Composable
private fun OtaMetaRows(otaMeta: RomOtaMetaState, hasDownload: Boolean) {
    val sdkLabel = stringResource(R.string.rom_label_sdk)
    val patchLabel = stringResource(R.string.rom_label_patch)
    val fingerprintLabel = stringResource(R.string.rom_label_fingerprint)
    val buildLabel = stringResource(R.string.rom_label_build_time)
    val unknown = stringResource(R.string.rom_value_unknown)
    when (otaMeta) {
        // 没有下载链接 ⇒ 读不到包尾的 metadata.pb：明说原因，不留空行
        RomOtaMetaState.Idle -> if (!hasDownload) {
            RomMutedText(stringResource(R.string.rom_ota_meta_no_link))
        }

        RomOtaMetaState.Loading -> {
            val loading = stringResource(R.string.rom_ota_meta_loading)
            RomInfoRow(sdkLabel, loading)
            RomInfoRow(patchLabel, loading)
            RomInfoRow(fingerprintLabel, loading)
            RomInfoRow(buildLabel, loading)
        }

        is RomOtaMetaState.Unavailable -> {
            RomMutedText(stringResource(R.string.rom_ota_meta_failed, otaMeta.reason))
            RomInfoRow(sdkLabel, unknown)
            RomInfoRow(patchLabel, unknown)
            RomInfoRow(fingerprintLabel, unknown)
            RomInfoRow(buildLabel, unknown)
        }

        is RomOtaMetaState.Ready -> {
            val meta = otaMeta.meta
            RomInfoRow(sdkLabel, meta.sdkLevel.ifEmpty { unknown })
            RomInfoRow(patchLabel, meta.securityPatchLevel.ifEmpty { unknown })
            RomInfoRow(fingerprintLabel, meta.fingerprint.ifEmpty { unknown }, monospace = true)
            RomInfoRow(buildLabel, meta.buildTime.ifEmpty { unknown })
        }
    }
}

/** 一行「标签 : 值」；[onCopy] 不为空时右侧多一个复制图标。 */
@Composable
private fun RomInfoRow(
    label: String,
    value: String,
    monospace: Boolean = false,
    onCopy: (() -> Unit)? = null,
) {
    if (value.isBlank()) return
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            modifier = Modifier.width(96.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceContainer,
            fontFamily = if (monospace) FontFamily.Monospace else null,
            modifier = Modifier.weight(1f),
        )
        if (onCopy != null) {
            IconButton(onClick = onCopy, minHeight = 20.dp) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Copy),
                    contentDescription = stringResource(R.string.rom_action_copy),
                    tint = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/** 卡片内的一行说明文字（小一号、次要色）。 */
@Composable
private fun RomMutedText(text: String) {
    Spacer(Modifier.height(6.dp))
    Text(
        text = text,
        fontSize = 11.sp,
        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
    )
}

/**
 * 可折叠 / 限高滚动的长文本块（更新日志、注意事项）。
 *
 * 折叠态只显示前 [ROM_COLLAPSED_LINES] 行（截断行数由 [RomFormat.changelogView] 算），
 * 展开后整段可滚动；右上角固定一个「复制」按钮，长日志可以直接拷走。
 * 这里刻意不引入任何新的动画曲线：只做「显示 / 不显示」的状态切换，与页面其它部分一致。
 */
@Composable
private fun RomTextSection(
    lines: List<String>,
    copyText: String,
    onCopy: (String) -> Unit,
    title: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val preview = RomFormat.changelogView(lines, ROM_COLLAPSED_LINES)
    if (title != null) {
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { onCopy(copyText) }, minHeight = 24.dp) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Copy),
                    contentDescription = stringResource(R.string.rom_action_copy),
                    tint = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
    Spacer(Modifier.height(4.dp))
    val visible = if (expanded) lines else preview.shown
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = if (expanded) 320.dp else 180.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        visible.forEach { line ->
            Text(
                text = line,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainer,
                modifier = Modifier.padding(vertical = 1.dp),
            )
        }
    }
    if (preview.truncated) {
        TextButton(
            text = if (expanded) {
                stringResource(R.string.rom_action_collapse)
            } else {
                stringResource(R.string.rom_action_expand, preview.hidden)
            },
            onClick = { expanded = !expanded },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun KindBadge(kind: RomEntryKind) {
    val label = stringResource(
        when (kind) {
            RomEntryKind.Current -> R.string.rom_kind_current
            RomEntryKind.Latest -> R.string.rom_kind_latest
            RomEntryKind.Incremental -> R.string.rom_kind_incremental
            RomEntryKind.Cross -> R.string.rom_kind_cross
        },
    )
    Box(
        Modifier
            .background(MiuixTheme.colorScheme.surfaceContainer, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(text = label, fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceContainerVariant)
    }
}

/** 一条下载链接：标签 + URL + 「复制」图标 + 「打开」图标（对齐官方 App 的两个图标）。 */
@Composable
private fun DownloadRow(download: RomDownload, onCopy: (String) -> Unit, onOpen: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .clickable { onOpen(download.url) },
        ) {
            Text(
                text = download.label,
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainer,
            )
            Text(
                text = download.url,
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        IconButton(onClick = { onCopy(download.url) }, minHeight = 26.dp) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Copy),
                contentDescription = stringResource(R.string.rom_action_copy),
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
        IconButton(onClick = { onOpen(download.url) }, minHeight = 26.dp) {
            Icon(
                // 旧 MiuixIcons.Basic.ArrowRight 在符号库里没有同名图标；
                // 库自身的 ArrowPreference 用 Next + Light 字重，这里与之一致。
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Next, weight = SymbolWeights.Light),
                contentDescription = stringResource(R.string.rom_action_open),
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * XMS 安装包区块（对应官方 App 结果页里的 XMS 卡片）。
 *
 * 四种状态各有文案：加载中 / 本次查询没有 XMS 内容 / 失败（原因 + 重试）/ 成功
 * （目标版本、当前版本、安装包数量、逐个安装包的名称 + 版本号 + 复制/打开、注意事项）。
 */
@Composable
private fun RomXmsSection(
    state: RomXmsState,
    onCopy: (String) -> Unit,
    onOpen: (String) -> Unit,
    onRetry: () -> Unit,
) {
    if (state is RomXmsState.Idle) return
    SmallTitle(text = stringResource(R.string.rom_xms_title))
    AppCard(modifier = Modifier.nextCard()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            when (state) {
                RomXmsState.Idle -> Unit

                RomXmsState.Loading -> {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        progress = null,
                        height = 3.dp,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.rom_xms_loading),
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                    )
                }

                RomXmsState.NotAvailable -> Text(
                    text = stringResource(R.string.rom_xms_not_available),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                )

                is RomXmsState.Failed -> {
                    Text(
                        text = stringResource(R.string.rom_xms_failed, state.reason),
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.error,
                    )
                    TextButton(
                        text = stringResource(R.string.rom_action_retry),
                        onClick = onRetry,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is RomXmsState.Ready -> {
                    val info = state.info
                    RomXmsHeader(info)
                    if (info.apps.isEmpty()) {
                        RomMutedText(stringResource(R.string.rom_xms_packages_empty))
                    } else {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.rom_xms_packages),
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                        )
                        info.apps.forEach { app ->
                            XmsAppRow(app = app, onCopy = onCopy, onOpen = onOpen)
                        }
                    }
                    if (info.gentleNotice.isNotEmpty()) {
                        RomTextSection(
                            title = stringResource(R.string.rom_notice_title),
                            lines = info.gentleNotice.split("\n").filter { it.isNotBlank() },
                            copyText = info.gentleNotice,
                            onCopy = onCopy,
                        )
                    }
                    if (info.changelog.isNotEmpty()) {
                        RomTextSection(
                            title = stringResource(R.string.rom_changelog_title),
                            lines = info.changelog,
                            copyText = RomFormat.joinLines(info.changelog),
                            onCopy = onCopy,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RomXmsHeader(info: RomXmsInfo) {
    RomInfoRow(stringResource(R.string.rom_xms_target_version), info.lstVer)
    RomInfoRow(stringResource(R.string.rom_xms_current_version), info.curVer)
    if (info.pkgCnt > 0) {
        RomInfoRow(stringResource(R.string.rom_xms_package_count), info.pkgCnt.toString())
    }
    if (info.prio > 1) {
        RomInfoRow(stringResource(R.string.rom_xms_prio), info.prio.toString())
    }
}

/** 一个 XMS 安装包：名称 + 版本号 + 「复制」/「打开」两个图标。 */
@Composable
private fun XmsAppRow(app: RomXmsApp, onCopy: (String) -> Unit, onOpen: (String) -> Unit) {
    val url = app.downloadUrls.firstOrNull()
    val versionText = listOf(app.versionCode, app.fileSize)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = app.displayName,
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainer,
                modifier = Modifier.weight(1f),
            )
            if (url != null) {
                IconButton(onClick = { onCopy(url) }, minHeight = 26.dp) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Copy),
                        contentDescription = stringResource(R.string.rom_action_copy),
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = { onOpen(url) }, minHeight = 26.dp) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Next, weight = SymbolWeights.Light),
                        contentDescription = stringResource(R.string.rom_action_open),
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        if (versionText.isNotEmpty()) {
            Text(
                text = versionText,
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }
        if (app.packageName.isNotEmpty()) {
            Text(
                text = app.packageName,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }
    }
}

/** F = 稳定版，X = 开发版（上游同名字段）。 */
@Composable
private fun branchLabel(branch: String): String = when (branch) {
    "F" -> stringResource(R.string.rom_branch_stable)
    "X" -> stringResource(R.string.rom_branch_dev)
    else -> ""
}

/** 包类型：rom = 整包，ota = 增量包（服务端字段 type）。 */
@Composable
private fun packageTypeLabel(type: String): String = when (type.lowercase()) {
    "rom" -> stringResource(R.string.rom_type_full)
    "ota" -> stringResource(R.string.rom_type_incremental)
    else -> type
}

// ———— 查询历史 ————

/**
 * 一条历史：机型名 + 相对时间 / 一行参数摘要（代号 · 区域 · 渠道 · Android）+ 版本号与结果条数。
 *
 * 整行可点：回填表单并立即重新查询（[RomQueryScreen] 的 onSelectHistory）。
 */
@Composable
private fun RomHistoryRow(entry: RomQueryHistoryEntry, onClick: () -> Unit) {
    val meta = listOf(
        entry.codeName,
        entry.regionLabel,
        entry.carrierLabel,
        stringResource(R.string.rom_label_android) + " " + entry.androidVersion,
    ).filter { it.isNotBlank() }.joinToString(" · ")
    val tail = buildList {
        if (entry.systemVersion.isNotBlank()) {
            add(stringResource(R.string.rom_history_build, entry.systemVersion))
        }
        add(stringResource(R.string.rom_history_results, entry.resultCount))
    }.joinToString(" · ")

    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = entry.deviceName.ifBlank { entry.codeName },
                fontSize = 15.sp,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = romHistoryTimeText(entry.queriedAt),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = meta,
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = tail,
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 历史条目的时间文案：相对时间（刚刚 / N 分钟前 / N 小时前 / 昨天），更早给 yyyy-MM-dd HH:mm。 */
@Composable
private fun romHistoryTimeText(queriedAt: Long): String =
    when (val label = RomQueryHistoryTime.label(queriedAt)) {
        RomHistoryTimeLabel.JustNow -> stringResource(R.string.rom_history_time_now)
        is RomHistoryTimeLabel.MinutesAgo ->
            stringResource(R.string.rom_history_time_minutes, label.minutes)

        is RomHistoryTimeLabel.HoursAgo ->
            stringResource(R.string.rom_history_time_hours, label.hours)

        RomHistoryTimeLabel.Yesterday -> stringResource(R.string.rom_history_time_yesterday)
        is RomHistoryTimeLabel.Absolute -> label.text
    }

// ———— 小米账号 ————

/**
 * 账号卡：未登录 / 已登录 / 已过期三态。
 *
 * 与上游 LoginCardView + LoginDialog 的行为一致：未登录点「登录」打开弹窗，
 * 已登录显示 userId 并给「退出登录」，过期则提示重新登录。
 */
@Composable
private fun AccountCard(
    loginState: RomLoginState,
    onOpenLogin: () -> Unit,
    onLogout: () -> Unit,
) {
    val title = when (loginState) {
        RomLoginState.NotLoggedIn -> stringResource(R.string.rom_login_state_anonymous)
        is RomLoginState.LoggedIn -> stringResource(R.string.rom_login_state_logged_in)
        is RomLoginState.Expired -> stringResource(R.string.rom_login_state_expired)
    }
    val summary = when (loginState) {
        RomLoginState.NotLoggedIn -> stringResource(R.string.rom_login_state_anonymous_summary)
        is RomLoginState.LoggedIn -> "ID " + loginState.data.userId.orEmpty()
        is RomLoginState.Expired -> stringResource(R.string.rom_login_state_expired_summary)
    }

    AppCard(modifier = Modifier.firstCard()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = summary,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }
        when (loginState) {
            RomLoginState.NotLoggedIn -> TextButton(
                text = stringResource(R.string.rom_login_action),
                onClick = onOpenLogin,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .padding(bottom = 6.dp),
            )

            is RomLoginState.Expired -> Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .padding(bottom = 6.dp),
            ) {
                TextButton(
                    text = stringResource(R.string.rom_login_action),
                    onClick = onOpenLogin,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = stringResource(R.string.rom_login_logout),
                    onClick = onLogout,
                    modifier = Modifier.weight(1f),
                )
            }

            is RomLoginState.LoggedIn -> TextButton(
                text = stringResource(R.string.rom_login_logout),
                onClick = onLogout,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .padding(bottom = 6.dp),
            )
        }
    }
}

/**
 * 登录弹窗：账号 / 密码 / 国际版 / 保存密码 / 两步验证码，外壳走项目统一的 [AppDialog]。
 *
 * **必须由 MainScreen 的根层调用**（与 ConfirmFlashDialog / RebootDialog 同级）：
 * OS4 的 [AppDialog] 在同一窗口里自绘一整屏 Box，只盖得住排在它后面的内容。放在
 * [RomQueryScreen] 里时它排在 PageScaffold 之前，页面一铺满就把它整块盖掉——弹窗组合成功、
 * 语义树上也有，屏幕上却一个像素都看不到，用户看到的就是「点登录没反应」。
 */
@Composable
internal fun RomLoginDialog(
    login: RomLoginUiState,
    onDismiss: () -> Unit,
    onAccountChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onGlobalChange: (Boolean) -> Unit,
    onSavePasswordChange: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    onSelectTwoFactor: (Int) -> Unit,
    onTicketChange: (String) -> Unit,
    onSubmitTicket: () -> Unit,
    onBackToCredentials: () -> Unit,
) {
    // 标题 / 摘要 / 表单全部由 [RomLoginUiState.stage] 决定：同一个 [AppDialog] 里
    // 只有一套表单，验证码阶段不存在「底下的账号密码框」。
    val twoFactor = login.stage == RomLoginStage.TwoFactor
    AppBottomSheet(
        show = true,
        title = stringResource(
            if (twoFactor) R.string.rom_login_two_factor_title else R.string.rom_login_title,
        ),
        summary = stringResource(
            if (twoFactor) R.string.rom_login_two_factor_summary else R.string.rom_login_summary,
        ),
        onDismissRequest = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth()) {
            // 账号密码与两步验证是**同一个弹窗的两个阶段**：同一时刻只有一套表单在组合里。
            // 以前两套表单写在同一个 Column 里，验证码阶段底下还留着账号密码框，
            // 看起来就是「两个登录框叠在一起」。
            if (login.stage == RomLoginStage.TwoFactor) {
                // —— 第二步：两步验证（选接收方式 + 填验证码）——
                // 「选一种方式接收验证码」只在**还没发出**的时候有意义；发出去之后换成
                // 「验证码已发出，请输入」，否则弹窗会一直让用户「选一种方式」。
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        if (login.twoFactorSent) {
                            R.string.rom_login_two_factor_sent
                        } else {
                            R.string.rom_login_two_factor_hint
                        },
                    ),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceContainer,
                )
                if (!login.twoFactorSent && login.twoFactorOptions.contains(4)) {
                    TextButton(
                        text = stringResource(R.string.rom_login_send_phone),
                        onClick = { onSelectTwoFactor(4) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (!login.twoFactorSent && login.twoFactorOptions.contains(8)) {
                    TextButton(
                        text = stringResource(R.string.rom_login_send_email),
                        onClick = { onSelectTwoFactor(8) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (login.twoFactorSent) {
                    RomTextField(
                        label = stringResource(R.string.rom_login_ticket_label),
                        value = login.ticket,
                        placeholder = "",
                        hint = "",
                        onValueChange = onTicketChange,
                        maxLength = 16,
                        testTag = RomLoginTags.Ticket,
                    )
                    Button(
                        onClick = onSubmitTicket,
                        enabled = !login.isVerifying,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .padding(bottom = 2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.rom_login_submit_ticket),
                            fontSize = 15.sp,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                // 回到账号密码阶段的唯一出口：验证码收不到 / 想换账号时用，不必关掉整个弹窗
                // （关掉会把已经输入好的账号密码一起丢掉）。
                TextButton(
                    text = stringResource(R.string.rom_login_back_to_credentials),
                    onClick = onBackToCredentials,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                // —— 第一步：账号 / 密码 / 国际版 / 保存密码 ——
                RomTextField(
                    label = stringResource(R.string.rom_account_label),
                    value = login.account,
                    placeholder = stringResource(R.string.rom_account_placeholder),
                    hint = "",
                    onValueChange = onAccountChange,
                    testTag = RomLoginTags.Account,
                )
                RomTextField(
                    label = stringResource(R.string.rom_password_label),
                    value = login.password,
                    placeholder = stringResource(R.string.rom_password_placeholder),
                    hint = "",
                    onValueChange = onPasswordChange,
                    password = true,
                    testTag = RomLoginTags.Password,
                )
                SwitchPreference(
                    checked = login.global,
                    onCheckedChange = onGlobalChange,
                    title = stringResource(R.string.rom_login_global),
                    summary = stringResource(R.string.rom_login_global_summary),
                    insideMargin = PaddingValues(horizontal = 0.dp, vertical = 10.dp),
                )
                SwitchPreference(
                    checked = login.savePassword,
                    onCheckedChange = onSavePasswordChange,
                    title = stringResource(R.string.rom_login_save_password),
                    summary = stringResource(R.string.rom_login_save_password_summary),
                    insideMargin = PaddingValues(horizontal = 0.dp, vertical = 10.dp),
                )
            }

            // 登录失败：分类文案 + 「Server said:」一行（含 HTTP 状态码与响应原文片段）+ 复制诊断信息。
            // 这一块的硬要求：**永远说得出原因**（至少是 HTTP 状态码 + 响应原文片段），
            // 不允许只剩一句「服务端拒绝了这次登录，但没有返回原因」。
            login.error?.let { error ->
                val context = LocalContext.current
                Spacer(Modifier.height(10.dp))
                Text(
                    text = loginErrorText(error, login.errorDetail),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.error,
                )
                // 「需要图形验证码」是最容易被误读成「密码错」的一类，单独补一句说明
                if (error == RomLoginError.CaptchaRequired) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.rom_login_error_captcha_hint),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                    )
                }
                // HTTP 200 但 body 为空 / 只有空白：明确说出来（这是最常见的一种「没有原因」）
                if (login.errorEmptyBody && login.errorStatus > 0) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.rom_login_error_empty_response, login.errorStatus),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.error,
                    )
                }
                // 「Server said:」那一行：服务端原话（code/desc/tips）优先，其次是 HTTP 现场
                // （状态码 + Content-Type + 原文片段）。未知拒绝已经把原话当主文案，不再重复。
                val saidLine = if (login.errorServerSaid.isNotBlank()) {
                    login.errorServerSaid
                } else {
                    login.errorDetail
                }
                if (login.errorDetail.isNotEmpty() && error != RomLoginError.ServerRejected) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.rom_login_error_server_detail, login.errorDetail),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                    )
                }
                if (saidLine.isNotBlank() && saidLine != login.errorDetail) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.rom_login_error_server_detail, saidLine),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                    )
                }
                // 复制诊断信息：完整 URL / 请求字段名（不含密码与 hash）/ HTTP 状态 /
                // Content-Type / 响应前 1KB。没有诊断报告时退回只复制服务端原话。
                val copyText = login.errorDiag.ifBlank { login.errorDetail }
                if (copyText.isNotEmpty()) {
                    TextButton(
                        text = stringResource(
                            if (login.errorDiag.isNotBlank()) {
                                R.string.rom_login_diag_copy
                            } else {
                                R.string.rom_login_detail_copy
                            },
                        ),
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText("xiaomi-login-diag", copyText),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (login.errorCaptchaUrl.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = login.errorCaptchaUrl,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
                    )
                }
            }

            // 上一次运行崩溃的现场：进程被杀时弹不出提示，只能下次带出来，让用户复制给开发者
            if (login.errorCrashNotice && login.errorDiag.isNotEmpty()) {
                val crashContext = LocalContext.current
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.rom_login_crash_notice),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.error,
                )
                TextButton(
                    text = stringResource(R.string.rom_login_diag_copy),
                    onClick = {
                        val clipboard = crashContext.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("xiaomi-login-crash", login.errorDiag),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // 「登录」按钮只在账号密码阶段出现：两步验证阶段的提交按钮是上面那个
            // 「提交验证码并登录」，两个阶段各有一个，不会同时出现。
            if (login.stage == RomLoginStage.Credentials) {
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onSubmit,
                    enabled = !login.isLoggingIn,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (login.isLoggingIn) R.string.rom_login_action_loading else R.string.rom_login_action,
                        ),
                        fontSize = 15.sp,
                    )
                }
            }
        }
    }
}

/**
 * 登录失败类别 → 文案。
 *
 * 「密码错」只是其中一类：需要图形验证码、账号被锁、其它服务端拒绝各有自己的文案，
 * 服务端的 code/desc/tips 由调用处单独显示（[RomLoginUiState.errorDetail]）。
 */
@Composable
private fun loginErrorText(error: RomLoginError, detail: String = ""): String =
    loginErrorText(LocalContext.current.resources, error, detail)

/**
 * [loginErrorText] 的资源实现（不依赖 Compose，单测可直接断言文案）。
 *
 * [R.string.rom_login_error_server] 带 `%1$s`，调用点**必须**把服务端原话当参数传进去。
 * 这里原来写的是 `stringResource(id)`：只取模板、把 detail 丢在一边，弹窗里就直接显示
 * 「服务端返回：%1$s」这段占位符原文。服务端拒绝时也可能不带 message（`ServerRejected(null, "")`），
 * 那种情况退回**不带占位符**的固定文案 [R.string.rom_login_error_server_generic]。
 */
internal fun loginErrorText(resources: Resources, error: RomLoginError, detail: String = ""): String {
    if (error == RomLoginError.ServerRejected) {
        return if (detail.isNotBlank()) {
            resources.getString(R.string.rom_login_error_server, detail)
        } else {
            resources.getString(R.string.rom_login_error_server_generic)
        }
    }
    val id = when (error) {
        RomLoginError.EmptyCredentials -> R.string.rom_login_error_empty
        RomLoginError.Network -> R.string.rom_login_error_network
        // 服务端明确说账号或密码不正确（code 70016 一类）
        RomLoginError.WrongPassword -> R.string.rom_login_error_failed
        // 服务端要图形验证码：不是密码错，必须明说
        RomLoginError.CaptchaRequired -> R.string.rom_login_error_captcha
        RomLoginError.AccountLocked -> R.string.rom_login_error_locked
        RomLoginError.AccountNotFound -> R.string.rom_login_error_not_found
        RomLoginError.RateLimited -> R.string.rom_login_error_rate_limited
        RomLoginError.ServerBusy -> R.string.rom_login_error_busy
        // 未知拒绝（ServerRejected）在上面的 if 里已经处理，这里只为穷尽 when
        RomLoginError.ServerRejected -> R.string.rom_login_error_server_generic
        RomLoginError.Security -> R.string.rom_login_error_security
        RomLoginError.TwoFactorUnsupported -> R.string.rom_login_error_two_factor
        RomLoginError.VerificationCode -> R.string.rom_login_error_code
    }
    return resources.getString(id)
}

/** 一次性提示 → 文案（Snackbar）。 */
@Composable
private fun romNoticeText(notice: RomQueryNotice): String = when (notice) {
    RomQueryNotice.LoggingIn -> stringResource(R.string.rom_notice_logging_in)
    RomQueryNotice.LoginSuccess -> stringResource(R.string.rom_notice_login_ok)
    RomQueryNotice.LogoutSuccess -> stringResource(R.string.rom_notice_logout_ok)
    RomQueryNotice.SessionExpired -> stringResource(R.string.rom_notice_session_expired)
    RomQueryNotice.SendCodeFailed -> stringResource(R.string.rom_notice_send_code_failed)
    RomQueryNotice.HistoryCleared -> stringResource(R.string.rom_history_cleared)
    // 服务端原话（code/desc/tips）直接进 Snackbar，一字不改
    is RomQueryNotice.LoginFailed -> notice.message
    is RomQueryNotice.FilledCurrentDevice -> if (notice.knownDevice) {
        stringResource(R.string.rom_fill_done, notice.model)
    } else {
        stringResource(R.string.rom_fill_unknown)
    }
}