package org.openmemories.pmca.usb;

public final class UsbConstantsEx {
    private UsbConstantsEx() {}

    public static final int USB_CLASS_PTP = 6;
    public static final int USB_CLASS_MSC = 8;
    public static final int USB_CLASS_VENDOR_SPECIFIC = 255;

    public static final int USB_ENDPOINT_TYPE_BULK = 2;
    public static final int USB_ENDPOINT_MASK = 0x80;
    public static final int USB_ENDPOINT_OUT = 0x00;
    public static final int USB_ENDPOINT_IN = 0x80;

    public static final int SONY_ID_VENDOR = 0x054c;
    public static final int[] SONY_ID_PRODUCT_UPDATER = {0x033a, 0x03e2};
    public static final int[] SONY_ID_PRODUCT_SENSER = {0x02a9, 0x0336};

    public static final String SONY_MANUFACTURER = "Sony Corporation";
    public static final String SONY_MANUFACTURER_SHORT = "Sony";
}
