# MIUIX 0.9.4 → 0.9.5-beta02 迁移记录

> 上游仓库：<https://github.com/compose-miuix-ui/miuix>
> 目标版本：`v0.9.5-beta02`（2026-11-20 发布）
> 本文记录**这次升级改了哪些地方、为什么改、还有哪些新能力可以继续用**。

## 一、版本矩阵

| 组件 | 迁移前 | 迁移后 | 说明 |
|---|---|---|---|
| MIUIX | 0.9.4 | **0.9.5-beta02** | `miuix = "0.9.5-beta02"` |
| Compose Multiplatform | 1.12 系 | **1.13.0-rc01** | 由 MIUIX 传递依赖锁定；0.9.5 用了 `computedStateOf` / `CapturedAnimatedVisibility` 等 1.13 API |
| Kotlin | 2.4.20 | **2.4.21** | MIUIX 0.9.5-beta02 的 `kotlin-stdlib` 为 2.4.21 |
| androidx.compose（仅测试） | 1.12.0 | **1.13.0** | 截图测试的 `ui-test-junit4` / `ui-test-manifest` |
| compileSdk | 37.0 | **37.2** | Compose 1.13 要求依赖方编译版本 ≥ 37.1，故 `compileSdkMinor = 2` |

依赖清单（`gradle/libs.versions.toml`）新增两个模块：

```toml
miuix-material = { group = "top.yukonga.miuix.kmp", name = "miuix-material-android", version.ref = "miuix" }
miuix-glass    = { group = "top.yukonga.miuix.kmp", name = "miuix-glass-android",    version.ref = "miuix" }
```

## 二、破坏性变更与处理

### 1. `miuix-shader` 被 `miuix-material` 取代

0.9.5-beta01 起 `miuix-shader` 模块被移除，`RuntimeShader` / `RenderEffect` / 设备倾斜传感器整体搬进
`top.yukonga.miuix.kmp.material`。

| 旧导入（0.9.4） | 新导入（0.9.5） | 文件 |
|---|---|---|
| `blur.RuntimeShader`、`blur.asBrush` | `material.RuntimeShader`、`material.asBrush` | `ui/component/miuix/effect/BgEffectPainter.kt` |
| `shader.isRuntimeShaderSupported` | `material.isRuntimeShaderSupported` | `ui/component/miuix/effect/BgEffectBackground.kt` |
| `blur.isRuntimeShaderSupported` | `material.isRuntimeShaderSupported` | `ui/component/liquid/Lens.kt` |
| `shader.isRenderEffectSupported` | `material.isRenderEffectSupported` | `ui/util/BlurExt.kt` |

> `isRenderEffectSupported()`（API 31+，RenderEffect 链）与 `isRuntimeShaderSupported()`（API 33+，AGSL）
> 语义不同，迁移时不要互换：`rememberBlurBackdrop` 用的是前者，AGSL shader 用后者。

### 2. `miuix-blur` 的 `highlight` 光效栈被移除

`Highlight` / `HighlightStyle` / `BloomStroke` / `LightPosition` / `LightSource` 全部删除，
`Modifier.drawBackdrop(..., highlight = { ... })` 的参数也一并移除，改为
`miuix-material` 的 `EdgeStroke` + `Modifier.edgeStroke(shape, stroke, alpha)`。

`ui/component/FloatingBottomBar.kt` 的迁移是逐项对位替换：

| 旧 API | 新 API |
|---|---|
| `Highlight(width, alpha, style)` | `EdgeStroke(width, bevel, color, primary, secondary, peak)` |
| `BloomStroke(color, innerBlurRadius, primaryLight, secondaryLight, dualPeak)` | `EdgeStroke.color` / `.bevel` / `.primary` / `.secondary` / `peak = EdgePeak.Dual` |
| `LightSource(LightPosition(x, y, z), color, intensity)` | `EdgeLightSource(x, y, z, color, intensity)` |
| `drawBackdrop(highlight = { h.copy(alpha = a) })` | `.drawBackdrop(...).edgeStroke(shape, stroke, alpha = a)` |

重力方向光（`rememberGravityRotatedHighlight`）保留原逻辑，改为返回 `EdgeStroke`：旋转的是
`EdgeStroke.primary` 的 x/y，`LIGHT_REF_X/Y = 0.5/0.7` 与上游 `EdgeStroke` 光参考点一致。

### 3. `Backdrop.drawBackdrop` 的 `downscaleFactor` 由 `Int` 改为 `Float`

自定义 `Backdrop` 实现需要跟着改签名（`ui/component/liquid/CombinedBackdrop.kt`）。
`BackdropEffectScope.downscaleFactor` 同步变为 `Float`，`Lens.kt` 里的
`downscaleFactor.coerceAtLeast(1).toFloat()` 简化为 `coerceAtLeast(1f)`。

### 4. `ScrollBar` 重构（本项目未受影响）

