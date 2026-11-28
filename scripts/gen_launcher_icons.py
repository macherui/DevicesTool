#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
gen_launcher_icons.py — 从一张 PNG 母图生成 Devices Tool 的全套启动图标资源
（含 OOBE 欢迎页 / 关于页的方形 logo）。

什么时候跑：换了 App 图标母图之后，执行

    python scripts/gen_launcher_icons.py                 # 用仓库里的母图
    python scripts/gen_launcher_icons.py --source 新母图.png

母图有两种形态，脚本都认：

（1）**设计稿导出的方形 PNG，四周带黑色留白**（旧流程）：按亮度阈值（> 24）求「非黑」内容的
   bounding box → 裁掉四周黑边 → 居中裁成正方形；再把圆角处的「黑底」反预乘还原成透明
   （pixel = alpha × 本色，alpha = luma / 邻域最大亮度），四角因此变成透明而不是黑边。
（2）**已经带透明四角的 108dp artwork**（仓库里的 scripts/icon_source.png，默认母图）：
   直接用，不再裁边。

之后：

1. 拆层
   - **字形层**：母图里的白色墨迹（手机轮廓 + MI + 扳手），白字透明底；
   - **背景层**：橙色底用二次多项式拟合出一个平滑模型（白色墨迹所在的像素不参与拟合），
     于是背景能在任意尺寸重建，而字形可以**单独重新摆放**——这是「重新居中」的前提。
   - **形状**：母图自身的 alpha 通道就是圆角方块的形状，直接取用（缩放时不会变形）。

2. 居中（v2.5 修正：按手机轮廓，而不是全部墨迹的外接框）
   旧版按「手机 + MI + 扳手」的整体外接框归一化并居中；扳手向右下方伸出，把外接框拉长，
   于是视觉主体（手机）被挤到偏左偏上，看起来是歪的。新版改为：

   a. **手机轮廓**：对白色像素做「逐行最左 / 最右」「逐列最上 / 最下」投影，
      取每条投影里**最长的一段连续常值**（= 手机那条直边），四条直边围出手机外框；
      启发式失败时退回「墨迹外接框」，并在日志里说明。
   b. **先定缩放**：所有墨迹到**手机中心**的最远半径 ≤ 安全圆半径 × 0.95
      （安全圆 = 108dp 画布里居中的 66dp 圆，任何形状的遮罩都不会切角）。
   c. **再居中**：把手机外框中心对齐到画布中心。扳手允许溢出手机矩形（本来就在右下），
      但仍在安全圆内。

3. 生成资源（尺寸来自 DENSITIES，108dp 画布 = density × 108 / 160）

     mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png          48 / 72 / 96 / 144 / 192
     mipmap-{...}/ic_launcher_round.png                               同上（圆形遮罩交给系统）
     drawable-{...}/ic_launcher_foreground.png     108dp 画布 108 / 162 / 216 / 324 / 432
     drawable-{...}/ic_launcher_monochrome.png     同上（Android 13 主题图标单色层）
     drawable/ic_about_logo.png                    512×512 方形 logo（OOBE 欢迎页 + 关于页）

   自适应图标的前景**只放白色图形**，不放整块橙底：橙色底板已经由
   ic_launcher_background.xml 的渐变提供，整块塞进前景会在渐变上露出一块色差方块。
   位图图标（API < 26 用）才是「橙底 + 白字形」的完整 square，两者用同一套居中规则合成，
   所以老机器和新机器的图标构图完全一致。

   默认还会写 res/drawable/ic_launcher_background.xml（#FFB100 → #FF4D00 线性渐变），
   内容不变；加 --no-background 可跳过。

4. 出图核对
   --centering-preview PATH  输出「旧居中 vs 新居中」并排对比图（含 72dp 圆形遮罩画中画），
                             用于肉眼确认「手机左右留白接近、扳手不贴边、不切角」。

全过程可复现：同一张母图跑两次，所有输出文件的 sha256 一致（无随机、无时间戳）。

用法：
    python scripts/gen_launcher_icons.py
    python scripts/gen_launcher_icons.py --source icon.png
    python scripts/gen_launcher_icons.py --centering-preview app/build/screenshots/icon-centering.png
    python scripts/gen_launcher_icons.py --foreground artwork
