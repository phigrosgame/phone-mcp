package com.phonemcp;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A small client for Google's Gemini API (AI Studio key), called from the phone.
 * The key lives only in this app's settings: it is sent in a request header to Google and is never logged,
 * shown in full, or returned by any MCP tool.
 */
final class Gemini {
    private Gemini() {
    }

    static final String NO_KEY = "還沒填 Gemini API key（在 手機 MCP App 的「Gemini」區填）";
    static final String BASE = "https://generativelanguage.googleapis.com/v1beta/";

    static final class Error extends Exception {
        long retrySec = -1;
        final int code;

        Error(int code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    static boolean hasKey(Context c) {
        return !Prefs.geminiKey(c).isEmpty();
    }

    private static String key(Context c) throws Error {
        String k = Prefs.geminiKey(c);
        if (k.isEmpty()) throw new Error(0, NO_KEY);
        return k;
    }

    /** Makes sure nothing that looks like the key ends up in a message. */
    static String clean(Context c, String s) {
        if (s == null) return "";
        String k = Prefs.geminiKey(c);
        if (!k.isEmpty()) s = s.replace(k, "[key]");
        return s.replaceAll("AIza[0-9A-Za-z_\\-]{20,}", "[key]");
    }

    static JSONObject get(Context c, String path, int timeoutMs) throws Exception {
        return call(c, "GET", path, null, timeoutMs, 1);
    }

    static JSONObject post(Context c, String path, JSONObject body, int timeoutMs) throws Exception {
        return call(c, "POST", path, body, timeoutMs, 3);
    }

    private static final Pattern RETRY = Pattern.compile("\"retryDelay\"\\s*:\\s*\"(\\d+)(?:\\.\\d+)?s\"");

    private static JSONObject call(Context c, String method, String path, JSONObject body, int timeoutMs, int tries) throws Exception {
        String k = key(c);
        Exception last = null;
        for (int attempt = 0; attempt < tries; attempt++) {
            HttpURLConnection con = (HttpURLConnection) new URL(BASE + path).openConnection();
            try {
                con.setRequestMethod(method);
                con.setConnectTimeout(15000);
                con.setReadTimeout(timeoutMs);
                con.setRequestProperty("x-goog-api-key", k);
                con.setRequestProperty("Content-Type", "application/json");
                if (body != null) {
                    con.setDoOutput(true);
                    byte[] b = body.toString().getBytes(StandardCharsets.UTF_8);
                    OutputStream os = con.getOutputStream();
                    os.write(b);
                    os.close();
                }
                int code = con.getResponseCode();
                InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
                String text = in == null ? "" : readAll(in);
                if (code < 400) return new JSONObject(text);
                String msg = text;
                try {
                    msg = new JSONObject(text).getJSONObject("error").optString("message", text);
                } catch (Exception ignored) {
                }
                msg = clean(c, msg);
                if (msg.length() > 400) msg = msg.substring(0, 400) + "…";
                last = new Error(code, "Gemini HTTP " + code + ": " + msg);
                Matcher rm = RETRY.matcher(text);
                long retrySec = rm.find() ? Long.parseLong(rm.group(1)) : -1;
                ((Error) last).retrySec = retrySec;
                // Only wait for short pauses; a used-up quota (long or no retry time) fails at once so another model can take over.
                boolean shortWait = code != 429 || (retrySec >= 0 && retrySec <= 10);
                if ((code == 429 || code == 503 || code == 500) && attempt + 1 < tries && shortWait) {
                    long wait = retrySec >= 0 ? retrySec * 1000L + 500L : 3000L * (attempt + 1);
                    Thread.sleep(wait);
                    continue;
                }
                throw last;
            } catch (java.io.IOException e) {
                last = new Error(-1, "Gemini 連線失敗：" + clean(c, e.getMessage()));
                if (attempt + 1 < tries) {
                    Thread.sleep(2000);
                    continue;
                }
                throw last;
            } finally {
                con.disconnect();
            }
        }
        throw last != null ? last : new Error(-1, "Gemini call failed");
    }

    static String readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ models

    /** Model names (without "models/") that can generateContent. */
    static List<String> listModels(Context c) throws Exception {
        List<String> out = new ArrayList<String>();
        String page = "";
        for (int i = 0; i < 5; i++) {
            JSONObject r = get(c, "models?pageSize=200" + (page.isEmpty() ? "" : "&pageToken=" + page), 20000);
            JSONArray ms = r.optJSONArray("models");
            if (ms != null) for (int j = 0; j < ms.length(); j++) {
                JSONObject m = ms.getJSONObject(j);
                JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                boolean gen = methods == null;
                if (methods != null) for (int q = 0; q < methods.length(); q++)
                    if ("generateContent".equals(methods.optString(q))) gen = true;
                String n = m.optString("name", "");
                if (n.startsWith("models/")) n = n.substring(7);
                if (gen && !n.isEmpty()) out.add(n);
            }
            page = r.optString("nextPageToken", "");
            if (page.isEmpty()) break;
        }
        return out;
    }

    private static volatile String autoModel;

    /** The model to use: the one picked in the app, or the best "flash" model the key can use. */
    static String model(Context c) throws Exception {
        String m = Prefs.geminiModel(c);
        if (!m.isEmpty() && !"auto".equals(m)) return m;
        String a = autoModel;
        if (a != null && !blocked(a)) return a;
        List<String> u = usable(c);
        a = u.isEmpty() ? pick(listModels(c)) : u.get(0);
        autoModel = a;
        return a;
    }

    static void forgetModel() {
        autoModel = null;
        known = null;
    }

    static String pick(List<String> names) {
        if (names.contains("gemini-flash-latest")) return "gemini-flash-latest";
        String best = null;
        double bestV = -1;
        for (String n : names) {
            String l = n.toLowerCase(Locale.US);
            if (!l.startsWith("gemini-") || !l.contains("flash")) continue;
            if (l.contains("lite") || l.contains("image") || l.contains("tts") || l.contains("live") || l.contains("audio")
                    || l.contains("thinking") || l.contains("exp") || l.contains("embedding")) continue;
            double v = version(l);
            boolean preview = l.contains("preview");
            double score = v - (preview ? 0.05 : 0);
            if (score > bestV) {
                bestV = score;
                best = n;
            }
        }
        if (best == null) best = names.isEmpty() ? "gemini-2.5-flash" : names.get(0);
        return best;
    }

    static double version(String name) {
        Matcher m = Pattern.compile("gemini-(\\d+(?:\\.\\d+)?)").matcher(name);
        return m.find() ? Double.parseDouble(m.group(1)) : 0;
    }

    // ------------------------------------------------------------------ requests

    static String jpegB64(Img img, int[] roi, int maxSize, int quality) {
        Img src = roi != null ? img.crop(roi) : img;
        Bitmap bmp = PhoneTools.toBitmap(src);
        float scale = Math.min(1f, (float) maxSize / Math.max(bmp.getWidth(), bmp.getHeight()));
        if (scale < 1f) {
            Bitmap s = Bitmap.createScaledBitmap(bmp, Math.round(bmp.getWidth() * scale), Math.round(bmp.getHeight() * scale), true);
            bmp.recycle();
            bmp = s;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos);
        bmp.recycle();
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
    }

    static JSONObject imagePart(String b64) throws Exception {
        return new JSONObject().put("inlineData", new JSONObject().put("mimeType", "image/jpeg").put("data", b64));
    }

    static JSONObject textPart(String t) throws Exception {
        return new JSONObject().put("text", t);
    }

    /** The model that answered the last request (it can differ from the one asked for after a switch). */
    static volatile String lastModel = "";
    private static final java.util.Map<String, Long> blockedUntil = new java.util.HashMap<String, Long>();
    private static volatile List<String> known;
    /** Order tried in auto mode: the best Flash first, then models with larger free limits. */
    static final String[] CHAIN = {"gemini-flash-latest", "gemini-3-flash-preview", "gemini-2.5-flash", "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite", "gemini-flash-lite-latest", "gemini-2.5-flash-lite"};

    static boolean auto(Context c) {
        String m = Prefs.geminiModel(c);
        return m.isEmpty() || "auto".equals(m);
    }

    static boolean blocked(String m) {
        synchronized (blockedUntil) {
            Long t = blockedUntil.get(m);
            return t != null && t > System.currentTimeMillis();
        }
    }

    static void block(String m, Error e) {
        long ms = e.retrySec >= 0 && e.retrySec < 120 ? e.retrySec * 1000L + 1000L : 3 * 3600 * 1000L;
        synchronized (blockedUntil) {
            blockedUntil.put(m, System.currentTimeMillis() + ms);
        }
        PhoneService.log("Gemini：" + m + " 額度用完，" + (ms > 600000 ? "3 小時內" : (ms / 1000) + " 秒內") + "改用別的模型");
    }

    /** Models in the auto order that this key has and that are not used up right now. */
    static List<String> usable(Context c) throws Exception {
        List<String> k = known;
        if (k == null) {
            k = listModels(c);
            known = k;
        }
        List<String> out = new ArrayList<String>();
        for (String m : CHAIN) if (k.contains(m) && !blocked(m)) out.add(m);
        return out;
    }

    static String blockedText() {
        StringBuilder sb = new StringBuilder();
        synchronized (blockedUntil) {
            for (java.util.Map.Entry<String, Long> e : blockedUntil.entrySet()) {
                long left = e.getValue() - System.currentTimeMillis();
                if (left > 0) sb.append(sb.length() > 0 ? ", " : "").append(e.getKey()).append(" (").append(left / 60000).append(" min)");
            }
        }
        return sb.toString();
    }

    /** Sends the request; in auto mode a used-up model is skipped and the next one in CHAIN answers instead. */
    static JSONObject generate(Context c, String model, JSONObject body, int timeoutMs) throws Exception {
        if (!auto(c)) {
            JSONObject r = post(c, "models/" + model + ":generateContent", body, timeoutMs);
            lastModel = model;
            return r;
        }
        List<String> order = new ArrayList<String>();
        if (!blocked(model)) order.add(model);
        for (String m : usable(c)) if (!order.contains(m)) order.add(m);
        Error first = null;
        for (String m : order) {
            try {
                JSONObject r = post(c, "models/" + m + ":generateContent", body, timeoutMs);
                lastModel = m;
                if (!m.equals(autoModel)) autoModel = m;
                return r;
            } catch (Error e) {
                if (e.code != 429) throw e;
                block(m, e);
                if (first == null) first = e;
            }
        }
        throw first != null ? first : new Error(429, "所有可用模型的免費額度都暫時用完了（" + blockedText() + "）");
    }

    /** The text of the first candidate (thought parts left out). */
    static String text(JSONObject resp) {
        JSONObject content = content(resp);
        if (content == null) return "";
        StringBuilder sb = new StringBuilder();
        JSONArray parts = content.optJSONArray("parts");
        if (parts != null) for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p != null && p.has("text") && !p.optBoolean("thought", false)) sb.append(p.optString("text"));
        }
        return sb.toString();
    }

