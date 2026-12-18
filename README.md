# 手機 MCP：讓 AI 像人一樣操控你的 Android 手機

裝在手機上的 App。它自己就是一個 MCP 服務器，不用另外架服務器。AI（Claude Code、Claude Desktop、claude.ai 等 MCP 客戶端）連上來以後，可以：

- 看：截圖、讀出畫面上的文字和按鈕（帶座標）
- 點：點擊、雙擊、長按、滑動、拖動、按元素點
- 多指：幾根手指同時按、各走各的路線；也可以**一根手指一直按住不放**（像遊戲搖桿），同時用別的手指點按鈕
- 打字：在輸入框裡輸入任何語言的文字，按 Enter
- 腳本：AI 寫好規則存在手機上，手機自己看畫面（文字識別、找圖、找顏色）、自己點，不用每步都問 AI
- 系統鍵：返回、主頁、最近任務、通知欄、快捷設置、鎖屏
- App：列出已安裝的 App、按名字或包名打開

需要 Android 8.0 以上；截圖需要 Android 11 以上。

---

## 一、安裝（手機上）

1. 把 `phone-mcp.apk` 傳到手機，點開安裝（要允許"安裝未知來源應用"）。
2. 打開「手機 MCP」，點 **① 打開無障礙設置**，找到「手機 MCP」並打開。
   - 如果開關是灰色的（Android 13 起對自己裝的 APK 會這樣）：回到 App 點第二個按鈕進入應用信息 → 右上角 **⋮** → **允許受限設置**，再回去開。
3. Android 13 以上點 **允許通知**（服務開著時會一直有一條提醒，方便你知道 AI 能操控手機）。
4. 打開 **② 開啟 MCP 服務**。狀態顯示"運行中"就好了。
5. 小米、華為、OPPO、vivo 等手機：在電池設置裡把「手機 MCP」設成**不限制 / 允許後臺運行**，不然可能被系統關掉。

畫面上會顯示：連接網址（如 `http://192.168.1.23:8765/mcp`）和**密鑰**。沒有密鑰的請求一律拒絕。

## 二、連接方式 A：電腦和手機在同一個 Wi-Fi（最簡單）

**Claude Code**：在 App 裡點「複製 Claude Code 的連接命令」，貼到電腦終端執行，內容像這樣：

```bash
claude mcp add --transport http phone http://192.168.1.23:8765/mcp --header "Authorization: Bearer 你的密鑰"
```

**Claude Desktop**（用 mcp-remote 轉接，編輯 `claude_desktop_config.json`）：

```json
{
  "mcpServers": {
    "phone": {
      "command": "npx",
      "args": ["-y", "mcp-remote", "http://192.168.1.23:8765/mcp", "--allow-http",
               "--header", "Authorization: Bearer 你的密鑰"]
    }
  }
}
```

**其他支持 Streamable HTTP 的客戶端**：網址填 `http://手機IP:8765/mcp`，加 Header `Authorization: Bearer 你的密鑰`。只能填網址、不能加 Header 的工具，用 App 裡「複製帶密鑰的網址」（`...?token=你的密鑰`）。

手機 IP 可能會變（重連 Wi-Fi 後），變了就重新複製一次。

## 三、連接方式 B：給雲端用（claude.ai 自定義連接器等）

雲端的 AI 連不到你家裡的 Wi-Fi，需要一個公開的 https 網址。不用租服務器，用免費隧道就行，例如 Cloudflare Tunnel：

1. 在一臺和手機同一個 Wi-Fi 的電腦上裝 `cloudflared`，執行：
   ```bash
   cloudflared tunnel --url http://192.168.1.23:8765
   ```
   它會給你一個 `https://xxxx.trycloudflare.com` 網址。
   （也可以在手機上用 Termux 裝 cloudflared，執行 `cloudflared tunnel --url http://127.0.0.1:8765`，這樣不用電腦。）
