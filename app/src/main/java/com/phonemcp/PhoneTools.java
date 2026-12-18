package com.phonemcp;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.util.Base64;
import android.view.Display;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** The MCP tools: what the agent can see and do on the phone. */
public class PhoneTools implements McpServer.Backend {

    private final PhoneService service;
    private final TouchManager touch;
    private final Executor shotExecutor = Executors.newSingleThreadExecutor();
    private final Object treeLock = new Object();
    private List<AccessibilityNodeInfo> lastNodes = new ArrayList<AccessibilityNodeInfo>();
    private long lastShotAt = 0;

    PhoneService service() {
        return service;
    }

    public PhoneTools(PhoneService service, TouchManager touch) {
        this.service = service;
        this.touch = touch;
    }

    // ================================================================ tool list

    private static JSONObject prop(String type, String desc) throws JSONException {
        return new JSONObject().put("type", type).put("description", desc);
    }

    private static JSONObject pointArray(String desc) throws JSONException {
        return new JSONObject().put("type", "array").put("description", desc)
                .put("items", new JSONObject().put("type", "array").put("minItems", 2).put("maxItems", 2)
                        .put("items", new JSONObject().put("type", "number")));
    }

    private static JSONObject tool(String name, String desc, JSONObject props, String... required) throws JSONException {
        JSONObject schema = new JSONObject().put("type", "object").put("properties", props);
        JSONArray req = new JSONArray();
        for (String r : required) req.put(r);
        if (req.length() > 0) schema.put("required", req);
        return new JSONObject().put("name", name).put("description", desc).put("inputSchema", schema);
    }

    private static JSONObject withShotAfter(JSONObject props) throws JSONException {
        props.put("screenshot_after", prop("boolean", "Take a screenshot after the action and return it (default false)."));
        props.put("wait_ms", prop("integer", "With screenshot_after: how long to wait before the screenshot, in ms (default 400)."));
        return props;
    }

