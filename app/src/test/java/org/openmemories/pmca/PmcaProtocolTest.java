package org.openmemories.pmca;

import org.openmemories.pmca.apk.ApkInfo;
import org.openmemories.pmca.apk.ApkParser;
import org.openmemories.pmca.appstore.AppStoreClient;
import org.openmemories.pmca.backup.BackupFile;
import org.openmemories.pmca.firmware.FirmwareDat;
import org.openmemories.pmca.marketserver.MiniTlsServer;
import org.openmemories.pmca.platform.BackupInterface;
import org.openmemories.pmca.platform.PlatformBackend;
import org.openmemories.pmca.platform.TweakInterface;
import org.openmemories.pmca.spk.SpkCodec;
import org.openmemories.pmca.usb.BaseMscDriver;
import org.openmemories.pmca.usb.CryptoUtil;
import org.openmemories.pmca.usb.MscBbbDriver;
import org.openmemories.pmca.usb.MscDevice;
import org.openmemories.pmca.usb.MtpDevice;
import org.openmemories.pmca.usb.MtpDriver;
import org.openmemories.pmca.usb.SonyUsb;
import org.openmemories.pmca.usb.UsbBackend;
import org.openmemories.pmca.usb.UsbConstantsEx;
import org.openmemories.pmca.usb.UsbEndpointInfo;
import org.openmemories.pmca.util.ByteUtil;
import org.openmemories.pmca.xpd.XpdCodec;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.ServerSocket;
import java.net.Socket;

public final class PmcaProtocolTest {
    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        String repoRoot = args.length > 0 ? args[0] : ".";

        testSha1AndFaulty();
        testSpkCodec();
        testXpdCodec();
        testFirmwareDat(new File(repoRoot, "android/app/src/main/assets"));
        testBackupFileAndTweaks();
        testMscAndMtpDrivers();
        testAppStoreYamlParser();
        testMiniTlsServerHandshake(new File(repoRoot, "certs/localtest.me.pem"));
        testApkParserOnBuiltApk(new File(repoRoot, "android/build/SonyPMCA.apk"));

