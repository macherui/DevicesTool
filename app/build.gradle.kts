plugins {
    alias(libs.plugins.android.application)
    // 外部 Kotlin 插件（gradle.properties 中已关闭 AGP 内置 Kotlin）
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/** versionName 的唯一来源：defaultConfig 与 APK 文件名（DevicesTool-<版本>-<变体>.apk）都用它。 */
val appVersionName = "2.13"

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
        versionCode = 18
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // conscrypt-android 自带 4 个 ABI 的 libconscrypt_jni.so（arm64-v8a 2,099,504 B /
        // armeabi-v7a 1,279,936 B / x86 2,254,740 B / x86_64 2,501,448 B，合计 8,135,628 B）。
        // 全带上只是给模拟器体积翻倍，真机只有两个 ARM ABI 有意义，所以只保留它们。
        // 代价：x86 / x86_64 上无线调试与 SPAKE2 都不可用（libadb.so 同样只留两个 ARM ABI），
        // 但应用本身仍可在模拟器安装运行（只是没有这条通道）。
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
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

// Robolectric 在搭建测试环境时会按 classpath 找 org.conscrypt.OpenSSLProvider
// （AndroidTestEnvironment.createConscryptProvider）：classpath 上一旦出现独立 conscrypt 的类，
// 它就会实例化 provider → NativeCrypto.<clinit> 去 System.loadLibrary("conscrypt_jni")，
// 而宿主 JVM（Windows/Linux 的 JDK）上没有这个 Android native 库 → UnsatisfiedLinkError，
// **所有** Robolectric 用例（不只是无线调试的）都会在 setUp 阶段挂掉。
// 单元测试不需要真 conscrypt（exporter 的多路径逻辑用可注入的假路径测），所以从测试 classpath 排除它；
// App 本身的 runtime classpath 不受影响（APK 里仍然带着它）。
configurations.configureEach {
    if (name.contains("UnitTest")) {
        exclude(group = "org.conscrypt", module = "conscrypt-android")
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
    // 0.9.5-rc03：miuix-icons 与 miuix-glass-icons 已被 miuix-icons-symbol 取代
    //（miuix-ui 只把后者声明为 runtime 依赖，编译期必须显式引入）
    implementation(libs.miuix.icons.symbol)
    implementation(libs.miuix.blur)
    // 0.9.5：miuix-shader 已被 miuix-material 取代（RuntimeShader / RenderEffect / EdgeStroke / GlassMaterial）
    implementation(libs.miuix.material)
    // 0.9.5：OS4 玻璃材质组件（GlassTopAppBar / GlassNavigationBar / GlassDialog / GlassSurface ...）
    implementation(libs.miuix.glass)

    // 截图测试：在 JVM 上渲染 Compose 并导出 PNG，无需真机即可核对视觉效果
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // TLS exporter（RFC 5705）：adbd 的配对口令 = 配对码 ‖ exporter("adb-label\0", 64B)，
    // Java 标准库没有这个 API。旧实现直接链接平台隐藏 API
    // com.android.org.conscrypt.Conscrypt#exportKeyingMaterial（compileOnly 桩 + 1.3 KB jar），
    // 在 Android 16/17 的 conscrypt APEX 上已报 NoSuchMethodError —— 方法被删了。
    // 现在自带一份独立 conscrypt（org.conscrypt），由它提供 exporter；平台路径仍作为
    // 第二优先级探测（见 adbwireless/TlsExporter.kt）。
    implementation(libs.conscrypt.android)
    // 平台隐藏 API 的编译期桩：TlsExporter 里「直调」那条路径仍需要它才能编译
    // （运行期解析到 boot classpath）。桩本身不进 APK。
    compileOnly(files("libs/conscrypt-stub.jar"))
}
