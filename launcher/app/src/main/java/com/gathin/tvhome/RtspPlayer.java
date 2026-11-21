package com.gathin.tvhome;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A small RTSP client for house cameras: H.264 video over TCP (interleaved), decoded by the TV's own
 * hardware decoder straight onto a surface. No audio. Android's built-in RTSP player stalls or fails on
 * some cameras (Tapo on Amlogic boxes and the emulator); this one asks only for what it needs.
 * One thread per stream; stop() closes the socket and the thread ends.
 */
final class RtspPlayer implements Runnable {
    interface Listener {
        void onFirstFrame();

        void onError(String why);
    }

    private static final String TAG = "TvHome.Rtsp";
    private static final int TIMEOUT_MS = 8000;
    private static final long KEEPALIVE_MS = 25_000;

    private final String url, user, pass;
    private final Surface surface;
    private final Listener listener;
    private volatile boolean stopped;
    private volatile Socket socket;
    private Thread thread;

    private int cseq;
    private String session, authHeader, realm, nonce, contentBase;
    private boolean digest;
    private MediaCodec codec;
    private byte[] sps, pps;
    private boolean firstFrame;
    private final ByteArrayOutputStream frame = new ByteArrayOutputStream(256 * 1024);
    private long pts;

    RtspPlayer(String url, String user, String pass, Surface surface, Listener listener) {
        this.url = url;
        this.user = user;
        this.pass = pass;
        this.surface = surface;
        this.listener = listener;
    }

    void start() {
        thread = new Thread(this, "rtsp");
        thread.start();
    }

    void stop() {
        stopped = true;
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    @Override
    public void run() {
        try {
            play();
        } catch (Exception e) {
            if (!stopped) {
                Log.w(TAG, "stream: " + e);
                listener.onError(String.valueOf(e.getMessage()));
            }
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                codec.release();
            }
            Socket s = socket;
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private void play() throws Exception {
        Uri u = Uri.parse(url);
        Socket s = new Socket();
        socket = s;
        s.connect(new InetSocketAddress(u.getHost(), u.getPort() > 0 ? u.getPort() : 554), TIMEOUT_MS);
        s.setSoTimeout(TIMEOUT_MS);
        s.setTcpNoDelay(true);
        DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream(), 64 * 1024));
        OutputStream out = s.getOutputStream();

        Response r = request(in, out, "DESCRIBE", url, "Accept: application/sdp\r\n");
        if (r.status == 401) {
            readChallenge(r.headers.get("www-authenticate"));
            r = request(in, out, "DESCRIBE", url, "Accept: application/sdp\r\n");
        }
        if (r.status != 200) throw new IOException("DESCRIBE " + r.status);
        contentBase = r.headers.get("content-base");
        if (contentBase == null) contentBase = url;
        String control = parseSdp(r.body);
        if (control == null) throw new IOException("no H.264 video in this stream");
        String track = control.startsWith("rtsp://") ? control
                : (contentBase.endsWith("/") ? contentBase : contentBase + "/") + control;

        r = request(in, out, "SETUP", track, "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n");
        if (r.status != 200) throw new IOException("SETUP " + r.status);
        String sess = r.headers.get("session");
        if (sess != null) session = sess.split(";")[0].trim();
        r = request(in, out, "PLAY", contentBase, "Range: npt=0.000-\r\n");
        if (r.status != 200) throw new IOException("PLAY " + r.status);

        long lastKeepAlive = System.currentTimeMillis();
        byte[] buf = new byte[65536];
        while (!stopped) {
            int b = in.read();
            if (b < 0) throw new IOException("the camera closed the stream");
            if (b == '$') {
                int channel = in.readUnsignedByte();
                int len = in.readUnsignedShort();
                if (len > buf.length) buf = new byte[len];
                in.readFully(buf, 0, len);
                if (channel == 0) rtp(buf, len);
            } else {
                skipResponse(in, b);   // the answer to a keep-alive
            }
            long now = System.currentTimeMillis();
            if (now - lastKeepAlive > KEEPALIVE_MS) {
                lastKeepAlive = now;
                send(out, "GET_PARAMETER", contentBase, "");
            }
        }
    }

