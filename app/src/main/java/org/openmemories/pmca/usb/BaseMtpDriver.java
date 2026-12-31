package org.openmemories.pmca.usb;

public interface BaseMtpDriver extends AutoCloseable {
    final class ReadResult {
        public final int code;
        public final byte[] data;

        public ReadResult(int code, byte[] data) {
            this.code = code;
            this.data = data;
        }
    }

    void reset();
    int sendCommand(int code, int[] args);
    int sendWriteCommand(int code, int[] args, byte[] data);
    ReadResult sendReadCommand(int code, int[] args);

    @Override
    default void close() {}
}
