#!/usr/bin/env python3
"""Makes the moving pictures for the page out of what both apps filmed of themselves: the PC and the phone side by side, doing the
same at the same time, and another one for narrow screens. README.md shows them.

    tools/page_films.py FOLDER [NAME ...]

FOLDER holds the pictures (25 a second) and where the finger or the mouse is:
  Windows   com.surge.dm.Film (windows/src/test): FOLDER/pc-NAME
  Android   SURGE_FILMS=FOLDER ./gradlew :app:testDebugUnitTest --tests '*PageFilmsTest*': FOLDER/phone-NAME
Needs Python 3 with Pillow, ffmpeg and gifsicle.
"""
import hashlib
import multiprocessing
import pathlib
import subprocess
import sys
import tempfile
from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = pathlib.Path(__file__).resolve().parent.parent
PICTURES = HERE / "docs/pictures"
FONT = str(HERE / "android/app/src/main/res/font/google_sans_flex_600.ttf")
BACK, INK = (0xD3, 0xD8, 0xE1), (0x1A, 0x1C, 0x1E)
RATE = 25
CORNER = (255, 0, 255)  # Stands for see-through until the end.
# What is said above, and from which second on.
FILMS = {
    "link": [(0, "Copy a link, press +"), (2.2, "Surge shows what is behind it"), (4.0, "Pick the quality"), (6.9, "All parts come at once"), (11.5, "Done")],
    "resume": [(0, "Downloading"), (3.1, "The connection is gone"), (7.2, "It goes on where it stopped")],
    "move": [(0, "Half-finished on the phone"), (1.1, "Slide it to the right"), (2.5, "Move it to the PC"), (5.1, "It goes through your own Wi-Fi"), (9.6, "There it waits for you"), (11.9, "Only the rest is downloaded")],
    "torrent": [(0, "Every piece is checked when it arrives"), (8.4, "Complete")],
}


def rounded(size, corner):
    mask = Image.new("L", (size[0] * 2, size[1] * 2), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size[0] * 2 - 1, size[1] * 2 - 1), corner * 2, fill=255)
    return mask.resize(size, Image.LANCZOS)


