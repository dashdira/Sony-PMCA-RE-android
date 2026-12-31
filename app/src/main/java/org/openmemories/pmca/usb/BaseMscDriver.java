package org.openmemories.pmca.usb;

public interface BaseMscDriver extends AutoCloseable {
    final class MscSense {
        public static final MscSense OK = new MscSense(0, 0, 0);
        public static final MscSense ERROR_UNKNOWN = new MscSense(0x02, 0xff, 0xff);

        public final int key;
        public final int asc;
        public final int ascq;

        public MscSense(int key, int asc, int ascq) {
            this.key = key;
            this.asc = asc;
            this.ascq = ascq;
        }

        public static MscSense parse(byte[] buf) {
            return new MscSense(buf[2] & 0x0F, buf[12] & 0xFF, buf[13] & 0xFF);
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof MscSense)) return false;
            MscSense s = (MscSense) o;
            return key == s.key && asc == s.asc && ascq == s.ascq;
        }

        @Override
        public String toString() {
            return String.format("0x%x 0x%x 0x%x", key, asc, ascq);
        }
    }

    final class ReadResult {
        public final MscSense sense;
        public final byte[] data;

        public ReadResult(MscSense sense, byte[] data) {
            this.sense = sense;
            this.data = data;
        }
    }

    void reset();
    MscSense sendCommand(byte[] command);
    MscSense sendWriteCommand(byte[] command, byte[] data);
    ReadResult sendReadCommand(byte[] command, int size);

    @Override
    default void close() {}
}
