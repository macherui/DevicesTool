package com.machrui.devicestool.romquery

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.machrui.devicestool.logging.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 登录失败类别（UI 侧映射到文案）。
 *
 * 原来只有一个 `LoginFailed`，UI 把它硬编码成「账号或密码不正确」——服务端要图形验证码、
 * 账号被锁、服务端拒绝都被谎报成密码错。现在按服务端语义分成四类，配合
 * [RomLoginUiState.errorDetail]（服务端 desc/tips 原话）一起显示。
 */
enum class RomLoginError {
    EmptyCredentials,
    Network,

    /** 服务端明确说账号或密码不正确（code 70016 一类）。 */
    WrongPassword,

    /** 服务端要求图形验证码（result=captcha / code=70022）：不是密码错。 */
    CaptchaRequired,

    /** 账号被锁 / 冻结 / 禁用。 */
    AccountLocked,

    /** 账号不存在 / 未注册（手机号或邮箱写错）。 */
    AccountNotFound,

    /** 操作太频繁被限流。 */
    RateLimited,

    /** 服务端繁忙 / 临时不可用。 */
    ServerBusy,

    /** 其它服务端拒绝（原文在 errorDetail 里）。 */
    ServerRejected,

    Security,
    TwoFactorUnsupported,
    VerificationCode,
}

/**
 * 一次性的操作提示（Snackbar 用，展示后由 [RomQueryViewModel.clearNotice] 清掉）。
 *
 * 需要带参数的提示（「已填入 <型号>」）走 data class，文案映射统一放在 UI 层（strings.xml）。
 */
sealed interface RomQueryNotice {

    data object LoggingIn : RomQueryNotice
    data object LoginSuccess : RomQueryNotice
    data object LogoutSuccess : RomQueryNotice
    data object SessionExpired : RomQueryNotice
    data object SendCodeFailed : RomQueryNotice

    /** 「填入当前设备信息」：[model] 是机型名（没有机型名时退化成设备代号）。 */
    data class FilledCurrentDevice(val model: String, val knownDevice: Boolean) : RomQueryNotice

    /** 查询历史已清空。 */
    data object HistoryCleared : RomQueryNotice

    /** 登录被服务端拒绝：把服务端的 code/desc/tips 原话直接弹给用户（Snackbar）。 */
    data class LoginFailed(val message: String) : RomQueryNotice
}

/**
 * 登录弹窗当前处在哪一步。
 *
 * 两步验证是**同一个弹窗的第二个阶段**，不是叠在账号密码框上面的第二个弹窗：
 * UI 只用这一个开关决定渲染哪一套表单，所以两个登录框不可能同时出现在屏幕上。
 */
enum class RomLoginStage {
    /** 第一步：账号 / 密码 / 国际版 / 保存密码。 */
    Credentials,

    /** 第二步：选验证码接收方式 + 填验证码。 */
    TwoFactor,
}

/** 登录弹窗的状态。 */
data class RomLoginUiState(
    val showDialog: Boolean = false,
    /** 弹窗处在哪一步（见 [RomLoginStage]）；同一时刻只有一个阶段可见。 */
    val stage: RomLoginStage = RomLoginStage.Credentials,
    val account: String = "",
    val password: String = "",
    val global: Boolean = false,
    val savePassword: Boolean = false,
    val isLoggingIn: Boolean = false,
    val error: RomLoginError? = null,
    /** 服务端原话（desc / tips / code），原样透传，不做改写。 */
    val errorDetail: String = "",
    /** 服务端要求图形验证码时给的验证地址（可能为空）。 */
    val errorCaptchaUrl: String = "",
    /**
     * `Server said:` 那一行（HTTP 状态码 + Content-Type + 响应原文片段）。
     *
     * 与 [errorDetail] 的分工：errorDetail 是「服务端说了什么」（分类器用它当主文案或副文案），
     * 这里是「HTTP 层面的现场」——永远带状态码，空响应时会写明 `empty body (0 B)`。
     */
    val errorServerSaid: String = "",
    /** 可复制的完整诊断报告（已脱敏：不含密码 / hash / cookie / token，账号只留后 4 位）。 */
    val errorDiag: String = "",
    /** 失败时的 HTTP 状态码（0 = 请求没到服务端）。 */
    val errorStatus: Int = 0,
    /** 响应体为空 / 只有空白：UI 显示「服务端返回空响应（HTTP xxx）」。 */
    val errorEmptyBody: Boolean = false,
    /** 上一次运行崩溃过：弹窗里提示并允许把崩溃栈复制出来（真机没接 adb 时唯一的现场通道）。 */
    val errorCrashNotice: Boolean = false,
    /** 两步验证可选方式：4 = 手机，8 = 邮箱（与上游一致）。 */
    val twoFactorOptions: List<Int> = emptyList(),
    /** 已经点过「发送验证码」。 */
    val twoFactorSent: Boolean = false,
    /** 已选的两步验证方式（4 = 手机，8 = 邮箱）。 */
    val twoFactorFlag: Int? = null,
    val ticket: String = "",
    val isVerifying: Boolean = false,
)

