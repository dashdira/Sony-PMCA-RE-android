package org.openmemories.pmca.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class ByteUtil {
    private ByteUtil() {}

    public static int u8(byte[] data, int off) {
        return data[off] & 0xFF;
    }

    public static int u16le(byte[] data, int off) {
        return (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8);
    }

    public static int u16be(byte[] data, int off) {
        return ((data[off] & 0xFF) << 8) | (data[off + 1] & 0xFF);
    }

    public static long u32le(byte[] data, int off) {
        return (data[off] & 0xFFL)
                | ((data[off + 1] & 0xFFL) << 8)
                | ((data[off + 2] & 0xFFL) << 16)
                | ((data[off + 3] & 0xFFL) << 24);
    }

    public static int i32le(byte[] data, int off) {
        return (int) u32le(data, off);
    }

    public static long u32be(byte[] data, int off) {
        return ((data[off] & 0xFFL) << 24)
                | ((data[off + 1] & 0xFFL) << 16)
                | ((data[off + 2] & 0xFFL) << 8)
                | (data[off + 3] & 0xFFL);
    }

    public static byte[] dump8(int v) {
        return new byte[] { (byte) (v & 0xFF) };
    }

    public static byte[] dump16le(int v) {
        return new byte[] { (byte) (v & 0xFF), (byte) ((v >>> 8) & 0xFF) };
    }

    public static byte[] dump16be(int v) {
        return new byte[] { (byte) ((v >>> 8) & 0xFF), (byte) (v & 0xFF) };
    }

    public static byte[] dump32le(long v) {
        return new byte[] {
                (byte) (v & 0xFF),
                (byte) ((v >>> 8) & 0xFF),
                (byte) ((v >>> 16) & 0xFF),
                (byte) ((v >>> 24) & 0xFF)
        };
    }

    public static byte[] dump32be(long v) {
        return new byte[] {
                (byte) ((v >>> 24) & 0xFF),
                (byte) ((v >>> 16) & 0xFF),
                (byte) ((v >>> 8) & 0xFF),
                (byte) (v & 0xFF)
        };
    }

    public static ByteBuffer le(byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    public static ByteBuffer be(byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
    }

    public static ByteBuffer allocLe(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    public static ByteBuffer allocBe(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN);
    }

    public static byte[] concat(byte[]... arrays) {
        int total = 0;
        for (byte[] a : arrays) {
            if (a != null) total += a.length;
        }
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] a : arrays) {
            if (a != null && a.length > 0) {
                System.arraycopy(a, 0, out, pos, a.length);
                pos += a.length;
            }
        }
        return out;
    }

    public static byte[] slice(byte[] data, int start, int end) {
        int s = Math.max(0, start);
        int e = Math.min(data.length, end);
        if (e <= s) return new byte[0];
        return Arrays.copyOfRange(data, s, e);
    }

    public static byte[] ljustZero(byte[] data, int length) {
        if (data.length >= length) {
            return data.length == length ? data : Arrays.copyOf(data, length);
        }
        byte[] out = new byte[length];
        System.arraycopy(data, 0, out, 0, data.length);
        return out;
    }

    public static byte[] asciiBytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    public static String fromLatin1TrimZero(byte[] data) {
        int end = data.length;
        for (int i = 0; i < data.length; i++) {
            if (data[i] == 0) {
                end = i;
                break;
            }
        }
        return new String(data, 0, end, StandardCharsets.ISO_8859_1);
    }

    public static String toHex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    public static byte[] fromHex(String hex) {
        String clean = hex.replaceAll("\\s+", "");
        if ((clean.length() & 1) != 0) {
            throw new IllegalArgumentException("Odd hex length");
        }
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(clean.charAt(i * 2), 16);
            int lo = Character.digit(clean.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("Invalid hex character");
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
