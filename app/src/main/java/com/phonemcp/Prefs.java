package com.phonemcp;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    private Prefs() {
    }

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("phone_mcp", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return get(c).getBoolean("enabled", false);
    }

    static int port(Context c) {
        return get(c).getInt("port", 8765);
    }

    static boolean keepScreenOn(Context c) {
        return get(c).getBoolean("keep_screen_on", true);
    }

    /** Turn the screen on by itself before screen tools when it is off (on unless turned off). */
    static boolean autoWake(Context c) {
        return get(c).getBoolean("auto_wake", true);
    }

    static void setAutoWake(Context c, boolean on) {
        get(c).edit().putBoolean("auto_wake", on).apply();
    }

    /** "auto" = Shizuku when connected, else accessibility; "a11y" = always accessibility. */
    static String touchBackend(Context c) {
        return get(c).getString("touch_backend", "auto");
    }

    /** Shizuku guard: bring the app back when the system kills it (off unless the user turns it on). */
    static boolean guard(Context c) {
        return get(c).getBoolean("guard", false);
    }

    /** The small "what the AI is doing" bubble on the screen (on unless the user turns it off). */
    static boolean overlay(Context c) {
        return get(c).getBoolean("overlay", true);
    }

    /** run_command tool: off unless the person turns it on. */
    static boolean terminal(Context c) {
        return get(c).getBoolean("terminal", false);
    }

    /** Google AI Studio (Gemini) API key typed in the app. Never returned by any tool. */
    static String geminiKey(Context c) {
        return get(c).getString("gemini_key", "").trim();
    }

    /** Gemini model name, or "auto". */
    static String geminiModel(Context c) {
        return get(c).getString("gemini_model", "auto").trim();
    }

    /** Public tunnel host (e.g. an ngrok domain) for the https connector address. */
    static String publicHost(Context c) {
        return get(c).getString("public_host", "acetylenic-wenona-hallucal.ngrok-free.dev").trim();
    }

    static String token(Context c) {
        SharedPreferences p = get(c);
        String t = p.getString("token", null);
        if (t == null || t.isEmpty()) {
            t = McpServer.newToken();
            p.edit().putString("token", t).commit();
        }
        return t;
    }
}