    @Override
    public JSONArray listTools() throws JSONException {
        JSONArray t = new JSONArray();

        t.put(tool("get_screen_info",
                "Screen size in pixels, rotation, the app in front, which fingers are held, and the phone's touch limits.",
                new JSONObject()));

        t.put(tool("screenshot",
                "Take a screenshot (Android 11+). The image may be scaled down; the text says the factor to turn image "
                        + "coordinates into screen coordinates, which every touch tool uses.",
                new JSONObject()
                        .put("max_size", prop("integer", "Longest side of the returned image in pixels (default 1280, max 2400)."))
                        .put("quality", prop("integer", "JPEG quality 10-100 (default 70)."))));

        t.put(tool("live_capture",
                "Turn live screen capture on or off. While on, screenshots, recognize and scripts read fresh frames "
                        + "many times per second instead of about 3 per second. Turning it on from here needs Shizuku "
                        + "connected (no dialog); without Shizuku only the person can turn it on in the app. Turn it off "
                        + "when real-time work is done.",
                new JSONObject().put("on", prop("boolean", "true to start, false to stop."))));

        t.put(tool("get_ui_tree",
                "List the on-screen elements (text, description, view id, bounds, center point, clickable/editable/"
                        + "scrollable). Each line starts with #n, usable with tap_element. Games and video often show "
                        + "no elements; use screenshot there.",
                new JSONObject()
                        .put("all_windows", prop("boolean", "Include every window (keyboard, status bar, popups), not only the active app (default false)."))
                        .put("max_nodes", prop("integer", "Maximum lines (default 300)."))));

        t.put(tool("tap_element",
                "Tap an element from get_ui_tree by its #n, or the first element whose text/description contains "
                        + "'text', or whose view id is 'resource_id'.",
                withShotAfter(new JSONObject()
                        .put("index", prop("integer", "The #n from the last get_ui_tree."))
                        .put("text", prop("string", "Text or description to look for (case-insensitive, partial match)."))
                        .put("resource_id", prop("string", "Full view id, e.g. com.example:id/ok."))
                        .put("long_press", prop("boolean", "Long-press instead of tap (default false)."))
                        .put("method", prop("string", "'auto' (accessibility click, falls back to a finger tap; default), 'action' or 'tap'.")))));

        t.put(tool("tap",
                "Tap with one finger at screen pixel (x, y). Held fingers stay down.",
                withShotAfter(new JSONObject()
                        .put("x", prop("number", "Screen x in pixels."))
                        .put("y", prop("number", "Screen y in pixels."))
                        .put("count", prop("integer", "1 = tap, 2 = double tap (default 1)."))
                        .put("duration_ms", prop("integer", "How long the finger touches (default 60)."))),
                "x", "y"));

        t.put(tool("long_press", "Press and hold one finger at (x, y), then lift.",
                withShotAfter(new JSONObject()
                        .put("x", prop("number", "Screen x."))
                        .put("y", prop("number", "Screen y."))
                        .put("duration_ms", prop("integer", "Hold time (default 800)."))),
                "x", "y"));

        t.put(tool("swipe", "Swipe / drag one finger from (x1, y1) to (x2, y2). Use for scrolling too.",
                withShotAfter(new JSONObject()
                        .put("x1", prop("number", "Start x.")).put("y1", prop("number", "Start y."))
                        .put("x2", prop("number", "End x.")).put("y2", prop("number", "End y."))
                        .put("duration_ms", prop("integer", "Duration (default 300). Longer = slower drag, shorter = fling."))),
                "x1", "y1", "x2", "y2"));

        JSONObject strokeItem = new JSONObject().put("type", "object").put("properties", new JSONObject()
                .put("points", pointArray("Path for this finger: [[x,y], ...]. One point = tap / press in place."))
                .put("start_ms", prop("integer", "When this finger goes down, from the start of the gesture (default 0)."))
                .put("duration_ms", prop("integer", "How long this finger stays down while following its path (default 100).")))
                .put("required", new JSONArray().put("points"));
        JSONObject moveItem = new JSONObject().put("type", "object").put("properties", new JSONObject()
                .put("finger", prop("string", "Id of a held finger (from touch_down)."))
                .put("points", pointArray("Where it moves to, in order: [[x,y], ...]."))
                .put("duration_ms", prop("integer", "Duration of the move (default 200).")))
                .put("required", new JSONArray().put("finger").put("points"));
        t.put(tool("gesture",
                "Multi-finger gesture in one call, like a person using several fingers at once (pinch, two-thumb "
                        + "game input, combos). Each stroke is one finger with its own path and timing; fingers may "
                        + "overlap in time. Can also move held fingers (hold_moves) and lift them (release) in the "
                        + "same gesture. The phone allows about 10 fingers and 60 s per gesture.",
                withShotAfter(new JSONObject()
                        .put("strokes", new JSONObject().put("type", "array").put("items", strokeItem)
                                .put("description", "New fingers that go down and come back up within this gesture."))
                        .put("hold_moves", new JSONObject().put("type", "array").put("items", moveItem)
                                .put("description", "Held fingers to move during this gesture; they stay held."))
                        .put("release", new JSONObject().put("type", "array").put("items", new JSONObject().put("type", "string"))
                                .put("description", "Held finger ids to lift at the start of this gesture.")))));

        t.put(tool("touch_down",
                "Put a finger down at (x, y) and KEEP it down after this call (e.g. a game joystick or a held button). "
                        + "It stays down while you use tap, swipe, gesture, touch_move, until touch_up.",
                withShotAfter(new JSONObject()
                        .put("finger", prop("string", "Any id you choose for this finger, e.g. 'left' (default '1')."))
                        .put("x", prop("number", "Screen x.")).put("y", prop("number", "Screen y."))),
                "x", "y"));

        t.put(tool("touch_move",
                "Move a held finger to (x, y) (or along 'points'); it stays held.",
                withShotAfter(new JSONObject()
                        .put("finger", prop("string", "Held finger id (default '1')."))
                        .put("x", prop("number", "Target x.")).put("y", prop("number", "Target y."))
                        .put("points", pointArray("Instead of x/y: a path [[x,y], ...]."))
                        .put("duration_ms", prop("integer", "Duration of the move (default 200).")))));

        t.put(tool("touch_up", "Lift a held finger, or all of them.",
                withShotAfter(new JSONObject()
                        .put("finger", prop("string", "Held finger id, or 'all' (default 'all')."))
                )));

        t.put(tool("type_text",
                "Type text into the focused input field (tap the field first). Replaces its text unless append is true.",
                withShotAfter(new JSONObject()
                        .put("text", prop("string", "Text to type (any language)."))
                        .put("append", prop("boolean", "Add to the existing text instead of replacing it (default false)."))
                        .put("submit", prop("boolean", "Press the keyboard's Enter/Search/Send afterwards (Android 11+; default false)."))
                        .put("index", prop("integer", "Optional #n of the field from get_ui_tree instead of the focused one."))),
                "text"));

        t.put(tool("press_key",
                "System keys: back, home, recents, notifications, quick_settings, power_dialog, lock_screen, "
                        + "screenshot, split_screen, enter (keyboard enter on the focused field). "
                        + "In Shizuku mode also real key events: volume_up, volume_down, media_play_pause, tab, space, delete, escape, "
                        + "dpad_up/down/left/right, or any Android keycode as keycode_N.",
                withShotAfter(new JSONObject().put("key", prop("string", "One of the keys listed above."))),
                "key"));

        t.put(tool("open_app", "Open an app by package name or by its name as shown on the home screen.",
                withShotAfter(new JSONObject()
                        .put("package", prop("string", "Package name, e.g. com.android.chrome."))
                        .put("name", prop("string", "App name (partial, case-insensitive).")))));

        t.put(tool("list_apps", "List installed apps that have a launcher icon: name and package.",
                new JSONObject().put("filter", prop("string", "Only apps whose name or package contains this."))));

        t.put(tool("wake_screen", "Turn the screen on if it is off (system wake, then the WAKEUP key, then the POWER key) and clear a "
                        + "lock screen that has no PIN. A PIN / pattern / password lock is never entered: the user unlocks it, and a "
                        + "notification asks them to. Screen tools also do this by themselves when the screen is off (auto_wake).",
                new JSONObject().put("auto_wake", prop("boolean", "Turn automatic waking before screen tools on or off (default on)."))));

        t.put(tool("wait", "Wait, e.g. for an app or a page to load.",
                withShotAfter(new JSONObject().put("ms", prop("integer", "Milliseconds, max 30000 (default 1000)."))))
        );
        return t;
    }

