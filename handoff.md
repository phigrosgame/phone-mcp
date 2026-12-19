# 手機 MCP 接手說明（handoff）

更新：2026-12-16 22:10（台北時間）。接手的人先讀這份，再讀手機上的 `phone_notes`（工具 phone_notes action read）。

## 一句話現況

- 手機上裝著 **6.18（versionCode 44）**（12-19 00:29 確認）。**6.19（versionCode 45）已打包，patch：releases/phone-mcp-6.18-to-6.19.patch（309 KB），等主人安裝**：auto_fight「fight over」誤判修正（Boss 戰時 EnemyBossHealth 在畫面就不算結束，且要連續 4 秒才算）。6.18 的 `ult_wait_s`／`combo_wait_s` 已在手機上，還沒實測。
- 目標：戰爭回響「斬首蓄勢·殘酷」還沒過（最好成績 2 隻 Boss 打掉 1 隻）。6.16 加了紅圈閃避，**還沒實測**。
- 22:09 時 MCP 連線是斷的（連接器回 404），要請主人重開 Termux 的 `~/mcp.sh` 和 App 的服務。

## 這是什麼

- Android App「手機 MCP」（套件名 com.phonemcp），本身就是 MCP 服務器，讓 AI 操控主人的 vivo V50（Android 16，Snapdragon 7 Gen 4，RAM 11 GB）。觸控用 Shizuku 注入（adb 等級，不是 root）。
- 主要用途：在獨立螢幕（virtual_display）上玩《明日方舟：終末地》（com.gryphline.endfield.gp，亞服），主人用主畫面互不干擾。螢幕 2392x1080。
- 主人回覆一律用繁體中文。

## 檔案在哪

- 專案資料夾：`/mnt/project-files/phone-mcp/`
- GitHub 私人存取庫：https://github.com/phigrosgame/phone-mcp （原始碼、模型、各版 APK 與 patch、build/ 中間檔、這份交接；只有簽章檔 debug.keystore 沒放，系統不讓它離開專案資料夾）。專案資料夾 /mnt/project-files 是「程式」這個頻道所有任務共用的，新開的任務也讀得到；別讓 build.sh 找不到 debug.keystore，它會自己生一把新的，簽出來的版本手機會拒絕更新。改完程式記得 commit + push。
- 原始碼：`app/src/main/java/com/phonemcp/`
  - AutoFight.java 自動戰鬥、WarEcho.java 戰爭回響自動進關、MoreTools.java（record_frames 錄影 / 預覽 / red_scan）、ShellVd.java 獨立螢幕、ShellService.java 注入觸控、McpServer.java、NavMesh / NavTools 尋路、Ocr、Nn
- 模型：`app/src/main/assets/models/autofightv13.onnx`（原版 38 MB）、`autofightv13_int8.onnx`（量化版 10 MB，戰鬥都用這個）
- 手機上給 AI 的說明：`app/src/main/assets/handbook.md`、`notes_default.md`
- 每個發出去的 APK 和更新包：`releases/`（phone-mcp-X.apk、phone-mcp-OLD-to-NEW.patch）
- 訓練與自動標註腳本：`training/`；給人看的使用說明：`README.md`
- 上一個接手者的工作筆記：`/mnt/project-files/.task-notes/cmsg_01FxgtrCXpgBtUrF8XAd5AZ2RMvpQ3yHJh2FqfEQT38jWz/working-notes.md`


## 簽章金鑰（6.17 起換成主人自己的金鑰）

- 6.17 起做了金鑰輪替：Android 9 以上手機認的是主人的新金鑰（CN=Phone MCP，憑證 SHA-256 238214a0e13afb88…），舊的 debug.keystore 只留著簽 v1/v2。
- 新金鑰放在專案資料夾 `release-key/`（key.pem、key.pk8、cert.pem、lineage），**不上傳存取庫**。主人自己也有一份備份。
- 主人可能把 key.pem 也自己傳到存取庫的 `release-key-public/`：有的話直接拿來用。
- 接手的人如果沒有 `release-key/`：向主人要 key.pem 和 cert.pem，放進 `release-key/`，再跑 `openssl pkcs8 -topk8 -inform PEM -outform DER -nocrypt -in key.pem -out key.pk8`。lineage 檔在存取庫的 `release-key-public/lineage`（裡面只有憑證，不是祕密）。
- build.sh 會自動判斷：有 release-key 就用新金鑰 + lineage 簽；有 debug.keystore 就一起簽；兩個都沒有就停下來。