2. 在 claude.ai 的「添加自定義連接器」裡填：
   ```
   https://xxxx.trycloudflare.com/mcp?token=你的密鑰
   ```

注意：
- 密鑰**一定要帶**（服務器本來就不接受沒密鑰的請求）。拿到"網址＋密鑰"的人就能操控你的手機，別分享出去。懷疑外洩就在 App 裡點「換一個新密鑰」。
- 免費快速隧道每次重開網址都會變，變了要改連接器設置。
- 不用的時候把隧道和 App 裡的服務開關關掉。

## 四、工具列表（AI 看到的）

| 工具 | 作用 |
|---|---|
| `get_screen_info` | 屏幕尺寸、方向、前臺 App、按住中的手指、手指數和時長上限 |
| `screenshot` | 截圖（會縮小，附上換算成屏幕座標的倍數） |
| `get_ui_tree` | 列出畫面元素：文字、id、範圍、中心點、可點/可輸入/可滾動 |
| `tap_element` | 按 `#編號`、文字或 id 點元素 |
| `tap` / `long_press` / `swipe` | 單指點擊（可雙擊）、長按、滑動 |
| `gesture` | **多指手勢**：每根手指有自己的路線、開始時間和時長，可同時進行 |
| `touch_down` / `touch_move` / `touch_up` | **按住不放**：手指按下後一直按著，跨多次調用移動、最後抬起 |
| `type_text` | 在輸入框打字，可選按 Enter |
| `press_key` | back / home / recents / notifications / quick_settings / power_dialog / lock_screen / screenshot / split_screen / enter |
| `open_app` / `list_apps` | 打開 App、列出 App |
| `wake_screen` / `wait` | 點亮屏幕、等待 |

動作類工具都可以加 `"screenshot_after": true`，做完順便回傳截圖，少一次來回。

### 遊戲式多指操作的例子

一隻手按住搖桿往右推，另一隻手連點攻擊鍵：

```text
touch_down  {"finger":"stick","x":250,"y":1800}
touch_move  {"finger":"stick","x":380,"y":1800,"duration_ms":150}   ← 搖桿推到右邊，手指不放
tap         {"x":1900,"y":1700}                                     ← 搖桿仍按著，再點攻擊
tap         {"x":1900,"y":1700}
touch_up    {"finger":"stick"}
```

一次調用裡精確安排時間（適合連招）：搖桿按住移動 600 ms，期間第 100 ms 和第 350 ms 各點一次技能：

```json
{"strokes":[
  {"points":[[250,1800],[380,1800],[380,1700]],"start_ms":0,"duration_ms":600},
  {"points":[[1900,1700]],"start_ms":100,"duration_ms":60},
  {"points":[[1750,1550]],"start_ms":350,"duration_ms":60}
]}
```

`gesture` 也能在同一次裡移動已按住的手指（`hold_moves`）和抬起它（`release`）。

## 五、腳本：AI 寫好放在手機上，自己跑（不用每步都問 AI）

AI 通過 MCP 把"規則"存到手機裡。腳本跑起來以後，手機自己看畫面、自己判斷、自己點，**不經過網絡也不經過 AI**，所以快很多，AI 斷線也照樣跑。直接操控的 17 個工具都還在，兩種可以一起用：AI 一邊看，一邊開關腳本、改腳本。

格式參考 MaaFramework / MaaEnd 的 Pipeline（節點 + 識別 + 動作 + next），但由 AI 來寫和改，什麼 App 都能用，不是固定只做一件事。

### 新增的工具

| 工具 | 作用 |
|---|---|
| `script_save` | 存一個腳本（名字、說明、入口節點、pipeline）。存之前會檢查格式，寫錯會列出所有錯誤 |
| `script_list` / `script_get` / `script_delete` | 列出、讀出、刪除腳本 |
| `script_start` / `script_stop` | 開始（可設最長幾分鐘）/ 停止，`"all"` 停全部。可以同時跑好幾個 |
| `script_status` | 狀態、現在在哪個節點、跑了幾輪、平均識別耗時、最近的日誌 |
| `recognize` | 用現在的畫面試一個節點，看找不找得到；`show:true` 回傳標好框的截圖（紅=選中、黃=其他結果、青=範圍）。AI 寫腳本時拿來調參數 |
| `ocr` | 讀畫面（或某一塊）上的文字，回傳每行文字、框、中心點、可信度 |
| `template_save` / `template_list` / `template_delete` | 從畫面切一塊存成"模板圖"（例如某個按鈕），給 TemplateMatch 用 |

