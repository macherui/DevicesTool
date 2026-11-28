# Devices Tool 构建工具链与刷写实现说明

本文档说明本地构建工具链的目录结构、构建流程、部署方式，以及分区刷写的实现原理与二次确认交互。

---

## 一、工具链目录结构

工具链与项目**相互独立**：工具链（体积大、可重建）放在工作区顶层，项目仓库保持干净、不提交任何 SDK/NDK 产物。

```
<workspace>/                          ← 工作区根目录（位置任意，脚本按自身位置推导）
├── toolchain/                        ← 本地构建工具链（约 6 GB，不入版本库）
│   ├── jdk-17/                       Temurin JDK 17.0.20.1（AGP 9 要求 JDK 17）
│   ├── android-sdk/
│   │   ├── cmdline-tools/latest/     sdkmanager / avdmanager / apkanalyzer 等
│   │   ├── platform-tools/           adb、fastboot
│   │   ├── platforms/android-37.0/   Android 17 平台（AGP 自动补装）
│   │   ├── build-tools/36.0.0/       aapt2、d8、apksigner、zipalign
│   │   ├── ndk/27.2.12479018/        NDK r27 LTS，供交叉编译使用
│   │   └── licenses/                 已接受的 SDK 许可
│   ├── rustup/                       Rust 工具链本体（隔离，不影响系统）
│   ├── cargo/                        cargo / rustup / 依赖缓存
│   ├── gradle-home/                  Gradle 缓存与依赖（隔离）
│   └── downloads/                    安装包缓存
│
├── dist/                             ← 打包产物（APK / 截图，不入版本库）
└── DevicesTool/                      ← 项目仓库（仅源码，可入库）
    ├── scripts/
    │   ├── env.sh                    统一导出工具链环境变量（自动推导 TOOLCHAIN_ROOT）
    │   ├── setup_toolchain.sh        一键安装上述工具链
    │   ├── build.sh                  一键构建：Rust 引擎 → APK
    │   ├── deploy.sh                 安装 APK 到设备（adb）
    │   └── gen_launcher_icons.py     生成各密度启动图标位图（Pillow）
    ├── docs/toolchain.md             本文档
    ├── build_rust.sh                 单独构建 rustflash（三个 ABI）
    ├── rust-flash/                   Rust 刷写引擎源码
    ├── gradle/、gradlew               Gradle Wrapper（Gradle 9.4.1）
    ├── app/                          Android 应用模块
    │   └── src/main/
    │       ├── java/com/machrui/devicestool/
    │       ├── res/
    │       └── assets/rustflash/<abi>/rustflash   ← 构建产物注入点
    └── local.properties              由 build.sh 自动生成（sdk.dir），不入版本库
```

> `scripts/env.sh` 会依据自身位置自动推导工具链根目录，因此**整体移动工作区后无需修改任何脚本**。

### 关键版本

| 组件 | 版本 | 说明 |
|---|---|---|
| Gradle | 9.4.1 | AGP 9 要求；wrapper 分发包已缓存在 `toolchain/gradle-home` |
| AGP | 9.2.0 | 9.3+ 均要求 Gradle ≥ 9.6，而 Gradle 分发包回源 GitHub Release（本机实测 ~40 KB/s），故停留在 9.2.0 |
| Kotlin | **2.4.21** | 必须 ≥ 2.4.x：MIUIX 0.9.5-beta02 依赖 kotlin-stdlib 2.4.21（元数据 2.4.0） |
| JDK | 17.0.20.1 | AGP 9 最低要求 |
| Android Platform | android-37.2 | API 37.2：Compose 1.13 要求依赖方编译版本 ≥ 37.1，故 `compileSdkMinor = 2` |
| Build-Tools | 36.0.0 / 37.0.0 | AGP 会按自身需要选用 |
| NDK | 27.2.12479018 | r27 LTS |
| Rust | stable (1.99.0) | 三个 Android target |
| MIUIX | **0.9.5-beta02** | UI 库（含 `miuix-material` / `miuix-glass` 两个新模块） |
| Compose Multiplatform | 1.13.0-rc01 | MIUIX 0.9.5-beta02 的运行时要求 |
| androidx.compose | 1.13.0 | 仅截图测试用（ui-test-junit4 / ui-test-manifest） |
| androidx core-ktx | 1.19.1 | — |
| androidx activity-compose | 1.13.0 | — |
| androidx lifecycle | 2.11.1 | viewmodel-compose / runtime-compose |
| androidx documentfile | 1.1.0 | 分区镜像选择（SAF） |
| kyant0 backdrop | 2.0.1 | 玻璃弹窗采样（RebootDialog 等） |
| Robolectric | 4.18.1 | 截图测试（JVM 端渲染） |

### 两个必需的 Gradle 开关

