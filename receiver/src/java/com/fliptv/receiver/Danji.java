package com.fliptv.receiver;

import android.content.ContentProviderClient;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.RemoteException;

/**
 * While the "단지" app (app.danji) shows on the TV, remote lines go to it instead of the phone's own
 * screen: 단지 draws on the HDMI display, where our cursor and touches don't reach.
 * Talks to content://app.danji.remote with call("state") and call("line", line); answers "ok", "pass",
 * "off" or "err ...". Never called while 단지 is off (calling would start the app), and only after
 * checking that app.danji carries 단지's own signing certificate. Lines are never logged.
 */
class Danji {
    static final String PKG = "app.danji";
    private static final Uri STATE = Uri.parse("content://app.danji.remote/state");
    private static final String CERT = "6b9a6b87a26ed2d6c9a5ce50dec9ffff11fa807fbe3bddf8380eb8d933ab1a4a";

    private final Context c;
    private final HandlerThread thread = new HandlerThread("fliptv-danji");
    private final Handler bg;
    private ContentProviderClient client;
    private ContentObserver observer;
    private volatile boolean on, trusted;

    Danji(Context c) {
        this.c = c.getApplicationContext();
        thread.start();
        bg = new Handler(thread.getLooper());
        check();
    }

    /** At start and whenever a 단지 window comes up: (re)learn whether 단지 is on the TV. */
    void check() {
        bg.post(new Runnable() { public void run() {
            trusted = isGenuine();
            if (!trusted) { on = false; drop(); return; }   // not installed, or not the real 단지
            if (observer == null) try {
                observer = new ContentObserver(bg) { @Override public void onChange(boolean self) { refresh(); } };
                c.getContentResolver().registerContentObserver(STATE, false, observer);
            } catch (RuntimeException e) { observer = null; }
            refresh();
        }});
    }

    void stop() {
        on = false;
        try { if (observer != null) c.getContentResolver().unregisterContentObserver(observer); } catch (RuntimeException ignored) {}
        drop();
        thread.quitSafely();
    }

    private void refresh() {
        on = trusted && "on".equals(call("state", null));
        if (!on) drop();
    }

    /** 단지's answer when it took the line ("ok" or "err ..."), else null: the receiver goes on as before. */
    String send(String line) {
        if (!on) return null;
        String r = call("line", line);
        if (r == null || r.equals("off")) { on = false; drop(); return null; }
        return r.equals("pass") ? null : r;
    }

    private boolean isGenuine() {
        if (Build.VERSION.SDK_INT < 28) return false;
        try { return c.getPackageManager().hasSigningCertificate(PKG, hex(CERT), PackageManager.CERT_INPUT_SHA256); }
        catch (RuntimeException e) { return false; }
    }

    private synchronized String call(String method, String arg) {
        if (!trusted) return null;
        for (int i = 0; i < 2; i++) {
            try {
                // the "unstable" client: if 단지 dies mid-call, the receiver doesn't die with it
                if (client == null) client = c.getContentResolver().acquireUnstableContentProviderClient(STATE);
                if (client == null) return null;
                Bundle b = client.call(method, arg, null);
                return b == null ? null : b.getString("r");
            } catch (RemoteException | RuntimeException e) {
                dropLocked();   // 단지 just closed or was reinstalled: try once more with a new client
            }
        }
        return null;
    }

    private synchronized void drop() { dropLocked(); }
    private void dropLocked() {
        if (client != null) { try { client.close(); } catch (RuntimeException ignored) {} }
        client = null;
    }

    static byte[] hex(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        return b;
    }
}