    // ---- RTSP requests -------------------------------------------------------------------------------

    private static final class Response {
        int status;
        final Map<String, String> headers = new HashMap<>();
        String body = "";
    }

    private void send(OutputStream out, String method, String uri, String extra) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(' ').append(uri).append(" RTSP/1.0\r\n");
        sb.append("CSeq: ").append(++cseq).append("\r\n");
        sb.append("User-Agent: GlassTV\r\n");
        String auth = authorization(method, uri);
        if (auth != null) sb.append("Authorization: ").append(auth).append("\r\n");
        if (session != null) sb.append("Session: ").append(session).append("\r\n");
        sb.append(extra).append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    private Response request(DataInputStream in, OutputStream out, String method, String uri, String extra)
            throws IOException {
        send(out, method, uri, extra);
        int first = in.read();
        while (first == '$') {   // stray media before the answer
            in.readUnsignedByte();
            int len = in.readUnsignedShort();
            in.skipBytes(len);
            first = in.read();
        }
        if (first < 0) throw new IOException("no answer to " + method);
        return readResponse(in, first);
    }

    private Response readResponse(DataInputStream in, int first) throws IOException {
        Response r = new Response();
        String status = (char) first + line(in);
        String[] parts = status.split(" ");
        r.status = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : 0;
        String h;
        while (!(h = line(in)).isEmpty()) {
            int c = h.indexOf(':');
            if (c > 0) {
                String key = h.substring(0, c).trim().toLowerCase(Locale.ROOT);
                String value = h.substring(c + 1).trim();
                // Keep a Digest challenge over a Basic one when the camera offers both.
                if (key.equals("www-authenticate") && r.headers.containsKey(key)
                        && !value.toLowerCase(Locale.ROOT).startsWith("digest")) continue;
                r.headers.put(key, value);
            }
        }
        String len = r.headers.get("content-length");
        if (len != null) {
            byte[] body = new byte[Integer.parseInt(len.trim())];
            in.readFully(body);
            r.body = new String(body, StandardCharsets.ISO_8859_1);
        }
        return r;
    }

    private void skipResponse(DataInputStream in, int first) throws IOException {
        readResponse(in, first);
    }

    private static String line(DataInputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') if (c != '\r') sb.append((char) c);
        if (c < 0 && sb.length() == 0) throw new IOException("connection closed");
        return sb.toString();
    }

    private void readChallenge(String header) throws IOException {
        if (header == null) throw new IOException("the camera asked for a sign-in it did not describe");
        digest = header.toLowerCase(Locale.ROOT).startsWith("digest");
        realm = param(header, "realm");
        nonce = param(header, "nonce");
        authHeader = "set";
    }

