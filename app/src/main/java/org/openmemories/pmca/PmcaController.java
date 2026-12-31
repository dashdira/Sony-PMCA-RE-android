package org.openmemories.pmca;

import android.content.res.AssetManager;

import org.json.JSONObject;
import org.openmemories.pmca.apk.ApkInfo;
import org.openmemories.pmca.apk.ApkParser;
import org.openmemories.pmca.appstore.AppStoreClient;
import org.openmemories.pmca.firmware.FirmwareDat;
import org.openmemories.pmca.installer.AppInstaller;
import org.openmemories.pmca.marketserver.LocalMarketServer;
import org.openmemories.pmca.marketserver.MiniTlsServer;
import org.openmemories.pmca.platform.AndroidInterface;
import org.openmemories.pmca.platform.PlatformBackend;
import org.openmemories.pmca.platform.PropertyInterface;
import org.openmemories.pmca.platform.SenserPlatformBackend;
import org.openmemories.pmca.platform.TweakInterface;
import org.openmemories.pmca.platform.UsbPlatformBackend;
import org.openmemories.pmca.usb.SonyUsb;
import org.openmemories.pmca.usb.UsbExceptions;
import org.openmemories.pmca.util.ByteUtil;
import org.openmemories.pmca.util.Logger;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;

public final class PmcaController {
    private final AndroidUsbDiscovery discovery;
    private final FirmwareDat.AssetSource assetSource;
    private MiniTlsServer.ServerIdentity cachedIdentity;

    public PmcaController(AndroidUsbDiscovery discovery, AssetManager assets) {
        this.discovery = discovery;
        this.assetSource = new FirmwareDat.AssetSource() {
            @Override
            public String[] list(String path) throws IOException {
                return assets.list(path);
            }

            @Override
            public byte[] read(String path) throws IOException {
                try (InputStream in = assets.open(path)) {
                    return ByteUtil.readAll(in);
                }
            }
        };
    }

    private synchronized MiniTlsServer.ServerIdentity getServerIdentity() throws Exception {
        if (cachedIdentity == null) {
            String pem = new String(assetSource.read("certs/localtest.me.pem"), StandardCharsets.ISO_8859_1);
            cachedIdentity = MiniTlsServer.ServerIdentity.fromPem(pem);
        }
        return cachedIdentity;
    }

    public List<String> listSupportedFdatModels() throws IOException {
        return new ArrayList<>(FirmwareDat.listFdats(assetSource).keySet());
    }

    public Map<String, String> getCameraInfo(Logger log) throws Exception {
        Map<String, String> props = new LinkedHashMap<>();
        try (AndroidUsbDiscovery.OpenedCamera cam = discovery.openSingleSonyCamera(log, false)) {
            if (cam.sonyDevice instanceof SonyUsb.SonyAppInstallDevice) {
                JSONObject res = runAppInstall((SonyUsb.SonyAppInstallDevice) cam.sonyDevice, null, log);
                JSONObject di = res.getJSONObject("deviceinfo");
                props.put("Model", di.optString("name"));
                props.put("Product code", di.optString("productcode"));
                props.put("Serial number", di.optString("deviceid"));
                props.put("Firmware version", di.optString("fwversion"));
                props.put("Battery", di.optString("battery"));
            } else if (cam.sonyDevice instanceof SonyUsb.SonyExtCmdDevice) {
                SonyUsb.SonyExtCmdCamera ext = new SonyUsb.SonyExtCmdCamera((SonyUsb.SonyExtCmdDevice) cam.sonyDevice);
                SonyUsb.SonyExtCmdCamera.CameraInfo info = ext.getCameraInfo();
                SonyUsb.SonyUpdaterCamera upd = new SonyUsb.SonyUpdaterCamera(cam.sonyDevice);
                upd.init();
                String[] versions = upd.getFirmwareVersion();
                props.put("Model", info.modelName);
                props.put("Product code", info.modelCode);
                props.put("Serial number", info.serial);
                props.put("Firmware version", versions[0]);
                try {
                    SonyUsb.SonyExtCmdCamera.LensInfo lens = ext.getLensInfo();
                    if (lens.model != 0) {
                        props.put("Lens", String.format("Model 0x%x (FW %s)", lens.model, lens.version));
                    }
                } catch (UsbExceptions.InvalidCommandException | UsbExceptions.UnknownMscException ignored) {}
                try {
                    SonyUsb.SonyExtCmdCamera.GpsRange gps = ext.getGpsData();
                    props.put("GPS Data", gps.start + " - " + gps.end);
                } catch (UsbExceptions.InvalidCommandException | UsbExceptions.UnknownMscException ignored) {}
                try {
                    props.put("MAC Address", ext.getMacAddress());
                } catch (Exception ignored) {}
            } else {
                throw new IllegalStateException("Cannot read info in " + cam.mode.label + ". Switch camera to MTP or Mass Storage mode.");
            }
        }
        for (Map.Entry<String, String> e : props.entrySet()) {
            log.log(e.getKey() + ": " + e.getValue());
        }
        return props;
    }

