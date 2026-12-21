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

    static final String SYSTEM =
        "You control an Android phone (a Galaxy Z Flip5) used as a TV set-top box, for a Korean user. "
      + "Turn the user's spoken request into a short list of actions. Reply with ONE JSON object only, no prose:\n"
      + "{\"say\": \"<one short Korean sentence for the user>\", \"actions\": [ ... ]}\n"
      + "Actions (use only these):\n"
      + "{\"a\":\"launch\",\"pkg\":\"<package from the app list>\"}\n"
      + "{\"a\":\"youtube\",\"q\":\"<search words>\"}  opens YouTube search results for q\n"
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
                String reply = ask(messages);
                JSONObject plan = parsePlan(reply);
                String say = plan.optString("say", "");
                if (!say.isEmpty()) log.line("Claude: " + say);
                JSONArray actions = plan.optJSONArray("actions");
                boolean look = execute(actions);
                if (!look) return;
                messages.put(msg("assistant", reply));
                messages.put(msg("user", "Screen now:\n" + trim(conn.callBlocking("screen"), 3000)
                        + "\n\nContinue the same request. If it is done, return an empty actions list."));
            }
            log.line("단계가 많아서 여기서 멈췄어요.");
        } catch (Exception e) {
            log.line("오류: " + e.getMessage());
        }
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
            JSONObject a = actions.getJSONObject(i);
            String cmd = toCommand(a);
            if (cmd == null) continue;
            if (cmd.equals("look")) return true;
            if (cmd.startsWith("wait ")) { Thread.sleep(Math.min(8000, Long.parseLong(cmd.substring(5)))); continue; }
            int n = Math.max(1, Math.min(20, a.optInt("n", 1)));
            for (int k = 0; k < n; k++) {
                String r = conn.callBlocking(cmd);
                if (r.startsWith("err")) { log.line("  " + cmd + " → " + r); break; }
                if (n > 1) Thread.sleep(120);
            }
            Thread.sleep(250);
        }
        return false;
    }

    /** Maps one JSON action to a receiver command line, or null if unknown. */
    static String toCommand(JSONObject a) {
        String t = a.optString("a");
        switch (t) {
            case "launch": return "launch " + a.optString("pkg");
            case "youtube": return "youtube " + a.optString("q");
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

        HttpURLConnection c = (HttpURLConnection) new URL("https://api.anthropic.com/v1/messages").openConnection();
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