    static JSONObject content(JSONObject resp) {
        JSONArray cands = resp.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) return null;
        return cands.optJSONObject(0).optJSONObject("content");
    }

    static String finishReason(JSONObject resp) {
        JSONArray cands = resp.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) {
            JSONObject fb = resp.optJSONObject("promptFeedback");
            return fb != null ? "blocked: " + fb.optString("blockReason") : "no answer";
        }
        return cands.optJSONObject(0).optString("finishReason", "");
    }

    static String usage(JSONObject resp) {
        JSONObject u = resp.optJSONObject("usageMetadata");
        if (u == null) return "";
        return String.format(Locale.US, "tokens in %d, out %d", u.optInt("promptTokenCount"), u.optInt("candidatesTokenCount") + u.optInt("thoughtsTokenCount"));
    }

    /** One question, optionally with a picture and a JSON schema for the answer. */
    static JSONObject ask(Context c, String model, String prompt, String imageB64, JSONObject schema, String system, int timeoutMs) throws Exception {
        JSONArray parts = new JSONArray();
        if (imageB64 != null) parts.put(imagePart(imageB64));
        parts.put(textPart(prompt));
        JSONObject body = new JSONObject().put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts)));
        if (system != null && !system.isEmpty())
            body.put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(textPart(system))));
        if (schema != null) body.put("generationConfig", new JSONObject().put("responseMimeType", "application/json").put("responseJsonSchema", schema));
        try {
            return generate(c, model, body, timeoutMs);
        } catch (Error e) {
            if (schema == null || e.code != 400) throw e;
            // older models only take the OpenAPI-style "responseSchema"
            body.put("generationConfig", new JSONObject().put("responseMimeType", "application/json").put("responseSchema", schema));
            return generate(c, model, body, timeoutMs);
        }
    }
}