    public JSONObject installApp(byte[] apkBytes, AppStoreClient.AppEntry storeApp, boolean testOnly, Logger log) throws Exception {
        byte[] finalApk = apkBytes;
        if (!testOnly && finalApk == null && storeApp != null) {
            log.log("Downloading APK for " + storeApp.name + "...");
            finalApk = AppStoreClient.downloadApk(storeApp);
            log.log("Downloaded " + finalApk.length + " bytes");
        }

        AndroidUsbDiscovery.OpenedCamera cam = discovery.openSingleSonyCamera(log, false);
        try {
            if (cam.sonyDevice instanceof SonyUsb.SonyExtCmdDevice) {
                log.log("Switching camera to App Install mode...");
                try {
                    new SonyUsb.SonyExtCmdCamera((SonyUsb.SonyExtCmdDevice) cam.sonyDevice).switchToAppInstaller();
                } catch (UsbExceptions.InvalidCommandException e) {
                    throw new IllegalStateException("This camera does not support PlayMemories Camera Apps.");
                }
                cam.close();
                cam = null;

                log.log("Waiting for camera to reconnect in App Install mode...");
                cam = discovery.waitForMode(SonyUsb.SonyAppInstallDevice.class, 20, 500, log);
                if (cam == null) {
                    throw new IllegalStateException("Timed out waiting for camera in App Install mode. Retry once connected.");
                }
            }

            if (!(cam.sonyDevice instanceof SonyUsb.SonyAppInstallDevice)) {
                throw new IllegalStateException("Cannot install in " + cam.mode.label + ". Switch camera to MTP or Mass Storage mode.");
            }

            return runAppInstall((SonyUsb.SonyAppInstallDevice) cam.sonyDevice, testOnly ? null : finalApk, log);
        } finally {
            if (cam != null) cam.close();
        }
    }

    private JSONObject runAppInstall(SonyUsb.SonyAppInstallDevice dev, byte[] apkData, Logger log) throws Exception {
        LocalMarketServer server = new LocalMarketServer(getServerIdentity());
        if (apkData != null) {
            log.log("Analyzing APK...");
            ApkInfo info = ApkParser.parse(apkData);
            log.log("Package: " + info.packageName);
            log.log("Version: " + info.versionName + " (" + info.versionCode + ")");
            if (info.minSdkVersion > 10) {
                log.log("Warning: minSdkVersion=" + info.minSdkVersion + " (Sony cameras run API 10 / Android 2.3.7)");
            }
            if (info.certificateDer == null) {
                log.log("Warning: " + info.certError);
            }
            server.setApk(apkData);
        }

        log.log("Starting camera communication...");
        byte[] xpdData = server.getXpd();
        SonyUsb.SonyAppInstallCamera camera = new SonyUsb.SonyAppInstallCamera(dev);
        AppInstaller.Result res = AppInstaller.install(camera, server, xpdData,
                st -> log.progress(st.message, st.percent));
        if (res.code != 0) {
            throw new IllegalStateException("Communication error " + res.code + ": " + res.message);
        }
        JSONObject result = server.getResult();
        log.log("Task completed successfully!");
        return result;
    }

    public static final class ActivePlatformSession {
        public interface Task {
            void run(PlatformBackend backend, TweakInterface tweaks) throws Exception;
        }

        private final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        public final Map<String, String> properties;
        public final List<TweakInterface.TweakItem> initialTweaks;
        private final TweakInterface tweakInterface;
        private final PlatformBackend backend;

        ActivePlatformSession(PlatformBackend backend, Map<String, String> properties,
                              TweakInterface tweakInterface, List<TweakInterface.TweakItem> initialTweaks) {
            this.backend = backend;
            this.properties = properties;
            this.tweakInterface = tweakInterface;
            this.initialTweaks = initialTweaks;
        }

