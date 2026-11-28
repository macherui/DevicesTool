#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
gen_launcher_icons.py — 从一张 PNG 母图生成 Devices Tool 的全套启动图标资源。

什么时候跑：换了 App 图标母图之后（设计稿导出的方形 PNG，内容是一整块圆角图标，
四周带黑色留白），执行：

    python scripts/gen_launcher_icons.py --source <母图.png>

脚本全过程可复现，不依赖任何手工 PS 操作：

1. 去黑边
   按亮度阈值（> 24）求「非黑」内容的 bounding box → 裁掉四周黑边 → 居中裁成正方形。
   此时方块的四角还在圆角之外（仍是黑底），所以再做一次「黑底反预乘」：
   圆角处的像素其实是 pixel = alpha × 本色（底色纯黑），用邻域最大亮度估计本色亮度，
   得到 alpha = luma / 本色亮度，颜色再除以 alpha 还原，于是四角变成**透明**而不是黑，
   边缘也不会出现黑边/暗边。最后强制校验：结果是正方形、四角 alpha == 0。

2. 生成位图资源（密度无关，尺寸来自 DENSITIES）
     mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png         48 / 72 / 96 / 144 / 192
     mipmap-{...}/ic_launcher_round.png                              同上（同一张图，圆形遮罩交给系统）
     drawable-{...}/ic_launcher_foreground.png    108dp 画布 108 / 162 / 216 / 324 / 432
     drawable-{...}/ic_launcher_monochrome.png    同上（Android 13 主题图标单色层）

   自适应图标的前景**只放母图里的白色图形**（手机 + MI + 扳手），不放整块橙底：
   橙色底板已经由 ic_launcher_background.xml 的渐变提供，整块塞进前景会在渐变上
   露出一块色差方块。图形按官方安全圆（直径 66dp）内切定位，任何形状的遮罩都不会切角；
   想回到「整块 artwork 缩到画布 65% 居中」的旧式做法，加 --foreground artwork。

3. 写 res/drawable/ic_launcher_background.xml（#FFB100 → #FF4D00 线性渐变）。

不产生的资源（保持仓库现状，别的手工资源）：
  res/drawable/ic_about_logo.png     关于页/欢迎页用的旧版 logo，本脚本不再覆盖；
  res/values/ic_launcher_background.xml  模板遗留的 @color 值，启动图标并未引用它。

用法：
  python scripts/gen_launcher_icons.py --source icon.png
  python scripts/gen_launcher_icons.py --source icon.png --foreground artwork
