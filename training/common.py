import json, os
def load(proj):
    with open(os.path.join(proj, "labels.json"), encoding="utf-8") as f:
        L = json.load(f)
    return L["classes"], L["boxes"], L.get("scale", 1.0)
