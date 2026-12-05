package com.onetap.mcserver;

import java.io.*;
import java.nio.charset.StandardCharsets;

/** Reads the data.tar.* member out of a Debian package (ar archive). */
final class Deb {
    static void extractData(File deb, File destDir, TarExtractor.Mapper mapper) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(deb), 1 << 16)) {
            byte[] magic = new byte[8];
            readFully(in, magic);
            if (!"!<arch>\n".equals(new String(magic, StandardCharsets.US_ASCII))) throw new IOException("not a .deb: " + deb.getName());
            byte[] h = new byte[60];
            while (true) {
                int r = in.read(h, 0, 1);
                if (r < 0) break;
                if (h[0] == '\n') continue; // padding byte
                readFully(in, h, 1, 59);
                String name = new String(h, 0, 16, StandardCharsets.US_ASCII).trim();
                if (name.endsWith("/")) name = name.substring(0, name.length() - 1);
                long size = Long.parseLong(new String(h, 48, 10, StandardCharsets.US_ASCII).trim());
                if (name.startsWith("data.tar")) {
                    TarExtractor.extract(new Limited(in, size), name, destDir, mapper);
                    return;
                }
                long left = size;
                while (left > 0) { long sk = in.skip(left); if (sk <= 0) { if (in.read() < 0) throw new EOFException(); sk = 1; } left -= sk; }
            }
            throw new IOException("data.tar not found in " + deb.getName());
        }
    }

    private static void readFully(InputStream in, byte[] b) throws IOException { readFully(in, b, 0, b.length); }
    private static void readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        while (len > 0) { int r = in.read(b, off, len); if (r < 0) throw new EOFException(); off += r; len -= r; }
    }

    /** Stream view limited to n bytes; close() does not close the underlying stream. */
    private static final class Limited extends FilterInputStream {
        long left;
        Limited(InputStream in, long n) { super(in); left = n; }
        @Override public int read() throws IOException { if (left <= 0) return -1; int c = in.read(); if (c >= 0) left--; return c; }
        @Override public int read(byte[] b, int o, int l) throws IOException {
            if (left <= 0) return -1;
            int r = in.read(b, o, (int) Math.min(l, left)); if (r > 0) left -= r; return r;
        }
        @Override public void close() { }
    }
}