## 打包、發版、安裝

- 打包：`cd /mnt/project-files/phone-mcp && bash build.sh`（要在專案資料夾裡跑，從 /tmp 跑會壞）。
  - 容器重建後先裝工具：`sudo apt-get install aapt zipalign apksigner dalvik-exchange`
  - 簽章金鑰 debug.keystore 在專案資料夾裡，不會變。
  - 用 dx 轉 dex：只能 Java 8 位元碼、**不能用 lambda**（會 NoSuchMethodError metafactory）；ONNX Runtime 卡在 **1.19.2**。
  - 版本號在 `app/build.gradle.kts`。下一版用 **6.18 / 44**。
- 發版：`bash tools/release.sh 舊版號`（例：`bash tools/release.sh 6.16`），產生 APK 和差分更新包（約 300 KB）並自己驗證。
- 發版前確認手機上的 APK 和 releases 裡的舊版一樣：
  `run_command as=app: sha256sum "$(pm path com.phonemcp | sed 's/package://' | head -1)"`
- 安裝：把 `.patch` 附在對話裡，主人下載後在 App 裡按「更新」，走系統安裝畫面（Play Protect：更多詳情 → 不掃描就安裝）。
  - **新版要主人同意才能裝**（主人原話：「测试你随时都可以测，但是更新版本先不要」）。不要用 Shizuku 的 pm install，也不要用 update_self（會讓 Shizuku 掉授權）。
  - 裝完用 get_screen_info 確認 Shizuku 還是「已連上」；掉了可以代按 Shizuku 的「允許」。

## 連線

- 手機上 Termux 跑 `~/mcp.sh`，用 ngrok 固定網域把手機的 MCP 服務接出來，Claude 這邊的連接器叫「control phone」。手機 VPN 會攔 TLS，mcp.sh 裡已處理憑證。
- 斷線（工具回 404 / Service Unavailable）：先等 50 秒左右再試一次（有時自己會回來）；還是不行就請主人重開 App 的服務和 `~/mcp.sh`。記憶體快滿時載入大模型可能把連線弄斷，所以戰鬥用 int8。
- ngrok 免費方案每月 1 GB、2 萬次請求：截圖盡量小（max_size 960）。
- 密鑰、ngrok token 都不寫進任何檔案或訊息。

## 主人的規則（重點；完整版在手機筆記）

- 不花真錢、不抽卡、不碰付費通行證、不用「×2 理智」、不接受任何條款。遇到就停下來問。
- 不轉述通知、剪貼簿內容和遊戲 UID（截圖上會看到，不要寫出來）。
- 不要求、不保存、不輸入手機 PIN 或解鎖手勢（主人主動給也不收）。
- 刪東西、解除安裝、改系統設定、virtual_display restart:true，先問主人。
- 凌晨約 1 點（MaaEnd 30 分鐘）、5 點與 6:15 前後（MAA）不開終末地。
- 活動只做要進關卡的挑戰類，不做開圖探索；日常交給主人的 MAA。
- 主人碰到螢幕一律當不小心，除非他說要用手機。遊戲在獨立螢幕上就是 AI 的。
- 等待時每 10 秒看一次；畫面在動、截圖抓不到時改用 record_frames 錄影。
- 手機筆記要短，只記之後有用的。
- 不要一直建議把工作搬去 Claude Code。要給主人複製的文字放在程式碼框裡。

## 怎麼打一場殘酷（實際做法）

1. `virtual_display create`，再 `launch package:com.gryphline.endfield.gp`。
2. 標題畫面：點 (1600,700)，等幾秒再點 (1500,750)（duration 200），載入約 45 秒進大世界。
3. `war_echo action:start stage:斬首蓄勢 difficulty:殘酷 fight_args:{preset:"42羊狼安", model:"int8", charge_break:"combo_ult", health_switch:false, max_s:420}`，每 10 秒看 `war_echo status`。約 80 秒會到「find the start point」。
4. 找光點：6.15 的光點偵測認不出來（6.16 已修，還沒測）。卡住超過 30 秒就 `war_echo stop`，自己截圖找白色光球（在出生點附近、腰的高度，常跟隊友重疊），推搖桿走過去，出現「触碰」就點它，再手動 `auto_fight action:start`（同樣參數）。
5. 要錄影就 `record_frames action:start count:1000 interval_ms:150 max_size:720 name:xxx`（實際約 0.17 秒一張）。
6. 結束：失敗畫面點「离开」(1588,968)；中途撤離 (228,52) 再確認 (1415,736)。打完 `virtual_display close`。

