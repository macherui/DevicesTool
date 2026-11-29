#!/usr/bin/env bash
# =============================================================================
# build_payload_pack.sh —— 把上游（月虹提权助手 / 其它来源）的载荷打包成
# 本应用的载荷包（.dtpack）。
#
# ## 只打包，不引入代码
#
# 本脚本在你**自己的机器上**从你**自己准备的**上游目录里读 `.so`，产出一个 `.dtpack`，
# 由你手动导入应用（「临时 Root → 外部载荷包 → 导入载荷包」）。仓库里**不会**多出任何
# 第三方二进制：
#
#   * 月虹提权助手（yuehong-privilege-assistant）根许可 MPL-2.0；其中
#     GhostKey 上游**没有正式许可证**、DirtyFrag VR / DFRoot 是 **GPL-2.0**、
#     GhostLock / KSuRoot 是 **Apache-2.0**（见其 LICENSE_REVIEW.md）；
#   * 因此本仓库不复制、不内置、不再分发它们的任何 `.so` / `.c` / `.kt`；
#     由你自己打包、自己承担来源与许可证责任（见 SECURITY.md）。
#
# ## 用法
#
#   ./scripts/build_payload_pack.sh \
#       --source /path/to/yuehong-privilege-assistant-main/assistant/src/main/jniLibs/arm64-v8a \
#       --out dist/payloads-yuehong-arm64.dtpack \
#       --label "月虹 KSu 载荷 · arm64"
#
#   # 只挑部分机型
#   ./scripts/build_payload_pack.sh --source <dir> --out out.dtpack --match 'google_*|vivo_neon10pp_*'
#
#   # 干跑：只打印会打包什么，不写文件
#   ./scripts/build_payload_pack.sh --source <dir> --out out.dtpack --dry-run
#
# ## 产物结构（与 app 的 PayloadPackFormat 一致）
#
#   out.dtpack
#    ├── payloads.json          # schema = devicestool-payloads/1
#    ├── <vendor>_<device>_<hint>[_<tag>].so
#    └── SHA256SUMS
#
# 依赖：bash、coreutils（sha256sum / find / sort）、zip、python3（仅用于生成 JSON）。
# 全部在本机执行，不联网。
# =============================================================================
set -euo pipefail

SCHEMA="devicestool-payloads/1"
SOURCE_DIR=""
OUT_FILE=""
LABEL=""
MATCH=""
DRY_RUN=0
INCLUDE_ANY=1
MAX_BYTES=$((48 * 1024 * 1024))

usage() {
    sed -n '2,60p' "$0" | sed 's/^# \{0,1\}//'
    exit "${1:-0}"
}

while [ $# -gt 0 ]; do
    case "$1" in
        --source)   SOURCE_DIR="${2:-}"; shift 2 ;;
        --out)      OUT_FILE="${2:-}"; shift 2 ;;
        --label)    LABEL="${2:-}"; shift 2 ;;
        --match)    MATCH="${2:-}"; shift 2 ;;
        --dry-run)  DRY_RUN=1; shift ;;
        -h|--help)  usage 0 ;;
        *) echo "未知参数：$1" >&2; usage 1 ;;
    esac
done

if [ -z "$SOURCE_DIR" ] || [ -z "$OUT_FILE" ]; then
    echo "缺少 --source / --out" >&2
    usage 1
fi
if [ ! -d "$SOURCE_DIR" ]; then
    echo "源目录不存在：$SOURCE_DIR" >&2
    exit 1
fi
if [ -z "$LABEL" ]; then
    LABEL="载荷包 · $(basename "$SOURCE_DIR")"
fi

command -v sha256sum >/dev/null 2>&1 || { echo "缺少 sha256sum" >&2; exit 1; }
command -v zip >/dev/null 2>&1 || { echo "缺少 zip" >&2; exit 1; }
command -v python3 >/dev/null 2>&1 || { echo "缺少 python3" >&2; exit 1; }

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# ---------------------------------------------------------------------------
# 1. 收集候选文件：只收 <vendor>_<device>_<hint>[_<tag>].so（可带 libksu_ 前缀）
# ---------------------------------------------------------------------------
LIST="$WORK/list.txt"
: > "$LIST"