### 例子：看到字母 A 就點右下角的鍵

```json
{
  "Watch": {"next": ["SeeA"], "timeout": -1},
  "SeeA": {
    "recognition": "OCR", "expected": "^A$", "roi": [0, 800, 1260, 600],
    "action": "Click", "target": [1100, 2500],
    "next": ["SeeA"], "timeout": -1, "rate_limit": 50
  }
}
```

意思：一直看畫面中間那一塊，讀到"A"就點 (1100, 2500)，然後繼續看。`timeout: -1` 是永遠等。

### 例子：讀一段文字再決定做什麼

```json
{
  "Start": {"next": ["Ready", "NotReady"]},
  "Ready":    {"recognition": "OCR", "expected": "開始作戰", "action": "Click", "target": true},
  "NotReady": {"recognition": "OCR", "roi": [0, 300, 800, 200], "action": "Log", "message": "現在顯示：{text}", "next": ["Start"]}
}
```

### 支持的識別

- `DirectHit`：不看畫面，直接成立
- `TemplateMatch`：在畫面上找模板圖（相似度 0~1，默認 0.7）
- `ColorMatch`：找某個顏色範圍（RGB / HSV / 灰度），可以要求最少多少像素、分成一塊一塊
- `OCR`：讀文字，`expected` 可用正則；可以只讀不找框（`only_rec`，更快）
- `And` / `Or`：組合幾個識別
- `Element`（我加的）：直接比對無障礙樹裡的按鈕文字 / id / 類別，普通 App 用這個最快最準

### 支持的動作

`Click`、`LongPress`、`Swipe`（可多點路線、最後按住 `end_hold`）、`MultiSwipe`（多指同時，各有開始時間）、`ClickKey`、`InputText`、`StartApp`、`StopTask`、`DoNothing`，加上我加的：

- `PhoneTool`：調用任何一個直接操控工具（例如 `touch_down` 按住搖桿）
- `Log`：寫一行日誌，`{text}` 換成剛讀到的文字

節點設置：`next`、`on_error`、`[JumpBack]` 前綴（做完回來繼續）、`interrupt`（舊寫法）、`timeout`、`rate_limit`、`pre_delay` / `post_delay`、`inverse`、`enabled`、`max_hit`、`roi`、`target` / `target_offset`、`order_by` / `index`。

### 跟 MaaFramework 不同的地方

- 座標用**手機真實像素**（Maa 用 720p 換算）。
- **沒做**：FeatureMatch、神經網絡分類 / 檢測、Custom、Command、Shell、StopApp 等。Command / Shell / Custom 是故意不做的：腳本只能點、滑、打字、讀畫面，不能在手機上執行任意程序，比較安全。
- 寫進去的不支持類型會在存的時候直接報錯，不會跑到一半才壞。

### 停止腳本

通知欄會顯示"腳本運行中：…"，上面有 **停止全部腳本** 按鈕；App 裡的「腳本」區也能一個一個開關。腳本結束時一定會把自己按住的手指放開。

## 六、即時畫面（給需要反應快的腳本用）

一般截圖 Android 限制每秒約 3 張。打開 App 裡的 **即時畫面**（會問你允許"錄製屏幕"），之後腳本和 `screenshot` 都改用連續畫面，畫面一變就有新的一張，不再受每秒 3 張的限制。通知欄會顯示"即時畫面開啟中"，可以隨時關。

## 七、速度（電腦上量的，手機上還沒量）