"""
from __future__ import annotations

import argparse
import math
import os

import numpy as np
from PIL import Image, ImageFilter

# ---------------------------------------------------------------- 常量

#: 亮度过阈值才算「内容」，低于此值当成黑边（母图黑底实测亮度 0~3）
LUMA_THRESHOLD = 24.0
#: 邻域最大亮度低于此值 → 该像素确定在图标外（alpha = 0）
BACKDROP_LEVEL = 40.0
#: 传统图标边长（px）
DENSITIES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}
#: 自适应图标画布 = 108dp，各密度对应的像素边长为 density * 108 / 160
CANVAS_DP = 108.0
#: 官方安全区：108dp 画布里居中的 66dp 圆（半径 33dp）；这里留 0.5dp 给反锯齿
SAFE_RADIUS_DP = 32.5
#: --foreground artwork 时整块 artwork 占画布的比例
ARTWORK_CANVAS_RATIO = 0.65
#: 背景渐变色（与母图同调：左上浅橙 → 右下深橙）
GRADIENT_START = "#FFB100"
GRADIENT_END = "#FF4D00"

REPO_ROOT = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
RES_DIR = os.path.join(REPO_ROOT, "app", "src", "main", "res")


# ---------------------------------------------------------------- 1. 去黑边

def _luma(rgb: np.ndarray) -> np.ndarray:
    """BT.601 亮度，rgb 为 float32 (h, w, 3)。"""
    return rgb[..., 0] * 0.299 + rgb[..., 1] * 0.587 + rgb[..., 2] * 0.114


def _max_filter(arr: np.ndarray, size: int) -> np.ndarray:
    """对 (h, w) uint8 做形态学膨胀（取邻域最大值），用来估计「不含黑底时的亮度」。"""
    img = Image.fromarray(arr.astype(np.uint8), "L")
    return np.asarray(img.filter(ImageFilter.MaxFilter(size))).astype(np.float32)


def _min_filter(arr: np.ndarray, size: int) -> np.ndarray:
    """形态学腐蚀（取邻域最小值）。"""
    img = Image.fromarray(arr.astype(np.uint8), "L")
    return np.asarray(img.filter(ImageFilter.MinFilter(size))).astype(np.float32)


def crop_black_border(src: Image.Image) -> Image.Image:
    """裁掉四周黑边 + 还原圆角处的 alpha，返回正方形 RGBA 图。"""
    rgb = np.asarray(src.convert("RGB")).astype(np.float32)
    luma = _luma(rgb)

    ys, xs = np.nonzero(luma > LUMA_THRESHOLD)
    if xs.size == 0:
        raise SystemExit("!! 母图里找不到任何亮度 > %.0f 的像素，检查 --source 是否给对" % LUMA_THRESHOLD)
    x0, x1, y0, y1 = int(xs.min()), int(xs.max()) + 1, int(ys.min()), int(ys.max()) + 1

    # 居中裁成正方形（母图内容不严格等宽高时取短边，避免多留一条边）
    w, h = x1 - x0, y1 - y0
    side = min(w, h)
    cx, cy = (x0 + x1) // 2, (y0 + y1) // 2
    x0, y0 = cx - side // 2, cy - side // 2
    x1, y1 = x0 + side, y0 + side

    rgb_c = rgb[y0:y1, x0:x1]
    luma_c = luma[y0:y1, x0:x1]

    # 邻域最大亮度 ≈ 该像素若是实心时的本色亮度（母图是「亮色图形压纯黑底」）
    local = _max_filter(luma_c, 5)
    alpha = np.clip(luma_c / np.maximum(local, 1.0), 0.0, 1.0)
    alpha[local < BACKDROP_LEVEL] = 0.0

    # 图形内部（离图标边缘 >= 1px 的地方）一律不透，避免白色图形边缘被误判成半透明
    solid = _min_filter((luma_c > LUMA_THRESHOLD).astype(np.uint8) * 255, 3) > 127
    alpha[solid] = 1.0

    # 反预乘：pixel = alpha × color（底色纯黑）⇒ color = pixel / alpha
    safe = np.maximum(alpha, 1e-3)[..., None]
    color = np.clip(rgb_c / safe, 0.0, 255.0)
    color = np.where(alpha[..., None] >= 0.996, rgb_c, color)

    color[alpha <= 0.0] = 0.0   # 全透明像素的颜色清零，避免缩放时串色

    out = np.dstack([color, alpha * 255.0]).round().clip(0, 255).astype(np.uint8)
    return Image.fromarray(out, "RGBA")


def check_result(art: Image.Image) -> dict:
    """校验：正方形、四角透明（不是黑）。"""
    w, h = art.size
    if w != h:
        raise SystemExit("!! 裁剪结果不是正方形：%dx%d" % (w, h))
    px = np.asarray(art)
    corners = {
        "左上": px[0, 0].tolist(),
        "右上": px[0, -1].tolist(),
        "左下": px[-1, 0].tolist(),
        "右下": px[-1, -1].tolist(),
    }
    for name, (r, g, b, a) in corners.items():
        if a > 8:
            raise SystemExit("!! 裁剪后 %s 角仍不透明：%s" % (name, (r, g, b, a)))
    return corners


# ---------------------------------------------------------------- 2. 缩放 / 排版

def resize_rgba(img: Image.Image, size: int) -> Image.Image:
    """带 alpha 的高质量缩放：先预乘再 LANCZOS，避免边缘出现暗边。"""
    return img.convert("RGBa").resize((size, size), Image.LANCZOS).convert("RGBA")


def extract_glyph(art: Image.Image) -> Image.Image:
    """从 artwork 里抠出白色图形（手机 + MI + 扳手），返回白字透明底 RGBA。"""
    a = np.asarray(art).astype(np.float32)
    rgb, al = a[..., :3], a[..., 3] / 255.0
    # 橙色底色三通道里 B 最低（< 60），白色图形三通道都接近 255
    min_ch = rgb.min(axis=2)
    white = np.clip((min_ch - 60.0) / (235.0 - 60.0), 0.0, 1.0) * al

    ys, xs = np.nonzero(white > 0.08)
    if xs.size == 0:
        raise SystemExit("!! 母图里找不到白色图形，--foreground artwork 可绕过这一步")
    box = (int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1)
    out = np.dstack([
        np.full(white.shape, 255.0),   # 纯白：不把底色的橙带进边缘
        np.full(white.shape, 255.0),
        np.full(white.shape, 255.0),
        white * 255.0,
    ]).round().clip(0, 255).astype(np.uint8)
    glyph = Image.fromarray(out, "RGBA").crop(box)
    print("     白色图形 bbox %dx%d，占母图 %.0f%%" % (glyph.width, glyph.height,
                                                100.0 * max(glyph.size) / art.width))
    return glyph


def fit_into_safe_circle(glyph: Image.Image, canvas: int) -> Image.Image:
    """把图形内切进画布中央的安全圆（半径 SAFE_RADIUS_DP 的 dp 值），返回 canvas×canvas 透明底。

    归一化用的是**真实墨迹**到中心的最远距离（不是外接矩形的对角线）：
    图形本身是圆角矩形，外接矩形四个角其实没有墨，按对角线缩放会白白小一圈。
    """
    alpha = np.asarray(glyph)[..., 3].astype(np.float32) / 255.0
    ys, xs = np.nonzero(alpha > 0.08)
    cx, cy = (xs.min() + xs.max()) / 2.0, (ys.min() + ys.max()) / 2.0
    ink_radius = float(np.hypot(xs - cx, ys - cy).max())
    scale = (SAFE_RADIUS_DP * canvas / CANVAS_DP) / ink_radius
    w = max(1, round(glyph.width * scale))
    h = max(1, round(glyph.height * scale))
    layer = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    layer.paste(glyph.resize((w, h), Image.LANCZOS), ((canvas - w) // 2, (canvas - h) // 2))
    return layer


def place_artwork(art: Image.Image, canvas: int, ratio: float = ARTWORK_CANVAS_RATIO) -> Image.Image:
    """整块 artwork 缩到画布的 ratio 并居中（--foreground artwork）。"""
    side = max(1, round(canvas * ratio))
    layer = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    off = (canvas - side) // 2
    layer.paste(resize_rgba(art, side), (off, off))
    return layer


# ---------------------------------------------------------------- 3. 背景 XML

BACKGROUND_XML = """<?xml version="1.0" encoding="utf-8"?>
<!--
  启动图标底色：与母图同调的线性渐变（左上 %(start)s → 右下 %(end)s）。
  由 scripts/gen_launcher_icons.py 生成，改配色请改脚本里的 GRADIENT_START / GRADIENT_END。
  自适应图标只显示画布中央 72/108 的遮罩区域，渐变铺满 108×108 整块画布即可。
