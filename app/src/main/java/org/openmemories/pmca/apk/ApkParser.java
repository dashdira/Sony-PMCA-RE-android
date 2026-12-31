package org.openmemories.pmca.apk;

import org.openmemories.pmca.util.ByteUtil;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pure-Java APK AndroidManifest.xml (AXML) and META-INF/*.RSA certificate parser.
 */
public final class ApkParser {
    private static final int CHUNK_AXML_FILE = 0x0003;
    private static final int CHUNK_STRING_POOL = 0x0001;
    private static final int CHUNK_XML_START_TAG = 0x0102;
    private static final int UTF8_FLAG = 0x00000100;

    private static final int TYPE_STRING = 0x03;
    private static final int TYPE_INT_DEC = 0x10;
    private static final int TYPE_INT_HEX = 0x11;

    private ApkParser() {}

    public static ApkInfo parse(byte[] apkBytes) throws IOException {
        byte[] manifestBytes = null;
        List<byte[]> rsaEntries = new ArrayList<>();

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(apkBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                if ("AndroidManifest.xml".equals(name)) {
                    manifestBytes = ByteUtil.readAll(zis);
                } else if (name.startsWith("META-INF/") && (name.endsWith(".RSA") || name.endsWith(".DSA") || name.endsWith(".EC"))) {
                    rsaEntries.add(ByteUtil.readAll(zis));
                }
            }
        }

        if (manifestBytes == null) {
            throw new IOException("AndroidManifest.xml not found in APK");
        }

        ManifestMeta meta = parseManifestAxml(manifestBytes);

        byte[] certDer = null;
        String certErr = null;
        try {
            List<byte[]> certs = new ArrayList<>();
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            for (byte[] pkcs7 : rsaEntries) {
                Collection<? extends Certificate> parsed = cf.generateCertificates(new ByteArrayInputStream(pkcs7));
                for (Certificate c : parsed) {
                    certs.add(c.getEncoded());
                }
            }
            if (certs.size() != 1) {
                certErr = "Cannot read single certificate (found " + certs.size() + ")";
            } else {
                certDer = certs.get(0);
            }
        } catch (Exception e) {
            certErr = e.getMessage();
        }

