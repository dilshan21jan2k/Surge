#!/usr/bin/env python3
"""Puts the pictures for the page together: both apps side by side for the top, and those of each app, for wide
screens and for phones. README.md shows them.

    tools/page_pictures.py

Needs Python 3 with Pillow. Run it after changing one of the single pictures in docs/pictures.
"""
import pathlib
from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = pathlib.Path(__file__).resolve().parent.parent
PICTURES = HERE / "docs/pictures"
FONT = str(HERE / "android/app/src/main/res/font/google_sans_flex_600.ttf")
BACK, INK = (0xD3, 0xD8, 0xE1), (0x1A, 0x1C, 0x1E)
SETS = {
    "windows": [("list", "All in one list"), ("settings", "Your colors"), ("dark", "Light or dark"), ("update", "Updates itself")],
    "android": [("list", "All in one list"), ("details", "Speed and progress"), ("video", "Pick the quality"), ("dark", "Updates itself")],
}


def place(out, shot, x, y):
    """With a soft shadow, so that light windows stand out."""
    shade = Image.new("L", out.size, 0)
    shade.paste(shot.getchannel("A").point(lambda a: a * 38 // 255), (x, y + 6))
    out.paste((0x20, 0x26, 0x33), (0, 0), shade.filter(ImageFilter.GaussianBlur(12)))
    out.paste(shot, (x, y), shot)


def save(out, name, corner):
    """With round corners, see-through around them: the page can be light or dark."""
    mask = Image.new("L", (out.width * 2, out.height * 2), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, out.width * 2 - 1, out.height * 2 - 1), corner * 2, fill=255)
    out.putalpha(mask.resize(out.size, Image.LANCZOS))
    out.save(PICTURES / name, optimize=True)
    print(name, out.size, (PICTURES / name).stat().st_size)


def top(name, files, width, edge, gap, corner):
    """The apps side by side, all as high as each other."""
    shots = [Image.open(PICTURES / file).convert("RGBA") for file in files]
    height = (width - 2 * edge - (len(shots) - 1) * gap) / sum(s.width / s.height for s in shots)
    shots = [s.resize((round(height * s.width / s.height), round(height)), Image.LANCZOS) for s in shots]
    out = Image.new("RGB", (width, round(height) + 2 * edge), BACK)
    x = edge
    for shot in shots:
        place(out, shot, x, edge)
        x += shot.width + gap
    save(out, name, corner)


def sheet(system, name, columns, width, edge, gap, letters, corner):
    """One picture with all of them, [columns] beside each other, each under its title."""
    each = (width - 2 * edge - (columns - 1) * gap) // columns
    font = ImageFont.truetype(FONT, letters)
    title = round(letters * 1.75)
    shots = []
    for file, text in SETS[system]:
        shot = Image.open(PICTURES / f"{system}-{file}.png").convert("RGBA")
        shots.append((shot.resize((each, round(shot.height * each / shot.width)), Image.LANCZOS), text))
    tall = max(s.height for s, _ in shots)
    rows = -(-len(shots) // columns)
    height = 2 * edge - letters // 4 + rows * (title + tall) + (rows - 1) * gap
    out = Image.new("RGB", (width, height), BACK)
    draw = ImageDraw.Draw(out)
    for i, (shot, text) in enumerate(shots):
        x = edge + (i % columns) * (each + gap)
        y = edge - letters // 4 + (i // columns) * (title + tall + gap)
        assert draw.textlength(text, font) <= each, text
        draw.text((x + each / 2, y), text, font=font, fill=INK, anchor="ma")
        place(out, shot, x, y + title)
    save(out, name, corner)


top("top.png", ["windows.png", "android-list.png"], 2400, 64, 52, 67)
sheet("windows", "windows-all.png", 2, 2000, 60, 52, 38, 56)
sheet("windows", "windows-all-phone.png", 1, 1080, 48, 60, 46, 56)
sheet("android", "android-all.png", 4, 2000, 60, 44, 38, 56)
sheet("android", "android-all-phone.png", 2, 1080, 48, 44, 46, 56)
