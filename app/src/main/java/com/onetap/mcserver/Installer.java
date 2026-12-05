package com.onetap.mcserver;

import android.content.Context;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.util.*;
import java.util.Locale;

/** Downloads a Java runtime for Android and the Minecraft server jar. */
final class Installer {
    interface Listener { void status(String msg); void progress(long done, long total); void log(String line); }

    // Java builds compiled for Android (bionic), used by PojavLauncher / Amethyst.
    final Context ctx;
    final Listener l;
    Installer(Context ctx, Listener l) { this.ctx = ctx; this.l = l; }

    static File jreDir(Context c) { return new File(c.getFilesDir(), "jre"); }
    static File serverDir(Context c) {
        File ext = c.getExternalFilesDir(null);
        File d = new File(ext != null ? ext : c.getFilesDir(), "server");
        d.mkdirs();
        return d;
    }

    /** Returns path to bin/java, installing JRE if needed. */
    static int installedMajor(Context c) {
        try { return Integer.parseInt(read(new File(jreDir(c), ".major")).trim()); } catch (Exception e) { return 0; }
    }

    // Termux package repository: OpenJDK built for Android (bionic). Mirrors tried in order.
    static final String[] TERMUX_MIRRORS = {
            "https://packages.termux.dev/apt/termux-main",
            "https://packages-cf.termux.dev/apt/termux-main",
            "https://grimler.se/termux/termux-main",
    };
    static final String TPREFIX = "data/data/com.termux/files/usr/";

    File ensureJre(String customUrl, int minMajor) throws Exception {
        File root = jreDir(ctx);
        File java = findJava(root);
        boolean custom = customUrl != null && !customUrl.trim().isEmpty();
        boolean layoutOk = custom || new File(root, ".layout").isFile();
        if (java != null && validJre(java) == null && layoutOk && (custom || installedMajor(ctx) >= minMajor)) return java;
        if (java != null && !layoutOk) l.log("[installer] Javaのライブラリを入れ直します");
        if (java != null && validJre(java) != null)
            l.log("[installer] 入っているJavaは使えません: " + validJre(java) + " → 取り直します");

        deleteRec(root);
        root.mkdirs();
        int major;
        String source;
        if (custom) {
            source = customUrl.trim();
            l.status("Java をダウンロード中…");
            File archive = new File(ctx.getCacheDir(), source.endsWith(".gz") ? "jre.tar.gz" : "jre.tar.xz");
            Net.download(source, archive, l::progress);
            l.status("Java を展開中…");
            l.progress(-1, -1);
            TarExtractor.extract(archive, root);
            archive.delete();
            major = 0;
        } else {
            int[] mj = {0};
            source = installFromTermux(root, minMajor, mj);
            major = mj[0];
        }

        java = findJava(root);
        String problem = java == null ? "bin/java がありません" : validJre(java);
        if (problem != null) { deleteRec(root); throw new IOException("Javaが使えません: " + problem); }
        write(new File(root, ".major"), String.valueOf(major));
        write(new File(root, ".source"), source);
        write(new File(root, ".layout"), "2");
        File home = java.getParentFile().getParentFile();
        File[] bins = new File(home, "bin").listFiles();
        if (bins != null) for (File bf : bins) bf.setExecutable(true, false);
        File spawn = new File(home, "lib/jspawnhelper");
        if (spawn.exists()) spawn.setExecutable(true, false);
        l.log("[installer] ✓ Java OK (" + ElfInfo.read(findJli(home) != null ? findJli(home) : java) + ")");
        return java;
    }

    private static String termuxArch() {
        switch (Build.SUPPORTED_ABIS[0]) {
            case "arm64-v8a": return "aarch64";
            case "armeabi-v7a": return "arm";
            case "x86_64": return "x86_64";
            case "x86": return "i686";
            default: return "aarch64";
        }
    }

