# NOTICE

本仓库包含的第三方代码与二进制，及其许可证。**容器许可证**（本仓库自有部分）见 [LICENSE](LICENSE)（GPL-3.0）。

## 随 APK 分发的第三方二进制

| 目录 / 文件 | 来源 | 数量 | 许可证 | 说明 |
|---|---|---|---|---|
| `app/src/main/assets/temproot/payloads/libksu_*.so` | [hmascs/KSuRoot](https://github.com/hmascs/KSuRoot/) | **115 个 / 16,062,884 B** | **Apache-2.0** | 「临时 Root」页的内置提权载荷。**字节与上游一致，未做任何修改**；逐条 sha256 见下表与 `assets/temproot/payloads.json` |
| `app/src/main/jniLibs/{arm64-v8a,armeabi-v7a}/libadb.so` | [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku) v13.6.0 | **2 个 ABI / 153,416 B** | Apache-2.0 | 无线调试（SPAKE2 配对）用原生库，从官方 APK 原样提取；x86 / x86_64 两份（248,036 B）已从仓库删除（`abiFilters` 本来就不打包它们） |

### 曾内置、现已改为导入：pyb110 RealCred（v2.13）

- **上游**：CVE-2026-99491 研究仓库（本地 `_re/cve/CVE-2026-99491-main`）的 `tools/realcred/exp`
- **二进制**：`exp`，**2,299,064 B**，ELF64 aarch64 静态可执行，sha256
  `9f013ba331cc300fa5cc7078f7998c2d9b1f234a9848d383bbf779b2ece8e56a`
- **随附配置**：`tools/realcred/pyb110-61821-cve99491-profile.json`，**3,420 B**，sha256
  `43c82e44d02bfe74388bf4d82426d50cd047f412fe21a240424e2d91eb6e49ff`
- **许可证**：上游仓库 `LICENSE` 标示 **GPL-2.0-only**，与本项目的 GPL-3.0 不兼容（全文见
  [LICENSES/GPL-2.0.txt](LICENSES/GPL-2.0.txt)）
- **变化**：`app/src/main/assets/temproot/pyb110-61821/`（`exp` + `profile.json`）**已从仓库删除**，
  **不再随 APK 分发**；改为与 prague / xring 相同的「导入链路包」（`scripts/build_temproot_pack.sh --family pyb110`
  仍可从 `_re/cve` 生成导入包）。APK 里因此不再包含任何 GPL-2.0-only 二进制。

### KSuRoot 载荷（v2.10 新增）

- **上游**：https://github.com/hmascs/KSuRoot/
- **快照**：`KSuRoot-main.zip`（2026-09-29，sha256 `AE24388FEA5ED0E21EF4F344DB59CB05E7A6F60742C6BF052CE8F2B3413440FC`）
- **许可证**：Apache-2.0，全文见 [LICENSES/KSuRoot-Apache-2.0.txt](LICENSES/KSuRoot-Apache-2.0.txt)（上游 `LICENSES/Apache-2.0.txt` 原样转载）
- **内置范围**：只复制了 `libksu_*` 前缀的 **115 个** ARM64 载荷（全部是 `ET_DYN` 共享对象，
  调用方式 `LD_PRELOAD=<payload> /system/bin/id`），**全部可索引**。文件字节与上游逐字节一致
  （复制时用 sha256 核对），清单见 `app/src/main/assets/temproot/payloads.json`（每条带 `file` /
  `vendor` / `device` / `kernelHint` / `tag` / `size` / `sha256` / `command` / `license` / `upstream`）。
- **上游另有 3 个文件没有内置**（合计 256,840 B）：`libksu_mi_sm8550_a.so` / `sm8650` / `sm8750` 只有
  `<vendor>_<device>_<tag>` 三段、**没有内核提示段**（第 3 段 `a` 是变体字母），
  按本项目既有的文件名规则解析不出来。应用**不替它们猜**一个 `any`（那会让一条不针对任何内核的
  载荷在任意内核上被选中）；它们登记的是 SoC（`sm8550` …）而匹配用的是 `ro.product.device`，
  永远匹配不到真机，却白占 APK 体积，所以**不再随 APK 发布**（assets 与清单里都没有）。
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

## 衍生代码（源码级，逐文件）

许可证一栏以**文件头原文**为准，不按目录笼统归类。

| 文件 | 来源仓库 | 许可证（文件头原文） |
|---|---|---|
| `ui/component/miuix/effect/`（7 个文件） | HyperNavBar → HyperMusicCover → 本项目 | **Apache-2.0**（`SPDX-License-Identifier: Apache-2.0`） |
| `ui/welcome/GlowPainter.kt` | ReChronoRain/HyperCeiler（`library/provision/.../renderengine/GlowPainter.java`） | **AGPL-3.0** |
| `res/raw/glow.glsl` | 文件自身无许可证头；由 `GlowPainter.kt` 读取 | 随 `GlowPainter.kt`（AGPL-3.0）一并移植 |
| `res/drawable/welcome_next.xml` | HyperCeiler（`library/provision/.../drawable/provision_next_lite.xml`） | **AGPL-3.0**（文件头写明 *Unchanged*） |
| `res/drawable/welcome_next_arrow.xml` | HyperCeiler | **AGPL-3.0**（文件头保留完整 AGPL 声明） |
| `ui/welcome/Condense.kt` | HuanCheng65/Oolong（`app/src/main/java/oolong/client/ui/widgets/compose/Condense.kt`） | **GPL-3.0** |
| `ui/welcome/WelcomeScreen.kt` | zyl6932/HyperMusicCover（`app/src/main/java/com/os4/musiccover/ui/welcome/WelcomeScreen.kt`） | 上游许可证未核实，以其仓库为准 |
| `ui/screen/OobeScreen.kt` | 本项目自有（包一层主题底色 + 接 `WelcomeScreen`） | GPL-3.0（本项目） |
| `ui/util/SeamlessNavigation.kt` | ColdP/HyperChanger 1.2.2（`SharedViewTransitions.kt` + `SeamlessCard.kt`） | **AGPL-3.0-or-later** |
| `ui/util/MomentumPredictiveBack.kt` | ColdP/HyperChanger（`btm.m.liquidglass.MomentumPredictiveBack`） | 文件头未写许可证；上游 HyperChanger 为 **AGPL-3.0-or-later** |
| `romquery/RomApi.kt`、`RomCrypto.kt`、`RomDeviceInfo.kt`、`RomDevices.kt`、`RomLoginApi.kt`、`RomOtaMeta.kt`、`RomPassport.kt`、`RomXms.kt` | YuKongA/Updater-KMP | **上游许可证未核实，以其仓库为准** |
| `ui/util/PageScaffold.kt` 等页面框架 | 本项目自有（参考 MIUIX 示例） | GPL-3.0 |

`OobeScreen.kt` / `WelcomeScreen.kt` 的网格与入场动效来源在文件头里写得很清楚：版式网格来自 HyperCeiler 的
provision 页，入场时序来自 Oolong 的 landing 页（`ui/welcome/WelcomeScreen.kt` 的 KDoc）。

## 许可证全文

| 许可证 | 文件 | 来源 |
|---|---|---|
| GPL-3.0 | [LICENSE](LICENSE) | 本项目容器许可证 |
| Apache-2.0（KSuRoot 载荷） | [LICENSES/KSuRoot-Apache-2.0.txt](LICENSES/KSuRoot-Apache-2.0.txt) | 上游 `LICENSES/Apache-2.0.txt` 原样转载 |
| **AGPL-3.0** | [LICENSES/AGPL-3.0.txt](LICENSES/AGPL-3.0.txt) | <https://www.gnu.org/licenses/agpl-3.0.txt>（34,523 B，sha256 `0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0`） |
| **GPL-2.0** | [LICENSES/GPL-2.0.txt](LICENSES/GPL-2.0.txt) | <https://www.gnu.org/licenses/gpl-2.0.txt>（17,984 B，sha256 `edaef632cbb643e4e7a221717a6c441a4c1a7c918e6e4d56debc3d8739b233f6`） |

## 依赖（Maven）

MIUIX（`miuix-ui` / `miuix-preference` / `miuix-icons-symbol` / `miuix-blur` / `miuix-material` / `miuix-glass`）、
`backdrop`、AndroidX、Shizuku API、conscrypt-android 均为 **Apache-2.0**，与 GPL-3.0 兼容。
完整清单与用途见 [README.md](README.md) 的「致谢」表。

## 不包含什么

- **不包含**月虹提权助手（yuehong-privilege-assistant，MPL-2.0）的任何代码或二进制；
  只参考了它的**架构与文件名格式**（`libksu_<vendor>_<device>_<hint>[_<tag>].so`）。
- **不包含** GhostKey、DirtyFrag VR / DFRoot 的任何文件。
- **不包含**任何联网上报、遥测或用户数据采集代码。
