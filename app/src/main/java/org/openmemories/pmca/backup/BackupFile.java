package org.openmemories.pmca.backup;

import org.openmemories.pmca.util.ByteUtil;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Parser and patcher for Sony camera Backup.bin (BK2 and BK4 formats).
 */
public final class BackupFile {
    public static final int HEADER_SIZE = 0x100;
    private static final int SUBSYSTEM_ENTRY_SIZE = 6;

    public static final class BackupProperty {
        public final int id;
        public final int attr;
        public final byte[] data;
        public final byte[] resetData;

        public BackupProperty(int id, int attr, byte[] data, byte[] resetData) {
            this.id = id;
            this.attr = attr;
            this.data = data;
            this.resetData = resetData;
        }
    }

    private static final class PropertyPtr {
        final int attr;
        final int size;
        final int maxSize;
        final int offset;

        PropertyPtr(int attr, int size, int maxSize, int offset) {
            this.attr = attr;
            this.size = size;
            this.maxSize = maxSize;
            this.offset = offset;
        }
    }

    private final byte[] buf;
    public final int revision;
    public final int numSubsystems;
    public final int numProperties;
    public final int dataOffset;
    public final int dataSize;
    public final int size;
    private final int propertyEntrySize;
    private final int subsystemTableOffset;
    private final int propertyTableOffset;

    public BackupFile(byte[] rawBytes) {
        if (rawBytes.length < HEADER_SIZE) {
            throw new IllegalArgumentException("Invalid backup file (too small)");
        }
        this.buf = Arrays.copyOf(rawBytes, rawBytes.length);

        byte[] rev = ByteUtil.slice(buf, 0x0C, 0x10);
        if (rev[0] != 'B' || rev[1] != 'K' || rev[3] != 0) {
            throw new IllegalArgumentException("Invalid backup file revision");
        }
        this.revision = rev[2] - '0';
        if (this.revision != 2 && this.revision != 4) {
            throw new IllegalArgumentException("Invalid backup revision: " + this.revision);
        }

        this.numSubsystems = (int) ByteUtil.u32le(buf, 0x10);
        this.numProperties = (int) ByteUtil.u32le(buf, 0x14);
        this.dataOffset = (int) ByteUtil.u32le(buf, 0x18);
        this.dataSize = (int) ByteUtil.u32le(buf, 0x1C);
        this.size = this.dataOffset + this.dataSize;
        if (this.size > this.buf.length || this.dataOffset < HEADER_SIZE) {
            throw new IllegalArgumentException("Invalid backup data bounds");
        }

        long checksum = ByteUtil.u32le(buf, 0x20);
        if (checksum != calcChecksum()) {
            throw new IllegalArgumentException("Wrong backup checksum");
        }

        this.propertyEntrySize = (this.revision >= 4) ? 6 : 5;
        this.subsystemTableOffset = HEADER_SIZE;
        this.propertyTableOffset = this.subsystemTableOffset + this.numSubsystems * SUBSYSTEM_ENTRY_SIZE;
        if (this.propertyTableOffset + this.numProperties * this.propertyEntrySize > this.dataOffset) {
            throw new IllegalArgumentException("Invalid backup data offset");
        }
    }

    public byte[] getBytes() {
        return Arrays.copyOf(buf, buf.length);
    }

    private long calcChecksum() {
        long sum = 0;
        for (int i = 0; i < 0x20; i++) {
            sum += (buf[i] & 0xFFL);
        }
        for (int i = 0x24; i < size; i++) {
            sum += (buf[i] & 0xFFL);
        }
        return sum & 0xFFFFFFFFL;
    }

    public void updateChecksum() {
        long sum = calcChecksum();
        byte[] b = ByteUtil.dump32le(sum);
        System.arraycopy(b, 0, buf, 0x20, 4);
    }

    public String getRegion() {
        return ByteUtil.fromLatin1TrimZero(ByteUtil.slice(buf, 0xC0, 0xE0));
    }

    public int getId1() {
        return (int) ByteUtil.u32le(buf, 0x28);
    }

    public void setId1(boolean enable) {
        byte[] b = ByteUtil.dump32le(enable ? 1L : 0L);
        System.arraycopy(b, 0, buf, 0x28, 4);
    }

