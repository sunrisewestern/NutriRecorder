"""Neon line-art launcher icon for NutriRecorder: an apple with a leaf and a heartbeat pulse,
cyan -> magenta -> orange glow on dark navy, matching LiftTracker / Run Analyzer icons."""
import math, os, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

OUT = sys.argv[1]          # res directory
PREVIEW = sys.argv[2]      # preview png path
S = 2048                   # working size of the 108dp foreground canvas (supersampled)

def bez(p0, p1, p2, p3, n=80):
    pts = []
    for i in range(n + 1):
        t = i / n
        mt = 1 - t
        x = mt**3*p0[0] + 3*mt*mt*t*p1[0] + 3*mt*t*t*p2[0] + t**3*p3[0]
        y = mt**3*p0[1] + 3*mt*mt*t*p1[1] + 3*mt*t*t*p2[1] + t**3*p3[1]
        pts.append((x, y))
    return pts

def apple_outline():
    right = []
    right += bez((0, -0.52), (0.22, -0.80), (0.86, -0.78), (0.90, -0.18))
    right += bez((0.90, -0.18), (0.94, 0.35), (0.62, 0.88), (0.30, 0.90))[1:]
    right += bez((0.30, 0.90), (0.17, 0.91), (0.09, 0.82), (0, 0.80))[1:]
    left = [(-x, y) for (x, y) in reversed(right)]
    return right + left[1:]

def stem():
    return bez((0.0, -0.52), (0.0, -0.70), (0.04, -0.86), (0.12, -0.98), 30)

def leaf():
    a = bez((0.10, -0.80), (0.18, -1.05), (0.42, -1.10), (0.58, -1.00), 40)
    b = bez((0.58, -1.00), (0.48, -0.80), (0.26, -0.72), (0.10, -0.80), 40)
    return a + b[1:]

def pulse():
    # baseline y=0.08; spike crosses the apple, then trails to the right like Run Analyzer's pulse
    y0 = 0.10
    pts = [(-0.50, y0), (-0.30, y0), (-0.22, y0 - 0.09), (-0.14, y0), (-0.07, y0),
           (0.00, y0 - 0.40), (0.10, y0 + 0.32), (0.19, y0 - 0.13), (0.26, y0),
           (1.00, y0)]
    return pts

def transform(pts, cx, cy, scale):
    return [(cx + x * scale, cy + y * scale) for (x, y) in pts]

def stroke_mask(paths, width, size):
    m = Image.new("L", (size, size), 0)
    d = ImageDraw.Draw(m)
    r = width / 2
    for pts, closed in paths:
        seq = pts + ([pts[0]] if closed else [])
        d.line(seq, fill=255, width=int(width), joint="curve")
        for p in ([seq[0], seq[-1]] if not closed else []):
            d.ellipse([p[0]-r, p[1]-r, p[0]+r, p[1]+r], fill=255)
        # round every vertex so sharp pulse corners don't notch
        for p in seq:
            d.ellipse([p[0]-r, p[1]-r, p[0]+r, p[1]+r], fill=255)
    return m

def gradient(size, x0, x1):
    stops = [(0.0, (34, 211, 238)), (0.5, (224, 64, 251)), (1.0, (255, 159, 67))]
    xs = np.clip((np.arange(size) - x0) / max(1, (x1 - x0)), 0, 1)
    rgb = np.zeros((size, 3))
    for i in range(len(stops) - 1):
        a, ca = stops[i]; b, cb = stops[i + 1]
        sel = (xs >= a) & (xs <= b)
        t = ((xs[sel] - a) / (b - a))[:, None]
        rgb[sel] = np.array(ca) * (1 - t) + np.array(cb) * t
    img = np.repeat(rgb[None, :, :], size, axis=0)
    return img  # float HxWx3

