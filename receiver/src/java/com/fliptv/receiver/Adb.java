package com.fliptv.receiver;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A tiny ADB client that talks to this device's own adbd on 127.0.0.1:5555 (network debugging).
 * Once the user allows it on screen, the receiver can run "input keyevent" and "input tap", which
 * act like a real remote in every app, also on Android 11 where an accessibility service can't send keys.
 * Only fixed "input ..." lines built from numbers are ever sent; nothing from the network reaches the shell.
 */
final class Adb {
    static final int PORT = 5555;
    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f,
            CLSE = 0x45534c43, WRTE = 0x45545257, STLS = 0x534c5453;
    private static final int VERSION = 0x01000000, MAXDATA = 4096;
    private static final byte[] SHA1_PREFIX = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    // off · connecting · needs-allow · ready · no-port · denied · error
    volatile String state = "off";
    private volatile boolean enabled;
    private final Context ctx;
    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>();
    private Thread worker;
    private Socket sock;
    private DataInputStream in;
    private OutputStream out;
    private int localId = 0, remoteId = 0;

    Adb(Context c) { ctx = c.getApplicationContext(); }

    boolean ready() { return "ready".equals(state); }

    synchronized void start() {
        enabled = true;
        if (worker != null && worker.isAlive()) return;
        worker = new Thread(new Runnable() { public void run() { loop(); } }, "fliptv-adb");
        worker.start();
    }

    synchronized void stop() {
        enabled = false;
        state = "off";
        closeSock();
        if (worker != null) worker.interrupt();
    }

    /** Queues one shell line. Repeats of the same key are dropped when the TV falls behind. */
    void run(String line) {
        if (!ready()) return;
        if (queue.size() > 6 && line.startsWith("input keyevent ")) return;
        // scrolling sends many small swipes; while one is still waiting, newer ones would only pile up
        if (line.startsWith("input swipe ")) for (String q : queue) if (q.startsWith("input swipe ")) return;
        queue.offer(line);
    }

    // ------------------------------------------------------------------ connection loop
    private void loop() {
        while (enabled) {
            try {
                state = "connecting";
                connect();
                state = "ready";
                serve();
            } catch (ConnectException e) {
                state = "no-port";
            } catch (InterruptedException e) {
                break;
            } catch (Exception e) {
                // closed while the dialog was up: the user said no (or closed it). Don't ask again by ourselves.
                if ("needs-allow".equals(state)) { state = "denied"; enabled = false; }
                else if (!"no-port".equals(state)) state = "error";
            }
            closeSock();
            if (!enabled) break;
            try { Thread.sleep("no-port".equals(state) ? 15000 : 4000); } catch (InterruptedException e) { break; }
        }
        if (!enabled && !"denied".equals(state)) state = "off";
    }

