#!/usr/bin/env python3
"""
Generate the Unanamorphic launcher icon set deterministically (Pillow).

Design: a glowing horizontal anamorphic lens — tall glass ellipse with a
blue coating rim, a bright horizontal streak flare through the centre (the
signature look), and soft vertical-oval bokeh ghosts. Drawn at 4x and
downscaled for crisp edges at every density.

Outputs:
  - app/src/main/res/mipmap-<density>/ic_launcher.png (+ _round) full-bleed
  - app/src/main/res/mipmap-xxxhdpi/ic_launcher_foreground.png (adaptive)

Re-run after design tweaks:  python3 scripts/generate_icon.py
"""
import math
import os

from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")
SS = 4  # supersampling factor
MASTER = 432 * SS  # adaptive foreground canvas


def lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def vertical_gradient(size, top, bottom):
    img = Image.new("RGB", (size, size))
    px = img.load()
    for y in range(size):
        c = lerp(top, bottom, y / max(size - 1, 1))
        for x in range(0, size, 4):
            for dx in range(min(4, size - x)):
                px[x + dx, y] = c
    return img


def build_master(with_background: bool) -> Image.Image:
    S = MASTER
    if with_background:
        img = vertical_gradient(S, (16, 24, 42), (7, 10, 17)).convert("RGBA")
    else:
        img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img, "RGBA")
    cx, cy = S / 2, S / 2

    # --- soft oval bokeh ghosts (vertical ellipses) ---
    ghosts = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    gd = ImageDraw.Draw(ghosts)
    ghost_specs = [
        (0.24, 0.30, 0.055, 0.11, (255, 190, 110, 70)),
        (0.78, 0.68, 0.045, 0.095, (120, 190, 255, 80)),
        (0.70, 0.22, 0.030, 0.065, (255, 255, 255, 55)),
        (0.30, 0.76, 0.026, 0.055, (170, 210, 255, 60)),
    ]
    for (gx, gy, gw, gh, col) in ghost_specs:
        x0, y0 = (gx - gw / 2) * S, (gy - gh / 2) * S
        x1, y1 = (gx + gw / 2) * S, (gy + gh / 2) * S
        gd.ellipse([x0, y0, x1, y1], fill=col)
        gd.ellipse([x0, y0, x1, y1], outline=(255, 255, 255, 40), width=3 * SS)
    ghosts = ghosts.filter(ImageFilter.GaussianBlur(6 * SS))
    img.alpha_composite(ghosts)
    d = ImageDraw.Draw(img, "RGBA")

    # --- main lens glass: tall ellipse ---
    lw, lh = 0.46 * S, 0.62 * S
    x0, y0, x1, y1 = cx - lw / 2, cy - lh / 2, cx + lw / 2, cy + lh / 2
    # glass body (deep blue with vertical falloff painted in bands)
    glass = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    gd2 = ImageDraw.Draw(glass)
    bands = 220
    for i in range(bands):
        t = i / (bands - 1)
        # darker at edges, luminous blue near centre band
        glow = math.exp(-((t - 0.5) ** 2) / 0.045)
        base = lerp((10, 16, 30), (26, 54, 102), glow)
        top_i = y0 + (y1 - y0) * i / bands
        bot_i = y0 + (y1 - y0) * (i + 1) / bands
        gd2.rectangle([x0, top_i, x1, bot_i], fill=base + (255,))
    mask = Image.new("L", (S, S), 0)
    md = ImageDraw.Draw(mask)
    md.ellipse([x0, y0, x1, y1], fill=255)
    img.paste(Image.composite(glass, Image.new("RGBA", (S, S), (0, 0, 0, 0)), mask),
              (0, 0), mask)
    d = ImageDraw.Draw(img, "RGBA")

    # glass rim (coating blue) + inner aperture ring
    for wdt, col in [(7 * SS, (110, 190, 255, 255)), (2 * SS, (210, 235, 255, 255))]:
        d.ellipse([x0, y0, x1, y1], outline=col, width=wdt)
    ix0, iy0 = cx - lw * 0.31, cy - lh * 0.31
    ix1, iy1 = cx + lw * 0.31, cy + lh * 0.31
    d.ellipse([ix0, iy0, ix1, iy1], outline=(90, 150, 220, 160), width=4 * SS)
    # aperture blades hint (hexagon-ish inner shape)
    pts = []
    for k in range(6):
        a = math.radians(60 * k + 30)
        pts.append((cx + lw * 0.20 * math.cos(a), cy + lh * 0.20 * math.sin(a)))
    d.line(pts + [pts[0]], fill=(140, 190, 240, 120), width=4 * SS, joint="curve")

    # specular highlight crescent (upper-left inside glass)
    hl = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    hd = ImageDraw.Draw(hl)
    hd.ellipse([cx - lw * 0.30, cy - lh * 0.42, cx - lw * 0.05, cy - lh * 0.18],
               fill=(190, 220, 255, 110))
    hl = hl.filter(ImageFilter.GaussianBlur(8 * SS))
    img.alpha_composite(hl)
    d = ImageDraw.Draw(img, "RGBA")

    # --- horizontal streak flare through centre (signature) ---
    streak = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    sd = ImageDraw.Draw(streak)
    half = 0.49 * S
    # wide soft blue streak
    sd.rectangle([cx - half, cy - 0.020 * S, cx + half, cy + 0.020 * S],
                 fill=(70, 150, 255, 120))
    # taper the ends by erasing with gradient alpha mask
    taper = Image.new("L", (S, S), 0)
    td = ImageDraw.Draw(taper)
    td.rectangle([cx - half, cy - 0.020 * S, cx + half, cy + 0.020 * S], fill=255)
    taper = taper.filter(ImageFilter.GaussianBlur(10 * SS))
    streak.putalpha(Image.composite(streak.split()[3],
                                     Image.new("L", (S, S), 0), taper))
    streak = streak.filter(ImageFilter.GaussianBlur(3 * SS))
    img.alpha_composite(streak)
    d = ImageDraw.Draw(img, "RGBA")
    # bright core line + lens centre glint
    d.line([cx - half * 0.98, cy, cx + half * 0.98, cy], fill=(235, 245, 255, 255), width=3 * SS)
    d.ellipse([cx - 0.028 * S, cy - 0.028 * S, cx + 0.028 * S, cy + 0.028 * S],
              fill=(255, 255, 255, 255))
    return img


def save(img, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path)
    print("wrote", os.path.relpath(path, ROOT), img.size)


def main():
    fg = build_master(with_background=False)
    bg = build_master(with_background=True)

    densities = {
        "mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192,
    }
    for name, size in densities.items():
        legacy = bg.resize((size, size), Image.LANCZOS)
        save(legacy, os.path.join(RES, f"mipmap-{name}", "ic_launcher.png"))
        save(legacy, os.path.join(RES, f"mipmap-{name}", "ic_launcher_round.png"))

    # Adaptive foreground: 432x432 (108dp @ xxxhdpi) with art in the safe zone.
    adaptive = fg.resize((432, 432), Image.LANCZOS)
    save(adaptive, os.path.join(RES, "mipmap-xxxhdpi", "ic_launcher_foreground.png"))

    # 1024 preview master for docs/store (not shipped in APK resources root)
    preview = bg.resize((1024, 1024), Image.LANCZOS)
    preview.save(os.path.join(ROOT, "docs", "icon-1024.png"))
    print("wrote docs/icon-1024.png")


if __name__ == "__main__":
    main()
