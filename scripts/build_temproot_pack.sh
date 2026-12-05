#!/usr/bin/env bash
#
# 生成「临时 Root」外部链路包（.dtpack）—— **只生成包，不内置到 APK**。
#
# 为什么需要它：三族预编译二进制（pyb110 约 2.3 MB、prague 约 2.6 MB、xring 约 2.5 MB）
# 全内置会让 APK 涨到 25 MB+，而且 pyb110 的 `exp` 是 GPL-2.0-only（与本项目 GPL-3.0
# 不兼容），所以三族一律以「链路包」的形式由用户自行导入（页面「临时 Root → 链路包 →
# 导入」）。本脚本把上游仓库里那一堆文件挑出来，打成应用能校验的 zip。
#
# 用法：
#   scripts/build_temproot_pack.sh --family pyb110                # RealCred（exp + profile.json）
#   scripts/build_temproot_pack.sh --family prague                # 默认 kernelsu 变体
#   scripts/build_temproot_pack.sh --family xring --variant sukisu
#   scripts/build_temproot_pack.sh --family prague --out /tmp/packs
#   scripts/build_temproot_pack.sh --repo /path/to/prague-repo --family prague
#   scripts/build_temproot_pack.sh --list                          # 列出可打包的族
#
# 产物：<out>/temproot-<family>-<variant>.dtpack（内含 pack.json / exploit / ksu.ko /
# ksud / profile.json / SHA256SUMS），以及同一目录下的 .sha256 校验文件。
#
# 三份上游工程的默认位置（本地解压，**不入 git**，见 .gitignore 的 _re/）：
#   _re/cve/CVE-2026-99491-main            —— 原始仓库（pyb110 / vermeer / pd2505）
#   _re/cve2/prague-CVE-2026-99491-main    —— JANUS-KSU（prague / yili）
#   _re/cve3/XRING-CVE-2026-99491-main     —— XRING-KSU（violin / jinghu / dijun）
#
# 只读上游文件、只写产物目录，不编译、不执行任何东西。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

# —— 三个上游仓库的默认路径（写死，按调研结果）——
# _re/ 通常放在工程目录里；本工作区里它在上一级（app/_re），两处都认。
RE_ROOT="$REPO_ROOT/_re"
[ -d "$RE_ROOT" ] || RE_ROOT="$REPO_ROOT/../_re"
DEFAULT_CVE1="$RE_ROOT/cve/CVE-2026-99491-main"
DEFAULT_CVE2="$RE_ROOT/cve2/prague-CVE-2026-99491-main"
DEFAULT_CVE3="$RE_ROOT/cve3/XRING-CVE-2026-99491-main"

FAMILY=""
VARIANT="kernelsu"
OUT_DIR="$REPO_ROOT/dist/temproot"
# 固定的 builtAt：同一份输入跑两次，包内容与 sha256 完全一致（可复现）
BUILT_AT="2026-11-28T00:00:00Z"
REPO_OVERRIDE=""

