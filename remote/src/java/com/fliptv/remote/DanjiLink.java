package com.fliptv.remote;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Talking straight to the new 단지 (app.danji.two) on TCP 8798, from the 단지 channel's
 * "폰말하기-규격.md" (v1). Pairing: P-256 ECDH with a commitment, a 6-digit code shown on the phone
 * and the TV, a person presses A on the TV. After that each message is one AES-256-GCM box.
 * Everything here blocks, so call it off the UI thread. The saved pairing (id + key) is a secret:
 * keep it in this app's own preferences (allowBackup=false) and never log it or what was said.
 * No secret lives in this file; HEAD is the fixed X.509 prefix of a P-256 public key.
 */
public final class DanjiLink {
    public static final int PORT = 8798;

    /** Shows the six digits on the phone (called on the network thread). */
    public interface Show { void code(String six); }

    /** why: away, closed, busy, full, no, late, bad, pair (pair again), old, asleep, text, op, version */
    public static final class Fail extends Exception {
        public final String why;
        Fail(String w) { super(w); why = w; }
    }

    private static final byte[] HEAD = Base64.getDecoder().decode("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE");

    /** null when no new 단지 answers at that address (the living-room TV, say); else whether its pairing screen is open. */
    public static Boolean hello(String host, int port) {
        try (Socket s = open(host, port, 1500, 3000)) {
            put(s, new JSONObject().put("v", 1).put("op", "hello"));
            JSONObject r = get(s.getInputStream());
            return "danji-two".equals(r.optString("app")) ? r.optBoolean("open") : null;
        } catch (IOException | JSONException | RuntimeException e) { return null; }
    }