/**
 * ROM 查询页的 ViewModel：表单 + 查询状态机 + 小米账号登录态。
 *
 * 查询链路与上游 FetchRomInfoUseCase 一致：先用当前登录态查一次，若返回的 AuthResult 不是 1
 * （= serviceToken 过期）就用 passToken 静默刷新再重试一次；刷新失败则把会话标记为「已过期」。
 */
class RomQueryViewModel(context: Context) : ViewModel() {

    private val sessionStore = RomSessionStore(context)
    private val credentials = RomCredentialStore(context)
    private val loginClient = RomLoginClient()
    private val historyStore = RomQueryHistoryStore(context)

    /**
     * 崩溃现场：进程被系统杀掉时弹不出任何提示，只能把栈先写下来。
     * 下次打开登录弹窗时用「复制诊断信息」带出来——这是真机没接 adb 时唯一能拿到栈的通道。
     */
    private val crashPrefs = context.applicationContext
        .getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)

    private val _form = MutableStateFlow(defaultForm())
    val form: StateFlow<RomQueryForm> = _form.asStateFlow()

    private val _state = MutableStateFlow<RomQueryState>(RomQueryState.Idle)
    val state: StateFlow<RomQueryState> = _state.asStateFlow()

    private val _devices = MutableStateFlow(RomDevices.embedded)
    val devices: StateFlow<List<RomDevice>> = _devices.asStateFlow()

    /** 设备表来源说明（内置版本 / 远端版本 + RNA 别名库条数），页面底部原样展示。 */
    private val _deviceTableSource = MutableStateFlow(
        "内置 " + RomDevices.VERSION + " · " + RomDevices.embedded.size + " 台",
    )
    val deviceTableSource: StateFlow<String> = _deviceTableSource.asStateFlow()

    /**
     * RNA 的 MobileModels 机型库：代号 → 中文机型名（[RomApi.fetchMobileModels]）。
     *
     * 只用来补「设备代号对应的展示名」——device.json 里只有英文名且缺不少老机型，
     * 设备码（AUTO 展开要用的两位 code）仍然只认 device.json，不混用两套数据。
     */
    private val _deviceAliases = MutableStateFlow<Map<String, String>>(emptyMap())

    private val _loginState = MutableStateFlow<RomLoginState>(RomLoginState.NotLoggedIn)
    val loginState: StateFlow<RomLoginState> = _loginState.asStateFlow()

    private val _loginUi = MutableStateFlow(RomLoginUiState())
    val loginUi: StateFlow<RomLoginUiState> = _loginUi.asStateFlow()

    private val _notice = MutableStateFlow<RomQueryNotice?>(null)
    val notice: StateFlow<RomQueryNotice?> = _notice.asStateFlow()

    /** 查询历史：新的在前，最多 [RomQueryHistoryStore.MAX_ENTRIES] 条，同参数去重保留最新。 */
    private val _history = MutableStateFlow<List<RomQueryHistoryEntry>>(emptyList())
    val history: StateFlow<List<RomQueryHistoryEntry>> = _history.asStateFlow()

    /**
     * 每个结果条目的 OTA 元数据（SDK 版本 / 安全补丁 / 指纹 / 构建时间），按 [RomEntry.id] 索引。
     *
     * 这些字段不在 miotaV3 的响应里，要按 Range 从 ROM 包尾部的 `metadata.pb` 读（见 [RomOtaMeta]），
     * 所以是**查询成功后异步补**的；卡片按 [RomOtaMetaState] 显示「加载中 / 成功 / 失败（原因）」。
     */
    private val _otaMeta = MutableStateFlow<Map<String, RomOtaMetaState>>(emptyMap())
    val otaMeta: StateFlow<Map<String, RomOtaMetaState>> = _otaMeta.asStateFlow()

    /** XMS 安装包集合（第一跳随 ROM 查询一起回来，第二跳异步补）。 */
    private val _xms = MutableStateFlow<RomXmsState>(RomXmsState.Idle)
    val xms: StateFlow<RomXmsState> = _xms.asStateFlow()

    private var queryJob: Job? = null

    /** 详情（元数据 / XMS）的后台任务；下一次查询开始时取消。 */
    private var detailJob: Job? = null

    /** 最近一次查询的完整结果，供 [retryXms] 重试用。 */
    private var lastResult: RomApi.RomApiResult? = null

    init {
        installCrashRecorder()
        _loginState.value = sessionStore.load()
        _history.value = historyStore.load()
        refreshDeviceTable()
    }

    /** 装上未捕获异常记录器（保留系统原有的处理链，记录完照旧交给它）。 */
    private fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashRecorder) return
        Thread.setDefaultUncaughtExceptionHandler(CrashRecorder(crashPrefs, previous))
    }

    /** 取出（并清空）上一次的崩溃栈。 */
    private fun pendingCrash(): String? {
        val text = crashPrefs.getString(KEY_LAST_CRASH, null)?.takeIf { it.isNotBlank() } ?: return null
        crashPrefs.edit().remove(KEY_LAST_CRASH).apply()
        return text
    }

    fun clearNotice() {
        _notice.value = null
    }

    /**
     * 后台刷新设备表：拉到更新的版本就替换内置表，失败静默（内置表照常可用）。
     *
     * 同一趟顺便拉 RNA 的 MobileModels 机型库（中文别名）；它失败不影响设备表。
     */
    fun refreshDeviceTable() {
        viewModelScope.launch {
            val remote = withContext(Dispatchers.IO) { RomApi.fetchDeviceList() }
            if (remote != null && remote.version != RomDevices.VERSION && remote.devices.isNotEmpty()) {
                _devices.value = remote.devices
                _deviceTableSource.value = deviceSourceText(
                    prefix = "远端 " + remote.version,
                    count = remote.devices.size,
                )
            }
            val aliases = withContext(Dispatchers.IO) { RomApi.fetchMobileModels() }
            if (!aliases.isNullOrEmpty()) {
                _deviceAliases.value = aliases
                val current = _deviceTableSource.value
                // 只换掉「N 台」后面的别名段，重复刷新时不会越加越长
                _deviceTableSource.value = current.substringBefore(" · RNA 别名") +
                    " · RNA 别名 " + aliases.size + " 台"
            }
        }
    }

    private fun deviceSourceText(prefix: String, count: Int): String {
        val aliasText = _deviceAliases.value.size
        return if (aliasText > 0) prefix + " · " + count + " 台 · RNA 别名 " + aliasText + " 台" else prefix + " · " + count + " 台"
    }

    // ———— 表单 ————

    fun updateCodeName(value: String) {
        _form.update { current ->
            val normalized = value.trim().lowercase()
            current.copy(
                codeName = value,
                deviceName = deviceNameOf(normalized) ?: aliasNameOf(normalized) ?: current.deviceName,
            )
        }
    }

    /** 从设备列表里选一台：同时填机型名与设备代号。 */
    fun selectDevice(deviceName: String) {
        val device = _devices.value.firstOrNull { it.name == deviceName } ?: return
        _form.update { it.copy(codeName = device.codeName, deviceName = device.name) }
    }

    fun updateRegion(label: String) {
        _form.update { it.copy(regionLabel = label) }
    }

    fun updateCarrier(label: String) {
        _form.update { it.copy(carrierLabel = label) }
    }

    fun updateAndroidVersion(version: String) {
        _form.update { it.copy(androidVersion = version) }
    }

    fun updateSystemVersion(value: String) {
        _form.update { it.copy(systemVersion = value) }
    }

    // ———— 查询 ————

    fun query() {
        if (queryJob?.isActive == true) return
        val snapshot = _form.value
        val cachedLogin = (_loginState.value as? RomLoginState.LoggedIn)?.data
        _state.value = RomQueryState.Loading
        queryJob = viewModelScope.launch {
            // 复用缓存登录态时先把 ssecurity 补齐（老会话 / 两步验证路径可能没存到它）。
            // 不补的话查询照旧会「跳过候选 #6/#7/#8」——那就是用户看到的「解不开」。
            val loginSnapshot = restoreSsecurity(cachedLogin)
            var result = withContext(Dispatchers.IO) { RomApi.query(snapshot, _devices.value, loginSnapshot) }

            // serviceToken 过期（AuthResult != 1）：先静默刷新，再重试一次（上游 maybeRefreshAndRetry）
            val needsRefresh = loginSnapshot != null &&
                (result.state is RomQueryState.Success || result.state is RomQueryState.Empty) &&
                result.authResult != 1
            if (needsRefresh) {
                // needsRefresh 已经蕴含 loginSnapshot != null（K2 智能转换），不再写 !!
                val refreshed = withContext(Dispatchers.IO) { loginClient.refresh(loginSnapshot) }
                if (refreshed != null) {
                    sessionStore.save(refreshed)
                    _loginState.value = RomLoginState.LoggedIn(refreshed)
                    result = withContext(Dispatchers.IO) { RomApi.query(snapshot, _devices.value, refreshed) }
                } else {
                    val expired = loginSnapshot.copy(authResult = "3")
                    sessionStore.save(expired)
                    _loginState.value = RomLoginState.Expired(expired)
                    _state.value = result.state
                    _notice.value = RomQueryNotice.SessionExpired
                    return@launch
                }
            }
            _state.value = result.state
            lastResult = result
            // 每次成功查询记一条历史（与上游 updateSearchHistory 同一时机：
            // 只有真正查到结果才记，空结果 / 失败都不记）
            val success = result.state as? RomQueryState.Success
            if (success != null) {
                _history.value = historyStore.record(snapshot, success.entries.size)
                loadDetails(snapshot, result)
            } else {
                // 失败的查询不能把上一轮的元数据 / XMS 留在屏幕上（那些属于上一条结果）
                detailJob?.cancel()
                _otaMeta.value = emptyMap()
                _xms.value = RomXmsState.Idle
            }
        }
    }

    // ———— 详情补数（OTA 元数据 / XMS）————

    /**
     * 查询成功后的两个「补数」任务，互不依赖、并行跑：
     *
     *  1. **OTA 元数据**（SDK 版本 / 安全补丁 / 指纹 / 构建时间）：对每个**有下载链接**的条目
     *     按 HTTP Range 读包尾的 `META-INF/com/android/metadata.pb`——实测一条 7 GB 的整包
     *     只需 4 次 Range、约 6.4 KB，所以可以直接摆在查询之后自动做（见 [RomOtaMeta]）。
     *  2. **XMS**：第一跳（`xmsUpdateInfo`）已经随 ROM 查询回来，这里再发一次 `getXmsVer`
     *     取逐个安装包（见 [RomXms]）。
     *
     * 两者都按状态回填（Loading → Ready / Unavailable），失败时卡片上写原因，不留空白。
     */
    private fun loadDetails(form: RomQueryForm, result: RomApi.RomApiResult) {
        detailJob?.cancel()
        val success = result.state as? RomQueryState.Success ?: return
        val login = (_loginState.value as? RomLoginState.LoggedIn)?.data
        val withDownloads = success.entries.filter { it.downloads.isNotEmpty() }
        val xmsRaw = result.xms

        _otaMeta.value = withDownloads.associate { it.id to RomOtaMetaState.Loading }
        _xms.value = if (xmsRaw == null) RomXmsState.NotAvailable else RomXmsState.Loading

        detailJob = viewModelScope.launch {
            if (xmsRaw != null) {
                // 与元数据并行：两个往返互不依赖，串行只会让用户白等
                launch {
                    _xms.value = withContext(Dispatchers.IO) {
                        RomXms.fetch(
                            codeNameExt = result.codeNameExt,
                            regionCode = result.regionCode,
                            androidVersion = RomRnaExtras.normalizeAndroid(form.androidVersion),
                            romVersion = result.systemVersionExt,
                            raw = xmsRaw,
                            login = login,
                        )
                    }
                }
            }
            // 顺序做：每次 Range 只有几 KB，四条链接逐条试，避免同时开太多连接
            for (entry in withDownloads) {
                val state = withContext(Dispatchers.IO) { RomOtaMetaFetcher.fetch(otaCandidates(entry)) }
                _otaMeta.update { it + (entry.id to state) }
            }
        }
    }

    /**
     * 元数据 Range 读的候选顺序：**CDN 两条排前面，官方两条排后面**。
     *
     * 2026-11 实测：`ultimateota` 直接 403、`superota` 读超时，只有 `cdnorg` / `bkt-sgp`
     * 能正常返回 206。四条全部保留（线路可能再变），但先试能通的，避免每次查询都白等一个超时。
     */
    private fun otaCandidates(entry: RomEntry): List<String> =
        entry.downloads.sortedBy { download ->
            val host = download.url.substringAfter("://").substringBefore('/')
            if (host.contains("cdnorg") || host.contains("bkt-sgp")) 0 else 1
        }.map { it.url }

    /**
     * XMS 区块的「重试」：只重发 `getXmsVer`，不重查 ROM。
     *
     * 失败原因最常见的是网络抖动 / 服务端 5xx，让用户点一下就能重来，
     * 不用把整个查询（含登录态刷新）再走一遍。
     */
    fun retryXms() {
        val result = lastResult ?: return
        val raw = result.xms ?: return
        val login = (_loginState.value as? RomLoginState.LoggedIn)?.data
        val android = RomRnaExtras.normalizeAndroid(_form.value.androidVersion)
        _xms.value = RomXmsState.Loading
        viewModelScope.launch {
            _xms.value = withContext(Dispatchers.IO) {
                RomXms.fetch(
                    codeNameExt = result.codeNameExt,
                    regionCode = result.regionCode,
                    androidVersion = android,
                    romVersion = result.systemVersionExt,
                    raw = raw,
                    login = login,
                )
            }
        }
    }

    /**
     * 复用缓存登录态时把 `ssecurity` 补齐（登录态查询的 AES 密钥，缺了就解不开回包）。
     *
     * 两个来源会缺：
     *  1. 两步验证路径存下来的老会话（当时 `finishServiceLogin` 直接抄了空的 verdict 值）；
     *  2. 更早版本存进 SharedPreferences 的会话（字段还没打通）。
     *
     * 补齐办法就是 `passToken` 静默刷新（[RomLoginClient.refresh] 的响应带 ssecurity），
     * 成功就落盘并更新登录态；补不回来时记一条 Error 并**退回匿名查询**——缺 ssecurity 的
     * 登录态请求注定解不开（服务端按 ssecurity 解 q），真机现场就是「HTTP 200 · 256 B ·
     * 已尝试 9 个候选」；匿名分支反而正常（entries=2），所以不再声称登录态可用。
     */
    private suspend fun restoreSsecurity(cached: RomLoginData?): RomLoginData? {
        if (cached == null) return null
        RomSsecurity.log("缓存登录态", cached.ssecurity)
        if (RomSsecurity.lengthOf(cached.ssecurity) > 0) return cached
        val restored = withContext(Dispatchers.IO) { loginClient.refresh(cached) }
        if (restored != null && RomSsecurity.lengthOf(restored.ssecurity) > 0) {
            sessionStore.save(restored)
            _loginState.value = RomLoginState.LoggedIn(restored)
            RomSsecurity.log("缓存登录态（已补回）", restored.ssecurity)
            return restored
        }
        AppLog.error(
            "romquery",
            "登录态 ssecurity 补不回来：本次退回匿名查询（s=1、公开密钥），不再声称登录态可用；" +
                "解码也不会再试候选 #6/#7/#8 —— 请重新登录一次以拿回 ssecurity",
        )
        return cached
    }

    /** 清空结果回到 Idle（表单保留）。 */
    fun reset() {
        queryJob?.cancel()
        detailJob?.cancel()
        lastResult = null
        _otaMeta.value = emptyMap()
        _xms.value = RomXmsState.Idle
        _state.value = RomQueryState.Idle
    }

    // ———— 填入当前设备信息 / 查询历史 ————

    /**
     * 「填入当前设备信息」。
     *
     * 判定逻辑全部在 [RomDeviceInfo]（移植自上游 getDeviceInfo / decodeVersionInfo /
     * applyCurrentDevice）；这里只负责写回表单，并发一条 Snackbar 提示：
     * 设备代号命中设备表 →「已填入 <型号>」，否则 →「未在设备表中找到，使用系统代号」。
     */
    fun fillCurrentDevice() {
        val current = _form.value
        val fill = RomDeviceInfo.fill(devices = _devices.value, current = current)
        _form.value = current.copy(
            codeName = fill.codeName,
            deviceName = fill.deviceName,
            androidVersion = fill.androidVersion,
            regionLabel = fill.regionLabel,
            carrierLabel = fill.carrierLabel,
            systemVersion = fill.systemVersion,
        )
        _notice.value = RomQueryNotice.FilledCurrentDevice(
            model = fill.deviceName.ifBlank { fill.codeName },
            knownDevice = fill.knownDevice,
        )
    }

    /** 点历史里的某一条：回填表单后立即重新查询（上游 loadSearchHistory 多了这一步）。 */
    fun selectHistory(entry: RomQueryHistoryEntry) {
        _form.value = RomQueryForm(
            codeName = entry.codeName,
            deviceName = entry.deviceName,
            regionLabel = entry.regionLabel,
            carrierLabel = entry.carrierLabel,
            androidVersion = entry.androidVersion,
            systemVersion = entry.systemVersion,
        )
        // 上一次查询还在跑的话先取消，否则 query() 会直接 return，点了历史没反应
        queryJob?.cancel()
        query()
    }

    /** 清空查询历史（SharedPreferences 里整段删掉）。 */
    fun clearHistory() {
        historyStore.clear()
        _history.value = emptyList()
        _notice.value = RomQueryNotice.HistoryCleared
    }

    // ———— 登录 ————

    fun openLoginDialog() {
        loginClient.reset()
        val saved = credentials.load()
        val crash = pendingCrash()
        _loginUi.value = RomLoginUiState(
            showDialog = true,
            account = saved.account,
            password = saved.password,
            savePassword = credentials.isSaveEnabled(),
            // 上次运行崩过就把栈带进弹窗：用户点「复制诊断信息」即可发出（无需 adb / logcat）
            errorCrashNotice = crash != null,
            errorDiag = crash.orEmpty(),
        )
    }

    fun dismissLoginDialog() {
        // 关掉就回到第一步：下次打开不能还停在上一次的验证码阶段。
        _loginUi.update {
            it.copy(
                showDialog = false,
                stage = RomLoginStage.Credentials,
                twoFactorOptions = emptyList(),
                twoFactorSent = false,
                twoFactorFlag = null,
                ticket = "",
            )
        }
    }

    /**
     * 从两步验证阶段退回账号密码阶段。
     *
     * 验证码收不到 / 想换账号时的出口：只切阶段，**不动**已经输入的账号与密码
     * （所以不能走 [dismissLoginDialog] —— 那会把整个弹窗关掉）。
     */
    fun backToCredentials() {
        _loginUi.update {
            it.copy(
                stage = RomLoginStage.Credentials,
                twoFactorOptions = emptyList(),
                twoFactorSent = false,
                twoFactorFlag = null,
                ticket = "",
                error = null,
                errorDetail = "",
                errorServerSaid = "",
            )
        }
    }

    fun updateLoginAccount(value: String) {
        _loginUi.update { it.copy(account = value, error = null, errorDetail = "") }
    }

    fun updateLoginPassword(value: String) {
        _loginUi.update { it.copy(password = value, error = null, errorDetail = "") }
    }

    fun updateLoginGlobal(value: Boolean) {
        _loginUi.update { it.copy(global = value) }
    }

    fun updateLoginSavePassword(value: Boolean) {
        _loginUi.update { it.copy(savePassword = value) }
    }

    fun updateTicket(value: String) {
        _loginUi.update { it.copy(ticket = value) }
    }

    fun submitLogin() {
        val current = _loginUi.value
        if (current.isLoggingIn || current.isVerifying) return
        _loginUi.update { it.copy(isLoggingIn = true, error = null) }
        _notice.value = RomQueryNotice.LoggingIn
        viewModelScope.launch {
            try {
                // outcome = 分类结果 + 现场（HTTP 状态 / Content-Type / 响应前 1KB）。
                // 两者必须一起回到 UI：只传分类结果就是「失败了但没有任何原因」的老问题。
                val outcome = withContext(Dispatchers.IO) {
                    loginClient.login(current.account.trim(), current.password, current.global)
                }
                _loginUi.update { it.copy(isLoggingIn = false) }
                handleLoginResult(outcome, current)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // 兜底：任何从这里逃出来的异常都变成可复制的失败信息，绝不让它把界面带走
                failWithThrowable(t)
            }
        }
    }

    /** 选择两步验证方式（4 = 手机，8 = 邮箱）并发送验证码。 */
    fun selectTwoFactor(flag: Int) {
        viewModelScope.launch {
            val sent = withContext(Dispatchers.IO) { loginClient.sendTicket(flag) }
            if (sent) {
                _loginUi.update {
                    it.copy(twoFactorOptions = emptyList(), twoFactorSent = true, twoFactorFlag = flag)
                }
            } else {
                _notice.value = RomQueryNotice.SendCodeFailed
            }
        }
    }

    fun submitTicket() {
        val current = _loginUi.value
        if (current.isVerifying || current.isLoggingIn) return
        _loginUi.update { it.copy(isVerifying = true, error = null) }
        viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    loginClient.submitTicket(
                        account = current.account.trim(),
                        password = current.password,
                        global = current.global,
                        flag = current.twoFactorFlag ?: 4,
                        ticket = current.ticket.trim(),
                    )
                }
                _loginUi.update { it.copy(isVerifying = false, ticket = "") }
                handleLoginResult(outcome, current)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                failWithThrowable(t)
            }
        }
    }

    fun logout() {
        sessionStore.clear()
        _loginState.value = RomLoginState.NotLoggedIn
        _loginUi.value = RomLoginUiState()
        _notice.value = RomQueryNotice.LogoutSuccess
    }

    /**
     * 登录结果 → UI 状态。
     *
     * 关键点：**只有服务端明确说密码错时才显示「密码不正确」**，也只有这时才清掉「保存的密码」。
     * 需要图形验证码 / 账号被锁 / 其它服务端拒绝都各自显示自己的文案，并把服务端
     * `code`/`desc`/`tips` 原话放进 [RomLoginUiState.errorDetail]（弹窗里显示）和一条
     * Snackbar（[RomQueryNotice.LoginFailed]）——不再一律谎报成密码错。
     */
    private fun handleLoginResult(outcome: RomLoginOutcome, submitted: RomLoginUiState) {
        val result = outcome.result
        val diag = outcome.diag
        when (result) {
            is RomLoginResult.Success -> {
                sessionStore.save(result.data)
                _loginState.value = RomLoginState.LoggedIn(result.data)
                if (submitted.savePassword) {
                    credentials.save(submitted.account.trim(), submitted.password)
                } else {
                    credentials.delete()
                }
                _loginUi.value = RomLoginUiState()
                _notice.value = RomQueryNotice.LoginSuccess
            }

            is RomLoginResult.TwoFactorRequired -> {
                // 切到第二步：原来的账号密码表单随之从组合里消失（同一个弹窗，换内容）。
                _loginUi.update {
                    it.copy(
                        stage = RomLoginStage.TwoFactor,
                        twoFactorOptions = result.options,
                        twoFactorSent = false,
                        error = null,
                    )
                }
            }

            RomLoginResult.EmptyCredentials -> failLogin(RomLoginError.EmptyCredentials, diag = diag)

            RomLoginResult.NetworkError -> failLogin(RomLoginError.Network, diag = diag)

            is RomLoginResult.WrongPassword -> {
                credentials.deleteOnlyPassword()
                failLogin(RomLoginError.WrongPassword, result.serverMessage, diag = diag)
            }

            is RomLoginResult.CaptchaRequired ->
                failLogin(RomLoginError.CaptchaRequired, result.serverMessage, result.captchaUrl, diag)

            is RomLoginResult.AccountLocked ->
                failLogin(RomLoginError.AccountLocked, result.serverMessage, diag = diag)

            is RomLoginResult.AccountNotFound ->
                failLogin(RomLoginError.AccountNotFound, result.serverMessage, diag = diag)

            is RomLoginResult.RateLimited ->
                failLogin(RomLoginError.RateLimited, result.serverMessage, diag = diag)

            is RomLoginResult.ServerBusy ->
                failLogin(RomLoginError.ServerBusy, result.serverMessage, diag = diag)

            is RomLoginResult.ServerRejected ->
                failLogin(RomLoginError.ServerRejected, result.serverMessage, diag = diag)

            RomLoginResult.SecurityError -> failLogin(RomLoginError.Security, diag = diag)

            RomLoginResult.TwoFactorUnsupported -> failLogin(RomLoginError.TwoFactorUnsupported, diag = diag)

            RomLoginResult.VerificationCodeError -> failLogin(RomLoginError.VerificationCode, diag = diag)
        }
    }

    /**
     * 记一次登录失败。
     *
     * @param serverMessage 服务端原话（desc / tips / code）；非空时同时弹一条 Snackbar，
     *   这样即使弹窗被关掉、提示也不会丢
     * @param diag 现场（HTTP 状态 / Content-Type / 响应前 1KB）：弹窗里的「Server said:」一行、
     *   「复制诊断信息」按钮与 logcat 的 `LoginDiag` 用的是同一份内容。
     *   Snackbar 在 [serverMessage] 为空时退回 [RomLoginDiag.serverSaid]——一句话都不能是空的。
     */
    private fun failLogin(
        error: RomLoginError,
        serverMessage: String = "",
        captchaUrl: String = "",
        diag: RomLoginDiag = RomLoginDiag(),
    ) {
        _loginUi.update {
            // 验证码阶段失败的两种处理：
            //  - 验证码本身不对（VerificationCode）→ 留在第二步，把错误显示在验证码框下面重填；
            //  - 其它失败（账号 / 密码 / 网络 …）→ 退回第一步，因为要改的是账号密码。
            // 两种情况都只会有一个弹窗可见。
            val backToCredentials = it.stage == RomLoginStage.TwoFactor && error != RomLoginError.VerificationCode
            it.copy(
                stage = if (backToCredentials) RomLoginStage.Credentials else it.stage,
                twoFactorOptions = if (backToCredentials) emptyList() else it.twoFactorOptions,
                twoFactorSent = if (backToCredentials) false else it.twoFactorSent,
                twoFactorFlag = if (backToCredentials) null else it.twoFactorFlag,
                ticket = if (backToCredentials) "" else it.ticket,
                error = error,
                errorDetail = serverMessage,
                errorCaptchaUrl = captchaUrl,
                errorServerSaid = diag.serverSaid,
                errorDiag = diag.report,
                errorStatus = diag.status,
                errorEmptyBody = diag.emptyBody,
            )
        }
        val said = serverMessage.ifBlank { diag.serverSaid }
        if (said.isNotEmpty()) _notice.value = RomQueryNotice.LoginFailed(said)
    }

    /**
     * 把「从登录链路里逃出来的异常」变成一次可见、可复制的失败。
     *
     * 进程直接关闭是最糟的反馈：用户拿不到任何信息，我们也拿不到栈。这里兜住任何 Throwable，
     * 把类型 / 消息 / 栈塞进弹窗的「Server said」+ 诊断报告（同时写 prefs 与 LoginDiag 日志），
     * 至少能让用户点一下「复制诊断信息」把现场发出来。
     */
    private fun failWithThrowable(t: Throwable) {
        val stack = Log.getStackTraceString(t)
        Log.e(LOG_TAG, stack)
        runCatching {
            crashPrefs.edit().putString(KEY_LAST_CRASH, "=== LoginDiag / caught ===\n" + stack.take(8000)).apply()
        }
        _loginUi.update {
            it.copy(
                isLoggingIn = false,
                isVerifying = false,
                error = RomLoginError.Network,
                errorDetail = "内部错误：" + t.javaClass.name + ": " + (t.message ?: ""),
                errorServerSaid = "内部错误 · " + t.javaClass.simpleName,
                errorDiag = "=== LoginDiag ===\ninternal error: " + t.javaClass.name + "\n" + stack.take(8000),
                errorCrashNotice = false,
                errorStatus = 0,
                errorEmptyBody = false,
            )
        }
    }

    private fun deviceNameOf(codeName: String): String? =
        _devices.value.firstOrNull { it.codeName.equals(codeName, ignoreCase = true) }?.name

    /** RNA MobileModels 机型库里的中文名（device.json 没有这台设备时兜底）。 */
    private fun aliasNameOf(codeName: String): String? =
        _deviceAliases.value[codeName.lowercase()]

    /** 默认值取自本机：设备代号用 Build.DEVICE，系统版本用 Build.VERSION.INCREMENTAL。 */
    private fun defaultForm(): RomQueryForm {
        val codeName = Build.DEVICE.orEmpty().lowercase()
        val known = RomDevices.embedded.firstOrNull { it.codeName.equals(codeName, ignoreCase = true) }
        val release = Build.VERSION.RELEASE.orEmpty()
        val normalized = if (release.contains('.')) release else release + ".0"
        val android = if (RomCatalog.androidVersions.contains(normalized)) {
            normalized
        } else {
            RomCatalog.DEFAULT_ANDROID
        }
        // INCREMENTAL 就是设置里「系统版本」那一行，通常形如 V14.0.5.0.TMCCNXM
        val incremental = Build.VERSION.INCREMENTAL.orEmpty()
        val systemVersion = if (incremental.length >= 6) incremental else ""
        return RomQueryForm(
            codeName = codeName,
            deviceName = known?.name ?: Build.MODEL.orEmpty(),
            androidVersion = android,
            systemVersion = systemVersion,
        )
    }
}

