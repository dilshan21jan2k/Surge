#!/usr/bin/env python3
"""Makes the pictures for the page: the banner at the top, the two buttons, both apps side by side, both in several colors, the same six screens of
each app, for wide screens and for phones, and the banner again for links to the page. README.md shows them.
The moving ones are made by page_films.py.

    tools/page_pictures.py                                     puts the single pictures together again
    tools/page_pictures.py --windows FOLDER --android FOLDER   takes new ones from the apps first

The new ones come from the apps themselves, with the same made-up downloads and in the same colors ("Slate"):
  Windows   com.surge.dm.Look (windows/src/test) with -Dsurge.scale=2 and the names w-top w-list w-banner w-photos w-song w-code w-schedule
            w-update w-look. The last one also writes looks.txt, which belongs into android/app/src/test/resources.
  Android   the test PagePicturesTest, which writes android/build/shots/page-*.png
Needs Python 3 with Pillow.
"""
import argparse
import math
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
        shots["banner"] = whole("banner")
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


def place(out, shot, x, y, blur=12):
    """With a soft shadow, so that light windows stand out."""
    shade = Image.new("L", out.size, 0)
    shade.paste(shot.getchannel("A").point(lambda a: a * 38 // 255), (x, y + 6))
    out.paste((0x20, 0x26, 0x33), (0, 0), shade.filter(ImageFilter.GaussianBlur(blur)))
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
        # See-through all around: the space between them when they stand beside or below each other.
        whole = Image.new("RGBA", ((width + 12) * 4, (height + 8) * 4), back + (0,))
        whole.paste(out.resize((width * 4, height * 4), Image.LANCZOS), (6 * 4, 4 * 4))
        whole.save(PICTURES / f"get-{system}.png", optimize=True)
        print(f"get-{system}.png", whole.size)


def cookie(draw, x, y, size, color, bumps=12):
    """One of the shapes of Material You, as the apps have them: a circle with soft bumps."""
    points = ((t / 720 * 2 * math.pi) for t in range(720))
    draw.polygon([(x + size * (1 + 0.055 * math.cos(bumps * t)) * math.cos(t), y + size * (1 + 0.055 * math.cos(bumps * t)) * math.sin(t)) for t in points], fill=color)


def banner():
    """The first picture of the page, and the same smaller for other sites that show a link to it (Settings, Social preview: 1280 by 640,
    nothing see-through, under 1 MB). Everything is measured for 1280 by 640 and drawn twice as large."""
    of = lambda *v: tuple(round(n * 2) for n in v)
    fine = Image.new("RGB", (1280 * 4, 640 * 4), BACK)
    draw = ImageDraw.Draw(fine)
    cookie(draw, 1216 * 4, 34 * 4, 190 * 4, (0xC6, 0xCD, 0xD9))
    cookie(draw, 30 * 4, 716 * 4, 180 * 4, (0xDD, 0xE1, 0xE8))
    out = fine.resize(of(1280, 640), Image.LANCZOS)
    draw = ImageDraw.Draw(out)
    icon = Image.open(PICTURES / "icon.png").convert("RGBA").resize(of(112, 112), Image.LANCZOS)
    out.paste(icon, of(60, 114), icon)
    draw.text(of(55, 244), "Surge", font=ImageFont.truetype(FONT, 104 * 2), fill=INK)
    for i, line in enumerate(["A fast, good-looking", "download manager for", "Windows and Android."]):
        draw.text(of(60, 388 + i * 44), line, font=ImageFont.truetype(FONT, 32 * 2), fill=(0x4B, 0x4B, 0x4E))
    # The window goes out of the picture between two of its rows, and the phone stands where no text is behind it.
    pc = Image.open(PICTURES / "windows-banner.png").convert("RGBA")
    scale = (640 - 48) / 817.5
    place(out, pc.resize(of(860 * scale, 1000 * scale), Image.LANCZOS), *of(456, 48), blur=22)
    phone = Image.open(PICTURES / "android-details.png").convert("RGBA")
    phone = phone.crop((0, 0, phone.width, 1752))  # Between two rows as well.
    line = Image.new("RGB", phone.size, (0xC9, 0xCC, 0xD3))
    phone.paste(line, (0, 0), rounded(phone.size, 56, line=3))
    phone.putalpha(rounded(phone.size, 56))
    place(out, phone.resize(of(216, 216 * phone.height / phone.width), Image.LANCZOS), *of(1005, 126), blur=22)
    small = out.resize((1280, 640), Image.LANCZOS)
    small.save(PICTURES / "card.png", optimize=True)
    print("card.png", small.size, (PICTURES / "card.png").stat().st_size)
    save(out, "banner.png", 56)


ask = argparse.ArgumentParser()
ask.add_argument("--windows")
ask.add_argument("--android")
new = ask.parse_args()
if new.windows:
    take(new.windows, "windows")
if new.android:
    take(new.android, "android")
buttons()
# The profile page of the one who made Surge shows this one, so its name stays.
top("top.png", ["windows.png", "android-list.png", "android-details.png"], 2400, 56, 40, 67)
top("looks.png", ["windows-looks.png", "android-looks.png"], 2400, 56, 44, 67)
banner()
sheet("windows", "windows-all.png", 2, 2000, 914, 60, 52, 38, 56)
sheet("windows", "windows-all-phone.png", 1, 1080, 984, 48, 60, 46, 56)
sheet("android", "android-all.png", 3, 2000, 470, 130, 56, 38, 56)
sheet("android", "android-all-phone.png", 2, 1080, 470, 48, 48, 46, 56)
