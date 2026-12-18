package com.phonemcp;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Point;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/** All MCP tools: the direct phone tools plus scripts, recognition and templates. */
public final class ScriptTools implements McpServer.Backend {

    private final PhoneTools phone;
    private final ScriptManager scripts;

    public ScriptTools(PhoneTools phone, ScriptManager scripts) {
        this.phone = phone;
        this.scripts = scripts;
    }

    static final String FORMAT =
            "Scripts use MaaFramework's Pipeline JSON (v1 flat or v2 {type,param}). The pipeline is an object of named nodes. "
                    + "A run starts at the entry node. Each round it takes one screen frame and checks the current node's `next` list in order; "
                    + "the first node whose recognition hits runs its action and becomes current. If nothing hits within `timeout` ms (default 20000, -1 = wait forever) "
                    + "it goes to `on_error` (else the run fails). A node with empty `next` ends the run. "
                    + "Node fields: recognition, action, next, on_error, interrupt, timeout, rate_limit (min ms per round, default 1000), "
                    + "pre_delay / post_delay (default 200), inverse, enabled, max_hit. \"[JumpBack]Name\" in next: after Name's chain ends, come back and keep checking this list. "
                    + "Coordinates are real screen pixels (see get_screen_info). roi = [x,y,w,h] (w/h 0 = to edge) or a node name (its last hit box); roi_offset adds [dx,dy,dw,dh]. "
                    + "Recognitions: DirectHit (always); TemplateMatch {template: name|[names] saved with template_save, threshold 0.7, roi}; "
                    + "ColorMatch {lower, upper (one [r,g,b] or a list of them), method 4 RGB | 40 HSV (H 0-179) | 6 gray, count (min pixels, default 1), connected (one hit per separate region, e.g. every red enemy health bar; then also step 1 (check every step-th pixel: 2-4 is much faster), "
                    + "min_size [w,h], max_size [w,h], aspect [min,max] of w/h (health bars are wide, e.g. [3,40]), merge (join regions this many px apart), max_hits 50)}; "
                    + "Motion {roi, step 8, threshold 30 (gray levels), count, min_size, max_size, aspect, merge (default 3*step), max_fraction 0.4, max_gap_ms 1500, save_as} "
                    + "finds what moved since this node's previous frame (no model needed); when more than max_fraction of the area changed (camera turn, menu) it finds nothing, "
                    + "and save_as stores the changed fraction (0..1) in a shared number; "
                    + "OCR {expected: regex or list (empty = any text), roi, threshold 0.3, replace [[from,to]], only_rec (read roi as one line)} on-device, Chinese+English; "
                    + "Element {text | text_regex | desc | resource_id | class_name | package | clickable} from the accessibility tree (fast, exact, apps only, not games); "
                    + "NeuralNetworkDetect {model (name from model_list, kind detect: YOLOv8/YOLO11 ONNX), expected: class index or label or a list (empty = all), threshold 0.3 or a list matching expected, iou 0.45, labels, roi} finds every object, each hit's text = its label; "
                    + "NeuralNetworkClassify {model (kind classify), expected, threshold, labels, roi} says which class the roi is (hit only when it is an expected class); "
                    + "And {all_of:[...], box_index, sub_name}; Or {any_of:[...]} (items: node names or inline recognitions). order_by Horizontal|Vertical|Score|Area|Length|Expected, index. "
                    + "Bar {roi (required, around the bar), lower, upper (fill color range), method, direction horizontal|vertical, fill 0.5, contiguous, gap 2, reverse, save_as, min 0, max 1} "
                    + "reads how full a bar is (HP, energy) as 0..1 (text = percent); save_as stores it in a shared number; hits when min<=value<=max. "
                    + "Var {name, min, max, equals} hits on a shared number (shared by every running script; see script_vars). "
                    + "Any detect/match recognition can add track:true (ids + speed px/s across frames, forget_ms 1000) or lock:true (keep following the same id). "
                    + "Actions: DoNothing; Click {target, target_offset}; LongPress {target, duration 1000}; Swipe {begin, end (point or list of waypoints), duration 200, end_hold}; "
                    + "MultiSwipe {swipes:[{starting ms, begin, end, duration}]} (several fingers at once); ClickKey {key: back|home|recents|enter|notifications|... or 3/4/66/187}; "
                    + "InputText {input_text, \"{text}\" = recognized text}; StartApp {package or app name}; StopTask; "
                    + "PhoneTool {tool, args} runs any phone tool (e.g. touch_down / touch_move / touch_up to hold a joystick; finger defaults to this script's own; x:true = this hit's center); "
                    + "Steer {center [x,y], radius 150, target (default this hit), aim (default screen center), mode toward|away, axis xy|x|y, deadzone, proportional + full_at, move_ms 30, finger \"joy\", relative, gain 0.3, max_step, release} "
                    + "keeps a finger held between hits and moves it from where the target is: a joystick (finger at center + direction(aim->target)*radius), "
                    + "or with relative:true a camera drag (finger moves gain*(target-aim) per hit, re-pressing at center when out of room); release:true lifts it. "
                    + "For real-time tracking give the node next:[itself, ...], rate_limit 0, pre_delay 0, post_delay 0, and a lost-target node with Steer release:true; turn live_capture on first. "
                    + "Steer lead_ms aims where a tracked target will be that many ms ahead. "
                    + "TouchDown {finger \"hold\", target} puts a finger down and keeps it there across nodes (hold sprint, charge, aim); TouchMove {finger, target, duration 100} moves it; "
                    + "TouchUp {finger | \"all\"} lifts it (all held fingers are lifted when the script ends). "
                    + "SetVar {name, value | add | from_hit (the hit's score / Bar value) | remove:true}. "
                    + "Combo {steps:[{tap:target} | {hold:target, ms} | {swipe:[x1,y1,x2,y2], ms} | {key} | {wait:ms} | {tool, args}, each with optional wait_ms]} up to 100 steps in order (no script_*, run_command or update). "
                    + "Several scripts can run at once (one finger each); they coordinate through shared numbers. "
                    + "Log {message, \"{text}\" = recognized text}. target: true = this node's hit box center, \"Node\" = that node's last box, [x,y], or [x,y,w,h]. "
                    + "Not supported: FeatureMatch, Custom, Command/Shell (no code runs), StopApp, KeyDown/KeyUp, wait_freezes, anchor. Give the entry node with script_save entry (or name it start).";

