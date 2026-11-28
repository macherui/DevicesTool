#!/usr/bin/env bash
# ============================================================================
# setup_toolchain.sh — 一键安装 Devices Tool 本地构建工具链
#
# 安装内容：
#   1. JDK 17（Temurin，清华 Adoptium 镜像）  → toolchain/jdk-17
#   2. Android cmdline-tools                  → toolchain/android-sdk/cmdline-tools/latest
#   3. SDK 组件：platform-tools / platforms;android-37 / build-tools / ndk
#   4. Rust（rustup + cargo）                 → toolchain/rustup, toolchain/cargo
#   5. cargo-ndk + 三个 Android target
#
# 用法：  bash scripts/setup_toolchain.sh
# ============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/env.sh"

DL="$TOOLCHAIN_ROOT/downloads"
mkdir -p "$DL" "$TOOLCHAIN_ROOT"

echo "==> 工具链根目录: $TOOLCHAIN_ROOT"

# 下载辅助（自动重试；已存在则跳过）
fetch() {
  local url="$1" out="$2"
  if [ -s "$out" ]; then
    echo "    已缓存: $(basename "$out")"
    return 0
  fi
  echo "    下载: $url"
  # shellcheck disable=SC2086
  curl $CURL_OPTS -o "$out" "$url"
}

# ---------------------------------------------------------------- 1. JDK 17
if [ ! -x "$JAVA_HOME/bin/java" ] && [ ! -f "$JAVA_HOME/bin/java.exe" ]; then
  echo "==> [1/5] 安装 JDK 17 (Temurin)"
  fetch "https://mirrors.tuna.tsinghua.edu.cn/Adoptium/17/jdk/x64/windows/OpenJDK17U-jdk_x64_windows_hotspot_17.0.20.1_1.zip" \
        "$DL/jdk17.zip"
  echo "    解压 JDK 17"
  rm -rf "$TOOLCHAIN_ROOT/jdk-17" "$DL/jdk17-tmp"
  mkdir -p "$DL/jdk17-tmp"
  unzip -q "$DL/jdk17.zip" -d "$DL/jdk17-tmp"
  mv "$(find "$DL/jdk17-tmp" -maxdepth 1 -mindepth 1 -type d | head -1)" "$TOOLCHAIN_ROOT/jdk-17"
  rm -rf "$DL/jdk17-tmp"
else
  echo "==> [1/5] JDK 17 已存在，跳过"
fi
"$JAVA_HOME/bin/java" -version 2>&1 | head -1

# ------------------------------------------------- 2. Android cmdline-tools
CMDLINE="$ANDROID_SDK_ROOT/cmdline-tools/latest"
if [ ! -f "$CMDLINE/bin/sdkmanager.bat" ]; then
  echo "==> [2/5] 安装 Android cmdline-tools"
  fetch "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip" \
        "$DL/cmdline-tools.zip"
  echo "    解压 cmdline-tools"
  rm -rf "$DL/cmdline-tools-tmp" "$ANDROID_SDK_ROOT/cmdline-tools"
  mkdir -p "$DL/cmdline-tools-tmp" "$ANDROID_SDK_ROOT/cmdline-tools"
  unzip -q "$DL/cmdline-tools.zip" -d "$DL/cmdline-tools-tmp"
  mv "$DL/cmdline-tools-tmp/cmdline-tools" "$CMDLINE"
  rm -rf "$DL/cmdline-tools-tmp"
else
  echo "==> [2/5] cmdline-tools 已存在，跳过"
fi

SDKMANAGER="$CMDLINE/bin/sdkmanager.bat"
[ -f "$SDKMANAGER" ] || SDKMANAGER="$CMDLINE/bin/sdkmanager"

sdk() { "$SDKMANAGER" --sdk_root="$ANDROID_SDK_ROOT" "$@"; }

# ------------------------------------------------------- 3. SDK 组件安装
echo "==> [3/5] 安装 Android SDK 组件"

# 接受许可：sdkmanager 需要连续多次确认，提供足量 y
# 注意：这里不能用 `yes | ...`，管道提前关闭会让退出码非 0 而误判失败
for _ in $(seq 1 60); do echo y; done | sdk --licenses >/dev/null 2>&1 || true

# 从 sdkmanager --list 中挑选某前缀下的最高版本
pick_latest() {
  sdk --list 2>/dev/null \
    | tr -d '\r' \
    | grep -oE "$1[0-9]+(\.[0-9]+)+" \
    | sed "s/^$1//" \
    | sort -V \
    | tail -1
}

# 安装单个包；已安装时 sdkmanager 会直接返回 0
install_pkg() {
  if sdk "$1" >/dev/null 2>&1; then
    echo "    OK  $1"
    return 0
  fi
  echo "    !! 失败 $1"
  return 1
}

install_pkg "platform-tools"

PLATFORM="platforms;android-37"
install_pkg "$PLATFORM" || {
  PLATFORM="platforms;android-$(pick_latest 'platforms;android-')"
  echo "    回退 platform → $PLATFORM"
  install_pkg "$PLATFORM"
}

BT_VER="$(pick_latest 'build-tools;')"
install_pkg "build-tools;$BT_VER"

NDK_VER="27.2.12479018"
install_pkg "ndk;$NDK_VER" || {
  NDK_VER="$(pick_latest 'ndk;')"
  echo "    回退 ndk → ndk;$NDK_VER"
  install_pkg "ndk;$NDK_VER"
}

echo "    SDK 目录内容:"
ls "$ANDROID_SDK_ROOT"

# 让 env.sh 能探测到 NDK
export ANDROID_NDK_HOME="$ANDROID_SDK_ROOT/ndk/$NDK_VER"
echo "    ANDROID_NDK_HOME=$ANDROID_NDK_HOME"

# ------------------------------------------------------------------ 4. Rust
if [ ! -f "$CARGO_HOME/bin/cargo.exe" ] && [ ! -x "$CARGO_HOME/bin/cargo" ]; then
  echo "==> [4/5] 安装 Rust (rustup)"
  fetch "https://static.rust-lang.org/rustup/dist/x86_64-pc-windows-gnu/rustup-init.exe" \
        "$DL/rustup-init.exe"
  "$DL/rustup-init.exe" -y --no-modify-path --default-toolchain stable --profile minimal
else
  echo "==> [4/5] Rust 已存在，跳过"
fi
"$CARGO_HOME/bin/cargo" --version

# --------------------------------------------------- 5. Android targets
echo "==> [5/5] 安装 Rust Android targets"
"$CARGO_HOME/bin/rustup" target add \
  aarch64-linux-android \
  armv7-linux-androideabi \
  x86_64-linux-android

echo "    已安装 target:"
"$CARGO_HOME/bin/rustup" target list --installed | grep android | sed 's/^/      /'

# cargo-ndk 是可选便利工具。build_rust.sh 已改为直接调用 NDK 的 clang 交叉编译，
# 因此即使 cargo-ndk 装不上（例如主机缺少 MSVC 链接器）也不影响构建。
if "$CARGO_HOME/bin/cargo" ndk --version >/dev/null 2>&1; then
  echo "    cargo-ndk 可用: $("$CARGO_HOME/bin/cargo" ndk --version 2>&1 | head -1)"
else
  echo "    提示：cargo-ndk 未安装（可选，不影响构建）"
fi

echo ""
echo "============================================================"
echo " 工具链安装完成"
echo " 使用前请执行: source scripts/env.sh"
echo "============================================================"
