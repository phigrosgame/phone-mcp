package com.phonemcp;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.zip.InflaterInputStream;

/**
 * Game-style small updates: a patch file holds only what changed between the installed APK and
 * the new one. The new APK is rebuilt here from the installed APK plus the patch, and must match
 * the SHA-256 in the patch exactly, so the system installer still gets the full, signed file.
 *
 * Format: "PMCPDIF1", old length (long), old SHA-256 (32 bytes), new length (long), new SHA-256
 * (32 bytes), then a zlib stream of ops: 1 = copy (long offset in old, int length),
 * 2 = add (int length, bytes), 0 = end. Made by tools/mkpatch.py.
 */
final class Patcher {
    private Patcher() {
    }

    static final byte[] MAGIC = {'P', 'M', 'C', 'P', 'D', 'I', 'F', '1'};

    static boolean isPatch(File f) {
        try {
            InputStream in = new FileInputStream(f);
            try {
                byte[] b = new byte[8];
                int n = 0;
                while (n < 8) {
                    int r = in.read(b, n, 8 - n);
                    if (r < 0) break;
                    n += r;
                }
                return n == 8 && Arrays.equals(b, MAGIC);
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return false;
        }
    }

    /** Builds out from old + patch. Returns null when it worked, else a message for the person. */
    static String apply(File old, File patch, File out) throws Exception {
        DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(patch), 65536));
        try {
            byte[] magic = new byte[8];
            in.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) return "這不是手機 MCP 的差異檔。";
            long oldLen = in.readLong();
            byte[] oldSha = new byte[32];
            in.readFully(oldSha);
            long newLen = in.readLong();
            byte[] newSha = new byte[32];
            in.readFully(newSha);
            if (old.length() != oldLen || !Arrays.equals(sha256(old), oldSha)) {
                return "這個差異檔是給另一個版本用的，跟手機上裝的版本對不起來。請下載完整的安裝檔。";
            }
            DataInputStream ops = new DataInputStream(new BufferedInputStream(new InflaterInputStream(in), 65536));
            RandomAccessFile src = new RandomAccessFile(old, "r");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            OutputStream o = new BufferedOutputStream(new FileOutputStream(out), 65536);
            long written = 0;
            try {
                byte[] buf = new byte[65536];
                while (true) {
                    int op = ops.readUnsignedByte();
                    if (op == 0) break;
                    if (op == 1) {
                        long off = ops.readLong();
                        int len = ops.readInt();
                        if (off < 0 || len < 0 || off + len > oldLen) return "差異檔內容有誤（複製範圍超出舊檔）。";
                        src.seek(off);
                        while (len > 0) {
                            int n = Math.min(len, buf.length);
                            src.readFully(buf, 0, n);
                            o.write(buf, 0, n);
                            md.update(buf, 0, n);
                            len -= n;
                            written += n;
                        }
                    } else if (op == 2) {
                        int len = ops.readInt();
                        if (len < 0) return "差異檔內容有誤。";
                        while (len > 0) {
                            int n = Math.min(len, buf.length);
                            ops.readFully(buf, 0, n);
                            o.write(buf, 0, n);
                            md.update(buf, 0, n);
                            len -= n;
                            written += n;
                        }
                    } else {
                        return "差異檔內容有誤（不認得的指令 " + op + "）。";
                    }
                    if (written > newLen) return "差異檔內容有誤（拼出來太大）。";
                }
            } finally {
                o.close();
                src.close();
            }
            if (written != newLen || !Arrays.equals(md.digest(), newSha)) {
                out.delete();
                return "拼出來的檔案和預期的不一樣，已丟掉。請下載完整的安裝檔。";
            }
            return null;
        } finally {
            in.close();
        }
    }

    static byte[] sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            in.close();
        }
        return md.digest();
    }
}
