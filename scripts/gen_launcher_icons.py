#!/usr/bin/env python3
"""
gen_launcher_icons.py — 生成 Devices Tool 传统（非自适应）启动图标 PNG。

自适应图标（API 26+）走矢量：res/mipmap-anydpi-v26/ic_launcher*.xml
（底色 ic_launcher_background.xml + 前景 ic_launcher_foreground.xml + 单色层）。
本脚本负责 API 24~25 的位图回退版本，以及「关于」页用的 ic_about_logo.png，
并保证位图与矢量是同一套几何、同一套配色。

设计（2026-11 改版）：
  - 底色由深蓝 #18233A 改为浅灰白 #F3F6FC（与关于页浅底一致）；
  - 米兔（长耳 + 圆脸 + 闪电镂空）改为深蓝 #18233A 实心，浅底上对比度足够；
  - 红围巾保持 MIUI 红 #FF4D4F；
  - 几何取自 ic_launcher_foreground.xml 的 108 单位画布，自适应图标安全区
    （中央 72/108 ≈ 0.85 缩放）不变。

输出：
  res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher[_round].png  (48/72/96/144/192)
  res/drawable/ic_about_logo.png (512)

用法：python scripts/gen_launcher_icons.py
"""
from __future__ import annotations

import os
import sys

from PIL import Image, ImageChops, ImageDraw

# --- 品牌色（与 res/drawable/ic_launcher_background.xml / ic_launcher_foreground.xml 一致） ---
BG = (0xF3, 0xF6, 0xFC)      # #F3F6FC 浅灰白底
INK = (0x18, 0x23, 0x3A)     # #18233A 米兔深蓝实心
SCARF = (0xFF, 0x4D, 0x4F)   # #FF4D4F MIUI 红围巾

# --- 几何：108 单位画布（与 ic_launcher_foreground.xml 的 pathData 逐点一致） ---
VIEWPORT = 108.0
EAR_RADIUS = 5.1
EARS = ((37.85, 48.05), (59.95, 70.15))   # 各耳的 x1 / x2
EAR_TOP = 30.2
EAR_BOTTOM = 48.9
FACE_CX, FACE_CY, FACE_R = 54.0, 59.5, 17.0
SCARF_BOX = (40.4, 71.85, 67.6, 77.8)
SCARF_RADIUS = 2.975
# 闪电镂空多边形（evenOdd 的第二个子路径）
BOLT = [
    (56.55, 47.2),
    (47.2, 59.95),
    (53.15, 59.95),
    (50.6, 70.15),
    (61.65, 58.25),
    (54.0, 58.25),
]

DENSITIES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}

ABOUT_LOGO_SIZE = 512
SUPERSAMPLE = 4          # 超采样倍数，用于抗锯齿
CORNER_RATIO = 0.22      # 圆角方块半径 / 边长（与旧图标一致）


def shape_mask(size: int, circular: bool) -> Image.Image:
    """圆角方块（或圆形）遮罩。"""
    mask = Image.new("L", (size, size), 0)
    draw = ImageDraw.Draw(mask)
    if circular:
        draw.ellipse((0, 0, size - 1, size - 1), fill=255)
    else:
        radius = int(size * CORNER_RATIO)
        draw.rounded_rectangle((0, 0, size - 1, size - 1), radius=radius, fill=255)
    return mask


def foreground(size: int) -> Image.Image:
    """米兔前景层（透明底）：耳朵 + 圆脸 + 闪电镂空 + 红围巾。"""
    scale = size / VIEWPORT
    fg = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(fg)

    # 1) 两只长耳：上圆下方
    for x1, x2 in EARS:
        draw.ellipse(
            [x1 * scale, (EAR_TOP - EAR_RADIUS) * scale, x2 * scale,
             (EAR_TOP + EAR_RADIUS) * scale],
            fill=INK + (255,),
        )
        draw.rectangle(
            [x1 * scale, EAR_TOP * scale, x2 * scale, EAR_BOTTOM * scale],
            fill=INK + (255,),
        )

    # 2) 圆脸
    draw.ellipse(
        [(FACE_CX - FACE_R) * scale, (FACE_CY - FACE_R) * scale,
         (FACE_CX + FACE_R) * scale, (FACE_CY + FACE_R) * scale],
        fill=INK + (255,),
    )

    # 3) 红围巾
    draw.rounded_rectangle(
        [SCARF_BOX[0] * scale, SCARF_BOX[1] * scale,
         SCARF_BOX[2] * scale, SCARF_BOX[3] * scale],
        radius=SCARF_RADIUS * scale,
        fill=SCARF + (255,),
    )

    # 4) 闪电镂空：把 alpha 抠掉（等价于矢量里的 evenOdd 子路径）
    hole = Image.new("L", (size, size), 0)
    ImageDraw.Draw(hole).polygon(
        [(x * scale, y * scale) for x, y in BOLT], fill=255
    )
    fg.putalpha(ImageChops.subtract(fg.getchannel("A"), hole))
    return fg


def render(size: int, circular: bool) -> Image.Image:
    """渲染单张图标：超采样绘制 → LANCZOS 降采样。"""
    big = size * SUPERSAMPLE
    tile = Image.new("RGBA", (big, big), BG + (255,))
    tile = Image.alpha_composite(tile, foreground(big))
    tile.putalpha(shape_mask(big, circular))
    return tile.resize((size, size), Image.LANCZOS)


def main() -> int:
    script_dir = os.path.dirname(os.path.abspath(__file__))
    res_dir = os.path.normpath(os.path.join(script_dir, "..", "app", "src", "main", "res"))

    if not os.path.isdir(res_dir):
        print(f"!! 未找到 res 目录: {res_dir}", file=sys.stderr)
        return 1

    written = 0
    for density, size in DENSITIES.items():
        out_dir = os.path.join(res_dir, f"mipmap-{density}")
        os.makedirs(out_dir, exist_ok=True)
        render(size, circular=False).save(os.path.join(out_dir, "ic_launcher.png"))
        render(size, circular=True).save(os.path.join(out_dir, "ic_launcher_round.png"))
        written += 2
        print(f"  mipmap-{density:<9} {size}x{size}  ic_launcher.png / ic_launcher_round.png")

    logo_path = os.path.join(res_dir, "drawable", "ic_about_logo.png")
    render(ABOUT_LOGO_SIZE, circular=False).save(logo_path)
    written += 1
    print(f"  drawable    {ABOUT_LOGO_SIZE}x{ABOUT_LOGO_SIZE}  ic_about_logo.png")

    print(f"> done. 共生成 {written} 个文件于 {res_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
