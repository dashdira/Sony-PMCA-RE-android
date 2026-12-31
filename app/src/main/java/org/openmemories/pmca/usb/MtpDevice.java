package org.openmemories.pmca.usb;

import org.openmemories.pmca.util.ByteUtil;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public class MtpDevice implements AutoCloseable {
    public static final int PTP_OC_GetDeviceInfo = 0x1001;
    public static final int PTP_OC_OpenSession = 0x1002;
    public static final int PTP_OC_CloseSession = 0x1003;

    public static final int PTP_RC_OK = 0x2001;
    public static final int PTP_RC_SessionNotOpen = 0x2003;
    public static final int PTP_RC_ParameterNotSupported = 0x2006;
    public static final int PTP_RC_DeviceBusy = 0x2019;
    public static final int PTP_RC_SessionAlreadyOpened = 0x201E;

    public static final class DeviceInfo {
        public final String manufacturer;
        public final String model;
        public final String serialNumber;
        public final Set<Integer> operationsSupported;
        public final String vendorExtension;

        public DeviceInfo(String manufacturer, String model, String serialNumber,
                          Set<Integer> operationsSupported, String vendorExtension) {
            this.manufacturer = manufacturer;
            this.model = model;
            this.serialNumber = serialNumber;
            this.operationsSupported = operationsSupported;
            this.vendorExtension = vendorExtension;
        }
    }

    public final BaseMtpDriver driver;

    public MtpDevice(BaseMtpDriver driver) {
        this.driver = driver;
        driver.reset();
        openSession(1);
    }

    protected void checkResponse(int code, int... acceptedCodes) {
        if (code == PTP_RC_OK) return;
        for (int ok : acceptedCodes) {
            if (code == ok) return;
        }
        String msg = String.format("MTP error 0x%x", code);
        if (code == PTP_RC_ParameterNotSupported) {
            throw new UsbExceptions.InvalidCommandException(msg);
        } else {
            throw new UsbExceptions.MtpException(msg);
        }
    }

    public void openSession(int id) {
        int response = driver.sendCommand(PTP_OC_OpenSession, new int[] { id });
        checkResponse(response, PTP_RC_SessionAlreadyOpened);
    }

    public void closeSession() {
        int response = driver.sendCommand(PTP_OC_CloseSession, new int[0]);
        checkResponse(response, PTP_RC_SessionNotOpen);
    }

    public DeviceInfo getDeviceInfo() {
        BaseMtpDriver.ReadResult res = driver.sendReadCommand(PTP_OC_GetDeviceInfo, new int[0]);
        checkResponse(res.code);
        return parseDeviceInfo(res.data);
    }

    private static final class Cursor {
        final byte[] data;
        int offset;

        Cursor(byte[] data, int offset) {
            this.data = data;
            this.offset = offset;
        }

        String readString() {
            int len = ByteUtil.u8(data, offset);
            offset += 1;
            int end = offset + 2 * len;
            if (len == 0) {
                return "";
            }
            String s = new String(data, offset, 2 * len, StandardCharsets.UTF_16LE);
            offset = end;
            if (!s.isEmpty() && s.charAt(s.length() - 1) == '\0') {
                return s.substring(0, s.length() - 1);
            }
            return s;
        }

        Set<Integer> readIntArrayAsSet() {
            int count = (int) ByteUtil.u32le(data, offset);
            offset += 4;
            Set<Integer> set = new HashSet<>(count);
            for (int i = 0; i < count; i++) {
                set.add(ByteUtil.u16le(data, offset));
                offset += 2;
            }
            return set;
        }
    }

    private DeviceInfo parseDeviceInfo(byte[] data) {
        Cursor c = new Cursor(data, 8);
        String vendorExtension = c.readString();
        c.offset += 2;

        Set<Integer> operationsSupported = c.readIntArrayAsSet();
        c.readIntArrayAsSet(); // events
        c.readIntArrayAsSet(); // deviceProperties
        c.readIntArrayAsSet(); // captureFormats
        c.readIntArrayAsSet(); // imageFormats

        String manufacturer = c.readString();
        String model = c.readString();
        c.readString(); // version
        String serial = c.readString();
        return new DeviceInfo(manufacturer, model, serial, operationsSupported, vendorExtension);
    }

    @Override
    public void close() {
        driver.close();
    }
}