/** 崩溃现场只在本机留一份，读出来后立刻清空（不长期保存、不上传）。 */
private const val CRASH_PREFS = "rom_query_crash"
private const val KEY_LAST_CRASH = "lastCrash"
private const val LOG_TAG = "LoginDiag"

/**
 * 未捕获异常记录器。
 *
 * 进程被系统杀掉时弹不出任何提示，用户只看到「应用自己关闭」；开发者什么也拿不到。
 * 这里先把类型 / 消息 / 栈写进 SharedPreferences（同时打一条 `LoginDiag` 日志），
 * 再交给系统原有的处理链（保持原有崩溃行为）。下次打开登录弹窗时，
 * [RomQueryViewModel.openLoginDialog] 会把它带进弹窗，用户点「复制诊断信息」即可发出。
 *
 * 注意：native 崩溃（SIGSEGV 一类）不会走到这里，那种只能看 logcat / dropbox。
 */
private class CrashRecorder(
    private val prefs: android.content.SharedPreferences,
    private val next: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, error: Throwable) {
        runCatching {
            val stack = Log.getStackTraceString(error)
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date())
            val text = buildString {
                appendLine("=== LoginDiag / crash ===")
                appendLine("time=" + stamp)
                appendLine("thread=" + thread.name)
                append(stack.take(8000))
            }
            prefs.edit().putString(KEY_LAST_CRASH, text).apply()
            Log.e(LOG_TAG, text)
        }
        next?.uncaughtException(thread, error)
    }
}
