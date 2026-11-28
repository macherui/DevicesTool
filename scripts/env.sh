#!/usr/bin/env bash
# ============================================================================
# env.sh — Devices Tool 本地构建工具链环境变量
#
# 用法：  source scripts/env.sh
#
# 两种方式都支持：
#   1) 机器上已装好 JDK 17 / Android SDK：先自己 export JAVA_HOME、ANDROID_SDK_ROOT，
#      再 source 本脚本 —— 已设置的值会被保留，不会被覆盖；
#   2) 用 scripts/setup_toolchain.sh 安装的隔离工具链：什么都不设，脚本按自身位置
#      推导 <workspace>/toolchain（可用 TOOLCHAIN_ROOT 覆盖）。
# ============================================================================

_self_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# 工具链根目录：默认 <workspace>/toolchain（即本仓库的上一级目录下的 toolchain）
if [ -z "${TOOLCHAIN_ROOT:-}" ]; then
  TOOLCHAIN_ROOT="$(cd "$_self_dir/../.." && pwd)/toolchain"
fi
export TOOLCHAIN_ROOT
unset _self_dir

# --- JDK 17（AGP 9 要求 JDK 17） ---
if [ -z "${JAVA_HOME:-}" ] && [ -d "$TOOLCHAIN_ROOT/jdk-17" ]; then
  export JAVA_HOME="$TOOLCHAIN_ROOT/jdk-17"
fi

# --- Android SDK ---
if [ -z "${ANDROID_SDK_ROOT:-}" ] && [ -d "$TOOLCHAIN_ROOT/android-sdk" ]; then
  export ANDROID_SDK_ROOT="$TOOLCHAIN_ROOT/android-sdk"
fi
if [ -n "${ANDROID_SDK_ROOT:-}" ]; then
  export ANDROID_HOME="${ANDROID_HOME:-$ANDROID_SDK_ROOT}"
fi

# --- Rust（仅交叉编译 rustflash 时需要；不做硬性要求） ---
[ -d "$TOOLCHAIN_ROOT/rustup" ] && export RUSTUP_HOME="$TOOLCHAIN_ROOT/rustup"
[ -d "$TOOLCHAIN_ROOT/cargo" ] && export CARGO_HOME="$TOOLCHAIN_ROOT/cargo"

# --- Gradle 缓存隔离（避免与用户全局缓存互相干扰） ---
if [ -z "${GRADLE_USER_HOME:-}" ] && [ -d "$TOOLCHAIN_ROOT/gradle-home" ]; then
  export GRADLE_USER_HOME="$TOOLCHAIN_ROOT/gradle-home"
fi

# --- NDK（自动探测已安装的最高版本，供 build_rust.sh 使用） ---
if [ -z "${ANDROID_NDK_HOME:-}" ] && [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -d "$ANDROID_SDK_ROOT/ndk" ]; then
  _ndk="$(ls -d "$ANDROID_SDK_ROOT"/ndk/*/ 2>/dev/null | sort -V | tail -1 || true)"
  if [ -n "$_ndk" ]; then
    export ANDROID_NDK_HOME="${_ndk%/}"
  fi
  unset _ndk
fi

# --- PATH ---
export PATH="${JAVA_HOME:+$JAVA_HOME/bin:}${CARGO_HOME:+$CARGO_HOME/bin:}${ANDROID_SDK_ROOT:+$ANDROID_SDK_ROOT/platform-tools:$ANDROID_SDK_ROOT/cmdline-tools/latest/bin:}$PATH"

# --- 统一的 curl 参数 ---
export CURL_OPTS="-fL --retry 3 --retry-delay 2"
# Windows（Git Bash / MSYS）下 schannel 的证书吊销检查在部分域名会失败，故禁用
case "$(uname -s 2>/dev/null || echo unknown)" in
  MINGW*|MSYS*|CYGWIN*) export CURL_OPTS="$CURL_OPTS --ssl-no-revoke" ;;
esac

# --- Java 信任库（可选，默认关闭） ---
# JDK 自带 cacerts 在少数受限网络（企业代理 / 沙箱出口）会报 “PKIX path building failed”。
# 这类环境可设 DEVICESTOOL_WINDOWS_TRUSTSTORE=1 改用 Windows 系统根证书库；
# 普通网络环境请保持默认（不要打开）。
if [ "${DEVICESTOOL_WINDOWS_TRUSTSTORE:-0}" = "1" ]; then
  case "${JAVA_TOOL_OPTIONS:-}" in
    *WINDOWS-ROOT*) : ;;
    *) export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djavax.net.ssl.trustStoreType=WINDOWS-ROOT" ;;
  esac
fi
