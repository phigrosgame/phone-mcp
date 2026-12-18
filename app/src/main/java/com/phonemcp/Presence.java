package com.phonemcp;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What the AI is doing right now, shown to the person on the phone, and the person's two ways to
 * talk back: pause (every tool that touches the phone is refused until they resume) and short
 * notes that ride along with the AI's next tool result.
 */
final class Presence {
    private Presence() {
    }

    /** Tools that only look at the phone; they still work while paused. */
    private static final Set<String> LOOK_ONLY = new HashSet<String>(Arrays.asList(
            "get_screen_info", "screenshot", "get_ui_tree", "ocr", "recognize", "list_apps", "wait",
            "script_list", "script_get", "script_status", "template_list", "ai_status", "guard_status", "look", "notifications", "script_vars"));

    static volatile boolean paused;
    static volatile String current;
    static volatile long currentSince;
    static volatile String last;
    static volatile long lastAt;
    static volatile boolean lastOk = true;
    /** From the ai_status tool: done / working / thinking / waiting / stuck. */
    static volatile String aiState;
    static volatile String aiMessage;
    static volatile long aiAt;
    private static final List<String> NOTES = new ArrayList<String>();
    static volatile Runnable onChange;

    private static void changed() {
        Runnable r = onChange;
        if (r != null) r.run();
    }

    static boolean blocked(String tool) {
        return paused && !LOOK_ONLY.contains(tool);
    }

    static String pausedMessage() {
        return "The person on the phone pressed 暫停 AI (pause). Touch and app tools are refused until they press 繼續 (resume); "
                + "screenshot, get_ui_tree and other look-only tools still work. Stop acting and ask them in the chat what they want."
                + notesSuffix();
    }

    static void begin(String tool, JSONObject args) {
        if ("ai_status".equals(tool)) return;
        current = describe(tool, args);
        currentSince = System.currentTimeMillis();
        changed();
    }

    static void end(String tool, JSONObject args, boolean ok) {
        if ("ai_status".equals(tool)) return;
        last = describe(tool, args);
        lastAt = System.currentTimeMillis();
        lastOk = ok;
        current = null;
        changed();
    }

    static void setAiStatus(String state, String message) {
        aiState = state;
        aiMessage = message == null ? "" : message;
        aiAt = System.currentTimeMillis();
        changed();
    }

    static void setPaused(boolean p) {
        if (paused == p) return;
        paused = p;
        PhoneService.log(p ? "你按了「暫停 AI」" : "你按了「繼續」");
        if (p) {
            PhoneService s = PhoneService.instance;
            if (s != null) s.stopForPause();
        }
        changed();
    }

    static void addNote(String note) {
        if (note == null || note.trim().isEmpty()) return;
        synchronized (NOTES) {
            NOTES.add(note.trim());
            while (NOTES.size() > 20) NOTES.remove(0);
        }
        PhoneService.log("留言給 AI：" + note.trim());
        changed();
    }

    static int pendingNotes() {
        synchronized (NOTES) {
            return NOTES.size();
        }
    }

    /** Takes the waiting notes (they are delivered once). */
    static String drainNotes() {
        synchronized (NOTES) {
            if (NOTES.isEmpty()) return null;
            StringBuilder sb = new StringBuilder();
            for (String n : NOTES) sb.append("- ").append(n).append('\n');
            NOTES.clear();
            changed();
            return sb.toString().trim();
        }
    }

    private static String notesSuffix() {
        String n = drainNotes();
        return n == null ? "" : "\n\nMESSAGE FROM THE PERSON ON THE PHONE (typed on the phone just now):\n" + n;
    }

    /** Adds any waiting notes and the pause state to a tool result, so the AI sees them on its next step. */
    static void decorate(JSONObject result) {
        try {
            String n = drainNotes();
            if (n == null && !paused) return;
            JSONArray c = result.optJSONArray("content");
            if (c == null) {
                c = new JSONArray();
                result.put("content", c);
            }
            StringBuilder sb = new StringBuilder();
            if (n != null) sb.append("MESSAGE FROM THE PERSON ON THE PHONE (typed on the phone just now):\n").append(n);
            if (paused) sb.append(sb.length() > 0 ? "\n" : "").append("(The person has paused you: only look-only tools work until they resume.)");
            c.put(new JSONObject().put("type", "text").put("text", sb.toString()));
        } catch (Exception ignored) {
        }
    }

