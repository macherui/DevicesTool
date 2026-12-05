# 安全策略

## 适用范围

本仓库是 Android 刷写与 ROM 查询工具（Devices Tool）。需要特别说明的是：

- **刷写相关功能需要 root 权限**；刷写本机分区还需要 **Bootloader 已解锁**；
- 应用会向分区写入数据，**错误的操作可能导致设备无法开机或数据丢失**；
- 应用会在本机保存小米账号凭据（可选），并使用 AndroidKeyStore 加密。

## 上报安全问题

如果你发现以下类型的问题，请**不要**直接开公开 issue，改为私下联系：

- 凭据泄露、令牌被写入日志或明文持久化；
- 任意代码执行、路径穿越（例如刷写包解压逃逸）、命令注入（例如接入用户输入拼 shell）；
- 可被第三方应用利用的越权写入、FileProvider 越权访问；
- 会让设备在正常情况下变砖的逻辑缺陷。

联系方式：通过仓库所属账号的公开邮箱（见个人主页）联系，或开一个**仅标题不含细节**的 issue 说明「需要私下联系渠道」。

我们会在确认后：

1. 评估影响范围与受影响版本；
2. 在修复版本发布后于 Release 说明中致谢（如你希望匿名请注明）。

## 非安全问题（请走公开 issue）

- 刷机失败、分区写错、机型不支持等**使用问题**；
- 界面/交互建议；
- ROM 查询结果与官方不一致（请附查询参数与日志页内容，日志默认已脱敏）。

## 已知的设计取舍（不是漏洞）

| 设计 | 说明 |
|---|---|
| 需要 root | 刷写分区必须提权，应用不会自行尝试绕过系统限制 |
| 账号密码保存在本机 | 仅在你勾选「保存密码」时，使用 AndroidKeyStore 加密存储；不联网上传 |
| 日志功能 | 默认脱敏（密码、令牌、长串会被替换为占位符），仍建议分享前自行检查 |
| AnyKernel3 脚本执行 | 会以 root 执行第三方包内脚本，**请只刷可信来源的内核包** |

## 可选高级功能：临时 Root（CVE-2026-99491）

功能页「工具」组里的**「临时 Root」**是一个**可选的高级功能**，默认不执行任何东西，每次都要手动点「开始」并二次确认。

- **原理**：加载 CVE-2026-99491（wacom HID `uhid` 悬垂 sibling `touch_input` UAF）的公开利用链二进制，
  由它在设备上自行完成提权；成功后是**临时 root**（重启失效），本应用不会、也无法把它持久化。
- **适用**：仅限**你自己拥有**的设备。链路的 profile 表按 `uname -r` **精确匹配**（见 `temproot/TempRootProfile.kt`），
  不在表内的内核一律显示「不支持」并禁用按钮，本应用不会尝试 `--force` 之类的绕过。
- **执行力**：入口在 **shell 域（uid 2000）**，普通应用进程（untrusted_app）没有 `/dev/uhid`、
  tracefs 的授权，所以应用内执行通常以「需要 shell 域」结束；页面会把失败原因讲清楚。
  真要执行，请把同一条命令放到 `adb shell` 或已 root 的终端里跑。
- **链路包是外部来源（重点）**：**三族都要通过**「导入链路包」（`.dtpack`）使用 —— v2.13 起
  pyb110 的 `exp`（GPL-2.0-only）也不再随 APK 内置，APK 里没有任何链路二进制。**链路包来自应用外部、不是本应用分发的内容，也不带任何签名**：
  导入前请自行确认来源（上游研究仓库 `CVE-2026-99491-main` / `prague-CVE-2026-99491` / `XRING-CVE-2026-99491`，
  或用仓库自带脚本 `scripts/build_temproot_pack.sh` 自行生成并核对 sha256）。导入只是一个
  「存储 + 校验」动作：不执行包内任何东西，但**包里放的就是能在你设备上拿到 root 的内核模块与
  shell 代码**，所以来源不明的包绝对不要导入。
- **导入时的安全边界**：`pack.json` 与 `exploit` 必需；`exploit` 必须是 ELF64·AArch64；
  条目名白名单是 `pack.json` / `exploit` / `ksu.ko` / `ksud` / `profile.json` / `SHA256SUMS`
  （`profile.json` 只给 RealCred 链路用，该族声明要它，包内缺了运行前复核直接拒绝）；
  压缩包 ≤ 64 MB、解压后 ≤ 64 MB、单条 ≤ 48 MB、条目数 ≤ 16；条目名必须是扁平文件名，
  拒绝 `..`、绝对路径、子目录与**符号链接**；存在 `SHA256SUMS` 时逐条校验；
  解包目录 `chmod 700`、可执行文件 `chmod 755`；运行前还会复核 exploit 的 sha256 与清单一致
  （被替换过就拒绝运行）。
