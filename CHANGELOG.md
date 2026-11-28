# 更新日志

## v2.6（未发布）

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