`gradle.properties` 中有两行**不能删**的配置，原因是 AGP 9 的默认行为与本项目依赖冲突：

```properties
# 外部 Kotlin 插件与 AGP 9 的新 DSL 不兼容（KGP 会直接报错并给出该绕过方案）
android.newDsl=false
# 关闭 AGP 9 内置 Kotlin —— 内置版本固定为 AGP 自带的 2.2.10，
# 无法读取 MIUIX 0.9.5-beta02 所需的 Kotlin 2.4.0 元数据
android.builtInKotlin=false
```

**为什么必须这样配**：

1. AGP 9 默认启用「内置 Kotlin」，版本锁定为 AGP 自带的 **2.2.10**；
2. MIUIX 0.9.5-beta02 依赖 `kotlin-stdlib 2.4.21`，其类元数据版本为 **2.4.0**；
3. 2.2.x 编译器最多只能读到元数据 2.3.0 → 全量 stdlib 引用解析失败；
4. 症状是数百条 `Class '...' was compiled with an incompatible version of Kotlin` 与 `Unresolved reference 'firstOrNull' / 'use' / 'copyTo'`（其实是 stdlib 读不了，而非代码写错）；
5. 解法是把 Kotlin 升到 2.4.21，而外部 KGP 又与 AGP 9 新 DSL 不兼容，故两个开关都要关。

> 注意属性名就是 `android.newDsl`，**没有** `.enable` 后缀——写错会静默不生效。


---

## 二、构建流程

### 2.1 首次准备（安装工具链）

```bash
cd DevicesTool
bash scripts/setup_toolchain.sh
```

脚本按序执行 5 步，且**幂等**（已安装的步骤自动跳过）：

1. **JDK 17** — 从清华 Adoptium 镜像下载并解压到 `toolchain/jdk-17`
2. **Android cmdline-tools** — 从 `dl.google.com` 下载并解压到 `android-sdk/cmdline-tools/latest`
3. **SDK 组件** — 接受许可后安装 `platform-tools`、`platforms;android-37.*`、`build-tools`、`ndk;27.2.12479018`
   - 版本号采用**动态探测**：若首选包不存在，自动回退到 `sdkmanager --list` 中该前缀的最高版本
4. **Rust** — 用 `rustup-init.exe` 以 `--no-modify-path` 安装到工具链目录内（完全不污染系统）
5. **cargo-ndk + Android targets** — `aarch64-linux-android`、`armv7-linux-androideabi`、`x86_64-linux-android`

> **踩坑记录**：Windows schannel 对部分域名会因证书吊销检查失败而中断（`CRYPT_E_NO_REVOCATION_CHECK`），因此 `env.sh` 统一定义 `CURL_OPTS="--ssl-no-revoke --retry 3"`。

### 2.2 日常构建

```bash
source scripts/env.sh          # 载入工具链环境
bash scripts/build.sh          # Debug APK
bash scripts/build.sh release  # Release APK
bash scripts/build.sh debug --skip-rust   # 跳过 Rust 引擎（仅 dd 回退）
```

`build.sh` 的四个阶段：

1. **前置检查** — 校验 JDK 与 SDK platform 是否就绪，缺失时给出明确指引
2. **生成 `local.properties`** — 写入 `sdk.dir`（把 `/c/...` 转换为 `C:/...`），供 Gradle 定位 SDK
3. **构建 Rust 引擎** — 调用 `build_rust.sh`，为三个 ABI 交叉编译，产物落到 `app/src/main/assets/rustflash/<abi>/rustflash`
4. **打包 APK** — `./gradlew :app:assembleDebug|Release`，产物在 `app/build/outputs/apk/<variant>/`

### 2.3 Rust 引擎交叉编译

```bash
bash build_rust.sh
```

- 使用 `cargo ndk -t <target> -o app/src/main/assets/rustflash build --release`
- cargo-ndk 会把产物放到 `<outDir>/<abi>/`，因此 `-o` 直接指向 `assets/rustflash`，天然形成 `assets/rustflash/<abi>/rustflash` 结构
- `Cargo.toml` 已开启 `opt-level = "z"`、`lto = true`、`strip = true`，最小化二进制体积

### 2.4 部署

```bash
bash scripts/deploy.sh                  # 安装 Debug APK
bash scripts/deploy.sh release --launch # 安装 Release 并启动
bash scripts/deploy.sh debug --logcat   # 安装、启动并跟随日志
```

`deploy.sh` 通过 `adb wait-for-device` 等待设备、`adb install -r -t` 覆盖安装。

> **不需要手动 push rustflash**：引擎随 APK 的 `assets` 分发，应用首次刷写时会自动导出到 `/data/local/tmp` 并 `chmod 755`。

---

## 三、刷写分区的实现方式