- **不采集、不上传**：只读 `uname -r` / `ro.build.id` / `ro.product.device` / `ro.board.platform` / 页大小 / ABI，
  以及执行过程的 stdout / stderr（进应用内日志，tag `temproot`，可复制）。没有任何网络请求。
- **与刷写解耦**：临时 Root 失败**不会**影响、也不会被任何刷写流程读取（不参与 `flashBlockReason`）。
- **分发与合规风险（v2.13 已解除）**：CVE-2026-99491 研究仓库的 `tools/realcred/exp` 是 **GPL-2.0-only**
  的第三方预编译二进制（原样未修改），与本项目的 GPL-3.0 不兼容，因此 **v2.13 起不再随 APK 内置**
  （资产已删除，改为导入链路包）。**APK 里不再包含任何 GPL-2.0-only 二进制**；如果你自己把它打进
  `.dtpack` 并分发，那是你在分发，GPL-2.0 的义务（提供对应源码等）由你承担，与本应用无关。
- **无担保**：提权本身可能造成内核 panic、设备重启或系统不稳定；作者不承担任何后果。

- **执行通道：Shizuku（v2.6 内追加）**：三条链路的入口都在 shell 域（uid 2000），应用进程（untrusted_app）
  没有 `/dev/uhid` 与 tracefs 授权，所以由用户**自己通过 ADB 启动**的特权服务 Shizuku 代跑「用户自己导入 /
  内置的链路二进制」。本应用不借它做任何其它事情（不读联系人、不装应用、不改系统设置）。
  - **清单里的 provider 是导出的，但被权限锁住**：`rikka.shizuku.ShizukuProvider`
    （`authorities=${applicationId}.shizuku`、`exported=true`）—— 导出是必须的（调用方是另一个应用
    Shizuku manager），但用 `android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"` 保护：
    这是 signature|privileged 权限，只有 shell / root 身份的 Shizuku 拿得到，普通第三方应用即使知道
    authority 也调不进来。
  - **远端暂存的边界**：为绕过「shell 读不到应用私有目录」，运行前把链路二进制**复制一份**到
    `/data/local/tmp/devicestool-temproot/<entryId>/`（该目录本来就可被 shell 读写），`chmod 755` 执行，
    **结束后无论成败都 `rm -rf` 掉**；写入后还会 `wc -c` 回读核对字节数，防止「推上去一个空文件、
    exec 静默失败」。这是「把 exploit 临时暴露在可被 shell 读取的位置」这一取舍的唯一目的。
  - **失败不静默降级**：没安装 / 没运行 / 没授权时「开始」按钮禁用；点「开始」的瞬间还会再判一次，
    不通过就报 `ShizukuUnavailable` 并停手 —— **不会**偷偷改成「应用内执行」把失败原因糊成
    「permission denied」。授权弹窗由 Shizuku 自己弹出，本应用无法绕过；不授权就完全不执行。

### 执行通道：root（v2.7.x 内追加）

- **权限边界没有变大**：root 通道只是把「以 root 身份执行用户自己导入 / 内置的链路二进制」这件事换了个执行身份
  （`su -c`，uid 0）。本应用的刷写功能本来就要求 root，这条通道没有引入新的提权组件，也没有绕过任何系统限制；
- **不需要第三方 APK**：有 root 的设备走这条通道，**既不安装也不调用 Shizuku**（v2.8 起本应用
  也不再携带任何 Shizuku 安装包，见下节）；
- **不往公共目录落盘**：与 Shizuku 通道不同，root 通道不需要把二进制复制到 `/data/local/tmp` —— root 可以直接执行
  应用私有目录 `filesDir/temproot/run/<entryId>/` 里的文件。运行目录在**结束后无论成败都被删除**（`rm -rf` 兜底），
  日志里会写明删了几个文件 / 多少字节；
- **失败不静默降级**：选了 root 通道但执行前 `su -c id` 不再是 uid=0（授权被撤销 / su 被移除）时，直接报
  `RootUnavailable` 并停手，**不会**偷偷换成 Shizuku 或应用内执行；
- **授权弹窗归 su 管理器**（Magisk / KernelSU / 系统 su）：本应用只调用 `su -c`，不内置、不绕过、不模拟任何提权组件。

### 不再内置第三方 APK：Shizuku（v2.8 删除，替代 v2.7 的「内置安装器」）