    /**
     * Whether the bubble should stay out of the way because no AI is using the phone:
     * ai_status off, a finished job (done / idle) 20 s ago, or 2 minutes with no tool call.
     * It comes back by itself on the next tool call. Never hidden while paused, while a tool runs,
     * while notes wait, or while an AI says it is working / waiting / stuck.
     */
    static boolean idleHidden() {
        if (paused || current != null || pendingNotes() > 0) return false;
        long now = System.currentTimeMillis();
        long lastUse = Math.max(lastAt, aiAt);
        if (lastUse == 0) return true;   // nobody has used it since the app started
        String st = aiState;
        boolean statusIsNewest = st != null && aiAt >= lastAt;
        if (statusIsNewest) {
            if ("off".equals(st)) return true;
            if ("done".equals(st) || "idle".equals(st)) return now - aiAt > 20000;
            // working / thinking / waiting / stuck: keep it up, unless the AI went silent for 30 min
            return now - aiAt > 30 * 60000L;
        }
        return now - lastUse > 120000;
    }

    /** One short line for the bubble, in the person's language. */
    static String line() {
        long now = System.currentTimeMillis();
        if (paused) return "⏸ AI 已暫停｜點這裡繼續";
        String cur = current;
        if (cur != null) return "🤖 " + cur + secs(now - currentSince, " · ", "");
        String st = aiState;
        if (st != null && aiAt >= lastAt) {
            String m = aiMessage == null || aiMessage.isEmpty() ? "" : "：" + aiMessage;
            if ("done".equals(st)) return "✅ AI 完成了" + m;
            if ("waiting".equals(st)) return "🙋 AI 在等你" + m;
            if ("stuck".equals(st)) return "⚠️ AI 卡住了" + m;
            if ("thinking".equals(st)) return "💭 AI 在想下一步" + m + secs(now - aiAt, " · ", "");
            return "🤖 AI 工作中" + m + secs(now - aiAt, " · ", "");
        }
        if (last == null) return "🤖 AI 還沒開始操作";
        long idle = now - lastAt;
        if (idle > 60000) return "💤 AI " + (idle / 60000) + " 分鐘沒動作（可能停了）";
        return (lastOk ? "🤖 剛剛：" : "❗ 剛剛失敗：") + last + secs(idle, " · ", "前");
    }

    private static String secs(long ms, String pre, String post) {
        return pre + (ms / 1000) + " 秒" + post;
    }

    static String describe(String tool, JSONObject a) {
        if (a == null) a = new JSONObject();
        if ("tap".equals(tool)) return "點擊 (" + a.optInt("x") + "," + a.optInt("y") + ")";
        if ("long_press".equals(tool)) return "長按 (" + a.optInt("x") + "," + a.optInt("y") + ")";
        if ("swipe".equals(tool)) return "滑動";
        if ("gesture".equals(tool)) return "多指手勢";
        if ("touch_down".equals(tool)) return "按住手指 " + a.optString("finger", "1");
        if ("touch_move".equals(tool)) return "移動手指 " + a.optString("finger", "1");
        if ("touch_up".equals(tool)) return "放開手指";
        if ("tap_element".equals(tool)) return "點「" + cut(a.optString("text", a.has("index") ? "#" + a.optInt("index") : "元素")) + "」";
        if ("type_text".equals(tool)) return "輸入文字";
        if ("press_key".equals(tool)) return "按鍵 " + a.optString("key");
        if ("open_app".equals(tool)) return "開啟 " + cut(a.optString("name", a.optString("package", "App")));
        if ("wake_screen".equals(tool)) return "點亮螢幕";
        if ("screenshot".equals(tool)) return "看螢幕";
        if ("get_ui_tree".equals(tool)) return "讀畫面元素";
        if ("ocr".equals(tool)) return "讀畫面文字";
        if ("recognize".equals(tool)) return "辨識畫面";
        if ("get_screen_info".equals(tool)) return "查手機狀態";
        if ("list_apps".equals(tool)) return "查 App 清單";
        if ("wait".equals(tool)) return "等待";
        if ("script_start".equals(tool)) return "啟動腳本 " + cut(a.optString("name"));
        if ("script_stop".equals(tool)) return "停止腳本";
        if ("script_save".equals(tool)) return "存腳本 " + cut(a.optString("name"));
        if ("look".equals(tool)) return "看畫面";
        if ("speed_test".equals(tool)) return "測模型速度";
        if ("record_frames".equals(tool)) return "錄畫面（" + a.optString("action", "status") + "）";
        if ("notifications".equals(tool)) return "看通知";
        if ("clipboard".equals(tool)) return a.has("set") ? "設定剪貼簿" : "讀剪貼簿";
        if ("script_vars".equals(tool)) return "腳本共用數字";
        if ("live_capture".equals(tool)) return a.optBoolean("on", true) ? "開即時畫面" : "關即時畫面";
        if ("run_command".equals(tool)) return "執行指令：" + cut(a.optString("command"));
        if ("self_test".equals(tool)) return "自我測試";
        if ("update_self".equals(tool)) return "更新 App";
        if ("ai_status".equals(tool)) return "回報狀態";
        return tool;
    }

    private static String cut(String s) {
        return s == null ? "" : s.length() > 14 ? s.substring(0, 14) + "…" : s;
    }
}
