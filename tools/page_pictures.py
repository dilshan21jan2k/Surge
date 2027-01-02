#!/usr/bin/env python3
"""Makes the pictures for the page: the two buttons, both apps side by side for the top, both in several colors, the same six screens of
each app, for wide screens and for phones, and the picture that stands beside a link to the page. README.md shows them.
The moving ones are made by page_films.py.

    tools/page_pictures.py                                     puts the single pictures together again
    tools/page_pictures.py --windows FOLDER --android FOLDER   takes new ones from the apps first

The new ones come from the apps themselves, with the same made-up downloads and in the same colors ("Slate"):
  Windows   com.surge.dm.Look (windows/src/test) with -Dsurge.scale=2 and the names w-top w-list w-photos w-song w-code w-schedule
            w-update w-look. The last one also writes looks.txt, which belongs into android/app/src/test/resources.
  Android   the test PagePicturesTest, which writes android/build/shots/page-*.png
Needs Python 3 with Pillow.
"""
import argparse
import pathlib
import re
from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = pathlib.Path(__file__).resolve().parent.parent
PICTURES = HERE / "docs/pictures"
FONT = str(HERE / "android/app/src/main/res/font/google_sans_flex_600.ttf")
BACK, INK = (0xD3, 0xD8, 0xE1), (0x1A, 0x1C, 0x1E)
# The same for both apps, so that they can be compared.
SHOTS = [("list", "All in one list"), ("photos", "Photos of a post"), ("song", "Music with its cover"),
         ("code", "Connect with a code"), ("schedule", "Downloads at night"), ("update", "Updates itself")]
LOOKS = 6


def rounded(size, corner, line=0):
    """The shape of a window with round corners, or only its edge."""
    mask = Image.new("L", (size[0] * 2, size[1] * 2), 0)
    box = (0, 0, size[0] * 2 - 1, size[1] * 2 - 1)
    ImageDraw.Draw(mask).rounded_rectangle(box, corner * 2, fill=None if line else 255, outline=255 if line else None, width=line * 2)
    return mask.resize(size, Image.LANCZOS)


