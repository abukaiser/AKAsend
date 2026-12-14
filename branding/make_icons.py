"""Regenerates AKAsend launcher icons and the in-app logo from branding/akasend_logo_source.png.

Usage: python3 branding/make_icons.py branding/akasend_logo_source.png app/src/main/res
Requires Pillow and NumPy.
"""
import sys, os
from PIL import Image
import numpy as np
src, res = sys.argv[1], sys.argv[2]
im = np.asarray(Image.open(src).convert("RGB")).astype(np.float32)
# The source may sit on an off-white (e.g. cream) background: measure it on the border and
# rescale each channel so that background becomes pure white.
border = np.concatenate([im[:8].reshape(-1, 3), im[-8:].reshape(-1, 3), im[:, :8].reshape(-1, 3), im[:, -8:].reshape(-1, 3)])
bg = np.median(border, axis=0)
im = np.clip(im * (255.0 / np.maximum(bg, 1.0)), 0, 255)
# Cut the logo out by colour: the logo is purple/lavender (blue well above green), while the
# background and its soft drop shadow are neutral grey. So alpha ramps up with (blue - green),
# which drops the shadow and keeps the light lavender parts fully opaque.
chroma = im[..., 2] - im[..., 1]
a = np.clip((chroma - 14) / 16.0, 0, 1)
# Fill pinholes (near-white highlights inside the logo): anything the background can't reach
# from the image border is part of the logo.
from PIL import ImageDraw
solid = Image.fromarray(((a > 0.5) * 255).astype(np.uint8))
pad = Image.new("L", (solid.width + 2, solid.height + 2), 0); pad.paste(solid, (1, 1))
ImageDraw.floodfill(pad, (0, 0), 128)
inside = np.asarray(pad)[1:-1, 1:-1] != 128
a = np.where(inside, np.maximum(a, 1.0), a)
rgb = im
rgba = np.dstack([rgb, a * 255]).astype(np.uint8)
logo = Image.fromarray(rgba, "RGBA")
bbox = Image.fromarray((a > 0.05).astype(np.uint8) * 255).getbbox()
logo = logo.crop(bbox)
print("cropped", logo.size)

# Adaptive icon layers are 108dp square (1024 px masters). The cropped logo is centred and fitted,
# by its larger side, inside a 525 x 525 box on a 1024 x 1024 canvas: the same proportion at every
# density, so it stays well inside even a 66dp circle mask.
MASTER, BOX = 1024, 525
# Background layer: plain milk-white (keep in step with ic_launcher_background in values/colors.xml).
BACKGROUND = (0xFF, 0xFD, 0xF7)
dens = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
def fit(img, box):
    w, h = img.size; s = min(box / w, box / h)
    return img.resize((max(1, round(w * s)), max(1, round(h * s))), Image.LANCZOS)
def layers(size):
    """Foreground (transparent, logo only) and monochrome (white silhouette) at size x size px."""
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    f = fit(logo, size * BOX / MASTER)
    canvas.alpha_composite(f, ((size - f.width) // 2, (size - f.height) // 2))
    al = np.asarray(canvas)[..., 3]
    mono = np.zeros((size, size, 4), np.uint8); mono[..., :3] = 255; mono[..., 3] = np.where(al > 128, 255, 0)
    return canvas, Image.fromarray(mono, "RGBA")
for name, d in dens.items():
    size = round(108 * d)
    out = os.path.join(res, f"mipmap-{name}"); os.makedirs(out, exist_ok=True)
    fg, mono = layers(size)
    fg.save(os.path.join(out, "ic_launcher_foreground.png"), optimize=True)
    mono.save(os.path.join(out, "ic_launcher_monochrome.png"), optimize=True)
# 1024 x 1024 masters of the three layers (for stores, websites and other uses).
md = os.path.join(os.path.dirname(os.path.abspath(__file__)), "icon"); os.makedirs(md, exist_ok=True)
fg, mono = layers(MASTER)
fg.save(os.path.join(md, "ic_launcher_foreground.png"), optimize=True)
mono.save(os.path.join(md, "ic_launcher_monochrome.png"), optimize=True)
Image.new("RGB", (MASTER, MASTER), BACKGROUND).save(os.path.join(md, "ic_launcher_background.png"), optimize=True)
full = Image.new("RGBA", (MASTER, MASTER), BACKGROUND + (255,)); full.alpha_composite(fg)
full.convert("RGB").save(os.path.join(md, "ic_launcher_full.png"), optimize=True)
print("logo box", fit(logo, BOX).size)
# In-app header logo
nd = os.path.join(res, "drawable-nodpi"); os.makedirs(nd, exist_ok=True)
fit(logo, 720).save(os.path.join(nd, "akasend_logo.webp"), "WEBP", quality=90, method=6)