    @Override
    public JSONArray listTools() throws JSONException {
        JSONArray t = phone.listTools();
        JSONObject anyObj = new JSONObject().put("type", "object");
        JSONObject roi = new JSONObject().put("type", "array").put("items", new JSONObject().put("type", "integer"))
                .put("description", "[x, y, w, h] in screen pixels; w or h 0 = to the edge. Omit for the whole screen.");

        t.put(tool("script_save", "Save (or replace) a script on the phone. It runs on the phone by itself after script_start, "
                        + "so repetitive or fast reactions don't need you each step. " + FORMAT
                        + " Example (tap the key whenever the letter A shows): {\"Watch\":{\"next\":[\"SeeA\"],\"timeout\":-1},"
                        + "\"SeeA\":{\"recognition\":\"OCR\",\"expected\":\"^A$\",\"roi\":[0,800,1260,600],\"action\":\"Click\",\"target\":[1100,2500],"
                        + "\"post_delay\":300,\"next\":[\"SeeA\"],\"timeout\":-1,\"rate_limit\":300}}",
                new JSONObject()
                        .put("name", prop("string", "script name: letters, digits, _ or -"))
                        .put("pipeline", anyObj.put("description", "the Pipeline JSON object of nodes"))
                        .put("entry", prop("string", "node to start at (default: a node named start, else the only node no other node jumps to, else the first; JSON key order may not survive, so give it)"))
                        .put("description", prop("string", "what the script does, for the person")),
                "name", "pipeline"));
        t.put(tool("script_list", "List saved scripts, which are running, and saved templates.", new JSONObject()));
        t.put(tool("script_get", "Show a saved script's JSON.", new JSONObject().put("name", prop("string", "script name")), "name"));
        t.put(tool("script_delete", "Delete a saved script (stops it first).", new JSONObject().put("name", prop("string", "script name")), "name"));
        t.put(tool("script_start", "Start a saved script on the phone. It keeps running without you until it ends, fails, is stopped, "
                        + "or max_minutes passes. Several scripts can run at once (e.g. one holds the joystick, one watches for danger).",
                new JSONObject()
                        .put("name", prop("string", "script name"))
                        .put("entry", prop("string", "start at this node instead of the saved entry"))
                        .put("max_minutes", prop("number", "stop automatically after this many minutes (default: no limit)")),
                "name"));
        t.put(tool("script_stop", "Stop a running script, or all of them with name \"all\". Its held fingers are lifted.",
                new JSONObject().put("name", prop("string", "script name or \"all\"")), "name"));
        t.put(tool("script_status", "State of a script run (running / finished / failed / stopped), the node it is on, speed, and its recent log lines.",
                new JSONObject().put("name", prop("string", "script name")).put("lines", prop("integer", "log lines to return (default 40)")),
                "name"));
        t.put(tool("recognize", "Run one recognition on the current screen right now and list every result with its box, "
                        + "to test a node before saving a script (thresholds, roi, colors). Same fields as a script node, e.g. "
                        + "{\"recognition\":\"TemplateMatch\",\"template\":\"start_btn\",\"threshold\":0.8}. "
                        + "Or give script + node to test a node of a saved script. show=true also returns the screenshot with boxes drawn.",
                new JSONObject()
                        .put("recognition", new JSONObject().put("type", "object").put("description", "a node-like object with recognition and its fields"))
                        .put("script", prop("string", "saved script name (with node)"))
                        .put("node", prop("string", "node name in that script"))
                        .put("show", prop("boolean", "return an annotated screenshot too (default false)"))));
        t.put(tool("ocr", "Read text on the screen with the phone's own text recognition (Chinese + English, works in games too). "
                        + "Returns each line with its box and center to tap. Faster and cheaper than a screenshot; give roi to read only a region.",
                new JSONObject().put("roi", roi)
                        .put("only_rec", prop("boolean", "treat the roi as one line of text (faster)"))));
        t.put(tool("template_save", "Save a template image for TemplateMatch: crops roi [x,y,w,h] (screen pixels) from the current screen, "
                        + "or saves image_base64 (PNG/JPEG at real screen scale). Pick a small, distinctive region. Returns the saved image to check.",
                new JSONObject().put("name", prop("string", "template name"))
                        .put("roi", roi)
                        .put("image_base64", prop("string", "PNG or JPEG data instead of cropping the screen")),
                "name"));
        t.put(tool("model_list", "List the neural network models saved on the phone (for NeuralNetworkDetect / NeuralNetworkClassify), with input size and labels.",
                new JSONObject()));
        t.put(tool("model_import", "Save an ONNX model on the phone. from = \"latest\" (newest .onnx in the phone's Download folder, needs Shizuku), "
                        + "a file name in Download, or an https URL. The model is loaded once to check it before it is saved.",
                new JSONObject().put("kind", new JSONObject().put("type", "string").put("enum", new JSONArray().put("detect").put("classify")))
                        .put("name", prop("string", "name to save it as (letters, digits, _ or -)"))
                        .put("from", prop("string", "latest | file name in Download | https URL")),
                "kind", "name", "from"));
        t.put(tool("model_delete", "Delete a saved model.", new JSONObject()
                .put("kind", new JSONObject().put("type", "string").put("enum", new JSONArray().put("detect").put("classify")))
                .put("name", prop("string", "model name")), "kind", "name"));
        t.put(tool("template_list", "List saved templates with their sizes.", new JSONObject()));
        t.put(tool("template_delete", "Delete a template.", new JSONObject().put("name", prop("string", "template name")), "name"));
        t.put(tool("ai_status", "Tell the person on the phone where you are: shown in the status bubble on their screen. "
                + "Call it with state done when you finish a job, waiting when you need their answer, stuck when you cannot go on, "
                + "thinking before a long pause, working with a short message for a long job, off when you stop using the phone "
                + "(the bubble hides now; it also hides by itself 20 s after done and after 2 minutes with no tool call, and comes back on your next tool call). Notes the person types in the bubble "
                + "come back to you appended to tool results as MESSAGE FROM THE PERSON ON THE PHONE.",
                new JSONObject().put("state", new JSONObject().put("type", "string")
                                .put("enum", new JSONArray().put("working").put("thinking").put("waiting").put("stuck").put("done").put("off")))
                        .put("message", prop("string", "a few words in the person's language, e.g. 完成：已開啟設定")),
                "state"));
        SelfTools.addTools(t);
        TermTools.addTools(t);
        MoreTools.addTools(t);
        NavTools.addTools(t);
        MapTools.addTools(t);
        AutoFight.addTools(t);
        GeminiTools.addTools(t);
        Notes.addTools(t);
        return t;
    }