## 終末地按鈕位置（2392x1080 螢幕座標）

- 活動中心 (1740,56)，按 120 ms（60 ms 有時沒反應）→ 左邊「战争回响」(250,554) → 前往 (2040,970)
- 關卡卡片：斬首蓄勢約 (560,600)、裂地舊創 (1795,600)；再選難度
- 開始挑戰 (2038,972) → 開始 (2036,974)；關掉關卡說明 (2061,270)
- 搖桿中心 (395,830)，半徑約 130；鏡頭往右轉：在畫面右半往右拖 600 px 約 90°
- 「触碰」約 (1551,635)；撤離 (228,52) → 確認 (1415,736)；失敗畫面「离开」(1588,968)
- 自動戰鬥隊伍：preset「42羊狼安」（隊伍 02 對群）：1 萊萬汀、2 艾爾黛拉（治療）、3 狼衛、4 安塔爾

## 速度

- int8 模型：閒置每張約 0.2 秒，戰鬥中約 0.3 秒（原版 fp32 約 0.9 秒）。int8 + xnnpack 載入會失敗，用 cpu。
- 同時錄影（0.15 秒一張）時戰鬥模型會慢到每張約 0.33 秒。
- logd 約吃 37% CPU，但我們的 App 沒寫 log，不是我們造成的。

## 看錄影的方法

- `record_frames` 的 preview 要用 `call_tool`（直接呼叫時參數表沒列新參數）：
  `call_tool name:record_frames args:{action:"preview", name:"cruel_fast", from:476, count:16, step:3, cols:4, tile:2400}`
- 回傳的 2400 px 圖會存在本機 /tmp/claude-tool-results/…，可以用 PIL 裁切放大再看（6.15 的 crop 參數沒作用，6.16 改成也收文字 "0.2,0.1,0.5,0.6"）。
- 先用 step 40 看全場，找到出事的段落再用 step 1~3 細看。看隊員頭像打叉判斷誰什麼時候倒。
- 錄影只有 App 自己讀得到（/data/data/com.phonemcp/files/frames/），Shizuku 讀不到。手機上現有：cruel_decap_1216（400 ms 一張）、cruel_fast（1000 張）、cruel_fast2（429 張）。

## 殘酷關學到的事（2026-12-16）

- 斬首蓄勢·殘酷兩隻 Boss 都只放蓄力技，蓄力時免疫戰技，攻略說用連攜技 + 終結技打斷。
- **紅圈（Boss 身上的橘色環）出現後約 1 秒才砸下來**（cruel_fast 第 482 張出現、487~488 張砸下，狼衛在 494 張倒下）。
- **炸藥 Boss 的跳砸**：先往上飛出畫面，約 0.9 秒後落在角色身上，接著地面裂岩漿、閃電柱、紅色錐形標記（cruel_fast2 第 40~52 張）。
- 模型的閃避警告（EnemyDodge / EnemyAttackGroundDodge）整場都是 0 張，所以閃避只能靠紅圈的時間點自己判斷。
- auto_fight 判斷「蓄力」要最近 3 張裡有 2 張看到紅圈，戰鬥中模型每張約 0.3 秒，所以會晚 0.3~0.6 秒才知道。
- 隊員血量一路偏低：艾爾黛拉的治療技能整場一直被「danger→skill 2」叫出來，還是撐不住；通常狼衛先倒、萊萬汀第二、最後剩安塔爾。
- 遊戲畫面右上曾出現「閃斷更新會強制掉線」的公告（10:40）。

## 版本紀錄（新到舊）

