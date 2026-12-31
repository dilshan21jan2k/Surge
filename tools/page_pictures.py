#!/usr/bin/env python3
"""Makes the pictures for the page: both apps side by side for the top, and the same six screens of each app, for wide
screens and for phones. README.md shows them.

    tools/page_pictures.py                                     puts the single pictures together again
    tools/page_pictures.py --windows FOLDER --android FOLDER   takes new ones from the apps first

The new ones come from the apps themselves, with the same made-up downloads and in the same colors ("Slate"):
  Windows   com.surge.dm.Look (windows/src/test) with -Dsurge.scale=2 and the names w-top w-list w-details w-video
            w-torrent w-song w-update
  Android   the test PagePicturesTest, which writes android/build/shots/page-*.png
Needs Python 3 with Pillow.
"""
import argparse
import pathlib
from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = pathlib.Path(__file__).resolve().parent.parent
PICTURES = HERE / "docs/pictures"
FONT = str(HERE / "android/app/src/main/res/font/google_sans_flex_600.ttf")
BACK, INK = (0xD3, 0xD8, 0xE1), (0x1A, 0x1C, 0x1E)
# The same for both apps, so that they can be compared.
SHOTS = [("list", "All in one list"), ("details", "Speed and details"), ("video", "Pick the quality"),
         ("torrent", "Torrent piece map"), ("song", "Music with its cover"), ("update", "Updates itself")]


def rounded(size, corner, line=0):
    """The shape of a window with round corners, or only its edge."""
    mask = Image.new("L", (size[0] * 2, size[1] * 2), 0)
    box = (0, 0, size[0] * 2 - 1, size[1] * 2 - 1)
    ImageDraw.Draw(mask).rounded_rectangle(box, corner * 2, fill=None if line else 255, outline=255 if line else None, width=line * 2)
    return mask.resize(size, Image.LANCZOS)


def take(folder, system):
    """The screens as the app drew them, now with round corners."""
    names = [n for n, _ in SHOTS]
    for name in names + (["top"] if system == "windows" else []):
        shot = Image.open(pathlib.Path(folder) / (("w-" if system == "windows" else "page-") + name + ".png")).convert("RGB")
        if system == "windows":
            shot.putalpha(rounded(shot.size, 24))
        else:
            if shot.height < 1784:  # A window that comes up from below: with its handle, as high as the others.
                whole = Image.new("RGB", (shot.width, 1784), shot.getpixel((2, 2)))
                whole.paste(shot, (0, 1784 - shot.height))
                whole.paste((0x47, 0x47, 0x49), (shot.width // 2 - 32, 72), rounded((64, 8), 4))
                shot = whole
            dark = sum(shot.getpixel((shot.width // 2, 4))) < 200
            shot.paste((0x40, 0x44, 0x4A) if dark else (0xC9, 0xCC, 0xD3), (0, 0), rounded(shot.size, 56, line=3))
            shot.putalpha(rounded(shot.size, 56))
        shot.save(PICTURES / ("windows.png" if name == "top" else f"{system}-{name}.png"), optimize=True)


def place(out, shot, x, y):
    """With a soft shadow, so that light windows stand out."""
    shade = Image.new("L", out.size, 0)
    shade.paste(shot.getchannel("A").point(lambda a: a * 38 // 255), (x, y + 6))
    out.paste((0x20, 0x26, 0x33), (0, 0), shade.filter(ImageFilter.GaussianBlur(12)))
    out.paste(shot, (x, y), shot)


def save(out, name, corner):
    """With round corners, see-through around them: the page can be light or dark."""
    out.putalpha(rounded(out.size, corner))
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


def sheet(system, name, columns, width, each, edge, gap, letters, corner):
    """One picture with all of them, each [each] wide and under its title, [columns] beside each other."""
    font = ImageFont.truetype(FONT, letters)
    title = round(letters * 1.75)
    space = (width - 2 * edge - columns * each) / max(1, columns - 1)
    shots = []
    for file, text in SHOTS:
        shot = Image.open(PICTURES / f"{system}-{file}.png").convert("RGBA")
        shots.append((shot.resize((each, round(shot.height * each / shot.width)), Image.LANCZOS), text))
    tall = max(s.height for s, _ in shots)
    rows = -(-len(shots) // columns)
    head = min(edge, 60)
    out = Image.new("RGB", (width, 2 * head - letters // 4 + rows * (title + tall) + (rows - 1) * gap), BACK)
    draw = ImageDraw.Draw(out)
    for i, (shot, text) in enumerate(shots):
        x = edge + round((i % columns) * (each + space))
        y = head - letters // 4 + (i // columns) * (title + tall + gap)
        assert draw.textlength(text, font) <= each + space / 2, text
        draw.text((x + each / 2, y), text, font=font, fill=INK, anchor="ma")
        place(out, shot, x, y + title)
    save(out, name, corner)


ask = argparse.ArgumentParser()
ask.add_argument("--windows")
ask.add_argument("--android")
new = ask.parse_args()
if new.windows:
    take(new.windows, "windows")
if new.android:
    take(new.android, "android")
top("top.png", ["windows.png", "android-list.png", "android-details.png"], 2400, 56, 40, 67)
sheet("windows", "windows-all.png", 2, 2000, 914, 60, 52, 38, 56)
sheet("windows", "windows-all-phone.png", 1, 1080, 984, 48, 60, 46, 56)
sheet("android", "android-all.png", 3, 2000, 470, 130, 56, 38, 56)
sheet("android", "android-all-phone.png", 2, 1080, 470, 48, 48, 46, 56)
