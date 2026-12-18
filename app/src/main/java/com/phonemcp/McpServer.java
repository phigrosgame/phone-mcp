package com.phonemcp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A small MCP server over the Streamable HTTP transport (protocol revisions
 * 2024-11-05 to 2025-11-25). Each POST to /mcp carries one JSON-RPC message;
 * requests get one JSON reply (Content-Type: application/json), notifications
 * get 202. No SSE stream, so GET and DELETE answer 405.
 *
 * Plain Java + org.json only, so it can also be run and tested on a desktop JVM.
 */
public class McpServer {

    /** What the server exposes. */
    public interface Backend {
        JSONArray listTools() throws JSONException;

        /** Returns an MCP CallToolResult object ({content:[...], isError}). */
        JSONObject callTool(String name, JSONObject args) throws Exception;
    }

    public interface Logger {
        void log(String line);
    }

    static final String[] SUPPORTED_VERSIONS = {"2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"};
    static final String SERVER_NAME = "phone-mcp";
    static final String SERVER_VERSION = "1.0.0";
    private static final int MAX_BODY = 4 * 1024 * 1024;

    private final int port;
    private final String token;
    private final Backend backend;
    private final Logger logger;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private volatile ServerSocket serverSocket;
    private volatile boolean running;
    private static final ThreadLocal<Integer> LAST_STATUS = new ThreadLocal<Integer>();

    public McpServer(int port, String token, Backend backend, Logger logger) {
        this.port = port;
        this.token = token;
        this.backend = backend;
        this.logger = logger;
    }