    private void connect() throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress("127.0.0.1", PORT), 2000);
        s.setTcpNoDelay(true);
        sock = s;
        in = new DataInputStream(s.getInputStream());
        out = s.getOutputStream();
        KeyPair kp = keys();
        send(CNXN, VERSION, MAXDATA, "host::\0".getBytes("UTF-8"));
        boolean signed = false;
        s.setSoTimeout(10000);
        while (true) {
            Msg m;
            try { m = read(); }
            catch (java.net.SocketTimeoutException e) {
                if ("needs-allow".equals(state)) { s.setSoTimeout(10000); continue; }   // the dialog is still open on screen
                throw e;
            }
            if (m.cmd == STLS) throw new IOException("tls");
            if (m.cmd == CNXN) break;
            if (m.cmd == AUTH && m.arg0 == 1) {
                if (!signed) {
                    signed = true;
                    send(AUTH, 2, 0, sign(kp.getPrivate(), m.data));
                } else {
                    // our key is new to this device: show the "Allow debugging?" dialog and wait
                    send(AUTH, 3, 0, publicKey((RSAPublicKey) kp.getPublic()));
                    state = "needs-allow";
                    s.setSoTimeout(10000);
                }
            }
        }
        s.setSoTimeout(0);
        openShell();
    }

    private void openShell() throws IOException {
        localId++;
        remoteId = 0;
        send(OPEN, localId, 0, "shell:\0".getBytes("UTF-8"));
        while (remoteId == 0) {
            Msg m = read();
            if (m.cmd == OKAY && m.arg1 == localId) remoteId = m.arg0;
            else if (m.cmd == CLSE) throw new IOException("shell refused");
        }
    }

    private void serve() throws Exception {
        while (enabled) {
            String line = queue.poll(30, TimeUnit.SECONDS);
            if (line == null) { drain(); continue; }
            // Each "input" starts a new program on the TV (about half a second), so keys that
            // piled up while it ran go out together in one "input keyevent a b c".
            if (line.startsWith("input keyevent ")) {
                StringBuilder keys = new StringBuilder(line);
                int n = 1;
                String next;
                while (n < 8 && (next = queue.peek()) != null && next.startsWith("input keyevent ")) {
                    queue.poll();
                    keys.append(next.substring("input keyevent".length()));
                    n++;
                }
                line = keys.toString();
            }
            send(WRTE, localId, remoteId, (line + "\n").getBytes("UTF-8"));
            boolean acked = false;
            sock.setSoTimeout(5000);
            while (!acked) {
                Msg m = read();
                if (m.cmd == OKAY && m.arg1 == localId) acked = true;
                else if (m.cmd == WRTE) send(OKAY, localId, remoteId, new byte[0]);   // shell echo / output
                else if (m.cmd == CLSE) { openShell(); acked = true; }
            }
            sock.setSoTimeout(0);
        }
    }

    /** Answers shell output that arrived while idle, without blocking. */
    private void drain() throws IOException {
        while (in.available() >= 24) {
            Msg m = read();
            if (m.cmd == WRTE) send(OKAY, localId, remoteId, new byte[0]);
            else if (m.cmd == CLSE) openShell();
        }
    }

    private void closeSock() {
        try { if (sock != null) sock.close(); } catch (IOException ignored) {}
        sock = null;
        queue.clear();
    }

    // ------------------------------------------------------------------ wire format
    static final class Msg { int cmd, arg0, arg1; byte[] data; }

    private synchronized void send(int cmd, int a0, int a1, byte[] data) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        h.putInt(cmd).putInt(a0).putInt(a1).putInt(data.length).putInt(sum).putInt(cmd ^ 0xffffffff);
        out.write(h.array());
        out.write(data);
        out.flush();
    }

    private Msg read() throws IOException {
        byte[] hb = new byte[24];
        in.readFully(hb);
        ByteBuffer h = ByteBuffer.wrap(hb).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = h.getInt(); m.arg0 = h.getInt(); m.arg1 = h.getInt();
        int len = h.getInt();
        if (len < 0 || len > 1 << 20) throw new IOException("bad length");
        m.data = new byte[len];
        in.readFully(m.data);
        return m;
    }

    // ------------------------------------------------------------------ keys
    private KeyPair keys() throws Exception {
        File priv = new File(ctx.getFilesDir(), "adbkey"), pub = new File(ctx.getFilesDir(), "adbkey.pub");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (priv.exists() && pub.exists()) {
            try {
                return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(readAll(pub))),
                        kf.generatePrivate(new PKCS8EncodedKeySpec(readAll(priv))));
            } catch (Exception ignored) {}
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        writeAll(priv, kp.getPrivate().getEncoded());
        writeAll(pub, kp.getPublic().getEncoded());
        return kp;
    }

    /** adbd sends a 20-byte token and checks it as a SHA-1 digest signed with PKCS#1 v1.5. */
    private static byte[] sign(PrivateKey k, byte[] token) throws Exception {
        byte[] msg = new byte[SHA1_PREFIX.length + token.length];
        System.arraycopy(SHA1_PREFIX, 0, msg, 0, SHA1_PREFIX.length);
        System.arraycopy(token, 0, msg, SHA1_PREFIX.length, token.length);
        try {
            Signature s = Signature.getInstance("NONEwithRSA");
            s.initSign(k);
            s.update(msg);
            return s.sign();
        } catch (Exception e) {
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding");
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, k);
            return c.doFinal(msg);
        }
    }

    /** The public key in Android's own format (RSAPublicKey struct, base64) plus a name. */
    static byte[] publicKey(RSAPublicKey pub) throws IOException {
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(n.mod(r32).modInverse(r32));
        BigInteger rr = BigInteger.ONE.shiftLeft(4096).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64);
        b.putInt(n0inv.intValue());
        b.put(littleEndian(n, 256));
        b.put(littleEndian(rr, 256));
        b.putInt(pub.getPublicExponent().intValue());
        String s = Base64.encodeToString(b.array(), Base64.NO_WRAP) + " fliptv-receiver\0";
        return s.getBytes("UTF-8");
    }

    static byte[] littleEndian(BigInteger v, int len) {
        byte[] be = v.toByteArray(), le = new byte[len];
        for (int i = 0; i < len && i < be.length; i++) le[i] = be[be.length - 1 - i];
        return le;
    }

    private static byte[] readAll(File f) throws IOException {
        InputStream i = new FileInputStream(f);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096]; int n;
        while ((n = i.read(buf)) > 0) bo.write(buf, 0, n);
        i.close();
        return bo.toByteArray();
    }

    private static void writeAll(File f, byte[] d) throws IOException {
        FileOutputStream o = new FileOutputStream(f);
        o.write(d);
        o.close();
    }
}
