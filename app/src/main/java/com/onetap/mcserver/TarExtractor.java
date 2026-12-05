package com.onetap.mcserver;

import android.system.Os;

import org.tukaani.xz.XZInputStream;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/** Minimal tar(.xz/.gz) extractor supporting ustar, GNU long names, PAX paths and symlinks. */
final class TarExtractor {
    /** Maps an entry name to a destination path relative to destDir, or null to skip it. */
    interface Mapper { String map(String name); }

    static void extract(File archive, File destDir) throws IOException {
        InputStream raw = new BufferedInputStream(new FileInputStream(archive), 1 << 16);
        extract(raw, archive.getName(), destDir, n -> n);
    }

    static void extract(InputStream raw, String compressionHint, File destDir, Mapper mapper) throws IOException {
        String n = compressionHint;
        InputStream in = n.endsWith(".xz") ? new XZInputStream(raw)
                : (n.endsWith(".gz") || n.endsWith(".tgz")) ? new GZIPInputStream(raw, 1 << 16) : raw;
        String canonDest = destDir.getCanonicalPath();
        try (InputStream tin = new BufferedInputStream(in, 1 << 16)) {
            byte[] hdr = new byte[512];
            String longName = null, longLink = null;
            while (true) {
                if (!readFully(tin, hdr)) break;
                if (isZero(hdr)) break;
                String name = str(hdr, 0, 100);
                int mode = (int) octal(hdr, 100, 8);
                long size = size(hdr);
                char type = (char) hdr[156];
                String link = str(hdr, 157, 100);
                if ("ustar".equals(str(hdr, 257, 5))) {
                    String prefix = str(hdr, 345, 155);
                    if (!prefix.isEmpty()) name = prefix + "/" + name;
                }
                if (type == 'L' || type == 'K') {
                    String v = new String(readData(tin, size), StandardCharsets.UTF_8).replace("\0", "");
                    if (type == 'L') longName = v; else longLink = v;
                    continue;
                }
                if (type == 'x' || type == 'g') {
                    String pax = new String(readData(tin, size), StandardCharsets.UTF_8);
                    if (type == 'x') {
                        for (String rec : pax.split("\n")) {
                            int sp = rec.indexOf(' '), eq = rec.indexOf('=');
                            if (sp < 0 || eq < 0) continue;
                            String k = rec.substring(sp + 1, eq), val = rec.substring(eq + 1);
                            if (k.equals("path")) longName = val;
                            else if (k.equals("linkpath")) longLink = val;
                        }
                    }
                    continue;
                }
                if (longName != null) { name = longName; longName = null; }
                if (longLink != null) { link = longLink; longLink = null; }

                if (type == '1') { // hard link: map target too
                    String t = mapper.map(link);
                    link = t != null ? t : link;
                }
                String mapped = mapper.map(name);
                if (mapped == null || mapped.isEmpty()) { if (type != '5' && type != '2' && type != '1') skip(tin, size); continue; }
                name = mapped;
                File f = new File(destDir, name);
                if (!f.getCanonicalPath().startsWith(canonDest)) { skip(tin, size); continue; }
                if (type == '5') {
                    f.mkdirs();
                } else if (type == '2') {
                    f.getParentFile().mkdirs();
                    f.delete();
                    try { Os.symlink(link, f.getPath()); } catch (Exception e) { /* ignore */ }
                } else if (type == '1') {
                    File target = new File(destDir, link);
                    f.getParentFile().mkdirs();
                    copy(target, f);
                } else if (type == '0' || type == 0 || type == '7') {
                    f.getParentFile().mkdirs();
                    try (OutputStream out = new FileOutputStream(f)) {
                        byte[] b = new byte[65536]; long rem = size;
                        while (rem > 0) {
                            int r = tin.read(b, 0, (int) Math.min(b.length, rem));
                            if (r < 0) throw new EOFException();
                            out.write(b, 0, r); rem -= r;
                        }
                    }
                    skipPadding(tin, size);
                    if ((mode & 0111) != 0) f.setExecutable(true, false);
                } else {
                    skip(tin, size);
                }
            }
        }
    }

    private static void copy(File a, File b) throws IOException {
        try (InputStream i = new FileInputStream(a); OutputStream o = new FileOutputStream(b)) {
            byte[] buf = new byte[65536]; int n; while ((n = i.read(buf)) > 0) o.write(buf, 0, n);
        }
    }

    private static byte[] readData(InputStream in, long size) throws IOException {
        byte[] d = new byte[(int) size];
        if (!readFully(in, d)) throw new EOFException();
        skipPadding(in, size);
        return d;
    }

    private static void skip(InputStream in, long size) throws IOException {
        long total = size + pad(size);
        byte[] b = new byte[8192];
        while (total > 0) { int r = in.read(b, 0, (int) Math.min(b.length, total)); if (r < 0) throw new EOFException(); total -= r; }
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        long p = pad(size); byte[] b = new byte[512];
        if (p > 0 && !readFully(in, new byte[(int) p])) throw new EOFException();
    }

    private static long pad(long size) { long r = size % 512; return r == 0 ? 0 : 512 - r; }

    private static boolean readFully(InputStream in, byte[] b) throws IOException {
        int off = 0;
        while (off < b.length) { int r = in.read(b, off, b.length - off); if (r < 0) return off == 0 ? false : fail(); off += r; }
        return true;
    }
    private static boolean fail() throws EOFException { throw new EOFException("truncated tar"); }

    private static boolean isZero(byte[] b) { for (byte x : b) if (x != 0) return false; return true; }

    private static String str(byte[] b, int off, int len) {
        int end = off; while (end < off + len && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static long octal(byte[] b, int off, int len) {
        long v = 0;
        for (int i = off; i < off + len; i++) {
            byte c = b[i];
            if (c == 0 || c == ' ') { if (v != 0) break; else continue; }
            if (c < '0' || c > '7') break;
            v = v * 8 + (c - '0');
        }
        return v;
    }

    private static long size(byte[] b) {
        if ((b[124] & 0x80) != 0) { // base-256
            long v = 0; for (int i = 125; i < 136; i++) v = (v << 8) | (b[i] & 0xff); return v;
        }
        return octal(b, 124, 12);
    }
}
