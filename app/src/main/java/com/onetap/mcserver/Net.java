package com.onetap.mcserver;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;

final class Net {
    static final String UA = "MCOneTap/1.0 (Android Minecraft server launcher)";

    interface Progress { void onProgress(long done, long total); }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", UA);
        int code = c.getResponseCode();
        // HttpURLConnection does not follow http<->https redirects
        for (int i = 0; i < 5 && code >= 300 && code < 400; i++) {
            String loc = c.getHeaderField("Location");
            c.disconnect();
            c = (HttpURLConnection) new URL(new URL(url), loc).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", UA);
            code = c.getResponseCode();
        }
        if (code != 200) { c.disconnect(); throw new IOException("HTTP " + code + ": " + url); }
        return c;
    }

    static String getText(String url) throws IOException {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    static JSONObject getJson(String url) throws Exception { return new JSONObject(getText(url)); }
    static JSONArray getJsonArray(String url) throws Exception { return new JSONArray(getText(url)); }

    static void download(String url, File dest, Progress p) throws IOException {
        File tmp = new File(dest.getPath() + ".part");
        HttpURLConnection c = open(url);
        long total = c.getContentLengthLong();
        try (InputStream in = new BufferedInputStream(c.getInputStream());
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] b = new byte[65536]; int n; long done = 0, last = 0;
            while ((n = in.read(b)) > 0) {
                out.write(b, 0, n); done += n;
                if (p != null && done - last > 256 * 1024) { p.onProgress(done, total); last = done; }
            }
            if (p != null) p.onProgress(done, total);
        } finally { c.disconnect(); }
        if (dest.exists()) dest.delete();
        if (!tmp.renameTo(dest)) throw new IOException("rename failed: " + dest);
    }
}
