"""Draws the app icon: a disk usage ring on a rounded square.

Writes PNGs for the window icon and an .ico for jpackage:
    python packaging/make_icon.py
"""
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
SCALE = 1024

BG_TOP = (36, 52, 86)
BG_BOTTOM = (20, 28, 48)
TRACK = (66, 82, 118)
# Used space split into a few kinds of files, like the treemap colours.
SEGMENTS = [
    (0.34, (58, 134, 255)),
    (0.22, (46, 196, 182)),
    (0.14, (255, 190, 11)),
    (0.09, (255, 90, 95)),
]
GAP_DEG = 6


def draw(size_px: int) -> Image.Image:
    s = SCALE
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))

    # Rounded square with a vertical gradient.
    gradient = Image.new("RGBA", (s, s))
    gd = ImageDraw.Draw(gradient)
    for y in range(s):
        t = y / (s - 1)
        color = tuple(round(a + (b - a) * t) for a, b in zip(BG_TOP, BG_BOTTOM))
        gd.line([(0, y), (s, y)], fill=color + (255,))
    mask = Image.new("L", (s, s), 0)
    margin = s * 0.06
    ImageDraw.Draw(mask).rounded_rectangle([margin, margin, s - margin, s - margin],
                                           radius=s * 0.22, fill=255)
    img.paste(gradient, (0, 0), mask)

    d = ImageDraw.Draw(img)
    # Thicker ring at small sizes so it stays readable.
    width = s * (0.15 if size_px >= 48 else 0.2)
    r = s * 0.30
    box = [s / 2 - r, s / 2 - r, s / 2 + r, s / 2 + r]
    # Free space is the last, dim segment of the ring.
    free = 1 - sum(share for share, _ in SEGMENTS)
    start = -90.0
    for share, color in SEGMENTS + [(free, TRACK)]:
        sweep = share * 360
        d.arc(box, start + GAP_DEG / 2, start + sweep - GAP_DEG / 2, fill=color + (255,), width=round(width))
        start += sweep

    return img.resize((size_px, size_px), Image.LANCZOS)


def main():
    icons = ROOT / "src/main/resources/icons"
    icons.mkdir(parents=True, exist_ok=True)
    for size in (16, 24, 32, 48, 64, 128, 256):
        draw(size).save(icons / f"app-{size}.png")

    sizes = [16, 24, 32, 48, 64, 128, 256]
    images = [draw(size) for size in sizes]
    images[-1].save(ROOT / "packaging/app.ico", sizes=[(n, n) for n in sizes], append_images=images[:-1])
    draw(512).save(ROOT / "packaging/app-preview.png")


if __name__ == "__main__":
    main()
