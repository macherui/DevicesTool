# 更新日志

## v2.18（2026-12-05）

### 新增：检查更新（设置页入口 + 启动静默检查）

- 设置页底部「检查更新」入口（官方 ArrowPreference，摘要显示当前版本号），点击向 GitHub Releases（`macherui/DevicesTool`）查最新正式版
- 启动时自动**静默**检查一次：只有发现新版本才弹更新对话框；已是最新 / 检查失败都不打扰用户（失败只写日志），
  「已是最新版本」与失败原因只在手动点「检查更新」时给
- 补齐文案（两个 locale 同步）：`check_update` / `check_update_summary` / `update_checking` / `update_no_apk`，
  另加 `update_no_release`（仓库还没有任何 Release）与 `update_network_failed`（网络不可用）——updater 包只给失败分类
  （`UpdateFailure`）+ 技术细节，文案一律走 string 资源，不再写死中文
- 边界：GitHub 404（仓库还没有 Release）、网络失败、非 2xx 状态码、release 没有 tag（不谎报「已是最新」）、
  release 里没有 `.apk` 资产（提示 `update_no_apk` 并给 Releases 页地址）都有明确提示；版本比较沿用 `compareVersions`（2.10 > 2.9）
- 单测：`GitHubReleasesVersionTest`（纯 JVM：版本比较 / 预发布 / 无 tag / 缺资产 / 404 / 网络失败）、
  `GitHubReleaseParseTest`（release JSON 解析）、`SettingsCheckUpdateTest`（设置页入口存在 + 点击触发 + 截图）

### 变更：RAM/ROM 厂商页结果前置

- 「刷新」独立成顶部卡片，RAM / ROM 两张结果卡紧跟其后（厂商 / 代码 / 容量 / 型号 / 固件一进页面就看得到）
- 「数据来源（N 个）」「原始内容（N 段）」「探测明细（N 条）」三块统一成「默认收起 + 点标题行展开」
  （沿用 `FoldUnder` + `DetailToggleRow`，动画参数与原来一致）；展开后内容一字不改，「复制诊断信息」位置与内容不变
- 单测：`HwProbeScreenshotTest` 新增默认态（三块全收起 + 「刷新」在结果卡上方）与展开态用例

## v2.17（2026-12-05）

### 新增：RAM/ROM 厂商映射表扩展

- 厂商代码映射表改成数据驱动：`Map<器件类型, Map<代码, 条目>>`，每条带出处（实测 / 公开资料 + 来源 URL）；诊断里的「厂商代码映射表」列出**全部**条目并标注出处
- 新增三星两条实测条目（Redmi K50 / rubens / 22041211AC，kernel 5.10.237-Fuutao）：DRAM `0x01` → 三星 Samsung（8 GB）、UFS `0x01ce` → 三星 Samsung（256 GB，型号 `KLUEG8UHGC-B0E1`，固件 `0700`）
- 新增公开资料条目（未在本机验证，附来源 URL）：UFS `0x012c` → 镁光 Micron、UFS `0x0145` → 闪迪/西部数据 SanDisk/WD（Linux 内核 `include/ufs/ufs_quirks.h` 的 `UFS_VENDOR_MICRON` / `UFS_VENDOR_WDC`）；eMMC MID 9 条（EDK2 `mMmcManufacturers[]`，仅供对照，本应用不解析 eMMC）
- 新增型号前缀兜底：代码不在表里时按型号前缀推断（三星 / 海力士 / 东芝 Kioxia / 镁光 / 闪迪-西部数据 / 长江存储 / 江波龙），页面与诊断标注「按型号前缀推断」，诊断写明「代码 0xXX 未知，按型号前缀推断为 X」；与代码表冲突时以代码表为准
- DRAM 只有代码没有型号，只能靠代码表：没有可靠的 DRAM 厂商 ID 公开表就只保留实测条目，诊断里提示「若显示未知厂商，请把诊断信息发回以便补充」
- 未知且前缀也认不出时仍显示 `未知厂商 (0xXX)` 并保留原值（行为不变）
- 单测：新增 HwVendorPrefixesTest / HwVendorInferenceTest，HwVendorCodesTest 按新表重写

## v2.16（2026-12-05）

### 变更：抽取重复逻辑

- 新增 util/ShellQuote.kt：4 份逐字相同的 shellQuote 与 2 份变体（字符集判断 / 白名单）统一到一处，保留各自语义；单测用 30 条语料钉住新旧实现逐字符一致
- 新增 util/SizeFormat.kt：合并实现但保留 4 种既有显示口径（备份 / 镜像 / 载荷 / ROM），HwCapacity 的 10^9 与 2^30 双口径保持独立
- 新增 util/OpenUrl.kt：4 处「打开链接」统一发起逻辑，各自失败文案原样保留
- HwProbe 两套文案合并为 HwProbeFieldText（诊断保持固定中文，页面仍走 stringResource）

### 精简

- 移除 3 个无法索引的 KSuRoot 载荷（libksu_mi_sm8550/sm8650/sm8750_a.so），内置载荷 118 → 115，assets -256,840 B
- docs/screenshots/10-about-screen.png 转 WebP（2,373,893 B → 188,430 B），引用同步


## v2.15（2026-12-05）

### 修复

- **终端**：多行粘贴不再被压成一行或拆散执行（原来单行输入框会把换行改写成空格，for 循环必然语法错误）；命令不再被二次包裹进 su -c（内层引号 / $(...) / 变量不再被外层先解析）；改为把整段文本写成脚本文件后用 sh <文件> 执行，脚本首行注入 PATH（/system/bin、/system/xbin、/vendor/bin、/product/bin），head/grep/awk 等 toybox 工具可用
- **临时 Root**：导入包不再在 packs/<family>/ 里直接执行，改为先整目录拷到 run/<entryId>/ 再执行，跑完只清理 run 目录 —— 修掉「用 Root 通道跑一次，已导入的包被整个删掉」的数据丢失问题（Root / Shizuku / 无线调试三条通道一致）


## v2.14（2026-12-05）

### 合规

- 许可证标注按文件头原文逐文件改正：GlowPainter.kt 与 welcome_next*.xml 为 HyperCeiler **AGPL-3.0**、SeamlessNavigation.kt 为 HyperChanger **AGPL-3.0-or-later**、Condense.kt 为 Oolong **GPL-3.0**；NOTICE 与 README 改为逐文件表格，不再按目录笼统归类
- LICENSES/ 补齐 AGPL-3.0 与 GPL-2.0 官方全文（含来源与 sha256 登记）
- pyb110 RealCred 链路（GPL-2.0-only 预编译二进制，与本项目 GPL-3.0 不兼容）**不再随 APK 内置，改为导入包**；scripts/build_temproot_pack.sh 新增 --family pyb110
- Updater-KMP 口径统一：README/NOTICE 改为与代码注释一致（明示为移植/衍生代码），许可证栏如实标注未核实

### 清理

- 删除 15 个零引用符号、56 条零引用字符串（两个 locale 同步）、2 个无引用 color、x86/x86_64 的 libadb.so、空 assets/shizuku 目录
- 修复无线调试辅助命令无超时的问题（原先声明了 15s 预算却未生效，辅助命令卡住会挂死），新增两条单测

### 文档

- README 版本表/产物名/「未发布」标记、libadb ABI 数量、docs 的 Kotlin/MIUIX/Compose 版本全部对齐现状


## v2.13（2026-12-05）

### 变更：动效与交互统一到官方 MIUIX 组件

- 清理两处死代码：未使用的 OverlayDialog import、OS3 顶栏恒为 1f 的 alpha 分支（新增逐像素对比测试证明渲染不变）
- 探测明细折叠箭头改用官方 GlassMotion.default() 弹簧
- OS3 弹窗接入官方 DialogMotion.Glass（OS4 GlassDialog 无该形参，保持不变）
- 下层模糊、tab 切换、覆盖层进出、关于页覆盖层的淡入淡出与缩放改用官方 GlassMotion token；滑入位移无对应 token，保留原时长与位移、仅换官方 SinOutEasing
- 底栏显隐改用 GlassNavigationBar(visible = …) 官方动画（保留 UseOfficialNavBarVisibility 开关可回退；OS3 无该形参保持原逻辑）
- 模式选择、配对码、ROM 登录三个弹窗改为底部弹层（OS4 GlassBottomSheet / OS3 WindowBottomSheet + SheetMotion.Glass），内容可滚动并处理输入法
- 分区备份搜索框改用官方 GlassSearchOverlay（过滤语义不变：过滤不改已选集合、全选只作用于当前结果）

### 已知需真机确认

- 底栏显隐是否有闪动（有则把 UseOfficialNavBarVisibility 改为 false）
- 官方 fade token 仅 80/150ms，新页在滑动初期即完全显形；若觉得突兀可把 BaseCoveredBlurLegacyDurationMs 改回 252
- 底部弹层在输入法弹出时的遮挡情况、OS3 设备上的整条链路



## v2.12（2026-12-05）

### 新增：RAM/ROM 厂商识别（功能 → 工具 → RAM/ROM 厂商）