| 項目 | 電腦上 | vivo V50 估計 |
|---|---|---|
| 全屏 OCR（1080x2400） | 約 0.36~0.40 秒 | 約 0.5~1 秒 |
| 只讀一塊（ROI） | 約 0.17~0.19 秒 | 約 0.2~0.4 秒 |
| 只讀一行（only_rec） | 約 0.05 秒 | 約 0.1 秒 |
| 全屏找模板圖 | 約 0.07 秒 | 約 0.1~0.2 秒 |
| 全屏找顏色 | 約 0.05 秒 | 約 0.1 秒 |
| 腳本"看到 A → 點" 反應 | 約 0.57 秒（OCR） | 約 0.6~1.2 秒 |
| 腳本"看到紅色 → 閃避" 反應 | 約 0.26 秒（全屏顏色+模板） | 約 0.3~0.5 秒 |

想要快：**一定要設 `roi`**（只看畫面的一小塊），能用顏色或模板就別用 OCR，普通 App 用 `Element`。

## 八、vivo / OriginOS 不被關掉的設置

App 最下面有按鈕可以直接跳過去：

1. **電池**：設置 → 電池 → 後臺耗電管理 → 「手機 MCP」→ 允許後臺高耗電（或 App 裡按「忽略電池優化」）。
2. **鎖住**：打開最近任務，把「手機 MCP」往下拉，出現鎖頭。
3. **自啟動**：i管家 → 應用管理 → 權限管理 → 自啟動 → 打開「手機 MCP」。

## 九、Shizuku 模式（進階，可不用）

有 Shizuku 的話，App 會用 shell 身分做幾件固定的事（不會執行 AI 傳來的任意指令）：

- **真多指觸控**：直接送系統的觸控事件，最多 20 根手指、一次手勢最長 10 分鐘，按住的手指不會因為新手勢被取消。沒連上 Shizuku 時自動改回無障礙手勢。
- **更多按鍵**：音量、播放暫停、Tab、空白、刪除、方向鍵，或任何 `keycode_數字`。
- **即時畫面免同意**：按一次「讓即時畫面不用每次按允許」，之後開即時畫面不會再跳出詢問。
- **自我更新**：`update_self` 工具，只能裝「手機 MCP」自己、同一把簽名金鑰的新版，其他 App 一律被系統拒絕。每次安裝都寫進「記錄」。

設定步驟（vivo）：

1. 設定 → 系統管理 → 開發者選項 → 打開「無線調試」。（找不到開發者選項：設定 → 系統管理 → 關於手機 → 版本信息，連點「軟件版本號」7 次。）
2. 打開 Shizuku App → 「通過無線調試啟動」→ 「配對」，照提示在通知欄輸入配對碼，再按「啟動」。
3. 回到手機 MCP，按「向 Shizuku 要求授權」→ 允許。狀態顯示「已連上」就好了。
4. 手機重開機後，Shizuku 要再按一次「啟動」。

`get_screen_info` 會顯示現在觸控走哪一種、Shizuku 狀態和 App 版本。

## 十、更新和自我測試

- **一般更新（不用 Shizuku）**：在手機上打開 Claude Duet，點這個任務裡的 `phone-mcp.apk` 下載，打開它，按「更新」。直接覆蓋，不用先刪舊版（先刪的話密鑰會變）。連上手機的 AI 也可以照這個步驟自己點；遇到 vivo 要你輸入帳號密碼的畫面，請自己輸入。
- **用 Shizuku**：（5.4 起關閉）經 Shizuku 自己安裝會讓 Shizuku 弄丟授權，改由主人用系統安裝畫面安裝。
- 更新後 App 會自己重開服務（無障礙會自動重新連上），大約 20~40 秒後 AI 重新連上，用 `get_screen_info` 看版本。
- **`self_test`**：打開 App 自己的空白測試畫面（不會按到任何真的東西），測單點、按住一指再點另一指、滑動、截圖、文字辨識，回報每一步成功與否和花幾毫秒，最後關掉測試畫面。

