package org.openmemories.pmca.usb;

import org.openmemories.pmca.util.ByteUtil;

public class MscCbiDriver extends GenericUsbDriver implements BaseMscDriver {
    public MscCbiDriver(UsbBackend backend) {
        super(backend);
    }

    private void writeCommand(byte[] command) {
        backend.classInterfaceRequestOut(0, 0, 0, ByteUtil.ljustZero(command, 12));
    }

    @Override
    public MscSense sendCommand(byte[] command) {
        writeCommand(command);
        return MscSense.OK;
    }

    @Override
    public MscSense sendWriteCommand(byte[] command, byte[] data) {
        writeCommand(command);
        write(data);
        return MscSense.OK;
    }

    @Override
    public ReadResult sendReadCommand(byte[] command, int size) {
        writeCommand(command);
        byte[] data = read(size);
        return new ReadResult(MscSense.OK, data);
    }
}
