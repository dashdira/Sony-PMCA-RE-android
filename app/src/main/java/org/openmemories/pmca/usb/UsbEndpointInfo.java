package org.openmemories.pmca.usb;

public class UsbEndpointInfo {
    public final int address;
    public final int type;
    public final int maxPacketSize;

    public UsbEndpointInfo(int address, int type, int maxPacketSize) {
        this.address = address;
        this.type = type;
        this.maxPacketSize = maxPacketSize;
    }
}
