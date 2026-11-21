package com.gathin.tvhome;

import android.net.Uri;
import android.util.Base64;
import android.util.Log;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Turns a pan-and-tilt camera over ONVIF (Tapo: port 2020, the same camera account as the stream).
 * Each press is one small RelativeMove, sent off the main thread; presses while one is in flight
 * are dropped so holding an arrow doesn't queue up minutes of movement.
 */
final class Ptz {
    private static final String TAG = "TvHome.Ptz";
    private static final String PROFILE = "profile_1";
    private static final ExecutorService ONE = Executors.newSingleThreadExecutor();
    private static volatile boolean busy;

    private Ptz() {
    }

    /** The ONVIF address for a camera's stream: the same host, port 2020. */
    static String serviceFor(String streamUrl) {
        Uri u = Uri.parse(streamUrl);
        return u.getHost() == null ? null : "http://" + u.getHost() + ":2020/onvif/service";
    }

    static void move(String service, String user, String pass, float x, float y) {
        if (service == null || busy) return;
        busy = true;
        ONE.execute(() -> {
            try {
                String body = "<tptz:RelativeMove><tptz:ProfileToken>" + PROFILE + "</tptz:ProfileToken>"
                        + "<tptz:Translation><tt:PanTilt x=\"" + x + "\" y=\"" + y + "\"/></tptz:Translation>"
                        + "</tptz:RelativeMove>";
                int code = post(service, envelope(user, pass, body));
                if (code != 200) Log.w(TAG, "move: HTTP " + code);
            } catch (Exception e) {
                Log.w(TAG, "move: " + e);
            } finally {
                busy = false;
            }
        });
    }

    /** HTTP POST over a plain socket to the camera on the home network; returns the status code. */
    private static int post(String service, String xml) throws Exception {
        Uri u = Uri.parse(service);
        byte[] body = xml.getBytes(StandardCharsets.UTF_8);
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress(u.getHost(), u.getPort() > 0 ? u.getPort() : 80), 4000);
            s.setSoTimeout(6000);
            OutputStream o = s.getOutputStream();
            String head = "POST " + u.getPath() + " HTTP/1.1\r\nHost: " + u.getHost() + ":" + u.getPort()
                    + "\r\nContent-Type: application/soap+xml; charset=utf-8\r\nContent-Length: " + body.length
                    + "\r\nConnection: close\r\n\r\n";
            o.write(head.getBytes(StandardCharsets.ISO_8859_1));
            o.write(body);
            o.flush();
            InputStream in = s.getInputStream();
            StringBuilder status = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0 && c != '\n') status.append((char) c);
            while (in.read() >= 0) { /* drain */ }
            String[] p = status.toString().split(" ");
            return p.length > 1 ? Integer.parseInt(p[1].trim()) : 0;
        }
    }

    /** A SOAP envelope signed with a WS-Security UsernameToken (password digest), as ONVIF asks. */
    private static String envelope(String user, String pass, String body) throws Exception {
        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        String created = f.format(new Date());
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(nonce);
        sha1.update(created.getBytes(StandardCharsets.UTF_8));
        sha1.update(pass.getBytes(StandardCharsets.UTF_8));
        String digest = Base64.encodeToString(sha1.digest(), Base64.NO_WRAP);
        return "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\""
                + " xmlns:tptz=\"http://www.onvif.org/ver20/ptz/wsdl\" xmlns:tt=\"http://www.onvif.org/ver10/schema\">"
                + "<s:Header><Security s:mustUnderstand=\"1\" xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd\">"
                + "<UsernameToken><Username>" + xml(user) + "</Username>"
                + "<Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest\">"
                + digest + "</Password>"
                + "<Nonce EncodingType=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary\">"
                + Base64.encodeToString(nonce, Base64.NO_WRAP) + "</Nonce>"
                + "<Created xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\">"
                + created + "</Created></UsernameToken></Security></s:Header>"
                + "<s:Body>" + body + "</s:Body></s:Envelope>";
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