class Screen:
    """One app's pictures, [width] wide, on the place [x], [y]."""
    def __init__(self, folder, width, x, y, corner):
        self.folder, self.x, self.y = pathlib.Path(folder), x, y
        self.count = len(list(self.folder.glob("*.png")))
        with Image.open(self.folder / "0000.png") as first:
            self.scale = width / first.width
            self.size = (width, round(first.height * self.scale))
        self.mask = rounded(self.size, corner)
        self.mouse = self.folder.name.startswith("pc")
        self.marks, since = [], 0
        for line in (self.folder / "marks.txt").read_text().splitlines():
            _, px, py, down = line.split()
            since = since + 1 if float(px) >= 0 else 0
            self.marks.append((float(px) * self.scale, float(py) * self.scale, down == "1", since))

    def shade(self, out):
        """A soft shadow, so that light windows stand out."""
        shade = Image.new("L", out.size, 0)
        shade.paste(self.mask.point(lambda a: a * 38 // 255), (self.x, self.y + 5))
        out.paste((0x20, 0x26, 0x33), (0, 0), shade.filter(ImageFilter.GaussianBlur(10)))

    def frame(self, n):
        n = min(n, self.count - 1)
        with Image.open(self.folder / f"{n:04d}.png") as f:
            shot = f.convert("RGB").resize(self.size, Image.LANCZOS)
        x, y, down, since = self.marks[n]
        if since:
            big = 4
            r = 46
            part = Image.new("RGBA", (r * 2 * big, r * 2 * big), (0, 0, 0, 0))
            draw = ImageDraw.Draw(part)
            if self.mouse:
                points = [(0, 0), (0, 17), (3.9, 13.4), (6.6, 19.5), (9.3, 18.3), (6.7, 12.3), (12, 12.1)]
                at = [((r + 1.35 * a) * big, (r + 1.35 * b) * big) for a, b in points]
                if down:
                    draw.ellipse([(r - 17) * big, (r - 17) * big, (r + 17) * big, (r + 17) * big], fill=(0x20, 0x26, 0x33, 70))
                draw.polygon(at, fill=(0x1A, 0x1C, 0x1E, 255))
                draw.line(at + [at[0], at[1]], fill="white", width=round(1.7 * big), joint="curve")
            else:
                size = (19 if down else 23) * self.scale * 2
                draw.ellipse([(r - size) * big, (r - size) * big, (r + size) * big, (r + size) * big], fill=(0x20, 0x26, 0x33, 150 if down else 95), outline=(255, 255, 255, 235), width=round(2.2 * big))
            part = part.resize((r * 2, r * 2), Image.LANCZOS)
            if since < 4:
                part.putalpha(part.getchannel("A").point(lambda a: a * since // 4))
            shot.paste(part, (round(x) - r, round(y) - r), part)
        return shot


def caption(out, lines, n, font, middle):
    """The words change softly."""
    now = [i for i, (t, _) in enumerate(lines) if n >= t * RATE - 0.001][-1]
    since = n - round(lines[now][0] * RATE)
    def say(text, share):
        mask = Image.new("L", (out.width, font.size * 2), 0)
        ImageDraw.Draw(mask).text((out.width / 2, font.size), text, font=font, fill=round(255 * share), anchor="mm")
        out.paste(INK, (0, round(middle - font.size)), mask)
    if now > 0 and since < 3:
        say(lines[now - 1][1], 1 - (since + 1) / 3)
    elif now > 0 and since < 7:
        say(lines[now][1], (since - 2) / 4)
    else:
        say(lines[now][1], 1)


class Wide:
    """The PC and the phone beside each other."""
    size, letters, middle, corner = (1600, 992), 38, 46, 45
    def __init__(self, folder, name):
        pc = Screen(folder / f"pc-{name}", 1080, 44, 88, 13)
        phone = Screen(folder / f"phone-{name}", 395, 1160, 88, 32)
        # What comes from the phone goes to the right.
        if name == "move":
            phone.x, pc.x = 44, 476
        self.screens = [pc, phone]
        self.count = max(s.count for s in self.screens)
        self.ground = Image.new("RGB", self.size, BACK)
        for s in self.screens:
            s.shade(self.ground)

    def draw(self, n):
        out = self.ground.copy()
        for s in self.screens:
            out.paste(s.frame(n), (s.x, s.y), s.mask)
        return out


class Narrow:
    """The phone alone. What goes to the PC is followed there."""
    size, letters, middle, corner = (720, 1340), 38, 50, 37
    TURN = (9.75, 10.35)
    def __init__(self, folder, name):
        self.screens = [Screen(folder / f"phone-{name}", 560, 80, 96, 46)]
        if name == "move":
            pc = Screen(folder / "pc-small-move", 672, 24, 0, 11)
            pc.y = 96 + (self.screens[0].size[1] - pc.size[1]) // 2
            self.screens.append(pc)
        self.count = max(s.count for s in self.screens)
        self.grounds = []
        for s in self.screens:
            self.grounds.append(Image.new("RGB", self.size, BACK))
            s.shade(self.grounds[-1])

    def one(self, i, n):
        out = self.grounds[i].copy()
        out.paste(self.screens[i].frame(n), (self.screens[i].x, self.screens[i].y), self.screens[i].mask)
        return out

    def draw(self, n):
        if len(self.screens) == 1:
            return self.one(0, n)
        k = min(1, max(0, (n / RATE - self.TURN[0]) / (self.TURN[1] - self.TURN[0])))
        k = k * k * (3 - 2 * k)
        if k in (0, 1):
            return self.one(int(k), n)
        out, x = Image.new("RGB", self.size, BACK), round(self.size[0] * k)
        out.paste(self.one(0, n), (-x, 0))
        out.paste(self.one(1, n), (self.size[0] - x, 0))
        return out


def start(kind, folder, name, to):
    global scene, words, font, target
    scene, words, target = kind(folder, name), FILMS[name], to
    font = ImageFont.truetype(FONT, scene.letters)


def picture(n):
    out = scene.draw(n)
    caption(out, words, n, font, scene.middle)
    out.paste(CORNER, (0, 0), rounded(out.size, scene.corner).point(lambda a: 0 if a > 127 else 255))
    out.save(target / f"{n:04d}.png", compress_level=1)
    return hashlib.sha1(out.tobytes()).digest()


def make(kind, folder, name):
    with tempfile.TemporaryDirectory() as t:
        t = pathlib.Path(t)
        count = kind(folder, name).count
        with multiprocessing.Pool(4, start, (kind, folder, name, t)) as pool:
            marks = pool.map(picture, range(count), chunksize=8)
        # A picture that stays the same is kept once, for longer.
        lines, n = ["ffconcat version 1.0"], 0
        while n < count:
            k = n + 1
            while k < count and marks[k] == marks[n]:
                k += 1
            lines += [f"file {n:04d}.png", f"duration {(k - n) / RATE + (1.2 if k == count else 0):.2f}"]
            last, n = n, k
        lines.append(f"file {last:04d}.png")
        (t / "list.txt").write_text("\n".join(lines))
        out = PICTURES / f"film-{name}{'-phone' if kind is Narrow else ''}.gif"
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "concat", "-i", t / "list.txt", "-filter_complex",
                        "split[a][b];[a]palettegen=max_colors=255:stats_mode=full[p];[b][p]paletteuse=dither=none:diff_mode=rectangle", "-fps_mode", "vfr", t / "raw.gif"], check=True)
        subprocess.run(["gifsicle", "-O3", "--lossy=12", "-o", out, t / "raw.gif"], check=True)
        see_through(out)
        print(out.name, scene_size(out), f"{out.stat().st_size / 1e6:.2f} MB", f"{count / RATE:.1f} s", flush=True)


def see_through(file):
    """Gives it round corners, as the other pictures have. Only the first picture draws them, the others leave them alone: kept as
    see-through pictures from the start, the files would be many times bigger."""
    data = bytearray(file.read_bytes())
    assert data[10] & 0x80, "No colors for all pictures"
    colors = [tuple(data[13 + 3 * i:16 + 3 * i]) for i in range(2 << (data[10] & 7))]
    at = data.index(b"\x21\xf9\x04")
    if data[at + 3] & 1:
        with Image.open(file) as gif:
            assert gif.convert("RGBA").getchannel("A").getextrema() == (255, 255), "The first picture has see-through parts already"
    data[at + 3] |= 1
    data[at + 6] = colors.index(CORNER)
    file.write_bytes(data)
    with Image.open(file) as gif:
        for n in range(gif.n_frames):
            gif.seek(n)
            shown = gif.convert("RGBA")
            for x in (0, gif.width - 1):
                for y in (0, gif.height - 1):
                    assert shown.getpixel((x, y))[3] == 0, f"{file.name}: a corner shows in picture {n}"


def scene_size(file):
    with Image.open(file) as i:
        return i.size


if __name__ == "__main__":
    folder = pathlib.Path(sys.argv[1])
    for name in sys.argv[2:] or FILMS:
        make(Wide, folder, name)
        make(Narrow, folder, name)