def take(folder, system):
    """The screens as the app drew them, now with round corners."""
    start = pathlib.Path(folder) / ("w-" if system == "windows" else "page-")
    whole = lambda name: Image.open(f"{start}{name}.png").convert("RGB")
    shots = {name: whole(name) for name, _ in SHOTS}
    if system == "windows":
        shots["top"] = whole("top")
    else:
        shots["details"] = whole("details")
    shots["looks"] = bands([whole(f"look{i + 1}") for i in range(LOOKS)])
    for name, shot in shots.items():
        if system == "windows":
            shot.putalpha(rounded(shot.size, 24))
        else:
            dark = sum(shot.getpixel((shot.width // 2, 4))[:3]) < 200
            shot.paste((0x40, 0x44, 0x4A) if dark else (0xC9, 0xCC, 0xD3), (0, 0), rounded(shot.size, 56, line=3))
            shot.putalpha(rounded(shot.size, 56))
        shot.save(PICTURES / ("windows.png" if name == "top" else f"{system}-{name}.png"), optimize=True)


def bands(shots):
    """The same screen in several colors: a slanting piece of each, from left to right."""
    out, (w, h), fine = shots[0].copy(), shots[0].size, 3
    lean = h * 0.16
    for i, shot in enumerate(shots[1:], 1):
        x = i * w / len(shots)
        mask = Image.new("L", (w * fine, h * fine), 0)
        ImageDraw.Draw(mask).polygon([((x + lean / 2) * fine, 0), (w * fine, 0), (w * fine, h * fine), ((x - lean / 2) * fine, h * fine)], fill=255)
        out.paste(shot, (0, 0), mask.resize((w, h), Image.LANCZOS))
    return out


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


# The logos, 24 by 24: four panes for Windows, the robot's head with its two eyes for Android.
LOGOS = {
    "windows": ["M3 3H11.4V11.4H3Z", "M12.6 3H21V11.4H12.6Z", "M3 12.6H11.4V21H3Z", "M12.6 12.6H21V21H12.6Z"],
    "android": ["M17.6 9.48L19.44 6.3C19.6 5.99 19.48 5.61 19.18 5.45C18.89 5.3 18.53 5.39 18.35 5.67L16.47 8.91C13.61 7.7 10.39 7.7 7.53 8.91"
                "L5.65 5.67C5.46 5.38 5.07 5.29 4.78 5.47C4.5 5.65 4.41 6.01 4.56 6.3L6.4 9.48C3.3 11.25 1.28 14.44 1 18H23C22.72 14.44 20.7 11.25 17.6 9.48Z",
                "M8.25 14C8.25 14.69 7.69 15.25 7 15.25C6.31 15.25 5.75 14.69 5.75 14C5.75 13.31 6.31 12.75 7 12.75C7.69 12.75 8.25 13.31 8.25 14Z",
                "M18.25 14C18.25 14.69 17.69 15.25 17 15.25C16.31 15.25 15.75 14.69 15.75 14C15.75 13.31 16.31 12.75 17 12.75C17.69 12.75 18.25 13.31 18.25 14Z"],
}


def outline(path):
    """The points along a path of M, L, H, V, C and Z."""
    points = []
    for kind, numbers in re.findall(r"([MLHVCZ])([^MLHVCZ]*)", path):
        n = [float(v) for v in numbers.split()]
        if kind in "ML":
            points.append((n[0], n[1]))
        elif kind == "H":
            points.append((n[0], points[-1][1]))
        elif kind == "V":
            points.append((points[-1][0], n[0]))
        elif kind == "C":
            for i in range(0, len(n), 6):
                a, (b, c, d) = points[-1], [(n[i + k], n[i + k + 1]) for k in (0, 2, 4)]
                points += [tuple((1 - t) ** 3 * a[j] + 3 * (1 - t) ** 2 * t * b[j] + 3 * (1 - t) * t * t * c[j] + t ** 3 * d[j] for j in (0, 1))
                           for t in (q / 24 for q in range(1, 25))]
    return points


def buttons():
    """Both of the same size, with the logo and the text at the same place: on a phone they stand below each other."""
    width, height, scale, back = 280, 56, 12, (0x4F, 0x58, 0x66)  # Drawn at 12 times their size on the page, saved at 4 times.
    font = ImageFont.truetype(FONT, round(17.5 * scale))
    texts = {"windows": "Download for Windows", "android": "Download for Android"}
    logo, gap = 26, 14
    start = (width - logo - gap - max(font.getlength(t) for t in texts.values()) / scale) / 2
    for system, text in texts.items():
        out = Image.new("RGBA", (width * scale, height * scale), back + (255,))
        draw = ImageDraw.Draw(out)
        # The robot's head is wider than high: its middle is not that of its square.
        paths = [outline(p) for p in LOGOS[system]]
        middle = (min(y for _, y in paths[0]) + max(y for p in paths for _, y in p)) / 2
        for i, points in enumerate(paths):
            hole = system == "android" and i > 0
            draw.polygon([((start + x * logo / 24) * scale, (height / 2 + (y - middle) * logo / 24) * scale) for x, y in points], fill=back if hole else "white")
        draw.text(((start + logo + gap) * scale, height / 2 * scale), text, font=font, fill="white", anchor="lm")
        mask = Image.new("L", out.size, 0)
        ImageDraw.Draw(mask).rounded_rectangle((0, 0, out.width - 1, out.height - 1), out.height // 2, fill=255)
        out.putalpha(mask)
        # See-through at both sides: the space between them when they stand beside each other.
        whole = Image.new("RGBA", ((width + 12) * 4, height * 4), back + (0,))
        whole.paste(out.resize((width * 4, height * 4), Image.LANCZOS), (6 * 4, 0))
        whole.save(PICTURES / f"get-{system}.png", optimize=True)
        print(f"get-{system}.png", whole.size)


def card():
    """What other sites show beside a link to the page (Settings, Social preview): 1280 by 640, nothing see-through, under 1 MB."""
    out = Image.new("RGB", (1280, 640), BACK)
    draw = ImageDraw.Draw(out)
    icon = Image.open(PICTURES / "icon.png").convert("RGBA").resize((112, 112), Image.LANCZOS)
    out.paste(icon, (64, 104), icon)
    draw.text((60, 236), "Surge", font=ImageFont.truetype(FONT, 104), fill=INK)
    for i, line in enumerate(["A fast, good-looking", "download manager for", "Windows and Android."]):
        draw.text((64, 378 + i * 46), line, font=ImageFont.truetype(FONT, 34), fill=(0x4B, 0x4B, 0x4E))
    for file, width, x, y in (("windows-list.png", 1020, 496, 74), ("android-list.png", 226, 1004, 112)):
        shot = Image.open(PICTURES / file).convert("RGBA")
        place(out, shot.resize((width, round(shot.height * width / shot.width)), Image.LANCZOS), x, y)
    out.save(PICTURES / "card.png", optimize=True)
    print("card.png", out.size, (PICTURES / "card.png").stat().st_size)


ask = argparse.ArgumentParser()
ask.add_argument("--windows")
ask.add_argument("--android")
new = ask.parse_args()
if new.windows:
    take(new.windows, "windows")
if new.android:
    take(new.android, "android")
buttons()
top("top.png", ["windows.png", "android-list.png", "android-details.png"], 2400, 56, 40, 67)
top("looks.png", ["windows-looks.png", "android-looks.png"], 2400, 56, 44, 67)
card()
sheet("windows", "windows-all.png", 2, 2000, 914, 60, 52, 38, 56)
sheet("windows", "windows-all-phone.png", 1, 1080, 984, 48, 60, 46, 56)
sheet("android", "android-all.png", 3, 2000, 470, 130, 56, 38, 56)
sheet("android", "android-all-phone.png", 2, 1080, 470, 48, 48, 46, 56)
