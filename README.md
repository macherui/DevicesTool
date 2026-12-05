# Devices Tool

Android 设备工具集：**分区刷写/备份 / AnyKernel3 内核刷入 / USB（fastboot）刷写（含刷机脚本）/ 终端 / 官方 ROM 查询 / RAM·ROM 厂商识别**；
另有可选的**「临时 Root」**（CVE-2026-99491，多机型族 + 链路包导入，仅限自有设备，见 [SECURITY.md](SECURITY.md)）。
界面用 Kotlin + Jetpack Compose + [MIUIX](https://github.com/compose-miuix-ui/miuix) 构建，遵循 MIUI 设计语言；
刷写引擎是 Rust 写的 `rustflash`，经 `su` 以 root 直接写分区块设备；未打包引擎时自动回退到 `su dd`，功能不受影响。

| 项 | 值 |
|---|---|
| 包名 | `com.machrui.devicestool` |
| 版本 | 2.13（versionCode 18） |
| 系统 | minSdk 24（Android 7.0）· targetSdk 37（Android 17） |
| 界面库 | MIUIX **0.9.5-rc04**（Compose Multiplatform 1.13.0 / Kotlin 2.5.0） |
| 构建 | AGP 9.2.0 · Gradle 9.4.1 · JDK 17 · compileSdk 37.2 |
| 许可 | [GPL-3.0](LICENSE) |

## 功能

### 分区刷写/备份：刷写

- 输入任意分区名（`boot` / `dtbo` / `system` / `init_boot` …）或从探测到的分区列表里直接选；
- 自动读取 `/dev/block/by-name` 得到真实分区表，**输入不在列表里的分区会醒目标红**，避免误刷；
- 所选镜像的**文件名与大小**始终可见；
- 「开始刷写」后弹二次确认，展示目标分区 / 镜像名 / 大小与高风险提示，只有再点「确认刷写」才真正写入；
- **刷写后校验**（开关，默认开启）：写完回读分区与镜像逐块比对，不一致直接报错且不提示重启；
- 刷写过程与失败原因实时输出（本地化文案），成功后右下角出现重启 FAB（非打断式弹窗）。

### 分区刷写/备份：备份（v2.3 新增）

「分区」页用官方分段控件分「刷写」「备份」两段，两段共用同一份分区列表（切换分段不丢已选分区）。

- **root 流式读取，不落盘**：`su -c "dd if=/dev/block/by-name/<name> bs=1M"` 的输出直接喂给 `ZipOutputStream`，
  边读边打包、每块回调进度（已读 / 总字节 + 实时速率）；大分区不会先变成一份 img 再压缩（不吃双份空间）；
- 分区大小先问 `blockdev --getsize64`，失败退回 `/proc/partitions`，都读不到就按「未知」处理（进度条转不定长）；
- 每个选中分区在 zip 里是一个 `<partition>.img`（逐字节原始镜像），打包时用 `MessageDigest` 同步算 MD5；
- `manifest.json`：设备代号 / 型号 / Android 版本 / 构建指纹 / ISO 8601 备份时间 / 每个分区的 name、字节数、MD5、
  来源设备路径 / 应用版本 + 中文说明字段 `note`；`README.txt`（全中文）：说明这是原始镜像、如何用「分区刷写/备份」页写回、
  每个分区的块设备路径与 MD5、三种校验方法（`md5sum` / Termux / `certutil -hashfile`）、备份时间与设备信息、
  以及「写回错误分区可能无法开机」的警告；
- **落盘走 root 管道**：`su -c "mkdir -p /sdcard/DevicesTool/Backups"` + `su -c "cat > <zip>"`，绕开分区存储的限制；
  管道不可用（无 root / 被 SELinux 拦住）时**回退**到 `getExternalFilesDir("backups")`，页面上同时显示
  **实际保存路径**与**回退原因**；
- 文件名 `DevicesTool-backup-<yyyyMMdd-HHmmss>.zip`（本地时区）；完成后显示路径、大小与「复制路径 / 打开所在目录」；
- 备份过程可**取消**：destroy 掉 dd 与 cat 进程并删除半成品 zip。

### AK3 内核（AnyKernel3）

- 独立入口只收 **`.zip`**（系统选择器按 MIME 过滤 zip；选到非 zip 会直接提示
  「请选择 AnyKernel3 的 .zip 压缩包，镜像刷写请用「分区刷写/备份」」）；
- 裸镜像（`boot.img` / `dtbo.img` …）一律走「分区 → 刷写」，本页不再提供 img 选择、也没有直接写分区的逻辑；
- 流程：解压（带 zip slip 防护）→ 校验 `anykernel.sh` 与内核镜像 → 解析脚本 `DEVICE` 与
  `getprop ro.product.device` 比对 → 探测 busybox（Magisk / KernelSU 自带）→ 以 root 执行脚本，
  **逐行回传**输出、超过 180 秒强杀；
- 失败按分类提示：不是 zip / 存在 `..` 越界路径 / 缺 `anykernel.sh` 或 `Image*` / 解压失败 /
  设备不匹配 / 没有 busybox / 脚本非 0 退出 / 超时。

### USB 刷写（C-to-C 线刷）

- 纯 Kotlin 实现的 **fastboot 协议客户端**（USB bulk transfer，不依赖 adb / fastboot 二进制、不需要 PC）：
  工具机作 USB Host，经 OTG / C-to-C 线连目标机的 bootloader，直接 `getvar` / `download` / `flash`；
- 适合「手里只有一台安卓机」时救砖 / 刷分区。终端、ROM 查询、USB 刷写都不需要本机 root。

### 刷机脚本（v2.4 新增）

「USB 线刷」页新增两张卡，把「整包镜像目录 → 一键刷机」这条链路搬进手机：

- **选择刷机脚本**：选一个 `.sh`，点「执行脚本」以 root 执行，stdout / stderr **逐行回显**到页面日志；
  App 自己生成的脚本（带 `# DevicesTool:line-mode` 标记）改为**逐行分派**——`fastboot ...` 走内置 USB
  fastboot 客户端（C-to-C 场景不需要 fastboot 二进制），其它行（`dd` / `mkfs.ext4` / `bootctl` / `reboot`）
  走 root shell，某一行非 0 退出即停；
- **生成刷机脚本**：`OpenDocumentTree` 选一个放 `*.img` 的目录（扫描走 `DocumentFile`，不需要存储权限），
  按**目标机分区表**（优先 `fastboot getvar all`；目标机不在 fastboot 模式时回退本机 `/dev/block/by-name`）
  匹配 `<partition>.img` / `<partition>_a.img` / `<partition>_b.img`，生成 `flashing.sh` 写回该目录
  （`DocumentsContract.createDocument`，失败回退应用外部目录），页面上显示完整保存路径；
- 选项：**跳过 mi_**（默认开）、**清数据**（格式化 userdata，默认关）、**切换槽位**（不切 / a / b）、
  **重启**（默认关）、**目标**（本机 root dd / 通过 fastboot 的另一台机）；
- 匹配不到分区的镜像**一律不写入**；生成后提示保存路径，并可一键「执行刚生成的脚本」；
- 日志面板显示脚本生成与执行的输出，可随时清空。

### 终端

- 内置命令执行面板（`adb` / `fastboot` / `sh`），快捷命令一键填入；
- 固定高度、内部滚动、新输出自动跟随；12sp 等宽字体便于比对刷写输出。

### ROM 查询（含登录与 XMS）

- 输入设备代号或从机型列表选择，一次返回 **Current / Latest / 增量 / 跨版本** 四个节点；
- 每张卡片：设备代号、分支、系统版本、主要版本、安卓版本、包类型、文件名、大小、MD5、四条下载链接
  （各带「复制」「打开」）、可折叠更新日志；
- **SDK 版本 / 安全补丁 / 指纹 / 构建时间**不在官方响应里：对 ROM 包做 4 次 HTTP Range 读取（合计约 6 KB，
  不下载整包）解析 `META-INF/com/android/metadata.pb` 得到；
- **XMS 安装包**区块：目标版本、安装包数量、逐个包的名称与版本号（可复制 / 打开）；
- **小米账号登录**可拿到内测通道与部分跨版本包（passport 登录 + 两步验证 + `serviceToken` 刷新），
  凭据只存在本机（可选 AndroidKeyStore 加密保存），日志全链路打码。

### 日志

- 「设置 → 查看日志」：应用全链路日志（刷写 / 登录 / ROM 查询 / 更新）集中展示，可复制、可清空；
- **自动脱敏**：`password` / `token` / `serviceToken` / `passToken` / `ssecurity` 等键值一律替换成 `<隐藏>`，
  裸的 base64 长串同样打码 —— 日志可以放心贴进 issue；
- 「详细日志」开关可临时切到 Debug 级（请求参数、解码策略），排查完切回 Info。

### 开发者选项

- 需要 root，写入后立即生效：开发者选项总开关、USB 调试、无线调试（`adb_wifi_enabled`）；
- 每项都显示当前值，写入后回读确认；另有「重启 adbd」让改过的 USB 调试开关真正生效。

### 检查更新

- 「设置 → 检查更新」：摘要显示当前版本号，点一下向 GitHub Releases（`macherui/DevicesTool`）查最新正式版；
- **启动时自动静默检查一次**：只有发现新版本才弹更新对话框；已是最新 / 检查失败都不打扰用户（失败只写日志），
  「已是最新版本」与失败原因只在手动点「检查更新」时给；
- 有新版本时展示版本号与 changelog，「下载并安装」把 APK 下到 `cacheDir/updates/`（进度对话框可取消），
  安装走 FileProvider；没有「安装未知应用」权限时先跳到系统开关页；
- 边界都有明确提示：仓库还没有任何 Release（GitHub 404）、网络不可用、该版本没有可下载的 APK。

### RAM/ROM 厂商识别

「功能 → 工具 → RAM/ROM 厂商」：只读探测本机内存（RAM）与闪存（ROM）的厂商节点，取不到就写明原因，**不编造**。

- **多执行域**：同一个节点在不同执行域里能不能读出来并不一样（`/proc/mv` 曾出现应用内 `su -c` 返回 ENOENT、adb shell 能读的情况；2.12 真机验证时应用内 `su -c` 能正常读出）。
  每条命令按 **应用内 `su -c` → Shizuku（shell 域）→ 无线调试（adb shell，shell 域）** 的顺序逐域尝试；
  后两个域只借用已有授权 / 已连接的会话，不弹授权框、不发起配对。每个域的失败原文都进「探测明细」。
- **RAM**：`/proc/mv`（`ls -l` 判存在后依次 `cat` → `sh -c 'cat'` → `dd bs=4096 count=1` → `od -c`，读到了就不再试后面的）
  → `/proc/meminfo` 的 MemTotal 作容量兜底 → `dmesg` 里含 dram / ddr / memory 的行（只作原始证据，不参与厂商判定；
  最多 20 行、每行 200 字符，IPv4 / MAC 一律打码——整段内核日志不进报告、不进诊断）。
- **ROM**：`/sys/block/sda/device/`（先 `ls -l` 把目录里的属性名整份记进诊断，再读 `vendor` / `model` / `rev` / `fwrev` /
  `serial` / `inquiry`）→ 先 `ls -l /sys/class/mmc_host`：目录不存在（或为空）就只留这一条「该机型无 mmc_host」，
  不再逐个属性试通配；存在才读 mmc 节点（`name` / `manfid` / `fwrev` / `serial` / `date`，
  只记录、不并入 ROM 字段：分不清是板载 eMMC 还是外插 TF 卡）→ `/proc/emmc` →
  `/sys/block/sda/size`（扇区数 × 512）与 `blockdev --getsize64 /dev/block/sda`。
- **兼容 D:/U: 单行文本**：`D: <代码> <容量GB>` / `U: <代码> <容量GB> <型号> <固件>`（实测样本
  `D: 0x06 12` / `U: 0x0198 512 THGJFJT2T85BAT0C 0300`）；多余空格、缺字段、未知行都容错，非法代码保留原值但不解析。
- **厂商代码映射表（数据驱动：`Map<器件类型, Map<代码, 条目>>`，每条都带出处）**：
  实测条目 —— DRAM `0x01` → 三星 Samsung（Redmi K50 实测）、DRAM `0x06` → 力晶半导体 Powerchip（13 Pro 与 15 Ultra 实测）、
  UFS `0x0198` → 东芝 Kioxia（13 Pro 实测）、UFS `0x01ad` → 海力士 SK hynix（15 Ultra 实测）、
  UFS `0x01ce` → 三星 Samsung（Redmi K50 实测）；
  公开资料条目（标注「公开资料（未在本机验证）」并附来源 URL）—— UFS `0x012c` → 镁光 Micron、UFS `0x0145` → 闪迪/西部数据 SanDisk/WD
  （Linux 内核 `include/ufs/ufs_quirks.h` 的 `UFS_VENDOR_MICRON` / `UFS_VENDOR_WDC`），
  以及 eMMC MID `0x03` / `0x11` / `0x13` / `0x15` / `0x45` / `0x88` / `0x9b` / `0xd6` / `0xfe`（EDK2 `mMmcManufacturers[]`；
  仅供对照：本应用只记录 mmc 原文、不参与识别）。
- **型号前缀兜底**：代码不在表里时按型号前缀推断（`KLUE/KLUC/KLUB/KLU/KM8/SEC` → 三星、`HN8/H8H/HN` → 海力士、
  `THG/TH58/TC58` → 东芝 Kioxia、`MT` → 镁光、`SDINF/SDIN/WD` → 闪迪/西部数据、`YMTC/YM` → 长江存储、`FNS` → 江波龙），
  页面与诊断都标注「按型号前缀推断」，诊断里写明「代码 0xXX 未知，按型号前缀推断为 X」；**与代码表冲突时以代码表为准**。
  DRAM 只有代码、没有型号，无法按前缀推断：拿不到可靠的 DRAM 厂商 ID 公开表，就只保留实测条目，
  诊断里提示「若显示未知厂商，请把诊断信息发回以便补充」。前缀也认不出时显示 `未知厂商 (0xXX)` 并保留原值。
- 页面与诊断里的代码只给规范化写法（补到偶数位：`0x06` / `0x0198`），原文不同时另起一行标「原值」，不用 `=` 并列。
- **容量两种口径都标**：精确字节数同时给出 GB（10^9）与 GiB（2^30）；文本里给的 GB 数值不替它选口径，两种换算都列出来。
  ROM 的 `U:` 行给的是**标称**容量（如 512 GB），块设备的**实际**字节数（`/sys/block/sda/size` 或 `blockdev --getsize64`，
  如 509.3 GB）另起一行并各注来源。
- **绝不写入**：全部命令只读，绝不向 `/proc/mv` 写入任何东西（未知驱动）。
- **页面（结果前置）**：顶部「刷新」→ RAM → ROM 两张结果卡（厂商 / 代码 / 容量 / 型号 / 固件，一进页面就看得到）→
  「数据来源（N 个）」/「原始内容（N 段，可复制）」/「探测明细（N 条：每个试过的路径 × 执行域，是否存在、是否可读、
  错误原文、前 200 字符、备注）」三块**默认收起**、点标题行展开（展开后内容与原来一字不差）+
  底部「复制诊断信息」（不含序列号与整段内核日志）；主页设备信息卡在两个厂商名都拿不到时整行不显示。

### 临时 Root → 提权工作台（v2.9，结构对齐月虹提权助手）

页面已从「一张长表」改成**工作台**：顶部选模式，下面**只显示当前模式的控件**。

| 模式 | 执行身份 | 前置条件（不满足时页面给具体原因） |
|---|---|---|
| 已 root | `su -c`（uid 0） | 设备已 root |
| 无线调试 | adb over TLS（uid 2000） | Android 11（API 30）及以上 |
| Shizuku | binder 借 shell 域 | Shizuku 已安装 / 运行 / 本应用已授权 |
| 外部载荷包 | root 或 Shizuku | 载荷库非空 + 至少一个身份 |

每个模式的卡里依次是：**前置条件检查结果**（内核范围 / 系统版本 / ABI / 页大小 / 需要的东西，
逐项「期望 vs 实际」）→ 设备与链路匹配 → 操作按钮 → 日志。风险卡与合规说明保留在顶部，可折叠。

#### 载荷库（`temproot/payload/`）

- **内置 115 个 KSuRoot 载荷**（v2.10，Apache-2.0，`assets/temproot/payloads/libksu_*.so`，
  逐条 sha256 见 `assets/temproot/payloads.json`，许可证全文 `LICENSES/KSuRoot-Apache-2.0.txt`）：
  内置载荷**不需要导入**就能参与匹配，页面显示「内置 N 个 / 导入 M 个」。
  GhostKey（上游无正式许可证）与 DirtyFrag VR / DFRoot（GPL-2.0）**没有**被复制进来。
  你也可以继续在应用内导入自己的 `.dtpack`。
- **命名规则**（对齐月虹 `assistant/src/main/jniLibs/arm64-v8a/` 的 118 个 `libksu_*`，本项目内置其中可索引的 115 个）：
  `libksu_<vendor>_<device>_<kernelHint>[_<tag>].so`，`kernelHint` 可为 `any` / `6657` /
  `k66118-android15` / `a15` / `-abogki553682993-4k`；`tag` 用于同名消歧
  （同一 `pixel7` 有两份 `any` 载荷 `b0d4` / `e3df`）。
- **匹配**：ABI → `ro.product.device` → `uname -r`，三层判据，结论是
  `Matched` / `DeviceMismatch` / `KernelMismatch` / `AbiMismatch` / `NoPayload`，
  不匹配时页面给出「期望 / 实际」。
- **装载方式**（照参考实现的实测结论，不是猜的）：

  | 载荷 | ELF `e_type` | 调用方式 |
  |---|---|---|
  | `libksu_*`（115 个） | `3`（ET_DYN 共享对象） | `LD_PRELOAD=<payload> /system/bin/id`，经 `sh -c` 以 shell / root 身份执行 |
  | `libdfroot.so` / `libbootstrap.so` | `2`（ET_EXEC） | 拷到可写目录 `setExecutable` 后 `ProcessBuilder` 直接 exec |

  依据：`bundled_payloads.json` 里每条 `command` 都是 `LD_PRELOAD=<payload> /system/bin/id`；
  `StellarShellController.kt` 的 `STELLAR_PAYLOAD_DESTINATION = /data/local/tmp/preload.so` 与
  `cat > … && chmod 0755 …`；`PrivilegeEscalator.kt` 的 `Stellar.newProcess(["sh","-c",cmd])`；
  `DirtyFragVrRunner.java` 的 `stageBinary()` + `ProcessBuilder(bin…)`。
- **打包自己的载荷**：`scripts/build_payload_pack.sh --source <上游 jniLibs 目录> --out dist/x.dtpack`
  （产出 `payloads.json` + 平铺 `.so` + `SHA256SUMS`；只打包，不内置）。
- **许可证**：月虹根许可 MPL-2.0，但 GhostKey 上游无正式许可证、DirtyFrag VR / DFRoot 是 GPL-2.0、
  GhostLock / KSuRoot 是 Apache-2.0。因此本仓库**只**内置 KSuRoot（Apache-2.0）的 `libksu_*` 载荷，
  **不复制** GhostKey 与 DFRoot 系的任何文件，也不复制月虹的任何 `.c` / `.kt` 源码；
  导入包的来源与许可证责任仍由用户承担（见 [NOTICE.md](NOTICE.md) 与 [SECURITY.md](SECURITY.md)）。

### 临时 Root（v2.6 新增，可选高级功能 · 支持链路包导入）

- 功能页「工具」组新增入口；**默认不执行**，每次都要点「开始」并二次确认；
- **多机型族注册表**：按 `uname -r` 做**完整串或后缀精确匹配**（预编译二进制是按内核 build 精确适配的，
  上游脚本 build 不符直接 `exit 32`），再核机型代号 / 4 KiB 页 / arm64；不匹配就显示具体原因并**禁用按钮**，
  页面同时列出「当前设备 / 内核 / 匹配到哪一族 / 期望 vs 实际」；
- **三族链路全部改为导入（v2.13）**：APK 里**不再内置任何链路二进制**。pyb110（OnePlus PYB110 / 6.18.21）的
  `tools/realcred/exp`（2,299,064 字节，静态 aarch64，**GPL-2.0-only**）+ 它的 `profile.json`（3,420 字节）
  已从 `assets/temproot/pyb110-61821/` 删除，与 prague / xring 一样改为**外部链路包导入**
  （既避免 APK 涨到 25 MB+，也避免把 GPL-2.0-only 的二进制打进 GPL-3.0 的 APK，见 [NOTICE.md](NOTICE.md)）；
- **链路包（`.dtpack`，本质是 zip）**：`OpenDocument` 选包 → 校验结构（必需 `pack.json` / `exploit`，
  `exploit` 必须是 ELF64·AArch64，包 ≤ 64 MB）→ 解到 `filesDir/temproot/packs/<family>/`
  （目录 `chmod 700`、可执行文件 `chmod 755`）→ 清单记进 SharedPreferences
  （family / label / size / importedAt / sha256），页面列出已导入包并可删除；
  **解压做路径穿越与符号链接防护，导入只做存储与校验，不执行任何东西**；
- **三道门禁**：profile 匹配 → 二次确认 → 运行前复核（重跑一遍 profile 比对；用导入包时还要复核
  内核后缀仍与 `uname -r` 匹配、文件还在、exploit 的 sha256 没变）；
- 执行输出逐行进页面日志卡（可复制）与 `AppLog`（tag `temproot`），180 秒超时强杀；
  结束后以 `su -c id` 是否 `uid=0` 出结论；**失败不接任何刷写流程**（不参与 `flashBlockReason`）；
- **不采集、不上传任何数据**；仅在自有设备上使用，见 [SECURITY.md](SECURITY.md)。

**支持的族与机型**（每一条都来自上游仓库原文，不是猜的）：

| 族 | 机型（`ro.product.device`） | 内核 `uname -r` | 入口 | 链路来源 |
|---|---|---|---|---|
| `pyb110` | OnePlus PYB110 | `6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k`（完整串） | shell（uid 2000） | **导入链路包**（RealCred · 包内 `exploit` + `profile.json`） |
| `vermeer` | Redmi K70 `vermeer` | `5.15.178-android13-8-00021-g6f2f96be86b9-ab13729987`（完整串） | shell | 上游只有源码，本应用不提供 |
| `pd2505` | iQOO 15 `PD2505` | `6.12.58-android16-6-gdf8d34cadbf7-abogki584560711-4k`（完整串） | shell | 上游只有源码，本应用不提供 |
| `prague` | REDMI K90 Max `prague`（2604FRK1EC）/ REDMI K Pad 2 `yili`（26048RP6AC） | 后缀 `-abogki536749445-4k` | shell | **导入链路包**（JANUS-KSU） |
| `xring` | 玄戒 O1：`violin`（25053RP5CC，Pad 7S Pro 12.5）/ `jinghu`（Pad 7 Ultra）/ `dijun`（15S Pro） | 后缀 `-abogki553682993-4k`（OS4.0.5.0 起） | shell | **导入链路包**（XRING-KSU） |

> XRING 更早的 build（`-abogki538445360-4k`，OS4.0.0.14 及更早）符号表完全不同，带着错地址跑会 panic，
> 页面会把它判成「已知不兼容」，而不是笼统的「不支持」。

- **执行力与限制**：三条链路的入口**全部**在 **shell 域（uid 2000）**，普通应用进程没有 `/dev/uhid` / tracefs
  授权，应用内执行通常会停在「需要 shell 域」；页面会写清这条限制，并把失败卡在哪一步讲明白；
- **链路包自己生成**：`scripts/build_temproot_pack.sh --family pyb110|prague|xring [--variant kernelsu|sukisu|ksunext|7kimisu|nova]`
  从本地解压的上游仓库打包（**只生成包，不内置到 APK**）。包来自应用外部，
  **导入前后都请自行校验来源**，见 [SECURITY.md](SECURITY.md)。

- **执行通道（v2.7.x：root 优先，不需要 Shizuku）**：设备上**已经有 root** 时完全不需要 Shizuku。通道卡会
  自动探测 `su`（复用 `flash/` 的 root 探测，判据是 `su -c id` 是否为 uid=0），命中就走 **Root 通道**：
  链路二进制直接导出到 `filesDir/temproot/run/<entryId>/` —— **不用**搬去 `/data/local/tmp`（root 无视应用私有
  目录的权限位），`chmod 755` 后以 `su -c "<env 前缀 + 入口 + 参数>"` 运行（uid 0，权限高于 shell），
  **结束后无论成败都删掉运行目录**。优先级：profile 匹配 → 有 root 走 Root → Shizuku 已授权走 Shizuku →
  都没有则提示安装 / 授权 Shizuku，或勾选兜底走应用内（几乎必然失败）。实现见
  `temproot/TempRootChannel.kt`（`ExecutionChannel.Root` / `RootShellCommand` / `RootShellHost` /
  `TempRootRootLayout`）与 `TempRootChannelPolicy.decide(rootAvailable = …)`；
- **执行通道（Shizuku，v2.6 内追加）**：三族链路入口都在 shell 域（uid 2000），应用进程没有 `/dev/uhid` /
  tracefs 授权，所以页面新增「执行通道」卡：装了 Shizuku 并授权后，链路二进制由 Shizuku **以 shell 身份**执行；
  未授权时「开始」禁用（可勾选「仍然尝试应用内执行（几乎必然失败）」强行尝试）。
  实现见 `temproot/ShizukuBridge.kt` + `temproot/TempRootChannel.kt`：入口先发布到
  `/data/local/tmp/devicestool-temproot/<entryId>/`（`shell:shell 0771`，shell 可读可执行；应用私有目录
  shell 读不到），`chmod 755` 后执行，结束（无论成败）`rm -rf` 清理；
- **Shizuku 依赖**：`dev.rikka.shizuku:api` + `dev.rikka.shizuku:provider` **13.1.5**（合计约 32 KB），
  清单里注册 `rikka.shizuku.ShizukuProvider`（`authorities=${applicationId}.shizuku`，
  权限 `android.permission.INTERACT_ACROSS_USERS_FULL`，只有 shell / root 身份的 Shizuku 调得进来）。
- **不再内置 Shizuku 安装器（v2.8 删除）**：v2.7 曾把官方 manager v13.6.0 的 APK
  （2,571,773 字节，sha256 `6e273ab0…b7b790f`）打进 `assets/shizuku/` 并给「安装 / 更新」按钮。
  v2.8 把这份资产、`temproot/ShizukuInstaller.kt`、`res/xml/file_paths.xml` 里的 `cache/shizuku/`、
  相关文案与单测**全部删除**。**Shizuku 通道本身保留**：设备上已经装了 Shizuku 并授权，通道卡照旧
  检测并走它的 binder，只是本应用不再提供安装动作；没装时页面只给一句提示，不再引导到内置安装包。

### 无线调试（v2.8，免装 Shizuku）

「临时 Root」的执行通道卡里多了第三个选项：**无线调试（免装 Shizuku）**。思路与官方 Shizuku 的「无线调试」
完全相同 —— 内置一个 adb 客户端，用 `adb pair`（TLS + SPAKE2）配对，再用 `adb connect` 连本机 adbd，
拿到 **uid 2000（shell 域）** 的 shell 流。区别在于：**这套流程不依赖 Shizuku 的 binder 或 manager 包**，
所以本应用自己就能做完。

**用法（不需要电脑，全部在手机上）**

1. 设置 → 开发者选项 → **无线调试**（打开开关）；
2. 点「无线调试」进入子页 → **使用配对码配对设备** → 弹出「IP 地址和端口」+ 6 位配对码；
3. 回到本页「执行通道」卡 → 无线调试区块：把浮层上的 **配对 IP:端口** 填进去 → 点「配对」；
4. 这时只发一条**通知**（前台服务，形如「输入配对码以完成配对」）：下拉通知栏点它回到本页 →
   自动弹出配对码输入框 → 填 6 位码 → 「配对」；
   *（通知被系统关掉时，卡片里的「输入配对码」按钮效果相同；通知里还有「取消」动作）*
5. 配对成功后回到无线调试子页看**连接端口**（形如 `192.168.1.5:37xxx`）→ 填进「连接 IP:端口」→ 点「连接」；
6. 连接成功后区块里会显示 `id` 的实际输出（`uid=2000(shell) …`）作为证明，此时「开始」可用，
   链路会走无线调试通道执行。

> **为什么配对码要经过通知（v2.8 改法）**：系统的「使用配对码配对设备」是一张**系统浮层**，
> 浮层一关配对端口就没了。点「配对」就地弹输入框会把浮层挤到后台，用户抄完码回来端口已经关闭。
> 所以照 Shizuku 的做法：点「配对」只发通知（前台服务 + 通知），让浮层继续留着；用户抄完码点通知
> 回到本应用才弹输入框。实现见 `adbwireless/WirelessPairingService.kt`（前台服务 + 通知）与
> `adbwireless/WirelessPairingPrompt.kt`（纯逻辑状态机，单测覆盖）；权限只用
> `POST_NOTIFICATIONS` + `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_CONNECTED_DEVICE`。
> 前台服务被新系统拒绝 / 通知被关掉时自动退化为「普通通知 + 页面里的『输入配对码』按钮」。
>
> **自动发现（mDNS）已删除**：不再扫描 `_adb-tls-pairing._tcp` / `_adb-tls-connect._tcp`，
> 配对端口与连接端口**一律手填**（`WirelessAdbMdns.kt` 与其用例、两个「自动发现」按钮、相关文案一并删除）。

**结论（第一阶段的 5 个问题）**

| 问题 | 结论 |
|---|---|
| `dev.rikka.shizuku:adb` 有没有发布到 Maven Central？ | **没有**。Maven Central 上 `dev/rikka/shizuku/` 只有 `aidl/ api/ provider/ shared/` 四个 artifact；adb 客户端在 Shizuku 的 `manager/` 模块里（`moe.shizuku.manager.adb`），不在任何公开坐标中，只能 vendor |
| 配对协议怎么实现？ | TLS 1.3 客户端认证（自签证书）→ 口令 = 6 位配对码 ‖ `exporter("adb-label\0", 64B)` → SPAKE2（curve25519）→ HKDF-SHA256 → AES-128-GCM 加密的 PeerInfo 交换。SPAKE2/AEAD 在 native `libadb.so` 里，TLS exporter 来自平台 conscrypt 的隐藏 API |
| 配对后怎么开 shell？ | `A_CNXN host::` → 设备回 `A_STLS` → 本端回 `A_STLS` 并在**同一连接**上做 TLS 握手（客户端证书 = adb 公钥）→ 设备回 `A_CNXN`（横幅带 `features`）→ `A_OPEN "shell,v2,raw:<cmd>"`，按 `STDOUT/STDERR/EXIT` 分包读回退出码 |
| 非 root、非 Shizuku 的普通应用真的可行吗？ | **可行**，前提是 Android 11+。应用只需要 `INTERNET`（连 127.0.0.1）；adbd 的 shell 服务对"已认证的主机"一视同仁，不看对端是不是本机应用；SELinux 不需要额外授权（进程是 adbd fork 出来的 shell 域）。真正的限制有三个：① 必须 Android 11+（TLS exporter + 无线调试都是 11 起）；② pairing 端口只在配对弹窗打开时存在（所以要抢时间或先开弹窗）；③ 依赖一个未公开 API（`Conscrypt#exportKeyingMaterial`），未来 Android 版本可能变更 |
| 体积代价 | `libadb.so` 只留 arm64-v8a / armeabi-v7a 两个 ABI，合计 **153,416 B**（arm64 90,792 / armv7 62,624；x86 109,948 + x86_64 138,088 = 248,036 B 已从仓库删除，`abiFilters` 本来就不打包它们）；新增 Kotlin 代码 3,144 行（另有 892 行单测）、无新增第三方依赖（自签证书用自写 DER，省掉 BouncyCastle 的约 8 MB）；`conscrypt-stub.jar` 1,294 B 只在编译期存在 |

**边界与取舍**（详见 [SECURITY.md](SECURITY.md)）：配对码不落盘、日志脱敏；host/port 只在内存；
真正拨号永远是 `127.0.0.1`（数据不出设备）；adb 私钥用 AndroidKeyStore 加密后持久化（否则每次都要重新配对）。

### 外观：主题与自定义背景

- 亮 / 暗 / 跟随系统；MIUIX `ThemeColorSpec.Spec2025` + Monet 取色，可切换 Tonal / Vivid / Expressive /
  **CMF（Spec 2026）** 四种调色板风格；
- **自定义背景**：选一张本地图片铺满整屏（配合玻璃材质与 scrim 蒙层），解码失败 / 权限失效自动回退；
- OS2 / OS3 的米兔背景碎形效果（`BgEffect*`）；
- 所有文案走 `values` / `values-zh-rCN` 双份字符串资源（中 / 英）。

### 动效：一镜到底与预测性返回

- **一镜到底转场**：从功能页的入口行点进去，页面从那一行的矩形连续长成整页
  （`SeamlessNavigation` + `FeatureWindow`），带缩放 / 圆角 / 模糊的中间态；
- **预测性返回**：返回手势跟随手指位移，松手前即可看到上一页（`MomentumPredictiveBack`）；
- OS4 玻璃材质（`GlassTopAppBar` / `GlassNavigationBar` / `GlassDialog`）与 OS3 回退分支自动切换，
  Robolectric 等无 runtime shader 的环境自动走 OS3。

## 截图

> 全部由 `app/src/test/java/com/machrui/devicestool/ui/ScreenshotTest.kt` 在 JVM 上真实渲染导出
> （Robolectric + Compose，无需真机，也不含任何真机信息）：
> `./gradlew :app:testDebugUnitTest --tests "*ScreenshotTest"`，产物在 `app/build/screenshots/`。

| 主页（设备信息 / root 状态） | 功能页（刷写 / 工具入口） |
|---|---|
| ![主页](docs/screenshots/02-home-granted.png) | ![功能页](docs/screenshots/15-features.png) |

| 分区刷写 | 设置（主题 / 调色板） |
|---|---|
| ![分区刷写](docs/screenshots/11-partition-picker.png) | ![设置](docs/screenshots/05-settings.png) |

| 终端 | 关于 |
|---|---|
| ![终端](docs/screenshots/12-terminal.png) | ![关于](docs/screenshots/10-about-screen.webp) |

## 构建

### 构建要求

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | **17** | AGP 9 要求；系统 JDK 过新（如 25）请单独装 17 并指向它 |
| Android SDK | compileSdk **37**（minor 2）、build-tools 36.0.0 / 37.0.0 | `platforms;android-37.2` 需用 sdkmanager 安装 |
| Gradle | **9.4.1** | 用仓库自带的 `gradlew`（wrapper），勿依赖系统 Gradle |
| AGP | **9.2.0** | 见 `gradle/libs.versions.toml` |
| Kotlin | 2.5.0 | 外部 KGP（`android.builtInKotlin=false`）；rc04 依赖 kotlin-stdlib 2.5.0 |
| MIUIX | **0.9.5-rc04** | `miuix-ui` / `preference` / `icons-symbol` / `blur` / `material` / `glass`（rc03 起 `miuix-icons` 与 `miuix-glass-icons` 已移除，图标统一走 `miuix-icons-symbol`） |
| 测试 JDK | **21+**（默认 25） | 单元测试与截图测试需要：MIUIX 字节码目标是 Java 21，JDK 17 加载不了 |
| Rust（可选） | stable + 3 个 Android target | 只有要重新交叉编译 `rustflash` 时才需要 |

### 构建命令

```bash
cd DevicesTool
export JAVA_HOME=/path/to/jdk-17          # Windows 写法示例：E:/path/to/jdk-17
export ANDROID_SDK_ROOT=/path/to/android-sdk

./gradlew :app:assembleDebug            # Debug APK
./gradlew :app:assembleRelease          # Release APK（R8 + 资源裁剪）
./gradlew :app:testDebugUnitTest        # 单元测试 + Robolectric 截图测试
```

如果 `local.properties` 不存在，复制模板后改一行；也可以只设 `ANDROID_SDK_ROOT`，
由 `scripts/build.sh` 自动生成该文件（**`local.properties` 永远不进版本库**）：

```bash
cp local.properties.example local.properties
```

**测试用的 JDK 大版本**默认 25，机器上只有 21 时不必改文件：

```bash
./gradlew :app:testDebugUnitTest -PtestJdk=21
```

若 Gradle 探测不到 JDK 21+，在**用户级** `~/.gradle/gradle.properties`（不进仓库）里指路：

```properties
org.gradle.java.installations.paths=/path/to/jdk-25
```

### 产物

APK 文件名由 `app/build.gradle.kts` 的 `androidComponents.onVariants` 固定为
`DevicesTool-<versionName>-<buildType>.apk`：

| 变体 | 路径 |
|---|---|
| release | `app/build/outputs/apk/release/DevicesTool-2.13-release.apk` |
| debug | `app/build/outputs/apk/debug/DevicesTool-2.13-debug.apk` |

### 可选：构建 Rust 刷写引擎

```bash
bash build_rust.sh        # 交叉编译 arm64-v8a / armeabi-v7a / x86_64 → app/src/main/assets/rustflash/<abi>/
```

不跑这一步也能构建：应用检测不到 `assets/rustflash/<abi>/rustflash` 时自动用 `su dd` 刷写，
只是少了「刷写后逐块校验」的加速路径。引擎源码在 [`rust-flash/`](rust-flash/)，与主工程同为 GPL-3.0。

### 脚本

| 脚本 | 作用 |
|---|---|
| `scripts/env.sh` | 统一导出 `JAVA_HOME` / `ANDROID_SDK_ROOT` / `GRADLE_USER_HOME` 等；**已设置的变量不会被覆盖** |
| `scripts/setup_toolchain.sh` | 一键安装隔离工具链（JDK 17 / SDK / NDK / Rust），幂等 |
| `scripts/build.sh` | 生成 `local.properties` → 构建 Rust 引擎 → Gradle 打包 |
| `scripts/deploy.sh` | `adb wait-for-device` + 安装 + 可选启动 / 跟随日志 |
| `scripts/gen_launcher_icons.py` | 由母图生成各密度启动图标位图 + 欢迎/关于页 512px logo；按**手机轮廓**居中（Pillow） |
| `scripts/build_temproot_pack.sh` | 由本地解压的上游仓库生成「临时 Root」外部链路包（`dist/temproot/*.dtpack`，含 `pack.json` + `SHA256SUMS`）；**只生成包，不内置到 APK** |
| `build_rust.sh` | 单独交叉编译 `rustflash` |

> `setup_toolchain.sh` 目前面向 **Windows + Git Bash**（下载 Windows 版 JDK / cmdline-tools）；
> macOS / Linux 上请自备 JDK 17 与 Android SDK，`export` 后直接跑 `./gradlew` 即可。

## root、刷写风险与免责声明

**刷写本身是高风险操作**，请先读完这一段：

1. **需要 root**（`su`）才能写本机分区；终端、ROM 查询、USB 刷写不需要。
2. **需要解锁 Bootloader**，解锁会清空数据、可能失去保修，部分机型会触发熔断（TEE / 指纹 / 支付）。
3. **写错分区或用错镜像可能直接把设备变砖**。本应用会做分区名比对、二次确认与刷写后校验，
   但这些只能降低误操作概率，**不能**保证设备一定安全。
4. 请在**备用机**上试用；先在有官方 fastboot 包、能救回来的机型上练习。
5. 本软件按 GPL-3.0「**无任何担保**」提供，作者不对数据丢失、设备损坏或保修失效承担责任。
   继续使用即表示你理解并自担风险。
6. ROM 查询依赖小米官方接口，接口随时可能变动；请遵守接口与账号的使用条款，不要高频请求。
7. **「临时 Root」是可选的漏洞利用功能**（CVE-2026-99491）：仅限自有设备，可能造成内核 panic /
   重启 / 系统不稳定；成功后是临时 root，重启失效；失败与刷写流程完全解耦。它包含 GPL-2.0-only 的
   第三方预编译二进制，分发渠道政策与合规风险由分发者自负。详见 [SECURITY.md](SECURITY.md)。

## 致谢

| 项目 | 用途 | 协议 |
|---|---|---|
| [compose-miuix-ui/miuix](https://github.com/compose-miuix-ui/miuix) | MIUIX 组件与玻璃材质（`miuix-glass` / `miuix-material`） | Apache-2.0 |
| [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)（`backdrop`） | 液态玻璃背景采样 | Apache-2.0 |
| [YuKongA/Updater-KMP](https://github.com/YuKongA/Updater-KMP) | **源码移植来源**：`romquery/` 下 8 个文件逐段移植（ROM 查询 / 登录 / 更新链路 / 机型库），见下方「第三方代码来源」 | **上游许可证未核实，以其仓库为准** |
| [zyl6932/HyperMusicCover](https://github.com/zyl6932/HyperMusicCover) | **源码移植来源**：`ui/welcome/WelcomeScreen.kt`（欢迎页版式）；另：OS4 玻璃界面范式与页面结构参考 | **上游许可证未核实，以其仓库为准** |
| [ColdP/HyperChanger](https://github.com/ColdP/HyperChanger) | **源码移植来源**：`ui/util/SeamlessNavigation.kt`、`ui/util/MomentumPredictiveBack.kt` | **AGPL-3.0-or-later**（文件头原文；全文见 `LICENSES/AGPL-3.0.txt`） |
| [ReChronoRain/HyperCeiler](https://github.com/ReChronoRain/HyperCeiler) | **源码移植来源**：`ui/welcome/GlowPainter.kt`、`res/drawable/welcome_next.xml`、`res/drawable/welcome_next_arrow.xml`；另：开发者选项 / 系统属性读写思路参考 | **AGPL-3.0**（文件头原文；全文见 `LICENSES/AGPL-3.0.txt`） |
| [HuanCheng65/Oolong](https://github.com/HuanCheng65/Oolong) | **源码移植来源**：`ui/welcome/Condense.kt`（凝聚动画）；`WelcomeScreen.kt` 的入场时序也来自其 landing 页 | **GPL-3.0**（文件头原文） |
| [HyperNavBar](https://github.com/HyperNavBar/HyperNavBar) | OS2/OS3 背景碎形效果（经 HyperMusicCover 适配） | Apache-2.0 |
| [tiann/KernelSU](https://github.com/tiann/KernelSU) | MIUIX 交互实践（日志跟随、非打断式重启入口） | GPL-3.0 |
| [libxzr/HorizonKernelFlasher](https://github.com/libxzr/HorizonKernelFlasher) | 刷写流程与分区处理参考 | GPL-3.0 |
| [osm0sis/AnyKernel3](https://github.com/osm0sis/AnyKernel3) | AnyKernel3 内核包格式 | 见上游仓库 |
| [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku) | **二进制来源**：`jniLibs/*/libadb.so` 从官方 v13.6.0 APK 原样提取；**v2.8 起不再内置该 APK**（见下） | Apache-2.0 |
| [hmascs/KSuRoot](https://github.com/hmascs/KSuRoot/) | **二进制来源（v2.10）**：`assets/temproot/payloads/libksu_*.so`，115 个 / 16,062,884 B，字节未修改，逐条 sha256 见 `assets/temproot/payloads.json`；上游 `LICENSES/Apache-2.0.txt` 全文转载为 `LICENSES/KSuRoot-Apache-2.0.txt` | Apache-2.0 |

> **本仓库确实包含上表若干项目的源码级衍生代码**（逐文件清单见下一节）：HyperNavBar / MIUIX（Apache-2.0）、
> HyperCeiler（**AGPL-3.0**）、HyperChanger（**AGPL-3.0-or-later**）、Oolong（**GPL-3.0**）、HyperMusicCover 与
> Updater-KMP（上游许可证未核实，以其仓库为准）。KernelSU / HorizonKernelFlasher / AnyKernel3 等条目才是纯思路参考，
> 本仓库不含其源码。
> **二进制**：`jniLibs/*/libadb.so` 从 Shizuku manager v13.6.0 的官方 APK 里原样提取
> （Apache-2.0，未修改，sha256 见 [SECURITY.md](SECURITY.md)）。**该 APK 本身在 v2.8 已从仓库删除**
> —— 不再内置安装器，只保留提取出来的 native 库。
> `app/src/main/java/com/machrui/devicestool/ui/component/miuix/effect/` 下的 OS2/OS3 背景碎形
> 效果衍生自 HyperNavBar 与 MIUIX（均为 Apache-2.0），经 HyperMusicCover 适配；这些文件头部保留
> 原协议的 Apache-2.0 声明（`SPDX-License-Identifier: Apache-2.0`）。
> **Updater-KMP**：`romquery/` 下 8 个文件（RomApi / RomCrypto / RomDeviceInfo / RomDevices / RomLoginApi /
> RomOtaMeta / RomPassport / RomXms）的注释写明「逐段移植 / 逐条来自 YuKongA/Updater-KMP」，属于**移植 / 衍生代码**，
> 不是「只参考思路」。该仓库未发布 Maven 坐标，本工程没有把它作为依赖；**其许可证本次未能核实，以其仓库为准**。

## 第三方代码来源（精确清单）

本仓库中**确实包含衍生代码**的逐文件清单如下；许可证一栏以**文件头原文**为准，不按目录笼统归类：

| 文件 | 来源 | 许可证（文件头原文） | 说明 |
|---|---|---|---|
| `ui/component/miuix/effect/`（7 个文件） | HyperNavBar → HyperMusicCover → 本项目 | **Apache-2.0**（`SPDX-License-Identifier: Apache-2.0`） | OS2/OS3 背景碎形着色器（AGSL） |
| `ui/welcome/GlowPainter.kt` | ReChronoRain/HyperCeiler（`library/provision/.../renderengine/GlowPainter.java`） | **AGPL-3.0** | 欢迎页流动光效；文件头写明「Values are the original ones」，改动仅包名与 `R` 导入 |
| `res/raw/glow.glsl` | 文件自身无许可证头；由 `GlowPainter.kt` 读取 | 随 `GlowPainter.kt`（AGPL-3.0）一并移植 | 着色器源码本体，上游出处文件内未注明 |
| `res/drawable/welcome_next.xml` | HyperCeiler（`library/provision/.../drawable/provision_next_lite.xml`） | **AGPL-3.0** | 文件头写明 **Unchanged**；欢迎页圆形入口按钮 |
| `res/drawable/welcome_next_arrow.xml` | HyperCeiler | **AGPL-3.0** | 文件头保留完整 AGPL 声明（Copyright (C) 2023-2026 HyperCeiler Contributions） |
| `ui/welcome/Condense.kt` | HuanCheng65/Oolong（`app/src/main/java/oolong/client/ui/widgets/compose/Condense.kt`） | **GPL-3.0** | 凝聚（入场）动画；改动见文件头 |
| `ui/welcome/WelcomeScreen.kt` | zyl6932/HyperMusicCover（`app/src/main/java/com/os4/musiccover/ui/welcome/WelcomeScreen.kt`） | 上游许可证未核实，以其仓库为准 | 文件头原文：网格来自 HyperCeiler provision 页、入场时序来自 Oolong landing 页 |
| `ui/screen/OobeScreen.kt` | 本项目自有（包一层主题底色 + 接 `WelcomeScreen`） | GPL-3.0（本项目） | 文件头注明动效来源为 HyperCeiler provision 页与 Oolong landing 页 |
| `ui/util/SeamlessNavigation.kt` | ColdP/HyperChanger 1.2.2（`SharedViewTransitions.kt` + `SeamlessCard.kt`） | **AGPL-3.0-or-later** | 一镜到底转场，逐段移植后按本项目结构改写 |
| `ui/util/MomentumPredictiveBack.kt` | ColdP/HyperChanger（`btm.m.liquidglass.MomentumPredictiveBack`） | 文件头未写许可证；上游 HyperChanger 为 **AGPL-3.0-or-later** | 动量预测性返回 |
| `romquery/RomApi.kt`、`RomCrypto.kt`、`RomDeviceInfo.kt`、`RomDevices.kt`、`RomLoginApi.kt`、`RomOtaMeta.kt`、`RomPassport.kt`、`RomXms.kt` | YuKongA/Updater-KMP | **上游许可证未核实，以其仓库为准** | 8 个文件的注释写明「逐段移植 / 逐条来自」上游 |
| `app/src/main/assets/temproot/payloads/libksu_*.so` | KSuRoot（hmascs，Apache-2.0） | 115 个 ARM64 载荷（ET_DYN），**从上游 `assistant/src/main/jniLibs/arm64-v8a/` 原样复制、未修改**（复制时逐个核对 sha256，清单 `assets/temproot/payloads.json`）；只收 `libksu_*` 前缀，GhostKey / DirtyFrag 系一律不收 |
| `app/src/main/jniLibs/*/libadb.so` | Shizuku（Rikka，Apache-2.0）/ AOSP `system/core/adb` | SPAKE2 配对所需的原生库，**从 Shizuku v13.6.0 官方 APK 里原样提取、未修改**（提取时逐字节核对 sha256，见 [SECURITY.md](SECURITY.md)；该 APK 自 v2.8 起不再随仓库分发）；Kotlin 侧的配对 / shell 通道按 AOSP adb 协议自行实现，不含 Shizuku 的 Kotlin 源码 |

如果你认为上述某一处与上游许可证不符，请开 issue 指出，我们会**立即调整或移除**。

## 许可证

本项目（含 `rust-flash/` Rust 引擎）以 **GNU General Public License v3.0** 发布，全文见 [LICENSE](LICENSE)。

- 可自由使用、修改、再分发，但**衍生作品必须以同一协议开源**并提供源码；
- 分发二进制时须附带许可证与源码获取方式；
- 第三方依赖保留各自协议：MIUIX / backdrop / AndroidX 为 Apache-2.0（与 GPL-3.0 兼容，见上表），
  其中任何 GPL-3.0 组件的修改同样需要开源。

## 文档

- [docs/toolchain.md](docs/toolchain.md) —— 工具链目录、构建流程、刷写实现原理、二次确认交互、常见问题
- [docs/miuix-0.9.5-migration.md](docs/miuix-0.9.5-migration.md) —— MIUIX 0.9.5 升级的破坏性变更与迁移记录
- [CONTRIBUTING.md](CONTRIBUTING.md) —— 提 issue / 代码风格 / PR 前必须跑的命令
- [SECURITY.md](SECURITY.md) —— 安全问题的上报方式、已知设计取舍（root、凭据存储、AnyKernel3 脚本执行）