v2.7 曾把官方 Shizuku manager v13.6.0 的整包 APK（2,571,773 字节，sha256
`6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f`）打进
`assets/shizuku/`，并在「执行通道」卡里提供「安装 / 更新」按钮。**v2.8 把这条链路整体删除**：

- 删除的资产：`app/src/main/assets/shizuku/shizuku-v13.6.0.apk`（2.5 MB，APK 内**不再有任何**第三方安装包）；
- 删除的代码：`temproot/ShizukuInstaller.kt`（导出 / 校验 / 安装 intent）、`res/xml/file_paths.xml`
  里的 `cache/shizuku/` 条目（FileProvider 可见范围随之收窄到只剩 `cache/updates/`）、UI 里的
  「内置 Shizuku 13.6.0 · 安装 / 更新」区块、相关字符串与单测；
- **权限面同时收窄**：不再需要 `REQUEST_INSTALL_PACKAGES` 之外的安装动作，也不再向系统安装器
  交付任何资产；`ShizukuInstaller` 里「安装未知应用」开关页的跳转一并消失；
- **Shizuku 通道本身保留**：设备上已经装了 Shizuku 并授权时，通道卡照旧检测 `pingBinder` /
  `checkSelfPermission` 并经 binder 以 shell 身份执行；本应用只是不再替用户装 Shizuku。
  没装时页面给一句提示 + 官方来源（<https://github.com/RikkaApps/Shizuku>），由用户自行安装。

## 执行通道：无线调试（v2.8，免装 Shizuku）

「临时 Root」页的「执行通道」卡新增第三个选项：**无线调试（免装 Shizuku）**。它用 Android 11+ 开发者选项里的
「无线调试」配对后，以 **uid 2000（shell 域）** 执行链路 —— 与 Shizuku 通道的身份完全相同，但**不需要装任何第三方应用**。

- **配对码不落盘、不进日志**：6 位配对码只作为 `WirelessAdbPairingClient` 的构造参数存在，配对结束即随对象丢弃；
  所有无线调试相关的日志都会过 `WirelessAdbRedaction`（先抹 secret，再抹"长得像配对码"的 6 位数字）；
- **连接信息只在内存**：host / port 只活在 `WirelessAdbSession` 的 `StateFlow` 里，不写 SharedPreferences、不写文件；
- **仅本机回环**：真正拨号的地址永远是 `127.0.0.1`（用户输入的 `192.168.x.x` 只用于回显）——
  应用与 adbd 在同一台设备上，因此**一个字节都不出设备**，既不走局域网，也不依赖 Wi-Fi；
- **adb 私钥是唯一持久化的东西**：设备在配对时把我们的**公钥**写进它的 adb_keys，私钥一换就得重新配对，
  所以它必须持久化；保存方式是 AndroidKeyStore 里的 AES-256-GCM 加密后再落盘（与 Shizuku 同款），
  **keystore 不可用时直接失败**（报 `KeystoreFailed`），不降级成明文；
- **TLS exporter 的来源（v2.8 重做）**：配对口令要拼上 TLS 导出密钥（RFC 5705），Java 标准库没有
  这个 API。v2.7 直接链接平台隐藏 API `com.android.org.conscrypt.Conscrypt#exportKeyingMaterial`，
  在 Android 16/17 上**该包已搬进 conscrypt APEX 且这个方法被删除**（真机日志：
  `No static method exportKeyingMaterial(Ljavax/net/ssl/SSLSocket;Ljava/lang/String;[BI)[B in class
  Lcom/android/org/conscrypt/Conscrypt; ... (declaration appears in
  /apex/com.android.conscrypt/javalib/conscrypt.jar)`，而 TLS 1.3 握手本身成功）。
  v2.8 改为**自带一份独立 conscrypt**（`org.conscrypt:conscrypt-android:2.5.2`，Apache-2.0）：
  用 `Conscrypt.newProvider()` 建 `SSLContext`（保证 socket 是 conscrypt 实现），再调
  `org.conscrypt.Conscrypt#exportKeyingMaterial(SSLSocket, String, byte[], int)`（签名已用 `javap`
  核对：`(Ljavax/net/ssl/SSLSocket;Ljava/lang/String;[BI)[B`）；
- **多路径探测、失败要具体**：`adbwireless/TlsExporter.kt` 依次尝试「独立 conscrypt → 平台隐藏 API 直调
  （`conscrypt-stub.jar`，1,294 B，`compileOnly`，**不进 APK**）→ 平台反射（SSLSocket 签名）→
  平台 SSLEngine 签名（仅探测，本端是流式会话不适用）→ 宽松签名扫描」，**第一条成功即止**；
  每条失败都进日志，**全部失败**时报 `TlsExporterUnavailable` 并列出尝试过的类 / 方法 / 原因，
  不会静默降级、也不会退化成不加密的配对；