-->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="0"
                android:startY="0"
                android:endX="108"
                android:endY="108">
                <item
                    android:offset="0.0"
                    android:color="%(start)s" />
                <item
                    android:offset="1.0"
                    android:color="%(end)s" />
            </gradient>
        </aapt:attr>
    </path>
</vector>
"""


def write_background_xml(res_dir: str) -> str:
    path = os.path.join(res_dir, "drawable", "ic_launcher_background.xml")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(BACKGROUND_XML % {"start": GRADIENT_START, "end": GRADIENT_END})
    return path


# ---------------------------------------------------------------- 4. main

def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="从母图生成 Devices Tool 启动图标资源")
    ap.add_argument("--source", required=True, help="母图 PNG 路径（正方形，四周可带黑边）")
    ap.add_argument("--foreground", choices=("glyph", "artwork"), default="glyph",
                    help="自适应图标前景：glyph=只放白色图形（默认）；artwork=整块图 65%% 居中")
    ap.add_argument("--preview", default="", help="可选：把裁剪结果另存一份到该路径，便于肉眼核对")
    args = ap.parse_args(argv)

    if not os.path.isfile(args.source):
        raise SystemExit("!! 母图不存在：%s" % args.source)
    if not os.path.isdir(RES_DIR):
        raise SystemExit("!! 未找到 res 目录：%s" % RES_DIR)

    src = Image.open(args.source)
    print("母图 %s  %dx%d  %s" % (os.path.basename(args.source), src.width, src.height, src.mode))

    art = crop_black_border(src)
    corners = check_result(art)
    print("裁剪后 %dx%d（正方形），四角 RGBA：" % art.size)
    for name, rgba in corners.items():
        print("   %s %s  (alpha %d → 透明，无黑边)" % (name, rgba, rgba[3]))

    if args.preview:
        os.makedirs(os.path.dirname(os.path.abspath(args.preview)), exist_ok=True)
        art.save(args.preview)

    glyph = extract_glyph(art)

    written = []
    for density, size in DENSITIES.items():
        out_dir = os.path.join(RES_DIR, "mipmap-" + density)
        os.makedirs(out_dir, exist_ok=True)
        icon = resize_rgba(art, size)
        icon.save(os.path.join(out_dir, "ic_launcher.png"))
        icon.save(os.path.join(out_dir, "ic_launcher_round.png"))
        written.append(("mipmap-%s/ic_launcher.png" % density, size))
        written.append(("mipmap-%s/ic_launcher_round.png" % density, size))

        canvas = round(size * CANVAS_DP / 48.0)   # 48px 对应 mdpi 的 108dp 画布
        draw_dir = os.path.join(RES_DIR, "drawable-" + density)
        os.makedirs(draw_dir, exist_ok=True)

        if args.foreground == "artwork":
            fg = place_artwork(art, canvas)
        else:
            fg = fit_into_safe_circle(glyph, canvas)
        fg.save(os.path.join(draw_dir, "ic_launcher_foreground.png"))
        written.append(("drawable-%s/ic_launcher_foreground.png" % density, canvas))

        mono = fg.copy()
        mono_rgba = np.asarray(mono).copy()
        mono_rgba[..., 0:3] = 0        # 纯黑，颜色由系统主题着色
        Image.fromarray(mono_rgba, "RGBA").save(
            os.path.join(draw_dir, "ic_launcher_monochrome.png"))
        written.append(("drawable-%s/ic_launcher_monochrome.png" % density, canvas))

    bg = write_background_xml(RES_DIR)
    written.append((os.path.relpath(bg, REPO_ROOT), 108))

    print("\n生成 %d 个文件（%s）：" % (len(written), RES_DIR))
    for rel, px in written:
        print("   %-46s %4dpx" % (rel, px))
    print("> done.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
