package com.bpmct.trmnl_nook_simple_touch.lynette;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.Map;

/** Plain HTTP to the Lynette server on the local network. Small bodies only (a bundle, a 30 KB PNG). */
final class Net {
    static final int CONNECT_TIMEOUT_MS = 10000;
    static final int READ_TIMEOUT_MS = 30000;
    static final int MAX_BODY = 2 * 1024 * 1024;

    static {
        // Eclair's HttpURLConnection reuses dead keep-alive sockets; one connection per request instead.
        System.setProperty("http.keepAlive", "false");
    }

    static final class HttpError extends IOException {
        final int code;

        HttpError(int code, String msg) {
            super("HTTP " + code + (msg != null && msg.length() > 0 ? ": " + msg : ""));
            this.code = code;
        }
    }

    static byte[] get(String url, String token, Map<String, String> headers) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setUseCaches(false);
            c.setRequestProperty("Connection", "close");
            if (token != null && token.length() > 0) c.setRequestProperty("Authorization", "Bearer " + token);
            if (headers != null) {
                Iterator<Map.Entry<String, String>> it = headers.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, String> e = it.next();
                    if (e.getValue() != null) c.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = c.getResponseCode();
            if (code != 200) {
                String msg = null;
                try {
                    InputStream es = c.getErrorStream();
                    if (es != null) msg = new String(read(es, 300), "UTF-8").trim();
                } catch (Throwable t) { /* no body */ }
                throw new HttpError(code, msg);
            }
            return read(c.getInputStream(), MAX_BODY);
        } finally {
            c.disconnect();
        }
    }

    private static byte[] read(InputStream in, int max) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(32 * 1024);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > max) throw new IOException("response too large");
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    static String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuffer sb = new StringBuffer(64);
            for (int i = 0; i < d.length; i++) {
                int v = d[i] & 0xff;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
