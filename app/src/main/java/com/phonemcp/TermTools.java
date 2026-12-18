package com.phonemcp;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** run_command: terminal commands, only when the person turned it on in the app. */
final class TermTools {
    private TermTools() {
    }

    static boolean handles(String name) {
        return "run_command".equals(name);
    }

    static void addTools(JSONArray t) throws JSONException {
        JSONObject props = new JSONObject()
                .put("command", new JSONObject().put("type", "string").put("description", "shell command line, e.g. ls -la /sdcard/Download"))
                .put("as", new JSONObject().put("type", "string")
                        .put("enum", new JSONArray().put("auto").put("shizuku").put("app").put("termux"))
                        .put("description", "shizuku = shell user like adb shell (pm, am, settings, dumpsys, cmd, other apps' caches, /sdcard); "
                                + "app = this app's own user (its files, /sdcard if it has storage access); "
                                + "termux = inside Termux with its installed packages (python, git, ...), home ~ = /data/data/com.termux/files/home; "
                                + "auto (default) = shizuku when connected, else app"))
                .put("workdir", new JSONObject().put("type", "string").put("description", "folder to run in (optional)"))
                .put("timeout_s", new JSONObject().put("type", "number").put("description", "time limit in seconds, default 30, max 300"));
        t.put(new JSONObject().put("name", "run_command")
                .put("description", "Run a terminal command on the phone and get its exit code and output (first 64 KB). "
                        + "For jobs that need no screen, like listing or cleaning files, checking storage, battery, processes or app info. "
                        + "Works only when the person turned on 「允許 AI 執行終端機指令」 in the app. "
                        + "The person sees each command in the status bubble and the app log. Ask the person before anything that deletes, "
                        + "uninstalls or changes settings, and say exactly what it will touch.")
                .put("inputSchema", new JSONObject().put("type", "object").put("properties", props)
                        .put("required", new JSONArray().put("command"))));
    }

    static JSONObject call(JSONObject a, Context ctx) throws Exception {
        if (ctx == null) return McpServer.errorResult("the phone service is not running");
        if (!Prefs.terminal(ctx)) {
            return McpServer.errorResult("terminal commands are turned off. The person can turn on 「允許 AI 執行終端機指令」 in the 手機 MCP app.");
        }
        String command = a.getString("command");
        String as = a.optString("as", "auto");
        String workdir = a.optString("workdir", "");
        long timeoutMs = (long) (Math.max(1, Math.min(300, a.optDouble("timeout_s", 30))) * 1000);
        if ("auto".equals(as)) as = ShizukuBridge.ready() ? "shizuku" : "app";
        PhoneService.log("指令（" + as + "）：" + (command.length() > 200 ? command.substring(0, 200) + "…" : command));
        String out;
        if ("shizuku".equals(as)) {
            if (!ShizukuBridge.ready()) return McpServer.errorResult("Shizuku is not connected: " + ShizukuBridge.status() + ". Use as=app or as=termux.");
            out = ShizukuBridge.exec(command, workdir, timeoutMs);
            if (out == null) out = "error: the Shizuku side is an older build; reopen the app or restart Shizuku";
        } else if ("termux".equals(as)) {
            out = TermuxRunner.run(ctx, command, workdir, timeoutMs);
        } else if ("app".equals(as)) {
            out = Term.run(command, workdir, timeoutMs);
        } else {
            return McpServer.errorResult("as must be auto, shizuku, app or termux");
        }
        boolean err = out.startsWith("error:");
        JSONObject r = new JSONObject().put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", "(" + as + ") " + out)));
        if (err) r.put("isError", true);
        return r;
    }
}
