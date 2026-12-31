package org.openmemories.pmca.platform;

import org.openmemories.pmca.util.ByteUtil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public final class PropertyInterface {
    private PropertyInterface() {}

    public static Map<String, String> getProps(PlatformBackend backend) {
        Map<String, String> result = new LinkedHashMap<>();
        if (backend instanceof PlatformBackend.BackupCapable) {
            BackupInterface.PlatformDataInterface di =
                    new BackupInterface.PlatformDataInterface((PlatformBackend.BackupCapable) backend);
            BackupInterface bi = new BackupInterface(di);

            try {
                result.put("Model", ByteUtil.fromLatin1TrimZero(bi.readProp("modelName")));
            } catch (Exception ignored) {}
            try {
                result.put("Product code", stripLeadingZeros(ByteUtil.toHex(bi.readProp("modelCode"))));
            } catch (Exception ignored) {}
            try {
                result.put("Serial number", stripLeadingZeros(ByteUtil.toHex(bi.readProp("serialNumber"))));
            } catch (Exception ignored) {}
            try {
                result.put("Backup region", bi.getRegion());
            } catch (Exception ignored) {}
        }

        if (backend instanceof PlatformBackend.FileCapable) {
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                ((PlatformBackend.FileCapable) backend).readFile("/setting/updater/dat4", bos, null);
                byte[] d = bos.toByteArray();
                if (d.length == 2) {
                    result.put("Firmware version", String.format("%x.%02x", d[1] & 0xFF, d[0] & 0xFF));
                }
            } catch (Exception ignored) {}
        }

        if (backend instanceof PlatformBackend.BackupCapable) {
            BackupInterface.PlatformDataInterface di =
                    new BackupInterface.PlatformDataInterface((PlatformBackend.BackupCapable) backend);
            BackupInterface bi = new BackupInterface(di);
            try {
                String ver = ByteUtil.fromLatin1TrimZero(bi.readProp("androidPlatformVersion"));
                if (!ver.isEmpty()) {
                    result.put("Android platform version", ver);
                }
            } catch (Exception ignored) {}
        }
        return result;
    }

    private static String stripLeadingZeros(String s) {
        int i = 0;
        while (i < s.length() - 1 && s.charAt(i) == '0') i++;
        return s.substring(i);
    }
}