while IFS= read -r file; do
    name="$(basename "$file")"
    case "$name" in
        *.so) ;;
        *) continue ;;
    esac
    size="$(wc -c < "$file" | tr -d ' ')"
    if [ "$size" -gt "$MAX_BYTES" ]; then
        echo "跳过（超过 48 MB）：$name" >&2
        continue
    fi
    if [ "$size" -lt 1024 ]; then
        echo "跳过（小于 1 KB，不像 ELF）：$name" >&2
        continue
    fi
    if [ -n "$MATCH" ]; then
        # shellcheck disable=SC2254
        case "$name" in
            $MATCH) ;;
            *) continue ;;
        esac
    fi
    echo "$name|$file|$size" >> "$LIST"
done < <(find "$SOURCE_DIR" -maxdepth 2 -type f -name '*.so' | sort)

COUNT="$(wc -l < "$LIST" | tr -d ' ')"
if [ "$COUNT" -eq 0 ]; then
    echo "没有可打包的 .so（检查 --source / --match）" >&2
    exit 1
fi

echo "候选载荷：$COUNT 个"

# ---------------------------------------------------------------------------
# 2. 逐个拷贝 + 用 ELF 头判调用形态（ET_DYN → LD_PRELOAD；ET_EXEC → 直接 exec）
# ---------------------------------------------------------------------------
python3 - "$LIST" "$WORK" "$LABEL" <<'PY'
import json, os, shutil, struct, sys

listing, work, label = sys.argv[1], sys.argv[2], sys.argv[3]
items = []
payload_dir = os.path.join(work, "payloads")
os.makedirs(payload_dir, exist_ok=True)
for line in open(listing, encoding="utf-8"):
    line = line.strip()
    if not line:
        continue
    name, path, size = line.split("|")
    with open(path, "rb") as handle:
        head = handle.read(20)
    entry = {"file": name}
    if head[:4] == b"\x7fELF" and head[4] == 2 and head[5] == 1 and len(head) >= 20:
        e_type = struct.unpack("<H", head[16:18])[0]
        e_machine = struct.unpack("<H", head[18:20])[0]
        entry["abi"] = {0xB7: "arm64-v8a", 0x28: "armeabi-v7a", 0x3E: "x86_64", 0x03: "x86"}.get(e_machine, "unknown")
        if e_type == 3:
            entry["command"] = "LD_PRELOAD=<payload> /system/bin/id"
        elif e_type == 2:
            entry["command"] = "<payload>"
    else:
        print("跳过（不是 ELF）：" + name, file=sys.stderr)
        continue
    shutil.copyfile(path, os.path.join(payload_dir, name))
    items.append(entry)

if not items:
    raise SystemExit("没有合法 ELF 载荷")

manifest = {
    "schema": "devicestool-payloads/1",
    "label": label,
    "payloads": items,
}
with open(os.path.join(work, "payloads.json"), "w", encoding="utf-8") as handle:
    json.dump(manifest, handle, ensure_ascii=False, indent=2)
print("已写入清单：%d 条" % len(items))
PY

# ---------------------------------------------------------------------------
# 3. SHA256SUMS（应用侧会逐条校验；只在包内存在时才校验）
# ---------------------------------------------------------------------------
(
    cd "$WORK/payloads"
    find . -maxdepth 1 -type f -name '*.so' -print0 \
        | sort -z \
        | xargs -0 sha256sum > "$WORK/SHA256SUMS"
)

if [ "$DRY_RUN" -eq 1 ]; then
    echo "---- dry-run：将要打包的内容 ----"
    ls -l "$WORK/payloads"
    echo "---- payloads.json ----"
    cat "$WORK/payloads.json"
    echo "---- SHA256SUMS ----"
    cat "$WORK/SHA256SUMS"
    exit 0
fi

# ---------------------------------------------------------------------------
# 4. 打成 .dtpack（平铺，禁止子目录 —— 与应用侧的校验口径一致）
# ---------------------------------------------------------------------------
mkdir -p "$(dirname "$OUT_FILE")"
TMP_ZIP="$WORK/out.zip"
(
    cd "$WORK"
    # 只把清单 / 载荷 / 校验和三样放进去，顺序固定便于 diff
    zip -q -X "$TMP_ZIP" "payloads.json"
    ( cd payloads && zip -q -X "$TMP_ZIP" ./*.so )
    zip -q -X "$TMP_ZIP" "SHA256SUMS"
)
mv "$TMP_ZIP" "$OUT_FILE"

echo "完成：$OUT_FILE（$(wc -c < "$OUT_FILE" | tr -d ' ') 字节，$COUNT 个载荷）"
echo "下一步：应用里进入「临时 Root → 外部载荷包 → 导入载荷包（.dtpack）」选中它。"
echo "注意：载荷来源与许可证责任由你承担；本仓库不内置任何第三方载荷。"
