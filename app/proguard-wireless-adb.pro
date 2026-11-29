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