- **只读探测、绝不编造**：取不到就显示「未获取」并写明原因（节点不存在 / 存在但 read 返回 ENOENT / 无 root / 超时 / 内容无法解析）；
  全部命令只读，**绝不向 `/proc/mv` 写入任何东西**（未知驱动）。
- **多执行域**（`/proc/mv` 能不能读取决于执行域：曾出现应用内 `su -c` 返回 ENOENT、adb shell 能读的情况；
  真机验证时应用内 `su -c` 能正常读出）：
  每条命令按 `app-su`（应用内 `su -c`）→ `shizuku`（shell 域）→ `wireless-adb`（无线调试，shell 域）逐域尝试，
  每个域的失败原文都进「探测明细」；后两个域只借用已授权 / 已连接的会话，不弹授权框、不发起配对。
  读到了内容 / 内容为空 / 节点不存在时不再落到下一个域；`/proc/mv` 的四种读法读到了就不再试后面的。
- **RAM**：`/proc/mv`（`ls -l` 判存在后依次 `cat` → `sh -c 'cat'` → `dd bs=4096 count=1` → `od -c`）
  → `/proc/meminfo` 的 MemTotal 作容量兜底 → `dmesg` 里含 dram / ddr / memory 的行（只作原始证据，不参与厂商判定；
  整段内核日志不进报告，详见下方「真机验证后的修订」）。
- **ROM**：`/sys/block/sda/device/`（`ls -l` 把目录里的属性名整份记进诊断，再读 `vendor` / `model` / `rev` / `fwrev` /
  `serial` / `inquiry`）→ 先 `ls -l /sys/class/mmc_host`，不存在就只留这一条 → mmc 节点与 `/proc/emmc`（只记录原文，
  不并入 ROM 字段：分不清是板载 eMMC 还是外插 TF 卡）→ `/sys/block/sda/size`（扇区数 × 512）与 `blockdev --getsize64 /dev/block/sda`。
- **D:/U: 文本解析**：`D: <代码> <容量GB>` / `U: <代码> <容量GB> <型号> <固件>`（实测样本 `D: 0x06 12` /
  `U: 0x0198 512 THGJFJT2T85BAT0C 0300`）；多余空格、缺字段、未知行、空输出都容错；只认 `0x` 十六进制代码，
  非法代码保留原值但不解析。
- **厂商代码映射表（只放实测条目）**：DRAM `0x06` → 力晶半导体 Powerchip（13 Pro 与 15 Ultra 实测）、
  UFS `0x0198` → 东芝 Kioxia（13 Pro 实测）、UFS `0x01ad` → 海力士 SK hynix（15 Ultra 实测）；
  表外的代码一律显示 `未知厂商 (0xXX)` 并保留原值。
- **容量换算**：扇区 × 512 → 字节 → GB（10^9）/ GiB（2^30）两种口径都标；文本里给的 GB 数值两种换算都列出来，不替它选口径。
  ROM 的 `U:` 行给的是标称容量，块设备的实际字节数另起一行并各注来源（见「真机验证后的修订」）。
- **页面**（`ui/screen/HwProbeScreen.kt`）：`PageScaffold` + `SmallTitle` + `AppCard` + `ArrowPreference`，行内边距 `SettingsRowPadding`，
  字号走 `MiuixTheme.textStyles`；数据来源 / RAM / ROM / 原始内容（可复制）/ 探测明细（每个试过的路径 × 执行域：
  是否存在、是否可读、退出码、错误原文、前 200 字符、备注）+ 底部「复制诊断信息」（序列号只记「已读取」，值不进文本）+「刷新」。
  功能页工具组加入口（9 号功能页），主页设备信息卡加一行摘要（两个厂商名都拿不到时整行不显示）。
- **单测**：`hwprobe/` 纯 JVM 用例 117 条 + 截图用例 4 条（取到 ROM 数据 / 全部取不到 / 无 root / 刷新回调），
  其余 1111 条既有用例全部保持通过（合计 1232 条）。
- **真机验证（13 Pro / nuwa）**：应用内 `su -c` 能读到 `/proc/mv`，四个字段与 adb 实测完全一致：
  `D: 0x06 12` / `U: 0x0198 512 THGJFJT2T85BAT0C 0300` → RAM 力晶半导体 Powerchip 12 GB、
  ROM 东芝 Kioxia 512 GB / THGJFJT2T85BAT0C / 0300（sysfs vendor 原值 KIOXIA）。

#### 真机验证后的修订（只改展示与隐私，探测逻辑不变）

- **dmesg 不再整段进诊断**：原始内容与探测明细都只保留含 `dram` / `ddr` / `memory` 的行（最多 20 行、每行 200 字符），
  IPv4 / MAC 一律打码，并在明细的「备注」列注明「dmesg 已按关键字过滤」。整段内核日志（实测 262,144 字符）不进报告。
- **厂商代码只显示规范化值**：`0x06` / `0x0198`（补到偶数位），不再写成 `0x06 = 0x6`；原文不同时另起一行标「原值」。
- **ROM 容量两个数都摆出来**：`U:` 行给的标称值（512 GB）与块设备实际字节数（实测 509,259,808,768 B ≈ 509.3 GB）
  各占一行、各注来源，避免把标称容量当成可用空间。
- **mmc 探测不再刷「No such file」**：先 `ls -l /sys/class/mmc_host`，目录不存在（或为空）就只留这一条并备注
  「该机型无 mmc_host」，不再逐个属性试通配。
- **探测明细默认收起**：明细区块的标题行改成可点按的展开 / 收起行（`探测明细（N 条）`，默认收起，右侧箭头随状态旋转），
  展开动画复用设置页的 `FoldUnder`；展开后内容与原先逐行一致，「复制诊断信息」仍然包含完整明细。

## v2.11（2026-12-04）

### 新增：内置 KSuRoot 载荷（Apache-2.0）与「临时 Root」界面重构

#### 内置载荷（KSuRoot）

