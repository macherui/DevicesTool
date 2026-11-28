# 参与贡献

感谢你对 Devices Tool 的关注。提交前请先读一遍下面几条。

## 提 Issue

- 提 **Bug** 时请说明：设备型号 / Android 版本 / 是否已 root、复现步骤、期望结果与实际结果。
- 应用内「设置 → 查看日志」的日志可以直接复制粘贴（里面的 token、密码、路径等已自动打码），
  贴日志比截图更有用。
- 涉及刷写失败时，请注明分区名、镜像大小与是否开启「刷写后校验」，**不要**贴完整 ROM 包链接。
- 功能建议请说明使用场景；UI 相关建议附截图会更直观。

## 代码风格

- Kotlin 沿用项目现有风格：4 空格缩进，组合函数用 `PascalCase`，其余 `camelCase`；文件和类头部
  已有大量说明性注释，新代码请保持同样的注释密度（解释**为什么**，而不是复述**做了什么**）。
- UI 一律走 `PageScaffold` / `AppCard` / `SmallTitle` 这套 MIUIX 组件，不要新写一套卡片与顶栏。
- 所有面向用户的文案必须同时进 `res/values/strings.xml` 与 `res/values-zh-rCN/strings.xml`。
- 不要在代码里写死本机路径（`E:/...`、`C:/...`）；需要环境相关的值请走环境变量或 Gradle 属性。

## 提交 PR 之前

```bash
cd DevicesTool
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK_ROOT=/path/to/android-sdk

./gradlew :app:testDebugUnitTest     # 单元测试必须全绿（含 Robolectric 截图测试）
./gradlew :app:assembleRelease       # Release 构建必须成功
```

要求：

1. 上述两条命令都通过；新增行为请补对应单元测试。
2. 不提交构建产物（`build/`、`*.apk`）与 `local.properties`；`.gitignore` 已覆盖。
3. 提交信息统一用中文，一句话说清改动目的（例如「修复：登录弹窗输入法光标跳动」）。
4. 如果改了界面，请一并更新 `docs/screenshots/` 里的成品图（由截图测试导出，不要用真机截图）。
