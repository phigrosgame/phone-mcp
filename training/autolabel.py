"""Label game frames automatically from words, with an open-vocabulary detector (YOLOE), so a small phone model can be
trained without drawing every box by hand.

usage:
  autolabel.py <proj> --classes "enemy=monster,enemy creature,robot" "chest=treasure chest" [--conf 0.25] [--zip frames.zip]

<proj>/images/ holds the frames (or give --zip with a record_frames export; it is unpacked into images/).
Each class is name=prompt1,prompt2,... (the prompts are what the big detector looks for; boxes are saved under name).
Writes <proj>/labels.json (the format train.py reads; existing hand-made boxes of an image are kept unless --redo)
and <proj>/check/ with every box drawn, plus check/sheet.jpg, a contact sheet of up to 24 frames to look over.
Then: fix or delete wrong boxes in labels.json (or drop an image from "boxes"), and run train.py.
"""
import argparse, json, os, sys, zipfile
from PIL import Image, ImageDraw

ap = argparse.ArgumentParser()
ap.add_argument("proj")
ap.add_argument("--classes", nargs="+", required=True)
ap.add_argument("--conf", type=float, default=0.25)
ap.add_argument("--zip", default=None)
ap.add_argument("--model", default="yoloe-11s-seg.pt")
ap.add_argument("--redo", action="store_true", help="replace boxes of images that already have some")
ap.add_argument("--max-area", type=float, default=0.5, help="drop boxes larger than this fraction of the frame")
a = ap.parse_args()

proj = os.path.abspath(a.proj)
img_dir = os.path.join(proj, "images")
os.makedirs(img_dir, exist_ok=True)
if a.zip:
    with zipfile.ZipFile(a.zip) as z:
        for n in z.namelist():
            base = os.path.basename(n)
            if base.lower().endswith((".jpg", ".jpeg", ".png")) and not base.startswith("."):
                with z.open(n) as src, open(os.path.join(img_dir, base), "wb") as dst:
                    dst.write(src.read())

classes, prompts = [], []
for spec in a.classes:
    name, _, words = spec.partition("=")
    name = name.strip()
    if not name:
        sys.exit("bad --classes entry: " + spec)
    classes.append(name)
    for w in (words or name).split(","):
        if w.strip():
            prompts.append((w.strip(), name))

lab_path = os.path.join(proj, "labels.json")
labels = {"classes": classes, "boxes": {}}
if os.path.exists(lab_path):
    with open(lab_path, encoding="utf-8") as f:
        old = json.load(f)
    for c in old.get("classes", []):
        if c not in classes:
            classes.append(c)
    labels["boxes"] = old.get("boxes", {})
    labels["classes"] = classes

from ultralytics import YOLOE

# the big detector and its text model (~630 MB) are downloaded once into a cache, not into the project
wdir = os.environ.get("PHONE_MCP_WEIGHTS", os.path.expanduser("~/.cache/phone-mcp/weights"))
os.makedirs(wdir, exist_ok=True)
here = os.getcwd()
os.chdir(wdir)
m = YOLOE(a.model)
words = [p for p, _ in prompts]
m.set_classes(words, m.get_text_pe(words))
os.chdir(here)

images = sorted(n for n in os.listdir(img_dir) if n.lower().endswith((".jpg", ".jpeg", ".png")))
done = 0
counts = {c: 0 for c in classes}
for n in images:
    if n in labels["boxes"] and labels["boxes"][n] and not a.redo:
        continue
    path = os.path.join(img_dir, n)
    r = m.predict(path, conf=a.conf, verbose=False)[0]
    W, H = r.orig_shape[1], r.orig_shape[0]
    bs = []
    for xyxy, c, s in zip(r.boxes.xyxy.tolist(), r.boxes.cls.tolist(), r.boxes.conf.tolist()):
        x0, y0, x1, y1 = [int(round(v)) for v in xyxy]
        if (x1 - x0) * (y1 - y0) > a.max_area * W * H:
            continue
        cname = prompts[int(c)][1]
        bs.append([cname, x0, y0, x1, y1])
        counts[cname] += 1
    labels["boxes"][n] = bs
    done += 1

with open(lab_path, "w", encoding="utf-8") as f:
    json.dump(labels, f, ensure_ascii=False, indent=1)

# draw every image with its boxes, and a contact sheet
chk = os.path.join(proj, "check")
os.makedirs(chk, exist_ok=True)
colors = [(255, 40, 40), (40, 255, 40), (40, 140, 255), (255, 255, 0), (255, 0, 255)]
thumbs = []
for n in images:
    im = Image.open(os.path.join(img_dir, n)).convert("RGB")
    d = ImageDraw.Draw(im)
    for c, x0, y0, x1, y1 in labels["boxes"].get(n, []):
        k = classes.index(c) if c in classes else 0
        d.rectangle([x0, y0, x1, y1], outline=colors[k % 5], width=max(2, im.width // 300))
        d.text((x0 + 3, y0 + 3), c, fill=colors[k % 5])
    im.save(os.path.join(chk, n.rsplit(".", 1)[0] + ".jpg"), quality=85)
    if len(thumbs) < 24:
        t = im.copy()
        t.thumbnail((360, 360))
        d = ImageDraw.Draw(t)
        d.text((4, 4), n, fill=(255, 255, 255))
        thumbs.append(t)
if thumbs:
    cw, ch = max(t.width for t in thumbs), max(t.height for t in thumbs)
    cols = min(6, len(thumbs))
    rows = (len(thumbs) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * cw, rows * ch), (20, 20, 20))
    for i, t in enumerate(thumbs):
        sheet.paste(t, ((i % cols) * cw, (i // cols) * ch))
    sheet.save(os.path.join(chk, "sheet.jpg"), quality=85)
print("labelled %d new images (%d total); boxes: %s" % (done, len(images), counts))
print("labels:", lab_path)
print("check:", chk)