    private static JSONObject prop(String type, String desc) throws JSONException {
        return new JSONObject().put("type", type).put("description", desc);
    }

    private static JSONObject tool(String name, String desc, JSONObject props, String... required) throws JSONException {
        JSONObject schema = new JSONObject().put("type", "object").put("properties", props);
        if (required.length > 0) {
            JSONArray r = new JSONArray();
            for (String s : required) r.put(s);
            schema.put("required", r);
        }
        return new JSONObject().put("name", name).put("description", desc).put("inputSchema", schema);
    }

    private static JSONObject text(String s) throws JSONException {
        return McpServer.textResult(s);
    }

    @Override
    public JSONObject callTool(String name, JSONObject a) throws Exception {
        if ("script_save".equals(name)) {
            Object p = a.opt("pipeline");
            JSONObject pipe = p instanceof JSONObject ? (JSONObject) p : new JSONObject(String.valueOf(p));
            List<String> w;
            try {
                w = scripts.save(a.getString("name"), pipe, a.optString("entry", ""), a.optString("description", ""));
            } catch (IllegalArgumentException e) {
                return McpServer.errorResult("not saved:\n" + e.getMessage());
            }
            StringBuilder sb = new StringBuilder("saved script " + a.getString("name") + " (" + pipe.length() + " nodes)");
            for (String s : w) sb.append("\nwarning: ").append(s);
            return text(sb.toString());
        }
        if ("script_list".equals(name)) {
            List<String> running = scripts.running();
            StringBuilder sb = new StringBuilder();
            for (String s : scripts.scriptNames()) {
                String d = "";
                try {
                    d = scripts.load(s).optString("description", "");
                } catch (Exception ignored) {
                }
                sb.append(s).append(running.contains(s) ? "  [running]" : "").append(d.isEmpty() ? "" : "  — " + d).append('\n');
            }
            if (sb.length() == 0) sb.append("no scripts yet\n");
            sb.append("templates: ").append(scripts.templateNames());
            return text(sb.toString());
        }
        if ("script_get".equals(name)) return text(scripts.load(a.getString("name")).toString(2));
        if ("script_delete".equals(name)) return text(scripts.delete(a.getString("name")) ? "deleted" : "no such script");
        if ("script_start".equals(name)) {
            long max = (long) (a.optDouble("max_minutes", 0) * 60000);
            String entry = scripts.start(a.getString("name"), a.optString("entry", ""), max);
            return text("started " + a.getString("name") + " at " + entry + (max > 0 ? ", stops after " + a.optDouble("max_minutes") + " min" : "")
                    + ". Use script_status to watch it."
                    + (ScreenCapture.current == null ? " Note: live capture is off, so image recognition gets about 3 frames per second; the person can turn on 即時畫面 in the app for more." : ""));
        }
        if ("script_stop".equals(name)) {
            String n = a.getString("name");
            if ("all".equals(n)) return text("stopped " + scripts.stopAll() + " script(s)");
            return text(scripts.stop(n) ? "stopping " + n : n + " is not running");
        }
        if ("script_status".equals(name)) {
            String n = a.getString("name");
            Pipeline.Run r = scripts.run(n);
            if (r == null) return text(n + " has not run since the app started");
            long end = r.endedAt > 0 ? r.endedAt : System.currentTimeMillis();
            StringBuilder sb = new StringBuilder(String.format(Locale.US,
                    "%s: %s%s, node %s, %.1f s, %d rounds (%.0f ms avg per round of recognition), %d hits, %d frames",
                    n, r.state, r.result.isEmpty() ? "" : " (" + r.result + ")", r.current, (end - r.startedAt) / 1000.0,
                    r.rounds, r.rounds == 0 ? 0.0 : (double) r.recoMs / r.rounds, r.hits, r.frames));
            for (String l : scripts.log(n, a.optInt("lines", 40))) sb.append('\n').append(l);
            return text(sb.toString());
        }
        if ("recognize".equals(name)) return recognize(a);
        if ("ocr".equals(name)) return ocr(a);
        if ("template_save".equals(name)) return templateSave(a);
        if ("template_list".equals(name)) {
            StringBuilder sb = new StringBuilder();
            for (String s : scripts.templateNames()) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(scripts.templateFile(s).getPath(), o);
                sb.append(s).append("  ").append(o.outWidth).append('x').append(o.outHeight).append('\n');
            }
            return text(sb.length() == 0 ? "no templates" : sb.toString());
        }
        if ("model_list".equals(name)) return modelList();
        if ("model_delete".equals(name)) return text(scripts.deleteModel(a.getString("kind"), a.getString("name")) ? "deleted" : "no such model");
        if ("model_import".equals(name)) return modelImport(a);
        if ("template_delete".equals(name)) return text(scripts.deleteTemplate(a.getString("name")) ? "deleted" : "no such template");
        if ("ai_status".equals(name)) {
            Presence.setAiStatus(a.optString("state", "working"), a.optString("message", ""));
            return text("shown to the person: " + Presence.line());
        }
        if ("call_tool_list".equals(name)) {
            JSONArray all = listTools();
            StringBuilder sb = new StringBuilder("tools on this phone:\n");
            for (int i = 0; i < all.length(); i++) {
                JSONObject t = all.getJSONObject(i);
                String d = t.optString("description", "");
                int dot = d.indexOf(". ");
                if (dot > 0 && dot < 160) d = d.substring(0, dot + 1);
                else if (d.length() > 160) d = d.substring(0, 160) + "...";
                sb.append("- ").append(t.getString("name")).append(": ").append(d).append("\n");
            }
            return text(sb.toString());
        }
        if (TermTools.handles(name)) return TermTools.call(a, PhoneService.instance);
        if (MoreTools.handles(name)) return MoreTools.call(name, a, phone, scripts);
        if (NavTools.handles(name)) return NavTools.call(a, this);
        if (MapTools.handles(name)) return MapTools.call(name, a, this);
        if (AutoFight.handles(name)) return AutoFight.call(name, a, this);
        if (GeminiTools.handles(name)) return GeminiTools.call(name, a, this);
        if (Notes.handles(name)) return Notes.call(a);
        if (SelfTools.handles(name)) return SelfTools.call(name, a, phone, scripts, PhoneService.instance);
        return phone.callTool(name, a);
    }

    private JSONObject modelList() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String kind : new String[]{Nn.DETECT, Nn.CLASSIFY}) {
            for (String n : scripts.modelNames(kind)) {
                sb.append(kind).append('/').append(n).append("  ").append(scripts.modelFile(kind, n).length() / 1024).append(" KB  ");
                try {
                    sb.append(ScriptManager.describe(scripts.model(kind, n)));
                } catch (Exception e) {
                    sb.append("(cannot load: ").append(e.getMessage()).append(')');
                }
                sb.append('\n');
            }
        }
        return text(sb.length() == 0 ? "no models yet (use model_import)" : sb.toString());
    }

    private JSONObject modelImport(JSONObject a) throws Exception {
        String kind = ScriptManager.checkKind(a.getString("kind"));
        String name = ScriptManager.modelName(a.getString("name"));
        String from = a.getString("from").trim();
        byte[] data;
        String src;
        if (from.toLowerCase(java.util.Locale.US).startsWith("https://")) {
            java.io.File tmp = new java.io.File(phone.service().getCacheDir(), "model-download.onnx");
            SelfTools.download(from, tmp);
            data = SelfTools.readAll(tmp);
            tmp.delete();
            src = from;
        } else {
            if (!ShizukuBridge.ready()) return McpServer.errorResult("reading the Download folder needs Shizuku (" + ShizukuBridge.status()
                    + "). Or give an https URL, or have the person press 匯入模型 in the app.");
            java.io.File tmp = new java.io.File(phone.service().getCacheDir(), "model-import.onnx");
            String got = ShizukuBridge.copyDownloadFile(from, tmp);
            if (got.startsWith("error")) return McpServer.errorResult(got);
            data = SelfTools.readAll(tmp);
            tmp.delete();
            src = "Download/" + got;
        }
        long t0 = System.currentTimeMillis();
        String d = scripts.saveModel(kind, name, data);
        return text("saved " + kind + "/" + name + " from " + src + " (" + data.length / 1024 + " KB, checked in "
                + (System.currentTimeMillis() - t0) + " ms): " + d + "\nUse it: {\"recognition\":\"" + (Nn.DETECT.equals(kind) ? "NeuralNetworkDetect" : "NeuralNetworkClassify")
                + "\",\"model\":\"" + name + "\"}");
    }

    private JSONObject recognize(JSONObject a) throws Exception {
        JSONObject node;
        JSONObject pipe = new JSONObject();
        if (a.has("script")) {
            pipe = scripts.load(a.getString("script")).getJSONObject("pipeline");
            node = pipe.optJSONObject(a.optString("node"));
            if (node == null) return McpServer.errorResult("no node " + a.optString("node") + " in " + a.getString("script"));
        } else {
            node = a.optJSONObject("recognition");
            if (node == null) return McpServer.errorResult("give recognition, or script + node");
            if (!node.has("recognition") && node.has("type")) node = new JSONObject().put("recognition", node);
        }
        Pipeline.validate(new JSONObject().put("_test", node).put("_dummy", new JSONObject()), null);
        final Img frame = scripts.screen();
        Pipeline.Device fixed = new Pipeline.Device() {
            @Override
            public Img screen() {
                return frame;
            }

            @Override
            public Img template(String n) throws Exception {
                return scripts.template(n);
            }

            @Override
            public Ocr ocr() throws Exception {
                return scripts.ocr();
            }

            @Override
            public Nn model(String kind, String n) throws Exception {
                return scripts.model(kind, n);
            }

            @Override
            public List<Pipeline.Elem> elements() {
                return scripts.elements();
            }

            @Override
            public JSONObject callTool(String n, JSONObject args) {
                throw new UnsupportedOperationException();
            }
        };
        Pipeline.Run run = new Pipeline.Run(new Pipeline(pipe), fixed, "", 0, "recognize", null);
        Object[] rec = Pipeline.recognitionOf(node);
        long t0 = System.currentTimeMillis();
        Pipeline.Run.Result r = run.recognize((String) rec[0], (JSONObject) rec[1], new HashMap<String, List<Vision.Hit>>(), 0);
        long ms = System.currentTimeMillis() - t0;
        boolean inverse = node.optBoolean("inverse", false);
        StringBuilder sb = new StringBuilder();
        boolean hit = (r.best != null) != inverse;
        sb.append(hit ? "HIT" : "no hit").append(inverse ? " (inverse)" : "").append(" in ").append(ms).append(" ms on a ")
                .append(frame.w).append('x').append(frame.h).append(" frame");
        if (run.lastClassify != null && r.best == null) sb.append("\nthe model saw: ").append(run.lastClassify);
        if (r.best != null) sb.append("\nchosen: ").append(r.best).append(" center (").append(r.best.cx()).append(',').append(r.best.cy()).append(')');
        int i = 0;
        for (Vision.Hit h : r.all) {
            if (i++ >= 30) {
                sb.append("\n...");
                break;
            }
            sb.append("\n  ").append(h);
        }
        JSONObject res = text(sb.toString());
        if (a.optBoolean("show", false)) {
            Bitmap b = PhoneTools.toBitmap(frame).copy(Bitmap.Config.ARGB_8888, true);
            Canvas c = new Canvas(b);
            Paint p = new Paint();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(3, frame.w / 200f));
            for (Vision.Hit h : r.all) {
                p.setColor(h == r.best ? Color.RED : Color.YELLOW);
                c.drawRect(h.x, h.y, h.x + h.w, h.y + h.h, p);
            }
            int[] roi = Pipeline.intArray(((JSONObject) rec[1]).opt("roi"));
            if (roi != null && roi.length == 4) {
                int[] cr = frame.clampRect(roi);
                p.setColor(Color.CYAN);
                c.drawRect(cr[0], cr[1], cr[0] + cr[2], cr[1] + cr[3], p);
            }
            JSONObject shot = phone.encodeShot(b, new Point(frame.w, frame.h), 1280, 70, "red = chosen, yellow = other results, cyan = roi");
            JSONArray cont = res.getJSONArray("content");
            JSONArray sc = shot.getJSONArray("content");
            for (int k = 0; k < sc.length(); k++) cont.put(sc.get(k));
        }
        return res;
    }

    private JSONObject ocr(JSONObject a) throws Exception {
        Img frame = scripts.screen();
        int[] roi = frame.clampRect(Pipeline.intArray(a.opt("roi")));
        Img area = frame.crop(roi);
        Ocr o = scripts.ocr();
        long t0 = System.currentTimeMillis();
        List<Ocr.Text> texts;
        if (a.optBoolean("only_rec", false)) {
            texts = new java.util.ArrayList<Ocr.Text>();
            texts.add(o.readLine(area));
        } else texts = o.read(area);
        long ms = System.currentTimeMillis() - t0;
        StringBuilder sb = new StringBuilder(texts.size() + " text line(s) in " + ms + " ms (region " + roi[0] + "," + roi[1] + "," + roi[2] + "," + roi[3] + "):");
        for (Ocr.Text t : texts) {
            int x = roi[0] + t.x, y = roi[1] + t.y;
            sb.append(String.format(Locale.US, "\n\"%s\"  box [%d,%d,%d,%d]  center (%d,%d)  conf %.2f",
                    t.text, x, y, t.w, t.h, x + t.w / 2, y + t.h / 2, t.score));
        }
        return text(sb.toString());
    }

    private JSONObject templateSave(JSONObject a) throws Exception {
        String n = ScriptManager.checkName(a.getString("name"));
        Bitmap b;
        if (a.has("image_base64")) {
            byte[] data = Base64.decode(a.getString("image_base64"), Base64.DEFAULT);
            b = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (b == null) return McpServer.errorResult("image_base64 is not a PNG or JPEG");
        } else {
            int[] roi = Pipeline.intArray(a.opt("roi"));
            if (roi == null || roi.length != 4) return McpServer.errorResult("give roi [x, y, w, h] or image_base64");
            Img crop = scripts.screen().crop(roi);
            b = PhoneTools.toBitmap(crop);
        }
        if (b.getWidth() * b.getHeight() > 1000 * 1000) return McpServer.errorResult("template too big; crop a smaller region");
        scripts.saveTemplate(n, b);
        JSONObject shot = phone.encodeShot(b.copy(Bitmap.Config.ARGB_8888, false), new Point(b.getWidth(), b.getHeight()), 800, 90,
                "saved template " + n + " (" + b.getWidth() + "x" + b.getHeight() + ")");
        return shot;
    }
}
