package org.openmemories.pmca.usb;

public class GenericUsbException extends RuntimeException {
    public GenericUsbException() {
        super("USB transfer error");
    }

    public GenericUsbException(String message) {
        super(message);
    }

    public GenericUsbException(String message, Throwable cause) {
        super(message, cause);
    }
}
