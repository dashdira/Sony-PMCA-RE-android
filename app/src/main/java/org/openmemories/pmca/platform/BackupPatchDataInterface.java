package org.openmemories.pmca.platform;

import org.openmemories.pmca.backup.BackupFile;
import org.openmemories.pmca.util.ByteUtil;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

public final class BackupPatchDataInterface implements BackupInterface.DataInterface {
    private final PlatformBackend.BackupCapable backend;
    private final BackupFile backup;
    private Map<Integer, byte[]> patch = new LinkedHashMap<>();

    public BackupPatchDataInterface(PlatformBackend.BackupCapable backend) throws IOException {
        this.backend = backend;
        this.backup = new BackupFile(backend.getBackupData());
    }

    @Override
    public String getRegion() {
        return backup.getRegion();
    }

    @Override
    public byte[] readProp(int id) {
        if (patch.containsKey(id)) {
            return patch.get(id);
        }
        return backup.getProperty(id).data;
    }

    @Override
    public void writeProp(int id, byte[] data) {
        byte[] current = backup.getProperty(id).data;
        if (data.length != current.length) {
            throw new IllegalArgumentException("Wrong data size");
        }
        patch.put(id, Arrays.copyOf(data, data.length));
    }

    public void setProtection(boolean enabled) {
        backup.setId1(enabled);
    }

    public Map<Integer, byte[]> getPatch() {
        return new LinkedHashMap<>(patch);
    }

    public void setPatch(Map<Integer, byte[]> newPatch) {
        this.patch = new LinkedHashMap<>(newPatch);
    }

    private void applyBackupBytes() throws IOException {
        backup.updateChecksum();
        byte[] data = backup.getBytes();
        backend.setBackupData(data);
        byte[] readBack = backend.getBackupData();
        byte[] expectedSlice = ByteUtil.slice(data, 0x100, backup.size);
        byte[] actualSlice = ByteUtil.slice(readBack, 0x100, backup.size);
        if (!Arrays.equals(expectedSlice, actualSlice)) {
            throw new IllegalStateException("Cannot overwrite backup");
        }
    }

    public void apply() throws IOException {
        if (patch.isEmpty()) {
            return;
        }

        Map<Integer, Integer> patchAttr = new LinkedHashMap<>();
        for (Map.Entry<Integer, byte[]> e : patch.entrySet()) {
            int id = e.getKey();
            byte[] data = e.getValue();
            BackupFile.BackupProperty p = backup.getProperty(id);
            if (!Arrays.equals(p.data, data) && (p.attr & 1) != 0) {
                patchAttr.put(id, p.attr);
                backup.setPropertyAttr(id, p.attr & ~1);
            }
            backup.setProperty(id, data);
        }

        try {
            applyBackupBytes();
        } finally {
            if (!patchAttr.isEmpty()) {
                for (Map.Entry<Integer, Integer> e : patchAttr.entrySet()) {
                    backup.setPropertyAttr(e.getKey(), e.getValue());
                }
                applyBackupBytes();
            }
        }
    }
}