    public static String newToken() {
        byte[] b = new byte[18];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x));
        return sb.toString();
    }

    public synchronized void start() throws IOException {
        if (running) return;
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port));
        serverSocket = ss;
        running = true;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "mcp-accept");
        t.setDaemon(true);
        t.start();
        log("MCP server listening on port " + port);
    }

    public synchronized void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        serverSocket = null;
        log("MCP server stopped");
    }

    public boolean isRunning() {
        return running;
    }

    private void log(String s) {
        if (logger != null) logger.log(s);
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = serverSocket.accept();
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        handle(s);
                    }
                });
            } catch (IOException e) {
                if (running) log("accept error: " + e);
            }
        }
    }

    // ---------------------------------------------------------------- HTTP

    private static final class Request {
        String method;
        String path;
        Map<String, String> query = new HashMap<String, String>();
        Map<String, String> headers = new HashMap<String, String>(); // lower-case names
        byte[] body = new byte[0];
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            Request req = readRequest(in);
            if (req == null) {
                s.close();
                return;
            }
            long t0 = System.currentTimeMillis();
            LAST_STATUS.set(0);
            String rpc = "";
            if (req.body.length > 0 && req.body.length < 100000) {
                try {
                    rpc = " " + new JSONObject(new String(req.body, StandardCharsets.UTF_8)).optString("method", "");
                } catch (JSONException ignored) {
                }
            }
            route(req, out);
            out.flush();
            // Path only: the query string may hold the token, so it is never logged.
            log(req.method + " " + req.path + rpc + " -> " + LAST_STATUS.get()
                    + " (" + (System.currentTimeMillis() - t0) + " ms)");
        } catch (Exception e) {
            log("connection error: " + e);
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("header line too long");
        }
        if (c == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private static byte[] readExact(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) throw new IOException("unexpected end of body");
            off += r;
        }
        return buf;
    }

    private Request readRequest(InputStream in) throws IOException {
        String line = readLine(in);
        if (line == null || line.isEmpty()) return null;
        String[] parts = line.split(" ");
        if (parts.length < 2) return null;
        Request r = new Request();
        r.method = parts[0].toUpperCase(Locale.US);
        String target = parts[1];
        int q = target.indexOf('?');
        r.path = q >= 0 ? target.substring(0, q) : target;
        if (q >= 0) {
            for (String kv : target.substring(q + 1).split("&")) {
                int e = kv.indexOf('=');
                String k = e >= 0 ? kv.substring(0, e) : kv;
                String v = e >= 0 ? kv.substring(e + 1) : "";
                r.query.put(URLDecoder.decode(k, "UTF-8"), URLDecoder.decode(v, "UTF-8"));
            }
        }
        String h;
        while ((h = readLine(in)) != null && !h.isEmpty()) {
            int c = h.indexOf(':');
            if (c > 0) r.headers.put(h.substring(0, c).trim().toLowerCase(Locale.US), h.substring(c + 1).trim());
        }
        String te = r.headers.get("transfer-encoding");
        if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) break;
                int semi = sizeLine.indexOf(';');
                int size = Integer.parseInt((semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim(), 16);
                if (size == 0) {
                    String trailer;
                    while ((trailer = readLine(in)) != null && !trailer.isEmpty()) { /* skip */ }
                    break;
                }
                if (body.size() + size > MAX_BODY) throw new IOException("body too large");
                body.write(readExact(in, size));
                readLine(in);
            }
            r.body = body.toByteArray();
        } else {
            String cl = r.headers.get("content-length");
            if (cl != null) {
                int n = Integer.parseInt(cl.trim());
                if (n > MAX_BODY) throw new IOException("body too large");
                r.body = readExact(in, n);
            }
        }
        return r;
    }

    private static void send(OutputStream out, int status, String reason, String contentType,
                             byte[] body, Map<String, String> extra) throws IOException {
        LAST_STATUS.set(status);
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        if (contentType != null) sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(body == null ? 0 : body.length).append("\r\n");
        sb.append("Cache-Control: no-store\r\n");
        sb.append("Connection: close\r\n");
        if (extra != null) {
            for (Map.Entry<String, String> e : extra.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        if (body != null) out.write(body);
    }

    private static void sendJson(OutputStream out, int status, String reason, JSONObject json,
                                 Map<String, String> extra) throws IOException {
        send(out, status, reason, "application/json; charset=utf-8",
                json.toString().getBytes(StandardCharsets.UTF_8), extra);
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private boolean authorized(Request r) {
        String auth = r.headers.get("authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            if (constantTimeEquals(auth.substring(7).trim(), token)) return true;
        }
        // For clients that cannot send headers (e.g. a claude.ai custom connector): /mcp?token=...
        return constantTimeEquals(r.query.get("token"), token);
    }

    private void route(Request r, OutputStream out) throws IOException {
        if (!"/mcp".equals(r.path) && !"/mcp/".equals(r.path)) {
            if ("/".equals(r.path) && "GET".equals(r.method)) {
                send(out, 200, "OK", "text/plain; charset=utf-8",
                        "Phone MCP server is running. MCP endpoint: /mcp\n".getBytes(StandardCharsets.UTF_8), null);
            } else {
                send(out, 404, "Not Found", "text/plain", "not found".getBytes(StandardCharsets.UTF_8), null);
            }
            return;
        }
        if ("OPTIONS".equals(r.method)) {
            Map<String, String> h = new HashMap<String, String>();
            h.put("Allow", "POST, OPTIONS");
            send(out, 204, "No Content", null, null, h);
            return;
        }
        // The token is the protection for every MCP call (also against DNS-rebinding from web pages,
        // which cannot know it).
        if (!authorized(r)) {
            log("rejected request without a valid token from client");
            sendJson(out, 401, "Unauthorized", errorObj(null, -32001, "Missing or wrong token. Send 'Authorization: Bearer <token>' or add ?token=<token> to the URL."), null);
            return;
        }
        if (!"POST".equals(r.method)) {
            Map<String, String> h = new HashMap<String, String>();
            h.put("Allow", "POST");
            send(out, 405, "Method Not Allowed", "text/plain", "Use POST".getBytes(StandardCharsets.UTF_8), h);
            return;
        }

        JSONObject msg;
        try {
            msg = new JSONObject(new String(r.body, StandardCharsets.UTF_8));
        } catch (JSONException e) {
            sendJson(out, 400, "Bad Request", errorObj(null, -32700, "Parse error: body must be one JSON-RPC object"), null);
            return;
        }

        String method = msg.optString("method", null);
        boolean isRequest = msg.has("id") && method != null;
        if (method == null) {
            // A JSON-RPC response from the client (we never send requests, so just accept it).
            send(out, 202, "Accepted", null, null, null);
            return;
        }
        if (!isRequest) {
            // Notification (notifications/initialized, notifications/cancelled, ...)
            send(out, 202, "Accepted", null, null, null);
            return;
        }

        Object id = msg.opt("id");
        String headerVersion = r.headers.get("mcp-protocol-version");
        if (!"initialize".equals(method) && headerVersion != null && !isSupported(headerVersion)) {
            // A client using a newer, initialize-less revision. Answer with a plain (non -32022)
            // error so that it falls back to the initialize handshake.
            sendJson(out, 400, "Bad Request", errorObj(id, -32600,
                    "This server uses the initialize handshake; supported protocol versions: "
                            + join(SUPPORTED_VERSIONS)), null);
            return;
        }

        Map<String, String> extra = new HashMap<String, String>();
        JSONObject reply;
        try {
            JSONObject params = msg.optJSONObject("params");
            if (params == null) params = new JSONObject();
            if ("initialize".equals(method)) {
                reply = resultObj(id, initializeResult(params));
                extra.put("Mcp-Session-Id", newToken());
            } else if ("ping".equals(method)) {
                reply = resultObj(id, new JSONObject());
            } else if ("tools/list".equals(method)) {
                JSONArray tl = backend.listTools();
                tl.put(new JSONObject().put("name", "call_tool")
                        .put("description", "Run any tool of this phone by name, including tools added in a newer app version that your tool list does not show yet. "
                                + "Same rules as calling it directly. Example: {\"name\": \"speed_test\", \"args\": {\"backend\": \"cpu\"}}. "
                                + "Call with name \"list\" to see every tool the app has now.")
                        .put("inputSchema", new JSONObject().put("type", "object")
                                .put("properties", new JSONObject()
                                        .put("name", new JSONObject().put("type", "string").put("description", "tool name, or list"))
                                        .put("args", new JSONObject().put("type", "object").put("description", "the tool's arguments")))
                                .put("required", new JSONArray().put("name"))));
                reply = resultObj(id, new JSONObject().put("tools", tl));
            } else if ("tools/call".equals(method)) {
                String name = params.optString("name", "");
                JSONObject args = params.optJSONObject("arguments");
                if (args == null) args = new JSONObject();
                // call_tool {name, args} (and the older self_test {tool, args}) reach any tool by name, so an AI whose
                // tool list is out of date after an update can still use the new tools. Same checks as a direct call.
                String[] nm = {name};
                args = unwrap(nm, args);
                name = nm[0];
                long t0 = System.currentTimeMillis();
                JSONObject result;
                try {
                    String wakeErr = Presence.blocked(name) ? null : wakeBefore(name);
                    if (Presence.blocked(name)) {
                        result = errorResult(Presence.pausedMessage());
                    } else if (wakeErr != null) {
                        result = errorResult(wakeErr);
                    } else {
                        Presence.begin(name, args);
                        boolean ok = false;
                        try {
                            result = backend.callTool(name, args);
                            ok = !result.optBoolean("isError");
                        } finally {
                            Presence.end(name, args, ok);
                        }
                        Presence.decorate(result);
                    }
                } catch (UnknownToolException e) {
                    sendJson(out, 200, "OK", errorObj(id, -32602, "Unknown tool: " + name), null);
                    return;
                } catch (Exception e) {
                    result = errorResult(e.getMessage() == null ? e.toString() : e.getMessage());
                }
                log("tool " + name + " " + (result.optBoolean("isError") ? "FAILED" : "ok")
                        + " (" + (System.currentTimeMillis() - t0) + " ms)");
                reply = resultObj(id, result);
            } else if ("resources/list".equals(method)) {
                reply = resultObj(id, new JSONObject().put("resources", new JSONArray()));
            } else if ("prompts/list".equals(method)) {
                reply = resultObj(id, new JSONObject().put("prompts", new JSONArray()));
            } else {
                reply = errorObj(id, -32601, "Method not found: " + method);
            }
        } catch (JSONException e) {
            reply = errorObj(id, -32603, "Internal error: " + e.getMessage());
        }
        sendJson(out, 200, "OK", reply, extra);
    }

    private static boolean isSupported(String v) {
        for (String s : SUPPORTED_VERSIONS) if (s.equals(v)) return true;
        return false;
    }

    private static String join(String[] a) {
        StringBuilder sb = new StringBuilder();
        for (String s : a) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(s);
        }
        return sb.toString();
    }

    private JSONObject initializeResult(JSONObject params) throws JSONException {
        String requested = params.optString("protocolVersion", SUPPORTED_VERSIONS[0]);
        String version = isSupported(requested) ? requested : SUPPORTED_VERSIONS[0];
        JSONObject caps = new JSONObject().put("tools", new JSONObject().put("listChanged", false));
        return new JSONObject()
                .put("protocolVersion", version)
                .put("capabilities", caps)
                .put("serverInfo", new JSONObject().put("name", SERVER_NAME).put("version", SERVER_VERSION))
                .put("instructions", Notes.instructions(PhoneService.instance));
    }

    // ------------------------------------------------------------- helpers

    public static class UnknownToolException extends Exception {
        public UnknownToolException(String name) {
            super(name);
        }
    }

    static JSONObject resultObj(Object id, JSONObject result) throws JSONException {
        return new JSONObject().put("jsonrpc", "2.0").put("id", id == null ? JSONObject.NULL : id).put("result", result);
    }

    static JSONObject errorObj(Object id, int code, String message) {
        try {
            JSONObject o = new JSONObject().put("jsonrpc", "2.0")
                    .put("error", new JSONObject().put("code", code).put("message", message));
            if (id != null) o.put("id", id);
            return o;
        } catch (JSONException e) {
            throw new RuntimeException(e);
        }
    }

    public static JSONObject textResult(String text) throws JSONException {
        return new JSONObject().put("content",
                new JSONArray().put(new JSONObject().put("type", "text").put("text", text)));
    }

    /** Turns call_tool {name, args} / self_test {tool, args} into the inner call. name[0] is updated. */
    JSONObject unwrap(String[] name, JSONObject args) throws JSONException {
        String inner = null;
        Object ao = null;
        if ("call_tool".equals(name[0])) {
            inner = args.optString("name", "");
            ao = args.opt("args");
        } else if ("self_test".equals(name[0]) && args.has("tool")) {
            inner = args.optString("tool", "");
            ao = args.opt("args");
            if (ao == null) {
                JSONObject rest = new JSONObject(args.toString());
                rest.remove("tool");
                ao = rest;
            }
        }
        if (inner == null) return args;
        if (inner.isEmpty() || "call_tool".equals(inner)) throw new JSONException("call_tool needs the name of another tool");
        JSONObject a;
        if (ao instanceof JSONObject) a = (JSONObject) ao;
        else if (ao instanceof String && ((String) ao).trim().startsWith("{")) a = new JSONObject((String) ao);
        else a = new JSONObject();
        if ("list".equals(inner)) {
            name[0] = "call_tool_list";
            return a;
        }
        name[0] = inner;
        return a;
    }

    public static JSONObject errorResult(String text) {
        try {
            return textResult(text).put("isError", true);
        } catch (JSONException e) {
            throw new RuntimeException(e);
        }
    }

    /** Wakes the screen before a screen tool when it is off; returns an error text if the tool should not run. */
    private static String wakeBefore(String tool) {
        PhoneService svc = PhoneService.instance;
        if (svc == null) return null;
        try {
            return Waker.before(svc, tool);
        } catch (RuntimeException e) {
            return null;
        }
    }

}