def render_glyph(size, glyph_scale):
    cx, cy = size * 0.50, size * 0.53
    sc = size * glyph_scale
    a_cx = cx - sc * 0.11
    apple = transform(apple_outline(), a_cx, cy, sc * 0.42)
    stm = transform(stem(), a_cx, cy, sc * 0.42)
    lf = transform(leaf(), a_cx, cy, sc * 0.42)
    pl = transform(pulse(), a_cx, cy, sc * 0.62)
    paths = [(apple, True), (stm, False), (lf, True), (pl, False)]
    w = size * 0.026
    mask = stroke_mask(paths, w, size)
    core = stroke_mask(paths, w * 0.38, size)
    xs = [p[0] for p, _ in [(q, 0) for path, _ in paths for q in path]]
    grad = gradient(size, min(xs), max(xs))

    out = np.zeros((size, size, 4))
    def add(layer_alpha, color, strength):
        a = np.clip(layer_alpha * strength, 0, 1)[..., None]
        # "over" compositing onto out (non-premultiplied -> premultiplied math)
        out_rgb = out[..., :3] * out[..., 3:4]
        new_rgb = color * a + out_rgb * (1 - a)
        new_a = a + out[..., 3:4] * (1 - a)
        out[..., :3] = np.where(new_a > 0, new_rgb / np.maximum(new_a, 1e-6), 0)
        out[..., 3:4] = new_a

    m = np.asarray(mask, dtype=float) / 255
    for radius, strength in [(size * 0.045, 0.55), (size * 0.022, 0.75), (size * 0.009, 0.9)]:
        blurred = np.asarray(mask.filter(ImageFilter.GaussianBlur(radius)), dtype=float) / 255
        add(blurred, grad, strength * 1.6)
    add(m, grad, 1.0)
    c = np.asarray(core.filter(ImageFilter.GaussianBlur(size * 0.002)), dtype=float) / 255
    add(c, grad * 0.35 + 255 * 0.65, 0.95)
    return Image.fromarray(np.clip(np.dstack([out[..., :3], out[..., 3] * 255]), 0, 255).astype(np.uint8), "RGBA")

def background(size, rounded):
    y, x = np.mgrid[0:size, 0:size]
    d = np.sqrt((x - size * 0.5) ** 2 + (y - size * 0.42) ** 2) / (size * 0.75)
    inner = np.array([22, 32, 48]); outer = np.array([10, 16, 28])
    rgb = inner * (1 - np.clip(d, 0, 1)[..., None]) + outer * np.clip(d, 0, 1)[..., None]
    img = Image.fromarray(rgb.astype(np.uint8), "RGB").convert("RGBA")
    mask = Image.new("L", (size, size), 0)
    dm = ImageDraw.Draw(mask)
    if rounded == "circle":
        dm.ellipse([0, 0, size - 1, size - 1], fill=255)
    else:
        dm.rounded_rectangle([0, 0, size - 1, size - 1], radius=int(size * 0.22), fill=255)
    img.putalpha(mask)
    return img

# Adaptive foreground: glyph inside the 66dp safe circle of the 108dp canvas.
fg = render_glyph(S, 0.50)
legacy_glyph = render_glyph(S, 0.74)

densities = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
for name, k in densities.items():
    d = os.path.join(OUT, f"mipmap-{name}")
    os.makedirs(d, exist_ok=True)
    fg.resize((int(108 * k), int(108 * k)), Image.Resampling.LANCZOS).save(os.path.join(d, "ic_launcher_foreground.png"))
    for kind, shape in [("ic_launcher", "rounded"), ("ic_launcher_round", "circle")]:
        bg = background(S, shape)
        comp = Image.alpha_composite(bg, legacy_glyph)
        comp.putalpha(bg.getchannel("A"))
        comp.resize((int(48 * k), int(48 * k)), Image.Resampling.LANCZOS).save(os.path.join(d, f"{kind}.png"))

bg = background(S, "rounded")
store = Image.alpha_composite(bg, legacy_glyph)
store.putalpha(bg.getchannel("A"))
store.resize((512, 512), Image.Resampling.LANCZOS).save(PREVIEW)
print("done")