    private int[] readSubsystemTable(int i) {
        if (i < 0 || i >= numSubsystems) {
            throw new IllegalArgumentException("Invalid subsystem id: " + i);
        }
        int off = subsystemTableOffset + i * SUBSYSTEM_ENTRY_SIZE;
        int numProps = ByteUtil.u16le(buf, off);
        int ptr = (int) ByteUtil.u32le(buf, off + 2);
        if (ptr + numProps > numProperties) {
            throw new IllegalStateException("Invalid subsystem entry");
        }
        return new int[] { numProps, ptr };
    }

    private int getPropertyTableOffset(int id) {
        int subIdx = id >>> 16;
        int propIdx = id & 0xFFFF;
        int[] sub = readSubsystemTable(subIdx);
        if (propIdx >= sub[0]) {
            throw new IllegalArgumentException(String.format("Invalid property id: 0x%08x", id));
        }
        return propertyTableOffset + (sub[1] + propIdx) * propertyEntrySize;
    }

    private long[] readPropertyTable(int id) {
        int off = getPropertyTableOffset(id);
        int attr;
        long ptr;
        if (revision >= 4) {
            attr = ByteUtil.u16le(buf, off);
            ptr = ByteUtil.u32le(buf, off + 2);
        } else {
            attr = ByteUtil.u8(buf, off);
            ptr = ByteUtil.u32le(buf, off + 1);
        }
        return new long[] { attr, ptr };
    }

    private void writePropertyTable(int id, int attr, long ptr) {
        int off = getPropertyTableOffset(id);
        if (revision >= 4) {
            System.arraycopy(ByteUtil.dump16le(attr), 0, buf, off, 2);
            System.arraycopy(ByteUtil.dump32le(ptr), 0, buf, off + 2, 4);
        } else {
            buf[off] = (byte) (attr & 0xFF);
            System.arraycopy(ByteUtil.dump32le(ptr), 0, buf, off + 1, 4);
        }
    }

    private PropertyPtr readPropertyPtr(int id) {
        long[] tbl = readPropertyTable(id);
        int attr = (int) tbl[0];
        long ptr = tbl[1];
        if (ptr == 0xFFFFFFFFL) {
            throw new IllegalArgumentException(String.format("Invalid property 0x%08x", id));
        }
        int propSize = (int) ((ptr >>> 24) & 0xFF);
        int maxSize = propSize;
        int offset = (int) (ptr & 0xFFFFFFL);
        if (offset < dataOffset) {
            throw new IllegalStateException("Invalid property offset");
        }
        if (propSize == 0xFF) {
            propSize = ByteUtil.u16le(buf, offset);
            maxSize = propSize;
            offset += 2;
        } else if (propSize == 0) {
            propSize = ByteUtil.u16le(buf, offset);
            maxSize = ByteUtil.u16le(buf, offset + 2);
            offset += 4;
        }
        if (propSize > maxSize || offset + maxSize > size) {
            throw new IllegalStateException("Invalid property size");
        }
        return new PropertyPtr(attr, propSize, maxSize, offset);
    }

    public BackupProperty getProperty(int id) {
        PropertyPtr p = readPropertyPtr(id);
        byte[] data = Arrays.copyOfRange(buf, p.offset, p.offset + p.size);
        byte[] resetData = null;
        if ((p.attr & 0x74) != 0 && p.offset + p.maxSize + p.size <= buf.length) {
            resetData = Arrays.copyOfRange(buf, p.offset + p.maxSize, p.offset + p.maxSize + p.size);
        }
        return new BackupProperty(id, p.attr, data, resetData);
    }

    public void setProperty(int id, byte[] data) {
        PropertyPtr p = readPropertyPtr(id);
        if (data.length != p.size) {
            throw new IllegalArgumentException("Wrong data size for property " + String.format("0x%08x", id));
        }
        System.arraycopy(data, 0, buf, p.offset, data.length);
    }

    public void setPropertyAttr(int id, int attr) {
        long ptr = readPropertyTable(id)[1];
        writePropertyTable(id, attr, ptr);
    }

    public List<BackupProperty> listProperties() {
        List<BackupProperty> list = new ArrayList<>();
        for (int i = 0; i < numSubsystems; i++) {
            int[] sub = readSubsystemTable(i);
            for (int j = 0; j < sub[0]; j++) {
                int id = (i << 16) | j;
                long ptr = readPropertyTable(id)[1];
                if (ptr != 0xFFFFFFFFL) {
                    list.add(getProperty(id));
                }
            }
        }
        return list;
    }
}
