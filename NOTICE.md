# NOTICE

本仓库包含的第三方代码与二进制，及其许可证。**容器许可证**（本仓库自有部分）见 [LICENSE](LICENSE)（GPL-3.0）。

## 随 APK 分发的第三方二进制

| 目录 / 文件 | 来源 | 数量 | 许可证 | 说明 |
|---|---|---|---|---|
| `app/src/main/assets/temproot/payloads/libksu_*.so` | [hmascs/KSuRoot](https://github.com/hmascs/KSuRoot/) | **118 个 / 16,319,724 B** | **Apache-2.0** | 「临时 Root」页的内置提权载荷。**字节与上游一致，未做任何修改**；逐条 sha256 见下表与 `assets/temproot/payloads.json` |
| `app/src/main/jniLibs/*/libadb.so` | [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku) v13.6.0 | 4 个 ABI | Apache-2.0 | 无线调试（SPAKE2 配对）用原生库，从官方 APK 原样提取 |

### KSuRoot 载荷（v2.10 新增）

- **上游**：https://github.com/hmascs/KSuRoot/
- **快照**：`KSuRoot-main.zip`（2026-09-29，sha256 `AE24388FEA5ED0E21EF4F344DB59CB05E7A6F60742C6BF052CE8F2B3413440FC`）
- **许可证**：Apache-2.0，全文见 [LICENSES/KSuRoot-Apache-2.0.txt](LICENSES/KSuRoot-Apache-2.0.txt)（上游 `LICENSES/Apache-2.0.txt` 原样转载）
- **内置范围**：只复制了 `libksu_*` 前缀的 118 个 ARM64 载荷（全部是 `ET_DYN` 共享对象，
  调用方式 `LD_PRELOAD=<payload> /system/bin/id`）。文件字节与上游逐字节一致（复制时用 sha256 核对），
  清单见 `app/src/main/assets/temproot/payloads.json`（每条带 `file` / `vendor` / `device` /
  `kernelHint` / `tag` / `size` / `sha256` / `command` / `license` / `upstream`）。
- **可索引 115 条 / 3 条如实拒绝**：`libksu_mi_sm8550_a.so` / `sm8650` / `sm8750` 只有
  `<vendor>_<device>_<tag>` 三段、**没有内核提示段**（第 3 段 `a` 是变体字母），
  按本项目既有的文件名规则解析不出来。应用**不替它们猜**一个 `any`（那会让一条不针对任何内核的
  载荷在任意内核上被选中），而是把它们列进页面的「未纳入索引」并记录原因。
  这 3 个文件仍然随 APK 发布、sha256 照常登记。
- **明确排除**（**没有**复制、**没有**打包）：
  - **GhostKey**：上游没有任何正式 `LICENSE` 文件，README 的「授权研究 / 自用」说明不等同于开源许可证；
  - **DirtyFrag VR / DFRoot**：上游仓库标示 **GPL-2.0**，其义务无法在本项目的 GPL-3.0 之外消解。
- **用途限制**：仅用于用户**自有设备**的自助提权；不采集、不上传、不联网，失败与刷写流程完全解耦。
  详见 [SECURITY.md](SECURITY.md) 的「内置载荷来自 KSuRoot（Apache-2.0）」一节。

#### 校验方式

```bash
# 逐条核对内置载荷的 sha256（清单是唯一事实来源）
python - <<'PY'
import hashlib, json, pathlib
root = pathlib.Path("app/src/main/assets/temproot")
doc = json.loads((root / "payloads.json").read_text(encoding="utf-8"))
bad = []
for item in doc["payloads"]:
    data = (root / "payloads" / item["file"]).read_bytes()
    if hashlib.sha256(data).hexdigest() != item["sha256"] or len(data) != item["size"]:
        bad.append(item["file"])
print("checked", len(doc["payloads"]), "mismatch", bad)
PY
```

## 衍生代码（源码级）

| 目录 | 来源 | 许可证 |
|---|---|---|
| `app/src/main/.../ui/component/miuix/effect/` | HyperNavBar → HyperMusicCover | Apache-2.0（文件头保留声明） |
| `app/src/main/.../ui/welcome/`、`res/raw/glow.glsl` | HyperMusicCover | Apache-2.0（按兼容方式移植） |
| `app/src/main/.../ui/util/SeamlessNavigation.kt`、`MomentumPredictiveBack.kt` | ColdP/HyperChanger | Apache-2.0 |
| `app/src/main/.../ui/util/PageScaffold.kt` 等页面框架 | 本项目自有（参考 MIUIX 示例） | GPL-3.0 |

## 依赖（Maven）

MIUIX（`miuix-ui` / `miuix-preference` / `miuix-icons-symbol` / `miuix-blur` / `miuix-material` / `miuix-glass`）、
`backdrop`、AndroidX、Shizuku API、conscrypt-android 均为 **Apache-2.0**，与 GPL-3.0 兼容。
完整清单与用途见 [README.md](README.md) 的「致谢」表。

## 不包含什么

- **不包含**月虹提权助手（yuehong-privilege-assistant，MPL-2.0）的任何代码或二进制；
  只参考了它的**架构与文件名格式**（`libksu_<vendor>_<device>_<hint>[_<tag>].so`）。
- **不包含** GhostKey、DirtyFrag VR / DFRoot 的任何文件。
- **不包含**任何联网上报、遥测或用户数据采集代码。
