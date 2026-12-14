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

# Largest side of the logo, in dp. The visible launcher shape can be as small as a 66dp circle, so
# a near-square logo must stay well inside it.
LOGO_SIZE_DP = 50
dens = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
def fit(img, box):
    w, h = img.size; s = min(box / w, box / h)
    return img.resize((max(1, round(w * s)), max(1, round(h * s))), Image.LANCZOS)
for name, d in dens.items():
    size = round(108 * d)
    out = os.path.join(res, f"mipmap-{name}"); os.makedirs(out, exist_ok=True)
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    w, h = logo.size; k = (LOGO_SIZE_DP * d) / max(w, h)
    f = logo.resize((round(w * k), round(h * k)), Image.LANCZOS); canvas.alpha_composite(f, ((size - f.width) // 2, (size - f.height) // 2))
    canvas.save(os.path.join(out, "ic_launcher_foreground.png"), optimize=True)
    # Themed (monochrome) icon: opaque silhouette of the logo.
    al = np.asarray(canvas)[..., 3]
    mono = np.zeros((size, size, 4), np.uint8); mono[..., :3] = 255; mono[..., 3] = np.where(al > 128, 255, 0)
    Image.fromarray(mono, "RGBA").save(os.path.join(out, "ic_launcher_monochrome.png"), optimize=True)
# In-app header logo
nd = os.path.join(res, "drawable-nodpi"); os.makedirs(nd, exist_ok=True)
fit(logo, 720).save(os.path.join(nd, "akasend_logo.webp"), "WEBP", quality=90, method=6)
