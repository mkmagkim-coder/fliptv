package com.fliptv.remote;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Line-based TCP link to the receiver. All network work runs on one background thread, in order. */
public class Conn {
    public static final int TCP_PORT = 8765, UDP_PORT = 8766;

    public interface Listener { void onStatus(boolean connected, String text); }

    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Listener listener;
    private volatile String host;
    private Socket sock;
    private BufferedReader in;
    private OutputStream out;
    private float pdx, pdy;                       // pending mouse movement, merged between sends
    private final AtomicBoolean mouseQueued = new AtomicBoolean(false);

    public Conn(Listener l) { listener = l; }

    public String host() { return host; }

    public void setHost(final String h) {
        exec.execute(new Runnable() { public void run() { close(); host = h; tryConnect(); } });
    }

    public boolean isConnected() { return sock != null && sock.isConnected() && !sock.isClosed(); }

    /** Fire-and-forget command. */
    public void send(final String line) {
        exec.execute(new Runnable() { public void run() { call(line); } });
    }

    /** Mouse deltas are merged so a fast finger never builds a queue. */
    public void mouse(float dx, float dy) {
        synchronized (this) { pdx += dx; pdy += dy; }
        if (mouseQueued.compareAndSet(false, true)) {
            exec.execute(new Runnable() { public void run() {
                float x, y;
                synchronized (Conn.this) { x = pdx; y = pdy; pdx = 0; pdy = 0; }
                mouseQueued.set(false);
                if (x != 0 || y != 0) call("mouse " + Math.round(x) + " " + Math.round(y));
            }});
        }
    }

    /** Blocking call: must run off the UI thread. Returns the reply (multi-line blocks without "end"). */
    public String callBlocking(final String line) {
        final String[] r = new String[1];
        final Object lock = new Object();
        synchronized (lock) {
            exec.execute(new Runnable() { public void run() {
                String v = call(line);
                synchronized (lock) { r[0] = v; lock.notifyAll(); }
            }});
            long end = System.currentTimeMillis() + 15000;
            while (r[0] == null && System.currentTimeMillis() < end) {
                try { lock.wait(500); } catch (InterruptedException e) { break; }
            }
        }
        return r[0] == null ? "err timeout" : r[0];
    }

    // The receiver can be restarted by the TV's memory manager; it is back within a few seconds.
    static final long[] RETRY_MS = {0, 400, 800, 1200, 1600, 2000, 2500};

    private String call(String line) {
        for (int attempt = 0; attempt < RETRY_MS.length; attempt++) {
            if (RETRY_MS[attempt] > 0) { try { Thread.sleep(RETRY_MS[attempt]); } catch (InterruptedException e) { break; } }
            if (!isConnected() && !tryConnect()) continue;
            try {
                out.write((line.replace('\n', ' ') + "\n").getBytes("UTF-8"));
                out.flush();
                String first = in.readLine();
                if (first == null) throw new IOException("closed");
                boolean multi = line.startsWith("apps") || line.startsWith("screen");
                if (!multi || first.startsWith("err")) return first;
                StringBuilder sb = new StringBuilder();
                String l = first;
                while (l != null && !l.equals("end")) { sb.append(l).append('\n'); l = in.readLine(); }
                return sb.toString();
            } catch (IOException e) {
                close();
                listener.onStatus(false, "연결 끊김, 다시 연결 중…");
            }
        }
        return "err not connected";
    }

    private boolean tryConnect() {
        if (host == null || host.isEmpty()) { listener.onStatus(false, "수신기를 찾아 주세요"); return false; }
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, TCP_PORT), 2500);
            s.setTcpNoDelay(true);
            s.setSoTimeout(12000);
            sock = s;
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            out = s.getOutputStream();
            out.write("ping\n".getBytes("UTF-8"));
            out.flush();
            String pong = in.readLine();
            String name = pong != null && pong.startsWith("pong ") ? pong.substring(5) : host;
            listener.onStatus(true, "연결됨: " + name + " (" + host + ")");
            return true;
        } catch (IOException e) {
            close();
            listener.onStatus(false, "연결 실패: " + host);
            return false;
        }
    }

    private void close() {
        try { if (sock != null) sock.close(); } catch (IOException ignored) {}
        sock = null; in = null; out = null;
    }

    /** Quick check that a receiver answers at host. Returns its device name, or null. Blocking. */
    public static String probe(String host) {
        if (host == null || host.isEmpty()) return null;
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, TCP_PORT), 1500);
            s.setSoTimeout(2000);
            OutputStream o = s.getOutputStream();
            o.write("ping\n".getBytes("UTF-8")); o.flush();
            String pong = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8")).readLine();
            return pong != null && pong.startsWith("pong") ? (pong.length() > 5 ? pong.substring(5) : host) : null;
        } catch (IOException e) {
            return null;
        } finally { try { s.close(); } catch (IOException ignored) {} }
    }

    /** UDP broadcast "FLIPTV?" and collect replies for ~1.5 s. Returns "ip\tname" entries. Blocking. */
    public static List<String> discover() {
        List<String> found = new ArrayList<>();
        DatagramSocket ds = null;
        try {
            ds = new DatagramSocket();
            ds.setBroadcast(true);
            ds.setSoTimeout(400);
            byte[] q = "FLIPTV?".getBytes("UTF-8");
            List<InetAddress> targets = new ArrayList<>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses())
                    if (ia.getAddress() instanceof Inet4Address && ia.getBroadcast() != null) targets.add(ia.getBroadcast());
            }
            long end = System.currentTimeMillis() + 1600;
            int round = 0;
            byte[] buf = new byte[256];
            while (System.currentTimeMillis() < end) {
                if (round++ < 3) for (InetAddress t : targets) {
                    try { ds.send(new DatagramPacket(q, q.length, t, UDP_PORT)); } catch (IOException ignored) {}
                }
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    ds.receive(p);
                    String msg = new String(p.getData(), 0, p.getLength(), "UTF-8");
                    if (msg.startsWith("FLIPTV ")) {
                        String[] parts = msg.split(" ", 3);
                        String e = p.getAddress().getHostAddress() + "\t" + (parts.length > 2 ? parts[2] : "");
                        if (!found.contains(e)) found.add(e);
                    }
                } catch (SocketTimeoutException ignored) {}
            }
        } catch (IOException ignored) {
        } finally { if (ds != null) ds.close(); }
        return found;
    }
}
