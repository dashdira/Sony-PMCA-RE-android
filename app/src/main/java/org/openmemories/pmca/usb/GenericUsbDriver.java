package org.openmemories.pmca.usb;

import java.util.ArrayList;
import java.util.List;

public class GenericUsbDriver implements AutoCloseable {
    public final UsbBackend backend;
    public final List<Integer> epIn;
    public final List<Integer> epOut;

    public GenericUsbDriver(UsbBackend backend) {
        this.backend = backend;
        this.epIn = findEndpoints(UsbConstantsEx.USB_ENDPOINT_TYPE_BULK, UsbConstantsEx.USB_ENDPOINT_IN);
        if (this.epIn.isEmpty()) {
            throw new IllegalStateException("No in endpoint found");
        }
        this.epOut = findEndpoints(UsbConstantsEx.USB_ENDPOINT_TYPE_BULK, UsbConstantsEx.USB_ENDPOINT_OUT);
        if (this.epOut.isEmpty()) {
            throw new IllegalStateException("No out endpoint found");
        }
    }

    private List<Integer> findEndpoints(int type, int direction) {
        List<Integer> eps = new ArrayList<>();
        for (UsbEndpointInfo ep : backend.getEndpoints()) {
            if (ep.type == type && (ep.address & UsbConstantsEx.USB_ENDPOINT_MASK) == direction) {
                eps.add(ep.address);
            }
        }
        return eps;
    }

    public void reset() {
        backend.reset();
    }

    public int getVendorId() {
        return backend.getVendorId();
    }

    public int getProductId() {
        return backend.getProductId();
    }

    public byte[] read(int length) {
        return read(length, 0, 5000);
    }

    public byte[] read(int length, int epIndex, int timeoutMs) {
        return backend.read(epIn.get(epIndex), length, timeoutMs);
    }

    public void write(byte[] data) {
        write(data, 0);
    }

    public void write(byte[] data, int epIndex) {
        backend.write(epOut.get(epIndex), data);
    }

    public void vendorRequestOut(int request, int value, int index, byte[] data) {
        backend.vendorRequestOut(request, value, index, data);
    }

    @Override
    public void close() {
        backend.close();
    }
}
