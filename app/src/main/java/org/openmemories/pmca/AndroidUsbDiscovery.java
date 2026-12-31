package org.openmemories.pmca;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;

import org.openmemories.pmca.usb.AndroidUsbBackend;
import org.openmemories.pmca.usb.GenericUsbDriver;
import org.openmemories.pmca.usb.MscBbbDriver;
import org.openmemories.pmca.usb.MscCbiDriver;
import org.openmemories.pmca.usb.MscDevice;
import org.openmemories.pmca.usb.MtpDevice;
import org.openmemories.pmca.usb.MtpDriver;
import org.openmemories.pmca.usb.SonyUsb;
import org.openmemories.pmca.usb.UsbConstantsEx;
import org.openmemories.pmca.util.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class AndroidUsbDiscovery {
    public static final String ACTION_USB_PERMISSION = "org.openmemories.pmca.USB_PERMISSION";

    public enum CameraMode {
        NONE("No USB camera"),
        PERMISSION_REQUIRED("Permission required"),
        MASS_STORAGE("Mass Storage mode"),
        MTP("MTP mode"),
        APP_INSTALL("App Install mode"),
        UPDATER("Updater mode"),
        SERVICE("Service mode"),
        UNKNOWN("Unknown Sony USB device");

        public final String label;
        CameraMode(String label) { this.label = label; }
    }

    public static final class DeviceSummary {
        public final UsbDevice usbDevice;
        public final boolean hasPermission;
        public final CameraMode mode;
        public final String description;

        public DeviceSummary(UsbDevice usbDevice, boolean hasPermission, CameraMode mode, String description) {
            this.usbDevice = usbDevice;
            this.hasPermission = hasPermission;
            this.mode = mode;
            this.description = description;
        }
    }

    public static final class OpenedCamera implements AutoCloseable {
        public final SonyUsb.SonyUsbDevice sonyDevice;
        public final GenericUsbDriver rawSenserDriver;
        public final CameraMode mode;

        public OpenedCamera(SonyUsb.SonyUsbDevice sonyDevice, GenericUsbDriver rawSenserDriver, CameraMode mode) {
            this.sonyDevice = sonyDevice;
            this.rawSenserDriver = rawSenserDriver;
            this.mode = mode;
        }

        @Override
        public void close() {
            if (sonyDevice != null) {
                try { sonyDevice.close(); } catch (Throwable ignored) {}
            } else if (rawSenserDriver != null) {
                try { rawSenserDriver.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private final Context appContext;
    private final UsbManager usbManager;
    private volatile CompletableFuture<Boolean> pendingPermissionFuture;
    private volatile String pendingDeviceName;

    public AndroidUsbDiscovery(Context context) {
        this.appContext = context.getApplicationContext();
        this.usbManager = (UsbManager) appContext.getSystemService(Context.USB_SERVICE);
    }

    public UsbManager getUsbManager() {
        return usbManager;
    }

    public void onPermissionResult(UsbDevice device, boolean granted) {
        CompletableFuture<Boolean> fut = pendingPermissionFuture;
        if (fut != null && (pendingDeviceName == null || device == null || pendingDeviceName.equals(device.getDeviceName()))) {
            fut.complete(granted);
        }
    }

    public List<UsbDevice> findSonyUsbDevices() {
        List<UsbDevice> list = new ArrayList<>();
        if (usbManager == null) return list;
        for (UsbDevice dev : usbManager.getDeviceList().values()) {
            if (dev.getVendorId() == UsbConstantsEx.SONY_ID_VENDOR) {
                list.add(dev);
            }
        }
        return list;
    }

    public DeviceSummary inspectFirstDevice() {
        List<UsbDevice> devs = findSonyUsbDevices();
        if (devs.isEmpty()) {
            return new DeviceSummary(null, false, CameraMode.NONE, "Connect a Sony camera via USB OTG");
        }
        UsbDevice dev = devs.get(0);
        boolean perm = usbManager.hasPermission(dev);
        String vidPid = String.format("0x%04x:0x%04x", dev.getVendorId(), dev.getProductId());
        if (!perm) {
            String name = dev.getProductName() != null ? dev.getProductName() : "Sony Camera";
            return new DeviceSummary(dev, false, CameraMode.PERMISSION_REQUIRED, name + " (" + vidPid + ")");
        }
        CameraMode guess = guessModeFromInterfaces(dev);
        String name = dev.getProductName() != null ? dev.getProductName() : "Sony Camera";
        return new DeviceSummary(dev, true, guess, name + " (" + vidPid + ")");
    }

    private static CameraMode guessModeFromInterfaces(UsbDevice dev) {
        if (SonyUsb.isSonyMscUpdaterCamera(dev.getVendorId(), dev.getProductId())) {
            return CameraMode.UPDATER;
        }
        if (SonyUsb.isSonySenserCamera(dev.getVendorId(), dev.getProductId())) {
            return CameraMode.SERVICE;
        }
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface iface = dev.getInterface(i);
            if (iface.getInterfaceClass() == UsbConstantsEx.USB_CLASS_MSC) return CameraMode.MASS_STORAGE;
            if (iface.getInterfaceClass() == UsbConstantsEx.USB_CLASS_PTP) return CameraMode.MTP;
            if (iface.getInterfaceClass() == UsbConstantsEx.USB_CLASS_VENDOR_SPECIFIC) return CameraMode.SERVICE;
        }
        return CameraMode.UNKNOWN;
    }

    public boolean requestPermissionSync(UsbDevice device, long timeoutMs) {
        if (usbManager == null || device == null) return false;
        if (usbManager.hasPermission(device)) return true;

        CompletableFuture<Boolean> fut = new CompletableFuture<>();
        pendingDeviceName = device.getDeviceName();
        pendingPermissionFuture = fut;

        Intent intent = new Intent(ACTION_USB_PERMISSION);
        intent.setPackage(appContext.getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        PendingIntent pi = PendingIntent.getBroadcast(appContext, 0, intent, flags);
        usbManager.requestPermission(device, pi);

        try {
            Boolean res = fut.get(timeoutMs, TimeUnit.MILLISECONDS);
            return Boolean.TRUE.equals(res);
        } catch (Exception e) {
            return usbManager.hasPermission(device);
        } finally {
            pendingPermissionFuture = null;
            pendingDeviceName = null;
        }
    }

    public OpenedCamera openSingleSonyCamera(Logger log, boolean quiet) {
        List<UsbDevice> devs = findSonyUsbDevices();
        if (devs.isEmpty()) {
            throw new IllegalStateException("No Sony USB device found. Connect your camera via USB OTG.");
        }
        if (devs.size() > 1) {
            throw new IllegalStateException("Multiple Sony USB devices found. Connect only one camera.");
        }
        UsbDevice dev = devs.get(0);
        if (!usbManager.hasPermission(dev)) {
            if (!quiet && log != null) log.log("Requesting USB permission...");
            if (!requestPermissionSync(dev, 30000)) {
                throw new IllegalStateException("USB permission was not granted.");
            }
        }
        return probeDevice(dev, log, quiet);
    }

    public OpenedCamera waitForMode(Class<? extends SonyUsb.SonyUsbDevice> expectedClass, int attempts, int sleepMs, Logger log) throws InterruptedException {
        for (int i = 0; i < attempts; i++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Operation cancelled");
            }
            Thread.sleep(sleepMs);
            List<UsbDevice> devs = findSonyUsbDevices();
            if (devs.size() != 1) continue;
            UsbDevice dev = devs.get(0);
            if (!usbManager.hasPermission(dev)) {
                if (log != null) log.log("Camera reconnected — tap OK on the USB permission dialog...");
                if (!requestPermissionSync(dev, 20000)) {
                    continue;
                }
            }
            try {
                OpenedCamera cam = probeDevice(dev, log, true);
                if (expectedClass.isInstance(cam.sonyDevice)) {
                    return cam;
                }
                cam.close();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private OpenedCamera probeDevice(UsbDevice dev, Logger log, boolean quiet) {
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface iface = dev.getInterface(i);
            int cls = iface.getInterfaceClass();

            if (cls == UsbConstantsEx.USB_CLASS_MSC) {
                if (!quiet && log != null) log.log("Querying mass storage device");
                AndroidUsbBackend backend = new AndroidUsbBackend(usbManager, dev, iface);
                try {
                    int proto = iface.getInterfaceProtocol();
                    org.openmemories.pmca.usb.BaseMscDriver mscDrv;
                    if (proto == 0 || proto == 1) {
                        mscDrv = new MscCbiDriver(backend);
                    } else if (proto == 0x50) {
                        mscDrv = new MscBbbDriver(backend);
                    } else {
                        backend.close();
                        continue;
                    }
                    MscDevice msc = new MscDevice(mscDrv);
                    MscDevice.DeviceInfo info = msc.getDeviceInfo();
                    if (SonyUsb.isSonyMscCamera(info)) {
                        if (SonyUsb.isSonyMscUpdaterCamera(dev.getVendorId(), dev.getProductId())) {
                            if (!quiet && log != null) log.log(info.manufacturer + " " + info.model + " is a camera in updater mode");
                            return new OpenedCamera(new SonyUsb.SonyMscUpdaterDevice(mscDrv), null, CameraMode.UPDATER);
                        } else {
                            if (!quiet && log != null) log.log(info.manufacturer + " " + info.model + " is a camera in mass storage mode");
                            return new OpenedCamera(new SonyUsb.SonyMscExtCmdDevice(mscDrv), (GenericUsbDriver) mscDrv, CameraMode.MASS_STORAGE);
                        }
                    }
                    msc.close();
                } catch (Exception e) {
                    backend.close();
                    throw e;
                }
            } else if (cls == UsbConstantsEx.USB_CLASS_PTP) {
                if (!quiet && log != null) log.log("Querying MTP device");
                AndroidUsbBackend backend = new AndroidUsbBackend(usbManager, dev, iface);
                try {
                    MtpDriver mtpDrv = new MtpDriver(backend);
                    MtpDevice mtp = new MtpDevice(mtpDrv);
                    MtpDevice.DeviceInfo info = mtp.getDeviceInfo();
                    if (SonyUsb.isSonyMtpCamera(info)) {
                        if (!quiet && log != null) log.log(info.manufacturer + " " + info.model + " is a camera in MTP mode");
                        return new OpenedCamera(new SonyUsb.SonyMtpExtCmdDevice(mtpDrv), null, CameraMode.MTP);
                    } else if (SonyUsb.isSonyMtpAppInstallCamera(info)) {
                        if (!quiet && log != null) log.log(info.manufacturer + " " + info.model + " is a camera in app install mode");
                        return new OpenedCamera(new SonyUsb.SonyMtpAppInstallDevice(mtpDrv), null, CameraMode.APP_INSTALL);
                    }
                    mtp.close();
                } catch (Exception e) {
                    backend.close();
                    throw e;
                }
            } else if (cls == UsbConstantsEx.USB_CLASS_VENDOR_SPECIFIC) {
                if (SonyUsb.isSonySenserCamera(dev.getVendorId(), dev.getProductId())) {
                    if (!quiet && log != null) log.log("Found a camera in service mode");
                    AndroidUsbBackend backend = new AndroidUsbBackend(usbManager, dev, iface);
                    GenericUsbDriver drv = new GenericUsbDriver(backend);
                    return new OpenedCamera(new SonyUsb.SonySenserDevice(drv), drv, CameraMode.SERVICE);
                }
            }
        }
        throw new IllegalStateException("Connected USB device is not a recognized Sony PMCA camera interface.");
    }
}
