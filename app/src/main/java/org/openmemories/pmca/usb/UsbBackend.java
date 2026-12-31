package org.openmemories.pmca.usb;

import java.util.List;

public interface UsbBackend extends AutoCloseable {
    void reset();
    void clearHalt(int endpointAddress);
    int getVendorId();
    int getProductId();
    List<UsbEndpointInfo> getEndpoints();
    byte[] read(int endpointAddress, int length, int timeoutMs);
    void write(int endpointAddress, byte[] data);
    void classInterfaceRequestOut(int request, int value, int index, byte[] data);
    void vendorRequestOut(int request, int value, int index, byte[] data);

    @Override
    default void close() {}
}
