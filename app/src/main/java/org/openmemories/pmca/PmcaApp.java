package org.openmemories.pmca;

import android.app.Application;

public final class PmcaApp extends Application {
    private AndroidUsbDiscovery usbDiscovery;
    private PmcaController controller;

    @Override
    public void onCreate() {
        super.onCreate();
        this.usbDiscovery = new AndroidUsbDiscovery(this);
        this.controller = new PmcaController(this.usbDiscovery, getAssets());
    }

    public AndroidUsbDiscovery getUsbDiscovery() {
        return usbDiscovery;
    }

    public PmcaController getController() {
        return controller;
    }
}
