# 无线调试（adbwireless）专用规则。
#
# 1) libadb.so 的 JNI_OnLoad 里用 FindClass("moe/shizuku/manager/adb/PairingContext")
#    + RegisterNatives 硬编码了类名 / 方法名 / 签名，一旦被 R8 改名就会在 loadLibrary
#    时抛 UnsatisfiedLinkError（只在 release 里才会踩到，debug 永远发现不了）。
#    所以这个类必须整类保留（名字 + native 方法名 + 签名）。
-keep class moe.shizuku.manager.adb.PairingContext { *; }
-keepclasseswithmembernames,includedescriptorclasses class moe.shizuku.manager.adb.PairingContext {
    native <methods>;
}

# 2) com.android.org.conscrypt.Conscrypt 只以 compileOnly 桩的形式出现在编译期，
#    R8 在 release 里会报 "missing class" 警告。它不是真的缺失（运行时在 boot classpath 上），
#    所以显式关掉这类警告，避免构建日志被噪音淹没。
-dontwarn com.android.org.conscrypt.**

# 3) 独立 conscrypt（org.conscrypt:conscrypt-android）：TLS exporter 的首选路径。
#    整包保留的原因有三个，缺一个都会让 release 里的配对静默退化回平台 API：
#      a. TlsExporter 用 Class.forName("org.conscrypt.Conscrypt") + getMethod(...) 反射调用
#         exportKeyingMaterial / newProvider —— 改名就找不到；
#      b. conscrypt 自己的 Provider 用字符串注册 SPI（"SSLContext.TLS" → OpenSSLContextImpl 等），
#         R8 看不到这层引用，删了/改名了 newProvider() 就会在运行时炸；
#      c. JNI 侧（libconscrypt_jni.so）按名字找 Java 类，native 方法所在类不能被改名。
#    代价：这一包约 469 KB 的 classes.jar 基本全留（dex 增量在 200 KB 量级），
#    换来的是「release 里 exporter 真的能用」——这正是 v2.8 修的那个 bug。
-keep class org.conscrypt.** { *; }
# conscrypt 里有一个只在 Android 4.4 之前用到的适配器，引用了已不存在的 org.apache.harmony 类；
# minSdk 24 上永远不会执行到，R8 的 missing-class 只是噪音（AGP 生成的 missing_rules.txt 同款）。
-dontwarn org.apache.harmony.xnet.provider.jsse.**
-dontwarn android.net.ssl.**