        return new ApkInfo(meta.packageName, meta.versionCode, meta.versionName, meta.minSdkVersion, certDer, certErr);
    }

    private static final class ManifestMeta {
        String packageName = "";
        int versionCode = 0;
        String versionName = "";
        int minSdkVersion = 1;
    }

    private static ManifestMeta parseManifestAxml(byte[] data) throws IOException {
        if (data.length < 8) throw new IOException("AXML too short");
        int fileType = ByteUtil.u16le(data, 0);
        if (fileType != CHUNK_AXML_FILE) {
            throw new IOException(String.format("Not an AXML file (type=0x%x)", fileType));
        }

        ManifestMeta meta = new ManifestMeta();
        List<String> strings = new ArrayList<>();

        int pos = ByteUtil.u16le(data, 2); // headerSize
        while (pos + 8 <= data.length) {
            int chunkType = ByteUtil.u16le(data, pos);
            int headerSize = ByteUtil.u16le(data, pos + 2);
            int chunkSize = (int) ByteUtil.u32le(data, pos + 4);
            if (chunkSize < 8 || pos + chunkSize > data.length) break;

            if (chunkType == CHUNK_STRING_POOL) {
                strings = parseStringPool(data, pos);
            } else if (chunkType == CHUNK_XML_START_TAG) {
                int nameIdx = ByteUtil.i32le(data, pos + 20);
                String tagName = getString(strings, nameIdx);
                int attrStart = ByteUtil.u16le(data, pos + 24);
                int attrSize = ByteUtil.u16le(data, pos + 26);
                int attrCount = ByteUtil.u16le(data, pos + 28);
                int attrOffset = pos + 16 + attrStart;

                for (int i = 0; i < attrCount && attrOffset + 20 <= pos + chunkSize; i++) {
                    int attrNameIdx = ByteUtil.i32le(data, attrOffset + 4);
                    int rawValIdx = ByteUtil.i32le(data, attrOffset + 8);
                    int valType = ByteUtil.u8(data, attrOffset + 15);
                    int valData = ByteUtil.i32le(data, attrOffset + 16);
                    String attrName = getString(strings, attrNameIdx);

                    if ("manifest".equals(tagName)) {
                        if ("package".equals(attrName)) {
                            meta.packageName = resolveStringAttr(strings, rawValIdx, valType, valData);
                        } else if ("versionCode".equals(attrName)) {
                            meta.versionCode = resolveIntAttr(strings, rawValIdx, valType, valData, 0);
                        } else if ("versionName".equals(attrName)) {
                            meta.versionName = resolveStringAttr(strings, rawValIdx, valType, valData);
                        }
                    } else if ("uses-sdk".equals(tagName)) {
                        if ("minSdkVersion".equals(attrName)) {
                            meta.minSdkVersion = resolveIntAttr(strings, rawValIdx, valType, valData, 1);
                        }
                    }
                    attrOffset += attrSize;
                }
            }
            pos += chunkSize;
        }
        return meta;
    }

    private static List<String> parseStringPool(byte[] data, int chunkStart) {
        int stringCount = (int) ByteUtil.u32le(data, chunkStart + 8);
        int flags = (int) ByteUtil.u32le(data, chunkStart + 16);
        boolean isUtf8 = (flags & UTF8_FLAG) != 0;
        int stringsOffset = chunkStart + (int) ByteUtil.u32le(data, chunkStart + 20);
        int offsetsBase = chunkStart + 28;

        List<String> list = new ArrayList<>(stringCount);
        for (int i = 0; i < stringCount; i++) {
            int strOff = stringsOffset + (int) ByteUtil.u32le(data, offsetsBase + i * 4);
            if (strOff >= data.length) {
                list.add("");
                continue;
            }
            if (isUtf8) {
                int p = strOff;
                // skip UTF-16 char length (1 or 2 bytes)
                if ((data[p] & 0x80) != 0) p += 2; else p += 1;
                // read UTF-8 byte length (1 or 2 bytes)
                int byteLen;
                if ((data[p] & 0x80) != 0) {
                    byteLen = ((data[p] & 0x7F) << 8) | (data[p + 1] & 0xFF);
                    p += 2;
                } else {
                    byteLen = data[p] & 0x7F;
                    p += 1;
                }
                int safeLen = Math.min(byteLen, data.length - p);
                list.add(new String(data, p, safeLen, StandardCharsets.UTF_8));
            } else {
                int p = strOff;
                int charLen = ByteUtil.u16le(data, p);
                p += 2;
                if ((charLen & 0x8000) != 0) {
                    charLen = ((charLen & 0x7FFF) << 16) | ByteUtil.u16le(data, p);
                    p += 2;
                }
                int safeBytes = Math.min(charLen * 2, data.length - p);
                list.add(new String(data, p, safeBytes, StandardCharsets.UTF_16LE));
            }
        }
        return list;
    }

    private static String getString(List<String> pool, int idx) {
        if (idx < 0 || idx >= pool.size()) return "";
        return pool.get(idx);
    }

    private static String resolveStringAttr(List<String> pool, int rawValIdx, int valType, int valData) {
        if (rawValIdx >= 0 && rawValIdx < pool.size()) {
            return pool.get(rawValIdx);
        }
        if (valType == TYPE_STRING && valData >= 0 && valData < pool.size()) {
            return pool.get(valData);
        }
        return String.valueOf(valData);
    }

    private static int resolveIntAttr(List<String> pool, int rawValIdx, int valType, int valData, int fallback) {
        if (valType == TYPE_INT_DEC || valType == TYPE_INT_HEX) {
            return valData;
        }
        if (rawValIdx >= 0 && rawValIdx < pool.size()) {
            try {
                return Integer.parseInt(pool.get(rawValIdx));
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }
}
