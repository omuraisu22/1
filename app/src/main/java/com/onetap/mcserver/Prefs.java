package com.onetap.mcserver;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    final SharedPreferences sp;
    final Context c;
    Prefs(Context c) { this.c = c; sp = c.getSharedPreferences("cfg", Context.MODE_PRIVATE); }

    boolean eula() { return sp.getBoolean("eula", false); }
    void eula(boolean v) { sp.edit().putBoolean("eula", v).apply(); }
    String type() { return sp.getString("type", "paper"); }
    void type(String v) { sp.edit().putString("type", v).apply(); }
    String version() { return sp.getString("version", ""); }
    void version(String v) { sp.edit().putString("version", v).apply(); }
    int port() { return sp.getInt("port", 25565); }
    boolean onlineMode() { return sp.getBoolean("online", true); }
    String jreUrl() { return sp.getString("jreUrl", ""); }
    void jreUrl(String v) { sp.edit().putString("jreUrl", v).apply(); }

    int ramMb() { return sp.getInt("ram", defaultRam()); }
    void ramMb(int v) { sp.edit().putInt("ram", v).apply(); }

    int defaultRam() {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        long mb = mi.totalMem / (1024 * 1024);
        return (int) Math.max(1024, Math.min(4096, mb / 3));
    }
}