## 十一、目前做不到或要注意的

- **速度**：AI 直接操控時每一步都要經過網絡和 AI 思考，通常要一到幾秒。需要快的部分請寫成腳本，在手機上自己跑。要精確時序就把整套動作寫進一次 `gesture`。
- **你自己摸屏幕會打斷 AI 的手勢**，按住中的手指也會被放開（Android 的規定）。
- 無障礙模式每次手勢最多約 10 根手指、60 秒；Shizuku 模式最多 20 根、10 分鐘（以 `get_screen_info` 顯示的為準）。
- 遊戲畫面通常讀不到元素，只能靠截圖看。有些遊戲或防作弊會忽略模擬的觸控。
- 遊戲自己畫的鍵盤、有些特殊輸入框，`type_text` 打不進去。
- 銀行、付款、DRM 影片等"禁止截圖"的畫面會截不到。
- 一般截圖每秒最多約 3 張（Android 限制）；打開「即時畫面」就沒有這個限制。
- 在線遊戲用自動化工具可能違反遊戲規則，有被封號的風險。這個 App 不做任何隱藏自動化或繞過防作弊的事。
- 不能幫你解開 PIN / 圖案鎖；屏幕要亮著（App 裡默認開著"保持屏幕亮"）。
- 同 Wi-Fi 直連用的是 http，密鑰在局域網裡是明文傳的；在公共 Wi-Fi 上建議別開。

## 十二、自己編譯

已附編好的 `phone-mcp.apk`（debug 簽名）。要改代碼後重編：

- **用 Android Studio**：直接打開這個資料夾（有 Gradle 設置），Run 就行。這份 Gradle 設置沒有實際跑過，如果版本對不上，讓 Android Studio 自動升級即可。
- **不用 Android Studio（Linux）**：
  ```bash
  sudo apt-get install aapt zipalign apksigner dalvik-exchange openjdk-17-jdk
  bash build.sh
  ```
  會產生 `phone-mcp.apk`。`debug.keystore` 是簽名用的，保留它，之後編的新版才能直接覆蓋安裝。

源碼在 `app/src/main/java/com/phonemcp/`：

- `McpServer.java`：MCP 服務器（Streamable HTTP、密鑰檢查），只用 Java 和 org.json
- `PhoneTools.java`：所有工具的實現
- `TouchManager.java`：多指和按住不放的邏輯
- `PhoneService.java`：無障礙服務，負責開關服務器和提醒通知
- `MainActivity.java`：設定畫面
- `Pipeline.java`：腳本引擎（格式檢查、識別、動作、流程）
- `Vision.java` / `Img.java`：模板和顏色識別（純 Java）
- `Ocr.java`：文字識別（ONNX Runtime + PaddleOCR PP-OCRv4 模型，Apache-2.0，`build.sh` 會自動下載）
- `ScriptManager.java` / `ScriptTools.java`：腳本存取、運行和對應的 MCP 工具
- `ScreenCapture.java` / `CaptureService.java`：即時畫面
- `ShizukuBridge.java` / `ShellService.java`：Shizuku 模式（ShellService 在 Shizuku 裡以 shell 身分執行，只做注入觸控/按鍵、免同意錄屏、安裝本 App）
- `SelfTools.java` / `TestActivity.java`：`self_test` 和 `update_self`

## 十三、4.0 新功能

