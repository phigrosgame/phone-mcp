"""Draw labels.json boxes on the images into <proj>/check/."""
import os, sys
from PIL import Image, ImageDraw
from common import load
proj = sys.argv[1]
classes, boxes, scale = load(proj)
os.makedirs(os.path.join(proj, "check"), exist_ok=True)
colors = [(255, 0, 0), (0, 255, 0), (0, 128, 255), (255, 255, 0), (255, 0, 255)]
for name, bs in boxes.items():
    im = Image.open(os.path.join(proj, "images", name)).convert("RGB")
    d = ImageDraw.Draw(im)
    for c, x0, y0, x1, y1 in bs:
        k = classes.index(c)
        d.rectangle([x0 / scale, y0 / scale, x1 / scale, y1 / scale], outline=colors[k % 5], width=3)
        d.text((x0 / scale + 3, y0 / scale + 3), c, fill=colors[k % 5])
    im.save(os.path.join(proj, "check", name))
print("wrote", len(boxes), "images to", os.path.join(proj, "check"))
