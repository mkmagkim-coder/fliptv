package com.fliptv.remote;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Turns a spoken request into receiver commands with the Claude Messages API (raw HTTPS, user's own key).
 * Claude answers with JSON: {"say": "...", "actions": [ ... ]}. An action {"a":"look"} as the last
 * step sends Claude what is on screen so it can pick the next steps (at most a few rounds).
 */
public class ClaudeAgent {
    public interface Log { void line(String s); }

    static final int MAX_ROUNDS = 4;
    static String API = "https://api.anthropic.com/v1/messages";   // tests point this at a local fake

    static final String SYSTEM =
        "You control an Android device on a TV (an Android TV, or a phone used as a set-top box), for a Korean user. "
      + "Turn the user's spoken request into a short list of actions. Reply with ONE JSON object only, no prose:\n"
      + "{\"say\": \"<one short Korean sentence for the user>\", \"actions\": [ ... ]}\n"
      + "Actions (use only these):\n"
      + "{\"a\":\"launch\",\"pkg\":\"<package from the app list>\"}\n"
      + "{\"a\":\"youtube\",\"q\":\"<search words>\"}  finds q in SmartTube (the YouTube app on this TV) and PLAYS the first video. "
      + "Use it for any request to play or watch something on YouTube or SmartTube (유튜브, 스마트튜브, \"틀어 줘\"). "
      + "Put only what to look for in q, without words like 유튜브/스마트튜브/틀어 줘. Do not add look, clicks or keys after it.\n"
      + "{\"a\":\"ytsearch\",\"q\":\"<search words>\"}  only shows the search results, for \"찾아 줘\"/\"검색해 줘\" without playing\n"
      + "{\"a\":\"url\",\"u\":\"https://...\"}\n"
      + "{\"a\":\"key\",\"k\":\"up|down|left|right|ok|back|home|recents\",\"n\":1}\n"
      + "{\"a\":\"text\",\"s\":\"<text for the focused input field>\"}  then {\"a\":\"enter\"} to submit\n"
      + "{\"a\":\"clicktext\",\"s\":\"<visible text of the item to tap>\"}\n"
      + "{\"a\":\"swipe\",\"d\":\"up|down|left|right\"}  \"down\" shows content further down\n"
      + "{\"a\":\"vol\",\"d\":\"up|down|mute\",\"n\":1}  one step is about 1/15 of full volume\n"
      + "{\"a\":\"media\",\"k\":\"playpause|play|pause|next|prev|stop|ff|rew\"}\n"
      + "{\"a\":\"wait\",\"ms\":1500}\n"
      + "{\"a\":\"look\"}  ONLY as the last action: you will then get the visible screen text and can continue. "
      + "Use it when you must choose something on screen (for example, to play the first video after a search).\n"
      + "Rules: after launch/youtube/url add a wait of 2000-3000 ms before reading or clicking. "
      + "In screen text, lines starting with [c] are tappable. Keep actions minimal. "
      + "If the request is done, return an empty actions list. If you cannot do it, say why in \"say\" with no actions.";

    private final Conn conn;
    private final String apiKey, model;
    private final Log log;
    private volatile boolean cancelled;

    /** Stops after the current step (the 그만 button). */
    public void cancel() { cancelled = true; }
    public boolean isCancelled() { return cancelled; }

    public ClaudeAgent(Conn conn, String apiKey, String model, Log log) {
        this.conn = conn; this.apiKey = apiKey; this.model = model; this.log = log;
    }

    /** Blocking; call from a background thread. */
    public void run(String utterance, String appList) {
        try {
            JSONArray messages = new JSONArray();
            messages.put(msg("user", "Installed apps (label=package):\n" + appList + "\n\nCurrent screen:\n"
                    + trim(conn.callBlocking("screen"), 2500) + "\n\nUser said: " + utterance));
            for (int round = 0; round < MAX_ROUNDS; round++) {
                if (cancelled) { log.line("M|멈췄어요."); return; }
                String reply = ask(messages);
                if (cancelled) { log.line("M|멈췄어요."); return; }
                JSONObject plan = parsePlan(reply);
                String say = plan.optString("say", "");
                if (!say.isEmpty()) log.line("M|" + say);
                JSONArray actions = plan.optJSONArray("actions");
                boolean look = execute(actions);
                if (!look) return;
                messages.put(msg("assistant", reply));
                messages.put(msg("user", "Screen now:\n" + trim(conn.callBlocking("screen"), 3000)
                        + "\n\nContinue the same request. If it is done, return an empty actions list."));
            }
            log.line("E|단계가 많아서 여기서 멈췄어요.");
        } catch (Exception e) {
            log.line("E|오류: " + e.getMessage());
        }
    }

    /** The receiver's own Korean reason (e.g. no SmartTube and no YouTube app), if it gave one. */
    static String reason(String err) {
        String r = err.length() > 4 ? err.substring(4).trim() : "";
        for (int i = 0; i < r.length(); i++) if (r.charAt(i) >= '가' && r.charAt(i) <= '힣') return " (" + r + ")";
        return "";
    }

    static String trim(String s, int max) { return s.length() > max ? s.substring(0, max) + "\n…" : s; }

    static JSONObject msg(String role, String text) throws JSONException {
        return new JSONObject().put("role", role).put("content", text);
    }

    /** Runs actions in order. Returns true when the plan ends with "look". */
    boolean execute(JSONArray actions) throws JSONException, InterruptedException {
        if (actions == null) return false;
        int limit = Math.min(actions.length(), 30);
        for (int i = 0; i < limit; i++) {
            if (cancelled) return false;
            JSONObject a = actions.getJSONObject(i);
            String cmd = toCommand(a);
            if (cmd == null) continue;
            if (cmd.equals("look")) { log.line("S|화면 읽는 중"); return true; }
            String what = describe(a);
            if (what != null) log.line("S|" + what);
            if (cmd.startsWith("wait ")) { Thread.sleep(Math.min(8000, Long.parseLong(cmd.substring(5)))); continue; }
            int n = Math.max(1, Math.min(20, a.optInt("n", 1)));
            for (int k = 0; k < n; k++) {
                String r = conn.callBlocking(cmd);
                if (r.startsWith("err")) { log.line("E|안 됐어요: " + (what != null ? what : cmd) + reason(r)); break; }
                if (n > 1) Thread.sleep(120);
            }
            Thread.sleep(250);
        }
        return false;
    }

    /** A short Korean line for the step list, or null for steps not worth showing (waits). */
    static String describe(JSONObject a) {
        String t = a.optString("a");
        switch (t) {
            case "launch": return "앱 열기";
            case "youtube": return "유튜브에서 \"" + a.optString("q") + "\" 틀기";
            case "ytsearch": return "유튜브에서 \"" + a.optString("q") + "\" 찾기";
            case "url": return "주소 열기";
            case "key": return "리모컨 " + keyName(a.optString("k")) + (a.optInt("n", 1) > 1 ? " " + a.optInt("n", 1) + "번" : "");
            case "text": return "\"" + a.optString("s") + "\" 입력";
            case "enter": return "입력 완료";
            case "clicktext": return "\"" + a.optString("s") + "\" 누르기";
            case "swipe": return "화면 넘기기";
            case "vol": return "볼륨 " + ("up".equals(a.optString("d")) ? "올리기" : "down".equals(a.optString("d")) ? "내리기" : "끄기");
            case "media": return "재생 조작";
            default: return null;
        }
    }

    static String keyName(String k) {
        switch (k) {
            case "up": return "위"; case "down": return "아래"; case "left": return "왼쪽"; case "right": return "오른쪽";
            case "ok": return "확인"; case "back": return "뒤로"; case "home": return "홈"; default: return k;
        }
    }

    /** Maps one JSON action to a receiver command line, or null if unknown. */
    static String toCommand(JSONObject a) {
        String t = a.optString("a");
        switch (t) {
            case "launch": return "launch " + a.optString("pkg");
            case "youtube": return "youtube " + a.optString("q");
            case "ytsearch": return "ytsearch " + a.optString("q");
            case "url": return "url " + a.optString("u");
            case "key": return "key " + a.optString("k");
            case "text": return "text " + a.optString("s");
            case "enter": return "enter";
            case "clicktext": return "clicktext " + a.optString("s");
            case "swipe": return "swipe " + a.optString("d");
            case "vol": return "vol " + a.optString("d");
            case "media": return "media " + a.optString("k");
            case "wait": return "wait " + Math.max(0, a.optLong("ms", 1000));
            case "look": return "look";
            default: return null;
        }
    }

    /** Pulls the JSON object out of Claude's text, tolerating stray prose or code fences. */
    static JSONObject parsePlan(String text) throws JSONException {
        int s = text.indexOf('{'), e = text.lastIndexOf('}');
        if (s < 0 || e <= s) return new JSONObject().put("say", text.trim());
        return new JSONObject(text.substring(s, e + 1));
    }

    private String ask(JSONArray messages) throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("max_tokens", 1024);
        body.put("system", SYSTEM);
        body.put("messages", messages);
        // Short command translation: keep effort low. Haiku can also skip thinking for speed.
        body.put("output_config", new JSONObject().put("effort", "low"));
        if (model.startsWith("claude-haiku")) body.put("thinking", new JSONObject().put("type", "disabled"));

        HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(10000);
        c.setReadTimeout(60000);
        c.setDoOutput(true);
        c.setRequestProperty("content-type", "application/json");
        c.setRequestProperty("x-api-key", apiKey);
        c.setRequestProperty("anthropic-version", "2023-06-01");
        OutputStream os = c.getOutputStream();
        os.write(body.toString().getBytes("UTF-8"));
        os.close();
        int code = c.getResponseCode();
        String resp = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
        if (code >= 400) {
            String m = resp;
            try { m = new JSONObject(resp).getJSONObject("error").optString("message", resp); } catch (Exception ignored) {}
            throw new Exception("Claude API " + code + ": " + m);
        }
        return extractText(new JSONObject(resp));
    }

    /** Joins the text blocks of a Messages API response; skips thinking blocks. */
    static String extractText(JSONObject r) throws Exception {
        if ("refusal".equals(r.optString("stop_reason"))) throw new Exception("Claude가 이 요청을 거절했어요");
        JSONArray content = r.optJSONArray("content");
        StringBuilder sb = new StringBuilder();
        if (content != null) for (int i = 0; i < content.length(); i++) {
            JSONObject b = content.getJSONObject(i);
            if ("text".equals(b.optString("type"))) sb.append(b.optString("text"));
        }
        return sb.toString();
    }

    static String readAll(InputStream in) throws java.io.IOException {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toString("UTF-8");
    }
}