- **即時畫面不用按允許**：Shizuku 連上時，即時畫面改由 Shizuku 直接鏡像螢幕，不再跳「開始錄製」的對話框。AI 可以用 `live_capture` 自己開關。沒連 Shizuku 時，還是要你按允許、選「整個屏幕」。
- **look**：一次拿到小圖（框好的）、模型找到的物件（含追蹤編號和速度）、需要時加上畫面文字。玩即時遊戲時用它代替 screenshot + recognize。
- **追蹤與預判**：腳本的識別加 `track:true` 就有編號和速度，`lock:true` 鎖定同一個目標；Steer 加 `lead_ms` 會瞄準目標幾毫秒後的位置。
- **Steer**：手指一直按著搖桿（或拖鏡頭），跟著目標的方向移動。
- **讀血條**：`Bar` 依顏色讀一條血條／能量條有多滿（0～1），可以存成共用數字。
- **共用數字**：`Var`、`SetVar` 和 `script_vars` 工具，讓同時跑的多個腳本互相配合，AI 也能從外面改。
- **連招**：`Combo` 依序點、按住、滑、按鍵、等待，最多 100 步。
- **錄遊戲畫面**：`record_frames` 每隔一段時間存一張畫面，`export` 會在「下載」資料夾產生 zip，你可以傳給 AI 拿去標註、訓練敵人模型。
- **通知與剪貼簿**：`notifications` 讀最近的通知（無障礙服務開著後才收到的），`clipboard` 讀寫剪貼簿（背景讀取要 Shizuku）。

## 十四、5.0 新功能
- **不用訓練就能找敵人：** ColorMatch 加 `connected:true` 後，每塊顏色各算一個（例如每條紅色血條），可加 `step`（每隔幾點看一次，2～4 快很多）、`min_size`、`max_size`、`aspect`（寬除以高，血條很扁，例如 [3,40]）、`merge`（把斷開的血條接起來）、`max_hits`。
- **找會動的東西：** 新的 `Motion` 辨識，比較這一幀和上一幀哪裡變了；整個畫面都在變（轉鏡頭、開選單）時不算，`save_as` 可以把變化比例存成共用數字。
- **腳本裡一直按住手指：** `TouchDown`、`TouchMove`、`TouchUp`（finger 名稱，"all" 全放開），腳本結束時會自動放開。
- **起點：** 沒給 entry 時，先找叫 start 的節點，再找沒有被其他節點跳過去的那一個（有些 AI 送來的 JSON 會把順序打亂）。
- **call_tool：** 用名稱呼叫任何工具，連接器的工具清單還沒更新時也能用新工具；`call_tool {name:"list"}` 列出 App 現在所有工具。
- **電腦端自動標框：** training/autolabel.py 用文字描述（例如 "enemy=monster"）讓大模型標框，再用 train.py 訓練手機用的小模型。

## 十五、5.1：獨立螢幕（像 Maa 的背景螢幕）

需要 Shizuku。AI 用 `virtual_display` 工具：

- `action:create`：開一個看不見的獨立螢幕（預設橫向、和實體螢幕同尺寸），工具會改看這個螢幕。
- `action:launch, package:...`：在獨立螢幕上開 App。App 已在主螢幕開著時，可能仍開在主螢幕；`restart:true` 會先關掉 App 再開（未存的進度會消失，要先問你）。
- `action:target, on:false/true`：工具改看實體螢幕或獨立螢幕。
- `action:status` / `action:close`。

看獨立螢幕時，截圖、文字辨識、偵測、腳本、點擊、滑動、按住、返回鍵都作用在獨立螢幕；`get_ui_tree`、`tap_element`、`type_text`、`open_app` 只能用在實體螢幕，會被拒絕。
有些遊戲在獨立螢幕上會黑畫面或拒絕執行；聲音仍從手機播出；兩個畫面同時跑較耗電、發熱。關掉 手機 MCP 時，獨立螢幕會一起關閉。

### 5.1.2 修正
- 獨立螢幕上的點擊、按鍵、OCR、腳本都已在手機上實測可用（時鐘 App：點分頁、返回鍵、腳本點「碼表」都成功）。
- 如果 App 已經開在實體螢幕上，Android 只會把那個視窗叫到前面，不會搬過來。5.1.2 會自動再試一次「開新視窗」；只允許一個視窗的 App（多數遊戲）就要先在實體螢幕關掉它，或用 restart:true（會關掉 App，先問人）。
- 直式 App 請用 width 1080、height 2392 建立獨立螢幕，不然會橫著畫。
- 畫面不動時不會有新畫面幀，狀態裡的每秒幀數現在會顯示 0，不再卡在舊數字。