- **6.16 / 42**（2026-12-16 10:35 打包，sha256 0da00527…，更新包 releases/phone-mcp-6.15-to-6.16.patch，還沒確認安裝）
  - auto_fight 新參數 `charge_dodge`（預設開）：一看到新的紅圈（1 張就算，距離上次看到超過 1.5 秒才算新的），如果沒有可用的大招能打斷，就馬上往後閃，0.55 秒後再閃一次。狀態和報告多「dodged N」。
  - war_echo 光點偵測：亮度門檻 235 → 222，另外要求中心 3x3 平均 ≥ 205（光點實際亮度只有約 230）。
  - record_frames preview 的 crop 也收文字。
- **6.15 / 41**（2026-12-16 10:16 主人裝好）：war_echo 一進關任務就是「击败」時跳過找光點；preview 加 from / count / cols / tile / step / crop；新 action `red_scan`（找畫面中間突然變多的強紅色，實測被萊萬汀自己的火焰干擾，用處不大）。
- **6.14 / 40**：war_echo 先點左邊「战争回响」再點「前往」（活動中心預設開在「推荐活动」）、點擊改 120 ms、區域文字辨識、找光點（白點偵測 + 看「触碰」字）；auto_fight 截圖卡頓不中斷（累積 90 秒才停）、`team_size`、隊員倒下偵測（6 秒沒血條就當倒下，輪轉時跳過）。
- **6.13 / 39**：`charge_break skill|combo_ult`、`async_capture`（背景截圖）、新工具 `war_echo`。
- **6.12**：int8 模型、閃避與反應時間紀錄。**6.11**：獨立螢幕不搶主畫面焦點（STEAL_TOP_FOCUS_DISABLED）、敵人搜尋。**6.10**：主人關螢幕遊戲照跑。

## 戰績

- 戰爭迴響：三關的普通、困難都過了；殘酷都還沒過。
- 斬首蓄勢·殘酷：每次都是打倒 1/2 後全滅或撤退（12-15、12-16 共 4 次）。12-16 10:25 那場（6.15）：殺 1 隻、蓄力 10 次、大招打斷 5 次、閃避 0 次，最後全滅。

## 下一步（照順序）

0. 6.18 裝好後確認 Shizuku「已連上」。終末地「方兴！竞技大會」活動：普通 1–8 關已過（01/02 號位機制的關用 rotation [skill 2, combo, skill 1, ult 1] + on_charge 1 + int8 + health_switch false + 虛擬螢幕 fps 15），第 9 關未打。

1. 確認 6.16 有沒有裝（查 sha256）。沒裝就問主人要不要裝。
2. 裝了就照「怎麼打一場殘酷」再打一場並錄影，看 `auto_fight status` 的「dodged N」有沒有在紅圈時閃，錄影對一下閃的時間點對不對（閃太早或太晚就調 chargeDodge 裡的 0.55 秒和「立刻閃」）。
3. 跳砸閃避：先用 `auto_fight action:detect` 或錄影看 Boss 飛起來時模型認出什麼（敵人框跑到畫面頂端？消失？），再決定用「Boss 飛出上方 → 0.5 秒後往旁邊閃」之類的規則。
4. 光點：看 6.16 的 war_echo 能不能自己找到；不行就考慮「出生點附近繞小圈，一路看『触碰』字」。
5. 血量：health_switch 太愛換人（一場約 40 次）所以關了；可以考慮只在當前隊員血很低且有紅圈時換人。
6. 較遠的：NPU 加速（onnxruntime-android-qnn，要換掉 dx 改 d8 才能用新版 ORT）、學 OpenAI Skydive 讓截圖和動作同時進行、尋路點 1 蘑菇島回程、萊萬汀「熔火」層數。

## 其他記錄在哪

- 專案記憶：channel 記憶的 MEMORY.md（每次更新都有日期）。
- 手機筆記：手機上的 phone_notes（目前狀態 + 規則 + 操作位置）。
- 任務卡：「接手手機 MCP：測試 6.13 並打殘酷關」。

## 12/19 進度（6.20）
- 手機上裝著 6.19（sha256 與 releases/phone-mcp-6.19.apk 相符，已驗證）；6.20（versionCode 46）已打包，補丁 releases/phone-mcp-6.19-to-6.20.patch，等主人安裝。
- 6.20：follow_marker 新增參數 `auto_interact`（到達且出現互動泡泡時自動點一次）。
- 實測：follow_marker 在室內會繞圈；做法＝傳送後跑到「arrived (5 m)」再點互動泡泡（見手機上 endfield-ops.md「幸運蘿蔔」段）。
- 方興 全功率模式失敗原因＝「干员等级培养不足」，等主人隊伍變強再試。
- 幸運蘿蔔「妙趣遊樂」教學局已完成（領 300 蘿蔔大鈔）；主人 12/19 說真人對局、改程式都可以，不用再問。