usage() {
  sed -n '2,26p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

list_families() {
  cat <<'TABLE'
可打包的族（v2.13 起没有任何一族内置在 APK 里，三族全部走导入）：
  pyb110   OnePlus PYB110                                          内核后缀 -ab16353812-4k
  prague   REDMI K90 Max(2604FRK1EC) / REDMI K Pad 2(26048RP6AC)   内核后缀 -abogki536749445-4k
  xring    玄戒 O1：violin(25053RP5CC) / jinghu / dijun            内核后缀 -abogki553682993-4k

不可打包（脚本会直接拒绝并说明原因）：
  vermeer  上游只有源码（src/exp.c，需 NDK 自编），没有预编译二进制
  pd2505   上游只有源码与探针（tools/w61258/*），没有可直接执行的链路

KSU 变体（仅 prague / xring）：kernelsu（默认）/ sukisu / ksunext / 7kimisu / nova
pyb110 是 RealCred 链路，没有 KSU 变体（包内是 exploit + profile.json）。
TABLE
}

die() { echo "错误：$*" >&2; exit 1; }

# —— 参数 ——
while [ $# -gt 0 ]; do
  case "$1" in
    -h|--help) usage; exit 0 ;;
    --list) list_families; exit 0 ;;
    -f|--family) FAMILY="${2:-}"; shift 2 ;;
    -v|--variant) VARIANT="${2:-}"; shift 2 ;;
    -o|--out) OUT_DIR="${2:-}"; shift 2 ;;
    --built-at) BUILT_AT="${2:-}"; shift 2 ;;
    --repo) REPO_OVERRIDE="${2:-}"; shift 2 ;;
    *) die "未知参数 $1（用 --help 看用法）" ;;
  esac
done

[ -n "$FAMILY" ] || { usage; die "缺少 --family"; }

PROFILE_SRC=""

# —— 族 → 上游文件（路径与文件名全部写死，来自仓库 README / 目录结构）——
case "$FAMILY" in
  pyb110)
    # v2.13 起 pyb110 的 exp（GPL-2.0-only）不再随 APK 内置，改为导入包：
    # 入口与 profile.json 都来自原始仓库的 tools/realcred/。
    REPO="${REPO_OVERRIDE:-$DEFAULT_CVE1}"
    EXPLOIT_SRC="tools/realcred/exp"
    PROFILE_SRC="tools/realcred/pyb110-61821-cve99491-profile.json"
    MODULE_SRC=""
    KSUD_SRC=""
    DEVICES='"PYB110"'
    KERNEL_SUFFIX="-ab16353812-4k"
    LABEL="RealCred · OnePlus PYB110"
    VARIANT="realcred"
    ;;
  vermeer|pd2505)
    die "$FAMILY 在上游仓库里只有源码（没有预编译 ELF），本应用不提供该链路，无法打包。"
    ;;
  prague)
    REPO="${REPO_OVERRIDE:-$DEFAULT_CVE2}"
    EXPLOIT_SRC="bin/exploit-prague-99491"
    case "$VARIANT" in
      kernelsu) MODULE_SRC="app/app/src/main/assets/kernelsu-prague.ko"; KSUD_SRC="app/app/src/main/assets/ksud-kernelsu"; KSU_LABEL="KernelSU" ;;
      sukisu)   MODULE_SRC="app/app/src/main/assets/sukisu-prague.ko";   KSUD_SRC="app/app/src/main/assets/ksud-sukisu";   KSU_LABEL="SukiSU" ;;
      ksunext)  MODULE_SRC="app/app/src/main/assets/ksunext-prague.ko";  KSUD_SRC="app/app/src/main/assets/ksud-ksunext";  KSU_LABEL="KernelSU Next" ;;
      7kimisu)  MODULE_SRC="app/app/src/main/assets/7kimisu-prague.ko";  KSUD_SRC="app/app/src/main/assets/ksud-7k";       KSU_LABEL="7kimisu" ;;
      nova)     MODULE_SRC="app/app/src/main/assets/nova-prague.ko";     KSUD_SRC="app/app/src/main/assets/ksud-nova";     KSU_LABEL="SukiSU Nova" ;;
      *) die "未知 KSU 变体 $VARIANT（kernelsu / sukisu / ksunext / 7kimisu / nova）" ;;
    esac
    DEVICES='"prague","yili"'
    KERNEL_SUFFIX="-abogki536749445-4k"
    LABEL="JANUS-KSU · $KSU_LABEL"
    ;;
  xring)
    REPO="${REPO_OVERRIDE:-$DEFAULT_CVE3}"
    case "$VARIANT" in
      kernelsu) EXPLOIT_SRC="android/app/src/main/jniLibs/arm64-v8a/libexploit.so";          MODULE_SRC="android/app/src/main/assets/kernelsu-violin.ko"; KSUD_SRC=""; KSU_LABEL="KernelSU" ;;
      sukisu)   EXPLOIT_SRC="android/app/src/main/jniLibs/arm64-v8a/libexploit_sukisu.so";   MODULE_SRC="android/app/src/main/assets/sukisu-violin.ko";   KSUD_SRC="android/app/src/main/assets/ksud-sukisu";  KSU_LABEL="SukiSU" ;;
      ksunext)  EXPLOIT_SRC="android/app/src/main/jniLibs/arm64-v8a/libexploit_ksunext.so";  MODULE_SRC="android/app/src/main/assets/ksunext-violin.ko";  KSUD_SRC="android/app/src/main/assets/ksud-ksunext"; KSU_LABEL="KernelSU Next" ;;
      7kimisu)  EXPLOIT_SRC="android/app/src/main/jniLibs/arm64-v8a/libexploit_7kimisu.so";  MODULE_SRC="android/app/src/main/assets/7kimisu-violin.ko";  KSUD_SRC="android/app/src/main/assets/ksud-7k";      KSU_LABEL="7kimisu" ;;
      nova)     EXPLOIT_SRC="android/app/src/main/jniLibs/arm64-v8a/libexploit_nova.so";     MODULE_SRC="android/app/src/main/assets/nova-violin.ko";     KSUD_SRC="android/app/src/main/assets/ksud-nova";    KSU_LABEL="SukiSU Nova" ;;
      *) die "未知 KSU 变体 $VARIANT（kernelsu / sukisu / ksunext / 7kimisu / nova）" ;;
    esac
    DEVICES='"violin","jinghu","dijun"'
    KERNEL_SUFFIX="-abogki553682993-4k"
    LABEL="XRING-KSU · $KSU_LABEL"
    ;;
  *)
    die "未知族 $FAMILY（用 --list 看可打包的族）"
    ;;
esac

[ -d "$REPO" ] || die "上游仓库不存在：$REPO（用 --repo 指定，或按 README 解压到默认位置）"

EXPLOIT_PATH="$REPO/$EXPLOIT_SRC"
MODULE_PATH=""
KSUD_PATH=""
# 注意：不能写成 `[ -n "$X" ] && VAR=...`——在 set -e 下，条件为假会让整条命令返回 1 直接退出。
if [ -n "$MODULE_SRC" ]; then MODULE_PATH="$REPO/$MODULE_SRC"; fi
if [ -n "$KSUD_SRC" ]; then KSUD_PATH="$REPO/$KSUD_SRC"; fi
PROFILE_PATH=""
if [ -n "$PROFILE_SRC" ]; then PROFILE_PATH="$REPO/$PROFILE_SRC"; fi

[ -f "$EXPLOIT_PATH" ] || die "找不到入口二进制：$EXPLOIT_PATH"
# ELF64 / AArch64 的基本检查（与 App 侧 TempRootPack.checkElf 同一条判据）
magic=$(head -c 4 "$EXPLOIT_PATH" | od -An -tx1 | tr -d ' \n')
[ "$magic" = "7f454c46" ] || die "入口不是 ELF：$EXPLOIT_PATH（magic=$magic）"

# —— 暂存目录 ——
STAGE="$(mktemp -d "${TMPDIR:-/tmp}/temproot-pack.XXXXXX")"
trap 'rm -rf "$STAGE"' EXIT

cp "$EXPLOIT_PATH" "$STAGE/exploit"
chmod 0644 "$STAGE/exploit"
HAS_MODULE=0
HAS_KSUD=0
HAS_PROFILE=0
if [ -n "$MODULE_SRC" ]; then
  if [ -f "$MODULE_PATH" ]; then
    cp "$MODULE_PATH" "$STAGE/ksu.ko"
    HAS_MODULE=1
  else
    echo "提示：这个变体没有 $MODULE_SRC，包内不放 ksu.ko（页面会提示「需自备 .ko」）" >&2
  fi
fi
if [ -n "$KSUD_SRC" ]; then
  if [ -f "$KSUD_PATH" ]; then
    cp "$KSUD_PATH" "$STAGE/ksud"
    HAS_KSUD=1
  else
    echo "提示：这个变体没有对应的 ksud（页面会提示「需自备 ksud」）" >&2
  fi
fi
# RealCred（pyb110）运行时必须读 profile.json：缺了直接拒绝，不打一个跑不起来的包。
if [ -n "$PROFILE_SRC" ]; then
  [ -f "$PROFILE_PATH" ] || die "找不到 profile.json：$PROFILE_PATH"
  cp "$PROFILE_PATH" "$STAGE/profile.json"
  chmod 0644 "$STAGE/profile.json"
  HAS_PROFILE=1
fi

# —— pack.json（字段与 TemRootPackSpec 一一对应）——
cat > "$STAGE/pack.json" <<JSON
{"family":"$FAMILY","devices":[$DEVICES],"kernelSuffix":"$KERNEL_SUFFIX","pageSize":4096,"abi":"arm64","entry":"shell","label":"$LABEL","builtAt":"$BUILT_AT","ksudVariant":"$VARIANT"}
JSON

# —— SHA256SUMS（存在即校验；格式与 sha256sum 一致）——
SUM_FILES="pack.json exploit"
if [ "$HAS_MODULE" = "1" ]; then SUM_FILES="$SUM_FILES ksu.ko"; fi
if [ "$HAS_KSUD" = "1" ]; then SUM_FILES="$SUM_FILES ksud"; fi
if [ "$HAS_PROFILE" = "1" ]; then SUM_FILES="$SUM_FILES profile.json"; fi
: > "$STAGE/SHA256SUMS"
(
  cd "$STAGE"
  for name in $SUM_FILES; do
    if command -v sha256sum >/dev/null 2>&1; then
      sha256sum "$name" >> SHA256SUMS
    else
      shasum -a 256 "$name" >> SHA256SUMS
    fi
  done
)

# —— 打包（优先 python：固定时间戳 + 固定顺序 → 可复现）——
mkdir -p "$OUT_DIR"
TARGET="$OUT_DIR/temproot-$FAMILY-$VARIANT.dtpack"
rm -f "$TARGET"

# 找一个**真的能用**的 python3：Windows 上的 python3.exe 常是应用商店的占位符，
# 存在但一跑就静默失败（command -v 查不出来），所以这里真跑一句再认。
PY_CMD=()
for candidate in python3 python; do
  if command -v "$candidate" >/dev/null 2>&1 &&
    "$candidate" -c 'import sys; raise SystemExit(0 if sys.version_info[0] == 3 else 1)' >/dev/null 2>&1; then
    PY_CMD=("$candidate")
    break
  fi
done
if [ ${#PY_CMD[@]} -eq 0 ] && command -v py >/dev/null 2>&1 && py -3 -c 'import sys' >/dev/null 2>&1; then
  PY_CMD=(py -3)
fi

# 原生 Windows 的 python 不认 /e/... 这种 MSYS 路径，交给 cygpath 转一次
py_path() {
  if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else printf '%s' "$1"; fi
}

if [ ${#PY_CMD[@]} -gt 0 ]; then
  ( cd "$STAGE" && "${PY_CMD[@]}" - "$(py_path "$TARGET")" <<'PY'
import os, sys, zipfile

target = sys.argv[1]
executable = {"exploit", "ksud"}
names = sorted(os.listdir("."))
with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as zf:
    for name in names:
        info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        mode = 0o100755 if name in executable else 0o100600
        info.external_attr = mode << 16
        with open(name, "rb") as handle:
            zf.writestr(info, handle.read())
PY
  ) || die "python 打包失败（调用：${PY_CMD[*]}）"
else
  command -v zip >/dev/null 2>&1 || die "需要 python3（3.x）或 zip 才能打包；这个环境两者都没有"
  (cd "$STAGE" && zip -jX -9 "$TARGET" $SUM_FILES >/dev/null)
fi

[ -s "$TARGET" ] || die "产物是空的：$TARGET"

# —— 产物校验 ——
SIZE=$(wc -c < "$TARGET" | tr -d ' ')
if command -v sha256sum >/dev/null 2>&1; then
  PACK_SHA=$(sha256sum "$TARGET" | awk '{print $1}')
else
  PACK_SHA=$(shasum -a 256 "$TARGET" | awk '{print $1}')
fi
echo "$PACK_SHA  $(basename "$TARGET")" > "$TARGET.sha256"

echo
echo "链路包已生成："
echo "  文件    $TARGET"
echo "  体积    $SIZE 字节（上限 67108864）"
echo "  sha256  $PACK_SHA"
echo "  族      $FAMILY（机型 $DEVICES，内核后缀 $KERNEL_SUFFIX，入口 shell）"
echo "  内容    $(cd "$STAGE" && ls | tr '\n' ' ')"
echo "  ksu.ko  $([ "$HAS_MODULE" = "1" ] && echo 有 || echo 无)"
echo "  ksud    $([ "$HAS_KSUD" = "1" ] && echo 有 || echo 无)"
echo "  profile $([ "$HAS_PROFILE" = "1" ] && echo 有 || echo 无)"
echo
echo "下一步：把 .dtpack 拷到手机，在「功能 → 临时 Root → 链路包 → 导入链路包」里选它。"
echo "注意：包来自外部，导入前后都请自行校验来源（本脚本只打包上游文件，不做任何签名）。"