    // ================================================================ dispatch

    @Override
    public JSONObject callTool(String name, JSONObject a) throws Exception {
        JSONObject r;
        if (VirtualScreen.aimed()) {
            if ("get_ui_tree".equals(name) || "tap_element".equals(name) || "type_text".equals(name) || "open_app".equals(name))
                return McpServer.errorResult(name + " works on the real screen only, but the tools are aimed at the separate screen. "
                        + "Use screenshot / ocr / recognize and tap there, virtual_display launch to start an app on it, "
                        + "or virtual_display target:false to aim back at the real screen.");
            if (!touch.injecting() && ("tap".equals(name) || "long_press".equals(name) || "swipe".equals(name) || "gesture".equals(name)
                    || name.startsWith("touch_")))
                return McpServer.errorResult("touches on the separate screen need Shizuku injection (accessibility gestures only reach the real screen). "
                        + "Turn the touch backend back to Shizuku in the app, or aim back with virtual_display target:false.");
        }
        if ("get_screen_info".equals(name)) r = screenInfo();
        else if ("screenshot".equals(name)) return screenshotResult(a.optInt("max_size", 1280), a.optInt("quality", 70));
        else if ("live_capture".equals(name)) r = liveCapture(a.optBoolean("on", true));
        else if ("get_ui_tree".equals(name)) r = uiTree(a.optBoolean("all_windows", false), a.optInt("max_nodes", 300));
        else if ("tap_element".equals(name)) r = tapElement(a);
        else if ("tap".equals(name)) r = tap(a);
        else if ("long_press".equals(name)) r = text(touch.perform(Collections.singletonList(new TouchManager.Stroke(
                TouchManager.points(f(a, "x"), f(a, "y")), 0, a.optLong("duration_ms", 800))), null, null, null));
        else if ("swipe".equals(name)) r = text(touch.perform(Collections.singletonList(new TouchManager.Stroke(
                TouchManager.points(f(a, "x1"), f(a, "y1"), f(a, "x2"), f(a, "y2")), 0, a.optLong("duration_ms", 300))), null, null, null));
        else if ("gesture".equals(name)) r = gesture(a);
        else if ("touch_down".equals(name)) {
            Map<String, float[]> d = new HashMap<String, float[]>();
            d.put(a.optString("finger", "1"), new float[]{f(a, "x"), f(a, "y")});
            r = text(touch.perform(null, null, d, null));
        } else if ("touch_move".equals(name)) {
            List<float[]> pts = a.has("points") ? parsePoints(a.getJSONArray("points"))
                    : TouchManager.points(f(a, "x"), f(a, "y"));
            Map<String, TouchManager.Move> m = new HashMap<String, TouchManager.Move>();
            m.put(a.optString("finger", "1"), new TouchManager.Move(pts, a.optLong("duration_ms", 200)));
            r = text(touch.perform(null, m, null, null));
        } else if ("touch_up".equals(name)) {
            String fid = a.optString("finger", "all");
            if ("all".equals(fid)) r = text(touch.releaseAll());
            else {
                Set<String> u = new HashSet<String>();
                u.add(fid);
                r = text(touch.perform(null, null, null, u));
            }
        } else if ("type_text".equals(name)) r = typeText(a);
        else if ("press_key".equals(name)) r = pressKey(a.getString("key"));
        else if ("open_app".equals(name)) r = openApp(a);
        else if ("list_apps".equals(name)) r = listApps(a.optString("filter", ""));
        else if ("wake_screen".equals(name)) r = wake(a);
        else if ("wait".equals(name)) {
            long ms = Math.max(0, Math.min(30000, a.optLong("ms", 1000)));
            Thread.sleep(ms);
            r = text("waited " + ms + " ms");
        } else throw new McpServer.UnknownToolException(name);

        if (a.optBoolean("screenshot_after", false) && !r.optBoolean("isError")) {
            Thread.sleep(Math.max(0, Math.min(10000, a.optLong("wait_ms", 400))));
            JSONObject shot = screenshotResult(1280, 70);
            JSONArray content = r.getJSONArray("content");
            JSONArray sc = shot.getJSONArray("content");
            for (int i = 0; i < sc.length(); i++) content.put(sc.get(i));
        }
        return r;
    }

    private static JSONObject text(String s) throws JSONException {
        return McpServer.textResult(s);
    }

    private static float f(JSONObject a, String k) throws JSONException {
        if (!a.has(k)) throw new IllegalArgumentException("missing '" + k + "'");
        return (float) a.getDouble(k);
    }

    private static List<float[]> parsePoints(JSONArray arr) throws JSONException {
        List<float[]> l = new ArrayList<float[]>();
        for (int i = 0; i < arr.length(); i++) {
            JSONArray p = arr.getJSONArray(i);
            l.add(new float[]{(float) p.getDouble(0), (float) p.getDouble(1)});
        }
        if (l.isEmpty()) throw new IllegalArgumentException("points is empty");
        return l;
    }

    // ================================================================ screen

    Point screenSize() {
        VirtualScreen vs = VirtualScreen.current;
        if (vs != null && VirtualScreen.aimed()) {
            touch.setScreenSize(vs.width, vs.height);
            return new Point(vs.width, vs.height);
        }
        DisplayManager dm = (DisplayManager) service.getSystemService(android.content.Context.DISPLAY_SERVICE);
        Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
        Point p = new Point();
        d.getRealSize(p);
        touch.setScreenSize(p.x, p.y);
        return p;
    }

