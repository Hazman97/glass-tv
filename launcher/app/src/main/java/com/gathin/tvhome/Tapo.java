package com.gathin.tvhome;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Tapo plugs and power strips on the home network, spoken to directly (the KLAP protocol the Tapo app
 * uses locally): a two-step handshake proves both sides know the Tapo account, then each request is
 * AES-encrypted and signed. Nothing goes through TP-Link's servers. Blocking: call off the main thread.
 * The account's email and password are kept in the launcher's private storage, never in the theme.
 */
final class Tapo {
    /** One switchable socket: a plug, or one outlet of a power strip. */
    static final class Outlet {
        final String host, childId, name;
        final boolean on;

        Outlet(String host, String childId, String name, boolean on) {
            this.host = host;
            this.childId = childId;
            this.name = name;
            this.on = on;
        }
    }

    static final class AuthException extends IOException {
        AuthException() {
            super("the Tapo email or password was not accepted");
        }
    }

    private static final Map<String, Session> SESSIONS = new HashMap<>();

    private Tapo() {
    }

    /** Every switchable socket on this device: its outlets for a power strip, itself for a plug. */
    static List<Outlet> outlets(String host, String email, String password) throws Exception {
        List<Outlet> out = new ArrayList<>();
        JSONObject info = call(host, email, password, new JSONObject().put("method", "get_device_info"));
        JSONObject list;
        try {
            list = call(host, email, password, new JSONObject().put("method", "get_child_device_list"));
        } catch (IOException e) {
            list = null;
        }
        JSONArray kids = list != null ? list.optJSONArray("child_device_list") : null;
        if (kids != null && kids.length() > 0) {
            List<JSONObject> sorted = new ArrayList<>();
            for (int i = 0; i < kids.length(); i++) sorted.add(kids.getJSONObject(i));
            sorted.sort((a, b) -> Integer.compare(a.optInt("position", 0), b.optInt("position", 0)));
            for (JSONObject k : sorted) {
                out.add(new Outlet(host, k.optString("device_id"), nickname(k, "Socket " + k.optInt("position", 0)),
                        k.optBoolean("device_on")));
            }
        } else {
            out.add(new Outlet(host, null, nickname(info, "Plug"), info.optBoolean("device_on")));
        }
        return out;
    }

    static void set(Outlet o, boolean on, String email, String password) throws Exception {
        JSONObject setOn = new JSONObject().put("method", "set_device_info")
                .put("params", new JSONObject().put("device_on", on));
        if (o.childId == null) {
            call(o.host, email, password, setOn);
        } else {
            call(o.host, email, password, new JSONObject().put("method", "control_child")
                    .put("params", new JSONObject().put("device_id", o.childId).put("requestData", setOn)));
        }
    }

    private static String nickname(JSONObject o, String fallback) {
        String n = o.optString("nickname", "");
        if (n.isEmpty()) return fallback;
        try {
            String d = new String(Base64.decode(n, Base64.DEFAULT), StandardCharsets.UTF_8).trim();
            return d.isEmpty() ? fallback : d;
        } catch (IllegalArgumentException e) {
            return n;
        }
    }

    // ---- the protocol -------------------------------------------------------------------------------------

    private static final class Session {
        String cookie;
        byte[] key, iv, sig;
        int seq;
        long expires;
    }

