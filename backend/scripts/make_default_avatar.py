"""生成默认头像：暖色圆角方块 + 山与太阳的剪影，没有任何字体依赖。"""

from pathlib import Path

from PIL import Image, ImageDraw

SIZE = 512
BG = (243, 232, 218)
INK = (176, 139, 99)
INK_SOFT = (206, 178, 143)


def rounded_mask(size: int, radius: int) -> Image.Image:
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size - 1, size - 1), radius=radius, fill=255)
    return mask


def main() -> None:
    canvas = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    draw = ImageDraw.Draw(canvas)

    # 底：竖直渐变的暖色，比纯色温柔一点
    for y in range(SIZE):
        t = y / (SIZE - 1)
        color = (
            int(BG[0] - 6 * t),
            int(BG[1] - 10 * t),
            int(BG[2] - 14 * t),
            255,
        )
        draw.line([(0, y), (SIZE, y)], fill=color)

    # 太阳
    draw.ellipse((330, 96, 412, 178), fill=INK_SOFT)

    # 远山（两层，浅的在后）
    draw.polygon([(40, 372), (196, 196), (330, 372)], fill=INK_SOFT)
    draw.polygon([(196, 372), (330, 232), (476, 372)], fill=INK)

    # 地面
    draw.rectangle((40, 366, 472, 404), fill=INK)

    # 圆角裁切
    canvas.putalpha(rounded_mask(SIZE, 116))
    out = Path(__file__).resolve().parents[1] / "app" / "assets" / "default-avatar.png"
    out.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(out, "PNG", optimize=True)
    print(f"wrote {out} ({out.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
