package com.fliptv.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static com.fliptv.remote.Ui.*;

/**
 * The remote: main screen (voice, D-pad / touchpad / keyboard, navigation, volume, apps),
 * a connect screen that finds receivers on the same Wi-Fi by itself, and a voice sheet.
 */
public class MainActivity extends Activity implements Conn.Listener {
    static final int REQ_VOICE = 1;
    static final String HAIKU = "claude-haiku-5-5", SONNET = "claude-sonnet-5-6", DEFAULT_MODEL = HAIKU;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Conn conn;
    private SharedPreferences prefs;
    private volatile boolean connected, checking;
    private String appList = "";          // "label=pkg" lines for Claude

    // main screen
    private View dot;
    private TextView chipText, caption;
    private final TextView[] segs = new TextView[3];
    private final View[] panels = new View[3];
    private LinearLayout appRow;
    private View adbBanner;
    // the new 단지 (app.danji.two) on the device we're connected to, and whether this phone is paired with it
    private View danjiPill;
    private volatile boolean danjiHere, voiceToDanji;
    private volatile String danjiHost;

    // connect screen
    private View connectView;
    private TextView connectTitle, connectDesc, foundLabel, closeConnect;
    private Radar radar;
    private LinearLayout foundList;

    // voice sheet
    private View sheet;
    private Bars bars;
    private TextView heard, stopBtn;
    private LinearLayout steps;
    private final List<String> stepLines = new ArrayList<>();
    private volatile ClaudeAgent agent;
    private String lastSaid = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("remote", MODE_PRIVATE);
        conn = new Conn(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        root.addView(buildMain());
        connectView = buildConnect();
        root.addView(connectView);
        sheet = buildSheet();
        root.addView(sheet);
        connectView.setVisibility(View.GONE);
        sheet.setVisibility(View.GONE);
        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        if (askedBubble) {   // back from the "다른 앱 위에 표시" screen
            askedBubble = false;
            boolean ok = Bubble.allowed(this);
            Bubble.setOn(this, ok);
            Toast.makeText(this, ok ? "버블을 켰어요. 리모컨을 닫으면 화면 구석에 떠요"
                    : "권한이 꺼져 있어 버블을 못 띄웠어요. 설정에서 다시 켤 수 있어요", Toast.LENGTH_LONG).show();
        }
        Bubble.sync(this);
        resumed = true;
        ui.post(frontPoll);
        ensureConnected();
        if (connected) checkDanji();   // back from the TV's "폰 연결해 줘" screen: offer "단지와 연결"
    }

    // the floating bubble hides while the full remote is on screen and comes back when it leaves
    @Override protected void onStart() { super.onStart(); Bubble.front(true); }
    @Override protected void onPause() { resumed = false; ui.removeCallbacks(frontPoll); super.onPause(); }
    @Override protected void onStop() { Bubble.front(false); Bubble.sync(this); super.onStop(); }
    @Override protected void onDestroy() { Bubble.status(Bubble.STATE_UNKNOWN); super.onDestroy(); }

    // ================================================================== floating bubble
    private boolean askedBubble;