### 3.1 为什么应用进程本身不能刷写

Android 应用进程既非 root，也无法向块设备写入。因此刷写**必须借助 `su` 以 root 身份执行外部命令**，而不能走 JNI（JNI 仍在应用进程内，权限不变）。项目因此采用**外部可执行文件 + su** 的架构。

### 3.2 双模式引擎

```
分区刷写请求
    │
    ├─ 1. 拷贝镜像：content:// Uri → 应用 cacheDir（应用进程可读，root 也可读）
    │
    ├─ 2. 优先尝试 Rust 引擎 rustflash：
    │       su -c "cp <appFiles>/rustflash /data/local/tmp/rustflash &&
    │              chmod 755 /data/local/tmp/rustflash &&
    │              /data/local/tmp/rustflash flash '<分区>' '<镜像路径>'"
    │       └─ 退出码 0 → 成功返回
    │
    └─ 3. 引擎缺失或失败 → 回退 dd：
            su -c "dd if='<镜像路径>' of=/dev/block/by-name/<分区> bs=4096"
```

**关键设计点**

- **为什么要先 `cp` 到 `/data/local/tmp`**：Android 10+ 起，应用私有目录（`/data/data/<pkg>/files`）受 W^X 限制，其中的文件不可执行。先拷贝到 `/data/local/tmp` 再执行是规避该限制的标准做法。
- **双模式的意义**：Rust 引擎未随包提供（例如未执行 `build_rust.sh`）时，应用依然可用——自动降级为 `dd`，保证开箱可用。
- **shell 参数转义**：分区名与路径一律经单引号转义（`'` → `'\''`），避免路径含空格或特殊字符导致命令解析错误，同时消除命令注入风险。
- **分区来源**：`su -c "ls -1 /dev/block/by-name"` 读取符号链接名，得到真实分区列表；UI 用它做选择与**安全校验**（输入的分区不在列表中时高亮警告）。

### 3.3 Rust 引擎的两个子命令

| 命令 | 行为 |
|---|---|
| `rustflash flash <partition> <image>` | 以 1 MiB 块循环把镜像写入 `/dev/block/by-name/<partition>`，写完 `flush` + `sync_all` 落盘 |
| `rustflash verify <partition> <image>` | **只读**逐块比对分区内容与镜像是否一致；短读会循环补齐，块不一致即报错并非零退出 |

> `verify` 绝不做任何写入——这一点在实现中被特别保证（以只读方式 `File::open` 打开分区）。

### 3.4 刷写后校验

应用默认开启「刷写后校验」（可在界面关闭），流程如下：

```
flash 成功
    │
    └─ 若开启校验且引擎可用：
           su -c "/data/local/tmp/rustflash verify '<分区>' '<镜像>'"
              │
              ├─ 退出码 0 → 日志追加 "--- verify ---" 与比对结果 → 提示重启
              └─ 非 0   → 抛 FlashException(VERIFY_FAILED)
                          → UI 红字提示「校验失败：分区内容与镜像不一致」
                          → 不弹出重启对话框（避免把可疑的写入当成成功）
```

**为什么重要**：闪存写入存在静默失败的可能（分区不可写、容量不足、传输中断）。仅凭 `flash` 的退出码无法确认数据真的落盘正确，回读比对是唯一可靠手段。

**何时跳过**：回退到 `dd` 方案时无法校验，此时日志会明确写出 `(no engine — verification skipped)`，不会假装校验过。

---

## 四、二次确认的交互逻辑与触发条件

### 4.1 为什么需要二次确认

刷写分区是不可逆的高风险操作：分区名写错或镜像张冠李戴，都可能让设备无法开机。因此**第一次点击只表达意图，第二次确认才真正执行**。

### 4.2 触发条件

点击「开始刷写」按钮后**不会立即刷写**，而是弹出确认对话框。该按钮的可用条件（三者同时满足，也正是 `requestFlash()` 的前置校验）：

1. **当前没有进行中的刷写任务**（`running == false`）
2. **已选择镜像**（`uri != null`）
3. **分区名非空**（`partition.isNotBlank()`）

条件不满足时按钮为 `disabled` 状态，因此对话框一旦弹出，上述条件必然成立。

覆盖三个入口：**分区刷写**、**内核 boot**、**dtbo**——它们共用同一个 `requestFlash(partition, uri, imageInfo)`。

### 4.3 状态与数据流

```kotlin
// 非 null 即表示存在待确认的刷写请求
var pendingConfirm by remember { mutableStateOf<PendingFlash?>(null) }

data class PendingFlash(
    val partition: String,
    val uri: Uri,
    val imageInfo: ImageInfo?,
)
```

