package com.fliptv.receiver;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Talks to the TV's own "Android TV Remote Service" (the one the Google TV phone app uses), so keys
 * are pressed by the system itself in every app, Netflix and the TV home included, without network debugging.
 * Pairing (port 6467) happens once: the TV shows a 6-character code, the user types it on the phone remote.
 * After that the receiver keeps a link on port 6466 and sends Android key codes.
 * Plain Java (no Android classes) so it can be tested on a computer.
 */
final class AtvRemote {
    interface Store { File dir(); boolean paired(); void setPaired(boolean p); }

    static final int PAIR_PORT = 6467, REMOTE_PORT = 6466;

    // off · pairing · needs-code · checking-code · connecting · ready · no-service · wrong-code · error
    volatile String state = "off";
    volatile String host;
    private volatile boolean refused;   // last open(): a TLS port answered but turned our certificate down
    private final Store store;
    private volatile boolean enabled;
    private final LinkedBlockingQueue<String> codes = new LinkedBlockingQueue<>();
    private Thread pairThread, linkThread;
    private volatile SSLSocket link;
    private OutputStream linkOut;

    AtvRemote(Store s) { store = s; }

    // ---- step log, read with "atv log" (also printed to logcat as System.out)
    private final java.util.ArrayDeque<String> logs = new java.util.ArrayDeque<>();
    void log(String m) {
        String line = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT).format(new java.util.Date()) + " " + m;
        System.out.println("FlipTV-atv " + line);
        synchronized (logs) { logs.addLast(line); while (logs.size() > 60) logs.removeFirst(); }
    }
    String logText() { synchronized (logs) { StringBuilder b = new StringBuilder(); for (String l : logs) b.append(l).append('\n'); return b.toString(); } }
    static String why(Throwable e) { String m = e.getClass().getSimpleName() + ": " + e.getMessage(); Throwable c = e.getCause(); if (c != null && c != e) m += " / " + c.getClass().getSimpleName() + ": " + c.getMessage(); return m; }

    boolean ready() { return "ready".equals(state); }
    private volatile long readyAt;   // the TV makes its virtual remote a moment after we connect

    // ------------------------------------------------------------------ public control
    /** Connects with the saved pairing, if there is one. */
    synchronized void start() {
        enabled = true;
        if (!store.paired()) { state = "off"; return; }
        startLink();
    }

    synchronized void stop() {
        enabled = false;
        state = "off";
        closeQuiet(link);
        if (pairThread != null) pairThread.interrupt();
        if (linkThread != null) linkThread.interrupt();
    }

    /** Starts pairing: the TV shows a code, then {@link #code} finishes it. */
    synchronized void pair() {
        enabled = true;
        if (pairThread != null && pairThread.isAlive()) return;
        codes.clear();
        pairThread = new Thread(new Runnable() { public void run() { pairLoop(); } }, "fliptv-atv-pair");
        pairThread.start();
    }

    void code(String c) { codes.offer(c.trim().toUpperCase()); }

    /** One short press of an Android key code. */
    boolean key(int code) {
        SSLSocket s = link;
        if (s == null || !ready()) return false;
        long wait = readyAt - System.currentTimeMillis();
        if (wait > 0) try { Thread.sleep(wait); } catch (InterruptedException ignored) {}
        try {
            write(linkOut, new Pb().msg(10, new Pb().num(1, code).num(2, 3)).bytes());
            return true;
        } catch (IOException e) { closeQuiet(s); return false; }
    }

    // ------------------------------------------------------------------ pairing
    private void pairLoop() {
        state = "pairing";
        SSLSocket s = null;
        try {
            log("pair: open " + PAIR_PORT);
            s = open(PAIR_PORT);
            if (s == null) { state = "no-service"; log("pair: no service"); return; }
            log("pair: connected " + host + " " + s.getSession().getProtocol());
            InputStream in = s.getInputStream(); OutputStream out = s.getOutputStream();
            sendPair(out, 10, new Pb().str(1, "atvremote").str(2, "FlipTV"));
            expect(in, 11);
            Pb enc = new Pb().num(1, 3).num(2, 6);   // hexadecimal, 6 symbols
            sendPair(out, 20, new Pb().msg(1, enc).num(3, 1));
            expect(in, 20);
            sendPair(out, 30, new Pb().msg(1, new Pb().num(1, 3).num(2, 6)).num(2, 1));
            expect(in, 31);
            log("pair: code shown on TV");
            state = "needs-code";
            String c = codes.poll(180, TimeUnit.SECONDS);
            if (c == null) { state = "error code timeout"; return; }
            state = "checking-code";
            RSAPublicKey mine = (RSAPublicKey) cert().getPublicKey();
            RSAPublicKey theirs = (RSAPublicKey) s.getSession().getPeerCertificates()[0].getPublicKey();
            byte[] secret = secret(mine, theirs, c);
            if (secret == null) { state = "wrong-code"; log("pair: code check byte does not match"); return; }
            sendPair(out, 40, new Pb().bin(1, secret));
            Map<Integer, List<Object>> r = read(in);
            log("pair: secret answer status " + status(r) + " fields " + r.keySet());
            if (status(r) != 200 || !r.containsKey(41)) { state = "wrong-code"; return; }
            store.setPaired(true);
            closeQuiet(s); s = null;
            // The TV restarts its remote service right after pairing; give it a moment.
            try { Thread.sleep(2500); } catch (InterruptedException ignored) {}
            startLink();
        } catch (InterruptedException e) {
            state = "off";
        } catch (Exception e) {
            log("pair: failed " + why(e));
            state = "error " + e.getMessage();
        } finally { closeQuiet(s); }
    }

    /** SHA-256 over both public keys and the code's last 4 characters; its first byte must equal the first 2. */
    static byte[] secret(RSAPublicKey client, RSAPublicKey server, String code) throws Exception {
        if (code == null || !code.matches("[0-9A-F]{6}")) return null;
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        h.update(unsigned(client.getModulus()));
        h.update(unsigned(client.getPublicExponent()));
        h.update(unsigned(server.getModulus()));
        h.update(unsigned(server.getPublicExponent()));
        h.update(hex(code.substring(2)));
        byte[] d = h.digest();
        if ((d[0] & 0xff) != Integer.parseInt(code.substring(0, 2), 16)) return null;
        return d;
    }

    private static void sendPair(OutputStream out, int field, Pb body) throws IOException {
        write(out, new Pb().num(1, 2).num(2, 200).msg(field, body).bytes());
    }

    private static void expect(InputStream in, int field) throws IOException {
        Map<Integer, List<Object>> r = read(in);
        if (status(r) != 200) throw new IOException("TV answered " + status(r));
        if (!r.containsKey(field)) throw new IOException("unexpected answer");
    }

    private static int status(Map<Integer, List<Object>> r) {
        List<Object> v = r.get(2);
        return v == null ? 0 : (int) (long) (Long) v.get(0);
    }

    // ------------------------------------------------------------------ remote link
    private synchronized void startLink() {
        if (linkThread != null && linkThread.isAlive()) return;
        linkThread = new Thread(new Runnable() { public void run() { linkLoop(); } }, "fliptv-atv-link");
        linkThread.start();
    }

    private void linkLoop() {
        int fails = 0, refusals = 0;
        while (enabled) {
            state = "connecting";
            SSLSocket s = null;
            try {
                s = open(REMOTE_PORT);
                if (s == null && refused) {
                    // The port answers but turns us down. Right after pairing this can be the TV restarting
                    // its service, so only give up (pairing needed again) after many tries over about a minute.
                    refusals++;
                    log("link: refused " + refusals + "/10");
                    if (refusals >= 10) { store.setPaired(false); enabled = false; state = "needs-pair"; break; }
                } else if (s == null) { state = "no-service"; log("link: no service"); }
                else {
                    s.setSoTimeout(0);
                    InputStream in = s.getInputStream();
                    synchronized (this) { link = s; linkOut = s.getOutputStream(); }
                    fails = 0; refusals = 0;
                    log("link: connected " + host + " " + s.getSession().getProtocol());
                    while (enabled) {
                        Map<Integer, List<Object>> m = read(in);
                        if (!m.containsKey(8)) log("link: got " + m.keySet());
                        if (m.containsKey(1)) {          // remote_configure -> tell the TV who we are
                            write(linkOut, new Pb().msg(1, new Pb().num(1, 622).msg(2, new Pb()
                                    .str(1, "FlipTV").str(2, "FlipTV").num(3, 1).str(4, "1")
                                    .str(5, "com.fliptv.receiver").str(6, "1.7"))).bytes());
                            if (!"ready".equals(state)) readyAt = System.currentTimeMillis() + 2000;
                            state = "ready";
                        } else if (m.containsKey(2)) {   // remote_set_active
                            write(linkOut, new Pb().msg(2, new Pb().num(1, 622)).bytes());
                            state = "ready";
                        } else if (m.containsKey(8)) {   // ping -> pong with the same value
                            long v = 0;
                            Map<Integer, List<Object>> p = parse((byte[]) m.get(8).get(0));
                            if (p.containsKey(1)) v = (Long) p.get(1).get(0);
                            write(linkOut, new Pb().msg(9, new Pb().num(1, v)).bytes());
                        } else if (m.containsKey(3)) {   // remote_error
                            log("link: remote error " + parse((byte[]) m.get(3).get(0)));
                            state = "error remote";
                        }
                    }
                }
            } catch (Exception e) {
                log("link: dropped " + why(e));
            } finally {
                synchronized (this) { if (link == s) link = null; }
                closeQuiet(s);
            }
            if (!enabled) break;
            if ("ready".equals(state) || "connecting".equals(state)) state = "connecting";
            fails++;
            try { Thread.sleep(refusals > 0 ? 5000 : Math.min(30000, 1500L * fails)); } catch (InterruptedException e) { break; }
        }
        if (!enabled && !"needs-pair".equals(state)) state = "off";
    }

    // ------------------------------------------------------------------ TLS
    private SSLSocket open(int port) throws Exception {
        SSLContext ctx = tls();
        List<String> hosts = new ArrayList<>();
        hosts.add("127.0.0.1");
        hosts.addAll(localAddresses());
        if (host != null) hosts.add(0, host);
        refused = false;
        for (String h : new java.util.LinkedHashSet<>(hosts)) {
            for (int tls12 = 0; tls12 < 2; tls12++) {   // second try offers TLS 1.2 only
                Socket raw = new Socket();
                try {
                    raw.connect(new InetSocketAddress(h, port), 2500);
                } catch (IOException e) { closeQuiet(raw); log("open " + h + ":" + port + " tcp " + why(e)); break; }
                try {
                    SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, h, port, true);
                    if (tls12 == 1) s.setEnabledProtocols(new String[]{"TLSv1.2"});
                    s.setSoTimeout(15000);
                    s.startHandshake();
                    host = h;
                    log("tls: " + h + ":" + port + " " + s.getSession().getProtocol() + " " + s.getSession().getCipherSuite()
                            + " sent our certificate: " + (s.getSession().getLocalCertificates() != null));
                    return s;
                } catch (IOException e) {
                    refused = true; closeQuiet(raw);
                    log("open " + h + ":" + port + (tls12 == 1 ? " tls1.2 " : " tls ") + why(e));
                }
            }
        }
        return null;
    }

    static List<String> localAddresses() {
        List<String> r = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a.getAddress().length == 4) r.add(a.getHostAddress());
            }
        } catch (Exception ignored) {}
        return r;
    }

    private SSLContext tls() throws Exception {
        final PrivateKey pk = key();
        final X509Certificate[] chain = {cert()};
        // Always offer our certificate, whatever list of issuers the TV sends; log what it asks for.
        javax.net.ssl.X509ExtendedKeyManager km = new javax.net.ssl.X509ExtendedKeyManager() {
            public String chooseClientAlias(String[] keyType, java.security.Principal[] issuers, Socket socket) {
                log("tls: TV asks for a client certificate, key types " + java.util.Arrays.toString(keyType)
                        + ", issuers " + (issuers == null ? "none" : java.util.Arrays.toString(issuers)));
                return "fliptv";
            }
            public String chooseEngineClientAlias(String[] keyType, java.security.Principal[] issuers, javax.net.ssl.SSLEngine e) {
                return chooseClientAlias(keyType, issuers, null);
            }
            public String chooseServerAlias(String keyType, java.security.Principal[] issuers, Socket socket) { return null; }
            public String[] getClientAliases(String keyType, java.security.Principal[] issuers) { return new String[]{"fliptv"}; }
            public String[] getServerAliases(String keyType, java.security.Principal[] issuers) { return null; }
            public X509Certificate[] getCertificateChain(String alias) { return chain; }
            public PrivateKey getPrivateKey(String alias) { return pk; }
        };
        TrustManager trustAll = new X509TrustManager() {   // the TV's certificate is self-made; the pairing code proves it
            public void checkClientTrusted(X509Certificate[] c, String a) {}
            public void checkServerTrusted(X509Certificate[] c, String a) {}
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(new javax.net.ssl.KeyManager[]{km}, new TrustManager[]{trustAll}, new SecureRandom());
        return ctx;
    }

    // ------------------------------------------------------------------ our key and self-signed certificate
    private PrivateKey keyCache; private X509Certificate certCache;

    private synchronized PrivateKey key() throws Exception { ensureKeys(); return keyCache; }
    private synchronized X509Certificate cert() throws Exception { ensureKeys(); return certCache; }

    private void ensureKeys() throws Exception {
        if (keyCache != null) return;
        File kf = new File(store.dir(), "atv3.key"), cf = new File(store.dir(), "atv3.crt");
        if (!kf.exists() || !cf.exists()) {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            KeyPair kp = g.generateKeyPair();
            byte[] der = selfSigned(kp);
            writeFile(kf, kp.getPrivate().getEncoded());
            writeFile(cf, der);
            store.setPaired(false);
        }
        keyCache = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(readFile(kf)));
        certCache = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(readFile(cf)));
        log("cert: " + certCache.getSubjectX500Principal() + " CA=" + (certCache.getBasicConstraints() >= 0)
                + " from " + certCache.getNotBefore() + " sig " + certCache.getSigAlgName());
    }

    /** A minimal X.509 v3 certificate, CN=FlipTV, signed with its own key (SHA-256 with RSA). */
    static byte[] selfSigned(KeyPair kp) throws Exception {
        byte[] sigAlg = seq(tlv(0x06, new byte[]{0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B}), new byte[]{0x05, 0x00});
        // Same shape as androidtvremote2, which the TCL TV accepts: self-signed, CA:TRUE, pathlen 0.
        // The TV checks our certificate as a trust anchor on port 6466; a non-CA certificate is turned down there.
        byte[] name = seq(tlv(0x31, seq(tlv(0x06, new byte[]{0x55, 0x04, 0x03}), tlv(0x0C, "atvremote".getBytes("UTF-8")))));
        java.text.SimpleDateFormat utc = new java.text.SimpleDateFormat("yyMMddHHmmss'Z'", java.util.Locale.ROOT);
        utc.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        String from = utc.format(new java.util.Date(System.currentTimeMillis() - 86400000L));
        byte[] validity = seq(tlv(0x17, from.getBytes("US-ASCII")), tlv(0x17, "491231235959Z".getBytes("US-ASCII")));
        byte[] basic = seq(tlv(0x06, new byte[]{0x55, 0x1D, 0x13}), new byte[]{0x01, 0x01, (byte) 0xFF},
                tlv(0x04, seq(new byte[]{0x01, 0x01, (byte) 0xFF}, new byte[]{0x02, 0x01, 0x00})));
        byte[] extensions = tlv(0xA3, seq(basic));
        byte[] serial = tlv(0x02, new BigInteger(63, new SecureRandom()).add(BigInteger.ONE).toByteArray());
        byte[] version = tlv(0xA0, tlv(0x02, new byte[]{0x02}));
        byte[] tbs = seq(version, serial, sigAlg, name, validity, name, kp.getPublic().getEncoded(), extensions);
        Signature sg = Signature.getInstance("SHA256withRSA");
        sg.initSign(kp.getPrivate());
        sg.update(tbs);
        byte[] sig = sg.sign();
        byte[] bits = new byte[sig.length + 1];
        System.arraycopy(sig, 0, bits, 1, sig.length);
        return seq(tbs, sigAlg, tlv(0x03, bits));
    }

    static byte[] tlv(int tag, byte[] v) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int n = v.length;
        if (n < 128) o.write(n);
        else if (n < 256) { o.write(0x81); o.write(n); }
        else if (n < 65536) { o.write(0x82); o.write(n >> 8); o.write(n & 0xff); }
        else { o.write(0x83); o.write(n >> 16); o.write((n >> 8) & 0xff); o.write(n & 0xff); }
        o.write(v, 0, n);
        return o.toByteArray();
    }

    static byte[] seq(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return tlv(0x30, o.toByteArray());
    }

    // ------------------------------------------------------------------ protobuf, by hand
    static final class Pb {
        private final ByteArrayOutputStream o = new ByteArrayOutputStream();
        Pb num(int field, long v) { varint(o, (field << 3)); varint(o, v); return this; }
        Pb bin(int field, byte[] b) { varint(o, (field << 3) | 2); varint(o, b.length); o.write(b, 0, b.length); return this; }
        Pb str(int field, String s) { try { return bin(field, s.getBytes("UTF-8")); } catch (IOException e) { throw new RuntimeException(e); } }
        Pb msg(int field, Pb m) { return bin(field, m.bytes()); }
        byte[] bytes() { return o.toByteArray(); }
    }

    static void varint(ByteArrayOutputStream o, long v) {
        while ((v & ~0x7FL) != 0) { o.write((int) ((v & 0x7F) | 0x80)); v >>>= 7; }
        o.write((int) v);
    }

    /** Fields of one message: number -> values (Long for numbers, byte[] for strings/messages). */
    static Map<Integer, List<Object>> parse(byte[] b) throws IOException {
        Map<Integer, List<Object>> r = new HashMap<>();
        int[] p = {0};
        while (p[0] < b.length) {
            long tag = readVarint(b, p);
            int field = (int) (tag >>> 3), wire = (int) (tag & 7);
            Object v;
            if (wire == 0) v = readVarint(b, p);
            else if (wire == 2) {
                int n = (int) readVarint(b, p);
                if (n < 0 || p[0] + n > b.length) throw new IOException("bad message");
                byte[] x = new byte[n]; System.arraycopy(b, p[0], x, 0, n); p[0] += n; v = x;
            } else if (wire == 5) { p[0] += 4; continue; }
            else if (wire == 1) { p[0] += 8; continue; }
            else throw new IOException("bad message");
            List<Object> l = r.get(field);
            if (l == null) { l = new ArrayList<>(); r.put(field, l); }
            l.add(v);
        }
        return r;
    }

    static long readVarint(byte[] b, int[] p) throws IOException {
        long v = 0; int shift = 0;
        while (true) {
            if (p[0] >= b.length || shift > 63) throw new IOException("bad varint");
            int c = b[p[0]++] & 0xff;
            v |= (long) (c & 0x7f) << shift;
            if ((c & 0x80) == 0) return v;
            shift += 7;
        }
    }

    /** Each message is sent as a varint length, then the message. */
    static void write(OutputStream out, byte[] m) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        varint(o, m.length);
        o.write(m, 0, m.length);
        synchronized (out) { out.write(o.toByteArray()); out.flush(); }
    }

    static Map<Integer, List<Object>> read(InputStream in) throws IOException {
        long n = 0; int shift = 0;
        while (true) {
            int c = in.read();
            if (c < 0) throw new IOException("closed");
            n |= (long) (c & 0x7f) << shift;
            if ((c & 0x80) == 0) break;
            shift += 7;
            if (shift > 28) throw new IOException("bad length");
        }
        if (n > 65536) throw new IOException("too big");
        byte[] b = new byte[(int) n];
        int got = 0;
        while (got < n) { int k = in.read(b, got, (int) n - got); if (k < 0) throw new IOException("closed"); got += k; }
        return parse(b);
    }

    // ------------------------------------------------------------------ small helpers
    static byte[] unsigned(BigInteger v) {
        byte[] b = v.toByteArray();
        int i = 0;
        while (i < b.length - 1 && b[i] == 0) i++;
        byte[] r = new byte[b.length - i];
        System.arraycopy(b, i, r, 0, r.length);
        return r;
    }

    static byte[] hex(String s) {
        byte[] r = new byte[s.length() / 2];
        for (int i = 0; i < r.length; i++) r[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return r;
    }

    private static byte[] readFile(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        } finally { in.close(); }
    }

    private static void writeFile(File f, byte[] b) throws IOException {
        FileOutputStream o = new FileOutputStream(f);
        try { o.write(b); } finally { o.close(); }
    }

    private static void closeQuiet(Socket s) { try { if (s != null) s.close(); } catch (Exception ignored) {} }
}