    String touchBackendName() {
        return touch.backendName();
    }

    String appVersion() {
        try {
            android.content.pm.PackageInfo pi = service.getPackageManager().getPackageInfo(service.getPackageName(), 0);
            return pi.versionName + " (versionCode " + pi.versionCode + ")";
        } catch (Exception e) {
            return "?";
        }
    }

    private String bubbleLine() {
        Bubble b = service.bubble;
        android.graphics.Rect r = b == null ? null : b.bounds();
        return r == null ? "" : "\nstatus bubble (shows the person what you are doing; taps there hit the bubble, so avoid it or ask the person to drag it): ["
                + r.left + "," + r.top + "," + r.right + "," + r.bottom + "]";
    }

    private JSONObject screenInfo() throws JSONException {
        Point p = screenSize();
        DisplayManager dm = (DisplayManager) service.getSystemService(android.content.Context.DISPLAY_SERVICE);
        int rot = dm.getDisplay(Display.DEFAULT_DISPLAY).getRotation() * 90;
        PowerManager pm = (PowerManager) service.getSystemService(android.content.Context.POWER_SERVICE);
        String s = "screen: " + p.x + "x" + p.y + " px, rotation " + rot + "°, screen "
                + (pm.isInteractive() ? "on" : "OFF (call wake_screen)")
                + "\nforeground app: " + service.foregroundPackage()
                + "\nandroid: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), " + Build.MANUFACTURER + " " + Build.MODEL
                + "\n" + touch.heldSummary()
                + "\ntouch backend: " + (touch.injecting() ? "Shizuku injection (real multi-pointer events, up to 20 fingers, 10 min)"
                        : "accessibility gestures (up to " + TouchManager.maxStrokes() + " fingers, max " + TouchManager.maxDurationMs() + " ms per gesture)")
                + "\nShizuku: " + ShizukuBridge.status()
                + "\nguard (auto-restart when the system kills the app): " + (Prefs.guard(service) ? "on" : "off")
                + (VirtualScreen.current != null ? "\n" + VirtualScreen.current.status() : "")
                + "\nscreen frames: " + (VirtualScreen.aimed() ? "the separate screen" : ScreenCapture.current != null ? "live capture on" : "accessibility screenshots (about 3 per second)")
                + "\napp: phone-mcp " + appVersion()
                + "\nperson's control: " + (Presence.paused ? "PAUSED by the person (touch tools refused until they resume)" : "not paused")
                + bubbleLine();
        return text(s);
    }

    private JSONObject liveCapture(boolean on) throws Exception {
        ScreenCapture cap = ScreenCapture.current;
        if (!on) {
            if (cap == null) return text("live capture was already off");
            cap.stop();
            PhoneService.log("AI 關閉即時畫面");
            return text("live capture off");
        }
        if (cap != null && cap.isRunning()) return text("already on: " + cap.status());
        if (!ShizukuBridge.ready())
            return text("Shizuku is not connected, so live capture can't start without the system dialog. "
                    + "Ask the person to tap 開啟即時畫面 in the 手機 MCP app, or to start Shizuku.");
        ScreenCapture c = ScreenCapture.startWithShizuku(service);
        PhoneService.log("AI 開啟即時畫面（Shizuku）");
        Thread.sleep(300);
        return text("live capture on: " + c.status());
    }

    private JSONObject screenshotResult(int maxSize, int quality) throws Exception {
        if (Build.VERSION.SDK_INT < 30) {
            return McpServer.errorResult("screenshot needs Android 11 or newer; use get_ui_tree instead");
        }
        maxSize = Math.max(200, Math.min(2400, maxSize));
        quality = Math.max(10, Math.min(100, quality));
        Point screen = screenSize();
        Bitmap bmp;
        try {
            bmp = toBitmap(screenImg());
        } catch (IllegalStateException e) {
            return McpServer.errorResult(e.getMessage());
        }
        return encodeShot(bmp, screen, maxSize, quality, null);
    }

    /** Full-resolution screenshot via the accessibility service (about 3 per second at most). */
    synchronized Bitmap captureBitmap() throws Exception {
        if (Build.VERSION.SDK_INT < 30) throw new IllegalStateException("screenshots need Android 11 or newer");
        Bitmap bmp = null;
        String lastErr = null;
        for (int attempt = 0; attempt < 3 && bmp == null; attempt++) {
            long since = System.currentTimeMillis() - lastShotAt;
            if (since < 340) Thread.sleep(340 - since); // Android allows about 3 screenshots per second
            final CountDownLatch latch = new CountDownLatch(1);
            final Bitmap[] out = {null};
            final int[] err = {0};
            service.takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, new AccessibilityService.TakeScreenshotCallback() {
                @Override
                public void onSuccess(AccessibilityService.ScreenshotResult result) {
                    HardwareBuffer hb = result.getHardwareBuffer();
                    try {
                        Bitmap hw = Bitmap.wrapHardwareBuffer(hb, result.getColorSpace());
                        if (hw != null) {
                            out[0] = hw.copy(Bitmap.Config.ARGB_8888, false);
                            hw.recycle();
                        }
                    } finally {
                        hb.close();
                        latch.countDown();
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    err[0] = errorCode;
                    latch.countDown();
                }
            });
            latch.await(5, TimeUnit.SECONDS);
            lastShotAt = System.currentTimeMillis();
            bmp = out[0];
            if (bmp == null) lastErr = describeShotError(err[0]);
        }
        if (bmp == null) throw new IllegalStateException("screenshot failed: " + lastErr);
        return bmp;
    }

