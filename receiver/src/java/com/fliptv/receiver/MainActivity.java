package com.fliptv.receiver;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

public class MainActivity extends Activity {
    private TextView status;
    private Button keepBtn;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(48, 48, 48, 48);
        root.setBackgroundColor(Color.rgb(16, 24, 48));

        TextView title = new TextView(this);
        title.setText("플립TV 수신기");
        title.setTextSize(30);
        title.setTextColor(Color.WHITE);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(20);
        status.setTextColor(Color.rgb(220, 228, 255));
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, 32, 0, 32);
        root.addView(status);

        Button a11y = button("접근성 설정 열기");
        a11y.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }});
        root.addView(a11y);

        keepBtn = button("");
        keepBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            boolean on = !RemoteService.prefs(MainActivity.this).getBoolean("keepOn", true);
            RemoteService.prefs(MainActivity.this).edit().putBoolean("keepOn", on).apply();
            RemoteService s = RemoteService.instance;
            if (s != null) s.applyKeepScreenOn();
            refresh();
        }});
        root.addView(keepBtn);

        Button info = button("앱 정보 (제한된 설정 허용)");
        info.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }});
        root.addView(info);

        setContentView(root);
        a11y.requestFocus();
    }

    private Button button(String t) {
        Button b = new Button(this);
        b.setText(t);
        b.setTextSize(18);
        b.setAllCaps(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 12;
        b.setLayoutParams(lp);
        return b;
    }

    @Override protected void onResume() { super.onResume(); refresh(); }

    private void refresh() {
        boolean on = RemoteService.instance != null;
        String ip = localIp();
        StringBuilder sb = new StringBuilder();
        sb.append(on ? "● 켜짐: 리모컨 앱에서 '찾기'를 누르세요" : "○ 꺼짐: 접근성 설정 > 설치된 앱 > 플립TV 수신기를 켜 주세요");
        sb.append("\n\n이 기기 주소: ").append(ip == null ? "와이파이 연결 안 됨" : ip + "  (포트 " + RemoteService.TCP_PORT + ")");
        if (on && !RemoteService.lastClient.isEmpty()) sb.append("\n마지막 연결: ").append(RemoteService.lastClient);
        status.setText(sb.toString());
        keepBtn.setText(RemoteService.prefs(this).getBoolean("keepOn", true) ? "화면 항상 켜기: 켬" : "화면 항상 켜기: 끔");
    }

    static String localIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String name = ni.getName();
                        if (name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap")) return a.getHostAddress();
                    }
            }
        } catch (Exception ignored) {}
        return null;
    }
}