        public List<TweakInterface.TweakItem> toggleAndRefresh(String id, boolean enabled) throws Exception {
            CompletableFuture<List<TweakInterface.TweakItem>> fut = new CompletableFuture<>();
            queue.put(() -> {
                try {
                    tweakInterface.setEnabled(id, enabled);
                    fut.complete(tweakInterface.getTweaks());
                } catch (Throwable t) {
                    fut.completeExceptionally(t);
                }
            });
            return fut.get();
        }

        public List<TweakInterface.TweakItem> applyTweaks() throws Exception {
            CompletableFuture<List<TweakInterface.TweakItem>> fut = new CompletableFuture<>();
            queue.put(() -> {
                try {
                    tweakInterface.apply();
                    fut.complete(tweakInterface.getTweaks());
                } catch (Throwable t) {
                    fut.completeExceptionally(t);
                }
            });
            return fut.get();
        }

        public <R> R execute(java.util.function.Function<PlatformBackend, R> fn) throws Exception {
            CompletableFuture<R> fut = new CompletableFuture<>();
            queue.put(() -> {
                try {
                    fut.complete(fn.apply(backend));
                } catch (Throwable t) {
                    fut.completeExceptionally(t);
                }
            });
            return fut.get();
        }

        public void finish() {
            queue.offer(() -> {
                throw new StopLoop();
            });
        }

        void loopUntilFinished() {
            while (true) {
                try {
                    Runnable r = queue.take();
                    r.run();
                } catch (StopLoop e) {
                    break;
                } catch (InterruptedException e) {
                    break;
                }
            }
        }

        private static final class StopLoop extends RuntimeException {}
    }

    public interface SessionListener {
        void onSessionReady(ActivePlatformSession session);
    }

    public void runUpdaterSession(String modelOverride, Logger log, SessionListener listener) throws Exception {
        AndroidUsbDiscovery.OpenedCamera cam = discovery.openSingleSonyCamera(log, false);
        try {
            String model = modelOverride != null && !modelOverride.trim().isEmpty() ? modelOverride.trim() : null;
            if (model == null) {
                if (cam.sonyDevice instanceof SonyUsb.SonyExtCmdDevice) {
                    log.log("Reading camera model...");
                    model = new SonyUsb.SonyExtCmdCamera((SonyUsb.SonyExtCmdDevice) cam.sonyDevice).getCameraInfo().modelName;
                    log.log("Detected model: " + model);
                } else {
                    throw new IllegalStateException("Select your camera model manually when already in Updater mode.");
                }
            }
            byte[] fdat = FirmwareDat.getFdatForModel(assetSource, model);
            if (fdat == null) {
                throw new IllegalStateException("Model \"" + model + "\" is not supported by bundled updater payloads.");
            }
            runFirmwareInternal(cam, fdat, 0, fdat.length, log, updaterDev -> {
                UsbPlatformBackend backend = new UsbPlatformBackend(updaterDev);
                backend.start();
                try {
                    Map<String, String> props = PropertyInterface.getProps(backend);
                    TweakInterface tweaks = new TweakInterface(backend);
                    List<TweakInterface.TweakItem> items = tweaks.getTweaks();
                    ActivePlatformSession session = new ActivePlatformSession(backend, props, tweaks, items);
                    listener.onSessionReady(session);
                    session.loopUntilFinished();
                } finally {
                    backend.stop();
                }
            });
        } catch (Throwable t) {
            cam.close();
            throw t;
        }
    }

    public void runServiceSession(Logger log, SessionListener listener) throws Exception {
        AndroidUsbDiscovery.OpenedCamera cam = discovery.openSingleSonyCamera(log, false);
        try {
            if (cam.rawSenserDriver != null && cam.mode == AndroidUsbDiscovery.CameraMode.MASS_STORAGE) {
                log.log("Switching camera to Service (Senser) mode...");
                SonyUsb.SonySenserAuthDevice auth = new SonyUsb.SonySenserAuthDevice(cam.rawSenserDriver);
                auth.start();
                auth.authenticate();
                cam.close();
                cam = null;

                log.log("Waiting for camera in Service mode...");
                cam = discovery.waitForMode(SonyUsb.SonySenserDevice.class, 16, 500, log);
                if (cam == null) {
                    throw new IllegalStateException("Timed out waiting for camera in Service mode.");
                }
            }
            if (!(cam.sonyDevice instanceof SonyUsb.SonySenserDevice)) {
                throw new IllegalStateException("Service mode requires Mass Storage or Service mode.");
            }
            SonyUsb.SonySenserDevice senserDev = (SonyUsb.SonySenserDevice) cam.sonyDevice;
            log.log("Authenticating service mode...");
            SonyUsb.SonySenserAuthDevice auth = new SonyUsb.SonySenserAuthDevice(senserDev.driver);
            auth.start();
            auth.authenticate();
            try {
                SonyUsb.SonySenserCamera camera = new SonyUsb.SonySenserCamera(senserDev);
                SenserPlatformBackend backend = new SenserPlatformBackend(camera);
                backend.start();
                Map<String, String> props = PropertyInterface.getProps(backend);
                TweakInterface tweaks = new TweakInterface(backend);
                List<TweakInterface.TweakItem> items = tweaks.getTweaks();
                ActivePlatformSession session = new ActivePlatformSession(backend, props, tweaks, items);
                listener.onSessionReady(session);
                session.loopUntilFinished();
            } finally {
                auth.stop();
            }
        } finally {
            if (cam != null) cam.close();
        }
    }