    /** The current screen as an Img: from the live screen capture when it runs, otherwise a screenshot. */
    Img screenImg() throws Exception {
        VirtualScreen vs = VirtualScreen.current;
        if (vs != null && VirtualScreen.aimed()) {
            Img f = vs.latest();
            return f != null ? f : vs.blank();
        }
        ScreenCapture cap = ScreenCapture.current;
        if (cap != null && cap.isRunning()) {
            Img f = cap.latest(1000);
            if (f != null) return f;
        }
        Bitmap b = captureBitmap();
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        b.recycle();
        return new Img(w, h, px);
    }

    static Bitmap toBitmap(Img img) {
        return Bitmap.createBitmap(img.px, img.w, img.h, Bitmap.Config.ARGB_8888);
    }

    JSONObject encodeShot(Bitmap bmp, Point screen, int maxSize, int quality, String extra) throws JSONException {
        int w = bmp.getWidth(), h = bmp.getHeight();
        float scale = Math.min(1f, (float) maxSize / Math.max(w, h));
        Bitmap small = bmp;
        if (scale < 1f) {
            small = Bitmap.createScaledBitmap(bmp, Math.round(w * scale), Math.round(h * scale), true);
            bmp.recycle();
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        small.compress(Bitmap.CompressFormat.JPEG, quality, bos);
        int iw = small.getWidth(), ih = small.getHeight();
        small.recycle();
        String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        float factor = (float) screen.x / iw;
        String info = String.format(Locale.US,
                "screenshot %dx%d of a %dx%d screen. Screen coordinates = image coordinates x %.4f. %s",
                iw, ih, screen.x, screen.y, factor, touch.heldSummary());
        if ((iw > ih) != (screen.x > screen.y)) {
            info += " Note: the image orientation differs from the screen's; check get_screen_info before tapping.";
        }
        if (extra != null) info = extra + "\n" + info;
        return new JSONObject().put("content", new JSONArray()
                .put(new JSONObject().put("type", "image").put("data", b64).put("mimeType", "image/jpeg"))
                .put(new JSONObject().put("type", "text").put("text", info)));
    }

    private static String describeShotError(int code) {
        switch (code) {
            case 0:
                return "timed out";
            case AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR:
                return "internal error";
            case AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS:
                return "no screenshot permission (turn the accessibility service off and on again)";
            case AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT:
                return "too many screenshots in a short time";
            case AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY:
                return "invalid display";
            case 6:
                return "the app on screen blocks screenshots (secure window, e.g. banking or DRM video)";
            default:
                return "error code " + code;
        }
    }

    private JSONObject wake(JSONObject a) throws JSONException {
        if (a.has("auto_wake")) Prefs.setAutoWake(service, a.optBoolean("auto_wake", true));
        Waker.Result r = Waker.wake(service);
        String t = r.text + ". Auto-wake before screen tools: " + (Prefs.autoWake(service) ? "on" : "off") + ".";
        return r.code == Waker.FAILED ? McpServer.errorResult(t) : text(t);
    }

    // ================================================================ UI tree

    private List<AccessibilityNodeInfo> roots(boolean allWindows) {
        List<AccessibilityNodeInfo> roots = new ArrayList<AccessibilityNodeInfo>();
        if (allWindows) {
            List<AccessibilityWindowInfo> ws = service.getWindows();
            for (AccessibilityWindowInfo w : ws) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                // Skip our own status bubble, so searches by text never hit it.
                if (w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                        && r.getPackageName() != null
                        && service.getPackageName().contentEquals(r.getPackageName())) continue;
                roots.add(r);
            }
        }
        if (roots.isEmpty()) {
            AccessibilityNodeInfo r = service.getRootInActiveWindow();
            if (r != null) roots.add(r);
        }
        return roots;
    }

    /** Every visible element of every window, flattened (for script Element recognition). */
    List<Pipeline.Elem> elements() {
        List<Pipeline.Elem> out = new ArrayList<Pipeline.Elem>();
        try {
            for (AccessibilityNodeInfo r : roots(true)) collect(r, out, 0);
        } catch (RuntimeException ignored) {
            // windows can change while we walk them
        }
        return out;
    }