- **来源与许可**：[hmascs/KSuRoot](https://github.com/hmascs/KSuRoot/)（快照 `KSuRoot-main.zip`，2026-09-29，
  sha256 `AE24388F…40FC`），许可证 **Apache-2.0**，全文随仓库发布在 `LICENSES/KSuRoot-Apache-2.0.txt`。
  **只复制 `libksu_*` 前缀**：GhostKey（上游无正式许可证）与 DirtyFrag VR / DFRoot（GPL-2.0）一个字节都没进仓库。
- **数量与体积**：**118 个 `.so` / 16,319,724 B**，从上游 `assistant/src/main/jniLibs/arm64-v8a/` **原样复制**
  （复制时用 sha256 逐条核对，字节未做任何修改），落在 `app/src/main/assets/temproot/payloads/`。
- **内置清单**：`app/src/main/assets/temproot/payloads.json`（schema `devicestool-builtin-payloads/1`），
  每条含 `file` / `vendor` / `device` / `kernelHint` / `tag` / `size` / `sha256` / `command` /
  `license` / `upstream`；`vendor` / `device` / `kernelHint` / `tag` 全部由文件名按既有 `PayloadName` 规则解析，
  `command` 取上游 `bundled_payloads.json`（含非法占位符时退回 `LD_PRELOAD=<payload> /system/bin/id` 模板）。
- **可索引 115 条 / 3 条如实拒绝**：`libksu_mi_sm8550_a.so` / `sm8650` / `sm8750` 只有
  `<vendor>_<device>_<tag>` 三段、没有内核提示段，按既有解析规则解析不出来。**不替它们猜 `any`**
  （那会让一条不针对任何内核的载荷在任意内核上被选中），而是列进页面的「未纳入索引」并写明原因；
  这 3 个文件仍然随 APK 发布、sha256 照常登记。
- **代码**（`temproot/payload/`）：`PayloadSourceKind` 新增 `Builtin`；新增 `PayloadBuiltin`（纯 JVM 解析器）；
  `PayloadLibrary.withBuiltin`（**内置在前**、按 `id + sha256` 与导入包合并去重，同 id 不同内容仍保留 `#2`）；
  `PayloadLibraryStore` **启动时只读清单**（不把 16 MB 字节读进内存），取字节时才走 `AssetManager`。
  内置载荷与导入包走**同一条**索引 / 匹配 / 执行路径，因此**无需导入即可参与匹配**。
- **页面**：载荷库卡片显示「内置 N 个 / 导入 M 个」（`Built-in N · imported M`），并标明来源
  「Bundled: KSuRoot · Apache-2.0 · sha256 pinned」。
- **合规**：新增 `LICENSES/KSuRoot-Apache-2.0.txt`（Apache-2.0 全文）与 `NOTICE.md`（第三方二进制登记表 +
  sha256 校验脚本）；`README.md` 的「致谢」「第三方代码来源」两张表登记 KSuRoot；`SECURITY.md` 新增
  「内置载荷来自 KSuRoot（Apache-2.0），仅用于自有设备」一节。

#### 「临时 Root」界面重构（只改视觉与组织方式，门禁逻辑一行未改）

- **统一设计系统**：`PageScaffold`（标题 + 副标题）→ `SmallTitle` 分组 → `AppCard` 卡片
  （`CardSpacing.firstCard()` / `nextCard()` 间距）→ `ArrowPreference` / `SwitchPreference` 行，
  行内边距统一 `SettingsRowPadding`，标题 / 摘要字号统一取 `SettingsText`（= `MiuixTheme.textStyles`
  的 headline1 / body2），**没有一处字号字面量**。
- **风险提示**：从自绘 `Card` 改成一张 `AppCard`（errorContainer 配色）+ `ArrowPreference`：
  默认只有一行摘要，点开展开风险正文与合规说明。
- **模式选择**：放弃自绘「○/● 卡片选择器」，改成**一行** `ArrowPreference`（右侧 `Current: <模式>`），
  点开是官方 `AppDialog` 的单选列表（每项带「可用 / 不可用 + 具体原因」）。
- **每个模式**：前置条件（状态行 + 逐项「期望 vs 实际」）、设备与兼容性、执行通道、链路包 / 载荷库、操作、日志
  各自一个 `SmallTitle` + `AppCard` 分组；「仍然尝试应用内」由自绘复选框改成官方 `SwitchPreference`。
- **日志区**：改为与设置页「查看日志」（`LogScreen`）一致的展示规格——等宽字体 + 按来源着色 + 每行 2dp 留白，
  不再自绘等宽块；字号取 `textStyles.footnote1`。
- **门禁未变**：模式可用性判定（`TempRootModes`）、二次确认（`AppDialog`）、运行前复核（`TempRootRunner` /
  `PayloadExecutor` 的 sha256 复核）、载荷匹配结果（`PayloadMatcher`）全部原样保留。

#### 体积与验证

- **APK 体积**（`assembleRelease` / `assembleDebug`）：
  - release：**7,866,787 → 24,892,146 B（+17,025,359 B，+216.4%）**；
  - debug：**20,242,845 → 37,371,177 B（+17,128,332 B，+84.6%）**。
  - 说明：assets 里的 `.so` 由 AAPT 以 **STORED（未压缩，`compress_type = 0`）** 打包，
    16.3 MB 全额进包（原以为会被 deflate）。要压缩需要在 `app/build.gradle.kts` 的
    `androidResources.noCompress` 里去掉 `so`——本次任务禁止改该文件，因此只如实记录。
- **APK 内核对**（release 与 debug 各一次）：`assets/temproot/payloads/` 下 **118 条**，
  未压缩合计 16,319,724 B，**逐条 sha256 与清单一致（0 处不符）**；另抽样 4 条（cubs / cve202643499appso /
  smg781w / x200s）核对 sha256 全部 ok。
- **测试**：**1045 例全绿**（87 个测试类，0 失败 0 错误；其中新增 34 例：
  `PayloadBuiltinTest` 8 / `PayloadBuiltinMergeTest` 6 / `PayloadBuiltinMatchTest` 9 /
  `TempRootWorkbenchLayoutTest` 11）。新增用例覆盖：内置清单解析（118 条记录 / 115 条可索引 / 3 条拒绝原因）、
  文件名 → vendor/device/hint/tag 解析、逐文件 sha256 与清单一致、内置 + 导入去重（同 id 同 sha 留内置、
  同 id 不同 sha 留 `#2`）、内置载荷匹配矩阵（`any` 内核通配、机型归一化、具体内核前缀、ABI / 机型不符）、
  以及重构后的关键 UI 断言（模式行 → 官方弹窗 → 切换、不可用原因文案、日志区空态 / 非空态、风险卡折叠与展开）。
- **截图**：`app/build/screenshots/104–114-temproot-workbench-*.png`（四种模式各一张 + 载荷库匹配 / 不匹配 /
  内核不符 + 模式弹窗 + 内置计数（夹具 2/1 与**真实清单 115/0**）+ 折叠风险卡），
  与设置页 / 功能页的卡片间距、字号、圆角逐张比对。

#### 诚实说明

- **内置载荷在开发机（Xiaomi 13 Pro / `nuwa`）上大概率匹配不到**：118 条内置载荷登记的是上游收录的机型
  （Pixel / vivo iQOO / 三星 Galaxy / 少数小米机型），`nuwa` 不在其中；匹配结论会如实显示
  `DeviceMismatch` 与「期望 / 实际」。
- **载荷是第三方二进制**：KSuRoot 的 `libksu_*` 原样随包发布，本应用不审计其内部逻辑，
  也不为它的行为作任何保证；它仍然是一个内核漏洞利用，可能 panic / 重启 / 丢数据，仅限自有设备。
- **真机执行未验证**：本次只在 JVM 单测 + Robolectric 截图 + APK 内容核对层面验证；
  没有在任何真机上实际跑过内置载荷（执行路径本身未改动，但「内置字节 → 真机 uid=0」这件事没有证据）。

## v2.10（2026-12-04）

### 依赖：MIUIX 0.9.5-rc02 → 0.9.5-rc04（Kotlin 2.4.21 → 2.5.0）

- **MIUIX `0.9.5-rc04`**：`miuix-ui` / `miuix-preference` / `miuix-icons-symbol` / `miuix-blur` / `miuix-material` / `miuix-glass`（另有传递依赖 `miuix-core`、`miuix-squircle`）。
  rc03 起 **`miuix-icons` 与 `miuix-glass-icons` 两个模块被移除**，统一由内置可变符号图标库 `miuix-icons-symbol` 取代；依赖声明随之替换（`miuix-ui` 只把该构件声明为 runtime 依赖，编译期必须显式引入）。
- **Kotlin `2.5.0`**：rc04 依赖 `kotlin-stdlib 2.5.0`（元数据版本 2.5.0），KGP 必须同步升级，否则大量 `Unresolved reference`；`org.jetbrains.kotlin.plugin.compose` 走同一个 `kotlin` 版本引用，一并升到 2.5.0。
  **AGP 仍为 9.2.0、Gradle 仍为 9.4.1**，无需改动。Compose Multiplatform 由 rc04 传递提升：`1.13.0-rc01` → `1.13.0`（final）。
- **图标迁移（`MiuixIcons.<Name>` → `MiuixIcons.Symbol.<Name>`）**：图标类型从 `ImageVector` 变成可变符号 `VariableSymbol`（支持 150..700 连续字重）。
  `Icon(imageVector = …)` 改为 `Icon(painter = rememberSymbolPainter(…))`；`NavigationBarItem` / `GlassNavigationItem` 的参数仍要求 `ImageVector`，
  底栏三个图标在顶层 `val` 中用 `toImageVector()` 一次性物化（不随重组反复解码轮廓）。
  - `Home` → `Symbol.HomeScreen`（符号库里没有 `Home`；`HomeButton` 是圆角方块导航键，已排除）
  - `GridView` / `Settings` / `Refresh` / `Copy` / `Lock` / `Back` → 同名 `Symbol.*`
  - `MiuixIcons.Glass.ChevronBackward`（玻璃细箭头）→ `Symbol.ChevronBackward` + `SymbolWeights.Light`
  - `MiuixIcons.Basic.ArrowRight`（符号库无同名图标）→ `Symbol.Next` + `SymbolWeights.Light`，与库自身 `ArrowPreference` 的箭头选择一致
  - `FastbootScreen` 里两个已失效的旧图标 `import`（本来就未使用）一并删除
- **rc04 破坏性变更 #1（Kotlin Archive 发布）**：iOS / macOS / js / wasmJs 产物改为 `.kar.xz`，**Android AAR 与 Desktop JAR 仍单独发布**。本工程是纯 Android 应用，继续使用 `-android` 后缀坐标。
- **rc04 破坏性变更 #2（两个符号改名）**：`KeyboardMouseKeyboardMouseSharing` → `KeyboardMouseSharing`、`SusceptibleVerySusceptibleToCold` → `VerySusceptibleToCold`；本工程未使用这两个图标，无需改动。
- **rc04 其它变更（库内修复，本工程无需改代码）**：backdrop 模糊采样边界与残留 padding 修正、玻璃着色器坐标与裁剪后的 backdrop 纹理对齐、按亮 / 暗背景分别取默认按压 / 悬停 / 焦点叠加强度。
- **基线图重新生成**：`app/src/test/resources/baseline/home-default.png`。与旧基线相比只有图标字形本身与版本号文字不同（17,063 px / 0.52%，全部落在底栏「主页」房子、状态卡挂锁、右上刷新与版本号这几处的包围盒内），布局、间距、配色、玻璃层级零位移。
- **体积**：release APK **7,846,671 → 7,866,787 B（+20,116 B，+0.26%）**；debug APK **25,216,740 → 20,242,845 B（−4,973,895 B，−19.7%）**——旧的 `miuix-icons`（1.88 MB）+ `miuix-glass-icons`（5.30 MB）两个 AAR 换成 `miuix-icons-symbol`（1.07 MB），debug 不裁剪所以降幅明显；release 经 R8 早已裁掉未用图标，净增只有 20 KB。
- 回归：**999 个单元测试全绿**（含截图用例），release / debug APK 均构建通过；版本号保持 2.9 / versionCode 14。

### 变更：临时 Root → 提权工作台（架构与 UX 对齐，版本号不变）

参照本地解压的月虹提权助手 v1.6.7（MPL-2.0）的**结构**重做了「临时 Root」页，**未复制其任何代码或二进制**：

- **工作台结构**：顶部改成模式选择（`已 root` / `无线调试` / `Shizuku` / `外部载荷包`），
  页面**只渲染当前模式的控件**；每个模式一张卡：前置条件检查结果 → 匹配 → 操作 → 日志。
- **模式可用性自动判定**：无 root → Root 模式禁用并写明原因；API < 30 → 无线调试禁用；
  Shizuku 未安装 / 未运行 / 未授权分别给不同原因；载荷库为空 → 外部载荷包禁用。
- **前置条件展示**：内核范围 / 系统版本 / ABI / 页大小 / 需要的东西（su / Shizuku / 配对 / 载荷 / 执行身份），
  逐项给出「期望 vs 实际」与是否满足。
- **风险卡可折叠**：默认只留一行摘要，点开才展开完整风险正文与合规说明。
- **新增载荷库（`temproot/payload/`）**：`PayloadEntry` / `PayloadName`（文件名解析）/
  `PayloadLibrary`（索引、去重、与导入包合并）/ `PayloadMatcher`（Matched / DeviceMismatch /
  KernelMismatch / AbiMismatch / NoPayload）/ `PayloadLaunch`（装载计划）/ `PayloadExecutor`（执行）。
- **载荷调用方式按参考实现的实测结论做**：月虹的 118 个 `libksu_*` 载荷是 **ET_DYN 共享对象**，
  其清单里每条 `command` 都是 `LD_PRELOAD=<payload> /system/bin/id`，由 shell / root 身份
  `sh -c` 执行（**不是** `dlopen`、也不是 `System.loadLibrary`）；DirtyFrag VR 那类
  `libdfroot.so` 是 ET_EXEC，`setExecutable` 之后用 `ProcessBuilder` 当可执行文件跑。
  本实现按 ELF 的 `e_type` 自动选这两种形态。
- **不内置任何载荷**：APK 里没有一个字节的第三方提权二进制；载荷只能由用户导入 `.dtpack`。
  新增 `scripts/build_payload_pack.sh`，从用户自己准备的上游目录打包成 `.dtpack`（`payloads.json` + 平铺 `.so` + `SHA256SUMS`）。
- **许可证边界写进代码与文档**：月虹根许可 MPL-2.0，但其中 GhostKey 上游**无正式许可证**、
  DirtyFrag VR / DFRoot 是 **GPL-2.0**、GhostLock / KSuRoot 是 **Apache-2.0**（见其 `LICENSE_REVIEW.md`），
  因此本仓库不复制其 `.so` / `.c` / `.kt`；载荷来源与许可证责任由用户承担（SECURITY.md 新增一节）。
- **APK 体积**：无变化（未新增任何资产、未新增 native）。
- **新增单测**：文件名解析 / 匹配矩阵 / 模式可用性 / 索引去重 / 包导入校验 / 模板校验。

## v2.9（2026-11-29）

### 修复

- **无线调试配对失败（TLS exporter 不可用）**：Android 16/17 把 conscrypt 移入 APEX 后，平台隐藏方法 com.android.org.conscrypt.Conscrypt#exportKeyingMaterial 已被移除。改为打包独立 conscrypt（org.conscrypt:conscrypt-android:2.5.2）优先调用其公开 exporter，并保留 4 条平台反射兜底；每条路径的失败原因都会写进日志
- **GitHub 发布说明每次相同**：改为从本文件按版本标签提取对应小节作为 Release 正文，并附带标签 / 提交 / 构建时间

### 变更

- **不再内置 Shizuku 安装包**（移除 2.5 MB 资产与安装器 UI）；如设备已安装 Shizuku 仍可直接使用其通道
- **移除自动发现**：改为与 Shizuku 一致的通知式配对 —— 点配对后发通知「输入配对码以完成配对」，从通知回到应用再输入 6 位码（系统配对浮层需保持打开）
- **ABI 调整为 arm64-v8a / armeabi-v7a**：不再为 x86 / x86_64 打包 adb 与 conscrypt native（模拟器上无线调试通道不可用，真机不受影响）

### 说明

- 配对成功后页面会显示 uid=2000(shell) 作为证明；连接端口需从系统无线调试页读取后手填
- 无线调试需要 Android 11 及以上

### 提权工作台（重构）

- 「临时 Root」重构为工作台：四个模式（已 root / 无线调试 / Shizuku / 外部载荷包）卡片选择，**只显示当前模式的控件**，可用性与不可用原因直接标在卡上
- 每个模式显示前置条件逐项判定（内核 / 系统版本 / ABI / 页大小 / 所需文件），不匹配时给出「期望 vs 实际」
- **载荷库**：支持 `.dtpack` 载荷包导入，按「厂商 / 机型 / 内核提示 / ABI」自动匹配；支持 LD_PRELOAD 共享对象与可执行文件两种形态（按 ELF 类型自动判别），执行前后校验 sha256
- 新增 `scripts/build_payload_pack.sh` 用于把自备载荷打包成 `.dtpack`
- **不内置任何第三方提权载荷**：载荷来源与许可证责任由用户承担（详见 SECURITY.md）

## v2.8（2026-11-29）

### 修复：无线调试在 Android 16/17 真机上配对失败（TLS exporter 不可用）

> 真机日志（决定性）：
> `13:09:54.064 配对失败：tls-exporter-unavailable · TLS exporter 不可用：No static method
> exportKeyingMaterial(Ljavax/net/ssl/SSLSocket;Ljava/lang/String;[BI)[B in class
> Lcom/android/org/conscrypt/Conscrypt; ... (declaration appears in
> /apex/com.android.conscrypt/javalib/conscrypt.jar)`
> TLS 1.3 握手是成功的（对端确实是 adbd，自签证书通过），差的只有 RFC 5705 的 exporter。

- **根因**：Android 16/17 的 conscrypt 已搬进 APEX（`/apex/com.android.conscrypt/javalib/conscrypt.jar`），
  平台隐藏 API `com.android.org.conscrypt.Conscrypt#exportKeyingMaterial` **被删除**；
  v2.7 用 `compileOnly` 桩直接链接这一行，于是 `startHandshake()` 之后抛 `NoSuchMethodError`；
- **修复**：新增依赖 `org.conscrypt:conscrypt-android:2.5.2`（Apache-2.0）。用 `Conscrypt.newProvider()`
  建 `SSLContext`（保证 socket 是 conscrypt 实现），再调
  `org.conscrypt.Conscrypt#exportKeyingMaterial(SSLSocket, String, byte[], int)` —— 签名解包 AAR 后
  用 `javap` 核对过：`descriptor: (Ljavax/net/ssl/SSLSocket;Ljava/lang/String;[BI)[B`；
- **多路径探测**（`adbwireless/TlsExporter.kt`，**全部失败才报错**，每条失败都写日志）：
  ① 独立 conscrypt → ② 平台隐藏 API 直调（保留原有桩）→ ③ 平台反射 (SSLSocket 签名) →
  ④ 平台 (SSLEngine 签名) 仅探测（本端是流式 SSLSocket，命中会记"跳过"）→ ⑤ 平台宽松签名扫描；
  全失败抛 `TlsExporterUnavailable`，错误里列出每条「类#方法(签名) → 原因」；
  **BoringSSL 兜底不做**：`libadb.so` 只导出 `JNI_OnLoad`，没有 `SSL_export_keying_material` 动态符号，
  要做得自建 NDK 模块（本项目不带 NDK）；
- **代价与体积**（release APK 实测）：6,277,959 → 7,785,099 B（**+1,507,140 B / +1.44 MB**）。
  拆开：删 `assets/shizuku/shizuku-v13.6.0.apk` **−1,749,599 B**（该资产在 APK 内是 deflate，原始 2,571,773 B）；
  新增 `libconscrypt_jni.so` 两个 ARM ABI **+3,379,440 B**（arm64 2,099,504 + armv7 1,279,936，APK 内不压缩）；
  去掉 x86 / x86_64 的 `libadb.so` −248,036 B；dex/R8 增量 +125,335 B；
- **ABI 取舍**：`ndk { abiFilters += ["arm64-v8a", "armeabi-v7a"] }` —— 代价是模拟器（x86 / x86_64）上
  这条通道不可用（`libadb.so` 也一并只留两个 ARM）；
- **R8**：`proguard-wireless-adb.pro` 增加 `-keep class org.conscrypt.** { *; }`（本工程用
  `Class.forName` 反射调它、conscrypt 自己的 provider 按字符串注册 SPI、JNI 按名字找类）与
  `-dontwarn org.apache.harmony.xnet.provider.jsse.**`（conscrypt 里 API 19 之前的适配器，AGP 自动生成的
  `missing_rules.txt` 同款）；
- **每条路径都会重开一条 TLS 连接**（不同 conscrypt 实现必须配各自 SSLContext）：adbd 的配对端口在浮层
  打开期间一直 listen，多连一次无害；日志里会打印命中的路径 id（`exporter=...`）。

### 删除：内置 Shizuku 安装器（Shizuku 通道本身保留）

- 删除 `app/src/main/assets/shizuku/shizuku-v13.6.0.apk`（2,571,773 B）与 `temproot/ShizukuInstaller.kt`；
- 删除「执行通道」卡里的「内置 Shizuku 13.6.0 · 安装 / 更新」区块、`res/xml/file_paths.xml` 的
  `cache/shizuku/`（FileProvider 可见范围收窄到只剩 `cache/updates/`）、13 条安装器文案（中英各一份）、
  `temproot/ShizukuInstallerTest.kt`（22 例）以及 `TempRootChannelScreenshotTest` 里 3 例安装器行为
  + 2 张安装器截图；
- **Shizuku 通道一行未改**：`ShizukuBridge` / `ShizukuShellHost` 照旧检测已安装的 Shizuku 并走 binder；
  页面只是不再提供「安装 / 更新」，没装时给一句提示；
- README / SECURITY 的措辞统一改为「不再内置安装器；如已安装 Shizuku 可直接使用其通道」，
  并补了一条护栏用例（`bundledInstallerIsGone`）防止安装块被加回来。

### 改造：去掉 mDNS 自动发现，改成 Shizuku 那样的「通知式配对」

- 删除 `adbwireless/WirelessAdbMdns.kt`、两个「自动发现」按钮、`adbwireless_discover(ing)` 两条文案；
  配对端口与连接端口**一律手填**，不再扫描 `_adb-tls-pairing._tcp` / `_adb-tls-connect._tcp`；
- 新增通知式配对：
  - `adbwireless/WirelessPairingPrompt.kt`：纯逻辑状态机（Idle → AwaitingCode → Pairing →
    Succeeded / Failed / Cancelled）+ 通知规格（标题 / 正文键、是否进行中、是否带取消、是否自动消失）；
  - `adbwireless/WirelessPairingService.kt`：前台服务 + 通知，`foregroundServiceType="shortService"`；
- 流程：点「配对」→ 发通知「输入配对码以完成配对」（带「取消」动作）→ 系统「使用配对码配对设备」浮层
  保持打开 → 用户抄完码点通知回到本应用 → 页面在 `ON_RESUME` 里认出 `AwaitingCode` 才弹配对码
  `AppDialog` → 提交后通知变「正在配对…」→ 成功 / 失败改成一次性通知并撤掉前台服务；
- 权限只加三条：`POST_NOTIFICATIONS`（API 33+ 运行时申请）、`FOREGROUND_SERVICE`、
  服务的 `android:foregroundServiceType="shortService"`（无额外类型权限）；
- **退化路径**（都实测可达）：前台服务被系统拒绝（`startForegroundSafely` 捕获）、通知被关掉、
  shortService 到期（`onTimeout`）→ 一律退化成普通通知；卡片里另有「输入配对码」按钮，
  流程不依赖通知也能走完；
- 新增 **35 例**纯 JVM 单测：`TlsExporterTest`（17 例：路径顺序 / 兜底 / 分类 / 错误文案 / 日志 /
  生产路径清单）+ `WirelessPairingPromptTest`（18 例：状态机转移 + 通知规格）；`WirelessAdbScreenshotTest`
  6 → 10 例（新增：无自动发现、等码时页面里没有配对码输入框、通知关闭时的替代入口、弹框内容），
  新增截图 `101-temproot-wireless-code-dialog.png`；`TempRootChannelScreenshotTest` 16 → 12 例。

### 新增：无线调试执行通道（免装 Shizuku）

> 目标：**彻底不依赖安装 Shizuku** 也能拿到 shell（uid 2000）执行能力。已核实：官方 Shizuku 的「无线调试」就是
> 内置了一套 adb 客户端（`libadb.so` + `adb/` 包的 Kotlin 实现），用 `adb pair` 配对后再用 `adb connect`
> 连本机 adbd —— 这一步完全不依赖 Shizuku 的 binder / manager 包，所以可以独立移植。

- **执行通道卡新增第三个选项「无线调试（免装 Shizuku）」**：配对 → 连接 → `id` 验证 `uid=2000(shell)` →
  「开始」可用，链路走无线调试通道执行（不装 Shizuku、也不需要 root）。旧行为完全不变（新参数全部带默认值）；
- 新增 `adbwireless/` 包（14 个文件，均为本项目自研的 Kotlin 实现）：
  - `WirelessAdbPairing.kt`：配对（TLS 1.3 客户端认证 + SPAKE2 + PeerInfo 交换；口令 = 6 位配对码 ‖ TLS
    exporter 64 B），报文格式与 Shizuku 的 `AdbPairingClient` 逐字段对齐；
  - `WirelessAdbShell.kt`：`A_CNXN → A_STLS → TLS → A_CNXN` 后用 `shell,v2,raw:` 执行命令，
    按 `STDOUT/STDERR/EXIT` 分包读回**真实退出码**；对端没有 `shell_v2` 时退回 `shell:` 并明确标「未知退出码」，
    同时提供 stdin 通道（`cat > 远端路径`）把近 2 MB 的链路二进制搬进 `/data/local/tmp`；
  - `WirelessAdbProtocol.kt`：24 字节小端报文头、`magic = command xor 0xFFFFFFFF`、
    「逐字节无符号求和」的历史校验和、shell v2 的 5 字节分包与 EXIT 退出码、命令行的 POSIX 单引号转义；
  - `WirelessAdbState.kt`：六态状态机（未配对 / 配对中 / 已配对 / 连接中 / 已连接 / 失败），
    非法事件返回原状态而不抛异常（用户连点、adbd 中途被关都会走到这里）；
  - `WirelessAdbEndpoint.kt`：`IP:端口` 与 6 位配对码校验（**拦全角数字**：中文输入法的「１２３４５６」
    会让配对"看起来没错但一定失败"）、20 类失败原因、日志脱敏（配对码与"像配对码的 6 位数字"都抹掉）；
  - `WirelessAdbKey.kt` + `WirelessAdbCrypto.kt`：自签证书（自写 DER 拼接，**不引 BouncyCastle**，
    省下约 8 MB）、AOSP `android_pubkey` 524 字节结构体、PKCS#1 v1.5 的 adb 认证签名、
    adb 私钥用 AndroidKeyStore 的 AES-256-GCM 加密后持久化（keystore 不可用则直接失败，不降级明文）；
  - `WirelessAdbProcessHost.kt` + `WirelessTempRootFactory.kt`：把无线通道接成 `TempRootProcessHost`，
    执行前复核（profile / 包校验 / sha256）与另外两条通道完全一致，结束后 `rm -rf` 远端目录；
  - `WirelessAdbMdns.kt`：`_adb-tls-pairing._tcp` / `_adb-tls-connect._tcp` 自动发现端口（可选，手填永远可用）；
  - `WirelessAdbCard.kt`：区块 UI（引导文案 / 两个输入框 / 配对 / 连接 / 断开 / 自动发现 / `id` 证明 / 失败原因）；
- **内置 native 库**：从包内官方 Shizuku APK 原样提取 `libadb.so` 四个 ABI（arm64-v8a 90,792 B、
  armeabi-v7a 62,624 B、x86 109,948 B、x86_64 138,088 B，合计 401,452 B），**未做任何修改**
  （sha256 与 APK 内条目逐字节一致，见 SECURITY.md）；
- **编译期隐藏 API 桩**：`app/libs/conscrypt-stub.jar`（1,294 B，`compileOnly`，**不进 APK**），
  用于解析平台 conscrypt 的 `exportKeyingMaterial`（Android 11+，Shizuku 用的同一行）；
- 新增 **79 例测试**：4 个纯 JVM 单测 73 例（配对参数校验 / 状态机 / 命令串构造与 POSIX 转义 /
  报文编解码与 shell v2 分包 / 失败分类 / 脱敏 / 自签证书解析+自验 / android_pubkey 布局 / PKCS#1 签名结构）
  + `WirelessAdbScreenshotTest` 6 例（未配对 / 已连接 / 失败三态截图 + 3 条门禁断言）。
- **没有改动 `temproot/` 的通道枚举与 `TempRootChannel.kt`**：无线通道用自己实现的 `TempRootProcessHost` +
  自己的 Runner 工厂接入，页面只新增一个区块与若干带默认值的参数。



### 新增

- **root 执行通道（ExecutionChannel.Root）**：设备上已经有 root 时，用现成的 su -c 通道以 **uid 0** 执行链路
  （uid 0 的权限是 shell 域 uid 2000 的严格超集），**不需要安装、也不需要授权 Shizuku**；
- **通道优先级改为「profile 匹配 → 有 root 走 Root → 否则 Shizuku 已授权走 Shizuku → 都没有则提示装 Shizuku，
  或勾选兜底走应用内」**：已有 root 的设备默认命中「Root（推荐）」，Shizuku 相关按钮整块降级为「未 root 时可选」；
- **root 通道的二进制发布更简单**：直接导出到 filesDir/temproot/run/<entryId>/（root 不看应用私有目录的权限位），
  入口 chmod 755，用 su -c "<env 前缀 + 入口 + 参数>" 执行，结束（无论成败）删除整个运行目录 ——
  不再需要像 Shizuku 通道那样先搬到 /data/local/tmp 再回读校验字节数；
- 新增失败原因 RootUnavailable（选了 root 通道但执行前 su -c id 已不是 uid=0）；
- 通道卡新增「执行身份」一行（「Root（uid 0）已检测到」/「无 root（su 不可用）」），有 root 时首句就写明「无需 Shizuku」；
- 新增 22 例纯 JVM 单测：temproot/TempRootRootChannelTest.kt（通道优先级矩阵 / root 命令构造 / 导出路径与清理 /
  执行器整链 / 判定规则），并给「执行通道」卡补了 2 个断言用例 + 1 张截图。

### 变更

- **root 通道的结论看链路退出码**：执行前 root 已经确认过，拿「有 root」当成功依据会让崩溃的链路显示成功；
  其它通道（Shizuku / 应用内）的判定规则完全不变（执行后 su -c id 必须是 uid=0）；
- 非 root 通道遇到「设备已经有 root」仍然跳过（AlreadyRooted），但日志改为提示「请改用 root 通道，不需要 Shizuku」；
- TempRootVerdict.classify 的 channel 参数放在**末尾且带默认值**，2.6 的位置参数调用一行都不用改。

### 说明

- 内置的 Shizuku APK 与安装器都保留（未 root 的用户仍然需要它），已有 root 的用户完全不会用到它；
- 未实现「内置 Shizuku server（免装 APK 直接用 binder）」：解包结论见 README 里的可行性结论。

## v2.7（2026-11-29）

### 新增

- **分区备份搜索**：备份分段的分区列表支持实时过滤（忽略大小写），显示「当前命中 / 总数」，「全选」只作用于当前过滤结果
- **内置 Shizuku 安装器**：随包携带官方 Shizuku v13.6.0（Apache-2.0，2.5 MB），在「临时 Root」执行通道卡里可直接安装或更新，带版本比较、sha256 校验与「未知来源」权限引导

### 说明

- 内置 APK 保持官方原始字节，未重签名，安装与权限仍由 Shizuku 自己管理
- 分区搜索只影响显示，不改变已勾选集合

## v2.6（2026-11-28）

> 版本号由发布流程统一修改，本段先记录功能。既有 566 例单测全部保持全绿。

### 新增

- **「临时 Root」（可选高级功能，CVE-2026-99491）**：功能页「工具」组新增入口 → 整页
  `ui/screen/TempRootScreen.kt`（走 `PageScaffold`：风险卡 → 设备与兼容性卡 → 操作卡 → 说明卡 → 日志卡），
  新增 `temproot/` 包：
  - `TempRootProfile.kt`：读 `uname -r` / `ro.build.id` / `ro.product.device` / `ro.board.platform` /
    页大小 / ABI，与内置 profile 表比对，给出 `Supported(profile)` / `Unsupported(reason)`。表里三个内核
    release 原样抄自 CVE 仓库（`pyb110-61821` 6.18.21 / `vermeer-515178` 5.15.178 / `pd2505-61258` 6.12.58）；
    先查 arm64 + 4 KiB 页（与 `vuln_precheck.h` 同一套硬条件），再按 release **精确匹配**，最后核机型 / 平台；
  - `TempRootAssets.kt`：把 `assets/temproot/<profileId>/{exp,profile.json}` 导到
    `filesDir/temproot/<profileId>/`，入口 `setExecutable` + 兜底 `chmod 755`；每次都重写，
    并拒绝**全零内容**（panic 重启后 `/data/local/tmp` 会出现同尺寸空文件，exec 会静默失败）；
  - `TempRootRunner.kt`：argv 构造（`--mode=real_cred --profile=… --workdir=…`）、进程执行
    （双线程读流 + 180s 超时强杀）、`su -c id` 结论判定与失败分类（自检拒绝 / shell 域 / 超时 /
    退出码 / 无 root / 起不来 / 已有 root）；
  - `TempRootState.kt`：Idle / Checking / Running / Succeeded / Failed(reason) 状态机，
    Running 期间拒绝重入（同一 boot 只打一发）；失败后可重试，Running 期间不许 reset；
  - 日志：执行输出逐行进页面日志卡（可复制）与 `AppLog`（tag `temproot`），
    格式 `[stdout]` / `[stderr]` / `[app]`。
- **打包的二进制只有一条链路**：`tools/realcred/exp`（2,299,064 字节，ELF64 aarch64 EXEC，
  静态：无 `PT_INTERP`、`readelf -d` 无 `NEEDED`）+ `pyb110-61821-cve99491-profile.json`
  （3,420 字节），合计约 2.3 MB。5.15.178 与 6.12.58 在仓库里只有源码（需要 NDK 自编；`k61821w` 还硬编码
  依赖 `/data/local/tmp/{hold,capdump}`），因此只留在 profile 表里，用于给出精确的「不支持」结论。

### 变更

- **二次确认**：点「开始（需二次确认）」→ 官方 `AppDialog` 逐条列出风险与后果 → 才执行；
  **绝不自动运行**，进页面只做只读的设备事实比对；
- **安全边界**：不支持的机型按钮禁用并显示具体原因；执行前若 `su -c id` 已是 `uid=0` 直接跳过；
  失败只在本页报告，**不参与** `flashBlockReason`（与刷写流程完全解耦）；不采集、不上传任何数据；
- `README.md` / `SECURITY.md` 增加合规说明：可选高级功能、利用公开漏洞 CVE-2026-99491、仅限自有设备、
  含 GPL-2.0-only 的第三方预编译二进制、分发渠道政策风险自负。

### 测试

- 新增纯 JVM 单测 45 例：profile 命中 / 未知内核 / 机型与平台不匹配 / 无二进制 / 页大小 / ABI、
  asset 导出与 chmod（临时目录 + 假 source）、命令构造与 POSIX 转义、状态机流转、失败分类、日志格式；
- 新增截图用例 6 例（不支持态 / 支持态 / 二次确认弹窗 / 中文不支持态），
  产物 `app/build/screenshots/86-temproot-unsupported.png`、`87-temproot-supported.png`、
  `88-temproot-confirm.png`、`89-temproot-zh-unsupported.png`。

### 临时 Root：多机型族 + 外部链路包导入（v2.6 内追加）

#### 新增

- **机型族注册表**：`temproot/TempRootProfile.kt` 重写为数据驱动的
  `Family（pyb110 / vermeer / pd2505 / prague / xring）× 机型代号` 表，每条含内核 build 规则
  （`Exact` 完整串 / `Suffix` 后缀精确匹配）、页大小、ABI、所需入口域（shell / uid 2000）、
  可用链路二进制名、说明与「已知不兼容 build」。匹配结果扩成 `Supported(entry)` /
  `KernelMismatch(expected, actual)` / `DeviceMismatch` / `PageSizeMismatch` / `AbiMismatch` /
  `KnownIncompatibleBuild` / `EmptyKernel`，页面把「当前设备 / 内核 / 匹配到哪一族 / 期望 vs 实际 /
  为什么不行」全部列出来；
  - 六个机型：OnePlus PYB110（6.18.21，完整串）、Redmi K70 `vermeer`（5.15.178，完整串）、
    iQOO 15 `PD2505`（6.12.58，完整串）、REDMI K90 Max `prague` + K Pad 2 `yili`
    （后缀 `-abogki536749445-4k`）、玄戒 O1 `violin` / `jinghu` / `dijun`（后缀 `-abogki553682993-4k`）；
  - XRING 旧 build `-abogki538445360-4k`（OS4.0.0.14 及更早）单独判 `KnownIncompatibleBuild`：
    符号表与 v2 不同，带错地址跑会 panic，不能笼统地说「不支持」。
- **外部链路包导入**（新增 `temproot/TempRootPack.kt`、`TempRootPacks.kt`、`TempRootJson.kt`、
  `TempRootPackAndroid.kt`）：
  - 包格式（`*.dtpack`，本质是 zip）：`pack.json`（family / devices / kernelSuffix / pageSize / abi /
    entry / label / builtAt / ksudVariant）+ `exploit`（ELF64·AArch64）+ 可选 `ksu.ko` / `ksud` /
    `SHA256SUMS`（后两者缺省时页面提示「需自备 ksud / .ko」）；
  - 导入流程：`OpenDocument` 选包 → 拷到缓存（边拷边卡 64 MB）→ 结构校验 → 解到
    `filesDir/temproot/packs/<family>/`（目录 `chmod 700`、可执行文件 `chmod 755`）→
    清单写 SharedPreferences（family / label / size / importedAt / sha256 + 内核后缀与机型）→
    页面列出已导入包并可删除；
  - 校验项：必需文件、`pack.json` 字段（**缺字段容忍**，只有 family / kernelSuffix 必需）、
    ELF 头（magic / ELF64 / little-endian / AArch64）、条目白名单、路径穿越（`..` / 绝对路径 /
    反斜杠 / 子目录）、**符号链接**（自读 zip 中央目录的 external attributes）、单条 / 总计 / 条目数上限、
    `SHA256SUMS` 逐条校验；**只存储与校验，绝不执行任何东西**；
  - 纯 JVM 实现（`java.util.zip` + 自写迷你 JSON），单测不需要 Robolectric。
- **`scripts/build_temproot_pack.sh`**：由本地解压的三份上游仓库生成合规链路包
  （`prague` / `xring`；KSU 变体 kernelsu / sukisu / ksunext / 7kimisu / nova），自动写 `pack.json`
  与 `SHA256SUMS`，固定时间戳（同一输入两次产出 sha256 一致）；**只生成包，不内置到 APK**。
  实测（`--variant kernelsu`）：`temproot-prague-kernelsu.dtpack` **4,865,430 字节**（exploit + ksu.ko + ksud）、
  `temproot-xring-kernelsu.dtpack` **1,023,368 字节**（上游这个变体没有 ksud，包内只有 exploit + ksu.ko，
  页面会提示「需自备 ksud」）；两包合计约 5.6 MB，正是「不内置、改为导入」省下的 APK 体积。

#### 变更

- **运行前复核（第三道门禁）**：`TempRootRunner.execute(entry, source, emit)` 现在接收「链路来源」，
  开头重跑 profile 比对；用导入包时再复核内核后缀仍匹配 `uname -r`、文件还在、exploit 的 sha256 与清单
  一致（被替换 / 系统升级后包作废 → `PackChanged`）；内置包仍走 assets 导出 + 全零内容拒绝；
- **`TempRootProcessHost` 增加 `env` 重载**（默认实现忽略 env，老实现不必改）：导入包的
  `ksu.ko` / `ksud` 通过 `KSU_MODULE` / `KSUD_SRC` 传给二进制（上游默认去读 `/data/local/tmp`，
  普通应用写不进去）；
- `TempRootFailureReason` 追加 `PackMissing` / `PackInvalid` / `PackChanged`；
- 页面新增「链路包」卡（内置包 / 已导入包 / 导入 / 删除 / 使用中 + 缺 ksud·.ko 提示），
  设备卡新增「链路机型族 / 链路 profile / 入口域」三行与「期望 / 实际 / 该族机型」对照；
- 内置资产与 `pyb110-61821` 完全不变（仍是 `exp` + `profile.json`，约 2.3 MB），APK 体积不涨。

#### 测试

- 新增纯 JVM 单测：profile 家族匹配（6 机型各一条 + jinghu/dijun + 已知不兼容 + 页大小 / ABI /
  机型不符 / 后缀必须精确）、链路包结构与校验（结构缺失、非 ELF、ELF32、x86、路径穿越、绝对路径、
  子目录、符号链接、超限、重名、SHA256 不符 / 引用不存在文件、`pack.json` 缺字段容忍）、
  清单持久化（编解码 / 坏条目跳过 / prune / 删除）、readiness、运行前复核 8 种；
  `TempRootRunnerTest` 追加导入包 4 例（缺包 / 被替换 / 正常跑并带 KSU 环境变量 / 外部族误用内置包）；
- 新增截图 3 张：`90-temproot-builtin-pack-ready.png`、`91-temproot-imported-packs.png`、
  `92-temproot-import-rejected.png`；
- 全量单测 **719 例**（原 617 例；其中「多机型族 + 链路包导入」净增 64 例：`TempRootProfileTest` 12→18、
  新增 `TempRootPackTest` 30 例与 `TempRootPacksTest` 21 例、`TempRootRunnerTest` 14→18、
  `TempRootScreenshotTest` 6→9），全绿。

### Shizuku 执行通道（v2.6 内追加）

#### 新增

- **Shizuku 依赖**（`gradle/libs.versions.toml` + `app/build.gradle.kts`）：`dev.rikka.shizuku:api` 与
  `dev.rikka.shizuku:provider` **13.1.5**（Maven Central 上的 latest；两个产物合计约 32 KB）。`api` 的
  `aidl` 以 compile scope 传递依赖进来，不需要再写第三个坐标。
- **`AndroidManifest.xml` 注册 `rikka.shizuku.ShizukuProvider`**（官方写法）：
  `android:authorities="${applicationId}.shizuku"`、`enabled/exported=true`、`multiprocess=false`、
  `android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"` —— 这是 signature|privileged 权限，
  只有 shell / root 身份的 Shizuku 拿得到，等于把导出的 provider 限定给 Shizuku 自己。
- **`temproot/ShizukuBridge.kt`**：
  - `ShizukuStatus` 四态（未安装 / 未运行 / 未授权 / 已授权）+ **纯函数**
    `status(installed, binderAvailable, permissionGranted)`，以及需求签名的
    `status(context, binderAvailable, permissionGranted)`（Context 只用来问 PackageManager「装没装」）；
  - 运行时薄封装：`isBinderAvailable()` / `hasPermission()` / `requestPermission()` /
    `shouldShowRequestRationale()` / `observePermission` / `observeBinder`（异常一律吞成 false）；
  - `newShellProcess(argv, env, workDir)`：**13.1.5 的 `Shizuku.newProcess` 是 `private static`**（`javap` 核对
    未公开），所以调用 `IShizukuService.Stub.asInterface(Shizuku.getBinder()).newProcess(...)` —— 与库内部
    `requireService().newProcess(...)` **逐字节等价**（`onBinderReceived()` 里就是
    `service = IShizukuService.Stub.asInterface(binder)`）；`IRemoteProcess` 用自写的 `ShizukuProcess`
    包成标准 `Process`（映射关系照抄库的 `ShizukuRemoteProcess`），所有失败统一包成 `ShizukuError`。
- **`temproot/TempRootChannel.kt`**：
  - `ExecutionChannel { InApp, Shizuku }`（日志里就是 `通道=Shizuku` / `通道=应用内`）；
  - `TempRootChannelPolicy.decide(profileSupported, shizuku, allowInAppFallback)`：**门禁矩阵纯函数**；
  - `TempRootShellLayout`：远端目录 `/data/local/tmp/devicestool-temproot/<entryId>/`、路径段净化（防穿越）、
    `mkdir -p` / `cat >` / `chmod 755` / `wc -c` / `rm -rf` 命令构造、argv 与 env
    （`KSU_MODULE` / `KSUD_SRC` / `KSU_WORKDIR`）的路径改写；
  - `ShizukuRemotePublisher`：逐个文件「应用进程读字节 → 写进 `sh -c 'cat > 远端路径'` 的 stdin」，
    写完 `wc -c` 回读核对字节数，最后 `chmod 755` 入口；
  - `ShizukuShellHost : TempRootProcessHost`：对 Runner **完全透明**，在真正 spawn 之前完成
    「发布 → 改写 argv/env → 以 shell 身份执行 → 清理远端目录」；
  - `TempRootChannelFactory.create(context, channel)`：按通道注入 host（Shizuku / 应用内）。

#### 变更

- **「临时 Root」页新增「执行通道」卡**（链路包卡与操作卡之间）：显示 Shizuku 四态、`授权 Shizuku`、
  `打开 Shizuku`（未安装时跳应用商店）、`刷新`，以及「仍然尝试应用内执行（几乎必然失败）」勾选；
- **「开始」门禁**：`profile 匹配 && (Shizuku 已授权 || 勾选兜底)`；点「开始」时还会**重新判一次**
  （进页面到此刻 Shizuku 可能被关掉 / 撤销授权）→ 不通过就 `fail(ShizukuUnavailable, 原因)` 并停手，
  **绝不静默回落到应用内执行**（否则等于绕过运行前复核、把失败原因糊成 permission denied）；
- `TempRootFailureReason` 追加 `ShizukuUnavailable`；`TempRootRunner` 构造参数追加
  `channel: ExecutionChannel = InApp` 并在设备事实后打一行 `通道=…`；
- 日志另加「已发布 N 个文件（M 字节）→ /data/local/tmp/…，入口 chmod 755」与「已清理远端目录」。

#### 为什么二进制不能留在应用私有目录（依据）

应用私有目录 `/data/user/0/<pkg>/…` 每一级都是 `<app uid> 0700/0771`，而 Shizuku 起的进程是
**shell（uid 2000）**，连 traverse 权限都没有 → 直接 exec 必然 `Permission denied`；
`/data/local/tmp` 是 `shell:shell 0771` 且可执行，应用进程又能把自己的字节写进 shell 的 **stdin**
（进程间管道不看 SELinux 文件权限），所以「assets → stdin → `cat > /data/local/tmp/…`」是唯一
不依赖 root 的搬运方式；`cp` 走不通（shell 读不到源文件）。

#### 测试

- 新增纯 JVM 单测 **29 例**（`ShizukuBridgeTest` 11 + `TempRootChannelTest` 18）：状态判定矩阵（2×2×2 八组输入 → 四态）、通道门禁矩阵（profile × 状态 × 勾选）、
  远端路径净化与穿越防御、argv / env / workDir 构造、辅助命令的 shell 转义、发布流程
  （含字节数校验失败）、`ShizukuShellHost` 的成功 / 发布失败 / 起不来 / 超时强杀四条路径
  （假 `ShizukuRuntime` + 假 publisher，不需要真机）；
- 新增截图用例 **8 例**（5 个门禁断言 + 3 张截图）：`93-temproot-shizuku-not-installed.png`、`94-temproot-shizuku-denied.png`、
  `95-temproot-shizuku-authorized.png`，同时断言「未授权 → 开始禁用」「勾选兜底 → 开始可用」。

## v2.5（2026-11-28）

### 修复

- **启动图标构图偏心**：`scripts/gen_launcher_icons.py` 原先按「手机 + MI + 扳手」**全部墨迹**的外接框归一化并居中，
  扳手在右下伸出把外接框拉长，于是视觉主体（手机轮廓）被挤到偏左偏上，看起来是歪的。现在改为：
  - **按手机轮廓居中**：对白色像素做「逐行最左 / 逐行最右 / 逐列最上 / 逐列最下」投影，取每条投影里
    **最长的一段连续常值**（= 手机那条直边；扳手是斜的，既没有长直边也不与任何边对齐），四条直边围出手机外框，
    以它的中心对齐画布中心；
  - **先定缩放再居中**：所有墨迹到手机中心的最远半径 ≤ 安全圆半径（66dp 圆）的 0.95；扳手允许溢出手机矩形
    （本来就在右下），但仍在安全圆内，任何形状的遮罩都不会切角；
  - 启发式找不到可靠直边时回退到「墨迹外接框居中」，并在日志里说明；
  - 新增 `--centering-preview` 出「旧居中 / 新居中」并排对比图（含 72dp 圆形遮罩画中画），
    预览见 `app/build/screenshots/icon-centering.png`。
  192px 档实测：手机左右留白 **62 / 62 px**（旧版 54 / 70 px，差 16 px）。
- **OOBE 欢迎页 / 关于页的 logo 还是旧图**：`drawable/ic_about_logo.png` 换成与启动图标同一套构图
  （同款橙色渐变圆角方块 + 居中的白色手机 / MI / 扳手，512×512），欢迎页与关于页共用同一份引用，代码无需改动。

### 变更

- **生成的刷机脚本文件名统一为 `flashing.sh`**：文件名常量、SAF 覆盖写入、日志与提示文案、脚本注释头、
  单测断言、README / 本日志全部同步；旧文件名已从代码、资源与文档里彻底移除（全仓 grep 0 命中）。
- 图标母图入库（`scripts/icon_source.png`，108dp artwork 432×432）：脚本不再依赖外部设计稿，
  同一张母图重跑两次所有输出 sha256 一致。
- 版本号 2.4 → **2.5**（versionCode 10）。

## v2.4（2026-11-28）

### 新增

- **「USB 线刷」支持刷机脚本**（对齐 C-to-C 手机对手机刷机脚本那套能力）：
  - **选择刷机脚本**：选 `.sh` →「执行脚本」以 root 执行并逐行回显；App 生成的脚本（带 `# DevicesTool:line-mode`）
    逐行分派，`fastboot` 行走内置 USB 客户端、其余行走 root shell，某行非 0 退出即停；
  - **生成刷机脚本**：`OpenDocumentTree` 选镜像目录 → 按目标机分区表匹配 `*.img` → 生成 `flashing.sh`
    （跳过 `mi_` / 清数据 / 切换槽位 a·b / 重启 四个选项，外加「目标：本机 dd / 通过 fastboot 的另一台机」）；
    匹配不到分区的镜像不写入，生成后显示保存路径并可一键执行；
  - **脚本日志**面板：生成与执行的输出逐行追加，可清空；
  - 新增纯 JVM 核心 `flash/FlashScript.kt`：`scanImages` / `buildScript` / `scriptFileName` / `parseSlot`，
    以及 SAF document id → 文件系统路径、`fastboot getvar all` 分区表解析。

### 变更

- **「分区刷写」改名为「分区刷写/备份」**：底栏 / 功能页入口（`tab_partition`）、分区页标题
  （`partition_page_title`）、入口副标题（`subtitle_partition`）统一改名，英文为 “Partition flash / backup”；
  USB 线刷页副标题同时补上「也可执行或生成刷机脚本」。
- **备份 zip 里的 `README.txt` 全文中文化**：原始镜像说明、写回方式（本应用「分区刷写/备份」页 / fastboot / dd）、
  每个分区的块设备路径与 MD5、三种校验方法（`md5sum` / Termux / `certutil -hashfile`）、备份时间与设备信息，
  以及「写回错误分区可能无法开机」的警告；`manifest.json` 增加中文说明字段 `note`（key 仍为英文）。
- 版本号 2.3 → **2.4**（versionCode 9）。

### 测试

- 新增纯 JVM 单测：镜像扫描（大小写 / `_a`·`_b` 槽位 / 跳过 `mi_` / 未知分区丢弃 / 真目录扫描）、
  脚本生成（dd 与 fastboot 两种目标 / 清数据 / 切换槽位 / 重启 / mi_ 选项 / 空目录）、文件名与槽位解析、
  SAF 路径映射、line-mode 标记、日志行格式、`getvar all` 解析、shell 转义；
- 更新备份单测：中文 README 的关键要素（原始镜像 / 写回 / 路径与 MD5 / 校验方法 / 时间与设备信息 / 警告）；
- 新增截图用例（zh-rCN）：分区页标题「分区刷写/备份」、USB 线刷页「刷机脚本 + 生成刷机脚本」两张卡
  （空态与生成后两种形态）。

## v2.3（2026-11-28）

### 新增

- **分区备份**（「分区 → 备份」）：root 流式读取分区、边读边打进 zip（不先落盘 img），
  每个分区一个 `<partition>.img` + `manifest.json`（设备代号 / 型号 / Android 版本 / 构建指纹 / ISO 8601 时间 /
  每分区字节数与 MD5 / 来源设备路径 / 应用版本）+ `README.txt`（原始镜像说明、写回方式、MD5 校验方法）；
  - 落盘优先走 root 管道（`mkdir -p /sdcard/DevicesTool/Backups` + `cat > <zip>`），
    失败自动回退到 `getExternalFilesDir("backups")` 并在界面显示实际路径与回退原因；
  - 文件名 `DevicesTool-backup-<yyyyMMdd-HHmmss>.zip`（本地时区）；进度条（未知大小时转不定长）+ 实时速率与已写入字节；
  - 支持取消（destroy 进程 + 删除半成品 zip）。

### 变更

- **「分区」页合并**：刷写与备份用官方 `AppTabRow` / `GlassSegmentedTabRow` 分成「刷写」「备份」两段，
  默认「刷写」（行为与之前一致），两段共用同一份分区列表与已选分区；切换动画完全由官方组件提供。
- **「内核 · Dtbo」页改为「AK3 内核」**：只接受 AnyKernel3 的 `.zip`，选到非 zip 直接提示
  「请选择 AnyKernel3 的 .zip 压缩包，镜像刷写请用分区刷写」；移除该页里 boot / dtbo 的 img 选择与直接写分区逻辑
  （镜像刷写统一走「分区 → 刷写」）；AK3 流程保留并强化：脚本与内核镜像校验、设备代号比对、busybox 探测、
  逐行回传脚本输出、180s 超时、失败分类提示。
- 版本号 2.2 → **2.3**（versionCode 8）。

### 测试

- 新增纯 JVM 单测：流式打包（条目内容与顺序）、manifest 字段齐全、README 内容、文件名格式、MD5、
  进度回调（总量已知 / 未知）、取消后可清理、分区名合法性、`/proc/partitions` 解析、大小 / 速率格式化；
- 新增截图用例：分区页「刷写」段、「备份」段（选中 / 备份中进度 / 完成 / 失败）、AK3 页「只接受 zip」提示。

## v2.2（2026-11-28）

### 修复

- **包名拼写修正**：`com.mahcrui.devicestool` → `com.machrui.devicestool`（修正 h/r 顺序）
  - 注意：包名变化意味着这是一个**新的应用**，无法覆盖安装旧版本，两者可共存；旧版本的设置与查询历史不会迁移，建议卸载旧版后重新配置
- 终端输入行与快闪线刷「目标分区」输入框迁移到 `TextFieldState`，从结构上消除光标丢失一类问题

### 其他

- 清理 39 条编译警告（代码层现为 0）
- 新增 `SECURITY.md`，README 补充第三方代码来源精确清单

## v2.1（2026-11-28）

首个开源版本。

### 功能

- 分区刷写：选择目标分区与镜像后写入，可选刷写后回读校验（需要 Rust 组件，缺失时可跳过）
- 内核刷入：支持 boot / dtbo 镜像直接刷入；支持 AnyKernel3 压缩包（校验脚本必需文件与设备代号，逐行回传脚本输出）
- USB 线刷：通过 USB 连接目标设备，走 fastboot 协议刷写
- 终端：root 与普通模式，常用命令快填，输出同步到应用内日志
- 小米 ROM 查询：匿名与账号登录两种方式，支持 AUTO 后缀补全、包内 OTA 元数据（SDK、安全补丁、指纹、构建时间）、XMS 安装包列表、四条下载线路
- 应用内日志：可调详细程度（关闭 / 错误 / 警告 / 信息 / 调试 / 详细），自动脱敏

### 界面

- MIUIX 0.9.5-rc02，OS4 玻璃界面与 OS3 经典界面双套
- 一镜到底页面转场、动量预测性返回
- 自定义背景：可选系统图片，遮挡强度可调
- 深浅色主题、Monet 取色、界面缩放

### 权限与安全

- 刷写前校验 root 与 Bootloader 状态（读取内核启动参数，可识别被伪装的系统属性）
- 账号密码仅保存在本机，可选 AndroidKeyStore 加密保存
- 日志默认脱敏，不记录密码、令牌等敏感内容

### 已知限制

- 刷写功能需要 root，部分功能需要 Bootloader 已解锁
- 部分机型的「USB 调试（安全设置）」不通过系统设置暴露，因此不提供该开关
- AnyKernel3 脚本需要 busybox 或 Magisk 环境