- **不引 BoringSSL 兜底**：`libadb.so` 只导出 `JNI_OnLoad`，没有 `SSL_export_keying_material` 动态符号，
  从 Java 侧调它需要自建 NDK 模块（本项目不带 NDK），所以这条明确不做；
- **体积换可靠性的取舍**：`conscrypt-android` 带 native 库（4 ABI 合计 8.1 MB），因此用
  `abiFilters = arm64-v8a, armeabi-v7a` 只保留两个 ARM ABI（`libadb.so` 同样只留这两个）——
  代价是 x86 / x86_64 模拟器上无线调试不可用；删掉内置 Shizuku APK 回收 2.5 MB，净增约 0.9 MB；
- **内置 native 库的来源（合规重点）**：`libadb.so` 是 SPAKE2 的 native 实现，**从本仓库已内置的官方
  Shizuku APK 里原样提取，未做任何修改**：

  | ABI | 字节数 | sha256（APK 内条目 与 jniLibs 里的文件逐字节一致） |
  |---|---|---|
  | arm64-v8a | 90,792 | `a4257bc05ace812afa60a81e656724a07691edd08868dc90caab3bc6d0a49207` |
  | armeabi-v7a | 62,624 | `9a73639175407e93a740c95b210f1485223a9bee1374b1bb7947984b436d6bba` |
  | x86 | 109,948 | `1f2ea175eba5eb14a6a4e8e51c430809822dfdea4ac4b64922f3d346481daf9d` |
  | x86_64 | 138,088 | `88fec6bfdd167a3115007dbc14b73587f1c1c70b95d0fe76ef8c49b8615a16c5` |

  来源包：Shizuku manager v13.6.0 官方 APK（2,571,773 B，sha256
  `6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f`，
  上游 <https://github.com/RikkaApps/Shizuku>，Apache-2.0；native 代码本身衍生自 AOSP `system/core/adb`，
  同样 Apache-2.0）。**该 APK 自 v2.8 起不再随仓库分发**（内置安装器已删除），上面这张
  sha256 表就是提取时的核对记录——需要复核请自行下载同版本官方 APK：
  `python -c "import zipfile,hashlib;z=zipfile.ZipFile('shizuku-v13.6.0.apk');print(hashlib.sha256(z.read('lib/arm64-v8a/libadb.so')).hexdigest())"`
  与 `sha256sum app/src/main/jniLibs/arm64-v8a/libadb.so` 必须相同；
- **不引入新的系统权限**：只用既有的 `android.permission.INTERNET`（回环 socket 需要它），
  不申请 `WRITE_SECURE_SETTINGS` / `DUMP` 之类的特权。配对与执行都由 adbd 在**它自己的**身份下完成，
  本应用进程仍然是普通 `untrusted_app`；
- **失败不静默降级**：20 类失败原因分开报（端口不通 / TLS 失败 / 配对码被拒 / 认证被拒 / shell 不可用 /
  SELinux 拒绝 / keystore 不可用 / ABI 不支持 / 系统版本过低…），不会因为"连上了"就当作成功 ——
  连接后必须先用 `id` 验证 `uid=2000(shell)`，验证不通过就断开并报 `ShellUnavailable`；
- **链路二进制仍然只临时存在**：无线通道与 Shizuku 通道一样，运行前把二进制经 stdin 写进
  `/data/local/tmp/devicestool-temproot/<entryId>/`，`wc -c` 回读校验，**结束后无论成败 `rm -rf`**。

## 载荷来源与许可证责任（用户承担）

「临时 Root」页的**「外部载荷包」**模式有两条来源：**APK 内置的 KSuRoot 载荷（v2.10，Apache-2.0）**
与**用户自己导入的 `.dtpack`**。本应用不签名、不审核任何载荷，内置的那份只做「原样携带 + sha256 固定」。

### 本应用做了什么 / 没做什么

- **做**：把内置清单（`assets/temproot/payloads.json`，118 条，逐条 sha256）与用户导入的
  `filesDir/temproot/payloads/`（含每个 `.dtpack` 解出的子目录）合并成一份索引，
  按文件名 `<vendor>_<device>_<hint>[_<tag>].so` 建立条目，按 `ro.product.device` + `uname -r` + ABI
  做匹配（`any` 可通配），并按参考实现的方式装载（共享对象 → `LD_PRELOAD=<payload> /system/bin/id`；
  可执行文件 → 直接 exec）。执行前后各核对一次 `sha256`。
