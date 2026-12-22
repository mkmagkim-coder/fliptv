package com.fliptv.receiver;

import android.inputmethodservice.InputMethodService;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/**
 * "플립TV 키 입력": a keyboard (input method) with no keys of its own. When the user picks it as the
 * TV's keyboard, the system links it to whatever app has focus, so the receiver can hand that app
 * real key events (D-pad, OK) without network debugging. This works on Android 8~12, where an
 * accessibility service has no way to press keys. Home and system keys still go through accessibility.
 */
public class KeyIme extends InputMethodService {
    static volatile KeyIme instance;

    @Override public void onCreate() { super.onCreate(); instance = this; }
    @Override public void onDestroy() { if (instance == this) instance = null; super.onDestroy(); }

    // No on-screen keyboard: text comes from the phone remote.
    @Override public boolean onEvaluateInputViewShown() { return false; }
    @Override public boolean onEvaluateFullscreenMode() { return false; }
    @Override public void onStartInput(EditorInfo attribute, boolean restarting) { super.onStartInput(attribute, restarting); }

    /** True when the system has picked this keyboard and linked it to an app. */
    static boolean ready() {
        KeyIme k = instance;
        return k != null && k.getCurrentInputConnection() != null;
    }

    /** Sends one key press (down + up) to the app that has focus. */
    static boolean key(int code) { return key(code, 0, 0); }

    /** Same, with an input source (e.g. InputDevice.SOURCE_DPAD) and a hold time between down and up. */
    static boolean key(int code, int source, int holdMs) {
        KeyIme k = instance;
        if (k == null) return false;
        InputConnection ic = k.getCurrentInputConnection();
        if (ic == null) return false;
        long t = SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, 0, -1, 0, 0);
        if (source != 0) down.setSource(source);
        boolean a = ic.sendKeyEvent(down);
        if (holdMs > 0) try { Thread.sleep(holdMs); } catch (InterruptedException ignored) {}
        KeyEvent up = new KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, 0, -1, 0, 0);
        if (source != 0) up.setSource(source);
        boolean b = ic.sendKeyEvent(up);
        return a && b;
    }

    /** Types text into the focused field, when there is one; replace clears the field first. */
    static boolean text(String s, boolean append) {
        KeyIme k = instance;
        if (k == null) return false;
        EditorInfo e = k.getCurrentInputEditorInfo();
        InputConnection ic = k.getCurrentInputConnection();
        if (ic == null || e == null || e.inputType == 0) return false;
        if (!append) {
            ic.beginBatchEdit();
            ic.performContextMenuAction(android.R.id.selectAll);
            ic.commitText("", 1);
            ic.endBatchEdit();
        }
        return ic.commitText(s, 1);
    }
}