0.9.5 把 `ScrollBar` 改成零重组 `Modifier.Node`，`rememberScrollBarAdapter` 只保留
`(scrollState: ScrollableState, reverseLayout: Boolean = false)` 一个重载。
本应用没有直接使用 `ScrollBar`，无需改动；将来要用请走 `Modifier.verticalScrollBar(...)`。

### 5. `miuix-window` 的 `MiuixWindowProperties` 变化（本项目未受影响）

桌面端专用，Android-only 项目不涉及。

## 三、采纳的新能力

1. **`GlassTopAppBar`（miuix-glass）** —— `ui/component/HyperPage.kt`
   所有页面共用的顶栏骨架改为官方玻璃顶栏：`progressiveBlur = true` 渐进模糊、大标题折叠、
   按钮材质浮动过渡、玻璃描边；内容层用 `Modifier.layerBackdrop(backdrop)` 记录采样源。
   原先手写的 `GlassTopBar.kt`（kyant backdrop + 自定义 AGSL alpha mask）已删除。
2. **`GlassIconButton`** —— 顶栏导航/动作按钮改为玻璃按钮，自动继承顶栏的材质、尺寸与描边
   （`AboutScreen` / `FastbootScreen` / `MainScreen` 的重启入口）。
3. **`EdgeStroke`（miuix-material）** —— 悬浮底栏的高光描边，见上文第 2 条。
4. **调色板风格（`ThemePaletteStyle`）** —— 设置页新增「柔和 / 鲜艳 / 表现力 / CMF」四档；
   `CMF` 是 0.9.5 新增的 Material Color Matcher 风格，内部自动使用 **Spec 2026** 色彩规范
   （`AppSettings.paletteStyle` → `ui/theme/Theme.kt`）。

## 四、暂未采纳（可供后续迭代）

| 能力 | 说明 | 建议 |
|---|---|---|
| `GlassDialog` / `GlassBottomSheet` | OS4 玻璃对话框与底部弹层 | 需要宿主 `Miuix Scaffold`；重启/确认弹窗可逐步替换 |
| `GlassTextField` / `TextFieldState` | 新版状态化输入框 | 现有两处 `TextField(value:)` 已废弃（仅告警）；状态持有者若改为 `TextFieldState` 可顺带迁移 |
| `GlassNavigationBar` / `GlassTabRow` | 官方玻璃底栏 / 标签行 | 本项目的悬浮底栏有拖拽选中与液态透镜，功能强于官方组件，暂不替换 |
| `MiuixIcons.Glass`（miuix-glass-icons） | 玻璃图标集 | 换图标会整体改变视觉，按设计决定再引入 |
| `Modifier.verticalScrollBar` | 零重组滚动条 | 需要时再挂到 `HyperPage` 的滚动容器 |
| `miuix-nav` / `miuix-window` | 导航 / 桌面窗口 | Android-only 项目暂不需要 |

## 五、验证

```bash
cd DevicesTool
export JAVA_HOME="<workspace>/toolchain/jdk-17"
export ANDROID_SDK_ROOT="<workspace>/toolchain/android-sdk"
export GRADLE_USER_HOME="<workspace>/toolchain/gradle-home"

./gradlew :app:compileDebugKotlin   # 编译
./gradlew :app:assembleDebug        # Debug APK（含 37.2 资源链接）
./gradlew :app:assembleRelease      # Release APK（R8 裁剪）
./gradlew :app:testDebugUnitTest --tests 'com.machrui.devicestool.ui.ScreenshotTest'
# 截图产物：app/build/screenshots/*.png
```

## 六、同期依赖更新（与 MIUIX 无关，但一并升级）

| 依赖 | 迁移前 | 迁移后 |
|---|---|---|
| androidx core-ktx | 1.16.0 | **1.19.1** |
| androidx lifecycle（viewmodel/runtime-compose） | 2.9.1 | **2.11.1** |
| androidx documentfile | 1.0.1 | **1.1.0** |
| kyant0 backdrop | 2.0.0 | **2.0.1** |
| Robolectric（截图测试） | 4.17 | **4.18.1** |
| androidx.activity-compose | 1.13.0 | 1.13.0（已是最新稳定版） |
| androidx.test.ext:junit | 1.3.0 | 1.3.0（已是最新稳定版） |

**AGP / Gradle 没有升级**：AGP 9.3 / 9.4 / 9.5 都要求 Gradle ≥ 9.6，而 Gradle 分发包
（`services.gradle.org` → GitHub Release 回源）在本机实测只有 ~40 KB/s，140 MB 需要一小时以上，
故维持 **AGP 9.2.0 + Gradle 9.4.1**；compileSdk 用 `compileSdkMinor = 2` 指定 37.2，
并用 `android.suppressUnsupportedCompileSdk=37.2` 关掉 AGP 的版本提示。
网络条件好的机器上，升级顺序为：Gradle 9.9.2 → AGP 9.5.2 → 删除 `suppressUnsupportedCompileSdk`。

