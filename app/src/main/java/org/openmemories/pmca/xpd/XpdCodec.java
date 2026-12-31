package org.openmemories.pmca.xpd;

import org.openmemories.pmca.util.ByteUtil;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class XpdCodec {
    public static final String MIME_TYPE = "application/x-psn-dstartup2";
    public static final String SECTION_NAME = "DrmTCD";
    private static final byte[] CIC_KEY = "8595e68aa50d25dcc52b4d6e6a62af526efd7523a4cc47e212e82e979728d6f0dd02c7e4e79ddb317d56fea2bd"
            .getBytes(StandardCharsets.ISO_8859_1);

    private XpdCodec() {}

    public static byte[] dump(Map<String, String> items) {
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(SECTION_NAME).append("]\n");
        for (Map.Entry<String, String> e : items.entrySet()) {
            sb.append(e.getKey()).append(" = ").append(e.getValue()).append('\n');
        }
        sb.append('\n');
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    public static Map<String, String> parse(byte[] data) {
        Map<String, String> map = new LinkedHashMap<>();
        String text = new String(data, StandardCharsets.ISO_8859_1);
        boolean inSection = false;
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                inSection = SECTION_NAME.equals(line.substring(1, line.length() - 1).trim());
                continue;
            }
            if (inSection) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    String k = line.substring(0, eq).trim();
                    String v = line.substring(eq + 1).trim();
                    map.put(k, v);
                }
            }
        }
        return map;
    }

    public static String calculateChecksum(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(CIC_KEY, "HmacSHA256"));
            return ByteUtil.toHex(mac.doFinal(data));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 failed", e);
        }
    }
}
