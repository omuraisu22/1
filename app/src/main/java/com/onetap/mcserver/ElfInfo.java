package com.onetap.mcserver;

import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

/** Reads an ELF header to explain why a binary cannot run on this device. */
final class ElfInfo {
    final boolean isElf; final int bits; final String arch; final String type; final String head;

    private ElfInfo(boolean e, int b, String a, String t, String h) { isElf = e; bits = b; arch = a; type = t; head = h; }

    static ElfInfo read(File f) {
        byte[] h = new byte[64]; int n = 0;
        try (InputStream in = new FileInputStream(f)) {
            int r; while (n < h.length && (r = in.read(h, n, h.length - n)) > 0) n += r;
        } catch (Exception e) { return new ElfInfo(false, 0, "?", "?", "読めません: " + e.getMessage()); }
        if (n < 20 || h[0] != 0x7f || h[1] != 'E' || h[2] != 'L' || h[3] != 'F') {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) { char c = (char) (h[i] & 0xff); sb.append(c >= 32 && c < 127 ? c : '.'); }
            return new ElfInfo(false, 0, "?", "?", sb.toString());
        }
        int bits = h[4] == 2 ? 64 : 32;
        int type = (h[16] & 0xff) | ((h[17] & 0xff) << 8);
        int mach = (h[18] & 0xff) | ((h[19] & 0xff) << 8);
        String arch;
        switch (mach) {
            case 0xB7: arch = "arm64-v8a"; break;
            case 0x28: arch = "armeabi-v7a"; break;
            case 0x3E: arch = "x86_64"; break;
            case 0x03: arch = "x86"; break;
            default: arch = "machine=0x" + Integer.toHexString(mach);
        }
        String t = type == 2 ? "EXEC(非PIE)" : type == 3 ? "DYN/PIE" : "type=" + type;
        return new ElfInfo(true, bits, arch, t, "");
    }

    boolean supportedHere() {
        for (String a : Build.SUPPORTED_ABIS) if (a.equals(arch)) return true;
        return false;
    }

    @Override public String toString() {
        if (!isElf) return "ELFではありません (先頭: \"" + head + "\")";
        return bits + "bit " + arch + " " + type + (supportedHere() ? " ✓対応" : " ✗この端末は非対応");
    }
}
