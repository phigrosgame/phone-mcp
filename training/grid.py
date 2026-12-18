"""Draw a labelled coordinate grid on a screenshot so boxes can be read off in screen pixels.
usage: grid.py image [--step 100] [--scale 1.0] [-o out.jpg]   (scale = screen px per image px)"""
import argparse
from PIL import Image, ImageDraw
ap = argparse.ArgumentParser()
ap.add_argument("image"); ap.add_argument("--step", type=int, default=100)
ap.add_argument("--scale", type=float, default=1.0); ap.add_argument("-o", default=None)
ap.add_argument("--crop", default=None, help="x0,y0,x1,y1 in screen px: zoom into this part")
a = ap.parse_args()
im = Image.open(a.image).convert("RGB")
ox = oy = 0
if a.crop:
    x0, y0, x1, y1 = [int(v) for v in a.crop.split(",")]
    im = im.crop((int(x0 / a.scale), int(y0 / a.scale), int(x1 / a.scale), int(y1 / a.scale)))
    ox, oy = x0, y0
    z = 2
    im = im.resize((im.width * z, im.height * z)); a.scale /= z
d = ImageDraw.Draw(im)
W, H = im.size
sx = lambda v: (v - ox) / a.scale
sy = lambda v: (v - oy) / a.scale
x = (ox // a.step) * a.step
while sx(x) < W:
    if sx(x) >= 0:
        d.line([(sx(x), 0), (sx(x), H)], fill=(255, 0, 255), width=1)
        d.text((sx(x) + 2, 2), str(x), fill=(255, 255, 0))
    x += a.step
y = (oy // a.step) * a.step
while sy(y) < H:
    if sy(y) >= 0:
        d.line([(0, sy(y)), (W, sy(y))], fill=(0, 255, 255), width=1)
        d.text((2, sy(y) + 2), str(y), fill=(255, 255, 0))
    y += a.step
out = a.o or a.image.rsplit(".", 1)[0] + "_grid.jpg"
im.save(out, quality=90)
print(out)