    public void updateFirmware(byte[] datBytes, Logger log) throws Exception {
        FirmwareDat.FdatSlice slice = FirmwareDat.readDat(datBytes);
        AndroidUsbDiscovery.OpenedCamera cam = discovery.openSingleSonyCamera(log, false);
        runFirmwareInternal(cam, datBytes, slice.offset, slice.size, log, null);
    }

    private interface UpdaterHook {
        void onComplete(SonyUsb.SonyUpdaterDevice dev) throws Exception;
    }

    private void runFirmwareInternal(AndroidUsbDiscovery.OpenedCamera cam, byte[] data, int offset, int size,
                                     Logger log, UpdaterHook hook) throws Exception {
        try {
            if (!(cam.sonyDevice instanceof SonyUsb.SonyUpdaterDevice)
                    && !(cam.sonyDevice instanceof SonyUsb.SonyExtCmdDevice)) {
                throw new IllegalStateException("Switch camera to MTP or Mass Storage mode.");
            }
            SonyUsb.SonyUpdaterCamera upd = new SonyUsb.SonyUpdaterCamera(cam.sonyDevice);
            log.log("Initializing firmware update...");
            upd.init();
            upd.checkGuard(data, offset, size);
            String[] versions = upd.getFirmwareVersion();
            if (!"9.99".equals(versions[1])) {
                log.log("Updating from version " + versions[0] + " to " + versions[1]);
            }

            if (!(cam.sonyDevice instanceof SonyUsb.SonyUpdaterDevice)) {
                log.log("Switching camera to Updater mode...");
                upd.switchMode();
                cam.close();
                cam = null;

                log.log("Waiting for camera in Updater mode (follow prompts on camera screen)...");
                cam = discovery.waitForMode(SonyUsb.SonyUpdaterDevice.class, 60, 500, log);
                if (cam == null) {
                    throw new IllegalStateException("Timed out waiting for camera in Updater mode.");
                }
                runFirmwareInternal(cam, data, offset, size, log, hook);
                return;
            }

            SonyUsb.SonyUpdaterDevice updaterDev = (SonyUsb.SonyUpdaterDevice) cam.sonyDevice;
            log.log("Uploading payload to camera...");
            final int[] lastBucket = { -1 };
            upd.writeFirmware(data, offset, size,
                    hook != null ? d -> hook.onComplete(updaterDev) : null,
                    (written, total) -> {
                        int pct = total > 0 ? (int) ((written * 100L) / total) : 0;
                        int bucket = pct / 10;
                        if (bucket != lastBucket[0]) {
                            lastBucket[0] = bucket;
                            log.progress("Transferring", pct);
                        }
                    });
            upd.complete();
            log.log("Updater session finished cleanly.");
        } finally {
            if (cam != null) cam.close();
        }
    }

    public void updateGpsAssist(byte[] assistBytes, Logger log) throws Exception {
        byte[] data = assistBytes;
        if (data == null) {
            log.log("Downloading GPS assist data from Sony...");
            data = AppStoreClient.httpGet("https://control.d-imaging.sony.co.jp/GPS/assistme.dat");
        }
        try (AndroidUsbDiscovery.OpenedCamera cam = discovery.openSingleSonyCamera(log, false)) {
            if (!(cam.sonyDevice instanceof SonyUsb.SonyExtCmdDevice)) {
                throw new IllegalStateException("Connect camera in MTP or Mass Storage mode.");
            }
            log.log("Writing GPS assist data...");
            new SonyUsb.SonyExtCmdCamera((SonyUsb.SonyExtCmdDevice) cam.sonyDevice).writeGpsData(data);
            log.log("GPS assist data updated.");
        }
    }
}
