package org.openmemories.pmca.platform;

import org.openmemories.pmca.util.ByteUtil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

public class BackupInterface {
    public interface DataInterface {
        String getRegion() throws IOException;
        byte[] readProp(int id) throws IOException;
        void writeProp(int id, byte[] data) throws IOException;
    }

    public static final class PlatformDataInterface implements DataInterface {
        private final PlatformBackend.BackupCapable backend;

        public PlatformDataInterface(PlatformBackend.BackupCapable backend) {
            this.backend = backend;
        }

        @Override
        public String getRegion() throws IOException {
            byte[] status = backend.getBackupStatus();
            return ByteUtil.fromLatin1TrimZero(ByteUtil.slice(status, 0x14, status.length));
        }

        @Override
        public byte[] readProp(int id) throws IOException {
            return backend.readBackup(id);
        }

        @Override
        public void writeProp(int id, byte[] data) throws IOException {
            backend.writeBackup(id, data);
        }
    }

    public interface BaseProp {
        byte[] read() throws IOException;
        void write(byte[] data) throws IOException;
    }

    public static final class BackupProp implements BaseProp {
        private final DataInterface dataInterface;
        private final int id;
        private final int size;

        public BackupProp(DataInterface dataInterface, int id, int size) {
            this.dataInterface = dataInterface;
            this.id = id;
            this.size = size;
        }

        @Override
        public byte[] read() throws IOException {
            byte[] data = dataInterface.readProp(id);
            if (data.length != size) {
                throw new IllegalStateException("Wrong backup property size");
            }
            return data;
        }

        @Override
        public void write(byte[] data) throws IOException {
            if (data.length != size) {
                throw new IllegalArgumentException("Wrong backup property size");
            }
            dataInterface.writeProp(id, data);
        }
    }

    public static final class CompoundBackupProp implements BaseProp {
        private final BackupProp[] props;
        private final int totalSize;

        public CompoundBackupProp(DataInterface dataInterface, int[][] idSizes) {
            this.props = new BackupProp[idSizes.length];
            int total = 0;
            for (int i = 0; i < idSizes.length; i++) {
                this.props[i] = new BackupProp(dataInterface, idSizes[i][0], idSizes[i][1]);
                total += idSizes[i][1];
            }
            this.totalSize = total;
        }

        @Override
        public byte[] read() throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(totalSize);
            for (BackupProp p : props) {
                bos.write(p.read());
            }
            return bos.toByteArray();
        }

        @Override
        public void write(byte[] data) throws IOException {
            if (data.length != totalSize) {
                throw new IllegalArgumentException("Wrong compound property size");
            }
            int off = 0;
            for (BackupProp p : props) {
                byte[] part = ByteUtil.slice(data, off, off + p.size);
                p.write(part);
                off += p.size;
            }
        }
    }

    private static final Map<String, int[]> DEFAULT_LANGUAGES;
    static {
        Map<String, int[]> m = new HashMap<>();
        m.put("ALLLANG", new int[]{1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1});
        m.put("AP2",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,0,0,0,0,0,0});
        m.put("AU2",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,1,0,1,0,0,0});
        m.put("CA2",     new int[]{1,0,1,0,1,1,0,0,1,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0});
        m.put("CE",      new int[]{1,0,1,1,1,1,1,0,0,0,0,1,1,0,0,1,1,1,1,1,1,1,0,0,0,1,0,1,0,0,0,0,0,0,0});
        m.put("CE3",     new int[]{1,0,1,1,1,1,1,0,0,0,0,1,0,0,0,1,1,1,1,1,1,1,1,0,0,1,1,1,1,0,0,0,0,0,0});
        m.put("CE7",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,1,0,1,0,0,0});
        m.put("CEC",     new int[]{1,0,1,1,1,1,1,0,0,0,0,1,1,0,0,1,1,1,1,1,1,1,0,0,0,1,0,1,0,0,1,0,0,0,0});
        m.put("CEH",     new int[]{1,0,1,1,1,1,1,0,0,0,0,1,0,0,0,1,1,1,1,1,1,1,1,0,0,1,1,1,1,0,0,0,0,0,0});
        m.put("CN1",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,1,0,1,0,0,0});
        m.put("CN2",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,0,0,0,1,0,0,0,0,0,0,0,1,0,0,0});
        m.put("E32",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,1,0,1,0,0,0});
        m.put("E33",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,1,0,1,0,0,0});
        m.put("E37",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,1,0,1,0,0,0});
        m.put("E38",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,0,0,0,1,0,0,0,0,0,0,0,1,0,0,0});
        m.put("EA8",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,1,0,1,0,0,0});
        m.put("HK1",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,1,0,1,0,0,0});
        m.put("IN5",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,0,0,0,0,0,0});
        m.put("J1",      new int[]{0,1,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0});
        m.put("JE3",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,0,0,0,0,0,0});
        m.put("KR2",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,1,0,1,0,0,0});
        m.put("RU2",     new int[]{1,0,1,1,1,1,1,0,0,0,0,1,1,0,0,1,1,1,1,1,1,1,0,0,0,1,0,1,0,0,0,0,0,0,0});
        m.put("RU3",     new int[]{1,0,1,1,1,1,1,0,0,0,0,1,1,0,0,1,1,1,1,1,1,1,1,0,0,1,1,1,0,0,1,0,0,0,0});
        m.put("TW6",     new int[]{1,0,1,0,1,0,1,1,1,1,1,0,0,1,1,0,0,0,0,0,1,0,0,1,1,0,0,0,0,1,0,1,0,0,0});
        m.put("U2",      new int[]{1,0,1,0,1,1,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0});
        m.put("UC2",     new int[]{1,0,1,0,1,1,0,1,1,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0});
        DEFAULT_LANGUAGES = Collections.unmodifiableMap(m);
    }

    private final DataInterface dataInterface;
    private final Map<String, BaseProp> props = new LinkedHashMap<>();

    public BackupInterface(DataInterface dataInterface) {
        this.dataInterface = dataInterface;
        props.put("androidPlatformVersion", new BackupProp(dataInterface, 0x01660024, 8));
        props.put("modelCode", new BackupProp(dataInterface, 0x00e70000, 5));
        props.put("modelName", new BackupProp(dataInterface, 0x003e0005, 16));
        props.put("serialNumber", new BackupProp(dataInterface, 0x00e70003, 4));

        int[][] recLimitIds = new int[3][2];
        for (int i = 0; i < 3; i++) {
            recLimitIds[i] = new int[] { 0x003c0373 + i, 1 };
        }
        props.put("recLimit", new CompoundBackupProp(dataInterface, recLimitIds));
        props.put("recLimit4k", new BackupProp(dataInterface, 0x003c04b6, 2));
        props.put("palNtscSelector", new BackupProp(dataInterface, 0x01070148, 1));

        int[][] langIds = new int[35][2];
        for (int i = 0; i < 35; i++) {
            langIds[i] = new int[] { 0x010d008f + i, 1 };
        }
        props.put("language", new CompoundBackupProp(dataInterface, langIds));
        props.put("usbAppInstaller", new BackupProp(dataInterface, 0x01640001, 1));
    }

    public byte[] readProp(String name) throws IOException {
        return props.get(name).read();
    }

    public void writeProp(String name, byte[] data) throws IOException {
        props.get(name).write(data);
    }

    public String getRegion() throws IOException {
        return dataInterface.getRegion();
    }

    public int[] getDefaultLanguages(String region) {
        int[] res = DEFAULT_LANGUAGES.get(region);
        if (res == null) {
            throw new IllegalArgumentException("Unknown region: " + region);
        }
        return res;
    }
}
