# 手機 MCP 交接（精簡版，2026-12-19 14:25）

## 現況
- 手機上裝 6.24（已核對）；6.25（versionCode 51）已打包，補丁 releases/phone-mcp-6.24-to-6.25.patch（313 KB），**等主人安裝**。裝完用 `run_command as=shizuku: sha256sum "$(pm path com.phonemcp | sed 's/package://' | head -1)"` 對 6.25 APK sha `7b022379…`，再看 Shizuku「已連上」。
- 目前目標：戰爭回響·警覺賽季（典籍記錄：法度／描摹記錄：狩獵／造物記錄：傀），**只打沒打過的**。法度·普通已過（4分58秒，剩 2 秒）。下一步：法度·困難（Lv75）→ 狩獵 → 傀。**聂菲斯、三位一體 IV–V 不打**（主人說打不過）；丰碑揭示任務已全完成。
- 主人要我在他看得到的**主螢幕**打，不用獨立螢幕。手機要主人自己解鎖（AI 不碰 PIN）。

## 程式在哪
- 最新程式在 GitHub 私人存取庫 phigrosgame/phone-mcp（main，最新 commit 688ffac）。專案資料夾 /mnt/project-files/phone-mcp 只到 6.17，**別在那裡改**，只拿 `release-key/`（新金鑰，和存取庫 cert.pem 相同）。
- 打包：clone 存取庫 → `cp /mnt/project-files/phone-mcp/release-key/* release-key/` → `sudo apt-get install aapt zipalign apksigner dalvik-exchange` → 改 app/build.gradle.kts 版本號 → `bash build.sh` → `bash tools/repack-sign.sh 舊版` → `bash tools/release.sh 舊版`（補丁約 310 KB；不做 repack 會變 40 MB）。補丁複製到專案資料夾 releases/ 再附給主人。改完 commit + push，handoff.md 加一段。
- dx 只吃 Java 8、不能用 lambda；ONNX Runtime 1.19.2。

## 主人的規則（重點）
- 繁體中文；要複製的文字放程式碼框。新版要主人自己按「更新」裝（不要 pm install）。不花錢、不抽卡、不接受條款、不碰付費通行證、不用 ×2 理智。凌晨 1 點（MaaEnd）、5 點與 6:15（MAA）不開終末地。主人說「打完了」「給 handoff」這類就照做，別事事問。
- 失敗先查原因（status、錄影、日誌），別一直重試。不懂就問主人為什麼這樣操作。

## 主人的打法（主人軸，6.24 起 `auto_fight preset:"主人軸"`）
- 隊伍 02「對群」：1 萊萬汀、2 艾爾黛拉（小羊）、3 狼衛、4 安塔爾。**萊萬汀站場**。
- 開場先放安塔爾、狼衛技能；連攜亮就按、絕不等；小羊連攜出來後放小羊技能；中間用狼衛技能掛火（別狂按）；**龍火滿 4 層（血條左邊四瓣圖示）就放萊萬汀技能**；大招：羊、狼隨時，安塔爾先、萊萬汀後。
- 小羊技能會把羊丟地上，**要走過去踩才回血（約 900）**——還沒做。
- 有息壤高跳鈕的 Boss（聂菲斯）：Boss 飛起來出紅圈才高跳＋下落攻擊；不確定哪招會打到就一直閃。
- 參數：`auto_fight action:start preset:"主人軸" model:"int8" health_switch:false max_s:300`。

## 6.25 新功能
- 主人軸：非萊萬汀站場就每 3 秒切回；用四瓣圖示讀龍火（版面 480,647 'M'）；連攜沒偵測到也每 1.5 秒點連攜鍵。
- 戰鬥日誌：`auto_fight action:log`（lines／grep／from_s），每張畫面 SEE、每個決定 WHY、每個點擊 DO。少按東西就查這裡。
- `war_echo action:touch_start`：手機自己找白色光點、小步走過去、看到「觸碰」就按（遠端手動推搖桿會一直超過頭，別手動）。
- 沒息壤鈕的關卡不再點 (2130,415)（那裡是拍照鈕）。

## 打一關的步驟（主螢幕）
1. 開遊戲：`open_app com.gryphline.endfield.gp` → `script_start endfield_login`（約 2 分鐘進世界）。
2. 活動中心 (1740,56) 按 120 ms → 左列往下滑找「戰爭回響」→ 前往 (2110,970) → 會到警覺賽季頁 → 點記錄（法度 542,617）→ 選難度 → 開始挑戰 (2028,972) → 編隊頁開始挑戰 (2036,974) → 關閉關卡說明 (2061,270)。
3. `war_echo action:touch_start`，status 看到 touched 後等 3 秒再開 auto_fight。
4. 撤離 (228,52) → 確認 (1415,736)；成功畫面「完成」(2020,970)。

## 已知問題／下一步
- 踩羊補血；聂菲斯紅圈偵測（Boss 身上細的橘紅環，顏色比例分不出）。
- 主螢幕截圖每張約 0.5 秒（無障礙截圖）；同時錄影會更慢，錄影 interval 用 400 ms 以上。
- 錄影只有 App 讀得到：`record_frames action:preview`（用 call_tool 傳 from/count/step/tile/crop，crop 文字 "x,y,w,h" 分數）。
- 觸控紀錄（看主人怎麼按）：`run_command as=shizuku: nohup timeout 600 getevent -lt /dev/input/event5 > /sdcard/Documents/phone-mcp/touch_X.txt &`；termux 有 ~/touch.awk 整理（原始座標 X 0..10799、Y 0..23999，橫屏 sx=ry*2392/24000、sy=1079-rx/10）。
- 詳細歷史在存取庫 handoff.md；手機筆記 phone_notes；經驗檔 /sdcard/Documents/phone-mcp/endfield-ops.md。
