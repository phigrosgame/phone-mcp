# 手機 MCP 交接（精簡版，2026-12-22 09:25）

## 現況
- 最後確認裝在手機上的是 6.31（2026-12-19 15:15 核對 sha 0613e443…）。6.32（versionCode 58，sha c3f7df84…）已打包，補丁 releases/phone-mcp-6.31-to-6.32.patch 已給主人，**主人有沒有裝沒確認過**。先用 `run_command as=shizuku: sha256sum "$(pm path com.phonemcp | sed 's/package://' | head -1)"` 對 sha。
- 12-22 09:23 這個任務收到 handoff 時，control_phone 連線是斷的（404），手機端可能要重跑 ~/mcp.sh 或重開 App 服務。
- 戰爭回響·警覺賽季：法度 普通、困難（AI 打，4分2秒）已過；狩獵、傀的普通與困難都過了（困難是主人自己打的）。主人建議接著試**殘酷**。聂菲斯、三位一體 IV–V 不打。
- 主人要我在他看得到的**主螢幕**打，不用獨立螢幕。手機要主人自己解鎖（AI 不碰 PIN）。

## 程式在哪
- GitHub 私人存取庫 phigrosgame/phone-mcp（main；6.32 程式是 0949cb7，之後只有這份交接的 commit）。專案資料夾 /mnt/project-files/phone-mcp 只到 6.17，**別在那裡改**，只拿 `release-key/`。補丁也會複製一份到 /mnt/project-files/phone-mcp/releases/。
- 打包：clone 存取庫 → `mkdir -p release-key && cp /mnt/project-files/phone-mcp/release-key/* release-key/` → `sudo apt-get update && sudo apt-get install -y aapt zipalign apksigner dalvik-exchange` → 改 app/build.gradle.kts 版本號 → `bash build.sh` → `bash tools/repack-sign.sh 舊版` → `bash tools/release.sh 舊版`（補丁約 314 KB）。改完 commit + push，handoff.md 加一段。
- 注意：補丁只能套在「手機上實際裝的那版」。12-19 曾經同版號重打包，主人已裝舊的，只好再出下一版。**版號一律往上加，不要覆蓋已給出去的版本。**
- dx 只吃 Java 8、不能用 lambda；ONNX Runtime 1.19.2。

## 主人的規則（重點）
- 繁體中文；要複製的文字放程式碼框；1 MB 以下的檔案（補丁）直接在聊天給，大的放存取庫 releases/。新版要主人自己按「更新」裝（不要 pm install）。不花錢、不抽卡、不接受條款、不碰付費通行證、不用 ×2 理智。凌晨 1 點（MaaEnd）、5 點與 6:15（MAA）不開終末地。主人說「打完了」「handoff」就照做，別事事問。
- 失敗先查原因（status、錄影、日誌），別一直重試。**改辨識前先用錄影驗證（war_echo test_frames），不要拿實戰去猜**——12-19 一連出了 6.26–6.32 七版就是因為沒先驗證。不懂就請主人示範（錄影＋觸控紀錄）。

## 主人的打法（主人軸，`auto_fight preset:"主人軸"`）
- 隊伍 02「對群」：1 萊萬汀、2 艾爾黛拉（小羊）、3 狼衛、4 安塔爾。**萊萬汀站場**。
- 開場先放安塔爾、狼衛技能；連攜亮就按、絕不等；小羊連攜後放小羊技能；狼衛技能掛火；龍火滿 4 層放萊萬汀技能；大招：羊、狼隨時，安塔爾先、萊萬汀後。
- **萊萬汀技能放的過程中閃避，熔火就放不出去**（技能還是會打）；大招時也只要打、不要閃。反過來：怪跑走時可以故意閃避取消熔火（還沒做）。
- 小羊技能把羊丟地上，要走過去踩才回血（約 900）——還沒做。
- 參數：`auto_fight action:start preset:"主人軸" model:"int8" health_switch:false max_s:300`。