## 十六、5.2：Gemini 與自動導航

**Gemini（Google AI Studio 免費 key）**
- App 裡的「Gemini」區：貼上 key → 儲存。key 只存在手機上，畫面之後只顯示「已設定／未設定」，任何工具都不會回傳 key。
- 「測試 Gemini」按鈕會測：列出模型、文字、圖片輸入、看手機畫面、工具呼叫（點按鈕）、JSON 格式回答、代理用的全部工具。
- 給 AI 用的工具：
  - `gemini`：把簡單、大量重複的工作交給 Gemini（看畫面、讀字、整理成 JSON）。
  - `gemini_agent`：給一個目標，Gemini 自己看畫面操作手機（沒有 Claude 用量時用）。App 裡也能直接填目標開始／停止。
- Gemini 代理的規則：不買東西、不付款、不抽卡、不輸入密碼或登入、不發訊息或貼文（除非目標寫清楚）、不刪東西；不確定就停下來問。

**自動導航 `follow_marker`**
- 在手機上每秒看好幾次畫面，找任務標記（終末地預設是螢光綠圈），按住搖桿往標記走，讀「NN m」距離。
- 距離不再變小就先跳，再往左／右繞、退後再繞；看不到標記就轉鏡頭找。到達、卡住或超時都會停下並回報。
- `setup` 可以改顏色、搖桿位置、跳躍鍵、距離位置，設定會記住，Gemini 代理也能用。

## 十七、5.3：AI 筆記（phone_notes）
- 任何 AI 連上這臺手機時，MCP 連線說明會叫它先讀 `phone_notes`，並直接附上「主人的規則」。
- `phone_notes` read 會給：手機現在的狀態（自動產生：版本、Shizuku、擷取畫面、Gemini、腳本、前景 App）、筆記（主人的規則、現在做到哪、進度紀錄）、操作手冊。
- AI 做完事用 append 留一行紀錄；要改規則或「現在做到哪」用 write。筆記存在手機上，更新 App 不會消失；手冊跟著 App 版本更新。
- 筆記拒收看起來像 key 或 token 的內容。App 首頁的「AI 筆記」按鈕可以直接看。

## 十八、5.4：更新改走系統安裝畫面（學 MAA）

- 查了 Shizuku 和 MAA（MaaFwApp）的原始碼：Shizuku 是按 App 的 uid 記住授權，正常更新不會掉；MAA 更新時是把 APK 交給系統安裝器（FileProvider + ACTION_VIEW），從不經 Shizuku 的 `pm install` 自己裝。
- 我們以前的「更新」按鈕和 `update_self` 都是在 Shizuku 的 shell 端跑 `pm install` 把自己蓋掉，正好和授權掉、卡「連線中」同時出現。
- 5.4：`update_self` 關閉；「更新」按鈕只用 Shizuku 讀下載資料夾，檢查簽章與版本後打開系統安裝畫面，由主人按「更新」。第一次 Android 會問要不要允許「手機 MCP」安裝應用程式，要不要允許由主人決定。

## 十九、開發注意事項（接手改程式的人必讀）

### 每發一版都要做的事
- **一定要給更新包（patch）**：主人是用 App 裡的「更新」按鈕套用 `phone-mcp-舊版-to-新版.patch` 來更新的，只給 APK 不夠。用 `bash tools/release.sh 舊版號`（例：`bash tools/release.sh 6.17`）一次產生 `releases/phone-mcp-新版.apk` 和 patch，並自己驗證（要看到 `patch ok`）。把 **patch 附在對話裡**給主人下載。
- 做 patch 前先確認手機上裝的就是 releases 裡的那個舊版，不然 patch 套不上：
  ```
  run_command as=shizuku: sha256sum "$(pm path com.phonemcp | sed 's/package://' | head -1)"
  ```
  跟 `sha256sum releases/phone-mcp-舊版.apk` 比對。
