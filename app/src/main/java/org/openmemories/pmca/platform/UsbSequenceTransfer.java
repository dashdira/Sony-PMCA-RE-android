package org.openmemories.pmca.platform;

import org.openmemories.pmca.usb.SonyUsb;
import org.openmemories.pmca.util.ByteUtil;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;

public final class UsbSequenceTransfer {
    private static final int USB_STATUS_CANCEL = 1;
    private static final int DATA_CHUNK_SIZE = 0xfff8;

    private final SonyUsb.SonyUpdaterDevice dev;
    private final int cmd;
    private int sequence = 0;

    public UsbSequenceTransfer(SonyUsb.SonyUpdaterDevice dev, int cmd) {
        this.dev = dev;
        this.cmd = cmd;
    }

    public byte[] send(byte[] data, int bufferSize) {
        byte[] payload = ByteUtil.concat(ByteUtil.dump32le(sequence & 0xFFFFFFFFL), data);
        byte[] resp = dev.sendSonyExtCommand(cmd, payload, 4 + bufferSize);
        long respSeq = ByteUtil.u32le(resp, 0);
        if (respSeq != (sequence & 0xFFFFFFFFL)) {
            throw new IllegalStateException("Wrong USB shell sequence: expected " + sequence + ", got " + respSeq);
        }
        sequence++;
        return ByteUtil.slice(resp, 4, resp.length);
    }

    public void readStream(OutputStream out) throws IOException {
        while (true) {
            boolean cancelled = Thread.currentThread().isInterrupted();
            byte[] status = ByteUtil.dump32le(cancelled ? USB_STATUS_CANCEL : 0);
            byte[] resp = send(status, 4 + DATA_CHUNK_SIZE);
            int size = (int) ByteUtil.u32le(resp, 0);
            if (size > 0) {
                out.write(resp, 4, size);
            }
            if (size == 0 || cancelled) {
                break;
            }
        }
    }

    public void writeStream(InputStream in) throws IOException {
        byte[] chunkBuf = new byte[DATA_CHUNK_SIZE];
        while (true) {
            boolean cancelled = Thread.currentThread().isInterrupted();
            int read = 0;
            if (!cancelled) {
                while (read < DATA_CHUNK_SIZE) {
                    int n = in.read(chunkBuf, read, DATA_CHUNK_SIZE - read);
                    if (n < 0) break;
                    read += n;
                }
            }
            ByteBuffer msg = ByteUtil.allocLe(4 + DATA_CHUNK_SIZE);
            msg.putInt(read);
            msg.put(chunkBuf, 0, read);
            byte[] resp = send(msg.array(), 4);
            int status = (int) ByteUtil.u32le(resp, 0);
            if (read == 0 || status == USB_STATUS_CANCEL) {
                break;
            }
        }
    }
}
