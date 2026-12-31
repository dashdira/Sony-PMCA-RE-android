package org.openmemories.pmca.spk;

import org.openmemories.pmca.util.ByteUtil;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

public final class SpkCodec {
    public static final String MIME_TYPE = "application/vnd.sony.spk.package-archive";
    public static final String EXTENSION = ".1.spk";
    public static final int BLOCK_SIZE = 0x100000;
    public static final int PADDING_SIZE = 16;
    private static final byte[] SPK_MAGIC = "1spk".getBytes(StandardCharsets.ISO_8859_1);

    private static final BigInteger RSA_MODULUS = new BigInteger(
            "18546786124031929736450043032989194943881708896956310049376885815353452452737129160084493534424259917885859685404970368509019605185259963806563452189947051455437552314477916953143062044204000233355686480383169448909078186398717520581109145341225470292554937903142958836844346971293647348222873983594916965142879437008833178868483114882377493704135238091195859303789511256231440821207663503100500629361938642335839866157113610679689132138679971646420026197437282015245989139338190682985702090970027710310551550127193083201786677858304822056545507776969720889751356415799936270667430411556285015304886252479659945984429");
    private static final BigInteger RSA_EXPONENT = BigInteger.valueOf(65537);

    private static final byte[] SAMPLE_SPK_KEY = ByteUtil.fromHex(
            "7e29351425ec82c61ef1d736afadc280966a2dadd53ffee3d55e608afad43951"
            + "853a1be9e36265b05c1e4345ac4919d6c9ef4e021f58bf85e4851c3cb2bd1441"
            + "6d261526296523259664be8ac2477f7bd6d1c162af286c65a7f57a1800e489cf"
            + "24fc58fb041f29ea103f5fca3eb996baaf8eea2cfd6431bb765dced8110b341d"
            + "b6d313dc40a82a6e2134272e3aa3c7570b80d5d1d7533f2efcf3ff0a00f91691"
            + "847417005da841fd2906ac7e0767fafbbb1e7ea0e1c76828ace66fdd44950660"
            + "9cc604c8abf11d9414a7cb296d93841b3a062c05e5a3f340556dc25e6c0e4674"
            + "66242ff433cc200ef9f29d9bbdf6227212ef40bc43cb74b1df02be3153a334a2");

    private SpkCodec() {}

    public static boolean isSpk(byte[] data) {
        return data.length >= 8 && Arrays.equals(Arrays.copyOfRange(data, 0, 4), SPK_MAGIC);
    }

    public static byte[] decryptKey(byte[] encryptedKey) {
        BigInteger m = new BigInteger(1, encryptedKey).modPow(RSA_EXPONENT, RSA_MODULUS);
        byte[] raw = m.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            return Arrays.copyOfRange(raw, 1, raw.length);
        }
        return raw;
    }

    public static byte[] dump(byte[] apkData) {
        byte[] encryptedKey = SAMPLE_SPK_KEY;
        byte[] aesKey = decryptKey(encryptedKey);
        byte[] encryptedData = encryptData(aesKey, apkData);
        return dumpContainer(encryptedKey, encryptedData);
    }

    public static byte[] parse(byte[] spkData) {
        if (!isSpk(spkData)) {
            throw new IllegalArgumentException("Wrong SPK magic");
        }
        int keyOffset = 8 + (int) ByteUtil.u32le(spkData, 4);
        int keySize = (int) ByteUtil.u32le(spkData, keyOffset);
        int keyStart = keyOffset + 4;
        int dataStart = keyStart + keySize;
        byte[] encryptedKey = Arrays.copyOfRange(spkData, keyStart, dataStart);
        byte[] encryptedData = Arrays.copyOfRange(spkData, dataStart, spkData.length);
        byte[] aesKey = decryptKey(encryptedKey);
        return decryptData(aesKey, encryptedData);
    }

    public static byte[] dumpContainer(byte[] encryptedKey, byte[] encryptedData) {
        ByteBuffer hdr = ByteUtil.allocLe(12);
        hdr.put(SPK_MAGIC);
        hdr.putInt(0); // keyOffset
        hdr.putInt(encryptedKey.length);
        return ByteUtil.concat(hdr.array(), encryptedKey, encryptedData);
    }

    public static byte[] encryptData(byte[] key, byte[] data) {
        try {
            Cipher aes = Cipher.getInstance("AES/ECB/NoPadding");
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            ByteArrayOutputStream out = new ByteArrayOutputStream(data.length + 64);
            for (int off = 0; off < data.length || off == 0; off += BLOCK_SIZE) {
                int end = Math.min(off + BLOCK_SIZE, data.length);
                byte[] chunk = Arrays.copyOfRange(data, off, end);
                byte[] padded = pkcs7Pad(chunk, PADDING_SIZE);
                out.write(aes.doFinal(padded));
                if (end == data.length) break;
            }
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("SPK encryption failed", e);
        }
    }

    public static byte[] decryptData(byte[] key, byte[] encryptedData) {
        try {
            Cipher aes = Cipher.getInstance("AES/ECB/NoPadding");
            aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
            int chunkStride = BLOCK_SIZE + PADDING_SIZE;
            ByteArrayOutputStream out = new ByteArrayOutputStream(encryptedData.length);
            for (int off = 0; off < encryptedData.length; off += chunkStride) {
                int end = Math.min(off + chunkStride, encryptedData.length);
                byte[] dec = aes.doFinal(encryptedData, off, end - off);
                byte[] unpadded = pkcs7Unpad(dec);
                out.write(unpadded);
            }
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("SPK decryption failed", e);
        }
    }

    private static byte[] pkcs7Pad(byte[] data, int blockSize) {
        int n = blockSize - (data.length % blockSize);
        byte[] out = Arrays.copyOf(data, data.length + n);
        Arrays.fill(out, data.length, out.length, (byte) n);
        return out;
    }

    private static byte[] pkcs7Unpad(byte[] data) {
        int pad = data[data.length - 1] & 0xFF;
        if (pad <= 0 || pad > PADDING_SIZE || pad > data.length) {
            throw new IllegalArgumentException("Invalid PKCS#7 padding: " + pad);
        }
        return Arrays.copyOfRange(data, 0, data.length - pad);
    }
}