- 版本號在 `app/build.gradle.kts`（versionCode、versionName），每版都要加。手機拒絕裝版本號沒變大的 APK。
- 發完版：更新 `handoff.md`（現況、版本紀錄、下一版版號），再 commit + push 到 GitHub 存取庫（phigrosgame/phone-mcp）。GitHub Releases 這邊用不了，APK 直接放在存取庫的 `releases/`；大檔案一次推約 4 個。

### 安裝規則
- **新版要主人同意才能裝**（主人原話：「测试你随时都可以测，但是更新版本先不要」）。
- 只走系統安裝畫面（patch + App 的「更新」按鈕）。**不要用 Shizuku 的 `pm install`，也不要用 `update_self`**：會讓 Shizuku 掉授權。
- 裝完用 `get_screen_info` 確認版本號和 Shizuku「已連上」；掉了可以代按 Shizuku 的「允許」。

### 編譯
- 一定要在專案資料夾裡跑：`cd /mnt/project-files/phone-mcp && bash build.sh`（從別的資料夾跑會壞）。
- 容器重建後先裝工具：`sudo apt-get install aapt zipalign apksigner dalvik-exchange`。
- 用 dx 轉 dex：**只能 Java 8 位元碼、不能用 lambda 和方法參照**（手機上會 NoSuchMethodError metafactory，編譯時不會報錯）。用匿名類別代替。
- ONNX Runtime 卡在 **1.19.2**（新版要換成 d8 才能用）。int8 模型 + xnnpack 載入會失敗，用 cpu。
- 編譯輸出尾巴出現 Java 堆疊時，先看是不是 JAVA_TOOL_OPTIONS 的雜訊；以 `rc=0` 和 `apksigner verify` 通過為準。

### 簽章金鑰（最容易出大事）
- 6.17 起用主人自己的金鑰（`release-key/`：key.pk8、cert.pem、lineage）做金鑰輪替，舊的 `debug.keystore` 只簽 v1/v2。build.sh 會自動選。
- **金鑰換掉，手機就裝不上新版**，只能解除安裝重裝：設定、密鑰、權限全部重來，舊 patch 也全部作廢。
- build.sh 找不到金鑰會停下來；**不要用 `NEW_KEY=1` 硬生一把新的**，除非主人同意重裝。沒有金鑰就向主人要（見 handoff.md「簽章金鑰」）。
- 私鑰（key.pem、key.pk8、debug.keystore）不進存取庫，`.gitignore` 已擋；公開的 cert.pem 和 lineage 在 `release-key-public/`。

### 給主人檔案
- 放在手機的 `/storage/emulated/0/` 底下（例：`/storage/emulated/0/Download/`），指令裡寫完整路徑。Termux 的 `~/` 或 App 私有資料夾主人看不到。
- 檔案管理員看不到時，叫系統重新掃描：
  ```
  am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///storage/emulated/0/Download/檔名
  ```

### 連線與手機
- ngrok 免費方案每月 1 GB、2 萬次請求：截圖盡量小（max_size 960 以下），等待時每 10 秒看一次就好。
- 記憶體快滿時載入大模型可能把連線弄斷；戰鬥用 int8 模型。
- 錄影（record_frames）只有 App 自己讀得到，看錄影用 `record_frames action:preview`。
- 不要對 MaaMeow 資料夾做遞迴搜尋（會跑滿 30 秒、加重卡頓）。
- 密鑰、ngrok token、手機 PIN 不寫進任何檔案或訊息。

### 程式碼位置速查
- 自動戰鬥 `AutoFight.java`、戰爭回響 `WarEcho.java`、錄影 `MoreTools.java`、獨立螢幕 `ShellVd.java`、注入觸控 `ShellService.java`、尋路 `NavMesh` / `NavTools`。
- 手機上給 AI 的說明在 `app/src/main/assets/handbook.md`、`notes_default.md`：加新工具或改參數時一起改，不然手機上的 AI 不知道。
