package org.openmemories.pmca.usb;

import org.openmemories.pmca.util.ByteUtil;

import java.nio.ByteBuffer;

public class MtpDriver extends GenericUsbDriver implements BaseMtpDriver {
    private static final int MAX_PKG_LEN = 512;
    private static final int PTP_HEADER_SIZE = 12;
    private static final int TYPE_COMMAND = 1;
    private static final int TYPE_DATA = 2;
    private static final int TYPE_RESPONSE = 3;

    private int transaction = -1;

    private static final class PtpPacket {
        final int type;
        final int code;
        final int transaction;
        final byte[] payload;

        PtpPacket(int type, int code, int transaction, byte[] payload) {
            this.type = type;
            this.code = code;
            this.transaction = transaction;
            this.payload = payload;
        }
    }

    public MtpDriver(UsbBackend backend) {
        super(backend);
    }

    private void writePtp(int type, int code, int tx, byte[] data) {
        ByteBuffer buf = ByteUtil.allocLe(PTP_HEADER_SIZE + data.length);
        buf.putInt(PTP_HEADER_SIZE + data.length);
        buf.putShort((short) type);
        buf.putShort((short) code);
        buf.putInt(tx);
        buf.put(data);
        write(buf.array());
    }

    private PtpPacket readPtp() {
        byte[] data = new byte[0];
        while (data.length == 0) {
            data = read(MAX_PKG_LEN);
        }
        if (data.length < PTP_HEADER_SIZE) {
            byte[] restHeader = read(PTP_HEADER_SIZE - data.length);
            data = ByteUtil.concat(data, restHeader);
        }
        ByteBuffer h = ByteUtil.le(data);
        int size = (int) (h.getInt() & 0xFFFFFFFFL);
        int type = h.getShort() & 0xFFFF;
        int code = h.getShort() & 0xFFFF;
        int tx = h.getInt();
        while (data.length < size) {
            byte[] chunk = read(size - data.length);
            if (chunk.length == 0) {
                break;
            }
            data = ByteUtil.concat(data, chunk);
        }
        byte[] payload = ByteUtil.slice(data, PTP_HEADER_SIZE, size);
        return new PtpPacket(type, code, tx, payload);
    }

    private int readResponse() {
        PtpPacket pkt = readPtp();
        if (pkt.type != TYPE_RESPONSE) {
            throw new UsbExceptions.MtpException(String.format("Wrong response type: 0x%x", pkt.type));
        }
        return pkt.code;
    }

    private void writeInitialCommand(int code, int[] args) {
        transaction++;
        ByteBuffer buf = ByteUtil.allocLe(args.length * 4);
        for (int arg : args) {
            buf.putInt(arg);
        }
        writePtp(TYPE_COMMAND, code, transaction, buf.array());
    }

    @Override
    public int sendCommand(int code, int[] args) {
        writeInitialCommand(code, args);
        return readResponse();
    }

    @Override
    public int sendWriteCommand(int code, int[] args, byte[] data) {
        writeInitialCommand(code, args);
        writePtp(TYPE_DATA, code, transaction, data);
        return readResponse();
    }

    @Override
    public ReadResult sendReadCommand(int code, int[] args) {
        writeInitialCommand(code, args);
        PtpPacket first = readPtp();
        if (first.type == TYPE_RESPONSE) {
            return new ReadResult(first.code, new byte[0]);
        }
        if (first.type != TYPE_DATA) {
            throw new UsbExceptions.MtpException(String.format("Wrong response type: 0x%x", first.type));
        }
        int respCode = readResponse();
        return new ReadResult(respCode, first.payload);
    }
}
