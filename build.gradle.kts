// Top-level build file where you can add configuration options common to all sub-projects/modules.
//
// Kotlin 版本说明：
//   AGP 9 默认启用「内置 Kotlin」，其版本固定为 AGP 自带的 2.2.10。
//   MIUIX 0.9.4 依赖 kotlin-stdlib 2.4.20（元数据 2.4.0），2.2.x 编译器无法读取，
//   会报大量 “compiled with an incompatible version of Kotlin” 与 Unresolved reference。
//   因此这里通过 android.builtInKotlin=false 关闭内置 Kotlin，改用外部 KGP 2.4.20。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