"""
from __future__ import annotations

import argparse
import os

import numpy as np
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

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
#: 所有墨迹的最远半径 ≤ 安全半径 × 该系数（先定缩放再居中，保证不切角）
SAFE_FILL = 0.95
#: 启动器实际显示的遮罩直径（72dp 圆），只用于预览图
MASK_DP = 72.0
#: 白墨迹阈值：三通道最小值高于此值才算「白」（橙底 B 通道只有 0~20）
WHITE_MIN_CHANNEL = 100.0
#: 拟合背景时把白墨迹周围扩这么多像素一起排除（反锯齿边缘会把拟合带偏）
INK_EXCLUDE_DILATE = 9
#: 方形 logo（欢迎页 / 关于页）的边长与「字号权重」：字形相对 108dp 画布整体放大多少
LOGO_SIZE = 512
LOGO_SCALE = 1.16
#: --foreground artwork 时整块 artwork 占画布的比例
ARTWORK_CANVAS_RATIO = 0.65
#: 背景渐变色（与母图同调：左上浅橙 → 右下深橙）
GRADIENT_START = "#FFB100"
GRADIENT_END = "#FF4D00"
#: 手机外框启发式的护栏：直边至少要这么长（占短边比例），否则认为没找到
PHONE_EDGE_MIN_RATIO = 0.18
#: 手机外框启发式的护栏：外框尺寸至少这么大（占画布比例），否则认为没找到
PHONE_BOX_MIN_RATIO = 0.30

REPO_ROOT = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
RES_DIR = os.path.join(REPO_ROOT, "app", "src", "main", "res")
#: 默认母图：108dp artwork（432×432，透明四角）。原始设计稿（1024 带黑边）未入库，
#: 这份是从上一版生成结果反推、保证脚本可复现用的母图；换新设计稿时用 --source 覆盖。
DEFAULT_SOURCE = os.path.join(REPO_ROOT, "scripts", "icon_source.png")


# ---------------------------------------------------------------- 1. 读母图 / 去黑边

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


def _has_transparent_margin(px: np.ndarray) -> bool:
    """四角 alpha 是不是 0（= 已经是带透明四角的 RGBA artwork）。"""
    return all(px[y, x, 3] <= 8 for y, x in ((0, 0), (0, -1), (-1, 0), (-1, -1)))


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


def load_artwork(path: str) -> Image.Image:
    """读母图：带黑边的设计稿先裁边，已经是透明四角的 artwork 直接用。"""
    src = Image.open(path)
    print("母图 %s  %dx%d  %s" % (os.path.basename(path), src.width, src.height, src.mode))
    rgba = np.asarray(src.convert("RGBA"))
    if _has_transparent_margin(rgba):
        print("   四角透明 → 当作 108dp artwork 直接使用（不再去黑边）")
        art = src.convert("RGBA")
        if art.width != art.height:
            raise SystemExit("!! artwork 母图必须是正方形：%dx%d" % art.size)
        return art
    print("   四角不透明 → 按黑边处理（裁边 + 反预乘还原圆角 alpha）")
    return crop_black_border(src)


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


# ---------------------------------------------------------------- 2. 拆层（字形 / 背景 / 形状）

def resize_rgba(img: Image.Image, size: int) -> Image.Image:
    """带 alpha 的高质量缩放：先预乘再 LANCZOS，避免边缘出现暗边。"""
    return img.convert("RGBa").resize((size, size), Image.LANCZOS).convert("RGBA")


def extract_glyph(art: Image.Image) -> Image.Image:
    """从 artwork 里抠出白色图形（手机 + MI + 扳手），返回白字透明底 RGBA（裁到墨迹外接框）。"""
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


class BackgroundModel:
    """橙色底的平滑模型（二次多项式，归一化坐标）。

    字形要重新居中，背景就必须能「擦掉字再重画」，所以不存像素而存一个光滑模型：
    拟合时只取「不透明 + 不是白墨迹」的像素，因此背景的形状/渐变都被保留，
    而白字所在的像素由模型补出来（这些位置永远会被新的白字盖住）。
    """

    def __init__(self, coef: np.ndarray):
        self.coef = coef

    @staticmethod
    def _terms(u: np.ndarray, v: np.ndarray) -> np.ndarray:
        return np.stack([np.ones_like(u), u, v, u * v, u * u, v * v], axis=-1)

    @classmethod
    def fit(cls, art: Image.Image) -> "BackgroundModel":
        a = np.asarray(art).astype(np.float64)
        rgb, al = a[..., :3], a[..., 3] / 255.0
        h, w = al.shape
        white = (rgb.min(axis=2) > WHITE_MIN_CHANNEL).astype(np.uint8) * 255
        ink = np.asarray(
            Image.fromarray(white, "L").filter(ImageFilter.MaxFilter(INK_EXCLUDE_DILATE))
        ) > 127
        usable = (al > 0.995) & (~ink)
        ys, xs = np.nonzero(usable)
        if xs.size < 200:
            raise SystemExit("!! 背景像素太少（%d），母图可能不是「橙底 + 白字」" % xs.size)
        u = (xs + 0.5) / w
        v = (ys + 0.5) / h
        coef, *_ = np.linalg.lstsq(cls._terms(u, v), rgb[usable], rcond=None)
        resid = np.abs(cls._terms(u, v) @ coef - rgb[usable])
        print("     背景模型：%d 个采样像素，平均残差 %.1f/%.1f/%.1f，p99 %.1f/%.1f/%.1f"
              % (xs.size, *resid.mean(axis=0).round(1), *np.percentile(resid, 99, axis=0).round(1)))
        return cls(coef)

    def render(self, size: int) -> np.ndarray:
        yy, xx = np.mgrid[0:size, 0:size].astype(np.float64)
        u = (xx + 0.5) / size
        v = (yy + 0.5) / size
        return np.clip(self._terms(u, v) @ self.coef, 0.0, 255.0)


def shape_mask(art: Image.Image, size: int) -> Image.Image:
    """母图 alpha 通道 → 指定尺寸的圆角方块遮罩（保留反锯齿边缘）。"""
    al = Image.fromarray(np.asarray(art)[..., 3], "L")
    if al.size != (size, size):
        al = al.resize((size, size), Image.LANCZOS)
    return al


# ---------------------------------------------------------------- 3. 居中（手机轮廓）

def _edge_profile(mask: np.ndarray, axis: int) -> np.ndarray:
    """逐行（axis=0，按行）或逐列取最边上的墨迹坐标，返回 (n, 2) 的 [min, max]，无墨迹处为 -1。"""
    data = mask if axis == 0 else mask.T
    out = np.full((data.shape[0], 2), -1, dtype=np.int64)
    for i in range(data.shape[0]):
        idx = np.nonzero(data[i])[0]
        if idx.size:
            out[i] = (idx.min(), idx.max())
    return out


def _longest_flat_run(values: np.ndarray) -> tuple:
    """投影序列里最长的一段「连续相同值」→ (长度, 值)。手机的四条直边就是这样冒出来的。"""
    best_len, best_val = 0, None
    i, n = 0, len(values)
    while i < n:
        if values[i] < 0:
            i += 1
            continue
        j = i
        while j + 1 < n and values[j + 1] == values[i]:
            j += 1
        if j - i + 1 > best_len:
            best_len, best_val = j - i + 1, int(values[i])
        i = j + 1
    return best_len, best_val


def find_phone_frame(glyph: Image.Image, verbose: bool = True) -> tuple | None:
    """从白字里分离出**手机外框**（不含扳手），返回 (x0, y0, x1, y1)（右下开区间）。

    启发式：手机的左右边是**很长的一段竖直直边**，上下边是**很长的一段水平直边**，
    而扳手是斜的、没有长直边也没有对齐的边。所以对白像素做四个方向的投影
    （逐行最左 / 逐行最右 / 逐列最上 / 逐列最下），取每条投影里最长的一段连续常值即可。
    """
    ink = np.asarray(glyph)[..., 3].astype(np.float32) / 255.0 > 0.5
    h, w = ink.shape
    short = float(min(h, w))
    rows = _edge_profile(ink, 0)
    cols = _edge_profile(ink, 1)

    left = _longest_flat_run(rows[:, 0])
    right = _longest_flat_run(rows[:, 1])
    top = _longest_flat_run(cols[:, 0])
    bottom = _longest_flat_run(cols[:, 1])

    if verbose:
        print("     手机外框启发式：左边 %s / 右边 %s / 上边 %s / 下边 %s（长度, 坐标）"
              % (left, right, top, bottom))

    if min(left[1] if left[1] is not None else -1,
           right[1] if right[1] is not None else -1,
           top[1] if top[1] is not None else -1,
           bottom[1] if bottom[1] is not None else -1) < 0:
        return None
    if min(left[0], right[0], top[0], bottom[0]) < PHONE_EDGE_MIN_RATIO * short:
        return None

    x0, y0 = left[1], top[1]
    x1, y1 = right[1] + 1, bottom[1] + 1
    if x1 - x0 < PHONE_BOX_MIN_RATIO * w or y1 - y0 < PHONE_BOX_MIN_RATIO * h:
        return None
    return x0, y0, x1, y1


def centering(glyph: Image.Image, verbose: bool = True) -> dict:
    """算出「缩放 + 平移」：先按最远墨迹半径定缩放，再把手机外框中心对齐画布中心。

    返回 {rect, center, radius, anchor}（缩放由 [scale_for] 按目标画布算）；
    anchor 说明用的是手机轮廓还是回退的墨迹外接框。
    """
    al = np.asarray(glyph)[..., 3].astype(np.float32) / 255.0
    ys, xs = np.nonzero(al > 0.08)
    if xs.size == 0:
        raise SystemExit("!! 字形是空的")
    frame = find_phone_frame(glyph, verbose=verbose)
    if frame is not None:
        x0, y0, x1, y1 = frame
        anchor = "phone"
    else:
        x0, y0, x1, y1 = int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1
        anchor = "ink"
        if verbose:
            print("     !! 没找到可靠的手机轮廓，回退到墨迹外接框居中")
    cx, cy = (x0 + x1) / 2.0, (y0 + y1) / 2.0
    radius = float(np.hypot(xs - cx, ys - cy).max())
    return {
        "rect": (x0, y0, x1, y1),
        "center": (cx, cy),
        "radius": radius,
        "anchor": anchor,
    }


def scale_for(canvas: int, radius: float) -> float:
    """画布 canvas 上的缩放：让最远墨迹半径正好落在「安全半径 × SAFE_FILL」。"""
    safe_px = SAFE_RADIUS_DP * canvas / CANVAS_DP
    return safe_px * SAFE_FILL / radius


def place_glyph(glyph: Image.Image, canvas: int, scale: float, src_center: tuple,
                dst_center: tuple) -> Image.Image:
    """把字形按 scale 缩放、并把 src_center 落到 dst_center，贴到 canvas×canvas 透明画布上。

    先在预乘空间缩放（避免半透明边缘出现暗边），再按整数像素落位 ——
    最多半个像素的偏差（画布宽的 0.12%），肉眼与量化都看不出来。
    """
    gw, gh = glyph.size
    w = max(1, int(round(gw * scale)))
    h = max(1, int(round(gh * scale)))
    scaled = glyph.convert("RGBa").resize((w, h), Image.LANCZOS).convert("RGBA")
    ox = int(round(dst_center[0] - src_center[0] * scale))
    oy = int(round(dst_center[1] - src_center[1] * scale))
    layer = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    layer.paste(scaled, (ox, oy), scaled)
    return layer


def legacy_placement(glyph: Image.Image, canvas: int) -> tuple:
    """旧版（v2.4 及以前）的摆法：按**全部墨迹**的外接框归一化并居中，安全圆不打折。

    只用于出对比预览图（--centering-preview），生成资源不走这条路径。
    返回 (画好的层, 缩放, 中心, 外层用的外接框)。
    """
    al = np.asarray(glyph)[..., 3].astype(np.float32) / 255.0
    ys, xs = np.nonzero(al > 0.08)
    cx = (xs.min() + xs.max()) / 2.0
    cy = (ys.min() + ys.max()) / 2.0
    radius = float(np.hypot(xs - cx, ys - cy).max())
    scale = (SAFE_RADIUS_DP * canvas / CANVAS_DP) / radius
    layer = place_glyph(glyph, canvas, scale, (cx, cy), (canvas / 2.0, canvas / 2.0))
    rect = (int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1)
    return layer, scale, (cx, cy), rect


def place_artwork(art: Image.Image, canvas: int, ratio: float = ARTWORK_CANVAS_RATIO) -> Image.Image:
    """整块 artwork 缩到画布的 ratio 并居中（--foreground artwork）。"""
    side = max(1, int(round(canvas * ratio)))
    layer = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    off = (canvas - side) // 2
    layer.paste(resize_rgba(art, side), (off, off))
    return layer


# ---------------------------------------------------------------- 4. 背景 XML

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


# ---------------------------------------------------------------- 5. 合成：橙底 + 白字

def compose_square(art: Image.Image, background: BackgroundModel, glyph_layer: Image.Image,
                   size: int) -> Image.Image:
    """按母图的形状（alpha）与背景模型，在 size×size 画布上合成「橙底 + 白字形」。"""
    mask = np.asarray(shape_mask(art, size)).astype(np.float64) / 255.0
    base = background.render(size)
    glyph = np.asarray(glyph_layer.resize((size, size), Image.LANCZOS)).astype(np.float64)
    ga = (glyph[..., 3:4] / 255.0) * mask[..., None]
    color = base * (1.0 - ga) + glyph[..., :3] * ga
    out = np.dstack([color, mask * 255.0])
    return Image.fromarray(out.round().clip(0, 255).astype(np.uint8), "RGBA")


def write_logo(art: Image.Image, background: BackgroundModel, glyph: Image.Image,
               info: dict, path: str, size: int = LOGO_SIZE) -> tuple:
    """欢迎页 / 关于页的方形 logo：和启动图标同一套构图（橙底 + 白字形），只是尺寸固定。"""
    canvas = size   # logo 画布就是 108dp 画布的放大版
    layer = place_glyph(glyph, canvas, scale_for(canvas, info["radius"]) * LOGO_SCALE,
                        info["center"], (canvas / 2.0, canvas / 2.0))
    logo = compose_square(art, background, layer, size)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    logo.save(path)
    return logo.size


# ---------------------------------------------------------------- 6. 预览图

def _load_font(size: int):
    for name in ("msyh.ttc", "simhei.ttf", "arial.ttf", "DejaVuSans.ttf"):
        for root in (r"C:\Windows\Fonts", "/usr/share/fonts/truetype", ""):
            p = os.path.join(root, name) if root else name
            if os.path.isfile(p):
                try:
                    return ImageFont.truetype(p, size), True
                except OSError:
                    pass
    return ImageFont.load_default(), False


def _circle_mask(size: int) -> Image.Image:
    """抗锯齿圆形遮罩。"""
    big = Image.new("L", (size * 4, size * 4), 0)
    ImageDraw.Draw(big).ellipse([0, 0, size * 4 - 1, size * 4 - 1], fill=255)
    return big.resize((size, size), Image.LANCZOS)


def frame_gaps(info: dict, canvas: int, rect: tuple) -> dict:
    """某个外框（默认手机外框）在画布里的四边留白（按缩放/居中算，不用再猜一遍启发式）。"""
    s = info["scale"]
    cx, cy = info["center"]
    ox = canvas / 2.0 - cx * s
    oy = canvas / 2.0 - cy * s
    x0, y0, x1, y1 = rect
    return {"left": round(x0 * s + ox), "right": round(canvas - (x1 * s + ox)),
            "top": round(y0 * s + oy), "bottom": round(canvas - (y1 * s + oy))}


def ink_radius(layer: Image.Image, canvas: int) -> tuple:
    """墨迹最远半径 / 安全半径（画布像素），用于自检「不切角」。"""
    al = np.asarray(layer)[..., 3].astype(np.float32) / 255.0
    ys, xs = np.nonzero(al > 0.08)
    radius = float(np.hypot(xs - canvas / 2.0, ys - canvas / 2.0).max())
    return radius, SAFE_RADIUS_DP * canvas / CANVAS_DP


def write_centering_preview(path: str, old_layer: Image.Image, new_layer: Image.Image,
                            background: BackgroundModel, mask_img: Image.Image,
                            canvas: int, old_info: dict, new_info: dict,
                            phone_rect: tuple) -> None:
    """出「旧居中 vs 新居中」对比图：并排两个 108dp 画布 + 72dp 圆形遮罩画中画。"""
    panel = canvas
    margin, gap = 56, 64
    label_y, panel_y = 104, 142
    info_y = panel_y + panel + 20
    pip_label_y = info_y + 100
    pip_y = pip_label_y + 26
    pip_size = 150
    width = margin * 2 + panel * 2 + gap
    height = pip_y + pip_size + 46
    sheet = Image.new("RGB", (width, height), (247, 247, 249))
    draw = ImageDraw.Draw(sheet)
    title, cjk = _load_font(32)
    font, _ = _load_font(27)
    small, _ = _load_font(21)
    tiny, _ = _load_font(19)

    draw.text((margin, 20),
              "Devices Tool 启动图标居中对比（108dp 画布）" if cjk
              else "Devices Tool launcher icon centering (108dp canvas)",
              font=title, fill=(26, 26, 30))
    draw.text((margin, 66),
              "白圈 = 66dp 安全圆 · 蓝圈 = 72dp 遮罩圆 · 绿框 = 手机外框 · 下方 = 72dp 圆形遮罩实际效果"
              if cjk else
              "white = 66dp safe circle, blue = 72dp mask circle, green = anchor box, below = 72dp mask",
              font=tiny, fill=(128, 128, 138))

    titles = (("旧：按全部墨迹外接框居中" if cjk else "OLD: ink bounding box centering"),
              ("新：按手机轮廓居中" if cjk else "NEW: phone-frame centering"))
    for idx, (layer, info, title_text) in enumerate(
            ((old_layer, old_info, titles[0]), (new_layer, new_info, titles[1]))):
        x0 = margin + idx * (panel + gap)
        icon = compose_square_from(background, mask_img, layer, panel)
        sheet.paste(icon, (x0, panel_y), icon)
        draw.text((x0, label_y), title_text, font=font,
                  fill=(26, 26, 30) if idx == 1 else (120, 120, 130))

        # 参考线：66dp 安全圆（白）、72dp 遮罩圆（蓝）、锚点外框（绿）、画布中心十字
        ccx, ccy = x0 + panel / 2, panel_y + panel / 2
        draw.ellipse([ccx - panel / 2 * (SAFE_RADIUS_DP * 2 / CANVAS_DP),
                      ccy - panel / 2 * (SAFE_RADIUS_DP * 2 / CANVAS_DP),
                      ccx + panel / 2 * (SAFE_RADIUS_DP * 2 / CANVAS_DP),
                      ccy + panel / 2 * (SAFE_RADIUS_DP * 2 / CANVAS_DP)],
                     outline=(255, 255, 255), width=3)
        draw.ellipse([ccx - panel / 2 * (MASK_DP / CANVAS_DP), ccy - panel / 2 * (MASK_DP / CANVAS_DP),
                      ccx + panel / 2 * (MASK_DP / CANVAS_DP), ccy + panel / 2 * (MASK_DP / CANVAS_DP)],
                     outline=(40, 160, 255), width=2)
        s, (dcx, dcy) = info["scale"], info["center"]
        ox, oy = panel / 2 - dcx * s, panel / 2 - dcy * s
        gx0, gy0, gx1, gy1 = phone_rect      # 绿框永远是手机外框，两边位置一比就看出来
        draw.rectangle([x0 + gx0 * s + ox, panel_y + gy0 * s + oy,
                        x0 + gx1 * s + ox, panel_y + gy1 * s + oy],
                       outline=(0, 220, 120), width=3)
        draw.line([ccx - 15, ccy, ccx + 15, ccy], fill=(255, 0, 110), width=2)
        draw.line([ccx, ccy - 15, ccx, ccy + 15], fill=(255, 0, 110), width=2)

        # 数据行：手机左右留白（< 画布宽 1% 才绿）+ 墨迹最远半径（不超安全圆才绿）
        gaps = frame_gaps(info, panel, phone_rect)
        radius, safe = ink_radius(layer, panel)
        anchor = ("手机轮廓" if info["anchor"] == "phone" else "墨迹外接框") if cjk else info["anchor"]
        draw.text((x0, info_y),
                  ("锚点 %s · 缩放 %.3f" if cjk else "anchor %s, scale %.3f") % (anchor, s),
                  font=small, fill=(60, 60, 70))
        ok_gap = abs(gaps["left"] - gaps["right"]) <= panel * 0.01
        draw.text((x0, info_y + 30),
                  ("手机左右留白 %d / %d px（差 %d）" if cjk else "phone gaps L/R %d/%d px (diff %d)")
                  % (gaps["left"], gaps["right"], abs(gaps["left"] - gaps["right"])),
                  font=small, fill=(30, 130, 60) if ok_gap else (200, 30, 60))
        draw.text((x0, info_y + 60),
                  ("墨迹最远半径 %.1f / 安全 %.1f px（%.0f%%）" if cjk
                   else "ink radius %.1f / safe %.1f px (%.0f%%)")
                  % (radius, safe, 100.0 * radius / safe),
                  font=small, fill=(30, 130, 60) if radius <= safe else (200, 30, 60))

        # 画中画：72dp 圆形遮罩后的真实效果
        draw.text((x0, pip_label_y), "72dp 圆形遮罩" if cjk else "72dp circular mask",
                  font=tiny, fill=(128, 128, 138))
        crop = int(round(panel * MASK_DP / CANVAS_DP))
        off = (panel - crop) // 2
        mini = icon.crop((off, off, off + crop, off + crop)).resize((pip_size, pip_size), Image.LANCZOS)
        plate = Image.new("RGB", (pip_size, pip_size), (226, 226, 232))
        disc = _circle_mask(pip_size)
        plate.paste(mini, (0, 0), ImageChops.multiply(mini.split()[3], disc))
        sheet.paste(plate, (x0, pip_y))
        draw.ellipse([x0, pip_y, x0 + pip_size - 1, pip_y + pip_size - 1],
                     outline=(206, 206, 214), width=1)

    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    sheet.save(path)


def compose_square_from(background: BackgroundModel, mask_img: Image.Image,
                        glyph_layer: Image.Image, size: int) -> Image.Image:
    """预览用：背景模型 + 形状遮罩 + 已经摆好的字形层。"""
    mask = np.asarray(mask_img.resize((size, size), Image.LANCZOS)).astype(np.float64) / 255.0
    base = background.render(size)
    glyph = np.asarray(glyph_layer.resize((size, size), Image.LANCZOS)).astype(np.float64)
    ga = (glyph[..., 3:4] / 255.0) * mask[..., None]
    color = base * (1.0 - ga) + glyph[..., :3] * ga
    out = np.dstack([color, mask * 255.0])
    return Image.fromarray(out.round().clip(0, 255).astype(np.uint8), "RGBA")


# ---------------------------------------------------------------- 7. main

def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="从母图生成 Devices Tool 启动图标资源 + 方形 logo")
    ap.add_argument("--source", default=DEFAULT_SOURCE,
                    help="母图 PNG（设计稿导出的方形图，或已带透明四角的 108dp artwork）")
    ap.add_argument("--foreground", choices=("glyph", "artwork"), default="glyph",
                    help="自适应图标前景：glyph=只放白色图形（默认）；artwork=整块图 65%% 居中")
    ap.add_argument("--preview", default="", help="可选：把裁剪结果另存一份到该路径，便于肉眼核对")
    ap.add_argument("--centering-preview", default="",
                    help="可选：输出「旧居中 vs 新居中」对比图（含 72dp 圆形遮罩画中画）")
    ap.add_argument("--no-background", action="store_true", help="不重写 ic_launcher_background.xml")
    ap.add_argument("--no-logo", action="store_true", help="不重写 drawable/ic_about_logo.png")
    args = ap.parse_args(argv)

    if not os.path.isfile(args.source):
        raise SystemExit("!! 母图不存在：%s" % args.source)
    if not os.path.isdir(RES_DIR):
        raise SystemExit("!! 未找到 res 目录：%s" % RES_DIR)

    art = load_artwork(args.source)
    corners = check_result(art)
    print("裁剪/载入后 %dx%d（正方形），四角 RGBA：" % art.size)
    for name, rgba in corners.items():
        print("   %s %s  (alpha %d → 透明，无黑边)" % (name, rgba, rgba[3]))

    if args.preview:
        os.makedirs(os.path.dirname(os.path.abspath(args.preview)), exist_ok=True)
        art.save(args.preview)

    glyph = extract_glyph(art)
    background = BackgroundModel.fit(art)
    info = centering(glyph)
    ref_canvas = DENSITIES["xxxhdpi"] * 9 // 4      # 192 × 9/4 = 432
    print("     锚点 %s，手机外框 %s，中心 (%.1f, %.1f)，最远墨迹半径 %.1fpx，"
          "108dp 画布缩放 %.4f"
          % (info["anchor"], info["rect"], info["center"][0], info["center"][1],
             info["radius"], scale_for(ref_canvas, info["radius"])))

    written = []
    for density, size in DENSITIES.items():
        out_dir = os.path.join(RES_DIR, "mipmap-" + density)
        os.makedirs(out_dir, exist_ok=True)
        canvas = int(round(size * CANVAS_DP / 48.0))   # 48px 对应 mdpi 的 108dp 画布

        draw_dir = os.path.join(RES_DIR, "drawable-" + density)
        os.makedirs(draw_dir, exist_ok=True)
        if args.foreground == "artwork":
            fg = place_artwork(art, canvas)
        else:
            fg = place_glyph(glyph, canvas, scale_for(canvas, info["radius"]), info["center"],
                             (canvas / 2.0, canvas / 2.0))
        fg.save(os.path.join(draw_dir, "ic_launcher_foreground.png"))
        written.append(("drawable-%s/ic_launcher_foreground.png" % density, canvas))

        mono_rgba = np.asarray(fg).copy()
        mono_rgba[..., 0:3] = 0        # 纯黑，颜色由系统主题着色
        Image.fromarray(mono_rgba, "RGBA").save(
            os.path.join(draw_dir, "ic_launcher_monochrome.png"))
        written.append(("drawable-%s/ic_launcher_monochrome.png" % density, canvas))

        # 位图图标（API < 26）：同一套构图 + 母图的圆角方块形状
        icon = compose_square(art, background, fg, size)
        icon.save(os.path.join(out_dir, "ic_launcher.png"))
        icon.save(os.path.join(out_dir, "ic_launcher_round.png"))
        written.append(("mipmap-%s/ic_launcher.png" % density, size))
        written.append(("mipmap-%s/ic_launcher_round.png" % density, size))

    if not args.no_logo:
        logo_path = os.path.join(RES_DIR, "drawable", "ic_about_logo.png")
        logo_size = write_logo(art, background, glyph, info, logo_path)
        written.append((os.path.relpath(logo_path, REPO_ROOT), logo_size[0]))

    if not args.no_background:
        bg = write_background_xml(RES_DIR)
        written.append((os.path.relpath(bg, REPO_ROOT), 108))

    if args.centering_preview:
        canvas = ref_canvas
        scale = scale_for(canvas, info["radius"])
        old_layer, old_scale, old_center, old_rect = legacy_placement(glyph, canvas)
        new_layer = place_glyph(glyph, canvas, scale, info["center"],
                                (canvas / 2.0, canvas / 2.0))
        old_info = {"scale": old_scale, "center": old_center, "rect": old_rect, "anchor": "ink"}
        new_info = {"scale": scale, "center": info["center"], "rect": info["rect"],
                    "anchor": info["anchor"]}
        write_centering_preview(args.centering_preview, old_layer, new_layer, background,
                                shape_mask(art, canvas), canvas, old_info, new_info, info["rect"])
        print("\n对比预览 → %s" % args.centering_preview)

    print("\n生成 %d 个文件（%s）：" % (len(written), RES_DIR))
    for rel, px in written:
        print("   %-46s %4dpx" % (rel, px))
    print("> done.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
