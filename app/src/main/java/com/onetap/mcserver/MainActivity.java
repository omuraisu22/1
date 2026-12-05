package com.onetap.mcserver;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Menu;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class MainActivity extends Activity implements ServerService.UiListener {
    private Button btnPower;
    private TextView txtStatus, txtLog, txtAddress;
    private ProgressBar progress;
    private ScrollView scroll;
    private CheckBox chkEula;
    private Spinner spType;
    private EditText edtVersion, edtRam, edtCmd;
    private Prefs prefs;
    private final StringBuilder logText = new StringBuilder();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        prefs = new Prefs(this);
        btnPower = findViewById(R.id.btnPower);
        txtStatus = findViewById(R.id.txtStatus);
        txtLog = findViewById(R.id.txtLog);
        txtAddress = findViewById(R.id.txtAddress);
        progress = findViewById(R.id.progress);
        scroll = findViewById(R.id.scroll);
        chkEula = findViewById(R.id.chkEula);
        spType = findViewById(R.id.spType);
        edtVersion = findViewById(R.id.edtVersion);
        edtRam = findViewById(R.id.edtRam);
        edtCmd = findViewById(R.id.edtCmd);

        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Paper (推奨・軽量)", "Vanilla (公式)"});
        spType.setAdapter(ad);
        spType.setSelection("paper".equals(prefs.type()) ? 0 : 1);
        edtVersion.setText(prefs.version());
        edtRam.setText(String.valueOf(prefs.ramMb()));
        chkEula.setChecked(prefs.eula());
        chkEula.setOnCheckedChangeListener((v, c) -> prefs.eula(c));
        chkEula.setOnLongClickListener(v -> {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://aka.ms/MinecraftEULA")));
            return true;
        });

        btnPower.setOnClickListener(v -> onPower());
        btnPower.setOnLongClickListener(v -> { showAdvanced(); return true; });
        findViewById(R.id.btnSend).setOnClickListener(v -> sendCmd());
        findViewById(R.id.btnCopy).setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("log", String.join("\n", ServerService.logs())));
            toast("ログをコピーしました");
        });
        edtCmd.setOnEditorActionListener((v, id, e) -> {
            if (id == EditorInfo.IME_ACTION_SEND) { sendCmd(); return true; }
            return false;
        });
        askBatteryExemption();
    }

    private void onPower() {
        ServerService.State s = ServerService.state;
        if (s == ServerService.State.STOPPED) {
            if (!chkEula.isChecked()) {
                Toast.makeText(this, "起動するには Minecraft EULA への同意が必要です", Toast.LENGTH_LONG).show();
                return;
            }
            saveSettings();
            logText.setLength(0);
            synchronized (ServerService.class) { ServerService.logBuf.clear(); }
            txtLog.setText("");
            startForegroundService(new Intent(this, ServerService.class).setAction(ServerService.ACTION_START));
        } else if (s != ServerService.State.STOPPING) {
            startService(new Intent(this, ServerService.class).setAction(ServerService.ACTION_STOP));
        }
    }

    private void saveSettings() {
        String type = spType.getSelectedItemPosition() == 0 ? "paper" : "vanilla";
        String ver = edtVersion.getText().toString().trim();
        if (!type.equals(prefs.type()) || !ver.equals(prefs.version())) prefs.sp.edit().remove("minJava").apply();
        prefs.type(type);
        prefs.version(ver);
        try {
            int ram = Integer.parseInt(edtRam.getText().toString().trim());
            prefs.ramMb(Math.max(512, ram));
        } catch (NumberFormatException ignored) { }
    }

    private void sendCmd() {
        String c = edtCmd.getText().toString().trim();
        if (c.isEmpty()) return;
        if (c.startsWith("/")) c = c.substring(1);
        if (ServerService.sendCommand(c)) edtCmd.setText("");
        else Toast.makeText(this, "サーバーが起動していません", Toast.LENGTH_SHORT).show();
    }

    private void showAdvanced() {
        if (ServerService.state != ServerService.State.STOPPED) return;
        String[] items = {"Java を再ダウンロード", "サーバー本体を再ダウンロード", "Java のURLを手動指定", "ワールドを削除(初期化)"};
        new AlertDialog.Builder(this).setTitle("詳細設定").setItems(items, (d, w) -> {
            if (w == 0) { Installer.deleteRec(Installer.jreDir(this)); toast("次回起動時に再取得します"); }
            else if (w == 1) { new java.io.File(Installer.serverDir(this), ".jar-tag").delete(); toast("次回起動時に再取得します"); }
            else if (w == 2) {
                EditText e = new EditText(this); e.setText(prefs.jreUrl()); e.setHint("https://…/jre21-arm64.tar.xz");
                new AlertDialog.Builder(this).setTitle("JRE (.tar.xz) のURL").setView(e)
                        .setPositiveButton("保存", (dd, ww) -> { prefs.jreUrl(e.getText().toString()); Installer.deleteRec(Installer.jreDir(this)); })
                        .setNegativeButton("キャンセル", null).show();
            } else if (w == 3) {
                new AlertDialog.Builder(this).setMessage("ワールドを削除しますか？元に戻せません。")
                        .setPositiveButton("削除", (dd, ww) -> {
                            java.io.File dir = Installer.serverDir(this);
                            for (String n : new String[]{"world", "world_nether", "world_the_end"})
                                Installer.deleteRec(new java.io.File(dir, n));
                            toast("削除しました");
                        }).setNegativeButton("キャンセル", null).show();
            }
        }).show();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void askBatteryExemption() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (!pm.isIgnoringBatteryOptimizations(getPackageName()) && !prefs.sp.getBoolean("askedBattery", false)) {
            prefs.sp.edit().putBoolean("askedBattery", true).apply();
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) { }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        ServerService.addListener(this);
        logText.setLength(0);
        for (String l : ServerService.logs()) logText.append(l).append('\n');
        txtLog.setText(logText);
        scrollDown();
        render(ServerService.state, ServerService.status);
    }

    @Override protected void onPause() { ServerService.removeListener(this); super.onPause(); }

    @Override public void onState(ServerService.State s, String st) { runOnUiThread(() -> render(s, st)); }

    @Override public void onLog(String line) {
        runOnUiThread(() -> {
            logText.append(line).append('\n');
            if (logText.length() > 120_000) logText.delete(0, logText.length() - 100_000);
            txtLog.setText(logText);
            scrollDown();
        });
    }

    @Override public void onProgress(long d, long t) {
        runOnUiThread(() -> {
            if (d == -2) { progress.setVisibility(View.GONE); return; }
            progress.setVisibility(View.VISIBLE);
            if (t <= 0) progress.setIndeterminate(true);
            else { progress.setIndeterminate(false); progress.setProgress((int) (d * 1000 / t)); }
        });
    }

    private void scrollDown() { scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN)); }

    private void render(ServerService.State s, String st) {
        txtStatus.setText(st);
        int color; String label;
        switch (s) {
            case STOPPED: color = 0xFF4CAF50; label = "起動"; break;
            case RUNNING: color = 0xFFE53935; label = "停止"; break;
            case STOPPING: color = 0xFF757575; label = "…"; break;
            default: color = 0xFFFB8C00; label = "中止"; break;
        }
        GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(color);
        btnPower.setBackground(g);
        btnPower.setText(label);
        boolean stopped = s == ServerService.State.STOPPED;
        spType.setEnabled(stopped); edtVersion.setEnabled(stopped); edtRam.setEnabled(stopped);
        if (stopped) progress.setVisibility(View.GONE);
        txtAddress.setText(s == ServerService.State.RUNNING
                ? "接続先: " + addressText(this, prefs.port()) : "");
    }

    static String addressText(Context c, int port) {
        List<String> ips = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a instanceof Inet4Address && !a.isLoopbackAddress())
                        ips.add(a.getHostAddress() + (port == 25565 ? "" : ":" + port) + " (" + ni.getName() + ")");
            }
        } catch (Exception ignored) { }
        return ips.isEmpty() ? "IP不明" : String.join("\n", ips);
    }
}