    /** Downloads OpenJDK + the two libraries it needs + CA certificates from Termux packages. */
    private String installFromTermux(File root, int minMajor, int[] outMajor) throws Exception {
        String arch = termuxArch();
        Exception last = null;
        for (String mirror : TERMUX_MIRRORS) {
            try {
                l.status("Java の配布元を確認中…");
                String idx = Net.getText(mirror + "/dists/stable/main/binary-" + arch + "/Packages");
                Map<String, String> files = new HashMap<>();
                Map<String, String> depends = new HashMap<>();
                for (String block : idx.split("\n\n")) {
                    String pkg = null, fn = null, dep = "";
                    for (String line : block.split("\n")) {
                        if (line.startsWith("Package: ")) pkg = line.substring(9).trim();
                        else if (line.startsWith("Filename: ")) fn = line.substring(10).trim();
                        else if (line.startsWith("Depends: ")) dep = line.substring(9).trim();
                    }
                    if (pkg != null && fn != null) { files.put(pkg, fn); depends.put(pkg, dep); }
                }
                String jdkPkg = null;
                for (int v : new int[]{25, 21, 17}) {
                    if (v >= minMajor && files.containsKey("openjdk-" + v)) { jdkPkg = "openjdk-" + v; outMajor[0] = v; break; }
                }
                if (jdkPkg == null) throw new IOException("Java " + minMajor + " 以上のパッケージがありません");
                final String jdkDir = TPREFIX + "lib/jvm/java-" + outMajor[0] + "-openjdk/";
                l.log("[installer] " + jdkPkg + " (" + arch + ") from " + mirror);

                // 1) OpenJDK (only the runtime parts)
                File deb = new File(ctx.getCacheDir(), "jdk.deb");
                l.status("Java をダウンロード中…(約110MB・初回のみ)");
                Net.download(mirror + "/" + files.get(jdkPkg), deb, l::progress);
                l.status("Java を展開中…(1〜3分)");
                l.progress(-1, -1);
                Deb.extractData(deb, root, n -> {
                    n = strip(n);
                    if (!n.startsWith(jdkDir)) return null;
                    String r = n.substring(jdkDir.length());
                    if (r.startsWith("jmods") || r.startsWith("include") || r.startsWith("demo") || r.startsWith("man")
                            || r.equals("lib/ct.sym") || r.equals("lib/src.zip") || r.equals("lib/security/cacerts")) return null;
                    return r;
                });
                deb.delete();

                // 2) native libraries (and their dependencies) that the JDK links against
                Set<String> libPkgs = new LinkedHashSet<>();
                Deque<String> queue = new ArrayDeque<>(Arrays.asList(
                        "libc++", "libandroid-spawn", "zlib", "libiconv", "libjpeg-turbo", "littlecms"));
                Set<String> skip = new HashSet<>(Arrays.asList("ca-certificates-java", "ca-certificates", "alsa-plugins",
                        "alsa-lib", "openjdk-17", "openjdk-21", "openjdk-25", "bash", "coreutils", "dash", "termux-tools"));
                while (!queue.isEmpty() && libPkgs.size() < 20) {
                    String pkg = queue.poll();
                    if (skip.contains(pkg) || libPkgs.contains(pkg) || !files.containsKey(pkg)) continue;
                    libPkgs.add(pkg);
                    for (String d : depends.getOrDefault(pkg, "").split(",")) {
                        String name = d.split("\\|")[0].trim().split("[ (]")[0].trim();
                        if (!name.isEmpty()) queue.add(name);
                    }
                }
                l.log("[installer] ライブラリ: " + String.join(", ", libPkgs));
                l.status("ライブラリをダウンロード中…");
                for (String pkg : libPkgs) {
                    File d = new File(ctx.getCacheDir(), "lib.deb");
                    Net.download(mirror + "/" + files.get(pkg), d, null);
                    Deb.extractData(d, root, n -> {
                        n = strip(n);
                        if (!n.startsWith(TPREFIX + "lib/lib") || !n.contains(".so")) return null;
                        String rest = n.substring((TPREFIX + "lib/").length());
                        if (rest.contains("/")) return null;
                        return "lib/" + rest;
                    });
                    d.delete();
                }

                // 3) CA certificates (HTTPS: Paper downloads the vanilla jar on first start)
                if (files.containsKey("ca-certificates-java")) {
                    File d = new File(ctx.getCacheDir(), "cacerts.deb");
                    Net.download(mirror + "/" + files.get("ca-certificates-java"), d, null);
                    Deb.extractData(d, root, n -> strip(n).endsWith("certs/java/cacerts") ? "lib/security/cacerts" : null);
                    d.delete();
                }
                return mirror + "/" + files.get(jdkPkg);
            } catch (Exception e) {
                last = e;
                l.log("[installer] " + mirror + ": " + e);
            }
        }
        throw new IOException("Java をダウンロードできませんでした: " + (last != null ? last.getMessage() : ""));
    }

    private static String strip(String n) {
        while (n.startsWith("./") || n.startsWith("/")) n = n.startsWith("./") ? n.substring(2) : n.substring(1);
        return n;
    }

    static File findJava(File root) {
        File direct = new File(root, "bin/java");
        if (direct.isFile()) return direct;
        File[] subs = root.listFiles();
        if (subs != null) for (File sd : subs) {
            File j = new File(sd, "bin/java");
            if (sd.isDirectory() && j.isFile()) return j;
        }
        return null;
    }

    static File findJli(File home) {
        for (String c : new String[]{"lib/libjli.so", "lib/jli/libjli.so", "lib/aarch64/jli/libjli.so"}) {
            File f = new File(home, c); if (f.isFile()) return f;
        }
        return null;
    }