    private void collect(AccessibilityNodeInfo n, List<Pipeline.Elem> out, int depth) {
        if (n == null || depth > 60 || out.size() > 3000) return;
        if (n.isVisibleToUser()) {
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            Pipeline.Elem e = new Pipeline.Elem();
            e.text = n.getText() == null ? "" : n.getText().toString();
            e.desc = n.getContentDescription() == null ? "" : n.getContentDescription().toString();
            e.id = n.getViewIdResourceName() == null ? "" : n.getViewIdResourceName();
            e.cls = n.getClassName() == null ? "" : n.getClassName().toString();
            e.pkg = n.getPackageName() == null ? "" : n.getPackageName().toString();
            e.x = b.left;
            e.y = b.top;
            e.w = b.width();
            e.h = b.height();
            e.clickable = n.isClickable();
            out.add(e);
        }
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out, depth + 1);
    }

    private JSONObject uiTree(boolean allWindows, int maxNodes) throws JSONException {
        List<AccessibilityNodeInfo> roots = roots(allWindows);
        if (roots.isEmpty()) return McpServer.errorResult("no window content available (screen off, or a secure/locked screen)");
        List<AccessibilityNodeInfo> nodes = new ArrayList<AccessibilityNodeInfo>();
        StringBuilder sb = new StringBuilder();
        Point screen = screenSize();
        sb.append("screen ").append(screen.x).append("x").append(screen.y).append(", app ")
                .append(service.foregroundPackage()).append('\n');
        for (AccessibilityNodeInfo r : roots) {
            if (allWindows) sb.append("-- window ").append(r.getPackageName()).append('\n');
            walk(r, 0, nodes, sb, Math.max(10, maxNodes));
        }
        if (nodes.size() >= maxNodes) sb.append("(stopped at ").append(maxNodes).append(" lines; raise max_nodes for more)\n");
        if (nodes.isEmpty()) sb.append("(no readable elements: probably a game or a custom-drawn screen; use screenshot)\n");
        synchronized (treeLock) {
            lastNodes = nodes;
        }
        return text(sb.toString());
    }

    private void walk(AccessibilityNodeInfo n, int depth, List<AccessibilityNodeInfo> out, StringBuilder sb, int max) {
        if (n == null || out.size() >= max) return;
        if (n.isVisibleToUser()) {
            CharSequence txt = n.getText();
            CharSequence desc = n.getContentDescription();
            String id = n.getViewIdResourceName();
            boolean interesting = (txt != null && txt.length() > 0) || (desc != null && desc.length() > 0)
                    || n.isClickable() || n.isEditable() || n.isScrollable() || n.isCheckable() || n.isLongClickable();
            if (interesting) {
                Rect b = new Rect();
                n.getBoundsInScreen(b);
                out.add(n);
                sb.append('#').append(out.size() - 1).append(' ');
                for (int i = 0; i < Math.min(depth, 12); i++) sb.append(' ');
                String cls = n.getClassName() == null ? "View" : n.getClassName().toString();
                sb.append(cls.substring(cls.lastIndexOf('.') + 1));
                if (txt != null && txt.length() > 0) sb.append(" \"").append(clip(txt)).append('"');
                if (desc != null && desc.length() > 0) sb.append(" desc=\"").append(clip(desc)).append('"');
                if (id != null) sb.append(" id=").append(id);
                sb.append(" [").append(b.left).append(',').append(b.top).append("][").append(b.right).append(',').append(b.bottom)
                        .append("] center=(").append(b.centerX()).append(',').append(b.centerY()).append(')');
                if (n.isClickable()) sb.append(" click");
                if (n.isLongClickable()) sb.append(" longclick");
                if (n.isEditable()) sb.append(" edit");
                if (n.isScrollable()) sb.append(" scroll");
                if (n.isCheckable()) sb.append(n.isChecked() ? " checked" : " unchecked");
                if (n.isFocused()) sb.append(" focused");
                if (!n.isEnabled()) sb.append(" disabled");
                sb.append('\n');
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            walk(n.getChild(i), depth + 1, out, sb, max);
        }
    }

    private static String clip(CharSequence c) {
        String s = c.toString().replace('\n', ' ');
        return s.length() > 120 ? s.substring(0, 117) + "..." : s;
    }

    private AccessibilityNodeInfo findNode(JSONObject a) throws JSONException {
        if (a.has("index")) {
            int i = a.getInt("index");
            synchronized (treeLock) {
                if (i < 0 || i >= lastNodes.size()) throw new IllegalArgumentException("no #" + i + " in the last get_ui_tree; call get_ui_tree again");
                AccessibilityNodeInfo n = lastNodes.get(i);
                n.refresh();
                return n;
            }
        }
        List<AccessibilityNodeInfo> roots = roots(true);
        if (a.has("resource_id")) {
            String rid = a.getString("resource_id");
            for (AccessibilityNodeInfo r : roots) {
                for (AccessibilityNodeInfo n : r.findAccessibilityNodeInfosByViewId(rid)) {
                    if (n.isVisibleToUser()) return n;
                }
            }
            throw new IllegalArgumentException("no visible element with id " + rid);
        }
        if (a.has("text")) {
            String t = a.getString("text");
            for (AccessibilityNodeInfo r : roots) {
                for (AccessibilityNodeInfo n : r.findAccessibilityNodeInfosByText(t)) {
                    if (n.isVisibleToUser()) return n;
                }
            }
            throw new IllegalArgumentException("no visible element containing \"" + t + "\"");
        }
        throw new IllegalArgumentException("give index, text or resource_id");
    }

    private JSONObject tapElement(JSONObject a) throws Exception {
        AccessibilityNodeInfo n = findNode(a);
        boolean longPress = a.optBoolean("long_press", false);
        String method = a.optString("method", "auto");
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        String label = n.getText() != null ? n.getText().toString() : (n.getContentDescription() != null ? n.getContentDescription().toString() : "");
        if (!"tap".equals(method)) {
            AccessibilityNodeInfo target = n;
            int up = 0;
            while (target != null && !(longPress ? target.isLongClickable() : target.isClickable()) && up < 5) {
                target = target.getParent();
                up++;
            }
            if (target != null && target.performAction(longPress ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK)) {
                return text((longPress ? "long-clicked" : "clicked") + " \"" + clip(label) + "\" via accessibility action");
            }
            if ("action".equals(method)) return McpServer.errorResult("the element did not accept a click action; try method 'tap'");
        }
        if (b.isEmpty()) return McpServer.errorResult("the element has no on-screen area");
        String r = touch.perform(Collections.singletonList(new TouchManager.Stroke(
                TouchManager.points(b.centerX(), b.centerY()), 0, longPress ? 800 : 60)), null, null, null);
        return text("tapped \"" + clip(label) + "\" at (" + b.centerX() + "," + b.centerY() + "); " + r);
    }

    // ================================================================ touch

    private JSONObject tap(JSONObject a) throws Exception {
        float x = f(a, "x"), y = f(a, "y");
        int count = Math.max(1, Math.min(3, a.optInt("count", 1)));
        long dur = Math.max(1, a.optLong("duration_ms", 60));
        List<TouchManager.Stroke> s = new ArrayList<TouchManager.Stroke>();
        for (int i = 0; i < count; i++) {
            s.add(new TouchManager.Stroke(TouchManager.points(x, y), i * (dur + 80), dur));
        }
        return text(touch.perform(s, null, null, null));
    }

    private JSONObject gesture(JSONObject a) throws Exception {
        List<TouchManager.Stroke> strokes = new ArrayList<TouchManager.Stroke>();
        JSONArray sa = a.optJSONArray("strokes");
        if (sa != null) {
            for (int i = 0; i < sa.length(); i++) {
                JSONObject s = sa.getJSONObject(i);
                strokes.add(new TouchManager.Stroke(parsePoints(s.getJSONArray("points")),
                        s.optLong("start_ms", 0), s.optLong("duration_ms", 100)));
            }
        }
        Map<String, TouchManager.Move> moves = new LinkedHashMap<String, TouchManager.Move>();
        JSONArray ma = a.optJSONArray("hold_moves");
        if (ma != null) {
            for (int i = 0; i < ma.length(); i++) {
                JSONObject m = ma.getJSONObject(i);
                moves.put(m.getString("finger"), new TouchManager.Move(parsePoints(m.getJSONArray("points")),
                        m.optLong("duration_ms", 200)));
            }
        }
        Set<String> ups = new HashSet<String>();
        JSONArray ra = a.optJSONArray("release");
        if (ra != null) for (int i = 0; i < ra.length(); i++) ups.add(ra.getString(i));
        if (strokes.isEmpty() && moves.isEmpty() && ups.isEmpty()) {
            throw new IllegalArgumentException("give at least one of strokes, hold_moves, release");
        }
        return text(touch.perform(strokes, moves, null, ups));
    }

    // ================================================================ text & keys

    private AccessibilityNodeInfo focusedInput() {
        for (AccessibilityNodeInfo r : roots(true)) {
            AccessibilityNodeInfo f = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (f != null && f.isEditable()) return f;
        }
        AccessibilityNodeInfo r = service.getRootInActiveWindow();
        if (r != null) {
            AccessibilityNodeInfo f = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (f != null) return f;
        }
        return null;
    }

    private JSONObject typeText(JSONObject a) throws Exception {
        String t = a.getString("text");
        AccessibilityNodeInfo n = a.has("index") ? findNode(a) : focusedInput();
        if (n == null) return McpServer.errorResult("no focused input field; tap the field first (games often use their own keyboard that cannot be typed into this way)");
        String value = t;
        if (a.optBoolean("append", false)) {
            CharSequence cur = n.getText();
            boolean hint = Build.VERSION.SDK_INT >= 26 && n.isShowingHintText();
            if (cur != null && !hint) value = cur.toString() + t;
        }
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        boolean ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        if (!ok) return McpServer.errorResult("the field did not accept the text");
        String msg = "typed " + t.length() + " characters";
        if (a.optBoolean("submit", false)) {
            msg += submit(n) ? " and pressed enter" : "; enter is not supported here (Android 11+ needed), tap the send button instead";
        }
        return text(msg);
    }

    private boolean submit(AccessibilityNodeInfo n) {
        if (Build.VERSION.SDK_INT < 30 || n == null) return false;
        n.refresh();
        return n.performAction(android.R.id.accessibilityActionImeEnter);
    }

    static final java.util.Map<String, Integer> SHELL_KEYS = new java.util.HashMap<String, Integer>();

    static {
        SHELL_KEYS.put("volume_up", 24);
        SHELL_KEYS.put("volume_down", 25);
        SHELL_KEYS.put("media_play_pause", 85);
        SHELL_KEYS.put("tab", 61);
        SHELL_KEYS.put("space", 62);
        SHELL_KEYS.put("delete", 67);
        SHELL_KEYS.put("escape", 111);
        SHELL_KEYS.put("dpad_up", 19);
        SHELL_KEYS.put("dpad_down", 20);
        SHELL_KEYS.put("dpad_left", 21);
        SHELL_KEYS.put("dpad_right", 22);
    }

    private JSONObject pressKey(String key) throws JSONException {
        key = key.toLowerCase(Locale.US).trim();
        if (VirtualScreen.aimed()) {
            int code;
            if ("back".equals(key)) code = android.view.KeyEvent.KEYCODE_BACK;
            else if ("enter".equals(key)) code = android.view.KeyEvent.KEYCODE_ENTER;
            else if (SHELL_KEYS.containsKey(key)) code = SHELL_KEYS.get(key);
            else if (key.matches("keycode_?\\d+")) code = Integer.parseInt(key.replaceAll("\\D", ""));
            else return McpServer.errorResult(key + " acts on the real screen only; on the separate screen use back, enter, a named key or keycode_N");
            try {
                ShizukuBridge.key(code);
            } catch (Exception e) {
                return McpServer.errorResult(e.getMessage());
            }
            return text("pressed " + key + " on the separate screen (display " + VirtualScreen.targetDisplay() + ")");
        }
        int action;
        if ("back".equals(key)) action = AccessibilityService.GLOBAL_ACTION_BACK;
        else if ("home".equals(key)) action = AccessibilityService.GLOBAL_ACTION_HOME;
        else if ("recents".equals(key) || "app_switch".equals(key)) action = AccessibilityService.GLOBAL_ACTION_RECENTS;
        else if ("notifications".equals(key)) action = AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS;
        else if ("quick_settings".equals(key)) action = AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS;
        else if ("power_dialog".equals(key)) action = AccessibilityService.GLOBAL_ACTION_POWER_DIALOG;
        else if ("split_screen".equals(key)) action = AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN;
        else if ("lock_screen".equals(key) && Build.VERSION.SDK_INT >= 28) action = AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN;
        else if ("screenshot".equals(key) && Build.VERSION.SDK_INT >= 28) action = AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT;
        else if (SHELL_KEYS.containsKey(key) || key.matches("keycode_?\\d+")) {
            if (!ShizukuBridge.ready()) return McpServer.errorResult(key + " needs Shizuku mode (see the app's Shizuku section)");
            int code = SHELL_KEYS.containsKey(key) ? SHELL_KEYS.get(key) : Integer.parseInt(key.replaceAll("\\D", ""));
            try {
                ShizukuBridge.key(code);
            } catch (Exception e) {
                return McpServer.errorResult(e.getMessage());
            }
            return text("pressed " + key + " (Shizuku key event " + code + ")");
        } else if ("enter".equals(key)) {
            if (ShizukuBridge.ready()) {
                try {
                    ShizukuBridge.key(android.view.KeyEvent.KEYCODE_ENTER);
                    return text("pressed enter (Shizuku key event)");
                } catch (Exception ignored) {
                }
            }
            return submit(focusedInput()) ? text("pressed enter") : McpServer.errorResult("no focused field that accepts enter (needs Android 11+)");
        } else return McpServer.errorResult("unknown or unsupported key: " + key);
        boolean ok = service.performGlobalAction(action);
        return ok ? text("pressed " + key) : McpServer.errorResult("the system refused " + key);
    }

    // ================================================================ apps

    private List<ResolveInfo> launchables() {
        PackageManager pm = service.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        return pm.queryIntentActivities(i, 0);
    }

    private JSONObject openApp(JSONObject a) throws Exception {
        PackageManager pm = service.getPackageManager();
        String pkg = a.optString("package", "");
        if (pkg.isEmpty()) {
            String name = a.optString("name", "").toLowerCase(Locale.ROOT).trim();
            if (name.isEmpty()) throw new IllegalArgumentException("give package or name");
            String exact = null, partial = null;
            for (ResolveInfo ri : launchables()) {
                String label = ri.loadLabel(pm).toString().toLowerCase(Locale.ROOT);
                if (label.equals(name)) exact = ri.activityInfo.packageName;
                else if (partial == null && label.contains(name)) partial = ri.activityInfo.packageName;
            }
            pkg = exact != null ? exact : partial;
            if (pkg == null) return McpServer.errorResult("no app named like \"" + name + "\"; use list_apps");
        }
        Intent launch = pm.getLaunchIntentForPackage(pkg);
        if (launch == null) return McpServer.errorResult("cannot launch " + pkg + " (not installed or no launcher activity)");
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        service.startActivity(launch);
        return text("opened " + pkg);
    }

    private JSONObject listApps(String filter) throws JSONException {
        PackageManager pm = service.getPackageManager();
        String fl = filter.toLowerCase(Locale.ROOT);
        List<String> lines = new ArrayList<String>();
        Set<String> seen = new HashSet<String>();
        for (ResolveInfo ri : launchables()) {
            String pkg = ri.activityInfo.packageName;
            String label = ri.loadLabel(pm).toString();
            if (!seen.add(pkg)) continue;
            if (!fl.isEmpty() && !label.toLowerCase(Locale.ROOT).contains(fl) && !pkg.toLowerCase(Locale.ROOT).contains(fl)) continue;
            lines.add(label + "  —  " + pkg);
        }
        Collections.sort(lines, new Comparator<String>() {
            @Override
            public int compare(String x, String y) {
                return x.compareToIgnoreCase(y);
            }
        });
        StringBuilder sb = new StringBuilder(lines.size() + " apps\n");
        for (String l : lines) sb.append(l).append('\n');
        return text(sb.toString());
    }
}