## 12/19 中午收尾（換手用）
- 主人 12/19 11:41 說可以改用 handoff.md 接手；下一個 AI 請先讀本檔 + phone_notes + 手機上的 `/sdcard/Documents/phone-mcp/endfield-ops.md`、`endfield-walking.md`。
- 6.20 還沒裝：先查手機 sha256（對 releases/phone-mcp-6.19.apk），主人自己從系統安裝畫面裝；裝完用 get_screen_info 確認版本與 Shizuku「已連上」。
- 蘑菇！蕈類！真菌！（旧水坝，剩約 4 天）：開 3 個協議儲藏箱、放 3 個息壤中繼器、回收第 2 個裝備模板箱（1/2）。活動頁「前往」只會開地圖、不標目標；未探索區有霧，地圖看不到箱子。12:10 傳到大壩頂層，小地圖沒見箱子，尚未完成任何一項。
- 建議做法：做「小地圖／畫面辨識箱子圖示」（template_save + recognize）或沿路探索；室內 follow_marker 會繞圈，用 map_locate/map_goto。
- 其他待辦：陣列建設：旧伤弥合、幸運蘿蔔其餘游樂挑戰（要真人對局，主人已允許）、驗證 6.19 的「戰鬥結束」誤判修正、驗證 6.20 auto_interact。
- 主人授權：真人對局、改程式都可以，不用再問；仍守遊戲規則（不花錢、不抽卡、不碰付費通行證、不用 ×2 理智、不接受條款）與 MaaEnd/MAA 時段。
- 遊戲目前停在旧水坝大壩頂層（主畫面或獨立螢幕，先 get_screen_info / virtual_display 確認）。

## 12/19 下午：6.21（color_dodge，給聂菲斯這類模型看不到的招式）
- 起因：auto_fight 打聂菲斯 I 兩次都輸（0 次閃避）。Boss 大多在空中遠處，招式是粉紅地面線／光束、整面粉紅牆、扇形斬波，YOLO 模型沒有這些標籤。
- 攻略重點：「躲三跳四，空中必斷，失衡開大」。三連斬前兩道可側閃，第三道高牆要跳；空中蓄力要用戰技或下落攻擊打斷；龍階段看地面紅圈要高跳。
- 6.21 改動（AutoFight.java）：新增 `pinkShare()`，每幀取畫面中央帶的粉紅／紅色像素比例與橫向覆蓋率；比例比上一幀突增（`pink_rise` 預設 0.010，且 `pink_min` 預設 0.018），寬度覆蓋 ≥55% 判定為牆 → 新動作 JUMP（點跳躍鈕，版面座標 1165,475 'R'），否則 DODGE。冷卻 700 ms。參數 `color_dodge`（預設 true）、`pink_rise`、`pink_min`；status 多一段 `colour: N jumps M dodges`。
- 尚未實測：閾值是依 red_scan 的閃光幀估的，要在聂菲斯 I 用 record_frames 對照，必要時調 pink_rise / pink_min。還沒做追 Boss 與空中用打斷角戰技。
- 打包流程提醒：release-key/ 是由 repo 根目錄 key.pem 轉 pk8 + cert.pem + release-key-public/lineage 臨時生成（已被 .gitignore 排除，別提交）。需先 `apt-get update && apt-get install aapt zipalign apksigner dalvik-exchange`。
- 發行：releases/phone-mcp-6.21.apk 與 phone-mcp-6.20-to-6.21.patch（約 310 KB，直接傳給主人）。主人自己按「更新」安裝；AI 不要 pm install。