    private static String param(String header, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile(name + "=\"?([^\",]*)\"?", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(header);
        return m.find() ? m.group(1) : "";
    }

    private String authorization(String method, String uri) {
        if (authHeader == null) return null;
        if (!digest) {
            return "Basic " + Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        }
        String ha1 = md5(user + ":" + realm + ":" + pass);
        String ha2 = md5(method + ":" + uri);
        String response = md5(ha1 + ":" + nonce + ":" + ha2);
        return "Digest username=\"" + user + "\", realm=\"" + realm + "\", nonce=\"" + nonce
                + "\", uri=\"" + uri + "\", response=\"" + response + "\"";
    }

    private static String md5(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The H.264 track's control path, with its SPS and PPS taken from the SDP when listed there. */
    private String parseSdp(String sdp) {
        boolean inVideo = false, h264 = false;
        String control = null;
        for (String l : sdp.split("\r?\n")) {
            if (l.startsWith("m=")) {
                if (inVideo && h264 && control != null) return control;
                inVideo = l.startsWith("m=video");
                h264 = false;
                control = null;
            } else if (inVideo) {
                if (l.startsWith("a=rtpmap:") && l.toUpperCase(Locale.ROOT).contains("H264")) h264 = true;
                else if (l.startsWith("a=control:")) control = l.substring(10).trim();
                else if (l.startsWith("a=fmtp:")) {
                    String sets = param(l.replace(';', ','), "sprop-parameter-sets");
                    String[] p = sets.split(",");
                    if (p.length >= 2) {
                        sps = Base64.decode(p[0], Base64.DEFAULT);
                        pps = Base64.decode(p[1], Base64.DEFAULT);
                    }
                }
            }
        }
        return inVideo && h264 ? control : null;
    }

    // ---- RTP to the decoder -----------------------------------------------------------------------------

    private static final byte[] START = {0, 0, 0, 1};

    private void rtp(byte[] p, int len) throws IOException {
        if (len < 12) return;
        int cc = p[0] & 0x0F;
        boolean ext = (p[0] & 0x10) != 0;
        boolean marker = (p[1] & 0x80) != 0;
        int off = 12 + cc * 4;
        if (ext && len >= off + 4) off += 4 + (((p[off + 2] & 0xFF) << 8) | (p[off + 3] & 0xFF)) * 4;
        if (off >= len) return;
        int type = p[off] & 0x1F;
        if (type >= 1 && type <= 23) {
            nal(p, off, len - off);
        } else if (type == 24) {   // STAP-A: several small units
            int i = off + 1;
            while (i + 2 <= len) {
                int n = ((p[i] & 0xFF) << 8) | (p[i + 1] & 0xFF);
                i += 2;
                if (i + n > len) break;
                nal(p, i, n);
                i += n;
            }
        } else if (type == 28 && len > off + 2) {   // FU-A: one unit in pieces
            int fu = p[off + 1] & 0xFF;
            if ((fu & 0x80) != 0) {
                frame.write(START, 0, 4);
                frame.write((p[off] & 0xE0) | (fu & 0x1F));
                noteParam(fu & 0x1F, null, 0, 0);
            }
            frame.write(p, off + 2, len - off - 2);
        }
        if (marker) flush();
    }

    private void nal(byte[] p, int off, int n) {
        int type = p[off] & 0x1F;
        noteParam(type, p, off, n);
        frame.write(START, 0, 4);
        frame.write(p, off, n);
    }

    private void noteParam(int type, byte[] p, int off, int n) {
        if (p == null) return;
        if (type == 7) sps = java.util.Arrays.copyOfRange(p, off, off + n);
        else if (type == 8) pps = java.util.Arrays.copyOfRange(p, off, off + n);
    }

    private void flush() throws IOException {
        if (frame.size() == 0) return;
        if (codec == null) {
            if (sps == null || pps == null) {
                frame.reset();
                return;   // wait for the stream's parameter sets
            }
            startCodec();
        }
        byte[] data = frame.toByteArray();
        frame.reset();
        int i = codec.dequeueInputBuffer(20_000);
        if (i >= 0) {
            ByteBuffer b = codec.getInputBuffer(i);
            if (b != null && b.capacity() >= data.length) {
                b.clear();
                b.put(data);
                pts += 40_000;
                codec.queueInputBuffer(i, 0, data.length, pts, 0);
            } else {
                codec.queueInputBuffer(i, 0, 0, pts, 0);
            }
        }
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int o;
        while ((o = codec.dequeueOutputBuffer(info, 0)) >= 0 || o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                || o == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
            if (o < 0) continue;
            codec.releaseOutputBuffer(o, true);
            if (!firstFrame) {
                firstFrame = true;
                listener.onFirstFrame();
            }
        }
    }

    private void startCodec() throws IOException {
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080);
        f.setByteBuffer("csd-0", ByteBuffer.wrap(concat(START, sps)));
        f.setByteBuffer("csd-1", ByteBuffer.wrap(concat(START, pps)));
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1024 * 1024);
        codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(f, surface, null, 0);
        codec.start();
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] c = new byte[a.length + b.length];
        System.arraycopy(a, 0, c, 0, a.length);
        System.arraycopy(b, 0, c, a.length, b.length);
        return c;
    }
}