    /** Turn the bubble on: straight away if the phone allows it, otherwise via the system permission screen. */
    private void bubbleOn() {
        if (Bubble.allowed(this)) {
            Bubble.setOn(this, true);
            Toast.makeText(this, "버블을 켰어요. 리모컨을 닫으면 화면 구석에 떠요", Toast.LENGTH_LONG).show();
            return;
        }
        askedBubble = true;
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + getPackageName())));
            Toast.makeText(this, "플립 리모컨의 \"다른 앱 위에 표시\"를 켜고 돌아오세요", Toast.LENGTH_LONG).show();
        } catch (RuntimeException e) {
            askedBubble = false;
            Toast.makeText(this, "휴대폰 설정 > 앱 > 플립 리모컨에서 \"다른 앱 위에 표시\"를 켜 주세요", Toast.LENGTH_LONG).show();
        }
    }

    /** Asked once, the first time the remote connects. */
    private void offerBubble() {
        if (prefs.contains(Bubble.PREF) || isFinishing()) return;
        prefs.edit().putBoolean(Bubble.PREF, false).apply();
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("화면 구석에 리모컨 버블을 띄울까요?")
                .setMessage("리모컨을 닫아도 작은 버블이 화면 왼쪽 아래에 떠 있어요. 누르면 리모컨이 열리고, 끌어서 옮길 수 있어요. "
                        + "오래 누르거나 아래 X로 끌어다 놓으면 꺼져요.")
                .setPositiveButton("켜기", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { bubbleOn(); } })
                .setNegativeButton("나중에", null).show();
    }

    // ================================================================== helpers
    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable shape(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable gap(int gapDp) {
        GradientDrawable g = new GradientDrawable();
        g.setSize(dp(gapDp), dp(gapDp)); g.setColor(0);
        return g;
    }

    private LinearLayout row(int gapDp) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        if (gapDp > 0) { l.setDividerDrawable(gap(gapDp)); l.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE); }
        return l;
    }

    private LinearLayout col(int gapDp) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        if (gapDp > 0) { l.setDividerDrawable(gap(gapDp)); l.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE); }
        return l;
    }

    private LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    private LinearLayout.LayoutParams weighted(int hDp) { return new LinearLayout.LayoutParams(0, dp(hDp), 1); }

    private void haptic(View v) { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); }

    /** Sends cmd on press (and repeats while held when repeat is true); dims the view while pressed. */
    private void press(final View v, final String cmd, final boolean repeat) {
        v.setClickable(true);
        v.setFocusable(true);
        final boolean[] touched = {false};
        v.setOnTouchListener(new View.OnTouchListener() {
            final Runnable rep = new Runnable() { public void run() { conn.send(cmd); ui.postDelayed(this, 110); } };
            public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        view.setAlpha(0.6f); haptic(view); conn.send(cmd); touched[0] = true;
                        if (repeat) ui.postDelayed(rep, 450);
                        return true;
                    case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                        view.setAlpha(1f); ui.removeCallbacks(rep);
                        if (e.getActionMasked() == MotionEvent.ACTION_UP) view.performClick();
                        return true;
                }
                return true;
            }
        });
        // a click without a touch (screen reader, keyboard) sends once
        v.setOnClickListener(new View.OnClickListener() { public void onClick(View x) {
            if (touched[0]) { touched[0] = false; return; }
            conn.send(cmd);
        }});
    }

    private void tap(View v, final Runnable r) {
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnClickListener(new View.OnClickListener() { public void onClick(View x) { haptic(x); r.run(); } });
    }

    /** Rounded button holding an optional icon and label. */
    private LinearLayout button(String icon, String label, int bg, int fg, float radius, float textSp) {
        LinearLayout b = row(6);
        b.setGravity(Gravity.CENTER);
        b.setBackground(shape(bg, radius));
        if (icon != null) b.addView(new Icon(this, icon, fg == INK ? INK : ICON), lp(dp(20), dp(20)));
        if (label != null) {
            TextView t = text(label, textSp, fg, fg == INK);
            t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END);
            b.addView(t);
            b.setContentDescription(label);
        }
        return b;
    }

    private View iconButton(String icon, String desc, int bg, float radius, int sizeDp) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(shape(bg, radius));
        f.setContentDescription(desc);
        f.addView(new Icon(this, icon, TEXT), new FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.CENTER));
        return f;
    }

    // ================================================================== main screen
    // Everything fits on one screen, no scrolling: fixed rows are compact and the D-pad / touchpad
    // takes whatever height is left. When the phone keyboard is up on the text tab, the rows that
    // can wait (voice, navigation, volume, apps) step aside so the text box stays usable.
    private View voiceBlock, navRow, mediaRow, appsBlock, tubeBlock;
    private volatile boolean tubeFront;   // SmartTube is the app in front on the connected device
    private LinearLayout mainCol;

    private View buildMain() {
        final LinearLayout c = col(10);
        mainCol = c;
        c.setPadding(dp(16), dp(12), dp(16), dp(12));

        // top bar: device chip + settings
        LinearLayout top = row(10);
        LinearLayout chip = row(8);
        chip.setPadding(dp(14), 0, dp(12), 0);
        chip.setBackground(shape(CARD, 20));
        dot = new View(this);
        dot.setBackground(shape(SUB, 4));
        chip.addView(dot, lp(dp(8), dp(8)));
        chipText = text("연결 준비 중", 14, TEXT, false);
        chipText.setSingleLine(true); chipText.setEllipsize(TextUtils.TruncateAt.END);
        chip.addView(chipText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        chip.addView(new Icon(this, "chevron", SUB), lp(dp(14), dp(14)));
        tap(chip, new Runnable() { public void run() { openConnect(false); } });
        top.addView(chip, new LinearLayout.LayoutParams(0, dp(44), 1));
        adbBanner = buildAdbBanner();
        adbBanner.setVisibility(View.GONE);
        top.addView(adbBanner, lp(-2, dp(44)));
        danjiPill = buildDanjiPill();
        danjiPill.setVisibility(View.GONE);
        top.addView(danjiPill, lp(-2, dp(44)));
        View gear = iconButton("gear", "설정", CARD, 22, 20);
        tap(gear, new Runnable() { public void run() { settings(); } });
        top.addView(gear, lp(dp(44), dp(44)));
        c.addView(top, lp(-1, dp(44)));

        // voice
        LinearLayout voice = col(4);
        LinearLayout mic = button("mic", "말로 조작하기", ACCENT, INK, 28, 17);
        tap(mic, new Runnable() { public void run() { listen(); } });
        voice.addView(mic, lp(-1, dp(56)));
        caption = text("예: \"유튜브에서 침착맨 삼국지 틀어줘\", \"볼륨 3칸 올려\"", 12, SUB, false);
        caption.setGravity(Gravity.CENTER);
        caption.setSingleLine(true); caption.setEllipsize(TextUtils.TruncateAt.END);
        caption.setPadding(dp(8), 0, dp(8), 0);
        voice.addView(caption, lp(-1, -2));
        voiceBlock = voice;
        c.addView(voice, lp(-1, -2));

        // mode switch
        LinearLayout seg = row(4);
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        seg.setBackground(shape(CARD, 22));
        String[] names = {"방향키", "터치패드", "글자 입력"};
        for (int i = 0; i < 3; i++) {
            final int k = i;
            TextView t = text(names[i], 14, SUB, false);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            tap(t, new Runnable() { public void run() { mode(k); } });
            segs[i] = t;
            seg.addView(t, new LinearLayout.LayoutParams(0, -1, 1));
        }
        c.addView(seg, lp(-1, dp(44)));

        // the panel takes all the height that is left
        FrameLayout area = new FrameLayout(this);
        panels[0] = buildDpad();
        panels[1] = buildTouch();
        panels[2] = buildKeyboard();
        for (View p : panels) area.addView(p, new FrameLayout.LayoutParams(-1, -1));
        c.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));

        // back / home / recents
        LinearLayout nav = row(8);
        String[][] navs = {{"back", "뒤로", "key back"}, {"home", "홈", "key home"}, {"recents", "최근 앱", "key recents"}};
        for (String[] n : navs) {
            LinearLayout bt = button(n[0], n[1], CARD, TEXT, 16, 14);
            press(bt, n[2], false);
            nav.addView(bt, weighted(44));
        }
        navRow = nav;
        c.addView(nav, lp(-1, dp(44)));

        // volume + mute + play
        LinearLayout media = row(8);
        LinearLayout vol = row(0);
        vol.setBackground(shape(CARD, 16));
        TextView minus = text("−", 24, TEXT, false); minus.setGravity(Gravity.CENTER); minus.setContentDescription("볼륨 내리기");
        press(minus, "vol down", true);
        TextView vl = text("볼륨", 13, SUB, false); vl.setGravity(Gravity.CENTER);
        TextView plus = text("+", 24, TEXT, false); plus.setGravity(Gravity.CENTER); plus.setContentDescription("볼륨 올리기");
        press(plus, "vol up", true);
        vol.addView(minus, lp(dp(56), -1));
        vol.addView(vl, new LinearLayout.LayoutParams(0, -1, 1));
        vol.addView(plus, lp(dp(56), -1));
        media.addView(vol, weighted(44));
        View mute = iconButton("mute", "음소거", CARD, 16, 20);
        press(mute, "vol mute", false);
        media.addView(mute, lp(dp(56), dp(44)));
        View play = iconButton("play", "재생 또는 일시정지", CARD, 16, 20);
        press(play, "media playpause", false);
        media.addView(play, lp(dp(56), dp(44)));
        mediaRow = media;
        c.addView(media, lp(-1, dp(44)));

        // apps: label inline so the row costs one line
        LinearLayout apps = row(10);
        TextView al = text("바로\n열기", 11, SUB, false);
        al.setGravity(Gravity.CENTER);
        apps.addView(al, lp(-2, -2));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        appRow = row(8);
        hs.addView(appRow);
        apps.addView(hs, new LinearLayout.LayoutParams(0, dp(40), 1));
        appsBlock = apps;
        c.addView(apps, lp(-1, dp(40)));

        // SmartTube buttons: take the apps row's place (same height) while SmartTube is in front on the TV
        LinearLayout tube = row(8);
        TextView tl = text("스마트\n튜브", 11, ACCENT, true);
        tl.setGravity(Gravity.CENTER);
        tube.addView(tl, lp(-2, -2));
        String[][] tb = {{"− 느리게", "slower", "재생 속도 느리게"}, {"+ 빠르게", "faster", "재생 속도 빠르게"}, {"다음 챕터 ›", "chapter", "다음 챕터로 넘기기"}};
        for (final String[] b : tb) {
            LinearLayout t = button(null, b[0], CARD2, TEXT, 16, 13);
            t.setContentDescription(b[2]);
            tap(t, new Runnable() { public void run() { tube(b[1]); } });
            tube.addView(t, new LinearLayout.LayoutParams(0, dp(40), b[1].equals("chapter") ? 1.25f : 1f));
        }
        tube.setVisibility(View.GONE);
        tubeBlock = tube;
        c.addView(tube, lp(-1, dp(40)));

        // soft keyboard up (the window got much shorter): keep the text box, hide what can wait
        c.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int bt, int ol, int ot, int or, int ob) {
                if (bt - t == ob - ot) return;
                v.post(new Runnable() { public void run() { fit(); } });
            }
        });

        mode(prefs.getInt("mode", 0));
        return c;
    }

    /** Hides voice / navigation / volume / apps while the phone keyboard covers half the screen. */
    private void fit() {
        if (mainCol == null) return;
        int screen = getResources().getDisplayMetrics().heightPixels;
        int h = mainCol.getHeight();
        boolean typing = prefs.getInt("mode", 0) == 2 && h > 0 && h < screen * 0.62f;
        int vis = typing ? View.GONE : View.VISIBLE;
        View[] optional = {voiceBlock, navRow, mediaRow};
        for (View v : optional) if (v.getVisibility() != vis) v.setVisibility(vis);
        showTubeRow();
    }

    /** One line at the bottom: the SmartTube buttons while SmartTube is in front, otherwise the apps. */
    private void showTubeRow() {
        if (appsBlock == null || tubeBlock == null) return;
        int screen = getResources().getDisplayMetrics().heightPixels;
        int h = mainCol == null ? 0 : mainCol.getHeight();
        boolean typing = prefs.getInt("mode", 0) == 2 && h > 0 && h < screen * 0.62f;
        int apps = typing || tubeFront ? View.GONE : View.VISIBLE, tube = !typing && tubeFront ? View.VISIBLE : View.GONE;
        if (appsBlock.getVisibility() != apps) appsBlock.setVisibility(apps);
        if (tubeBlock.getVisibility() != tube) tubeBlock.setVisibility(tube);
    }

    // ================================================================== SmartTube buttons
    /** Asks the receiver every few seconds which app is in front (older receivers say "err", then nothing shows). */
    private final Runnable frontPoll = new Runnable() { public void run() {
        ui.removeCallbacks(this);
        if (!connected || !resumed) return;
        new Thread(new Runnable() { public void run() {
            String r = conn.callBlocking("front");
            final boolean on = r.startsWith("ok ") && isTubePkg(r.substring(3).trim());
            ui.post(new Runnable() { public void run() {
                if (on != tubeFront) { tubeFront = on; showTubeRow(); }
                if (connected && resumed) ui.postDelayed(frontPoll, 2500);
            }});
        }}).start();
    }};
    private boolean resumed;

    static boolean isTubePkg(String pkg) {
        for (String t : new String[]{"org.smarttube.stable", "org.smarttube.beta", "app.smarttube.fdroid",
                "com.teamsmart.videomanager.tv", "com.liskovsoft.smarttubetv.beta", "com.liskovsoft.smarttubetv"})
            if (t.equals(pkg)) return true;
        return false;
    }

    /** slower / faster / chapter: the receiver presses SmartTube's keys and says why when it can't. */
    private void tube(final String act) {
        new Thread(new Runnable() { public void run() {
            final String r = conn.callBlocking("tube " + act);
            ui.post(new Runnable() { public void run() {
                if (r.startsWith("ask ")) {
                    new AlertDialog.Builder(MainActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("다음 챕터로 넘길까요?")
                            .setMessage(r.substring(4) + ". 챕터가 없는 영상이면 스마트튜브가 영상 끝으로 넘어가요.")
                            .setPositiveButton("넘기기", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { conn.send("tube chapter force"); } })
                            .setNegativeButton("취소", null).show();
                } else if (r.startsWith("err")) {
                    String why = r.length() > 4 ? r.substring(4) : "";
                    caption.setText(why.equals("unknown command") ? "TV의 수신기를 2.2로 올려야 이 버튼이 돼요" : why);
                }
            }});
        }}).start();
    }

    private void mode(int k) {
        for (int i = 0; i < 3; i++) {
            boolean on = i == k;
            segs[i].setBackground(on ? shape(CARD2, 18) : null);
            segs[i].setTextColor(on ? 0xFFFFFFFF : SUB);
            segs[i].setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            segs[i].setSelected(on);
            panels[i].setVisibility(on ? View.VISIBLE : View.GONE);
        }
        prefs.edit().putInt("mode", k).apply();
        fit();
    }

    /** The D-pad is drawn at 236dp and scaled to the height the panel gets (smaller phones, bigger fonts). */
    private View buildDpad() {
        final FrameLayout wrap = new FrameLayout(this);
        final FrameLayout ring = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL); bg.setColor(CARD); bg.setStroke(dp(1), LINE);
        ring.setBackground(bg);
        String[][] arrows = {{"up", "위", "key up"}, {"down", "아래", "key down"}, {"left", "왼쪽", "key left"}, {"right", "오른쪽", "key right"}};
        int[][] pos = {{88, 6}, {88, 170}, {6, 88}, {170, 88}};
        for (int i = 0; i < 4; i++) {
            FrameLayout a = new FrameLayout(this);
            a.setContentDescription(arrows[i][1]);
            a.addView(new Icon(this, arrows[i][0], TEXT), new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
            press(a, arrows[i][2], true);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(60), dp(60));
            p.leftMargin = dp(pos[i][0]); p.topMargin = dp(pos[i][1]);
            ring.addView(a, p);
        }
        TextView ok = text("확인", 18, 0xFFFFFFFF, true);
        ok.setGravity(Gravity.CENTER);
        GradientDrawable okBg = new GradientDrawable();
        okBg.setShape(GradientDrawable.OVAL); okBg.setColor(CARD2); okBg.setStroke(dp(3), ACCENT);
        ok.setBackground(okBg);
        press(ok, "key ok", false);
        FrameLayout.LayoutParams op = new FrameLayout.LayoutParams(dp(96), dp(96));
        op.leftMargin = dp(70); op.topMargin = dp(70);
        ring.addView(ok, op);
        wrap.setClipChildren(false);
        wrap.addView(ring, new FrameLayout.LayoutParams(dp(236), dp(236), Gravity.CENTER));
        wrap.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                float s = Math.min(r - l, b - t) / (float) dp(236);
                s = Math.max(0.4f, Math.min(1.2f, s));
                ring.setScaleX(s); ring.setScaleY(s);
            }
        });
        return wrap;
    }

    private View buildTouch() {
        LinearLayout c = col(8);
        Touchpad tp = new Touchpad(this, conn);
        tp.setBackground(shape(CARD, 22));
        tp.setContentDescription("터치패드: 밀어서 커서 이동, 톡 눌러 클릭, 두 손가락으로 스크롤");
        c.addView(tp, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout r = row(8);
        String[][] bs = {{"화면 위로", "swipe up"}, {"화면 아래로", "swipe down"}, {"커서 가운데", "cursor"}};
        for (String[] b : bs) {
            LinearLayout bt = button(null, b[0], CARD, TEXT, 16, 13);
            press(bt, b[1], false);
            r.addView(bt, weighted(40));
        }
        c.addView(r, lp(-1, dp(40)));
        return c;
    }

    private View buildKeyboard() {
        LinearLayout c = col(10);
        TextView hint = text("TV에서 입력칸을 먼저 고른 뒤 글자를 보내세요", 13, SUB, false);
        hint.setPadding(dp(4), dp(4), 0, 0);
        c.addView(hint);
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setTextColor(TEXT);
        input.setHintTextColor(SUB);
        input.setHint("보낼 글자");
        input.setTextSize(16);
        input.setPadding(dp(16), 0, dp(16), 0);
        input.setBackground(shape(CARD, 16));
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int id, KeyEvent e) { sendText(input, true); return true; }
        });
        c.addView(input, lp(-1, dp(56)));
        LinearLayout r = row(10);
        LinearLayout send = button(null, "보내기", ACCENT, INK, 16, 14);
        tap(send, new Runnable() { public void run() { sendText(input, false); } });
        r.addView(send, weighted(48));
        LinearLayout bs = button(null, "한 글자 지우기", CARD, TEXT, 16, 14);
        press(bs, "backspace", true);
        r.addView(bs, weighted(48));
        LinearLayout en = button(null, "엔터", CARD, TEXT, 16, 14);
        press(en, "enter", false);
        r.addView(en, weighted(48));
        c.addView(r, lp(-1, dp(48)));
        return c;
    }

    private void sendText(EditText input, boolean submit) {
        String s = input.getText().toString();
        if (s.isEmpty()) { if (submit) conn.send("enter"); return; }
        conn.send("append " + s);
        if (submit) conn.send("enter");
        input.setText("");
    }

    // ================================================================== connect screen
    private View buildConnect() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        scroll.setClickable(true);
        LinearLayout c = col(20);
        c.setPadding(dp(20), dp(28), dp(20), dp(24));
        scroll.addView(c);

        LinearLayout head = col(6);
        connectTitle = text("같은 와이파이에서 찾는 중", 24, TEXT, true);
        head.addView(connectTitle);
        connectDesc = text("", 14, SUB, false);
        connectDesc.setLineSpacing(0, 1.3f);
        head.addView(connectDesc);
        c.addView(head);

        radar = new Radar(this);
        c.addView(radar, lp(-1, dp(220)));

        LinearLayout list = col(10);
        foundLabel = text("", 12, SUB, false);
        foundLabel.setPadding(dp(4), 0, 0, 0);
        list.addView(foundLabel);
        foundList = col(10);
        list.addView(foundList, lp(-1, -2));
        c.addView(list, lp(-1, -2));

        c.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout foot = col(12);
        foot.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView tip = text("안 보이면 TV에서 플립TV 수신기를 한 번 열어 주세요. 폰과 TV가 같은 와이파이여야 해요.", 13, SUB, false);
        tip.setGravity(Gravity.CENTER);
        foot.addView(tip, lp(-1, -2));
        LinearLayout again = button(null, "다시 찾기", BG, TEXT, 24, 14);
        GradientDrawable ob = shape(BG, 24); ob.setStroke(dp(1), CARD2); again.setBackground(ob);
        tap(again, new Runnable() { public void run() { discover(false); } });
        foot.addView(again, lp(-1, dp(48)));
        LinearLayout links = row(24);
        links.setGravity(Gravity.CENTER);
        TextView manual = text("주소 직접 넣기", 13, ACCENT, false);
        manual.setPadding(dp(8), dp(12), dp(8), dp(12));
        tap(manual, new Runnable() { public void run() { manualAddress(); } });
        links.addView(manual);
        closeConnect = text("닫기", 13, ACCENT, false);
        closeConnect.setPadding(dp(8), dp(12), dp(8), dp(12));
        tap(closeConnect, new Runnable() { public void run() { hideConnect(); } });
        links.addView(closeConnect);
        foot.addView(links);
        c.addView(foot, lp(-1, -2));
        return scroll;
    }

    /** Try the remembered receiver; if it doesn't answer, open the connect screen and search the Wi-Fi. */
    private void ensureConnected() {
        if (checking || connectView.getVisibility() == View.VISIBLE) return;
        checking = true;
        final String host = prefs.getString("host", "");
        new Thread(new Runnable() { public void run() {
            final String name = Conn.probe(host);
            ui.post(new Runnable() { public void run() {
                checking = false;
                if (name != null) {
                    if (!host.equals(conn.host()) || !connected) useHost(host, name);
                } else {
                    connected = false;
                    setChip(false, host.isEmpty() ? "수신기 찾는 중" : friendly(prefs.getString("name", host)) + " · 찾는 중");
                    openConnect(true);
                }
            }});
        }}).start();
    }

    private void openConnect(boolean auto) {
        connectView.setVisibility(View.VISIBLE);
        closeConnect.setVisibility(connected ? View.VISIBLE : View.GONE);
        discover(auto);
    }

    private void hideConnect() {
        radar.stop();
        connectView.setVisibility(View.GONE);
    }

    /** auto=true connects by itself when the last receiver used is found, or when only one is found. */
    private void discover(final boolean auto) {
        connectTitle.setText("같은 와이파이에서 찾는 중");
        connectDesc.setText("수신기가 깔린 TV와 플립5를 자동으로 찾아요. 하나면 바로 연결하고, 마지막에 쓴 기기를 기억해요.");
        foundLabel.setText("");
        foundList.removeAllViews();
        radar.start();
        new Thread(new Runnable() { public void run() {
            final List<String> found = Conn.discover();
            ui.post(new Runnable() { public void run() { showFound(found, auto); }});
        }}).start();
    }

    private void showFound(List<String> found, boolean auto) {
        radar.stop();
        String lastHost = prefs.getString("host", ""), lastName = prefs.getString("name", "");
        if (found.isEmpty()) {
            connectTitle.setText("수신기를 못 찾았어요");
            connectDesc.setText("TV에서 플립TV 수신기가 켜져 있는지, 폰과 TV가 같은 와이파이인지 봐 주세요. 그래도 안 되면 주소를 직접 넣을 수 있어요.");
            return;
        }
        String[] pick = null;
        for (String f : found) {
            String[] p = f.split("\t", 2);
            if (p[0].equals(lastHost) || (!lastName.isEmpty() && p.length > 1 && p[1].equals(lastName))) { pick = p; break; }
        }
        if (pick == null && found.size() == 1) pick = found.get(0).split("\t", 2);
        if (!auto) pick = null;
        connectTitle.setText(found.size() == 1 ? "수신기를 찾았어요" : "연결할 기기를 골라 주세요");
        connectDesc.setText(auto && pick != null ? "바로 연결할게요." : "연결할 기기의 연결 버튼을 눌러 주세요.");
        foundLabel.setText("찾은 기기 " + found.size() + "대");
        for (String f : found) {
            String[] p = f.split("\t", 2);
            String name = p.length > 1 && !p[1].isEmpty() ? p[1] : p[0];
            boolean last = p[0].equals(lastHost) || name.equals(lastName);
            foundList.addView(deviceRow(p[0], name, last, pick != null && pick[0].equals(p[0])));
        }
        if (pick != null) useHost(pick[0], pick.length > 1 && !pick[1].isEmpty() ? pick[1] : pick[0]);
    }

    private View deviceRow(final String ip, final String name, boolean last, boolean connecting) {
        LinearLayout r = row(14);
        r.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = shape(CARD, 18);
        if (last) bg.setStroke(dp(2), ACCENT);
        r.setBackground(bg);
        FrameLayout ic = new FrameLayout(this);
        ic.setBackground(shape(CARD2, 12));
        ic.addView(new Icon(this, isPhone(name) ? "phone" : "tv", TEXT), new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        r.addView(ic, lp(dp(44), dp(44)));
        LinearLayout t = col(2);
        TextView n = text(friendly(name), 16, TEXT, true);
        n.setSingleLine(true); n.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(n);
        TextView s = text(name + (last ? " · 마지막에 쓴 기기" : ""), 12, SUB, false);
        s.setSingleLine(true); s.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(s);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        final LinearLayout go = button(null, connecting ? "연결 중…" : "연결", last ? ACCENT : CARD2, last ? INK : TEXT, 22, 14);
        go.setPadding(dp(16), 0, dp(16), 0);
        tap(go, new Runnable() { public void run() {
            ((TextView) go.getChildAt(0)).setText("연결 중…");
            useHost(ip, name);
        }});
        r.addView(go, lp(-2, dp(44)));
        return r;
    }

    private void manualAddress() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint("예: 192.168.0.10");
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setText(prefs.getString("host", ""));
        LinearLayout box = col(0);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(e);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("수신기 주소").setView(box)
                .setPositiveButton("연결", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    String h = e.getText().toString().trim();
                    if (!h.isEmpty()) useHost(h, h);
                }})
                .setNegativeButton("취소", null).show();
    }

    private void useHost(String h, String name) {
        prefs.edit().putString("host", h).putString("name", name).apply();
        setChip(false, friendly(name) + " · 연결 중");
        conn.setHost(h);
        loadApps();
    }

    @Override public void onStatus(final boolean ok, final String text) {
        ui.post(new Runnable() { public void run() {
            connected = ok;
            String name = friendly(prefs.getString("name", prefs.getString("host", "")));
            Bubble.status(ok ? Bubble.STATE_ON : Bubble.STATE_OFF);
            if (!ok && tubeFront) { tubeFront = false; showTubeRow(); }
            if (ok) {
                setChip(true, name + " · 연결됨");
                offerBubble();
                ui.post(frontPoll);
                checkInfo();
                checkDanji();
                if (connectView.getVisibility() == View.VISIBLE) hideConnect();
            } else if (text.startsWith("연결 끊김")) {
                setChip(false, name + " · 다시 연결 중");
            } else {
                setChip(false, name + " · 연결 안 됨");
                if (connectView.getVisibility() == View.VISIBLE && text.startsWith("연결 실패"))
                    connectDesc.setText(name + "에 연결하지 못했어요. TV에서 수신기가 켜져 있는지 봐 주세요.");
            }
        }});
    }

    // ================================================================== TV debugging (real keys on Android 12 and older)
    /** A small pill in the top bar (not a big card) so the remote still fits on one screen while it shows. */
    private View buildAdbBanner() {
        LinearLayout b = row(6);
        b.setPadding(dp(12), 0, dp(12), 0);
        GradientDrawable bg = shape(CARD, 22);
        bg.setStroke(dp(2), ACCENT);
        b.setBackground(bg);
        TextView t = text("방향키 켜기", 13, ACCENT, true);
        t.setSingleLine(true);
        b.addView(t);
        b.setContentDescription("진짜 방향키 켜기: 넷플릭스나 TV 홈에서 방향키가 안 먹으면 한 번 켜 두세요");
        tap(b, new Runnable() { public void run() { keysMenu(); } });
        return b;
    }

    /** Asks the receiver for its Android version and debugging state; shows the banner when it would help. */
    private void checkInfo() {
        new Thread(new Runnable() { public void run() {
            final String r = conn.callBlocking("info");
            ui.post(new Runnable() { public void run() {
                if (!r.startsWith("ok ")) { adbBanner.setVisibility(View.GONE); return; }   // older receiver
                int sdk = 99; String state = "", keys = null;
                for (String part : r.substring(3).split(" ")) {
                    if (part.startsWith("sdk=")) try { sdk = Integer.parseInt(part.substring(4)); } catch (NumberFormatException ignored) {}
                    if (part.startsWith("adb=")) state = part.substring(4);
                    if (part.startsWith("keys=")) keys = part.substring(5);
                }
                prefs.edit().putInt("tvSdk", sdk).apply();
                boolean real = keys != null ? !"fallback".equals(keys) : ("ready".equals(state) || "connecting".equals(state));
                boolean show = sdk < 33 && !real && !prefs.getBoolean("adbLater", false);
                adbBanner.setVisibility(show ? View.VISIBLE : View.GONE);
            }});
        }}).start();
    }

    // ================================================================== 단지 (talking to the new 단지 on the Flip5)
    /** Shown in the top bar when the connected device runs the new 단지 and this phone isn't paired yet. */
    private View buildDanjiPill() {
        LinearLayout b = row(6);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setBackground(shape(ACCENT, 22));
        TextView t = text("단지와 연결", 13, INK, true);
        t.setSingleLine(true);
        b.addView(t);
        b.setContentDescription("단지와 연결: 폰에 말하면 TV의 단지가 듣게 해요");
        tap(b, new Runnable() { public void run() { pairDanji(); } });
        return b;
    }

    private boolean danjiPaired() { return !prefs.getString("danji", "").isEmpty(); }

    /** Asks the connected device whether the new 단지 answers there (nothing does on the living-room TV). */
    private void checkDanji() {
        final String host = conn.host();
        if (host == null || host.isEmpty()) return;
        new Thread(new Runnable() { public void run() {
            final Boolean open = DanjiLink.hello(host, DanjiLink.PORT);
            ui.post(new Runnable() { public void run() {
                if (!host.equals(conn.host())) return;
                danjiHere = open != null;
                danjiHost = danjiHere ? host : null;
                danjiPill.setVisibility(danjiHere && !danjiPaired() ? View.VISIBLE : View.GONE);
            }});
        }}, "fliptv-danji-hello").start();
    }

    /** What to tell the user when 단지 said no. pairing: during "단지와 연결" (else: while talking). */
    static String danjiWhy(String why, boolean pairing) {
        switch (why) {
            case "away": return pairing ? "TV에서 먼저 “폰 연결해 줘”라고 말해 주세요." : "플립5에 안 닿아요. 켜져 있는지 봐 주세요.";
            case "closed": return "TV에서 먼저 “폰 연결해 줘”라고 말해 주세요.";
            case "busy": return "잠깐 뒤에 다시 눌러 주세요.";
            case "full": return "TV에서 “폰 연결 끊어 줘”라고 말한 다음 다시 해 주세요.";
            case "no": case "late": return "연결하지 않았어요.";
            case "pair": return "단지와 다시 연결해 주세요.";
            case "asleep": return "플립5 화면이 꺼져 있어요.";
            default: return "단지와 말이 안 통해요. 앱을 새 판으로 바꿔 주세요.";
        }
    }

    private String phoneName() {
        try {
            String n = android.provider.Settings.Global.getString(getContentResolver(), "device_name");
            if (n != null && !n.trim().isEmpty()) return n.trim();
        } catch (Exception ignored) {}
        return android.os.Build.MODEL;
    }

    /** "단지와 연결": the same six digits show on the phone and the TV; the person presses A on the TV. */
    private void pairDanji() {
        final String host = conn.host();
        final LinearLayout box = col(14);
        box.setPadding(dp(24), dp(20), dp(24), dp(8));
        final TextView status = text("단지에 연결하는 중…", 15, TEXT, false);
        status.setLineSpacing(0, 1.25f);
        box.addView(status);
        final TextView code = text("", 40, ACCENT, true);
        code.setGravity(Gravity.CENTER);
        code.setLetterSpacing(0.18f);
        code.setVisibility(View.GONE);
        box.addView(code, lp(-1, -2));
        final TextView hint = text("TV에 같은 숫자가 보이면\nTV에서 A를 눌러 주세요", 14, SUB, false);
        hint.setGravity(Gravity.CENTER);
        hint.setVisibility(View.GONE);
        box.addView(hint, lp(-1, -2));
        final boolean[] gone = {false};
        final AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("단지와 연결").setView(box).setNegativeButton("닫기", null).create();
        d.setOnDismissListener(new DialogInterface.OnDismissListener() { public void onDismiss(DialogInterface x) { gone[0] = true; } });
        d.show();
        if (host == null || host.isEmpty()) { status.setText("먼저 위에서 플립5에 연결해 주세요."); return; }
        new Thread(new Runnable() { public void run() {
            String saved = null, why = "";
            try {
                saved = DanjiLink.pair(host, DanjiLink.PORT, phoneName(), new DanjiLink.Show() { public void code(final String six) {
                    ui.post(new Runnable() { public void run() {
                        code.setText(six); code.setVisibility(View.VISIBLE); hint.setVisibility(View.VISIBLE);
                        status.setText("폰과 TV에 이 숫자가 떠요.");
                    }});
                }});
            } catch (DanjiLink.Fail f) { why = f.why; }
            final String ok = saved, w = why;
            ui.post(new Runnable() { public void run() {
                if (ok != null) {
                    prefs.edit().putString("danji", ok).apply();   // secret: never logged, not backed up
                    danjiHere = true; danjiHost = host;
                    danjiPill.setVisibility(View.GONE);
                }
                if (gone[0]) return;
                code.setVisibility(View.GONE); hint.setVisibility(View.GONE);
                status.setText(ok != null ? "연결했어요. 이제 말하기 단추를 누르고 폰에 말하면 TV의 단지가 들어요." : danjiWhy(w, true));
                d.getButton(DialogInterface.BUTTON_NEGATIVE).setText("확인");
            }});
        }}, "fliptv-danji-pair").start();
    }

    /** Sends one message to 단지 off the UI thread; reports a failure in the caption when report is true. */
    private void toDanji(final String what, final String said, final boolean report) {
        final String host = danjiHost, saved = prefs.getString("danji", "");
        if (host == null || saved.isEmpty()) return;
        new Thread(new Runnable() { public void run() {
            String why = "";
            try { DanjiLink.send(host, DanjiLink.PORT, saved, what, said); } catch (DanjiLink.Fail f) { why = f.why; }
            final String w = why;
            ui.post(new Runnable() { public void run() {
                if ("pair".equals(w)) {   // 단지 no longer knows this phone
                    prefs.edit().remove("danji").apply();
                    danjiPill.setVisibility(danjiHere ? View.VISIBLE : View.GONE);
                }
                if (!report) return;
                caption.setText(w.isEmpty() ? "“" + said + "” · 단지에게 전했어요" : danjiWhy(w, false));
            }});
        }}, "fliptv-danji-send").start();
    }

    /** Three ways to get real keys on Android 12 and older; the receiver uses the first one that works. */
    private void keysMenu() {
        final String[] items = {
                "TV 리모컨 서비스 (추천, 디버깅 필요 없음)\nTV에 뜨는 코드 6자리를 한 번 넣으면 돼요",
                "플립TV 키 입력 (TV 키보드로 고르기)\n홈 화면 말고 앱 안의 방향키·확인을 진짜로 눌러요",
                "TV 디버깅 (개발자 옵션)\n가장 확실해요. 터치·스크롤까지 돼요" };
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("진짜 방향키 켜기")
                .setItems(items, new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    if (w == 0) atvGuide(); else if (w == 1) imeGuide(); else adbGuide();
                }})
                .setNeutralButton("나중에", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    adbBanner.setVisibility(View.GONE); prefs.edit().putBoolean("adbLater", true).apply(); } })
                .setNegativeButton("닫기", null).show();
    }

    private TextView guideText(String s) {
        TextView t = new TextView(this);
        t.setTextSize(14);
        t.setLineSpacing(0, 1.3f);
        t.setText(s);
        return t;
    }

    private TextView guideStatus() {
        TextView t = new TextView(this);
        t.setTextSize(14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(6), 0, dp(4));
        return t;
    }

    private void say(final TextView t, final String m) { ui.post(new Runnable() { public void run() { t.setText(m); } }); }

    private static String stateOf(String r) { return r.startsWith("ok ") ? r.substring(3).trim() : r.startsWith("err unknown") ? "old" : "error"; }

    /** The TV's own remote service: the TV shows a code, the user types it here. */
    private void atvGuide() {
        LinearLayout box = col(10);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        box.addView(guideText("구글 TV 앱이 쓰는 TV 자체 리모컨 기능에 붙어요. 개발자 옵션은 필요 없어요.\n\n"
                + "1. '코드 받기'를 누르면 TV 화면에 코드 6자리가 떠요.\n"
                + "2. 그 코드를 아래 칸에 넣고 '확인'을 눌러요."));
        final EditText code = new EditText(this);
        code.setHint("TV에 뜬 코드 6자리");
        code.setSingleLine(true);
        code.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setFilters(new android.text.InputFilter[]{ new android.text.InputFilter.LengthFilter(6) });
        code.setEnabled(false);
        box.addView(code);
        final TextView status = guideStatus();
        box.addView(status);
        final AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("TV 리모컨 서비스 연결").setView(box)
                .setPositiveButton("코드 받기", null).setNegativeButton("닫기", null).create();
        final boolean[] open = {true}, waitingCode = {false};
        d.setOnDismissListener(new DialogInterface.OnDismissListener() { public void onDismiss(DialogInterface x) { open[0] = false; } });
        d.setOnShowListener(new DialogInterface.OnShowListener() { public void onShow(DialogInterface x) {
            final android.widget.Button pos = d.getButton(AlertDialog.BUTTON_POSITIVE);
            pos.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                final String typed = code.getText().toString().trim().toUpperCase(Locale.ROOT);
                if (waitingCode[0] && typed.length() != 6) { status.setText("코드 6자리를 넣어 주세요."); return; }
                final boolean sending = waitingCode[0];
                status.setText(sending ? "코드 확인 중…" : "TV에 코드를 띄우는 중…");
                new Thread(new Runnable() { public void run() {
                    String r = conn.callBlocking(sending ? "atv code " + typed : "atv pair");
                    if (r.startsWith("err unknown")) { say(status, "TV의 수신기가 옛 버전이에요. 수신기 1.4로 업데이트해 주세요."); return; }
                    String last = "";
                    for (int i = 0; i < 90 && open[0]; i++) {
                        try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                        final String st = stateOf(conn.callBlocking("atv status"));
                        if (sending && st.equals("needs-code")) continue;   // the receiver hasn't taken the code yet
                        if (st.equals(last)) continue;
                        last = st;
                        ui.post(new Runnable() { public void run() {
                            if (st.equals("needs-code")) {
                                waitingCode[0] = true; code.setEnabled(true); code.requestFocus(); pos.setText("확인");
                                status.setText("TV 화면에 뜬 코드 6자리를 넣고 확인을 눌러 주세요.");
                            } else if (st.equals("ready")) {
                                waitingCode[0] = false; code.setEnabled(false); pos.setText("다시 연결");
                                status.setText("연결됐어요. 넷플릭스와 홈 화면에서도 진짜 리모컨처럼 눌러요."); adbBanner.setVisibility(View.GONE);
                            } else if (st.equals("wrong-code")) {
                                waitingCode[0] = false; code.setText(""); code.setEnabled(false); pos.setText("코드 받기");
                                status.setText("코드가 맞지 않았어요. 코드 받기를 다시 눌러 주세요.");
                            } else if (st.equals("no-service")) {
                                waitingCode[0] = false; pos.setText("코드 받기");
                                status.setText("이 TV에서 리모컨 서비스를 찾지 못했어요. 구글 인증 안드로이드 TV가 아니면 다른 방법을 써 주세요.");
                            } else if (st.startsWith("error")) {
                                waitingCode[0] = false; pos.setText("코드 받기");
                                status.setText("연결하지 못했어요. 잠시 뒤 다시 눌러 주세요.");
                            } else if (st.equals("checking-code") || st.equals("connecting") || st.equals("pairing")) {
                                status.setText("연결 중…");
                            }
                        }});
                        if (st.equals("ready") || st.equals("wrong-code") || st.equals("no-service") || st.startsWith("error")) break;
                        if (st.equals("needs-code")) break;   // wait for the user to type the code
                    }
                }}).start();
            }});
        }});
        d.show();
    }

    /** Our keyboard on the TV: the user picks it once as the TV's keyboard. */
    private void imeGuide() {
        LinearLayout box = col(10);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        box.addView(guideText("수신기 안에 든 키보드를 TV 키보드로 고르면, 앱 안의 방향키·확인을 진짜로 눌러요. 개발자 옵션은 필요 없어요. TV 홈 화면 버튼은 이 방법으로는 안 될 수 있어요.\n\n"
                + "1. '키보드 설정 열기'를 누르면 TV에 키보드 설정이 떠요.\n"
                + "2. '플립TV 키 입력'을 켜고, '현재 키보드'(기본 키보드)를 '플립TV 키 입력'으로 바꿔요.\n"
                + "TV 화면 키보드는 안 뜨고, 글자는 이 리모컨에서 넣어요."));
        final TextView status = guideStatus();
        box.addView(status);
        final AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("플립TV 키 입력 켜기").setView(box)
                .setPositiveButton("키보드 설정 열기", null).setNegativeButton("닫기", null).create();
        final boolean[] open = {true};
        d.setOnDismissListener(new DialogInterface.OnDismissListener() { public void onDismiss(DialogInterface x) { open[0] = false; } });
        d.setOnShowListener(new DialogInterface.OnShowListener() { public void onShow(DialogInterface x) {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                status.setText("TV에 키보드 설정을 여는 중…");
                new Thread(new Runnable() { public void run() {
                    String r = conn.callBlocking("ime setup");
                    if (r.startsWith("err unknown")) { say(status, "TV의 수신기가 옛 버전이에요. 수신기 1.4로 업데이트해 주세요."); return; }
                    String last = "";
                    for (int i = 0; i < 90 && open[0]; i++) {
                        String st = stateOf(conn.callBlocking("ime status"));
                        if (!st.equals(last)) {
                            last = st;
                            say(status, st.equals("ready") || st.equals("selected") ? "켜졌어요. 이제 앱 안에서 진짜 방향키로 눌러요."
                                    : st.equals("enabled") ? "켜기는 됐어요. '현재 키보드'를 '플립TV 키 입력'으로 바꿔 주세요."
                                    : "TV 키보드 설정에서 '플립TV 키 입력'을 켜 주세요.");
                        }
                        if (st.equals("ready") || st.equals("selected")) {
                            ui.post(new Runnable() { public void run() { adbBanner.setVisibility(View.GONE); } });
                            break;
                        }
                        try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                    }
                }}).start();
            }});
        }});
        d.show();
    }

    private void adbGuide() {
        LinearLayout box = col(10);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        TextView steps = new TextView(this);
        steps.setTextSize(14);
        steps.setLineSpacing(0, 1.3f);
        steps.setText("TV에서 한 번만 하면 돼요.\n\n"
                + "1. TV 설정 › 기기 환경설정 › 정보에서 '빌드'를 7번 눌러 개발자 모드를 켜요.\n"
                + "2. 기기 환경설정 › 개발자 옵션에서 'USB 디버깅'을 켜요. '네트워크 디버깅'이나 'ADB 디버깅'이 있으면 그것도 켜요.\n"
                + "3. 아래 '연결하기'를 누르면 TV에 '디버깅을 허용할까요?' 창이 떠요. TV 리모컨으로 '이 컴퓨터에서 항상 허용'을 체크하고 '허용'을 눌러요.");
        box.addView(steps);
        final TextView status = new TextView(this);
        status.setTextSize(14);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setPadding(0, dp(6), 0, dp(4));
        box.addView(status);
        final AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("TV 디버깅 연결").setView(box)
                .setPositiveButton("연결하기", null).setNegativeButton("닫기", null).create();
        final boolean[] open = {true};
        d.setOnDismissListener(new DialogInterface.OnDismissListener() { public void onDismiss(DialogInterface x) { open[0] = false; } });
        d.setOnShowListener(new DialogInterface.OnShowListener() { public void onShow(DialogInterface x) {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                status.setText("연결 중…");
                new Thread(new Runnable() { public void run() {
                    String r = conn.callBlocking("adb on");
                    if (r.startsWith("err")) { showAdbState(status, "old"); return; }
                    String last = "";
                    for (int i = 0; i < 60 && open[0]; i++) {
                        try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                        String st = conn.callBlocking("adb status");
                        st = st.startsWith("ok ") ? st.substring(3).trim() : "error";
                        if (!st.equals(last)) { showAdbState(status, st); last = st; }
                        if (st.equals("ready") || st.equals("denied") || st.equals("no-port")) break;
                    }
                }}).start();
            }});
        }});
        d.show();
    }

    private void showAdbState(final TextView status, final String st) {
        ui.post(new Runnable() { public void run() {
            String m;
            switch (st) {
                case "ready": m = "연결됐어요. 이제 넷플릭스와 홈 화면에서도 진짜 방향키로 눌러요."; adbBanner.setVisibility(View.GONE); break;
                case "needs-allow": m = "TV 화면에 허용 창이 떴어요. TV 리모컨으로 '항상 허용'을 체크하고 '허용'을 눌러 주세요."; break;
                case "no-port": m = "TV의 네트워크 디버깅이 꺼져 있어요. 2번을 확인해 주세요. TV를 다시 켠 뒤 꺼지는 TV라면, AM01에서 adb tcpip 5555를 한 번 실행하면 다시 켜져요."; break;
                case "denied": m = "TV에서 허용하지 않았어요. 다시 하려면 연결하기를 눌러 주세요."; break;
                case "old": m = "TV의 수신기가 옛 버전이에요. 수신기 1.3 이상으로 업데이트해 주세요."; break;
                case "connecting": m = "연결 중…"; break;
                default: m = "연결하지 못했어요. 잠시 뒤 다시 눌러 주세요.";
            }
            status.setText(m);
        }});
    }

    private void setChip(boolean ok, String s) {
        chipText.setText(s);
        dot.setBackground(shape(ok ? GREEN : WARN, 4));
    }

    /** Receivers report "MANUFACTURER MODEL"; show something a person recognises. */
    static String friendly(String name) {
        if (name == null || name.isEmpty()) return "수신기";
        String n = name.toLowerCase(Locale.ROOT);
        if (n.contains("sm-f73") || n.contains("sm-f74")) return "플립 셋톱박스";
        if (isPhone(name) || n.matches("^[0-9.]+$")) return name;
        String maker = name.split(" ")[0];
        return maker.isEmpty() ? "TV" : maker.substring(0, 1).toUpperCase(Locale.ROOT) + maker.substring(1) + " TV";
    }

    static boolean isPhone(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return n.startsWith("samsung sm-") || n.contains("pixel") || n.contains("galaxy");
    }

    static final List<String> FAVORITES = Arrays.asList("com.google.android.youtube", "org.smarttube.stable", "org.smarttube.beta", "com.liskovsoft.smarttubetv.beta",
            "com.google.android.youtube.tv", "com.netflix.mediaclient", "com.netflix.ninja", "net.cj.cjhv.gs.tving",
            "com.coupang.mobile.play", "kr.co.captv.pooqV2", "com.disney.disneyplus",
            "com.google.android.apps.youtube.music", "com.android.chrome", "com.android.settings");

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
                    LinearLayout t = button(null, a[0], CARD, TEXT, 16, 13);
                    t.setPadding(dp(12), 0, dp(12), 0);
                    t.setMinimumWidth(dp(80));
                    tap(t, new Runnable() { public void run() { conn.send("launch " + a[1]); } });
                    appRow.addView(t, lp(-2, dp(40)));
                }
            }});
        }}).start();
    }

    // ================================================================== voice sheet
    private View buildSheet() {
        FrameLayout dim = new FrameLayout(this);
        dim.setBackgroundColor(0x99000000);
        dim.setClickable(true);
        LinearLayout c = col(22);
        c.setPadding(dp(24), dp(28), dp(24), dp(28));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        float r = dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        c.setBackground(bg);
        c.setClickable(true);

        bars = new Bars(this);
        c.addView(bars, lp(-1, dp(56)));
        LinearLayout h = col(6);
        TextView hl = text("들은 말", 13, SUB, false);
        hl.setGravity(Gravity.CENTER);
        h.addView(hl, lp(-1, -2));
        heard = text("", 22, TEXT, true);
        heard.setGravity(Gravity.CENTER);
        heard.setLineSpacing(0, 1.2f);
        h.addView(heard, lp(-1, -2));
        c.addView(h);
        steps = col(10);
        steps.setPadding(dp(16), dp(16), dp(16), dp(16));
        steps.setBackground(shape(BG, 18));
        c.addView(steps, lp(-1, -2));
        LinearLayout btns = row(10);
        LinearLayout stop = button(null, "그만", CARD2, TEXT, 26, 15);
        stopBtn = (TextView) stop.getChildAt(0);
        tap(stop, new Runnable() { public void run() {
            ClaudeAgent a = agent;
            if (a != null && !a.isCancelled()) { a.cancel(); stopBtn.setText("멈추는 중…"); }
            else if (a == null) closeSheet();
        }});
        btns.addView(stop, weighted(52));
        LinearLayout again = button("mic", "다시 말하기", ACCENT, INK, 26, 15);
        tap(again, new Runnable() { public void run() { listen(); } });
        btns.addView(again, weighted(52));
        c.addView(btns, lp(-1, dp(52)));

        dim.addView(c, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        return dim;
    }

    private void openSheet(String said) {
        heard.setText("\"" + said + "\"");
        stepLines.clear();
        renderSteps(true);
        stopBtn.setText("그만");
        sheet.setVisibility(View.VISIBLE);
        bars.start();
    }

    private void closeSheet() {
        bars.stop();
        sheet.setVisibility(View.GONE);
    }

    private void addStep(final String line) {
        ui.post(new Runnable() { public void run() { stepLines.add(line); renderSteps(agent != null); }});
    }

    /** Lines are "S|step", "M|Claude's words" or "E|problem". The newest step shows a clock while working. */
    private void renderSteps(boolean working) {
        steps.removeAllViews();
        if (stepLines.isEmpty()) {
            steps.addView(stepRow("clock", working ? "무슨 뜻인지 생각하는 중…" : "끝났어요", ACCENT));
            return;
        }
        int from = Math.max(0, stepLines.size() - 6);
        for (int i = from; i < stepLines.size(); i++) {
            String l = stepLines.get(i);
            boolean tagged = l.length() > 2 && l.charAt(1) == '|';
            String kind = tagged ? l.substring(0, 1) : "M";
            String body = tagged ? l.substring(2) : l;
            boolean newest = i == stepLines.size() - 1;
            if (kind.equals("E")) steps.addView(stepRow("warn", body, WARN));
            else if (kind.equals("S") && newest && working) steps.addView(stepRow("clock", body + "…", ACCENT));
            else if (kind.equals("S")) steps.addView(stepRow("check", body, TEXT));
            else steps.addView(stepRow(null, body, SUB));
        }
    }

    private View stepRow(String icon, String s, int color) {
        LinearLayout r = row(10);
        if (icon != null) r.addView(new Icon(this, icon, icon.equals("check") ? GREEN : color), lp(dp(18), dp(18)));
        r.addView(text(s, 14, color, false), new LinearLayout.LayoutParams(0, -2, 1));
        return r;
    }

    private void finishAgent() {
        ui.post(new Runnable() { public void run() {
            agent = null;
            bars.stop();
            renderSteps(false);
            stopBtn.setText("닫기");
            String result = "";
            for (int i = stepLines.size() - 1; i >= 0; i--) {
                String l = stepLines.get(i);
                if (l.startsWith("M|") || l.startsWith("E|")) { result = l.substring(2); break; }
            }
            caption.setText("최근: \"" + lastSaid + "\"" + (result.isEmpty() ? "" : " · " + result));
        }});
    }

    // ================================================================== settings
    private void settings() {
        LinearLayout box = col(4);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        TextView kl = new TextView(this); kl.setText("Claude API 키 (sk-ant-…)"); kl.setTextSize(12);
        box.addView(kl);
        final EditText key = new EditText(this);
        key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setText(prefs.getString("apiKey", ""));
        box.addView(key);
        TextView ml = new TextView(this); ml.setText("말로 조작할 때 쓰는 모델"); ml.setTextSize(12); ml.setPadding(0, dp(12), 0, 0);
        box.addView(ml);
        final RadioGroup g = new RadioGroup(this);
        final RadioButton haiku = new RadioButton(this); haiku.setText("하이쿠: 빠르고 저렴 (추천)"); haiku.setId(View.generateViewId());
        final RadioButton sonnet = new RadioButton(this); sonnet.setText("소넷: 여러 단계 요청에 더 정확, 느리고 비쌈"); sonnet.setId(View.generateViewId());
        g.addView(haiku); g.addView(sonnet);
        g.check(SONNET.equals(prefs.getString("model", DEFAULT_MODEL)) ? sonnet.getId() : haiku.getId());
        box.addView(g);
        final AlertDialog[] self = {null};
        {   // the floating bubble: turn on again after it was dragged off or long-pressed off
            final boolean on = Bubble.wanted(this) && Bubble.allowed(this);
            LinearLayout bb = button(null, on ? "화면 버블 끄기" : "화면 버블 켜기", CARD2, TEXT, 16, 14);
            tap(bb, new Runnable() { public void run() {
                if (self[0] != null) self[0].dismiss();
                if (on) { Bubble.setOn(MainActivity.this, false); Toast.makeText(MainActivity.this, "버블을 껐어요", Toast.LENGTH_SHORT).show(); }
                else bubbleOn();
            } });
            LinearLayout.LayoutParams bl = lp(-1, dp(44)); bl.topMargin = dp(12);
            box.addView(bb, bl);
        }
        {   // always here: 단지 opens its port only while its pairing screen is up, so the app can't always see it
            LinearLayout dj = button(null, danjiPaired() ? "단지와 다시 연결" : "단지와 연결", CARD2, TEXT, 16, 14);
            tap(dj, new Runnable() { public void run() { if (self[0] != null) self[0].dismiss(); pairDanji(); } });
            LinearLayout.LayoutParams dl = lp(-1, dp(44)); dl.topMargin = dp(12);
            box.addView(dj, dl);
        }
        self[0] = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("설정").setView(box)
                .setPositiveButton("저장", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    prefs.edit().putString("apiKey", key.getText().toString().trim())
                            .putString("model", g.getCheckedRadioButtonId() == sonnet.getId() ? SONNET : HAIKU).apply();
                }})
                .setNeutralButton("진짜 방향키", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { keysMenu(); } })
                .setNegativeButton("취소", null).create();
        self[0].show();
    }

    // ================================================================== voice + Claude
    private void listen() {
        if (agent != null) { addStep("M|아직 앞의 요청을 처리하고 있어요"); return; }
        // paired with the new 단지 on this device: the phone only hears, 단지 answers on the TV (no API key needed)
        voiceToDanji = danjiPaired() && danjiHere && danjiHost != null && danjiHost.equals(conn.host());
        if (voiceToDanji) toDanji("start", null, false);   // 단지 comes up and pauses the video so the phone hears better
        else if (prefs.getString("apiKey", "").isEmpty()) { caption.setText("설정에서 Claude API 키를 먼저 넣어 주세요"); settings(); return; }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, voiceToDanji ? "단지에게 말해 주세요" : "TV에 시킬 일을 말해 주세요");
        try { startActivityForResult(i, REQ_VOICE); }
        catch (ActivityNotFoundException e) {
            caption.setText("음성 인식 앱이 없어요. Google 앱을 설치해 주세요");
            if (voiceToDanji) toDanji("stop", null, false);
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_VOICE) return;
        ArrayList<String> r = res == RESULT_OK && data != null ? data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) : null;
        String heard = r == null || r.isEmpty() ? "" : r.get(0).trim();
        if (voiceToDanji) {
            // to 단지 only: never to the receiver, and never again to Claude if this fails (it could run twice)
            if (heard.isEmpty()) toDanji("stop", null, false);
            else { lastSaid = heard; caption.setText("“" + heard + "” · 단지에게 전하는 중"); toDanji("text", heard.length() > 500 ? heard.substring(0, 500) : heard, true); }
            return;
        }
        if (heard.isEmpty()) return;
        final String said = heard;
        lastSaid = said;
        String model = prefs.getString("model", DEFAULT_MODEL);
        if (!HAIKU.equals(model) && !SONNET.equals(model)) model = DEFAULT_MODEL;   // older free-text setting
        final ClaudeAgent a = new ClaudeAgent(conn, prefs.getString("apiKey", ""), model,
                new ClaudeAgent.Log() { public void line(String s) { addStep(s); } });
        agent = a;
        openSheet(said);
        new Thread(new Runnable() { public void run() {
            try {
                if (appList.isEmpty()) loadAppsSync();
                a.run(said, appList);
            } finally { finishAgent(); }
        }}).start();
    }

    private void loadAppsSync() {
        String r = conn.callBlocking("apps");
        if (r.startsWith("err")) return;
        StringBuilder sb = new StringBuilder();
        for (String line : r.split("\n")) { String[] p = line.split("\t"); if (p.length == 2) sb.append(p[0]).append('=').append(p[1]).append('\n'); }
        appList = sb.toString();
    }

    // phone volume keys control the TV while this app is open
    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_UP) { conn.send("vol up"); return true; }
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN) { conn.send("vol down"); return true; }
        return super.onKeyDown(code, e);
    }

    @Override public void onBackPressed() {
        if (sheet.getVisibility() == View.VISIBLE && agent == null) { closeSheet(); return; }
        if (connectView.getVisibility() == View.VISIBLE && connected) { hideConnect(); return; }
        super.onBackPressed();
    }
}
