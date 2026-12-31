package org.openmemories.pmca.firmware;

import org.openmemories.pmca.util.ByteUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

public final class FirmwareDat {
    private static final byte[] DAT_HEADER_MAGIC = new byte[] {
            (byte) 0x89, 0x55, 0x46, 0x55, 0x0d, 0x0a, 0x1a, 0x0a
    };

    public static final class FdatSlice {
        public final int offset;
        public final int size;

        public FdatSlice(int offset, int size) {
            this.offset = offset;
            this.size = size;
        }
    }

    public static final class FdatEntry {
        public final String model;
        public final String hdrAssetPath;
        public final String payloadAssetPath;

        public FdatEntry(String model, String hdrAssetPath, String payloadAssetPath) {
            this.model = model;
            this.hdrAssetPath = hdrAssetPath;
            this.payloadAssetPath = payloadAssetPath;
        }
    }

    public interface AssetSource {
        String[] list(String path) throws IOException;
        byte[] read(String path) throws IOException;
    }

    private FirmwareDat() {}

    public static FdatSlice readDat(byte[] datBytes) {
        if (datBytes.length < 8) {
            throw new IllegalArgumentException("Invalid firmware .dat file (too short)");
        }
        byte[] magic = Arrays.copyOfRange(datBytes, 0, 8);
        if (!Arrays.equals(magic, DAT_HEADER_MAGIC)) {
            throw new IllegalArgumentException("Wrong .dat firmware magic header");
        }
        int pos = 8;
        while (pos + 8 <= datBytes.length) {
            ByteBuffer h = ByteUtil.be(Arrays.copyOfRange(datBytes, pos, pos + 8));
            int size = (int) (h.getInt() & 0xFFFFFFFFL);
            byte[] type = new byte[4];
            h.get(type);
            pos += 8;
            if ("FDAT".equals(new String(type, StandardCharsets.ISO_8859_1))) {
                if (size < 0 || pos + size > datBytes.length) {
                    throw new IllegalArgumentException("Invalid FDAT chunk size");
                }
                return new FdatSlice(pos, size);
            }
            if (size < 0 || pos + size > datBytes.length) {
                break;
            }
            pos += size;
        }
        throw new IllegalArgumentException("FDAT chunk not found");
    }

    public static Map<String, FdatEntry> listFdats(AssetSource assets) throws IOException {
        Map<String, FdatEntry> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        String[] top = assets.list("fdat");
        if (top == null) return result;
        for (String name : top) {
            if (!name.endsWith(".dat")) {
                String dirPath = "fdat/" + name;
                String payloadPath = "fdat/" + name + ".dat";
                String[] models = assets.list(dirPath);
                if (models != null && models.length > 0) {
                    for (String modelFile : models) {
                        if (modelFile.endsWith(".hdr")) {
                            String modelName = modelFile.substring(0, modelFile.length() - 4);
                            result.put(modelName, new FdatEntry(modelName, dirPath + "/" + modelFile, payloadPath));
                        }
                    }
                }
            }
        }
        return Collections.unmodifiableMap(result);
    }

    public static byte[] getFdatForModel(AssetSource assets, String model) throws IOException {
        if (model == null || model.isEmpty()) return null;
        Map<String, FdatEntry> fdats = listFdats(assets);
        String probe = model.trim();
        while (!probe.isEmpty() && !Character.isDigit(probe.charAt(probe.length() - 1)) && !fdats.containsKey(probe)) {
            probe = probe.substring(0, probe.length() - 1);
        }
        FdatEntry entry = fdats.get(probe);
        if (entry == null) {
            entry = fdats.get(model.trim());
        }
        if (entry == null) return null;
        byte[] hdr = assets.read(entry.hdrAssetPath);
        byte[] payload = assets.read(entry.payloadAssetPath);
        return ByteUtil.concat(hdr, payload);
    }

    public static byte[] readStream(InputStream in) throws IOException {
        return ByteUtil.readAll(in);
    }
}