    /** Pairs: shows the code, then waits (up to 95 s) for A on the TV. Returns the text to save and pass to send. */
    public static String pair(String host, int port, String phoneName, Show show) throws Fail {
        try (Socket s = open(host, port, 2500, 12000)) {
            SecureRandom rnd = new SecureRandom();
            InputStream in = new BufferedInputStream(s.getInputStream());
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"), rnd);
            KeyPair mine = g.generateKeyPair();
            byte[] pp = mine.getPublic().getEncoded(), np = new byte[16];
            rnd.nextBytes(np);
            put(s, new JSONObject().put("v", 1).put("op", "pair").put("name", phoneName).put("commit", b64(sha(pp, np))));
            JSONObject r = ok(get(in));
            byte[] pd = un(r.getString("pk")), nd = un(r.getString("n"));
            if (nd.length != 16 || !good(pd)) throw new Fail("bad");
            byte[] h = sha(utf("danji-two code v1"), pp, pd, np, nd);
            long n = (h[0] & 255L) << 24 | (h[1] & 255) << 16 | (h[2] & 255) << 8 | h[3] & 255;
            show.code(String.format(Locale.US, "%06d", n % 1000000));
            put(s, new JSONObject().put("pk", b64(pp)).put("n", b64(np)));
            s.setSoTimeout(95000);
            r = ok(get(in));
            String id = r.getString("id");
            KeyAgreement a = KeyAgreement.getInstance("ECDH");
            a.init(mine.getPrivate());
            a.doPhase(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(pd)), true);
            // HKDF-SHA256: extract with salt = SHA256(Pp|Pd|Np|Nd), expand one block with info "danji-two phone v1"
            byte[] key = mac(mac(sha(pp, pd, np, nd), a.generateSecret()), utf("danji-two phone v1"), new byte[]{1});
            if (!MessageDigest.isEqual(mac(key, utf("danji-two ok " + id)), un(r.getString("tag")))) throw new Fail("bad");
            return new JSONObject().put("id", id).put("key", b64(key)).toString();
        } catch (IOException e) { throw new Fail("away"); }
        catch (JSONException | GeneralSecurityException | RuntimeException e) { throw new Fail("bad"); }
    }

    private static long last;   // grows with every message, even if the clock steps back while the app runs
    private static synchronized long seq() { return last = Math.max(last + 1, System.currentTimeMillis()); }

    /** what: start (talk button pressed), text (what was heard), stop (gave up), ping. Throws Fail when 단지 didn't take it. */
    public static void send(String host, int port, String saved, String what, String text) throws Fail {
        try (Socket s = open(host, port, 2500, 8000)) {
            JSONObject p = new JSONObject(saved);
            String id = p.getString("id");
            byte[] key = un(p.getString("key")), iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            long n = seq();
            JSONObject m = new JSONObject().put("seq", n).put("do", what);
            if (text != null) m.put("text", text);
            put(s, new JSONObject().put("v", 1).put("op", "box").put("id", id).put("iv", b64(iv))
                    .put("data", b64(box(Cipher.ENCRYPT_MODE, key, iv, utf(m.toString()), id, "up"))));
            JSONObject r = ok(get(s.getInputStream()));
            JSONObject o = new JSONObject(new String(box(Cipher.DECRYPT_MODE, key, un(r.getString("iv")), un(r.getString("data")), id, "down"), StandardCharsets.UTF_8));
            if (o.getLong("seq") != n) throw new Fail("bad");
            if (!o.getBoolean("ok")) throw new Fail(o.optString("why", "bad"));
        } catch (IOException e) { throw new Fail("away"); }
        catch (JSONException | GeneralSecurityException | RuntimeException e) { throw new Fail("bad"); }
    }

    // ---------- plumbing ----------
    private static Socket open(String host, int port, int connect, int read) throws IOException {
        Socket s = new Socket();
        try { s.connect(new InetSocketAddress(host, port), connect); s.setSoTimeout(read); s.setTcpNoDelay(true); return s; }
        catch (IOException | RuntimeException e) { s.close(); throw e; }
    }
    private static void put(Socket s, JSONObject o) throws IOException { s.getOutputStream().write(utf(o + "\n")); s.getOutputStream().flush(); }
    private static JSONObject get(InputStream i) throws IOException, JSONException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (int b; (b = i.read()) != '\n'; ) { if (b < 0 || o.size() >= 16384) throw new IOException("line"); o.write(b); }
        return new JSONObject(new String(o.toByteArray(), StandardCharsets.UTF_8));
    }
    private static JSONObject ok(JSONObject r) throws Fail { if (!r.optBoolean("ok")) throw new Fail(r.optString("why", "bad")); return r; }
    private static byte[] utf(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static String b64(byte[] b) { return Base64.getEncoder().encodeToString(b); }
    private static byte[] un(String s) { return Base64.getDecoder().decode(s); }
    private static byte[] sha(byte[]... p) throws GeneralSecurityException { MessageDigest d = MessageDigest.getInstance("SHA-256"); for (byte[] b : p) d.update(b); return d.digest(); }
    private static byte[] mac(byte[] key, byte[]... p) throws GeneralSecurityException { Mac m = Mac.getInstance("HmacSHA256"); m.init(new SecretKeySpec(key, "HmacSHA256")); for (byte[] b : p) m.update(b); return m.doFinal(); }
    private static byte[] box(int mode, byte[] key, byte[] iv, byte[] data, String id, String way) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(utf("danji-two|1|" + id + "|" + way));
        return c.doFinal(data);
    }
    /** 단지's key must be an uncompressed P-256 point that lies on the curve. */
    private static boolean good(byte[] pk) {
        if (pk.length != 91) return false;
        for (int i = 0; i < 27; i++) if (pk[i] != HEAD[i]) return false;
        BigInteger p = new BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16),
                b = new BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16),
                x = new BigInteger(1, Arrays.copyOfRange(pk, 27, 59)), y = new BigInteger(1, Arrays.copyOfRange(pk, 59, 91));
        return x.compareTo(p) < 0 && y.compareTo(p) < 0
                && y.multiply(y).mod(p).equals(x.pow(3).subtract(x.multiply(BigInteger.valueOf(3))).add(b).mod(p));
    }
}
