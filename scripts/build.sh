#!/usr/bin/env bash
# ============================================================================
# build.sh — Devices Tool 一键构建：Rust 引擎 → APK
#
# 用法：
#   bash scripts/build.sh              # 构建 Debug APK
#   bash scripts/build.sh release      # 构建 Release APK
#   bash scripts/build.sh debug --skip-rust   # 跳过 Rust 引擎（仅用 dd 回退）
# ============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck disable=SC1091
source "$ROOT/scripts/env.sh"

VARIANT="debug"
SKIP_RUST=0
for arg in "$@"; do
  case "$arg" in
    release|Release|RELEASE) VARIANT="release" ;;
    debug|Debug|DEBUG)       VARIANT="debug" ;;
    --skip-rust)             SKIP_RUST=1 ;;
    *) echo "未知参数: $arg"; exit 2 ;;
  esac
done

echo "==> 构建变体: $VARIANT"

# ---------------------------------------------------------- 0. 前置检查
if [ ! -x "$JAVA_HOME/bin/java" ] && [ ! -f "$JAVA_HOME/bin/java.exe" ]; then
  echo "!! 未找到 JDK 17，请先执行: bash scripts/setup_toolchain.sh" >&2
  exit 1
fi
if [ ! -d "$ANDROID_SDK_ROOT/platforms" ]; then
  echo "!! 未找到 Android SDK platform，请先执行: bash scripts/setup_toolchain.sh" >&2
  exit 1
fi

# ------------------------------------------- 1. 生成 local.properties
# Gradle 需要 sdk.dir；Windows 下使用正斜杠路径同样有效
# 优先用 cygpath -m 做路径转换（可正确处理盘符与含空格的路径）
if command -v cygpath >/dev/null 2>&1; then
  SDK_DIR="$(cygpath -m "$ANDROID_SDK_ROOT")"
else
  SDK_DIR="$(printf '%s' "$ANDROID_SDK_ROOT" | sed 's|^/\([a-zA-Z]\)/|\U\1:/|')"
fi
cat > "$ROOT/local.properties" <<EOF
# 由 scripts/build.sh 自动生成，请勿提交到版本库
sdk.dir=$SDK_DIR
EOF
echo "==> local.properties:"
cat "$ROOT/local.properties"

# ------------------------------------------- 2. 构建 Rust 引擎
if [ "$SKIP_RUST" -eq 1 ]; then
  echo "==> 跳过 Rust 引擎构建（应用将使用 su dd 回退方案）"
else
  echo "==> 构建 Rust 刷写引擎"
  bash "$ROOT/build_rust.sh"
fi

# ------------------------------------------- 3. 打包 APK
echo "==> Gradle 打包 ($VARIANT)"
cd "$ROOT"
if [ "$VARIANT" = "release" ]; then
  ./gradlew --no-daemon :app:assembleRelease
else
  ./gradlew --no-daemon :app:assembleDebug
fi

# ------------------------------------------- 4. 输出产物
APK_DIR="$ROOT/app/build/outputs/apk/$VARIANT"
echo ""
echo "============================================================"
echo " 构建完成，产物目录: $APK_DIR"
ls -lh "$APK_DIR" 2>/dev/null || true
echo "============================================================"
