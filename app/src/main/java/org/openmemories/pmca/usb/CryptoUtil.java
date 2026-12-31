package org.openmemories.pmca.usb;

import org.openmemories.pmca.util.ByteUtil;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class CryptoUtil {
    private CryptoUtil() {}

    private static int leftRotate(int n, int b) {
        return (n << b) | (n >>> (32 - b));
    }

    public static byte[] sha1(byte[] message) {
        return sha1(message, message.length);
    }

    public static byte[] sha1(byte[] message, long length) {
        int h0 = 0x67452301;
        int h1 = 0xEFCDAB89;
        int h2 = 0x98BADCFE;
        int h3 = 0x10325476;
        int h4 = 0xC3D2E1F0;

        ByteArrayOutputStream bos = new ByteArrayOutputStream(message.length + 72);
        bos.write(message, 0, message.length);
        bos.write(0x80);
        int padZeros = (56 - (bos.size() % 64) + 64) % 64;
        for (int i = 0; i < padZeros; i++) {
            bos.write(0);
        }
        long bitLen = length * 8L;
        for (int shift = 56; shift >= 0; shift -= 8) {
            bos.write((int) ((bitLen >>> shift) & 0xFF));
        }
        byte[] padded = bos.toByteArray();
        int[] w = new int[80];
        for (int i = 0; i < padded.length; i += 64) {
            for (int j = 0; j < 16; j++) {
                w[j] = (int) ByteUtil.u32be(padded, i + j * 4);
            }
            for (int j = 16; j < 80; j++) {
                w[j] = leftRotate(w[j - 3] ^ w[j - 8] ^ w[j - 14] ^ w[j - 16], 1);
            }
            int a = h0, b = h1, c = h2, d = h3, e = h4;
            for (int t = 0; t < 80; t++) {
                int f, k;
                if (t <= 19) {
                    f = d ^ (b & (c ^ d));
                    k = 0x5A827999;
                } else if (t <= 39) {
                    f = b ^ c ^ d;
                    k = 0x6ED9EBA1;
                } else if (t <= 59) {
                    f = (b & c) | (b & d) | (c & d);
                    k = 0x8F1BBCDC;
                } else {
                    f = b ^ c ^ d;
                    k = 0xCA62C1D6;
                }
                int temp = leftRotate(a, 5) + f + e + k + w[t];
                e = d;
                d = c;
                c = leftRotate(b, 30);
                b = a;
                a = temp;
            }
            h0 += a;
            h1 += b;
            h2 += c;
            h3 += d;
            h4 += e;
        }
        byte[] out = new byte[20];
        System.arraycopy(ByteUtil.dump32be(h0 & 0xFFFFFFFFL), 0, out, 0, 4);
        System.arraycopy(ByteUtil.dump32be(h1 & 0xFFFFFFFFL), 0, out, 4, 4);
        System.arraycopy(ByteUtil.dump32be(h2 & 0xFFFFFFFFL), 0, out, 8, 4);
        System.arraycopy(ByteUtil.dump32be(h3 & 0xFFFFFFFFL), 0, out, 12, 4);
        System.arraycopy(ByteUtil.dump32be(h4 & 0xFFFFFFFFL), 0, out, 16, 4);
        return out;
    }

    /**
     * Replicates the buggy SHA-1 implementation in Sony's senser component.
     */
    public static byte[] sha1Faulty(byte[] message) {
        return sha1(message, message.length & 0x1f);
    }

    public static byte[] sha256(byte[] message) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(message);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