- **不做**：不下载载荷、不校验导入包的来源、不对载荷签名、不保证其可用性或安全性；
  也不从任何第三方仓库复制**源码**（`.c` / `.kt`）。

### 内置载荷来自 KSuRoot（Apache-2.0），仅用于自有设备

- **来源**：[hmascs/KSuRoot](https://github.com/hmascs/KSuRoot/)（快照 `KSuRoot-main.zip`，2026-09-29），
  只取 `assistant/src/main/jniLibs/arm64-v8a/libksu_*.so` 共 **118 个 / 16,319,724 B**，
  **字节与上游逐字节一致**（复制时 sha256 核对），清单 `assets/temproot/payloads.json` 逐条钉住 sha256。
  其中 **115 条可索引**（解析出 vendor / device / kernelHint / tag），
  另外 3 条（`libksu_mi_sm8550_a.so` / `sm8650` / `sm8750`）缺少内核提示段，
  按既有文件名规则**如实拒绝**并在页面「未纳入索引」里给出原因（不猜 `any`）。
- **许可证**：Apache-2.0，全文随仓库发布在 `LICENSES/KSuRoot-Apache-2.0.txt`；
  登记在 [NOTICE.md](NOTICE.md)。
- **明确排除**：GhostKey（上游无正式许可证）与 DirtyFrag VR / DFRoot（GPL-2.0）**没有**被复制或打包 ——
  这两类的许可证义务无法在 GPL-3.0 的容器内消解。
- **用途限制**：只在你**自有**的设备上使用；它仍然是一个内核漏洞利用，可能 panic / 重启 / 丢数据，
  失败与刷写流程完全解耦；应用不采集、不上传、不联网。
- **行为边界**：载荷是**第三方二进制**。本应用只负责「匹配 → 落盘 → 以 root / shell 身份 `LD_PRELOAD` 执行 →
  用 `su -c id` 判读」，**不审计**载荷内部逻辑，也不为它的行为作出任何保证。
- **真机未验证**：内置清单里的机型是上游收录的机型；本项目开发机（nuwa）**不在**其中，
  因此「内置载荷能在你的设备上拿到 root」这件事**没有**被验证过（见 `CHANGELOG.md` 的诚实说明）。

### 为什么必须这样（许可证事实）

月虹提权助手（`yuehong-privilege-assistant`）根目录 `LICENSE` 是 **MPL-2.0**，但其
`LICENSE_REVIEW.md` 明确记录：

| 组件 | 许可证 |
|---|---|
| 项目自有集成 / Stellar 对应文件 | MPL-2.0 |
| GhostLock / KSuRoot | Apache-2.0 |
| DirtyFrag VR / DFRoot（`manager/src/main/jni/dfroot/`、`assistant/src/main/jni/vrext/`） | **GPL-2.0** |
| GhostKey（`third_party/ghostkey/`） | **上游没有正式许可证**（仅该项目所有者取得单独再分发授权） |

因此把它们的二进制或源码搬进本仓库 / 本 APK 会引入**无法在本项目许可证下消解**的义务
（GPL-2.0 的传染性；GhostKey 无许可证因而无再分发权）。本应用的做法是：
**只实现架构、命名解析、匹配与装载逻辑，载荷完全交给用户导入**，导入时只做结构校验（不是来源校验）。

### 用户需要自己承担的事

1. **来源**：只导入你信任的 `.dtpack`；包里放的就是能在你设备上拿到 root 的代码。
   内置的那 118 条来自 KSuRoot（Apache-2.0），要核对就用 `NOTICE.md` 里那段 sha256 脚本。
2. **许可证**：如果你把某个上游（例如 GPL-2.0 的 DFRoot 系）的二进制打进 `.dtpack` 并分发，
   **那是你在分发**，GPL-2.0 的义务（提供对应源码等）由你承担，与本应用无关。
3. **风险**：载荷以 root / shell 身份运行，可能 panic、重启或损坏数据；仅限自有设备。

> `scripts/build_payload_pack.sh` 只在你自己的机器上读你自己准备的上游目录并打包，
> 不会把任何二进制写进本仓库。

## 与漏洞报告相关的说明

「临时 Root」失败、机型不支持、内核不匹配都属于**使用问题**（见上一节「非安全问题」），
请附上日志页里 tag 为 `temproot` 的内容（默认已脱敏）。

## 支持的版本

仅对**最新 Release** 提供安全修复。旧版本请升级后再复测问题。
