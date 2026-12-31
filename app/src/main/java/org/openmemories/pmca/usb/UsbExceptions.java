package org.openmemories.pmca.usb;

public final class UsbExceptions {
    private UsbExceptions() {}

    public static class MscException extends RuntimeException {
        public MscException(String message) {
            super(message);
        }
    }

    public static class UnknownMscException extends MscException {
        public UnknownMscException(String message) {
            super(message);
        }
    }

    public static class MtpException extends RuntimeException {
        public MtpException(String message) {
            super(message);
        }
    }

    public static class InvalidCommandException extends RuntimeException {
        public InvalidCommandException(String message) {
            super(message);
        }
    }
}
