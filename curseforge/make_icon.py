"""生成 CF 项目图标：ALI 原模组图标 + ALI OPTIMIZATION 英文标题，400x400。"""
import math
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = Path(__file__).resolve().parent
LOGO = Path(r"D:\AI临时文件\aliopt\cf_icon\ali_logo.png")
OUT = HERE / "cf-project-icon.png"
SIZE = 400
FONT = r"C:\Windows\Fonts\impact.ttf"


def fit_font(draw, text, max_w, start):
    size = start
    while size > 10:
        f = ImageFont.truetype(FONT, size)
        if draw.textlength(text, font=f) <= max_w:
            return f
        size -= 2
    return ImageFont.truetype(FONT, size)


def text_centered(draw, y, text, font, fill, stroke):
    w = draw.textlength(text, font=font)
    draw.text(
        ((SIZE - w) / 2, y),
        text,
        font=font,
        fill=fill,
        stroke_width=stroke,
        stroke_fill=(7, 14, 34),
    )


def make_backdrop():
    """绘制深海蓝青径向渐变底图，衬托 ALI 像素徽章与底部标题。"""
    bg = Image.new("RGBA", (SIZE, SIZE), (8, 15, 34, 255))
    px = bg.load()
    cx, cy = SIZE * 0.5, SIZE * 0.34
    max_r = SIZE * 0.68
    for y in range(SIZE):
        dy = y - cy
        for x in range(SIZE):
            dx = x - cx
            t = min(1.0, math.hypot(dx, dy) / max_r)
            k = (1.0 - t) ** 1.65
            r = int(8 + 22 * k)
            g = int(16 + 58 * k)
            b = int(34 + 92 * k)
            px[x, y] = (r, g, b, 255)
    return bg


def main():
    bg = make_backdrop()

    # 裁剪原版 32x32 像素图标透明边，采用整数倍最近邻放大以保持完美像素锐利度
    raw = Image.open(LOGO).convert("RGBA")
    bbox = raw.getbbox()
    if bbox:
        raw = raw.crop(bbox)
    scale = max(1, min(336 // raw.width, 196 // raw.height))
    badge = raw.resize((raw.width * scale, raw.height * scale), Image.NEAREST)

    ox = (SIZE - badge.width) // 2
    oy = 28 + (208 - badge.height) // 2

    # 徽章背后叠加柔和青蓝光晕，增强层次感与辨识度
    glow_layer = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    glow_mask = badge.getchannel("A")
    glow_tint = Image.new("RGBA", badge.size, (82, 226, 255, 130))
    glow_tint.putalpha(glow_mask.point(lambda a: int(a * 0.45)))
    glow_layer.paste(glow_tint, (ox, oy))
    glow_layer = glow_layer.filter(ImageFilter.GaussianBlur(radius=18))
    bg = Image.alpha_composite(bg, glow_layer)

    bg.alpha_composite(badge, (ox, oy))

    # 底部渐暗，保证小缩略图下文字高对比可读（与同系列优化模组统一视觉风格）
    shade = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    sd = ImageDraw.Draw(shade)
    top = 230
    for y in range(top, SIZE):
        a = int(238 * min(1.0, (y - top) / 72))
        sd.line([(0, y), (SIZE, y)], fill=(6, 12, 28, a))
    icon = Image.alpha_composite(bg, shade)

    d = ImageDraw.Draw(icon)
    f1 = fit_font(d, "ALI", 280, 62)
    f2 = fit_font(d, "OPTIMIZATION", 372, 74)
    text_centered(d, 258, "ALI", f1, (118, 238, 255), 4)
    text_centered(d, 316, "OPTIMIZATION", f2, (255, 255, 255), 4)

    icon.convert("RGB").save(OUT, optimize=True)
    print(OUT, OUT.stat().st_size, "badge=", badge.size, "scale=", scale)


if __name__ == "__main__":
    main()
