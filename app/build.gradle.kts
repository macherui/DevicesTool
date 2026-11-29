plugins {
    alias(libs.plugins.android.application)
    // 外部 Kotlin 插件（gradle.properties 中已关闭 AGP 内置 Kotlin）
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/** versionName 的唯一来源：defaultConfig 与 APK 文件名（DevicesTool-<版本>-<变体>.apk）都用它。 */
val appVersionName = "2.8"

android {
    namespace = "com.machrui.devicestool"
    // Compose Multiplatform 1.13（MIUIX 0.9.5 依赖）要求依赖方编译版本 ≥ API 37.1，
    // 本机 SDK 装有 android-37.2，故用 minor 版本 37.2。
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.machrui.devicestool"
        minSdk = 24
        targetSdk = 37
        versionCode = 13
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // R8 裁剪：压缩 dex 体积（Compose/MIUIX 依赖树庞大，debug 产物含全部符号）
            isMinifyEnabled = true
            isShrinkResources = true
            // 复用 debug 签名，保证 release APK 可直接安装（正式发布时替换为专用 keystore）
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                // 无线调试（adbwireless）：libadb.so 的 JNI_OnLoad 里 RegisterNatives 写死了
                // moe/shizuku/manager/adb/PairingContext 的类名 / 方法名，R8 一旦改名就会在
                // release 里 loadLibrary 失败（debug 永远发现不了）。规则见该文件。
                "proguard-wireless-adb.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // 检查更新要读 BuildConfig.VERSION_NAME（AGP 8+ 默认关闭 buildConfig 生成）
        buildConfig = true
    }

    // 截图测试需要 Robolectric 能读取 Android 资源
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

// ———— 产物文件名：DevicesTool-<versionName>-<buildType>.apk ————
// AGP 9 默认产物名是 app-<buildType>.apk，跟应用名（Devices Tool）对不上，dist / 发布页 / 用户下载到的
// 文件名都得再改一遍。这里用 AGP 8+ 的公开变体 API（androidComponents.onVariants → VariantOutput.outputFileName）
// 把输出名定下来；不去改 package 任务的输出路径——那是 AGP 内部任务实现，升级后容易失效。
androidComponents {
    onVariants { variant ->
        val buildType = variant.buildType ?: "release"
        variant.outputs.forEach { output ->
            output.outputFileName.set("DevicesTool-$appVersionName-$buildType.apk")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// 截图测试需要在高版本 JVM 上运行：MIUIX 的 class 文件目标是 Java 21（class file 65.0），
// JDK 17 无法加载。这只影响 JVM 测试环境，不影响 App 本身（Android 上由 D8 转为 DEX）。
// 默认用 25；本机只装了 21 时用 -PtestJdk=21 覆盖（不必改文件，也不必改 gradle.properties）。
val testJdkVersion = (findProperty("testJdk") as String?)?.toIntOrNull() ?: 25
tasks.withType<Test>().configureEach {
    javaLauncher.set(
        javaToolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(testJdkVersion))
        }
    )
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.backdrop)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.documentfile)

    // Shizuku：以 shell（uid 2000）身份执行链路二进制。
    // api = Shizuku.pingBinder / checkSelfPermission / requestPermission / getBinder + AIDL IShizukuService；
    // provider = 清单里的 ShizukuProvider（负责把 manager 的 binder 交给本应用进程）。
    // 两个产物都只有几十 KB（api 25 KB / provider 7 KB），对 APK 体积影响可忽略。
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    // Miuix — MIUI-style Compose UI library
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.blur)
    // 0.9.5：miuix-shader 已被 miuix-material 取代（RuntimeShader / RenderEffect / EdgeStroke / GlassMaterial）
    implementation(libs.miuix.material)
    // 0.9.5：OS4 玻璃材质组件（GlassTopAppBar / GlassNavigationBar / GlassDialog / GlassSurface ...）
    implementation(libs.miuix.glass)
    // 0.9.5：玻璃图标集（MiuixIcons.Glass.*）
    implementation(libs.miuix.glass.icons)

    // 截图测试：在 JVM 上渲染 Compose 并导出 PNG，无需真机即可核对视觉效果
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // 无线调试的 SPAKE2 需要平台隐藏 API com.android.org.conscrypt.Conscrypt#exportKeyingMaterial
    // （RFC 5705 的 TLS exporter；Java 标准库没有对应 API，Shizuku 也是调这一行）。
    // android.jar 里没有这个类，于是用 1.3 KB 的 compileOnly 桩：编译期解析到桩，
    // 运行期解析到 boot classpath 上的真实现。桩本身不进 APK。
    compileOnly(files("libs/conscrypt-stub.jar"))
}
