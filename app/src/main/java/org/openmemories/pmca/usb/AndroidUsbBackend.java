package org.openmemories.pmca.usb;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class AndroidUsbBackend implements UsbBackend {
    private static final int DEFAULT_TIMEOUT_MS = 5000;
    private static final int MAX_BULK_CHUNK = 16384;

    private final UsbManager usbManager;
    private final UsbDevice device;
    private final UsbInterface usbInterface;
    private UsbDeviceConnection connection;

    public AndroidUsbBackend(UsbManager usbManager, UsbDevice device, UsbInterface usbInterface) {
        this.usbManager = usbManager;
        this.device = device;
        this.usbInterface = usbInterface;
        openIfNeeded();
    }

    private synchronized void openIfNeeded() {
        if (connection == null) {
            UsbDeviceConnection conn = usbManager.openDevice(device);
            if (conn == null) {
                throw new GenericUsbException("Failed to open USB device (permission missing or disconnected)");
            }
            if (!conn.claimInterface(usbInterface, true)) {
                conn.close();
                throw new GenericUsbException("Failed to claim USB interface " + usbInterface.getId());
            }
            this.connection = conn;
        }
    }

    @Override
    public void reset() {
        openIfNeeded();
        if (!connection.claimInterface(usbInterface, true)) {
            throw new GenericUsbException("Failed to re-claim USB interface");
        }
    }

    @Override
    public void clearHalt(int endpointAddress) {
        openIfNeeded();
        // USB 2.0 CLEAR_FEATURE (0x01), ENDPOINT_HALT (0x00), recipient endpoint (0x02)
        connection.controlTransfer(0x02, 0x01, 0, endpointAddress, null, 0, DEFAULT_TIMEOUT_MS);
    }

    @Override
    public int getVendorId() {
        return device.getVendorId();
    }

    @Override
    public int getProductId() {
        return device.getProductId();
    }

    @Override
    public List<UsbEndpointInfo> getEndpoints() {
        List<UsbEndpointInfo> list = new ArrayList<>();
        for (int i = 0; i < usbInterface.getEndpointCount(); i++) {
            UsbEndpoint ep = usbInterface.getEndpoint(i);
            list.add(new UsbEndpointInfo(ep.getAddress(), ep.getType(), ep.getMaxPacketSize()));
        }
        return list;
    }

    private UsbEndpoint findEndpoint(int address) {
        for (int i = 0; i < usbInterface.getEndpointCount(); i++) {
            UsbEndpoint ep = usbInterface.getEndpoint(i);
            if (ep.getAddress() == address) {
                return ep;
            }
        }
        throw new GenericUsbException("Unknown endpoint 0x" + Integer.toHexString(address));
    }

    @Override
    public byte[] read(int endpointAddress, int length, int timeoutMs) {
        openIfNeeded();
        if (length <= 0) {
            return new byte[0];
        }
        UsbEndpoint ep = findEndpoint(endpointAddress);
        int timeout = timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS;
        if (length <= MAX_BULK_CHUNK) {
            byte[] buf = new byte[length];
            int n = connection.bulkTransfer(ep, buf, 0, length, timeout);
            if (n < 0) {
                throw new GenericUsbException("USB bulk read error on ep 0x" + Integer.toHexString(endpointAddress));
            }
            return n == length ? buf : Arrays.copyOf(buf, n);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(length);
        byte[] chunk = new byte[MAX_BULK_CHUNK];
        int remaining = length;
        while (remaining > 0) {
            int toRead = Math.min(MAX_BULK_CHUNK, remaining);
            int n = connection.bulkTransfer(ep, chunk, 0, toRead, timeout);
            if (n < 0) {
                throw new GenericUsbException("USB bulk read error on ep 0x" + Integer.toHexString(endpointAddress));
            }
            if (n > 0) {
                out.write(chunk, 0, n);
                remaining -= n;
            }
            if (n < toRead) {
                break;
            }
        }
        return out.toByteArray();
    }

    @Override
    public void write(int endpointAddress, byte[] data) {
        openIfNeeded();
        UsbEndpoint ep = findEndpoint(endpointAddress);
        if (data.length == 0) {
            int n = connection.bulkTransfer(ep, data, 0, 0, DEFAULT_TIMEOUT_MS);
            if (n < 0) {
                throw new GenericUsbException("USB bulk ZLP write error");
            }
            return;
        }
        int offset = 0;
        while (offset < data.length) {
            int chunkLen = Math.min(MAX_BULK_CHUNK, data.length - offset);
            int n = connection.bulkTransfer(ep, data, offset, chunkLen, DEFAULT_TIMEOUT_MS);
            if (n < 0) {
                throw new GenericUsbException("USB bulk write error on ep 0x" + Integer.toHexString(endpointAddress));
            }
            if (n == 0 && chunkLen > 0) {
                throw new GenericUsbException("USB bulk write transferred 0 bytes");
            }
            offset += n;
        }
    }

    @Override
    public void classInterfaceRequestOut(int request, int value, int index, byte[] data) {
        openIfNeeded();
        byte[] payload = data != null ? data : new byte[0];
        int n = connection.controlTransfer(0x21, request, value, index, payload, payload.length, DEFAULT_TIMEOUT_MS);
        if (n < 0) {
            throw new GenericUsbException("USB class interface control transfer failed");
        }
    }

    @Override
    public void vendorRequestOut(int request, int value, int index, byte[] data) {
        openIfNeeded();
        byte[] payload = data != null ? data : new byte[0];
        int n = connection.controlTransfer(0x43, request, value, index, payload, payload.length, DEFAULT_TIMEOUT_MS);
        if (n < 0) {
            throw new GenericUsbException("USB vendor control transfer failed");
        }
    }

    @Override
    public synchronized void close() {
        if (connection != null) {
            try {
                connection.releaseInterface(usbInterface);
            } catch (Throwable ignored) {
            }
            try {
                connection.close();
            } catch (Throwable ignored) {
            }
            connection = null;
        }
    }
}