```
用户点击「开始刷写」
        │
        ▼
requestFlash(partition, uri, info)   ← 校验三条件，不满足直接 return
        │
        ▼
pendingConfirm = PendingFlash(...)   ← 状态置位，弹出 ConfirmFlashDialog
        │
        ├── 点击「取消」 ────┐
        ├── 点击对话框外部 ──┤→ pendingConfirm = null（丢弃本次操作，不产生任何副作用）
        └── 按系统返回键 ────┘   （三者都由 OverlayDialog 的 onDismissRequest = onCancel 统一处理）
        │
        └── 点击「确认刷写」
                │
                ▼
        pendingConfirm = null        ← 先清空，避免重复触发
                │
                ▼
        viewModel.flashImageToPartition(partition, uri)
                │
                ▼
        Preparing → Flashing → Done
        （此期间「正在刷写」进度对话框出现且不可关闭）
```

### 4.4 对话框展示内容

| 项目 | 内容 | 目的 |
|---|---|---|
| 标题 | 确认刷写 | 明确这是二次确认步骤 |
| 目标分区 | `目标分区：boot` | 让用户核对最易出错的一项 |
| 镜像 | `boot.img · 96.0 MB` | 通过文件名+大小，避免选错文件 |
| 警告 | 高风险的红色提示文案 | 明确后果，提醒备份 |
| 按钮 | `取消` / `确认刷写` | 取消在左、确认在右；确认按钮为主色强调 |

### 4.5 防重复触发（三重保护）

1. **UI 层**：确认时立即 `pendingConfirm = null`，对话框消失，无法二次点击
2. **按钮层**：`running` 为真时所有「开始刷写」按钮进入 `disabled`，且确认对话框不再可能被构造
3. **ViewModel 层**：`flashImageToPartition()` 入口再做一次 `if (_flashState.value.step.isRunning()) return`，即使被异常调用也不会并发刷写

---

## 五、常见问题

**Q：Gradle 报 `PKIX path building failed: unable to find valid certification path`？**
JDK 自带 `cacerts` 可能不包含当前网络环境（企业代理 / 沙箱出口）的根证书。`scripts/env.sh` 已默认追加

```bash
JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStoreType=WINDOWS-ROOT"
```

让所有 JVM 改用 Windows 系统根证书库。若你的环境无此问题，可注释掉 `env.sh` 中对应片段。

**Q：curl 报 `CRYPT_E_NO_REVOCATION_CHECK`？**
Windows schannel 的证书吊销检查在部分域名会失败。`env.sh` 统一定义了 `CURL_OPTS="--ssl-no-revoke --retry 3"`，所有下载函数都已使用。

**Q：构建时提示找不到 platform `android-37`？**
API 37 采用**次要版本**命名，实际包名为 `android-37.0 / 37.1 / 37.2`。`setup_toolchain.sh` 会自动安装可用的最高次要版本（当前为 `37.2`）。

**Q：`sdkmanager` 报 `Failed to find package`？**
检查包名是否带次要版本号；用 `sdkmanager --list` 确认实际可用包名。

**Q：构建报 `Cannot add extension with name 'kotlin', as there is an extension already registered with that name`？**
AGP 9 起**内置 Kotlin 支持**（`android.builtInKotlin` 默认 `true`，AGP 自带 `kotlin-gradle-plugin`）。再应用 `org.jetbrains.kotlin.android` 会重复注册 `kotlin` 扩展而失败。
正确做法：**不应用 Kotlin Android 插件**，只应用 `com.android.application` + `org.jetbrains.kotlin.plugin.compose`。本项目已按此配置。

**Q：`cargo-ndk` 安装失败（`link.exe` 报错）？**
主机缺少 MSVC 链接器时 `cargo install cargo-ndk` 会失败——**这不影响本项目构建**。`build_rust.sh` 已改为直接调用 NDK 的 clang 作为链接器（`CARGO_TARGET_<TRIPLE>_LINKER`），引擎零依赖，无需 cargo-ndk。

**Q：不想装 NDK（省 2.5 GB）？**
可以不装 NDK 并跳过 Rust 引擎：`bash scripts/build.sh debug --skip-rust`，应用会自动使用 `dd` 回退方案。

**Q：`su` 弹窗没出现，刷写直接失败？**
确认设备已 root 且授权管理器中本应用为「允许」。应用启动时会做 root 检测，未授权会进入引导界面。

**Q：如何确认 Rust 引擎产物架构正确？**
```bash
for abi in arm64-v8a armeabi-v7a x86_64; do
  printf "%-12s " "$abi"; od -An -tx1 -j18 -N2 "app/src/main/assets/rustflash/$abi/rustflash"
done
# 期望：arm64-v8a -> b7 00 (AArch64)  armeabi-v7a -> 28 00 (ARM)  x86_64 -> 3e 00 (x86-64)
```

