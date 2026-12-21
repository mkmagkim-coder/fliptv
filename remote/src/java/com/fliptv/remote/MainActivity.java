package com.fliptv.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class MainActivity extends Activity implements Conn.Listener {
    static final int REQ_VOICE = 1;
    static final String DEFAULT_MODEL = "claude-haiku-5-5";
    static final int BG = Color.rgb(14, 20, 40), CARD = Color.rgb(30, 40, 72), ACCENT = Color.rgb(255, 193, 7);

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Conn conn;
    private SharedPreferences prefs;
    private TextView status, log;
    private LinearLayout appRow;
    private String appList = "";          // "label=pkg" lines for Claude
    private volatile boolean agentBusy;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("remote", MODE_PRIVATE);
        conn = new Conn(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        setContentView(buildUi());
        String host = prefs.getString("host", "");
        if (!host.isEmpty()) { conn.setHost(host); loadApps(); } else discover();
    }

    // ------------------------------------------------------------------ UI
    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), dp(12), dp(14), dp(20));
        scroll.addView(col);

        // status row
        LinearLayout top = row();
        status = new TextView(this);
        status.setTextColor(Color.rgb(200, 210, 240));
        status.setTextSize(13);
        status.setText("연결 준비 중…");
        top.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        top.addView(small("찾기", new View.OnClickListener() { public void onClick(View v) { discover(); } }));
        top.addView(small("설정", new View.OnClickListener() { public void onClick(View v) { settings(); } }));
        col.addView(top);

        // voice
        Button mic = bigButton("🎤  말로 조작하기", ACCENT, Color.BLACK);
        mic.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { haptic(v); listen(); } });
        col.addView(mic, lp(-1, 64, 10));
        log = new TextView(this);
        log.setTextColor(Color.rgb(170, 185, 225));
        log.setTextSize(13);
        log.setPadding(dp(4), dp(6), dp(4), dp(2));
        log.setText("예: \"유튜브에서 침착맨 최신 영상 틀어\", \"볼륨 3칸 올려\"");
        col.addView(log);

        // d-pad
        GridLayout pad = new GridLayout(this);
        pad.setColumnCount(3);
        pad.setRowCount(3);
        String[][] cells = {{"", "▲", ""}, {"◀", "OK", "▶"}, {"", "▼", ""}};
        String[][] cmds = {{null, "key up", null}, {"key left", "key ok", "key right"}, {null, "key down", null}};
        int cell = dp(76);
        for (int r = 0; r < 3; r++) for (int c = 0; c < 3; c++) {
            View v;
            if (cmds[r][c] == null) v = new View(this);
            else {
                Button btn = keyButton(cells[r][c], cmds[r][c], true);
                if (r == 1 && c == 1) round(btn, ACCENT, 38); else round(btn, CARD, 38);
                if (r == 1 && c == 1) btn.setTextColor(Color.BLACK);
                v = btn;
            }
            GridLayout.LayoutParams g = new GridLayout.LayoutParams(GridLayout.spec(r), GridLayout.spec(c));
            g.width = cell; g.height = cell; g.setMargins(dp(3), dp(3), dp(3), dp(3));
            pad.addView(v, g);
        }
        LinearLayout padWrap = row();
        padWrap.setGravity(Gravity.CENTER);
        padWrap.addView(pad);
        col.addView(padWrap, lp(-1, -2, 14));

        LinearLayout nav = row();
        nav.addView(keyButton("↩ 뒤로", "key back", false), weight());
        nav.addView(keyButton("⌂ 홈", "key home", false), weight());
        nav.addView(keyButton("▤ 최근 앱", "key recents", false), weight());
        col.addView(nav, lp(-1, 52, 10));

        LinearLayout media = row();
        media.addView(keyButton("🔉", "vol down", true), weight());
        media.addView(keyButton("🔊", "vol up", true), weight());
        media.addView(keyButton("🔇", "vol mute", false), weight());
        media.addView(keyButton("⏪", "media rew", false), weight());
        media.addView(keyButton("⏯", "media playpause", false), weight());
        media.addView(keyButton("⏩", "media ff", false), weight());
        col.addView(media, lp(-1, 52, 6));

        // touchpad
        TextView padLabel = label("터치패드: 밀어서 커서 이동 · 톡 눌러 클릭 · 길게 눌러 길게 클릭 · 두 손가락으로 스크롤");
        col.addView(padLabel, lp(-1, -2, 14));
        Touchpad tp = new Touchpad(this, conn);
        round(tp, CARD, 18);
        col.addView(tp, lp(-1, 210, 4));
        LinearLayout swipes = row();
        swipes.addView(keyButton("화면 ⇧", "swipe up", false), weight());
        swipes.addView(keyButton("화면 ⇩", "swipe down", false), weight());
        swipes.addView(keyButton("커서 가운데", "cursor", false), weight());
        col.addView(swipes, lp(-1, 48, 6));

        // keyboard
        col.addView(label("글자 입력 (TV에서 입력칸을 먼저 고르세요)"), lp(-1, -2, 14));
        LinearLayout kb = row();
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(Color.rgb(120, 130, 170));
        input.setHint("보낼 글자");
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int id, KeyEvent e) {
                sendText(input, true); return true;
            }});
        kb.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        kb.addView(small("보내기", new View.OnClickListener() { public void onClick(View v) { sendText(input, false); } }));
        kb.addView(small("⌫", new View.OnClickListener() { public void onClick(View v) { haptic(v); conn.send("backspace"); } }));
        kb.addView(small("⏎", new View.OnClickListener() { public void onClick(View v) { haptic(v); conn.send("enter"); } }));
        col.addView(kb);

        // apps
        col.addView(label("앱 바로가기"), lp(-1, -2, 14));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        appRow = row();
        hs.addView(appRow);
        col.addView(hs, lp(-1, 52, 4));
        return scroll;
    }

    private LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private LinearLayout.LayoutParams weight() { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1); p.setMargins(dp(3), 0, dp(3), 0); return p; }
    private LinearLayout.LayoutParams lp(int w, int hDp, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, hDp < 0 ? hDp : dp(hDp));
        p.topMargin = dp(topDp); return p;
    }

    private TextView label(String t) {
        TextView v = new TextView(this);
        v.setText(t); v.setTextColor(Color.rgb(150, 165, 205)); v.setTextSize(12);
        return v;
    }

    private void round(View v, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(radiusDp));
        v.setBackground(d);
    }

    private Button bigButton(String t, int bg, int fg) {
        Button b = new Button(this);
        b.setText(t); b.setTextSize(18); b.setAllCaps(false); b.setTextColor(fg);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        round(b, bg, 16);
        return b;
    }

    private Button small(String t, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(t); b.setAllCaps(false); b.setTextSize(14); b.setTextColor(Color.WHITE);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setPadding(dp(12), 0, dp(12), 0);
        round(b, CARD, 12);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        p.leftMargin = dp(6);
        b.setLayoutParams(p);
        b.setOnClickListener(l);
        return b;
    }

    /** A button that sends a command; with repeat=true it repeats while held. */
    private Button keyButton(String t, final String cmd, final boolean repeat) {
        final Button b = new Button(this);
        b.setText(t); b.setAllCaps(false); b.setTextSize(t.length() <= 2 ? 22 : 14); b.setTextColor(Color.WHITE);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setPadding(0, 0, 0, 0);
        round(b, CARD, 12);
        b.setOnTouchListener(new View.OnTouchListener() {
            final Runnable rep = new Runnable() { public void run() { conn.send(cmd); ui.postDelayed(this, 110); } };
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.setPressed(true); haptic(v); conn.send(cmd);
                        if (repeat) ui.postDelayed(rep, 450);
                        return true;
                    case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                        v.setPressed(false); ui.removeCallbacks(rep);
                        return true;
                }
                return true;
            }
        });
        return b;
    }

    private void haptic(View v) { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); }

    private void sendText(EditText input, boolean submit) {
        String s = input.getText().toString();
        if (s.isEmpty()) { if (submit) conn.send("enter"); return; }
        conn.send("append " + s);
        if (submit) conn.send("enter");
        input.setText("");
    }

    // ------------------------------------------------------------------ connection
    @Override public void onStatus(final boolean connected, final String text) {
        ui.post(new Runnable() { public void run() {
            status.setText((connected ? "● " : "○ ") + text);
            status.setTextColor(connected ? Color.rgb(120, 230, 160) : Color.rgb(240, 180, 120));
        }});
    }

    private void discover() {
        onStatus(false, "같은 와이파이에서 찾는 중…");
        new Thread(new Runnable() { public void run() {
            final List<String> found = Conn.discover();
            ui.post(new Runnable() { public void run() {
                if (found.isEmpty()) { onStatus(false, "못 찾았어요. 설정에서 주소를 직접 넣어 주세요"); return; }
                if (found.size() == 1) { useHost(found.get(0).split("\t")[0]); return; }
                final String[] items = new String[found.size()];
                for (int i = 0; i < items.length; i++) { String[] p = found.get(i).split("\t"); items[i] = p[1] + "  " + p[0]; }
                new AlertDialog.Builder(MainActivity.this).setTitle("수신기 고르기")
                        .setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                            useHost(found.get(w).split("\t")[0]); }}).show();
            }});
        }}).start();
    }

    private void useHost(String h) {
        prefs.edit().putString("host", h).apply();
        conn.setHost(h);
        loadApps();
    }

    static final List<String> FAVORITES = Arrays.asList("com.google.android.youtube", "com.netflix.mediaclient",
            "com.coupang.mobile.play", "net.cj.cjhv.gs.tving", "kr.co.captv.pooqV2", "com.disney.disneyplus",
            "com.google.android.apps.youtube.music", "com.android.chrome", "com.sec.android.app.sbrowser", "com.android.settings");

    private void loadApps() {
        new Thread(new Runnable() { public void run() {
            String r = conn.callBlocking("apps");
            if (r.startsWith("err")) return;
            final List<String[]> apps = new ArrayList<>();
            final StringBuilder forClaude = new StringBuilder();
            for (String line : r.split("\n")) {
                String[] p = line.split("\t");
                if (p.length != 2) continue;
                apps.add(p);
                forClaude.append(p[0]).append('=').append(p[1]).append('\n');
            }
            java.util.Collections.sort(apps, new java.util.Comparator<String[]>() { public int compare(String[] a, String[] b) {
                int ia = FAVORITES.indexOf(a[1]), ib = FAVORITES.indexOf(b[1]);
                ia = ia < 0 ? 999 : ia; ib = ib < 0 ? 999 : ib;
                return ia != ib ? Integer.compare(ia, ib) : a[0].compareToIgnoreCase(b[0]);
            }});
            appList = forClaude.toString();
            ui.post(new Runnable() { public void run() {
                appRow.removeAllViews();
                for (final String[] a : apps) {
                    appRow.addView(small(a[0], new View.OnClickListener() { public void onClick(View v) {
                        haptic(v); conn.send("launch " + a[1]); } }));
                }
            }});
        }}).start();
    }

    // ------------------------------------------------------------------ settings
    private void settings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText host = field(box, "수신기 주소 (자동으로 찾으면 비워 둬도 돼요)", prefs.getString("host", ""), InputType.TYPE_CLASS_TEXT);
        final EditText key = field(box, "Claude API 키 (sk-ant-…)", prefs.getString("apiKey", ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final EditText model = field(box, "모델", prefs.getString("model", DEFAULT_MODEL), InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this).setTitle("설정").setView(box)
                .setPositiveButton("저장", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    String h = host.getText().toString().trim();
                    String m = model.getText().toString().trim();
                    prefs.edit().putString("apiKey", key.getText().toString().trim())
                            .putString("model", m.isEmpty() ? DEFAULT_MODEL : m).apply();
                    if (!h.equals(prefs.getString("host", "")) && !h.isEmpty()) useHost(h);
                }})
                .setNegativeButton("취소", null).show();
    }

    private EditText field(LinearLayout box, String hint, String value, int type) {
        TextView l = new TextView(this);
        l.setText(hint); l.setTextSize(12); l.setPadding(0, dp(10), 0, 0);
        box.addView(l);
        EditText e = new EditText(this);
        e.setSingleLine(true); e.setInputType(type); e.setText(value);
        box.addView(e);
        return e;
    }

    // ------------------------------------------------------------------ voice + Claude
    private void listen() {
        if (agentBusy) { say("아직 앞의 요청을 처리하고 있어요"); return; }
        if (prefs.getString("apiKey", "").isEmpty()) { say("설정에서 Claude API 키를 먼저 넣어 주세요"); settings(); return; }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "TV에 시킬 일을 말해 주세요");
        try { startActivityForResult(i, REQ_VOICE); }
        catch (ActivityNotFoundException e) { say("음성 인식 앱이 없어요. Google 앱을 설치해 주세요"); }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_VOICE || res != RESULT_OK || data == null) return;
        ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (r == null || r.isEmpty()) return;
        final String said = r.get(0);
        say("나: " + said);
        agentBusy = true;
        new Thread(new Runnable() { public void run() {
            try {
                if (appList.isEmpty()) { loadAppsSync(); }
                new ClaudeAgent(conn, prefs.getString("apiKey", ""), prefs.getString("model", DEFAULT_MODEL),
                        new ClaudeAgent.Log() { public void line(String s) { say(s); } }).run(said, appList);
            } finally { agentBusy = false; }
        }}).start();
    }

    private void loadAppsSync() {
        String r = conn.callBlocking("apps");
        if (r.startsWith("err")) return;
        StringBuilder sb = new StringBuilder();
        for (String line : r.split("\n")) { String[] p = line.split("\t"); if (p.length == 2) sb.append(p[0]).append('=').append(p[1]).append('\n'); }
        appList = sb.toString();
    }

    private void say(final String s) {
        ui.post(new Runnable() { public void run() {
            String cur = log.getText().toString();
            String[] lines = (cur + "\n" + s).split("\n");
            int from = Math.max(0, lines.length - 6);
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < lines.length; i++) { if (sb.length() > 0) sb.append('\n'); sb.append(lines[i]); }
            log.setText(sb.toString());
        }});
    }

    // phone volume keys control the TV while this app is open
    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP) { conn.send("vol up"); return true; }
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN) { conn.send("vol down"); return true; }
        return super.onKeyDown(code, e);
    }
}
