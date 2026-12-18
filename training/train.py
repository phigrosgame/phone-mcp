"""Train a YOLO11n detector from <proj>/labels.json and export it to ONNX for the phone.
usage: train.py <proj> [--imgsz 320] [--epochs 80] [--name NAME]"""
import argparse, os, random, shutil, sys
from PIL import Image
from common import load
ap = argparse.ArgumentParser()
ap.add_argument("proj"); ap.add_argument("--imgsz", type=int, default=320)
ap.add_argument("--epochs", type=int, default=80); ap.add_argument("--name", default=None)
ap.add_argument("--base", default="yolo11n.pt"); ap.add_argument("--batch", type=int, default=16)
a = ap.parse_args()
proj = os.path.abspath(a.proj)
name = a.name or os.path.basename(proj.rstrip("/"))
classes, boxes, scale = load(proj)
ds = os.path.join(proj, "yolo")
shutil.rmtree(ds, ignore_errors=True)
names = sorted(boxes)
random.Random(0).shuffle(names)
nval = max(1, len(names) // 6) if len(names) > 3 else 0
for i, n in enumerate(names):
    split = "val" if i < nval else "train"
    for sub in ("images", "labels"):
        os.makedirs(os.path.join(ds, sub, split), exist_ok=True)
    src = os.path.join(proj, "images", n)
    im = Image.open(src); W, H = im.size
    shutil.copy(src, os.path.join(ds, "images", split, n))
    with open(os.path.join(ds, "labels", split, os.path.splitext(n)[0] + ".txt"), "w") as f:
        for c, x0, y0, x1, y1 in boxes[n]:
            x0, y0, x1, y1 = x0 / scale, y0 / scale, x1 / scale, y1 / scale
            f.write("%d %.6f %.6f %.6f %.6f\n" % (classes.index(c), (x0 + x1) / 2 / W, (y0 + y1) / 2 / H, (x1 - x0) / W, (y1 - y0) / H))
if nval == 0:
    shutil.copytree(os.path.join(ds, "images", "train"), os.path.join(ds, "images", "val"))
    shutil.copytree(os.path.join(ds, "labels", "train"), os.path.join(ds, "labels", "val"))
with open(os.path.join(ds, "data.yaml"), "w") as f:
    f.write("path: %s\ntrain: images/train\nval: images/val\nnames:\n" % ds)
    for i, c in enumerate(classes):
        f.write("  %d: %s\n" % (i, c))
from ultralytics import YOLO
m = YOLO(a.base)
m.train(data=os.path.join(ds, "data.yaml"), imgsz=a.imgsz, epochs=a.epochs, batch=a.batch, device="cpu",
        project=os.path.join(proj, "runs"), name=name, exist_ok=True, workers=2, verbose=False, plots=False,
        fliplr=0.5, mosaic=1.0, degrees=0, hsv_h=0.01)
best = os.path.join(proj, "runs", name, "weights", "best.pt")
onnx = YOLO(best).export(format="onnx", imgsz=a.imgsz, simplify=True, opset=17)
out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "models", "%s-%d.onnx" % (name, a.imgsz))
os.makedirs(os.path.dirname(out), exist_ok=True)
shutil.copy(onnx, out)
print("MODEL", os.path.abspath(out))
