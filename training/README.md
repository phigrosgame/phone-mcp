# 訓練專用辨識模型（給 NeuralNetworkDetect / NeuralNetworkClassify）

最快的流程（5.0 起，用文字自動標框）：
1. 手機上用 `record_frames` 錄遊戲畫面，再用 `export` 存成 Download 裡的 zip，傳到電腦。
2. `python autolabel.py data/<專案> --zip 畫面.zip --classes "enemy=monster,enemy creature" "chest=treasure chest"`
   用大模型（YOLOE，看文字找東西）自動標框，寫出 labels.json 和 check/sheet.jpg（框畫在圖上，方便檢查）。
3. 看 check/ 的圖，把錯的框從 labels.json 刪掉或修正（AI 可以看圖幫忙改）。
4. `python train.py data/<專案> --imgsz 320 --epochs 80 --base ~/.cache/phone-mcp/weights/yolo11n.pt`，得到 models/<專案>-320.onnx。
5. 傳到手機，`model_import` 存進去，腳本用 NeuralNetworkDetect。
需要：pip install torch torchvision ultralytics onnx onnxslim onnxruntime；YOLOE 和文字模型約 630 MB，第一次會下載到 ~/.cache/phone-mcp/weights。
已在電腦上完整跑通一次（自動標框 → 訓練 → 匯出 ONNX，格式和手機上的 COCO 模型相同）。

手動標框的流程（AI 在雲端做，手機只負責截圖和跑模型）：
1. 用 `screenshot`（max_size 2400 = 原尺寸）收集遊戲畫面，存進 `data/<專案>/images/`。
2. `python grid.py 圖片` 產生帶座標格線的圖，AI 看圖標框，寫進 `data/<專案>/labels.json`：
   `{"classes": ["enemy", "boss"], "boxes": {"001.jpg": [["enemy", x0, y0, x1, y1], ...]}}`（螢幕像素）。
3. `python check.py data/<專案>` 把框畫回圖上確認。
4. `python train.py data/<專案> --imgsz 320 --epochs 80` 訓練 YOLO11n、匯出 ONNX（含標籤名稱）到 `../models/<專案>-<imgsz>.onnx`。
5. 把 .onnx 傳到手機下載資料夾，用 `model_import`（或 App 的「匯入偵測模型」）存進手機。
6. 腳本：`{"recognition":"NeuralNetworkDetect","model":"<名稱>","expected":["enemy"],"threshold":0.4}`。

小技巧：每種東西先標 30 到 50 張不同場景就能用；訓練後用 `predict.py` 在新截圖上跑，挑錯的補標再訓練。