        System.out.println("ALL " + passed + " TEST GROUPS PASSED!");
    }

    private static void assertEq(Object expected, Object actual, String label) {
        if (!String.valueOf(expected).equals(String.valueOf(actual))) {
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void assertTrue(boolean cond, String label) {
        if (!cond) throw new AssertionError("Assertion failed: " + label);
    }

    private static void testSha1AndFaulty() {
        byte[] standard = CryptoUtil.sha1("abc".getBytes(StandardCharsets.ISO_8859_1));
        assertEq("a9993e364706816aba3e25717850c26c9cd0d89d", ByteUtil.toHex(standard), "SHA-1('abc')");

        // 40-byte message: len & 0x1f == 8, so sha1Faulty != sha1
        byte[] msg40 = "0123456789012345678901234567890123456789".getBytes(StandardCharsets.ISO_8859_1);
        byte[] normal40 = CryptoUtil.sha1(msg40);
        byte[] faulty40 = CryptoUtil.sha1Faulty(msg40);
        assertTrue(!Arrays.equals(normal40, faulty40), "sha1Faulty differs for length >= 32");
        assertEq(ByteUtil.toHex(CryptoUtil.sha1(msg40, 8)), ByteUtil.toHex(faulty40), "sha1Faulty uses len & 0x1f");
        System.out.println("[PASS] CryptoUtil SHA-1 & sha1Faulty");
        passed++;
    }

    private static void testSpkCodec() {
        byte[] sampleApk = new byte[1024 * 1024 + 37];
        for (int i = 0; i < sampleApk.length; i++) sampleApk[i] = (byte) (i * 31 + 7);
        byte[] spk = SpkCodec.dump(sampleApk);
        assertTrue(SpkCodec.isSpk(spk), "SPK magic present");
        byte[] roundTrip = SpkCodec.parse(spk);
        assertTrue(Arrays.equals(sampleApk, roundTrip), "SPK multi-block round-trip");

        // Verify exact AES key extracted matches Python reference
        int keySize = (int) ByteUtil.u32le(spk, 8);
        byte[] encKey = ByteUtil.slice(spk, 12, 12 + keySize);
        byte[] aesKey = SpkCodec.decryptKey(encKey);
        assertEq("c301afd22ddba4c090eca46258e4bfb1", ByteUtil.toHex(aesKey), "SPK AES key matches Python");
        System.out.println("[PASS] SpkCodec RSA+AES round-trip");
        passed++;
    }

    private static void testXpdCodec() {
        String url = "https://www.playmemoriescameraapps.com/";
        String cic = XpdCodec.calculateChecksum(url.getBytes(StandardCharsets.ISO_8859_1));
        assertEq("281ae67024e41a14e76299d2ebee8d6e5c03bf527bdc38c0633a45a0d1988d37", cic, "XPD CIC matches Python");
        Map<String, String> items = new LinkedHashMap<>();
        items.put("TCD", url);
        items.put("TKN", "0");
        items.put("CIC", cic);
        byte[] dumped = XpdCodec.dump(items);
        Map<String, String> parsed = XpdCodec.parse(dumped);
        assertEq(url, parsed.get("TCD"), "XPD TCD");
        assertEq(cic, parsed.get("CIC"), "XPD CIC parsed");
        System.out.println("[PASS] XpdCodec HMAC-SHA256 & INI");
        passed++;
    }

    private static void testFirmwareDat(File assetsDir) throws IOException {
        // Synthetic .dat container
        byte[] fdatPayload = "HELLO_FDAT_PAYLOAD".getBytes(StandardCharsets.ISO_8859_1);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(new byte[] { (byte) 0x89, 0x55, 0x46, 0x55, 0x0d, 0x0a, 0x1a, 0x0a });
        bos.write(ByteUtil.dump32be(4));
        bos.write("MISC".getBytes(StandardCharsets.ISO_8859_1));
        bos.write(new byte[] { 1, 2, 3, 4 });
        bos.write(ByteUtil.dump32be(fdatPayload.length));
        bos.write("FDAT".getBytes(StandardCharsets.ISO_8859_1));
        bos.write(fdatPayload);
        FirmwareDat.FdatSlice slice = FirmwareDat.readDat(bos.toByteArray());
        assertEq(28, slice.offset, "FDAT offset");
        assertEq(fdatPayload.length, slice.size, "FDAT size");

        // Real bundled assets test
        FirmwareDat.AssetSource fsSource = new FirmwareDat.AssetSource() {
            @Override public String[] list(String path) {
                File f = new File(assetsDir, path);
                return f.isDirectory() ? f.list() : null;
            }
            @Override public byte[] read(String path) throws IOException {
                return Files.readAllBytes(new File(assetsDir, path).toPath());
            }
        };
        Map<String, FirmwareDat.FdatEntry> models = FirmwareDat.listFdats(fsSource);
        assertEq(121, models.size(), "All 121 bundled fdat headers loaded");
        byte[] a6000 = FirmwareDat.getFdatForModel(fsSource, "ILCE-6000");
        assertTrue(a6000 != null && a6000.length > 10000, "ILCE-6000 payload loaded");
        // Test suffix stripping (e.g. DSC-RX100M2V -> DSC-RX100M2)
        byte[] rx100 = FirmwareDat.getFdatForModel(fsSource, "DSC-RX100M2V");
        assertTrue(rx100 != null && rx100.length > 10000, "Suffix-stripped model lookup");
        System.out.println("[PASS] FirmwareDat parser & 121 bundled payloads");
        passed++;
    }

    private static void testBackupFileAndTweaks() throws IOException {
        // Construct a minimal valid BK4 Backup.bin with recLimit (0x3c0373..75), recLimit4k (0x3c04b6), palNtscSelector (0x1070148)
        int numSubsystems = 0x165;
        int numProps = 0x500;
        int dataOffset = 0x100 + numSubsystems * 6 + numProps * 6;
        int totalSize = dataOffset + 64;
        byte[] bin = new byte[totalSize];
        System.arraycopy(new byte[] { 'B', 'K', '4', 0 }, 0, bin, 0x0C, 4);
        System.arraycopy(ByteUtil.dump32le(numSubsystems), 0, bin, 0x10, 4);
        System.arraycopy(ByteUtil.dump32le(numProps), 0, bin, 0x14, 4);
        System.arraycopy(ByteUtil.dump32le(dataOffset), 0, bin, 0x18, 4);
        System.arraycopy(ByteUtil.dump32le(64), 0, bin, 0x1C, 4);
        byte[] region = "ALLLANG_CE".getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(region, 0, bin, 0xC0, region.length);

        // Subsystem 0x3c -> 0x4b8 props starting at 0
        int sub3c = 0x100 + 0x3c * 6;
        System.arraycopy(ByteUtil.dump16le(0x4b8), 0, bin, sub3c, 2);
        System.arraycopy(ByteUtil.dump32le(0), 0, bin, sub3c + 2, 4);
        // Subsystem 0x107 -> 0x149 props starting at 0x4b8? Keep simpler: just put 0x3c0373..75 & 0x3c04b6
        int propBase = 0x100 + numSubsystems * 6;
        for (int i = 0; i < numProps; i++) {
            System.arraycopy(ByteUtil.dump32le(0xFFFFFFFFL), 0, bin, propBase + i * 6 + 2, 4);
        }
        // recLimit bytes at dataOffset + 0..2 = [0, 29, 50], mark attr=1 (read-only) to test unlock/restore!
        int[] recIds = { 0x373, 0x374, 0x375 };
        byte[] initRec = { 0, 29, 50 };
        for (int i = 0; i < 3; i++) {
            int off = propBase + recIds[i] * 6;
            System.arraycopy(ByteUtil.dump16le(1), 0, bin, off, 2); // read-only bit set
            long ptr = (1L << 24) | (dataOffset + i);
            System.arraycopy(ByteUtil.dump32le(ptr), 0, bin, off + 2, 4);
            bin[dataOffset + i] = initRec[i];
        }
        // recLimit4k at dataOffset + 10..11 = 300 (5m00s)
        int off4k = propBase + 0x4b6 * 6;
        System.arraycopy(ByteUtil.dump16le(0), 0, bin, off4k, 2);
        long ptr4k = (2L << 24) | (dataOffset + 10);
        System.arraycopy(ByteUtil.dump32le(ptr4k), 0, bin, off4k + 2, 4);
        System.arraycopy(ByteUtil.dump16le(300), 0, bin, dataOffset + 10, 2);

        // Compute checksum
        long sum = 0;
        for (int i = 0; i < 0x20; i++) sum += (bin[i] & 0xFFL);
        for (int i = 0x24; i < totalSize; i++) sum += (bin[i] & 0xFFL);
        System.arraycopy(ByteUtil.dump32le(sum), 0, bin, 0x20, 4);

        final byte[][] store = { bin };
        PlatformBackend.BackupCapable mockBackend = new PlatformBackend.BackupCapable() {
            @Override public byte[] readBackup(int id) { return new byte[0]; }
            @Override public void writeBackup(int id, byte[] data) {}
            @Override public void syncBackup() {}
            @Override public byte[] getBackupStatus() { return new byte[0]; }
            @Override public byte[] getBackupData() { return Arrays.copyOf(store[0], store[0].length); }
            @Override public void setBackupData(byte[] data) { store[0] = Arrays.copyOf(data, data.length); }
            @Override public void setBackupProtection(boolean enable) {}
        };

        TweakInterface ti = new TweakInterface(new MockPlatform(mockBackend));
        List<TweakInterface.TweakItem> list = ti.getTweaks();
        assertEq(2, list.size(), "Two tweaks detected");
        assertEq("0h 29m 50s", list.get(0).valueText, "Initial recLimit value");
        assertEq("0h 05m 00s", list.get(1).valueText, "Initial recLimit4k value");

        ti.setEnabled("recLimit", true);
        ti.setEnabled("recLimit4k", true);
        ti.apply();

        BackupFile after = new BackupFile(store[0]);
        assertEq(1, after.getId1(), "Protection re-enabled after apply");
        assertEq(13, after.getProperty(0x003c0373).data[0] & 0xFF, "recLimit hours patched");
        assertEq(1, after.getProperty(0x003c0373).attr & 1, "Read-only attr restored after patch");
        assertEq(0x7fff, ByteUtil.u16le(after.getProperty(0x003c04b6).data, 0), "recLimit4k patched");
        System.out.println("[PASS] BackupFile & TweakInterface (BK4 + read-only attr restore)");
        passed++;
    }

    private static final class MockPlatform implements PlatformBackend, PlatformBackend.BackupCapable {
        final BackupCapable d;
        MockPlatform(BackupCapable d) { this.d = d; }
        @Override public void start() {}
        @Override public void stop() {}
        @Override public byte[] readBackup(int id) throws IOException { return d.readBackup(id); }
        @Override public void writeBackup(int id, byte[] data) throws IOException { d.writeBackup(id, data); }
        @Override public void syncBackup() throws IOException { d.syncBackup(); }
        @Override public byte[] getBackupStatus() throws IOException { return d.getBackupStatus(); }
        @Override public byte[] getBackupData() throws IOException { return d.getBackupData(); }
        @Override public void setBackupData(byte[] data) throws IOException { d.setBackupData(data); }
        @Override public void setBackupProtection(boolean enable) throws IOException { d.setBackupProtection(enable); }
    }

    private static void testMscAndMtpDrivers() {
        // Test MSC Inquiry parsing via mock UsbBackend
        Deque<byte[]> inQueue = new ArrayDeque<>();
        byte[] okCsw = ByteUtil.concat("USBS".getBytes(StandardCharsets.ISO_8859_1), new byte[9]);
        inQueue.add(okCsw); // reset TEST UNIT READY
        inQueue.add(new byte[] { 0, 0, 0, 0, 31 }); // inquiry len header
        inQueue.add(okCsw);
        byte[] inq = new byte[36];
        System.arraycopy("Sony    ".getBytes(StandardCharsets.ISO_8859_1), 0, inq, 8, 8);
        System.arraycopy("DSC             ".getBytes(StandardCharsets.ISO_8859_1), 0, inq, 16, 16);
        inQueue.add(inq);
        inQueue.add(okCsw);

        UsbBackend mockUsb = new UsbBackend() {
            @Override public void reset() {}
            @Override public void clearHalt(int ep) {}
            @Override public int getVendorId() { return UsbConstantsEx.SONY_ID_VENDOR; }
            @Override public int getProductId() { return 0x0994; }
            @Override public List<UsbEndpointInfo> getEndpoints() {
                return Arrays.asList(
                        new UsbEndpointInfo(0x81, UsbConstantsEx.USB_ENDPOINT_TYPE_BULK, 512),
                        new UsbEndpointInfo(0x02, UsbConstantsEx.USB_ENDPOINT_TYPE_BULK, 512));
            }
            @Override public byte[] read(int ep, int len, int timeout) { return inQueue.removeFirst(); }
            @Override public void write(int ep, byte[] data) {}
            @Override public void classInterfaceRequestOut(int r, int v, int i, byte[] d) {}
            @Override public void vendorRequestOut(int r, int v, int i, byte[] d) {}
        };
        MscDevice msc = new MscDevice(new MscBbbDriver(mockUsb));
        MscDevice.DeviceInfo info = msc.getDeviceInfo();
        assertTrue(SonyUsb.isSonyMscCamera(info), "Recognized Sony MSC DSC camera");

        // Test MTP OpenSession + GetDeviceInfo parsing
        Deque<byte[]> mtpIn = new ArrayDeque<>();
        mtpIn.add(mtpPkt(3, MtpDevice.PTP_RC_OK, 0, new byte[0])); // OpenSession OK
        ByteArrayOutputStream devInfo = new ByteArrayOutputStream();
        devInfo.write(new byte[8], 0, 8);
        writePtpStr(devInfo, "sony.net/SEN_PRXY_MSG:1");
        devInfo.write(new byte[2], 0, 2);
        writePtpIntArr(devInfo, new int[] { 0x9488, 0x9489, 0x948c, 0x948d });
        writePtpIntArr(devInfo, new int[0]);
        writePtpIntArr(devInfo, new int[0]);
        writePtpIntArr(devInfo, new int[0]);
        writePtpIntArr(devInfo, new int[0]);
        writePtpStr(devInfo, "Sony Corporation");
        writePtpStr(devInfo, "ILCE-6000");
        writePtpStr(devInfo, "3.20");
        writePtpStr(devInfo, "123456");
        mtpIn.add(mtpPkt(2, MtpDevice.PTP_OC_GetDeviceInfo, 1, devInfo.toByteArray()));
        mtpIn.add(mtpPkt(3, MtpDevice.PTP_RC_OK, 1, new byte[0]));

        UsbBackend mockMtpUsb = new UsbBackend() {
            @Override public void reset() {}
            @Override public void clearHalt(int ep) {}
            @Override public int getVendorId() { return UsbConstantsEx.SONY_ID_VENDOR; }
            @Override public int getProductId() { return 0x0995; }
            @Override public List<UsbEndpointInfo> getEndpoints() {
                return Arrays.asList(
                        new UsbEndpointInfo(0x81, UsbConstantsEx.USB_ENDPOINT_TYPE_BULK, 512),
                        new UsbEndpointInfo(0x02, UsbConstantsEx.USB_ENDPOINT_TYPE_BULK, 512));
            }
            @Override public byte[] read(int ep, int len, int timeout) { return mtpIn.removeFirst(); }
            @Override public void write(int ep, byte[] data) {}
            @Override public void classInterfaceRequestOut(int r, int v, int i, byte[] d) {}
            @Override public void vendorRequestOut(int r, int v, int i, byte[] d) {}
        };
        MtpDevice mtp = new MtpDevice(new MtpDriver(mockMtpUsb));
        MtpDevice.DeviceInfo mtpInfo = mtp.getDeviceInfo();
        assertTrue(SonyUsb.isSonyMtpAppInstallCamera(mtpInfo), "Recognized Sony App Install camera");
        assertEq("ILCE-6000", mtpInfo.model, "MTP model name");
        System.out.println("[PASS] MSC BBB & MTP/PTP drivers + Sony camera detection");
        passed++;
    }

    private static byte[] mtpPkt(int type, int code, int tx, byte[] payload) {
        ByteBuffer b = ByteUtil.allocLe(12 + payload.length);
        b.putInt(12 + payload.length);
        b.putShort((short) type);
        b.putShort((short) code);
        b.putInt(tx);
        b.put(payload);
        return b.array();
    }

    private static void writePtpStr(ByteArrayOutputStream out, String s) {
        byte[] utf16 = (s + "\0").getBytes(StandardCharsets.UTF_16LE);
        out.write(s.length() + 1);
        out.write(utf16, 0, utf16.length);
    }

    private static void writePtpIntArr(ByteArrayOutputStream out, int[] arr) {
        byte[] cnt = ByteUtil.dump32le(arr.length);
        out.write(cnt, 0, 4);
        for (int v : arr) {
            byte[] p = ByteUtil.dump16le(v);
            out.write(p, 0, 2);
        }
    }

    private static void testAppStoreYamlParser() {
        String yaml = "---\n"
                + "package: com.github.ma1co.openmemories.tweak\n"
                + "name: 'OpenMemories: Tweak'\n"
                + "author: ma1co\n"
                + "desc: Unlock camera settings\n"
                + "release:\n"
                + "  type: github\n"
                + "  user: ma1co\n"
                + "  repo: OpenMemories-Tweak\n"
                + "---\n"
                + "package: com.example.demo\n"
                + "name: Demo App\n"
                + "release:\n"
                + "  version: 1.0\n"
                + "  url: https://example.com/demo.apk\n";
        List<AppStoreClient.AppEntry> apps = AppStoreClient.parseAppsYaml(yaml);
        assertEq(2, apps.size(), "Parsed 2 YAML docs");
        assertEq("OpenMemories: Tweak", apps.get(0).name, "App 0 name");
        assertEq("github", apps.get(0).releaseType, "App 0 release type");
        assertEq("OpenMemories-Tweak", apps.get(0).releaseRepo, "App 0 repo");
        assertEq("https://example.com/demo.apk", apps.get(1).releaseUrl, "App 1 direct url");
        System.out.println("[PASS] AppStoreClient YAML parser");
        passed++;
    }

    private static void testMiniTlsServerHandshake(File pemFile) throws Exception {
        String pem = Files.readString(pemFile.toPath(), StandardCharsets.ISO_8859_1);
        MiniTlsServer.ServerIdentity identity = MiniTlsServer.ServerIdentity.fromPem(pem);

        for (String proto : new String[] { "TLSv1", "TLSv1.1", "TLSv1.2" }) {
            AtomicReference<String> receivedByServer = new AtomicReference<>("");
            try (ServerSocket ss = new ServerSocket(0)) {
                int port = ss.getLocalPort();
                Thread serverThread = new Thread(() -> {
                    try (Socket client = ss.accept()) {
                        InputStream in = client.getInputStream();
                        OutputStream out = client.getOutputStream();
                        MiniTlsServer.Session session = new MiniTlsServer.Session(identity, (s, plain) -> {
                            try {
                                receivedByServer.set(new String(plain, StandardCharsets.ISO_8859_1));
                                s.sendAppData("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK".getBytes(StandardCharsets.ISO_8859_1));
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        });
                        byte[] buf = new byte[8192];
                        while (!session.isClosed()) {
                            int n = in.read(buf);
                            if (n < 0) break;
                            session.feedClientBytes(Arrays.copyOf(buf, n));
                            byte[] resp = session.drainServerBytes();
                            if (resp.length > 0) {
                                out.write(resp);
                                out.flush();
                            }
                        }
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                serverThread.setDaemon(true);
                serverThread.start();

                SSLContext ctx = SSLContext.getInstance(proto);
                ctx.init(null, new TrustManager[] { new X509TrustManager() {
                    @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
                    @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
                    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                } }, null);

                try (SSLSocket sock = (SSLSocket) ctx.getSocketFactory().createSocket("127.0.0.1", port)) {
                    sock.setEnabledProtocols(new String[] { proto });
                    sock.setEnabledCipherSuites(new String[] { "TLS_RSA_WITH_AES_128_CBC_SHA" });
                    sock.startHandshake();
                    OutputStream out = sock.getOutputStream();
                    out.write("GET /test HTTP/1.1\r\nHost: localtest.me\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    byte[] respBuf = new byte[128];
                    int n = sock.getInputStream().read(respBuf);
                    String resp = new String(respBuf, 0, n, StandardCharsets.ISO_8859_1);
                    assertTrue(resp.endsWith("OK"), proto + " app data echo OK");
                }
                serverThread.join(3000);
            }
            assertTrue(receivedByServer.get().startsWith("GET /test"), proto + " server received HTTP GET over TLS");
        }
        System.out.println("[PASS] MiniTlsServer full TLSv1, TLSv1.1 & TLSv1.2 RSA-AES128-CBC-SHA handshakes with localtest.me.pem");
        passed++;
    }

    private static void testApkParserOnBuiltApk(File apkFile) throws IOException {
        byte[] apkBytes = Files.readAllBytes(apkFile.toPath());
        ApkInfo info = ApkParser.parse(apkBytes);
        assertEq("org.openmemories.pmca", info.packageName, "Built APK package name");
        assertEq("1.0.0", info.versionName, "Built APK version name");
        assertEq(1, info.versionCode, "Built APK version code");
        assertEq(26, info.minSdkVersion, "Built APK minSdkVersion");
        assertTrue(info.certificateDer != null && info.certificateDer.length > 100, "Built APK cert extracted");
        System.out.println("[PASS] ApkParser verified built SonyPMCA.apk (pkg=" + info.packageName
                + ", ver=" + info.versionName + ", minSdk=" + info.minSdkVersion + ")");
        passed++;
    }
}
