package org.openmemories.pmca.usb;

import org.openmemories.pmca.util.ByteUtil;

import java.nio.charset.StandardCharsets;

public class MscDevice implements AutoCloseable {
    public static final int MSC_OC_INQUIRY = 0x12;
    public static final BaseMscDriver.MscSense MSC_SENSE_INVALID_COMMAND = new BaseMscDriver.MscSense(0x5, 0x20, 0x0);

    public static final class DeviceInfo {
        public final String manufacturer;
        public final String model;

        public DeviceInfo(String manufacturer, String model) {
            this.manufacturer = manufacturer;
            this.model = model;
        }
    }

    public final BaseMscDriver driver;

    public MscDevice(BaseMscDriver driver) {
        this.driver = driver;
        reset();
    }

    protected void checkResponse(BaseMscDriver.MscSense sense) {
        if (!BaseMscDriver.MscSense.OK.equals(sense)) {
            String msg = "Mass storage error: Sense " + sense;
            if (MSC_SENSE_INVALID_COMMAND.equals(sense)) {
                throw new UsbExceptions.InvalidCommandException(msg);
            } else if (BaseMscDriver.MscSense.ERROR_UNKNOWN.equals(sense)) {
                throw new UsbExceptions.UnknownMscException(msg);
            } else {
                throw new UsbExceptions.MscException(msg);
            }
        }
    }

    public void reset() {
        driver.reset();
        driver.sendCommand(new byte[6]);
    }

    private byte[] sendInquiryCommand(int size) {
        byte[] cmd = new byte[] { (byte) MSC_OC_INQUIRY, 0, 0, 0, (byte) size, 0 };
        BaseMscDriver.ReadResult res = driver.sendReadCommand(cmd, size);
        checkResponse(res.sense);
        return res.data;
    }

    public DeviceInfo getDeviceInfo() {
        byte[] head = sendInquiryCommand(5);
        int len = 5 + ByteUtil.u8(head, 4);
        byte[] data = sendInquiryCommand(len);
        String vendor = rstripSpacesAndNull(new String(data, 8, 8, StandardCharsets.ISO_8859_1));
        String product = rstripSpacesAndNull(new String(data, 16, 16, StandardCharsets.ISO_8859_1));
        return new DeviceInfo(vendor, product);
    }

    private static String rstripSpacesAndNull(String s) {
        int end = s.length();
        while (end > 0 && (s.charAt(end - 1) == ' ' || s.charAt(end - 1) == '\0')) {
            end--;
        }
        return s.substring(0, end);
    }

    @Override
    public void close() {
        driver.close();
    }
}