    /** One request, with a fresh handshake when there is no session or the device dropped it. */
    private static synchronized JSONObject call(String host, String email, String password, JSONObject req)
            throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            Session s = SESSIONS.get(host);
            if (s == null || System.currentTimeMillis() > s.expires) {
                s = handshake(host, email, password);
                SESSIONS.put(host, s);
            }
            try {
                return send(host, s, req);
            } catch (AuthException e) {
                throw e;
            } catch (IOException e) {
                SESSIONS.remove(host);
                if (attempt == 1) throw e;
            }
        }
        throw new IOException("unreachable");
    }

    private static Session handshake(String host, String email, String password) throws Exception {
        byte[] local = new byte[16];
        new SecureRandom().nextBytes(local);
        Http r1 = Http.post(host, "/app/handshake1", local, null);
        if (r1.status != 200 || r1.body.length < 48) throw new IOException("handshake1: HTTP " + r1.status);
        byte[] remote = slice(r1.body, 0, 16);
        byte[] serverHash = slice(r1.body, 16, 48);
        byte[] auth = sha256(cat(sha1(utf8(email)), sha1(utf8(password))));
        if (!MessageDigest.isEqual(serverHash, sha256(cat(local, remote, auth)))) throw new AuthException();
        String cookie = r1.cookie;
        Http r2 = Http.post(host, "/app/handshake2", sha256(cat(remote, local, auth)), cookie);
        if (r2.status != 200) throw new IOException("handshake2: HTTP " + r2.status);

        Session s = new Session();
        s.cookie = cookie;
        s.key = slice(sha256(cat(utf8("lsk"), local, remote, auth)), 0, 16);
        byte[] ivFull = sha256(cat(utf8("iv"), local, remote, auth));
        s.iv = slice(ivFull, 0, 12);
        s.seq = ((ivFull[28] & 0xFF) << 24) | ((ivFull[29] & 0xFF) << 16) | ((ivFull[30] & 0xFF) << 8) | (ivFull[31] & 0xFF);
        s.sig = slice(sha256(cat(utf8("ldk"), local, remote, auth)), 0, 28);
        s.expires = System.currentTimeMillis() + 20 * 60 * 1000L;   // devices keep a session for a day; renew sooner
        return s;
    }

    private static JSONObject send(String host, Session s, JSONObject req) throws Exception {
        s.seq++;
        byte[] seqBytes = {(byte) (s.seq >>> 24), (byte) (s.seq >>> 16), (byte) (s.seq >>> 8), (byte) s.seq};
        byte[] iv = cat(s.iv, seqBytes);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(s.key, "AES"), new IvParameterSpec(iv));
        byte[] cipher = c.doFinal(utf8(req.toString()));
        byte[] body = cat(sha256(cat(s.sig, seqBytes, cipher)), cipher);
        Http r = Http.post(host, "/app/request?seq=" + s.seq, body, s.cookie);
        if (r.status != 200 || r.body.length <= 32) throw new IOException("request: HTTP " + r.status);
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(s.key, "AES"), new IvParameterSpec(iv));
        JSONObject res = new JSONObject(new String(c.doFinal(r.body, 32, r.body.length - 32), StandardCharsets.UTF_8));
        int err = res.optInt("error_code", 0);
        if (err != 0) throw new IOException(req.optString("method") + ": error " + err);
        JSONObject result = res.optJSONObject("result");
        return result != null ? result : new JSONObject();
    }

    // ---- bytes ------------------------------------------------------------------------------------------------

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] sha1(byte[] b) throws Exception {
        return MessageDigest.getInstance("SHA-1").digest(b);
    }

    private static byte[] sha256(byte[] b) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(b);
    }

    private static byte[] slice(byte[] b, int from, int to) {
        return java.util.Arrays.copyOfRange(b, from, to);
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    /** A plain-socket HTTP POST: devices on the home network speak plain HTTP, which Android's cleartext
     *  policy blocks for its own HTTP classes; the launcher's internet traffic stays https. */
    private static final class Http {
        int status;
        String cookie;
        byte[] body = new byte[0];

        static Http post(String host, String path, byte[] body, String cookie) throws IOException {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host, 80), 4000);
                s.setSoTimeout(6000);
                OutputStream o = s.getOutputStream();
                StringBuilder h = new StringBuilder();
                h.append("POST ").append(path).append(" HTTP/1.1\r\nHost: ").append(host)
                        .append("\r\nContent-Type: application/octet-stream\r\nContent-Length: ").append(body.length)
                        .append("\r\nConnection: close\r\n");
                if (cookie != null) h.append("Cookie: ").append(cookie).append("\r\n");
                h.append("\r\n");
                o.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
                o.write(body);
                o.flush();
                InputStream in = new java.io.BufferedInputStream(s.getInputStream());
                Http r = new Http();
                String status = line(in);
                String[] p = status.split(" ");
                r.status = p.length > 1 ? Integer.parseInt(p[1].trim()) : 0;
                int length = -1;
                String l;
                while (!(l = line(in)).isEmpty()) {
                    int c = l.indexOf(':');
                    if (c < 0) continue;
                    String k = l.substring(0, c).trim().toLowerCase(Locale.ROOT), v = l.substring(c + 1).trim();
                    if (k.equals("content-length")) length = Integer.parseInt(v);
                    else if (k.equals("set-cookie")) r.cookie = v.split(";")[0];
                }
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((length < 0 || b.size() < length) && (n = in.read(buf)) > 0) b.write(buf, 0, n);
                r.body = b.toByteArray();
                return r;
            }
        }

        private static String line(InputStream in) throws IOException {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0 && c != '\n') if (c != '\r') sb.append((char) c);
            return sb.toString();
        }
    }
}
