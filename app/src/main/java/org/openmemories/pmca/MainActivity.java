package org.openmemories.pmca;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.openmemories.pmca.apk.ApkInfo;
import org.openmemories.pmca.apk.ApkParser;
import org.openmemories.pmca.appstore.AppStoreClient;
import org.openmemories.pmca.backup.BackupFile;
import org.openmemories.pmca.firmware.FirmwareDat;
import org.openmemories.pmca.platform.TweakInterface;
import org.openmemories.pmca.spk.SpkCodec;
import org.openmemories.pmca.util.ByteUtil;
import org.openmemories.pmca.util.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int REQ_PICK_APK = 101;
    private static final int REQ_PICK_DAT = 102;
    private static final int REQ_PICK_GPS = 103;
    private static final int REQ_PICK_APK_TO_SPK = 104;
    private static final int REQ_SAVE_SPK = 105;
    private static final int REQ_PICK_SPK_TO_APK = 106;
    private static final int REQ_SAVE_APK = 107;
    private static final int REQ_PICK_BACKUP_BIN = 108;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService netExecutor = Executors.newSingleThreadExecutor();

    private AndroidUsbDiscovery usbDiscovery;
    private PmcaController controller;

    // Navigation
    private int currentTab = 0;
    private View[] pages;
    private FrameLayout[] navPills;
    private ImageView[] navIcons;
    private TextView[] navLabels;

    // Header & progress
    private TextView topStatusPill;
    private LinearLayout progressBanner;
    private TextView progressText;
    private ProgressBar progressBar;

    // Camera tab
    private TextView cameraStatusTitle;
    private TextView cameraStatusSubtitle;
    private Button btnGrantUsb;
    private Button btnGetInfo;
    private LinearLayout otgGuideCard;
    private LinearLayout cameraDetailsCard;
    private LinearLayout cameraPropsContainer;

    // Apps tab
    private boolean useLocalApk = false;
    private Button segAppList;
    private Button segLocalApk;
    private LinearLayout panelAppList;
    private LinearLayout panelLocalApk;
    private LinearLayout appsListContainer;
    private TextView txtApkSummary;
    private Button btnRefreshApps;
    private Button btnPickApk;
    private Button btnInstallApp;
    private Button btnTestInstallConn;
    private List<AppStoreClient.AppEntry> loadedApps = new ArrayList<>();
    private AppStoreClient.AppEntry selectedStoreApp;
    private byte[] selectedApkBytes;
    private String selectedApkName;

    // Tweaks tab
    private boolean useServiceMode = false;
    private Button segModeUpdater;
    private Button segModeService;
    private Spinner spinnerFdatModel;
    private Button btnStartTweaks;
    private LinearLayout panelTweakConnect;
    private LinearLayout panelActiveTweaks;
    private TextView txtSessionTitle;
    private TextView txtSessionSubtitle;
    private LinearLayout tweakSwitchesContainer;
    private Button btnDisconnectTweaks;
    private Button btnApplyTweaks;
    private PmcaController.ActivePlatformSession activeSession;

    // Tools tab
    private TextView txtDatSummary;
    private Button btnPickDat;
    private Button btnFlashFirmware;
    private Button btnGpsOnline;
    private Button btnGpsLocal;
    private Button btnApkToSpk;
    private Button btnSpkToApk;
    private Button btnInspectBackup;
    private TextView txtConsoleLog;
    private byte[] selectedDatBytes;
    private byte[] pendingConvertedBytes;
    private final StringBuilder logBuffer = new StringBuilder();
    private boolean busy = false;

    private final Logger logger = new Logger() {
        @Override
        public void log(String message) {
            appendLog(message);
        }

        @Override
        public void progress(String message, int percent) {
            appendLog(message + " " + percent + "%");
            uiHandler.post(() -> {
                progressBanner.setVisibility(View.VISIBLE);
                progressText.setText(message + " (" + percent + "%)");
                progressBar.setIndeterminate(false);
                progressBar.setMax(100);
                progressBar.setProgress(Math.max(0, Math.min(100, percent)));
            });
        }
    };

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            UsbDevice dev = getUsbDeviceExtra(intent);
            if (AndroidUsbDiscovery.ACTION_USB_PERMISSION.equals(action)) {
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                usbDiscovery.onPermissionResult(dev, granted);
                appendLog(granted ? "USB permission granted." : "USB permission denied.");
                refreshUsbStatus();
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                appendLog("USB device attached.");
                refreshUsbStatus();
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                appendLog("USB device detached.");
                refreshUsbStatus();
            }
        }
    };

    @SuppressWarnings("deprecation")
    private static UsbDevice getUsbDeviceExtra(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        }
        return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        PmcaApp app = (PmcaApp) getApplication();
        this.usbDiscovery = app.getUsbDiscovery();
        this.controller = app.getController();

        setupEdgeToEdge();
        bindViews();
        setupListeners();
        populateFdatModels();
        registerUsbReceiver();
        refreshUsbStatus();
        appendLog("Sony PMCA Android ready. Connect a Sony camera via USB OTG.");
        loadAppListAsync();
    }

    private void setupEdgeToEdge() {
        View root = findViewById(R.id.rootContainer);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            });
            boolean isDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            WindowInsetsController wic = getWindow().getInsetsController();
            if (wic != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                wic.setSystemBarsAppearance(isDark ? 0 : mask, mask);
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            boolean isDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            if (!isDark) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
    }

    private void bindViews() {
        pages = new View[] {
                findViewById(R.id.pageCamera),
                findViewById(R.id.pageApps),
                findViewById(R.id.pageTweaks),
                findViewById(R.id.pageTools)
        };
        navPills = new FrameLayout[] {
                findViewById(R.id.navCameraPill),
                findViewById(R.id.navAppsPill),
                findViewById(R.id.navTweaksPill),
                findViewById(R.id.navToolsPill)
        };
        navIcons = new ImageView[] {
                findViewById(R.id.navCameraIcon),
                findViewById(R.id.navAppsIcon),
                findViewById(R.id.navTweaksIcon),
                findViewById(R.id.navToolsIcon)
        };
        navLabels = new TextView[] {
                findViewById(R.id.navCameraLabel),
                findViewById(R.id.navAppsLabel),
                findViewById(R.id.navTweaksLabel),
                findViewById(R.id.navToolsLabel)
        };

        topStatusPill = findViewById(R.id.topStatusPill);
        progressBanner = findViewById(R.id.progressBanner);
        progressText = findViewById(R.id.progressText);
        progressBar = findViewById(R.id.progressBar);

        cameraStatusTitle = findViewById(R.id.cameraStatusTitle);
        cameraStatusSubtitle = findViewById(R.id.cameraStatusSubtitle);
        btnGrantUsb = findViewById(R.id.btnGrantUsb);
        btnGetInfo = findViewById(R.id.btnGetInfo);
        otgGuideCard = findViewById(R.id.otgGuideCard);
        cameraDetailsCard = findViewById(R.id.cameraDetailsCard);
        cameraPropsContainer = findViewById(R.id.cameraPropsContainer);

        segAppList = findViewById(R.id.segAppList);
        segLocalApk = findViewById(R.id.segLocalApk);
        panelAppList = findViewById(R.id.panelAppList);
        panelLocalApk = findViewById(R.id.panelLocalApk);
        appsListContainer = findViewById(R.id.appsListContainer);
        txtApkSummary = findViewById(R.id.txtApkSummary);
        btnRefreshApps = findViewById(R.id.btnRefreshApps);
        btnPickApk = findViewById(R.id.btnPickApk);
        btnInstallApp = findViewById(R.id.btnInstallApp);
        btnTestInstallConn = findViewById(R.id.btnTestInstallConn);

        segModeUpdater = findViewById(R.id.segModeUpdater);
        segModeService = findViewById(R.id.segModeService);
        spinnerFdatModel = findViewById(R.id.spinnerFdatModel);
        btnStartTweaks = findViewById(R.id.btnStartTweaks);
        panelTweakConnect = findViewById(R.id.panelTweakConnect);
        panelActiveTweaks = findViewById(R.id.panelActiveTweaks);
        txtSessionTitle = findViewById(R.id.txtSessionTitle);
        txtSessionSubtitle = findViewById(R.id.txtSessionSubtitle);
        tweakSwitchesContainer = findViewById(R.id.tweakSwitchesContainer);
        btnDisconnectTweaks = findViewById(R.id.btnDisconnectTweaks);
        btnApplyTweaks = findViewById(R.id.btnApplyTweaks);

        txtDatSummary = findViewById(R.id.txtDatSummary);
        btnPickDat = findViewById(R.id.btnPickDat);
        btnFlashFirmware = findViewById(R.id.btnFlashFirmware);
        btnGpsOnline = findViewById(R.id.btnGpsOnline);
        btnGpsLocal = findViewById(R.id.btnGpsLocal);
        btnApkToSpk = findViewById(R.id.btnApkToSpk);
        btnSpkToApk = findViewById(R.id.btnSpkToApk);
        btnInspectBackup = findViewById(R.id.btnInspectBackup);
        txtConsoleLog = findViewById(R.id.txtConsoleLog);
        txtConsoleLog.setMovementMethod(new ScrollingMovementMethod());
    }

    private void setupListeners() {
        findViewById(R.id.navCamera).setOnClickListener(v -> selectTab(0));
        findViewById(R.id.navApps).setOnClickListener(v -> selectTab(1));
        findViewById(R.id.navTweaks).setOnClickListener(v -> selectTab(2));
        findViewById(R.id.navTools).setOnClickListener(v -> selectTab(3));

        ImageButton btnRefreshUsb = findViewById(R.id.btnRefreshUsb);
        btnRefreshUsb.setOnClickListener(v -> {
            refreshUsbStatus();
            Toast.makeText(this, "USB status refreshed", Toast.LENGTH_SHORT).show();
        });

        findViewById(R.id.btnToggleLog).setOnClickListener(v -> selectTab(3));

        btnGrantUsb.setOnClickListener(v -> requestUsbPermission());
        btnGetInfo.setOnClickListener(v -> runGetCameraInfo());
        findViewById(R.id.btnOpenDocs).setOnClickListener(v -> openUrl(getString(R.string.compatibility_url)));

        segAppList.setOnClickListener(v -> setAppsMode(false));
        segLocalApk.setOnClickListener(v -> setAppsMode(true));
        btnRefreshApps.setOnClickListener(v -> loadAppListAsync());
        btnPickApk.setOnClickListener(v -> pickFile(REQ_PICK_APK, "*/*"));
        btnInstallApp.setOnClickListener(v -> runInstallApp(false));
        btnTestInstallConn.setOnClickListener(v -> runInstallApp(true));

        segModeUpdater.setOnClickListener(v -> setTweakMode(false));
        segModeService.setOnClickListener(v -> setTweakMode(true));
        btnStartTweaks.setOnClickListener(v -> runStartTweaks());
        btnDisconnectTweaks.setOnClickListener(v -> disconnectActiveSession());
        btnApplyTweaks.setOnClickListener(v -> runApplyTweaks());

        btnPickDat.setOnClickListener(v -> pickFile(REQ_PICK_DAT, "*/*"));
        btnFlashFirmware.setOnClickListener(v -> confirmAndFlashFirmware());
        btnGpsOnline.setOnClickListener(v -> runGpsUpdate(null));
        btnGpsLocal.setOnClickListener(v -> pickFile(REQ_PICK_GPS, "*/*"));
        btnApkToSpk.setOnClickListener(v -> pickFile(REQ_PICK_APK_TO_SPK, "*/*"));
        btnSpkToApk.setOnClickListener(v -> pickFile(REQ_PICK_SPK_TO_APK, "*/*"));
        btnInspectBackup.setOnClickListener(v -> pickFile(REQ_PICK_BACKUP_BIN, "*/*"));

        findViewById(R.id.btnCopyLog).setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("PMCA Log", logBuffer.toString()));
                Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show();
            }
        });
        findViewById(R.id.btnClearLog).setOnClickListener(v -> {
            logBuffer.setLength(0);
            txtConsoleLog.setText("");
        });
    }

    private void registerUsbReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(AndroidUsbDiscovery.ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, filter);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
            appendLog("Sony USB camera attached via OTG.");
            refreshUsbStatus();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(usbReceiver); } catch (Throwable ignored) {}
        if (activeSession != null) {
            activeSession.finish();
            activeSession = null;
        }
        executor.shutdownNow();
        netExecutor.shutdownNow();
    }

    private void selectTab(int index) {
        currentTab = index;
        int onSurface = getColor(R.color.m3_on_surface);
        int onVariant = getColor(R.color.m3_on_surface_variant);
        int onSecondaryContainer = getColor(R.color.m3_on_secondary_container);

        for (int i = 0; i < pages.length; i++) {
            boolean active = (i == index);
            pages[i].setVisibility(active ? View.VISIBLE : View.GONE);
            navPills[i].setBackgroundResource(active ? R.drawable.bg_m3_nav_pill : 0);
            navIcons[i].setImageTintList(ColorStateList.valueOf(active ? onSecondaryContainer : onVariant));
            navLabels[i].setTextColor(active ? onSurface : onVariant);
        }
    }

    private void setAppsMode(boolean local) {
        useLocalApk = local;
        panelAppList.setVisibility(local ? View.GONE : View.VISIBLE);
        panelLocalApk.setVisibility(local ? View.VISIBLE : View.GONE);
        styleSegmented(segAppList, segLocalApk, !local);
    }

    private void setTweakMode(boolean service) {
        useServiceMode = service;
        spinnerFdatModel.setEnabled(!service);
        spinnerFdatModel.setAlpha(service ? 0.5f : 1.0f);
        styleSegmented(segModeUpdater, segModeService, !service);
    }

    private void styleSegmented(Button left, Button right, boolean leftActive) {
        Button active = leftActive ? left : right;
        Button inactive = leftActive ? right : left;
        active.setBackgroundResource(R.drawable.bg_m3_btn_tonal);
        active.setTextColor(getColor(R.color.m3_on_secondary_container));
        inactive.setBackgroundColor(0x00000000);
        inactive.setTextColor(getColor(R.color.m3_on_surface));
    }

    private void populateFdatModels() {
        List<String> items = new ArrayList<>();
        items.add("Auto-detect from camera");
        try {
            items.addAll(controller.listSupportedFdatModels());
        } catch (IOException e) {
            appendLog("Failed to list bundled payloads: " + e.getMessage());
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerFdatModel.setAdapter(adapter);
    }

    private void refreshUsbStatus() {
        AndroidUsbDiscovery.DeviceSummary s = usbDiscovery.inspectFirstDevice();
        topStatusPill.setText(s.mode.label);

        if (s.mode == AndroidUsbDiscovery.CameraMode.NONE) {
            cameraStatusTitle.setText("No camera connected");
            cameraStatusSubtitle.setText(s.description);
            btnGrantUsb.setVisibility(View.GONE);
            otgGuideCard.setVisibility(View.VISIBLE);
        } else if (s.mode == AndroidUsbDiscovery.CameraMode.PERMISSION_REQUIRED) {
            cameraStatusTitle.setText("Permission required");
            cameraStatusSubtitle.setText(s.description);
            btnGrantUsb.setVisibility(View.VISIBLE);
            otgGuideCard.setVisibility(View.VISIBLE);
        } else {
            cameraStatusTitle.setText(s.mode.label);
            cameraStatusSubtitle.setText(s.description);
            btnGrantUsb.setVisibility(View.GONE);
            otgGuideCard.setVisibility(View.GONE);
        }
    }

    private void requestUsbPermission() {
        AndroidUsbDiscovery.DeviceSummary s = usbDiscovery.inspectFirstDevice();
        if (s.usbDevice == null) {
            Toast.makeText(this, "No Sony camera connected", Toast.LENGTH_SHORT).show();
            return;
        }
        executor.execute(() -> {
            boolean ok = usbDiscovery.requestPermissionSync(s.usbDevice, 30000);
            uiHandler.post(() -> {
                refreshUsbStatus();
                if (!ok) {
                    Toast.makeText(this, "USB permission denied", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void setBusy(boolean isBusy, String bannerMessage) {
        this.busy = isBusy;
        btnGetInfo.setEnabled(!isBusy);
        btnInstallApp.setEnabled(!isBusy);
        btnTestInstallConn.setEnabled(!isBusy);
        btnStartTweaks.setEnabled(!isBusy);
        btnFlashFirmware.setEnabled(!isBusy);
        btnGpsOnline.setEnabled(!isBusy);
        btnGpsLocal.setEnabled(!isBusy);
        btnApplyTweaks.setEnabled(!isBusy);

        if (isBusy) {
            progressBanner.setVisibility(View.VISIBLE);
            progressText.setText(bannerMessage != null ? bannerMessage : "Working...");
            progressBar.setIndeterminate(true);
        } else {
            progressBanner.setVisibility(View.GONE);
            refreshUsbStatus();
        }
    }

    private void runGetCameraInfo() {
        if (busy) return;
        setBusy(true, "Reading camera info...");
        executor.execute(() -> {
            try {
                Map<String, String> props = controller.getCameraInfo(logger);
                uiHandler.post(() -> {
                    showCameraProperties(props);
                    setBusy(false, null);
                });
            } catch (Throwable t) {
                handleError("Camera Info Error", t);
            }
        });
    }

    private void showCameraProperties(Map<String, String> props) {
        cameraPropsContainer.removeAllViews();
        if (props.isEmpty()) {
            cameraDetailsCard.setVisibility(View.GONE);
            return;
        }
        cameraDetailsCard.setVisibility(View.VISIBLE);
        boolean first = true;
        for (Map.Entry<String, String> e : props.entrySet()) {
            if (!first) {
                View divider = new View(this);
                divider.setBackgroundColor(getColor(R.color.m3_outline_variant));
                LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
                dp.topMargin = dp(8);
                dp.bottomMargin = dp(8);
                cameraPropsContainer.addView(divider, dp);
            }
            first = false;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            TextView k = new TextView(this);
            k.setText(e.getKey());
            k.setTextColor(getColor(R.color.m3_on_surface_variant));
            k.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            row.addView(k, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView v = new TextView(this);
            v.setText(e.getValue());
            v.setTextColor(getColor(R.color.m3_on_surface));
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            v.setTextIsSelectable(true);
            row.addView(v, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            cameraPropsContainer.addView(row);
        }
    }

    private void loadAppListAsync() {
        btnRefreshApps.setEnabled(false);
        appsListContainer.removeAllViews();
        TextView loading = new TextView(this);
        loading.setText("Loading OpenMemories app list…");
        loading.setTextColor(getColor(R.color.m3_on_surface_variant));
        loading.setPadding(dp(8), dp(12), dp(8), dp(12));
        appsListContainer.addView(loading);

        netExecutor.execute(() -> {
            try {
                List<AppStoreClient.AppEntry> apps = AppStoreClient.fetchAppList();
                uiHandler.post(() -> {
                    loadedApps = apps;
                    if (selectedStoreApp == null && !apps.isEmpty()) {
                        selectedStoreApp = apps.get(0);
                    }
                    renderAppList();
                    btnRefreshApps.setEnabled(true);
                    appendLog("Loaded " + apps.size() + " apps from OpenMemories-AppList.");
                });
            } catch (Throwable t) {
                uiHandler.post(() -> {
                    appsListContainer.removeAllViews();
                    TextView err = new TextView(this);
                    err.setText("Could not load online app list (" + t.getMessage() + "). You can still install a local APK file.");
                    err.setTextColor(getColor(R.color.m3_on_surface_variant));
                    err.setPadding(dp(12), dp(12), dp(12), dp(12));
                    err.setBackgroundResource(R.drawable.bg_m3_card);
                    appsListContainer.addView(err);
                    btnRefreshApps.setEnabled(true);
                });
            }
        });
    }

    private void renderAppList() {
        appsListContainer.removeAllViews();
        if (loadedApps.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No apps found.");
            empty.setTextColor(getColor(R.color.m3_on_surface_variant));
            appsListContainer.addView(empty);
            return;
        }
        for (AppStoreClient.AppEntry entry : loadedApps) {
            boolean selected = selectedStoreApp != null && entry.packageName.equals(selectedStoreApp.packageName);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            card.setBackgroundResource(selected ? R.drawable.bg_m3_card_selected : R.drawable.bg_m3_card);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);

            TextView title = new TextView(this);
            title.setText(entry.name);
            title.setTextColor(selected ? getColor(R.color.m3_on_secondary_container) : getColor(R.color.m3_on_surface));
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            card.addView(title);

            if (!entry.desc.isEmpty()) {
                TextView desc = new TextView(this);
                desc.setText(entry.desc);
                desc.setTextColor(selected ? getColor(R.color.m3_on_secondary_container) : getColor(R.color.m3_on_surface_variant));
                desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                desc.setPadding(0, dp(2), 0, 0);
                card.addView(desc);
            }

            TextView pkg = new TextView(this);
            pkg.setText(entry.packageName + (entry.author.isEmpty() ? "" : " • " + entry.author));
            pkg.setTextColor(getColor(R.color.m3_on_surface_variant));
            pkg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            pkg.setPadding(0, dp(4), 0, 0);
            card.addView(pkg);

            card.setOnClickListener(v -> {
                selectedStoreApp = entry;
                renderAppList();
            });
            appsListContainer.addView(card, lp);
        }
    }

    private void runInstallApp(boolean testOnly) {
        if (busy) return;
        if (!testOnly) {
            if (useLocalApk && selectedApkBytes == null) {
                Toast.makeText(this, "Choose an APK file first", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!useLocalApk && selectedStoreApp == null) {
                Toast.makeText(this, "Select an app or switch to Local APK", Toast.LENGTH_SHORT).show();
                return;
            }
        }
        setBusy(true, testOnly ? "Testing camera connection…" : "Installing app on camera…");
        byte[] apk = (!testOnly && useLocalApk) ? selectedApkBytes : null;
        AppStoreClient.AppEntry appEntry = (!testOnly && !useLocalApk) ? selectedStoreApp : null;

        executor.execute(() -> {
            try {
                controller.installApp(apk, appEntry, testOnly, logger);
                uiHandler.post(() -> {
                    setBusy(false, null);
                    showSimpleDialog(testOnly ? "Connection OK" : "App Installed",
                            testOnly ? "The camera communicated with Sony PMCA successfully."
                                    : "The app installation task completed successfully on your camera.");
                });
            } catch (Throwable t) {
                handleError("App Install Error", t);
            }
        });
    }

    private void runStartTweaks() {
        if (busy) return;
        if (activeSession != null) {
            activeSession.finish();
            activeSession = null;
        }
        String modelOverride = null;
        if (!useServiceMode && spinnerFdatModel.getSelectedItemPosition() > 0) {
            modelOverride = String.valueOf(spinnerFdatModel.getSelectedItem());
        }
        final String model = modelOverride;
        final boolean serviceMode = useServiceMode;

        setBusy(true, serviceMode ? "Connecting in Service mode…" : "Starting Updater shell…");
        executor.execute(() -> {
            try {
                PmcaController.SessionListener listener = session -> uiHandler.post(() -> {
                    activeSession = session;
                    setBusy(false, null);
                    showActiveTweakPanel(session, serviceMode ? "Service Mode Session" : "Updater Mode Session");
                });
                if (serviceMode) {
                    controller.runServiceSession(logger, listener);
                } else {
                    controller.runUpdaterSession(model, logger, listener);
                }
                uiHandler.post(() -> {
                    activeSession = null;
                    panelActiveTweaks.setVisibility(View.GONE);
                    panelTweakConnect.setVisibility(View.VISIBLE);
                    setBusy(false, null);
                    appendLog("Tweaks session closed.");
                });
            } catch (Throwable t) {
                uiHandler.post(() -> {
                    activeSession = null;
                    panelActiveTweaks.setVisibility(View.GONE);
                    panelTweakConnect.setVisibility(View.VISIBLE);
                });
                handleError("Tweak Session Error", t);
            }
        });
    }

    private void showActiveTweakPanel(PmcaController.ActivePlatformSession session, String modeTitle) {
        panelTweakConnect.setVisibility(View.GONE);
        panelActiveTweaks.setVisibility(View.VISIBLE);
        String model = session.properties.getOrDefault("Model", "Sony Camera");
        String region = session.properties.getOrDefault("Backup region", "");
        String fw = session.properties.getOrDefault("Firmware version", "");
        txtSessionTitle.setText(model + " • " + modeTitle);
        txtSessionSubtitle.setText("FW: " + (fw.isEmpty() ? "—" : fw) + (region.isEmpty() ? "" : "  |  Region: " + region));
        renderTweakSwitches(session.initialTweaks);
        if (!session.properties.isEmpty()) {
            showCameraProperties(session.properties);
        }
    }

    private void renderTweakSwitches(List<TweakInterface.TweakItem> items) {
        tweakSwitchesContainer.removeAllViews();
        if (items.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("No supported tweaks were found for this camera.");
            none.setTextColor(getColor(R.color.m3_on_surface_variant));
            none.setPadding(dp(16), dp(16), dp(16), dp(16));
            none.setBackgroundResource(R.drawable.bg_m3_card);
            tweakSwitchesContainer.addView(none);
            btnApplyTweaks.setEnabled(false);
            return;
        }
        btnApplyTweaks.setEnabled(true);
        for (TweakInterface.TweakItem item : items) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(16), dp(14), dp(16), dp(14));
            card.setBackgroundResource(R.drawable.bg_m3_card);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(this);
            title.setText(item.description);
            title.setTextColor(getColor(R.color.m3_on_surface));
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            texts.addView(title);

            TextView val = new TextView(this);
            val.setText(item.valueText);
            val.setTextColor(getColor(R.color.m3_on_surface_variant));
            val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            val.setPadding(0, dp(2), 0, 0);
            texts.addView(val);
            card.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Switch sw = new Switch(this);
            sw.setChecked(item.enabled);
            sw.setTrackDrawable(getDrawable(R.drawable.bg_m3_switch_track));
            sw.setThumbDrawable(getDrawable(R.drawable.bg_m3_switch_thumb));
            sw.setOnCheckedChangeListener((btn, isChecked) -> {
                PmcaController.ActivePlatformSession s = activeSession;
                if (s == null) return;
                netExecutor.execute(() -> {
                    try {
                        List<TweakInterface.TweakItem> updated = s.toggleAndRefresh(item.id, isChecked);
                        uiHandler.post(() -> renderTweakSwitches(updated));
                    } catch (Throwable t) {
                        handleError("Toggle Tweak Error", t);
                    }
                });
            });
            card.addView(sw);
            tweakSwitchesContainer.addView(card, lp);
        }
    }

    private void runApplyTweaks() {
        PmcaController.ActivePlatformSession s = activeSession;
        if (s == null || busy) return;
        setBusy(true, "Applying tweaks to camera…");
        netExecutor.execute(() -> {
            try {
                appendLog("Applying tweaks to Backup.bin…");
                List<TweakInterface.TweakItem> updated = s.applyTweaks();
                appendLog("Tweaks applied successfully!");
                uiHandler.post(() -> {
                    setBusy(false, null);
                    renderTweakSwitches(updated);
                    showSimpleDialog("Tweaks Applied", "Backup settings updated and verified on the camera.");
                });
            } catch (Throwable t) {
                handleError("Apply Tweaks Error", t);
            }
        });
    }

    private void disconnectActiveSession() {
        PmcaController.ActivePlatformSession s = activeSession;
        if (s != null) {
            s.finish();
            activeSession = null;
        }
    }

    private void confirmAndFlashFirmware() {
        if (selectedDatBytes == null) {
            Toast.makeText(this, "Choose a .dat firmware file first", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Confirm Firmware Update")
                .setMessage("Ensure your camera battery is fully charged and do not disconnect the USB cable during the update.")
                .setPositiveButton("Update", (d, w) -> {
                    setBusy(true, "Updating camera firmware…");
                    executor.execute(() -> {
                        try {
                            controller.updateFirmware(selectedDatBytes, logger);
                            uiHandler.post(() -> {
                                setBusy(false, null);
                                showSimpleDialog("Firmware Update Complete", "Done. Follow any instructions on your camera screen.");
                            });
                        } catch (Throwable t) {
                            handleError("Firmware Update Error", t);
                        }
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void runGpsUpdate(byte[] assistBytes) {
        if (busy) return;
        setBusy(true, "Updating GPS assist data…");
        executor.execute(() -> {
            try {
                controller.updateGpsAssist(assistBytes, logger);
                uiHandler.post(() -> {
                    setBusy(false, null);
                    showSimpleDialog("GPS Updated", "assistme.dat was written to your camera.");
                });
            } catch (Throwable t) {
                handleError("GPS Update Error", t);
            }
        });
    }

    private void pickFile(int requestCode, String mime) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mime);
        startActivityForResult(intent, requestCode);
    }

    private void createFile(int requestCode, String filename, String mime) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mime);
        intent.putExtra(Intent.EXTRA_TITLE, filename);
        startActivityForResult(intent, requestCode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();

        try {
            if (requestCode == REQ_SAVE_SPK || requestCode == REQ_SAVE_APK) {
                if (pendingConvertedBytes != null) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out != null) out.write(pendingConvertedBytes);
                    }
                    appendLog("Saved converted file: " + queryFileName(uri) + " (" + pendingConvertedBytes.length + " bytes)");
                    Toast.makeText(this, "File saved", Toast.LENGTH_SHORT).show();
                    pendingConvertedBytes = null;
                }
                return;
            }

            byte[] bytes = readUriBytes(uri);
            String name = queryFileName(uri);

            switch (requestCode) {
                case REQ_PICK_APK:
                    selectedApkBytes = bytes;
                    selectedApkName = name;
                    StringBuilder sb = new StringBuilder();
                    sb.append(name).append(" (").append(bytes.length / 1024).append(" KB)");
                    try {
                        ApkInfo info = ApkParser.parse(bytes);
                        sb.append("\nPackage: ").append(info.packageName);
                        sb.append("\nVersion: ").append(info.versionName).append("  |  minSdk: ").append(info.minSdkVersion);
                        if (info.minSdkVersion > 10) {
                            sb.append("\n⚠ Camera uses API 10 (Android 2.3.7)");
                        }
                    } catch (Exception e) {
                        sb.append("\nWarning: ").append(e.getMessage());
                    }
                    txtApkSummary.setText(sb.toString());
                    appendLog("Selected APK: " + name);
                    break;

                case REQ_PICK_DAT:
                    selectedDatBytes = bytes;
                    try {
                        FirmwareDat.FdatSlice slice = FirmwareDat.readDat(bytes);
                        txtDatSummary.setText(name + "\nValid FDAT payload: " + (slice.size / 1024) + " KB");
                        appendLog("Loaded firmware .dat: " + name + " (FDAT " + slice.size + " bytes)");
                    } catch (Exception e) {
                        txtDatSummary.setText(name + "\nInvalid .dat file: " + e.getMessage());
                    }
                    break;

                case REQ_PICK_GPS:
                    runGpsUpdate(bytes);
                    break;

                case REQ_PICK_APK_TO_SPK:
                    pendingConvertedBytes = SpkCodec.dump(bytes);
                    createFile(REQ_SAVE_SPK, replaceExt(name, SpkCodec.EXTENSION), "application/octet-stream");
                    break;

                case REQ_PICK_SPK_TO_APK:
                    pendingConvertedBytes = SpkCodec.parse(bytes);
                    createFile(REQ_SAVE_APK, replaceExt(name, ".apk"), "application/vnd.android.package-archive");
                    break;

                case REQ_PICK_BACKUP_BIN:
                    inspectBackupBin(name, bytes);
                    break;
            }
        } catch (Throwable t) {
            handleError("File Error", t);
        }
    }

    private void inspectBackupBin(String name, byte[] bytes) {
        try {
            BackupFile bf = new BackupFile(bytes);
            List<BackupFile.BackupProperty> props = bf.listProperties();
            appendLog("=== " + name + " (BK" + bf.revision + ", region=" + bf.getRegion()
                    + ", props=" + props.size() + ") ===");
            int shown = 0;
            for (BackupFile.BackupProperty p : props) {
                if (shown++ < 40) {
                    appendLog(String.format("0x%08x (attr=0x%02x): %s", p.id, p.attr, ByteUtil.toHex(p.data)));
                }
            }
            if (props.size() > 40) {
                appendLog("… (" + (props.size() - 40) + " more properties)");
            }
            selectTab(3);
        } catch (Throwable t) {
            handleError("Backup.bin Error", t);
        }
    }

    private byte[] readUriBytes(Uri uri) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open URI");
            return ByteUtil.readAll(in);
        }
    }

    private String queryFileName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {}
        String last = uri.getLastPathSegment();
        return last != null ? last : "file";
    }

    private static String replaceExt(String name, String newExt) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        return base + newExt;
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this, url, Toast.LENGTH_LONG).show();
        }
    }

    private void appendLog(String line) {
        uiHandler.post(() -> {
            if (logBuffer.length() > 32000) {
                logBuffer.delete(0, 8000);
            }
            logBuffer.append(line).append('\n');
            txtConsoleLog.setText(logBuffer.toString());
            if (txtConsoleLog.getLayout() != null) {
                int scrollAmount = txtConsoleLog.getLayout().getLineTop(txtConsoleLog.getLineCount())
                        - txtConsoleLog.getHeight();
                if (scrollAmount > 0) {
                    txtConsoleLog.scrollTo(0, scrollAmount);
                }
            }
        });
    }

    private void handleError(String title, Throwable t) {
        String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        appendLog("ERROR [" + title + "]: " + msg);
        uiHandler.post(() -> {
            setBusy(false, null);
            showSimpleDialog(title, msg);
        });
    }

    private void showSimpleDialog(String title, String message) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show();
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
