package org.openmemories.pmca.usb;

import org.openmemories.pmca.util.ByteUtil;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class MscBbbDriver extends GenericUsbDriver implements BaseMscDriver {
    private static final int MSC_OC_REQUEST_SENSE = 0x03;
    private static final int DIRECTION_WRITE = 0x00;
    private static final int DIRECTION_READ = 0x80;
    private static final int CBW_SIZE = 31;
    private static final int CSW_SIZE = 13;

    public MscBbbDriver(UsbBackend backend) {
        super(backend);
    }

    private void writeCommand(int direction, byte[] command, int dataSize, int tag, int lun) {
        ByteBuffer buf = ByteUtil.allocLe(CBW_SIZE);
        buf.put("USBC".getBytes(StandardCharsets.ISO_8859_1));
        buf.putInt(tag);
        buf.putInt(dataSize);
        buf.put((byte) direction);
        buf.put((byte) lun);
        buf.put((byte) command.length);
        buf.put(ByteUtil.ljustZero(command, 16));
        write(buf.array());
    }

    private MscSense readResponse(boolean failOnError) {
        byte[] raw = read(CSW_SIZE);
        if (raw.length < CSW_SIZE) {
            throw new IllegalStateException("Short CSW response: " + raw.length);
        }
        ByteBuffer buf = ByteUtil.le(raw);
        byte[] sig = new byte[4];
        buf.get(sig);
        if (!Arrays.equals(sig, "USBS".getBytes(StandardCharsets.ISO_8859_1))) {
            throw new IllegalStateException("Wrong status signature");
        }
        buf.getInt(); // tag
        buf.getInt(); // dataResidue
        int status = buf.get() & 0xFF;
        if (status != 0) {
            if (failOnError) {
                throw new UsbExceptions.MscException("Mass storage error");
            }
            return requestSense();
        }
        return MscSense.OK;
    }

    public MscSense requestSense() {
        int size = 18;
        byte[] cmd = new byte[] { MSC_OC_REQUEST_SENSE, 0, 0, 0, (byte) size, 0 };
        ReadResult res = sendReadCommand(cmd, size, true);
        return MscSense.parse(res.data);
    }

    @Override
    public MscSense sendCommand(byte[] command) {
        return sendCommand(command, false);
    }

    public MscSense sendCommand(byte[] command, boolean failOnError) {
        writeCommand(DIRECTION_WRITE, command, 0, 0, 0);
        return readResponse(failOnError);
    }

    @Override
    public MscSense sendWriteCommand(byte[] command, byte[] data) {
        return sendWriteCommand(command, data, false);
    }

    public MscSense sendWriteCommand(byte[] command, byte[] data, boolean failOnError) {
        writeCommand(DIRECTION_WRITE, command, data.length, 0, 0);
        boolean stalled = false;
        try {
            write(data);
        } catch (GenericUsbException e) {
            stalled = true;
            backend.clearHalt(epOut.get(0));
        }
        MscSense sense = readResponse(failOnError);
        if (stalled && MscSense.OK.equals(sense)) {
            throw new UsbExceptions.MscException("Mass storage write error");
        }
        return sense;
    }

    @Override
    public ReadResult sendReadCommand(byte[] command, int size) {
        return sendReadCommand(command, size, false);
    }

    public ReadResult sendReadCommand(byte[] command, int size, boolean failOnError) {
        writeCommand(DIRECTION_READ, command, size, 0, 0);
        boolean stalled = false;
        byte[] data = new byte[0];
        try {
            data = read(size);
        } catch (GenericUsbException e) {
            stalled = true;
            backend.clearHalt(epIn.get(0));
        }
        MscSense sense = readResponse(failOnError);
        if (stalled && MscSense.OK.equals(sense)) {
            throw new UsbExceptions.MscException("Mass storage read error");
        }
        return new ReadResult(sense, data);
    }
}