## 12/19 下午：6.22（chase）與 6.21 實測
- 6.21 color_dodge 實測（聂菲斯 I，兩次，錄影 nephis_cd1／cd2）：會觸發（約 100 秒 15 閃 1 跳），pink_min 降到 0.008 也只多閃不多跳；但 Boss 血量沒掉、約 70 秒倒人。瓶頸是 Boss 飛遠鎖不到（"search: none"），不是閃避。
- 6.22（versionCode 48）：新增 `chase`（預設開）：Boss 血條在畫面上但 2.5 秒鎖不到時，每 1.5 秒往前跑 1.1 秒再試鎖定；status 多 `chase N`。尚未實測。補丁 releases/phone-mcp-6.21-to-6.22.patch（309 KB，已驗證手機 APK sha 相符）。
- 下一步：裝 6.22 後在聂菲斯 I 測 chase（auto_fight 參數同前，必要時 chase:false 對照）；若還是打不到，考慮 Boss 在空中時用跳躍／下落攻擊或打斷角戰技。

## 12/19 下午：6.22 實測與 6.23（息壤高跳＋下落攻擊）
- 6.22 chase 實測（聂菲斯 I，錄影 nephis_chase1）：chase 約 30 次，會跑近 Boss，但 Boss 血條沒動、約 2 分半全滅。chase 只會往鏡頭前方跑，Boss 在側面或背後時越跑越遠。
- 遊戲內「敵方情報」寫明聂菲斯兩招：(1) 無法閃避的超域能量波 → 要用「息壤支援」躍到空中躲；(2) 飛到高空蓄力 → 息壤跳起後用「下落攻擊」召喚閃電打斷。失敗畫面提示：「用便攜工具鍵的躍起能力，進行下落攻擊可以打斷蓄力」。
- 息壤高跳鍵＝右側技能上方的黃圈圓鈕（螢幕 2130,415；版面座標 1175,277 'R'）。冷卻約 3 秒（灰底倒數），好了變黃色並閃一圈大黃圈（只是「冷卻好了」的動畫，不是提示）。6.21 的 JUMP 點的是普通跳躍鍵 (2114,712)，按錯鍵了。
- 手動測（nephis_hj2）：auto_fight 跑著、另用 shell 每 3.6 秒點高跳鍵，會看到落雷打在 Boss 身上，但這場仍全滅、Boss 血條看不出掉。
- 6.23（versionCode 49）：JUMP 改點息壤高跳鍵，並在 0.45 秒後補一次攻擊（PLUNGE＝下落攻擊）；新參數 `plunge_every_s`（預設 0 關；聂菲斯建議 4）：Boss 血條在畫面上時每 N 秒高跳＋下落；chase 會照畫面邊緣箭頭（左／右／後）跑向 Boss；status 與報告多 `plunges N`。尚未實測。
- 打包注意：這個容器的 zlib 壓縮結果和上一版不同，tools/release.sh 做出 40 MB 的補丁。解法：build.sh 後跑 `bash tools/repack-sign.sh 6.22`（拿舊 APK 只換掉內容有變的檔案，再對齊、用 release-key 簽），再跑 `bash tools/release.sh 6.22`，補丁就回到約 309 KB。release-key/ 從專案資料夾 /mnt/project-files/phone-mcp/release-key/ 複製過來即可（和 repo 的 cert.pem 相同）。
- 補丁：releases/phone-mcp-6.22-to-6.23.patch（309 KB），6.23 APK sha256 597771a4…。
- 隊伍可能本身輸出不夠：活動「累計對聂菲斯造成 100 萬傷害」目前只有約 5 萬，畫面上單次傷害多半幾十到幾百。攻略說要先打斷紅圈再疊失衡，失衡滿時全員開大。