    /** Returns null if the JRE looks runnable on this Android device, else a reason. */
    static String validJre(File java) {
        File home = java.getParentFile().getParentFile();
        File jli = findJli(home);
        ElfInfo e = ElfInfo.read(jli != null ? jli : java);
        if (!e.isElf) {
            if (e.head.contains("__PAGEZERO") || e.head.contains("__TEXT")) return "iPhone/Mac用(Mach-O)のJavaでした";
            if (e.head.startsWith("MZ")) return "Windows用のJavaでした";
            return e.toString();
        }
        if (!e.supportedHere()) return e.arch + "用のJavaでした (端末は " + Build.SUPPORTED_ABIS[0] + ")";
        if (jli == null) return "libjli.so がありません";
        return null;
    }

    /** Downloads server.jar if needed. Returns the jar file. */
    File ensureServerJar(String type, String version) throws Exception {
        File dir = serverDir(ctx);
        String tag = type + "-" + (version == null || version.isEmpty() ? "latest" : version);
        File jar = new File(dir, "server.jar");
        File marker = new File(dir, ".jar-tag");
        if (jar.isFile() && marker.isFile() && read(marker).trim().equals(tag)) return jar;

        l.status("サーバー本体を検索中…");
        String url;
        if ("paper".equals(type)) {
            try { url = paperUrl(version); }
            catch (Exception e) { l.log("[installer] Paper取得失敗、Vanillaに切替: " + e); url = vanillaUrl(version); }
        } else {
            url = vanillaUrl(version);
        }
        l.log("[installer] server: " + url);
        l.status("サーバー本体をダウンロード中…");
        Net.download(url, jar, l::progress);
        write(marker, tag);
        return jar;
    }

    private String paperUrl(String version) throws Exception {
        // PaperMC Fill API (v3)
        try {
            String base = "https://fill.papermc.io/v3/projects/paper";
            JSONArray candidates = new JSONArray();
            if (version != null && !version.isEmpty()) candidates.put(version);
            else {
                JSONObject vers = Net.getJson(base).getJSONObject("versions");
                Iterator<String> it = vers.keys();
                while (it.hasNext()) {
                    JSONArray arr = vers.getJSONArray(it.next());
                    for (int i = 0; i < arr.length(); i++) candidates.put(arr.getString(i));
                }
            }
            for (int i = 0; i < candidates.length() && i < 15; i++) {
                String v = candidates.getString(i);
                if (v.contains("-pre") || v.contains("-rc") || v.contains("snapshot")) continue;
                try {
                    JSONObject b = Net.getJson(base + "/versions/" + v + "/builds/latest");
                    if (!"STABLE".equalsIgnoreCase(b.optString("channel", "STABLE")) && version == null) continue;
                    JSONObject d = b.getJSONObject("downloads");
                    JSONObject def = d.has("server:default") ? d.getJSONObject("server:default") : d.getJSONObject(d.keys().next());
                    l.log("[installer] Paper " + v + " build " + b.opt("id"));
                    return def.getString("url");
                } catch (Exception ignored) { }
            }
        } catch (Exception e) { l.log("[installer] Fill v3: " + e); }

        // Legacy v2 API
        String base = "https://api.papermc.io/v2/projects/paper";
        String v = version;
        if (v == null || v.isEmpty()) {
            JSONArray vs = Net.getJson(base).getJSONArray("versions");
            v = vs.getString(vs.length() - 1);
        }
        JSONArray builds = Net.getJson(base + "/versions/" + v + "/builds").getJSONArray("builds");
        JSONObject b = builds.getJSONObject(builds.length() - 1);
        int num = b.getInt("build");
        String name = b.getJSONObject("downloads").getJSONObject("application").getString("name");
        return base + "/versions/" + v + "/builds/" + num + "/downloads/" + name;
    }

    private String vanillaUrl(String version) throws Exception {
        JSONObject man = Net.getJson("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
        String v = version == null || version.isEmpty() ? man.getJSONObject("latest").getString("release") : version;
        JSONArray list = man.getJSONArray("versions");
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.getJSONObject(i);
            if (o.getString("id").equals(v)) {
                JSONObject meta = Net.getJson(o.getString("url"));
                l.log("[installer] Vanilla " + v);
                return meta.getJSONObject("downloads").getJSONObject("server").getString("url");
            }
        }
        throw new IOException("バージョン " + v + " が見つかりません");
    }

    static String read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] b = new byte[4096]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n); return bo.toString("UTF-8");
        }
    }
    static void write(File f, String s) throws IOException {
        try (OutputStream o = new FileOutputStream(f)) { o.write(s.getBytes("UTF-8")); }
    }
    static void deleteRec(File f) {
        File[] c = f.listFiles();
        if (c != null) for (File x : c) deleteRec(x);
        f.delete();
    }
}
