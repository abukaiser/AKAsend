"""Regenerates AKAsend launcher icons and the in-app logo from branding/akasend_logo_source.jpg.

Usage: python3 branding/make_icons.py branding/akasend_logo_source.jpg app/src/main/res
Requires Pillow and NumPy.
"""
import sys, os
from PIL import Image
import numpy as np
src, res = sys.argv[1], sys.argv[2]
im = np.asarray(Image.open(src).convert("RGB")).astype(np.float32)
# "Color to alpha" against white: alpha from the darkest channel's distance to white.
dist = (255.0 - im.min(axis=2))
a = np.clip((dist - 6) / 60.0, 0, 1)           # near-white -> transparent, soft edge for shadows
a = np.where(dist > 66, 1.0, a)
safe = np.maximum(a, 1e-3)[..., None]
rgb = np.clip((im - 255.0 * (1 - a[..., None])) / safe, 0, 255)
rgba = np.dstack([rgb, a * 255]).astype(np.uint8)
logo = Image.fromarray(rgba, "RGBA")
bbox = Image.fromarray((a > 0.05).astype(np.uint8) * 255).getbbox()
logo = logo.crop(bbox)
print("cropped", logo.size)
logo.save("logo_transparent.png")

dens = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
def fit(img, box):
    w, h = img.size; s = min(box / w, box / h)
    return img.resize((max(1, round(w * s)), max(1, round(h * s))), Image.LANCZOS)
for name, d in dens.items():
    size = round(108 * d)
    out = os.path.join(res, f"mipmap-{name}"); os.makedirs(out, exist_ok=True)
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    # Whole logo box must fit in the 66dp safe circle: half-diagonal <= 33dp.
    w, h = logo.size; k = (2 * 33 * d) / ((w * w + h * h) ** 0.5)
    f = logo.resize((round(w * k), round(h * k)), Image.LANCZOS); canvas.alpha_composite(f, ((size - f.width) // 2, (size - f.height) // 2))
    canvas.save(os.path.join(out, "ic_launcher_foreground.png"), optimize=True)
    # Themed (monochrome) icon: opaque silhouette of the logo.
    al = np.asarray(canvas)[..., 3]
    mono = np.zeros((size, size, 4), np.uint8); mono[..., :3] = 255; mono[..., 3] = np.where(al > 128, 255, 0)
    Image.fromarray(mono, "RGBA").save(os.path.join(out, "ic_launcher_monochrome.png"), optimize=True)
# In-app header logo
nd = os.path.join(res, "drawable-nodpi"); os.makedirs(nd, exist_ok=True)
fit(logo, 720).save(os.path.join(nd, "akasend_logo.webp"), "WEBP", quality=90, method=6)
