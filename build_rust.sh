#!/usr/bin/env bash
# ============================================================================
# build_rust.sh — 构建 rustflash 原生刷写引擎
#
# 为 arm64-v8a / armeabi-v7a / x86_64 三个 ABI 交叉编译，产物输出到
#   app/src/main/assets/rustflash/<abi>/rustflash
# 供应用打包（应用会将其拷贝到 /data/local/tmp 后以 root 执行）。
#
# 说明：不依赖 cargo-ndk。引擎零依赖，直接指定 NDK 的 clang 作为链接器即可
#       （cargo-ndk 若无法安装也不影响构建）。
#
# 前置：先执行 scripts/setup_toolchain.sh 安装工具链
# 用法：bash build_rust.sh
# ============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"

# 载入工具链环境（cargo / NDK / rustup）
if [ -f "$ROOT/scripts/env.sh" ]; then
  # shellcheck disable=SC1091
  source "$ROOT/scripts/env.sh"
fi

CARGO="${CARGO_HOME:-$HOME/.cargo}/bin/cargo"
NDK_BIN="${ANDROID_NDK_HOME:-}/toolchains/llvm/prebuilt/windows-x86_64/bin"

if [ ! -f "$CARGO.exe" ] && [ ! -x "$CARGO" ]; then
  echo "!! 未找到 cargo，请先执行: bash scripts/setup_toolchain.sh" >&2
  exit 1
fi
if [ ! -d "$NDK_BIN" ]; then
  echo "!! 未找到 NDK 工具链: $NDK_BIN" >&2
  echo "   请先执行: bash scripts/setup_toolchain.sh" >&2
  exit 1
fi

RUST_DIR="$ROOT/rust-flash"
ASSETS_DIR="$ROOT/app/src/main/assets/rustflash"

# 与应用 minSdk 保持一致
API_LEVEL=24

# ABI | Rust target | NDK clang 前缀（注意 armeabi-v7a 的前缀是 armv7a）
ABI_LIST="arm64-v8a armeabi-v7a x86_64"
rust_target_of() {
  case "$1" in
    arm64-v8a)   echo "aarch64-linux-android" ;;
    armeabi-v7a) echo "armv7-linux-androideabi" ;;
    x86_64)      echo "x86_64-linux-android" ;;
  esac
}
clang_prefix_of() {
  case "$1" in
    arm64-v8a)   echo "aarch64-linux-android" ;;
    armeabi-v7a) echo "armv7a-linux-androideabi" ;;
    x86_64)      echo "x86_64-linux-android" ;;
  esac
}

# 选择可用的 clang 包装器（优先 .cmd，Windows 下由 cmd.exe 承载）
pick_clang() {
  local prefix="$1"
  local base="$NDK_BIN/${prefix}${API_LEVEL}-clang"
  if [ -f "$base.cmd" ]; then echo "$base.cmd"; return; fi
  if [ -x "$base" ];     then echo "$base";     return; fi
  echo ""
}

mkdir -p "$ASSETS_DIR"

for abi in $ABI_LIST; do
  target="$(rust_target_of "$abi")"
  prefix="$(clang_prefix_of "$abi")"
  clang="$(pick_clang "$prefix")"

  if [ -z "$clang" ]; then
    echo "!! 未找到 $abi 的 clang 包装器（前缀 $prefix，API $API_LEVEL）" >&2
    exit 1
  fi

  # cargo 通过该变量为指定 target 选用链接器
  target_upper="$(printf '%s' "$target" | tr '[:lower:]-' '[:upper:]_')"
  export "CARGO_TARGET_${target_upper}_LINKER=$clang"
  # 供 cc-rs 等使用（当前引擎零依赖，属防御性设置）
  target_under="$(printf '%s' "$target" | tr '-' '_')"
  export "CC_${target_under}=$clang"
  export "AR_${target_under}=$NDK_BIN/llvm-ar.exe"

  echo "> building $abi  ($target)"
  echo "    linker: $clang"

  (cd "$RUST_DIR" && "$CARGO" build --release --target "$target")

  mkdir -p "$ASSETS_DIR/$abi"
  cp -f "$RUST_DIR/target/$target/release/rustflash" "$ASSETS_DIR/$abi/rustflash"
  ls -l "$ASSETS_DIR/$abi/rustflash"
done

echo ""
echo "> done. 二进制位于 app/src/main/assets/rustflash/<abi>/rustflash"