## 12/19 14:00：主人親手打聂菲斯 III 通關 → 6.24（主人軸）
- 主人在主螢幕自己打聂菲斯 III 一次就過。錄影 nephis_owner1（924 張）；觸控紀錄用 `getevent -lt /dev/input/event5`（Shizuku，只讀）存在 /storage/emulated/0/Documents/phone-mcp/touch_owner1.txt，termux 的 ~/touch.awk 可整理成「開始秒 按住秒 x0 y0 x1 y1」（原始座標 X 0..10799、Y 0..23999；螢幕 = (ry*2392/24000, 1079 - rx/10)）。
- 主人以後要我在他看得到的主螢幕上打，不用獨立螢幕（12/19 13:41）。
- 傷害低的主因：內建 42羊狼安 軸卡在「連攜」步驟空等（每步最多等 6 秒，打不到 Boss 連攜不亮），149 秒一輪都沒跑完。主人說「隨便一刮都不止 5 萬」。
- 主人的打法（原話整理）：開場先放安塔爾、狼衛技能；有連攜就按，不要因為沒連攜卡住；小羊的連攜出來後再按小羊技能（buff 更久）；中間一直用狼衛技能掛火，但不能狂按（狼衛連攜也掛火、有冷卻）；掛到 4 層龍火再放萊萬汀技能；小羊、狼衛大招隨意開，安塔爾大招在萊萬汀輸出前開。Boss 飛起來出紅色圈圈時才高跳；不確定哪招會打到就一直閃；連點攻擊只是手感。小羊落地的羊踩到回約 900 血（還沒做辨識）。
- 6.24（versionCode 50）：auto_fight 新預設 `preset:"主人軸"`：開場 4→3；連攜照舊自動按、不等；看到連攜後 1.5 秒內有技能點就放 2（8 秒一次）；每 4 秒放 3 掛火；放了 3 次 3 之後放 1；危險時放 2；大招 2、3 滿就放，4 再 1。紅圈偵測還沒做（Boss 身上細的橘紅環，顏色比例在縮圖上分不出來），目前靠 plunge_every_s。補丁 releases/phone-mcp-6.23-to-6.24.patch（310 KB），APK sha256 72693006…。

## 12/19 14:20：6.25（主人軸修正、龍火辨識、戰鬥日誌、走光點交給手機）
- 主人改口：要打的是「戰爭回響·警覺賽季」（典籍記錄：法度、描摹記錄：狩獵、造物記錄：傀），只打沒打過的；聂菲斯 IV/V 不打（主人自己都打不過）。12/19 14:16 用 6.24 打過「法度·普通」（4分58秒，剩 2 秒，中途我手動補按萊萬汀技能和小羊連攜）。
- 主人指出的問題：主人軸要萊萬汀站場；龍火滿了不放萊萬汀技能；小羊連攜亮著沒按；低血放小羊技能沒用（小羊會把羊丟在地上，要走過去踩才回血，約 900）；走光點來回超過頭（要交給手機上的腳本、邊看邊走）；要多寫日誌，之後才查得出是沒看到還是看到沒按。
- 6.25（versionCode 51）：
  - 主人軸：start_operator 1，非萊萬汀站場就每 3 秒切回 1；龍火層數用血條左邊四瓣圖示判斷（版面座標 480,647 'M'，四瓣偏移 ±8，亮＝粉紅 R>170、R-G>70、B>75；暗＝灰），滿 4 層優先放 1；圖示看不到才用「狼衛 3 次」猜；沒看到連攜也每 1.5 秒點一次連攜鍵（沒連攜時點了沒作用）。
  - 戰鬥日誌：每場一個檔，/data/data/com.phonemcp/files/fight-logs/，每張畫面一行 SEE（站場、技能點、龍火、連攜、大招、鎖定、Boss、低血），每個決定 WHY，每個點擊 DO。讀法：`auto_fight action:log`（lines、grep、from_s、name）。
  - 沒有息壤高跳鈕的關卡（法度）那個位置是拍照鈕：粉紅牆只有 plunge_every_s>0 時才高跳，其他都改閃避。
  - `war_echo action:touch_start`：在手機上自己找光點、走過去、看到「觸碰」就按；離光點近（光點在畫面下方）時每步只推 0.22–0.3 秒。
- 還沒做：走去踩小羊的羊補血；紅圈偵測（聂菲斯用）；主螢幕截圖每張約 0.5 秒（無障礙截圖），比獨立螢幕慢，主人開「即時畫面」可能會快。
- 補丁 releases/phone-mcp-6.24-to-6.25.patch（313 KB），APK sha256 7b022379…。打包流程見 6.23 段（repack-sign.sh）。

