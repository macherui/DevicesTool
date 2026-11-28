#!/usr/bin/env bash
# ============================================================================
# deploy.sh — 将构建好的 APK 部署到已连接的设备
#
# 用法：
#   bash scripts/deploy.sh                # 安装 Debug APK 到已连接设备
#   bash scripts/deploy.sh release        # 安装 Release APK
#   bash scripts/deploy.sh debug --launch # 安装后自动启动应用
#   bash scripts/deploy.sh debug --logcat # 安装、启动并跟随日志
#
# 说明：rustflash 引擎随 APK 的 assets 一起分发，应用首次刷写时会自动导出到
#       /data/local/tmp 并赋可执行权限，无需手动 adb push。
# ============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck disable=SC1091
source "$ROOT/scripts/env.sh"

PKG="com.machrui.devicestool"
VARIANT="debug"
DO_LAUNCH=0
DO_LOGCAT=0

for arg in "$@"; do
  case "$arg" in
    release|Release) VARIANT="release" ;;
    debug|Debug)     VARIANT="debug" ;;
    --launch)        DO_LAUNCH=1 ;;
    --logcat)        DO_LAUNCH=1; DO_LOGCAT=1 ;;
    *) echo "未知参数: $arg"; exit 2 ;;
  esac
done

# 产物名由 app/build.gradle.kts 的 androidComponents.onVariants 定死：
#   DevicesTool-<versionName>-<buildType>.apk
# 之前这里写的是 AGP 默认的 app-<buildType>.apk，改名后脚本直接找不到包。
APK_DIR="$ROOT/app/build/outputs/apk/$VARIANT"
# 版本号不写死：产物名形如 DevicesTool-<versionName>-<variant>.apk，按通配找最新的一个
APK="$(ls -1t "$APK_DIR"/DevicesTool-*-"$VARIANT".apk 2>/dev/null | head -1 || true)"
if [ -z "$APK" ] || [ ! -f "$APK" ]; then
  echo "!! 未找到 APK: $APK_DIR/DevicesTool-<version>-$VARIANT.apk" >&2
  echo "   请先执行: bash scripts/build.sh $VARIANT" >&2
  exit 1
fi

ADB="$ANDROID_SDK_ROOT/platform-tools/adb"
if [ ! -f "$ADB.exe" ] && [ ! -x "$ADB" ]; then
  ADB="adb"
fi

echo "==> 等待设备连接"
"$ADB" wait-for-device
"$ADB" devices

echo "==> 安装 $APK"
"$ADB" install -r -t "$APK"

if [ "$DO_LAUNCH" -eq 1 ]; then
  echo "==> 启动 $PKG"
  "$ADB" shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null
fi

if [ "$DO_LOGCAT" -eq 1 ]; then
  echo "==> 跟随日志（Ctrl+C 退出）"
  # romquery = ROM 查询链路的日志 tag（见 romquery/RomApi.kt 的 AppLog.tag），
  # 排查 ROM 查询时不用再手工加过滤条件
  "$ADB" logcat -v color "*:S" "DevicesTool:V" "romquery:V" "AndroidRuntime:E" | head -200
fi

echo ""
echo "============================================================"
echo " 部署完成: $PKG ($VARIANT)"
echo "============================================================"
