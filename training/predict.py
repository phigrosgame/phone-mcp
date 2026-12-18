"""Run an exported ONNX detector on images and draw results: predict.py model.onnx img... [--conf 0.3]"""
import sys, os
from ultralytics import YOLO
args = [a for a in sys.argv[1:] if not a.startswith("--")]
conf = float(sys.argv[sys.argv.index("--conf") + 1]) if "--conf" in sys.argv else 0.3
m = YOLO(args[0], task="detect")
for p in args[1:]:
    if p == str(conf): continue
    r = m(p, conf=conf, verbose=False)[0]
    out = p.rsplit(".", 1)[0] + "_pred.jpg"
    r.save(filename=out)
    print(p, [(r.names[int(b.cls)], round(float(b.conf), 2), [int(v) for v in b.xyxy[0]]) for b in r.boxes], "->", out)