## 6.26 (versionCode 52, 2026-12-19)
- war_echo touch_start：走路時每張畫面用像素檢查「触碰」提示條（深灰橫條，x 0.675–0.725、y 0.59），看到就立刻放開搖桿再按；OCR 沒讀到但提示條在就直接點提示條；走過頭（走時看到、停下後不見）就往回小步退。原因：OCR 一次約 1 秒、走過光點時提示只出現約 1 秒，舊版每步走完才讀一次，會一直走過頭。
- 6.27（versionCode 53）：主人 12-19 說法：靠近光點時身體會擋住白色光圈、光圈越近越小。所以光點原本在畫面中間偏下、下一張不見了＝被身體擋住＝已經到了：不再轉身找，改成往前小步 3 次、往後小步 5 次，每步檢查提示。orb() 也記錄光圈大小（size，log 裡看得到），之後可用來判斷距離。
- 6.28（versionCode 54）：實測 6.27 有看到提示條也按到了「触碰」，但按完 1.5 秒左上目標還顯示「触摸光点」（關卡開場 ENDFIELD 橫幅期間），被判成沒按到，又去追假光點。改成按完最多等約 6 秒看目標是否變化。war_echo status 跑的時候會即時顯示 log，每行前面有 [秒數]。
- 6.29（versionCode 55）：狩獵·困難實測，光點在遠處 (0.30,0.45)，程式轉鏡頭把它對到畫面中間，剛好被角色身體擋住（身體區域本來就不看），於是又以為不見了、重找，原地繞了 60 秒。改成：轉過去後看不到＝在身體正後方，直直往前走（最多 8 步，每步看提示條），光點從旁邊或下面再出現就繼續追。
- 6.30（versionCode 56）：auto_fight：主人說閃避會讓萊萬汀技能的熔火放不出去、大招時也只要打就好；狩獵那場 28 次閃避全是顏色閃避（紫色特效誤判）。改成 color_dodge 預設只在 plunge_every_s>0（聂菲斯）時開；萊萬汀技能後 2.5 秒、任何大招後 4 秒不閃避（log 有 WHY skip dodge）。走光點：狩獵實測 6.29 其實已經開打了（走進光點就直接觸發，沒有按觸碰），程式沒發現，因為走路途中不看左上任務字。現在每 4 次檢查讀一次任務字，「触摸光点」不見就算開始。另外：6.29 實測，遠處被擋住→直走成功，光點又出現在腳邊右下 (0.68,0.80)；但近距離還是「轉一點鏡頭再往前」，會擦過去，接著「被身體擋住就前 3 後 5 小步」一輪要 26 秒也沒踩到。改成：光點在畫面下半（y>0.62）時不轉鏡頭，直接把搖桿推向它在畫面上的方向（腳約在 0.5,0.86）；被擋住時往光點那一側、正前、正後、另一側各推一小步。tryTouch 只有提示條像素檢查有看到才做 OCR（每 4 次保底讀一次），不再每步花 1 秒。
- 待做（主人 12-19）：怪跑走、熔火會打空時，可以故意閃避取消萊萬汀的熔火（反向用法）。
- 6.31（versionCode 57）：找光點大改簡化（主人：光點幾乎都在出生點正前方，往前走就到）。先直直往前走（每次 0.7 秒、最多 10 次），每張畫面看提示條；看不到才去找光點。提示條判斷用主人自己走的錄影（owner_walk 第 48–50 張）校正：深色條＋左端白色圓形圖示，連續兩張才算，點的位置改成圖示/文字 (0.64,0.59)。新增 war_echo action:test_frames name:錄影名 → 每張畫面輸出 BAR / glow，用來在真實畫面上驗證辨識。
- 6.32（versionCode 58）：傀·殘酷實測，出生時鏡頭面向傳送門、光點在背後 (0.68,0.39)，「直接往前走」撞牆。改成：先看前方，沒有就轉 180、再左右各看，找到光點後：在遠處（y<0.62）轉一次鏡頭對準再直走；在腳邊（y≥0.62）就直接把搖桿推向它（每次 0.2 秒）。直走每次 0.35 秒（主人：0.7 秒太久會走過頭），最多 24 次，每次先看光點再推；提示條一張就算（有圖示檢查，錄影上零誤判）。主人錄影 owner_walk2（傀）：光點就在出生點右前方腳邊 (0.60–0.69,0.57–0.80)，主人只推 0.54 秒就出提示；6.31 因為要連續兩張而主畫面截圖約 0.5 秒一張，0.7 秒的一推只看得到一張，所以直接走過頭。test_frames 驗證：owner_walk 提示條只在 49–50（加主人重來的 87–89、119）；touch_dbg 只在 20。開打後技能鍵會被當成光點 (0.73,0.75)，只影響開打後。
