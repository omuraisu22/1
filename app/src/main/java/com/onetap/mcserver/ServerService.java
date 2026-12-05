package com.onetap.mcserver;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ServerService extends Service {
    public enum State { STOPPED, PREPARING, STARTING, RUNNING, STOPPING }

    public interface UiListener {
        void onState(State s, String status);
        void onLog(String line);
        void onProgress(long done, long total);
    }

    // ---- shared state (same process) ----
    static volatile State state = State.STOPPED;
    static volatile String status = "停止中";
    static final LinkedList<String> logBuf = new LinkedList<>();
    static final List<UiListener> listeners = new ArrayList<>();
    private static Process process;
    private static Writer stdin;

    static final String ACTION_START = "start", ACTION_STOP = "stop";
    static final String CH = "server";

    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    static synchronized void addListener(UiListener l) { listeners.add(l); }
    static synchronized void removeListener(UiListener l) { listeners.remove(l); }
    static synchronized List<String> logs() { return new ArrayList<>(logBuf); }

    static void log(String line) {
        List<UiListener> ls;
        synchronized (ServerService.class) {
            logBuf.add(line);
            while (logBuf.size() > 1500) logBuf.removeFirst();
            ls = new ArrayList<>(listeners);
        }
        for (UiListener l : ls) l.onLog(line);
    }

    static void setState(State s, String st) {
        state = s; status = st;
        List<UiListener> ls; synchronized (ServerService.class) { ls = new ArrayList<>(listeners); }
        for (UiListener l : ls) l.onState(s, st);
    }

    static void progress(long d, long t) {
        List<UiListener> ls; synchronized (ServerService.class) { ls = new ArrayList<>(listeners); }
        for (UiListener l : ls) l.onProgress(d, t);
    }

    static boolean sendCommand(String cmd) {
        Writer w = stdin;
        if (w == null) return false;
        try { w.write(cmd + "\n"); w.flush(); log("> " + cmd); return true; }
        catch (IOException e) { return false; }
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) { stopServer(); return START_NOT_STICKY; }
        if (state != State.STOPPED) return START_NOT_STICKY;
        startForeground(1, buildNotification("準備中…"));
        acquireLocks();
        setState(State.PREPARING, "準備中…");
        new Thread(this::runServer, "mc-server").start();
        return START_NOT_STICKY;
    }

    private void runServer() {
        Prefs p = new Prefs(this);
        Installer inst = new Installer(this, new Installer.Listener() {
            public void status(String m) { if (state != State.STOPPING) { setState(State.PREPARING, m); updateNotification(m); } }
            public void progress(long d, long t) { ServerService.progress(d, t); }
            public void log(String line) { ServerService.log(line); }
        });
        String failMsg = null;
        try {
            for (int attempt = 1; attempt <= 3; attempt++) {
                Diagnosis dg = new Diagnosis();
                int code = runOnce(p, inst, dg);
                if (code == 0 || state == State.STOPPING) { failMsg = null; break; }
                failMsg = dg.message(p);
                log("[診断] " + failMsg);
                if (dg.retry && attempt < 3) {
                    log("[app] 設定を自動調整して再起動します (" + (attempt + 1) + "回目)");
                    setState(State.PREPARING, "自動調整して再起動中…");
                    continue;
                }
                break;
            }
        } catch (Exception e) {
            log("[エラー] " + e);
            failMsg = "エラー: " + e.getMessage();
        }
        if (failMsg != null) {
            setState(State.STOPPED, failMsg);
            cleanup(false);
        } else cleanup(true);
    }

    /** Scans server output for known failure causes. */
    private class Diagnosis {
        String wrongArch; int needJava = 0; boolean memory, port, lib, eula, corrupt, retry;
        final Pattern cls = Pattern.compile("class file version (\\d+)");
        final Pattern req = Pattern.compile("(?i)(?:requires|need|needs|at least) Java (\\d+)");

        void scan(String line) {
            Matcher m = cls.matcher(line);
            while (m.find()) needJava = Math.max(needJava, Integer.parseInt(m.group(1)) - 44);
            m = req.matcher(line);
            while (m.find()) needJava = Math.max(needJava, Integer.parseInt(m.group(1)));
            String l = line.toLowerCase(Locale.ROOT);
            if (l.contains("could not reserve enough space") || l.contains("invalid maximum heap")
                    || l.contains("cannot allocate memory") || l.contains("insufficient memory")
                    || l.contains("outofmemoryerror")) memory = true;
            if (l.contains("failed to bind") || l.contains("address already in use")) port = true;
            if (l.contains("dlopen failed") || l.contains("could not find libjava") || l.contains("libjli")
                    || l.contains("error loading shared librar") || l.contains("cannot locate symbol")) lib = true;
            if (l.contains("you need to agree to the eula")) eula = true;
            if (l.contains("invalid or corrupt jarfile") || l.contains("zip end header not found")
                    || l.contains("error opening zip file")) corrupt = true;
        }

        String message(Prefs p) {
            File dir = Installer.serverDir(ServerService.this);
            int have = Installer.installedMajor(ServerService.this);
            if (wrongArch != null) {
                Installer.deleteRec(Installer.jreDir(ServerService.this));
                return "ダウンロードしたJavaが " + wrongArch + " 用で、この端末(" + android.os.Build.SUPPORTED_ABIS[0]
                        + ")では動きません。ログをコピーして送ってください";
            }
            if (needJava > 0 && needJava > have) {
                retry = true;
                p.sp.edit().putInt("minJava", needJava).apply();
                Installer.deleteRec(Installer.jreDir(ServerService.this));
                return "このサーバーには Java " + needJava + " が必要です (現在 " + (have == 0 ? "不明" : have) + ")。新しい Java を取得します";
            }
            if (memory) {
                int ram = p.ramMb();
                if (ram > 768) { retry = true; p.ramMb(Math.max(512, ram / 2)); return "メモリ不足です。RAM を " + ram + "MB → " + p.ramMb() + "MB に下げて再試行します"; }
                return "メモリ不足です。他のアプリを閉じてください";
            }
            if (corrupt) {
                retry = true; new File(dir, ".jar-tag").delete();
                return "サーバー本体が壊れていました。再ダウンロードします";
            }
            if (port) return "ポート " + p.port() + " が使用中です。他のサーバーアプリを終了してください";
            if (lib) return "Java を起動できませんでした。「コピー」でログを送ってください";
            if (eula) return "EULA エラー。アプリの EULA チェックを確認してください";
            return "サーバーが異常終了しました。ログの [エラー]/ERROR 行を確認してください（「コピー」で全ログをコピーできます）";
        }
    }

    private int runOnce(Prefs p, Installer inst, Diagnosis dg) throws Exception {
        int minJava = p.sp.getInt("minJava", 21);
        File java = inst.ensureJre(p.jreUrl(), minJava);
        File jar = inst.ensureServerJar(p.type(), p.version());
        File dir = Installer.serverDir(this);
        Installer.write(new File(dir, "eula.txt"), "# Agreed in app UI (https://aka.ms/MinecraftEULA)\neula=true\n");
        ensureProperties(new File(dir, "server.properties"));
        progress(-2, -2);
        if (state == State.STOPPING) { log("[app] 起動を中止しました"); return 0; }

        File home = java.getParentFile().getParentFile();
        List<String> launch = chooseLauncher(java, home, dir, dg);
        if (launch == null) return 1;

        List<String> cmd = new ArrayList<>(launch);
        cmd.addAll(Arrays.asList(
                "-Xms256M", "-Xmx" + p.ramMb() + "M",
                "-XX:+UseG1GC", "-XX:+ParallelRefProcEnabled", "-XX:MaxGCPauseMillis=200",
                "-Djava.awt.headless=true",
                "-XX:-UsePerfData",
                "-Duser.timezone=" + TimeZone.getDefault().getID(),
                "-Djava.io.tmpdir=" + getCacheDir().getAbsolutePath(),
                "-Duser.home=" + dir.getAbsolutePath(),
                "-jar", jar.getAbsolutePath(), "nogui"));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir).redirectErrorStream(true);
        setupEnv(pb, home, dir);

        setState(State.STARTING, "サーバー起動中…");
        updateNotification("起動中…");
        log("[app] " + String.join(" ", cmd));
        process = pb.start();
        stdin = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                log(line);
                dg.scan(line);
                if (state == State.STARTING && line.contains("Done (") && line.contains("For help")) {
                    setState(State.RUNNING, "稼働中");
                    updateNotification("稼働中 " + MainActivity.addressText(this, p.port()));
                }
            }
        }
        int code = process.waitFor();
        process = null; stdin = null;
        log("[app] サーバー終了 (code " + code + ")");
        return code;
    }

    /** Diagnoses the JRE and finds a way to start it: native launcher or direct exec. */
    private List<String> chooseLauncher(File java, File home, File dir, Diagnosis dg) throws Exception {
        log("[診断] 端末CPU: " + String.join(", ", android.os.Build.SUPPORTED_ABIS) + " / Android " + android.os.Build.VERSION.RELEASE);
        try { log("[診断] Java配布元: " + Installer.read(new File(Installer.jreDir(this), ".source")).trim()); } catch (Exception ignored) { }
        ElfInfo javaElf = ElfInfo.read(java);
        log("[診断] bin/java: " + javaElf);
        File jli = null;
        for (String c : new String[]{"lib/libjli.so", "lib/jli/libjli.so", "lib/aarch64/jli/libjli.so"}) {
            File f = new File(home, c); if (f.isFile()) { jli = f; break; }
        }
        ElfInfo jliElf = jli != null ? ElfInfo.read(jli) : null;
        log("[診断] libjli.so: " + (jliElf != null ? jliElf : "見つかりません"));
        ElfInfo ref = jliElf != null ? jliElf : javaElf;
        if (ref.isElf && !ref.supportedHere()) {
            dg.wrongArch = ref.arch;
            return null;
        }

        String nativeDir = getApplicationInfo().nativeLibraryDir;
        List<List<String>> modes = new ArrayList<>();
        modes.add(Collections.singletonList(nativeDir + "/libjavalauncher.so"));
        modes.add(Collections.singletonList(java.getAbsolutePath()));
        String[] names = {"内蔵ランチャー", "bin/java 直接"};
        for (int i = 0; i < modes.size(); i++) {
            List<String> c = new ArrayList<>(modes.get(i)); c.add("-version");
            ProcessBuilder vpb = new ProcessBuilder(c).redirectErrorStream(true).directory(dir);
            setupEnv(vpb, home, dir);
            StringBuilder out = new StringBuilder();
            int code;
            try {
                Process vp = vpb.start();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(vp.getInputStream(), StandardCharsets.UTF_8))) {
                    String line; while ((line = r.readLine()) != null) { out.append(line).append('\n'); dg.scan(line); }
                }
                code = vp.waitFor();
            } catch (IOException e) { code = -1; out.append(e.getMessage()); }
            if (code == 0) {
                for (String l : out.toString().split("\n")) if (!l.isEmpty()) log("[java] " + l);
                log("[診断] 起動方式: " + names[i]);
                return modes.get(i);
            }
            log("[診断] " + names[i] + " → 失敗 (code " + code + ")");
            for (String l : out.toString().split("\n")) if (!l.isEmpty()) log("    " + l);
        }
        dg.lib = true;
        return null;
    }

    private void setupEnv(ProcessBuilder pb, File home, File dir) {
        Map<String, String> env = pb.environment();
        env.put("JAVA_HOME", home.getAbsolutePath());
        env.put("HOME", dir.getAbsolutePath());
        env.put("TMPDIR", getCacheDir().getAbsolutePath());
        env.put("TZ", TimeZone.getDefault().getID());
        env.put("JAVA_TOOL_OPTIONS", "-XX:-UsePerfData -Djava.io.tmpdir=" + getCacheDir().getAbsolutePath());
        String lib = home + "/lib";
        env.put("LD_LIBRARY_PATH", lib + ":" + lib + "/server:" + lib + "/jli:" + lib + "/aarch64:"
                + lib + "/aarch64/server:" + lib + "/aarch64/jli:" + lib + "/arm:" + lib + "/arm/server");
    }

    private void ensureProperties(File f) throws IOException {
        Prefs p = new Prefs(this);
        Properties props = new Properties();
        if (f.exists()) try (InputStream in = new FileInputStream(f)) { props.load(in); }
        else {
            props.setProperty("motd", "Android One-Tap Server");
            props.setProperty("view-distance", "6");
            props.setProperty("simulation-distance", "5");
            props.setProperty("max-players", "8");
        }
        props.setProperty("server-port", String.valueOf(p.port()));
        props.setProperty("online-mode", String.valueOf(p.onlineMode()));
        try (OutputStream o = new FileOutputStream(f)) { props.store(o, "Minecraft server properties"); }
    }

    private void stopServer() {
        if (state == State.STOPPED) { stopSelf(); return; }
        Process pr = process;
        if (pr == null) { // still preparing
            setState(State.STOPPING, "停止中…(準備の完了を待っています)");
            return;
        }
        setState(State.STOPPING, "停止中…(ワールド保存中)");
        updateNotification("停止中…");
        if (!sendCommand("stop")) pr.destroy();
        new Thread(() -> {
            try { Thread.sleep(45000); } catch (InterruptedException ignored) { }
            if (process == pr && pr.isAlive()) { log("[app] 強制終了します"); pr.destroyForcibly(); }
        }).start();
    }

    private void cleanup(boolean resetState) {
        process = null; stdin = null;
        if (resetState) setState(State.STOPPED, "停止中");
        progress(-2, -2);
        releaseLocks();
        stopForeground(true);
        stopSelf();
    }

    private void acquireLocks() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mconetap:server");
        wake.acquire();
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) { wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "mconetap:wifi"); wifi.acquire(); }
    }

    private void releaseLocks() {
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
    }

    private Notification buildNotification(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(new NotificationChannel(CH, "サーバー", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, ServerService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("マイクラサーバー")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "停止", stop).build())
                .build();
    }

    private void updateNotification(String text) {
        getSystemService(NotificationManager.class).notify(1, buildNotification(text));
    }

    @Override public void onDestroy() { releaseLocks(); super.onDestroy(); }
}
