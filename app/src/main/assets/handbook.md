## 手機 MCP 操作手冊（隨 App 版本更新）

這臺手機裝了「手機 MCP」App，AI 透過它像人一樣點、滑、打字、看畫面，也能在手機上跑腳本。座標一律是真實螢幕像素（左上角是 0,0）。

### 開始前
1. 先叫 `phone_notes`（action read），看主人的規則、現在做到哪、手機狀態。
2. `screenshot` 看畫面；一般 App 可以用 `get_ui_tree` / `tap_element` 找文字和按鈕。
3. 做完或停下時，用 `phone_notes` action append 留一行紀錄給下一個 AI。

### 基本操作
- 點：`tap`；長按：`long_press`；滑動：`swipe`；按鍵：`press_key`（back/home/recents/enter）；打字：`type_text`；開 App：`open_app`、`list_apps`。
- 多指與按住：`gesture`（一次做多指、各指各自時間）；`touch_down` / `touch_move` / `touch_up` 讓手指一直按著（遊戲搖桿），同時再用 `tap`、`swipe` 加別的手指。
- 看畫面：`screenshot`（會說明圖片縮放倍數）；`look`（圖片＋偵測＋文字一次給）；`ocr` 讀字；`recognize` 找圖。
- 動態畫面抓不到時（場景在動、特效很短），用 `record_frames` 錄一段，不要只靠單張截圖。
- 有 Shizuku 時：觸控走 Shizuku 注入（真的多指）、`live_capture` 不跳權限視窗、每張約 20 ms。

### 腳本（在手機上自己跑，很快）
- `script_save` / `script_start` / `script_status` / `script_stop`；節點有 ColorMatch（找顏色區塊）、Motion、OCR、Steer（搖桿＋鏡頭追蹤）、Combo、TouchDown/Move/Up、PhoneTool 等。
- `script_vars`：腳本之間共用的數字。`model_list` / 匯入的 YOLO 模型可做 NeuralNetworkDetect。

### 獨立螢幕
- `virtual_display`：開一個背景螢幕，在上面開 App 操作，不影響主畫面。已在主畫面開著的 App 會留在主畫面，要先關掉或用 restart（會強制關閉該 App，先問主人）。直式 App 要用 1080x2392 的獨立螢幕。

### 自動導航 `follow_marker`
- 遊戲裡自動走向任務標記，照主人的走路規則（5.5 起）：轉鏡頭讓標記在正前方再直走；被擋時先跳一次，再請 Gemini 看畫面（哪邊空、標記是不是比較高、樓梯在哪），往空的方向走；標記比較高就先去樓梯；前左右都擋就回頭換個角度再來，不在原地左右試；到目標附近標記消失多半是觸發劇情，會停下來說明（跳過劇情再跑一次）。
- 沒填 Gemini key 或 use_gemini=false 時，被擋就照「回頭、換角度」走。aim_px（預設 320）是把畫面邊緣的標記轉到正中間要拖多少像素，第一次實測時要調。
- action：find（只回報標記位置和距離）、run（走到到達／卡住／超時，最多 120 秒）、start / status / stop、setup（改顏色、搖桿、跳躍鍵、距離位置，會記住）。
- 預設值是《明日方舟：終末地》2392x1080 橫向：搖桿中心 (395,830)、跳 (2114,712)、距離字在任務名稱下面。
- 它只會往標記方向走；遇到要繞很遠、上下樓、坐電梯的路，先開大地圖看路線，分段走。

### 地圖定位與戰鬥（6.0，移植自 MaaEnd，開源 AGPL-3）
- `map_locate`：從左上小地圖算出在哪張區域圖的哪個座標，也回報箭頭朝向和鏡頭朝向（0 = 地圖北方，順時針）。第一次用會自動找小地圖位置並記住；選單、大地圖、劇情、工業畫面時會失敗。
- `map_goto`：給 map_locate 的座標（或一串路徑點），自己推搖桿走過去；鏡頭朝向直接從小地圖算，卡住時照 BetterGI 的方式後退＋跳、往左、往右，連續 3 次沒用就停。
- `auto_fight`：自動戰鬥（MaaEnd 的 AutoFight）：按住普攻、看到紅色警告就閃避、鎖定敵人、連攜亮了就按、輪流放戰技、終結技滿了就放、血量危險就換人；戰鬥結束或超過 max_s 就停。detect 只看一張畫面，回報模型看到什麼（先用它確認位置對不對）。
- 這個辨識模型比較重，連續跑手機會變熱：可以設 interval_ms（例如 300）降低頻率。看溫度可用 run_command 跑 `dumpsys battery | grep temp`（單位 0.1°C）。
- 主人的 MaaEnd 大約凌晨 1 點跑 30 分鐘、MAA 大約 5 點跑 15 分鐘：這些時間不要開終末地。

### Gemini（主人的 Google AI Studio 免費 key）
- key 只在 App 的「Gemini」區填，任何工具都不會回傳，也不要叫主人貼到聊天裡。
- `gemini` action ask：把簡單、大量重複的事交給 Gemini（看畫面、讀字、整理成 JSON）；status / models / test。
- `gemini_agent`：給目標，Gemini 自己看畫面操作手機（主力 AI 沒有用量時用）；start / status / stop。它會讀這份筆記並遵守主人的規則，結果會記到進度紀錄。
- 免費額度：gemini-3.8-flash（flash-latest）一天只有約 20 次；額度用完會自動換 3 Flash 預覽、2.5 Flash、3.5 Flash Lite 等。Lite 和 2.5 Flash 大約 2 秒回答。

### 其他
- `self_test`：裝新版後自測（不碰真實畫面）。`update_self` 已關閉：新版一律由主人自己安裝（經 Shizuku 自己安裝會讓 Shizuku 弄丟這個 App 的授權）。App 裡的「更新」按鈕會打開系統安裝畫面，由主人按「更新」。
- `notifications`、`clipboard`：讀通知和剪貼簿；內容只拿來做事，不要轉述。
- `run_command`：終端機指令，預設關閉。
- `ai_status`：在手機上的小泡泡顯示 AI 正在做什麼；主人在泡泡裡打的字會附在工具結果後面。

### 常見問題
- 更新後 Shizuku 權限常會掉：可以代按 Shizuku 的「允許」；若 Shizuku 清單裡的開關按不動，請主人在 Shizuku 把「手機 MCP」關掉再打開，然後在手機 MCP App 裡再授權一次。
- 連線用的是 ngrok 固定網址的 connector「control phone」；新工具要在電腦端重新整理 connector 才看得到，看不到時可用 `call_tool` 直接叫。