## 6.26–6.32 改了什麼
- auto_fight（6.30）：color_dodge 預設只在 plunge_every_s>0（聂菲斯）時開——狩獵那場 28 次閃避全是紫色特效誤判。萊萬汀技能後 2.5 秒、任何大招後 4 秒不閃避（log 有 `WHY skip dodge`）。
- war_echo touch_start（找光點）：
  - 6.32 流程：先找光點（前方→轉 180→左右）。光點在腳邊（y≥0.62）就把搖桿推向它在畫面上的方向（每次 0.2 秒）；在遠處轉一次鏡頭對準後直走（每次 0.35 秒，最多 24 次）；偏到旁邊 >0.1 才再對準。
  - 提示條：深色條（x 0.675–0.725、y 0.59）＋左端白色圓形圖示（0.6225,0.592），一張就算；點 (0.64,0.59)。按完等最多 6 秒看左上任務字「触摸光点」是否消失。走路途中每 4 次也看一次任務字（走進光點有時直接開打）。
  - `war_echo action:status` 跑的時候會即時顯示 log，每行有 [秒數]。
  - `war_echo action:test_frames`（要用 `call_tool` 傳 `{"name":"錄影名"}`，直接呼叫沒有 name 欄位）：每張畫面輸出 BAR／glow。
- **6.32 還沒在實戰測過。**

## 驗證素材（手機 App 的錄影，record_frames）
- owner_walk（法度/狩獵，主人自己走）：提示條在 49–50（87–89、119 是主人重來）。
- owner_walk2（傀，主人自己走）：光點就在出生點右前方腳邊 (0.60–0.69,0.57–0.80)，主人只推 0.54 秒就出提示（觸控紀錄 /sdcard/Documents/phone-mcp/touch_owner3.txt）。提示條 32–139 全抓到、零誤判。
- touch_dbg：AI 失敗的那次，提示條只在第 20 張。
- 已知誤判：開打後右下技能鍵會被當成光點 (0.73,0.75)，只影響開打後。

## 打一關的步驟（主螢幕）
1. 開遊戲：`open_app com.gryphline.endfield.gp` → `script_start endfield_login`（約 2 分鐘；遊戲還開著時會直接回到上次的畫面）。
2. 活動中心 (1740,56) → 戰爭回響 → 前往 (2110,970) → 警覺賽季頁。分頁：法度 (380,54)、狩獵 (608,54)、傀 (874,54)。選難度 → 開始挑戰 (2028,972) → 編隊頁開始挑戰 (2036,974) → 關閉關卡說明（法度/傀 (2061,270)，狩獵說明框較大在 (2059,305)）。
3. `war_echo action:touch_start`，status 看到 touched 後立刻開 auto_fight（不要等，12-19 狩獵因為晚開 40 秒時間不夠）。
4. 撤離 (228,52) → 確認 (1415,736)；成功畫面「完成」(2020,970)。

## 下一步
- 對 sha 確認 6.32 有沒有裝；裝了就試殘酷（法度、狩獵、傀都有殘酷可選）。
- 可以做：開打確認改用「戰鬥 HUD 技能鍵出現」（按觸碰後下一張就出現，比讀任務字快）；記住每關出生時光點方向；touch_start 完成後自動接 auto_fight；萊萬汀熔火的反向閃避；踩羊補血；聂菲斯紅圈偵測。
- 主畫面截圖每張約 0.5 秒，是找光點與閃避反應的上限；可試主人開「即時畫面」。
- 觸控紀錄（看主人怎麼按）：`run_command as=shizuku: nohup timeout 120 getevent -lt /dev/input/event5 > /sdcard/Documents/phone-mcp/touch_X.txt &`，termux 用 `awk -f ~/touch.awk 檔案` 整理。
- 詳細歷史在存取庫 handoff.md；手機筆記 phone_notes；經驗檔 /sdcard/Documents/phone-mcp/endfield-ops.md。
