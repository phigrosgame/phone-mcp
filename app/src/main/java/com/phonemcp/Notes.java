package com.phonemcp;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 5.3: the phone's own notebook for AIs. Any AI that connects reads it first and knows at once:
 * the phone's live state, its owner's rules, what has been done so far, and how to use the tools.
 * - handbook.md ships inside the APK (how to use this app; replaced by each new version)
 * - notes.md lives on the phone (rules, current state, progress log); AIs update it, updates keep it
 */
final class Notes {
    private Notes() {
    }

    static boolean handles(String n) {
        return "phone_notes".equals(n);
    }

    private static JSONObject prop(String type, String desc) throws JSONException {
        return new JSONObject().put("type", type).put("description", desc);
    }

    static void addTools(JSONArray t) throws JSONException {
        t.put(new JSONObject().put("name", "phone_notes").put("description",
                "READ THIS FIRST. This phone's notebook for AIs: live state (app version, Shizuku, screen capture, Gemini, running scripts, app in front), "
                        + "the owner's rules, where the work stands, a progress log, and the handbook for these tools. "
                        + "action read (default; part: all | notes | handbook | state), "
                        + "append (text: one line for the progress log, e.g. what you finished or where you stopped — it is dated for you), "
                        + "write (content: the whole notes.md, for rewriting rules or the 'current state' section; read it first and keep what others wrote). "
                        + "Never put passwords, keys, tokens, codes or account numbers in the notes.")
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", new JSONObject()
                        .put("action", new JSONObject().put("type", "string").put("enum", new JSONArray().put("read").put("append").put("write")))
                        .put("part", new JSONObject().put("type", "string").put("enum", new JSONArray().put("all").put("notes").put("handbook").put("state")))
                        .put("text", prop("string", "append: one line"))
                        .put("content", prop("string", "write: the whole notes.md")))));
    }

    // ------------------------------------------------------------------ files

    static File file(Context c) {
        return new File(c.getFilesDir(), "notes.md");
    }

    static String asset(Context c, String name) {
        try {
            InputStream in = c.getAssets().open(name);
            return Gemini.readAll(in);
        } catch (Exception e) {
            return "";
        }
    }

    static synchronized String notes(Context c) {
        File f = file(c);
        if (!f.exists()) {
            String d = asset(c, "notes_default.md");
            save(c, d);
            return d;
        }
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            in.close();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    static synchronized void save(Context c, String s) {
        try {
            File tmp = new File(c.getFilesDir(), "notes.md.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(s.getBytes(StandardCharsets.UTF_8));
            out.close();
            if (!tmp.renameTo(file(c))) {
                FileOutputStream o2 = new FileOutputStream(file(c));
                o2.write(s.getBytes(StandardCharsets.UTF_8));
                o2.close();
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    static final String LOG_HEAD = "## 進度紀錄";

    static synchronized String append(Context c, String line) {
        line = line.replace('\n', ' ').trim();
        if (line.length() > 500) line = line.substring(0, 500) + "…";
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
        String s = notes(c);
        String entry = "- " + stamp + " " + line;
        if (!s.contains(LOG_HEAD)) s = s.trim() + "\n\n" + LOG_HEAD + "\n";
        if (!s.endsWith("\n")) s += "\n";
        s += entry + "\n";
        // keep the log from growing forever: at most 80 lines, oldest dropped first
        int at = s.indexOf(LOG_HEAD);
        String head = s.substring(0, at + LOG_HEAD.length());
        String[] lines = s.substring(at + LOG_HEAD.length()).split("\n");
        StringBuilder kept = new StringBuilder();
        int count = 0;
        for (String l : lines) if (l.startsWith("- ")) count++;
        int skip = Math.max(0, count - 80);
        for (String l : lines) {
            if (l.trim().isEmpty()) continue;
            if (l.startsWith("- ") && skip > 0) {
                skip--;
                continue;
            }
            kept.append('\n').append(l);
        }
        save(c, head + kept + "\n");
        return entry;
    }

    // ------------------------------------------------------------------ live state

    static String state(Context c) {
        StringBuilder s = new StringBuilder("## 手機現在的狀態（自動產生）\n");
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            s.append("- 手機 MCP 版本：").append(pi.versionName).append("（").append(pi.versionCode).append("）\n");
        } catch (Exception ignored) {
        }
        s.append("- 時間：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm (Z)", Locale.US).format(new Date())).append('\n');
        PhoneService svc = PhoneService.instance;
        s.append("- 無障礙服務：").append(svc != null ? "開著" : "沒開").append('\n');
        try {
            s.append("- Shizuku：").append(ShizukuBridge.ready() ? "可用" : "不可用").append("（").append(ShizukuBridge.status()).append("）\n");
        } catch (Throwable ignored) {
        }
        ScreenCapture cap = ScreenCapture.current;
        s.append("- 即時擷取畫面：").append(cap != null && cap.isRunning() ? "開著" : "關著").append('\n');
        VirtualScreen vs = VirtualScreen.current;
        s.append("- 獨立螢幕：").append(vs != null ? "有一個開著" : "沒有").append('\n');
        s.append("- Gemini key：").append(Gemini.hasKey(c) ? "已設定" : "未設定").append("，模型設定 ").append(Prefs.geminiModel(c));
        String used = Gemini.blockedText();
        if (!used.isEmpty()) s.append("，額度暫時用完：").append(used);
        s.append('\n');
        s.append("- Gemini 代理：").append(GeminiAgent.running ? "執行中" : "沒在跑").append('\n');
        if (svc != null) {
            try {
                List<String> run = svc.scripts.running();
                s.append("- 執行中的腳本：").append(run.isEmpty() ? "沒有" : GeminiTools.join(run)).append('\n');
            } catch (Throwable ignored) {
            }
            try {
                AccessibilityNodeInfo r = svc.getRootInActiveWindow();
                if (r != null) s.append("- 前景 App：").append(r.getPackageName()).append('\n');
            } catch (Throwable ignored) {
            }
        }
        return s.toString();
    }

    static String read(Context c, String part) {
        if ("state".equals(part)) return state(c);
        if ("notes".equals(part)) return notes(c);
        if ("handbook".equals(part)) return asset(c, "handbook.md");
        return state(c) + "\n" + notes(c).trim() + "\n\n" + asset(c, "handbook.md");
    }

    /** Text for the MCP "instructions" field, which clients read when they connect. */
    static String instructions(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append("You control a real Android phone through the 手機 MCP app. Coordinates are real screen pixels (origin top-left). ")
                .append("FIRST call phone_notes (action read): it gives this phone's live state, its owner's rules, where the work stands, ")
                .append("and the handbook. When you finish or stop something, add one line with phone_notes action append, so the next AI knows. ")
                .append("Call screenshot to see the screen before acting and again after. ")
                .append("Use gesture for timed multi-finger moves, touch_down / touch_move / touch_up to keep a finger held (e.g. a game joystick).");
        if (c != null) {
            String n = notes(c);
            int at = n.indexOf("## 主人的規則");
            if (at >= 0) {
                int end = n.indexOf("\n## ", at + 5);
                String rules = n.substring(at, end > 0 ? end : n.length()).trim();
                if (rules.length() > 2500) rules = rules.substring(0, 2500) + "…";
                sb.append("\n\n").append(rules);
            }
        }
        return sb.toString();
    }

    private static JSONObject text(String s) throws JSONException {
        return new JSONObject().put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", s)));
    }

    private static final java.util.regex.Pattern SECRET = java.util.regex.Pattern.compile("AIza[0-9A-Za-z_\\-]{20,}|sk-[0-9A-Za-z]{20,}|ghp_[0-9A-Za-z]{20,}");

    static JSONObject call(JSONObject a) throws Exception {
        PhoneService svc = PhoneService.instance;
        if (svc == null) return McpServer.errorResult("accessibility service is off");
        String act = a.optString("action", "read");
        if ("append".equals(act)) {
            String t = a.optString("text", "").trim();
            if (t.isEmpty()) return McpServer.errorResult("text is empty");
            if (SECRET.matcher(t).find()) return McpServer.errorResult("that looks like a key or token; notes never keep secrets");
            return text("added: " + append(svc, t));
        }
        if ("write".equals(act)) {
            String t = a.optString("content", "");
            if (t.trim().length() < 20) return McpServer.errorResult("content too short; read the notes first and send the whole file");
            if (t.length() > 60000) return McpServer.errorResult("content too long (max 60000 characters)");
            if (SECRET.matcher(t).find()) return McpServer.errorResult("that looks like a key or token; notes never keep secrets");
            save(svc, t);
            PhoneService.log("AI 筆記已更新（" + t.length() + " 字）");
            return text("saved notes.md (" + t.length() + " characters)");
        }
        return text(read(svc, a.optString("part", "all")));
    }
}
