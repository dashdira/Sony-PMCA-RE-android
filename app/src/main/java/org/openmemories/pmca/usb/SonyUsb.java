package org.openmemories.pmca.usb;

import org.openmemories.pmca.util.ByteUtil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

public final class SonyUsb {
    private SonyUsb() {}

    public static final List<String> SONY_MSC_MODELS = Arrays.asList("DSC", "Camcorder");

    public static boolean isSonyMscCamera(MscDevice.DeviceInfo info) {
        return UsbConstantsEx.SONY_MANUFACTURER_SHORT.equals(info.manufacturer)
                && SONY_MSC_MODELS.contains(info.model);
    }

    public static boolean isSonyMscUpdaterCamera(int vendorId, int productId) {
        if (vendorId != UsbConstantsEx.SONY_ID_VENDOR) return false;
        for (int pid : UsbConstantsEx.SONY_ID_PRODUCT_UPDATER) {
            if (pid == productId) return true;
        }
        return false;
    }

    public static boolean isSonySenserCamera(int vendorId, int productId) {
        if (vendorId != UsbConstantsEx.SONY_ID_VENDOR) return false;
        for (int pid : UsbConstantsEx.SONY_ID_PRODUCT_SENSER) {
            if (pid == productId) return true;
        }
        return false;
    }

    public static boolean isSonyMtpCamera(MtpDevice.DeviceInfo info) {
        Set<Integer> ops = info.operationsSupported;
        return UsbConstantsEx.SONY_MANUFACTURER.equals(info.manufacturer)
                && "".equals(info.vendorExtension)
                && ops.contains(SonyMtpExtCmdDevice.PTP_OC_SonyDiExtCmd_write)
                && ops.contains(SonyMtpExtCmdDevice.PTP_OC_SonyDiExtCmd_read)
                && ops.contains(SonyMtpExtCmdDevice.PTP_OC_SonyReqReconnect);
    }

    public static boolean isSonyMtpAppInstallCamera(MtpDevice.DeviceInfo info) {
        Set<Integer> ops = info.operationsSupported;
        return UsbConstantsEx.SONY_MANUFACTURER.equals(info.manufacturer)
                && info.vendorExtension.contains("sony.net/SEN_PRXY_MSG:")
                && ops.contains(SonyMtpAppInstallDevice.PTP_OC_GetProxyMessageInfo)
                && ops.contains(SonyMtpAppInstallDevice.PTP_OC_GetProxyMessage)
                && ops.contains(SonyMtpAppInstallDevice.PTP_OC_SendProxyMessageInfo)
                && ops.contains(SonyMtpAppInstallDevice.PTP_OC_SendProxyMessage);
    }

    public interface SonyUsbDevice extends AutoCloseable {
        @Override
        void close();
    }

    public interface SonyExtCmdDevice extends SonyUsbDevice {
        byte[] sendSonyExtCommand(int cmd, byte[] data, int bufferSize);
    }

    public interface SonyUpdaterDevice extends SonyUsbDevice {
        byte[] sendSonyExtCommand(int cmd, byte[] data, int bufferSize);
    }

    public interface SonyAppInstallDevice extends SonyUsbDevice {
        void sendMessage(int type, byte[] data);
        Msg receiveMessage();

        final class Msg {
            public final int type;
            public final byte[] data;

            public Msg(int type, byte[] data) {
                this.type = type;
                this.data = data;
            }
        }
    }

    private abstract static class BaseSonyMscExtCmdDevice extends MscDevice {
        static final int MSC_OC_ExtCmd = 0x7a;
        static final BaseMscDriver.MscSense MSC_SENSE_DeviceBusy = new BaseMscDriver.MscSense(0x9, 0x81, 0x81);

        BaseSonyMscExtCmdDevice(BaseMscDriver driver) {
            super(driver);
        }

        public byte[] sendSonyExtCommand(int cmd, byte[] data, int bufferSize) {
            byte[] command = ByteUtil.concat(ByteUtil.dump8(MSC_OC_ExtCmd), ByteUtil.dump32le(cmd), new byte[7]);
            BaseMscDriver.MscSense response = MSC_SENSE_DeviceBusy;
            while (MSC_SENSE_DeviceBusy.equals(response)) {
                response = driver.sendWriteCommand(command, data);
            }
            checkResponse(response);

            if (bufferSize == 0) {
                return new byte[0];
            }

            BaseMscDriver.ReadResult readRes = null;
            response = MSC_SENSE_DeviceBusy;
            while (MSC_SENSE_DeviceBusy.equals(response)) {
                readRes = driver.sendReadCommand(command, bufferSize);
                response = readRes.sense;
            }
            checkResponse(response);
            return readRes.data;
        }
    }

    public static final class SonyMscExtCmdDevice extends BaseSonyMscExtCmdDevice implements SonyExtCmdDevice {
        public SonyMscExtCmdDevice(BaseMscDriver driver) {
            super(driver);
        }
    }

    public static final class SonyMscUpdaterDevice extends BaseSonyMscExtCmdDevice implements SonyUpdaterDevice {
        public SonyMscUpdaterDevice(BaseMscDriver driver) {
            super(driver);
        }
    }

    public static final class SonyMtpExtCmdDevice extends MtpDevice implements SonyExtCmdDevice {
        public static final int PTP_OC_SonyDiExtCmd_write = 0x9280;
        public static final int PTP_OC_SonyDiExtCmd_read = 0x9281;
        public static final int PTP_OC_SonyReqReconnect = 0x9282;

        public SonyMtpExtCmdDevice(BaseMtpDriver driver) {
            super(driver);
        }

        @Override
        public byte[] sendSonyExtCommand(int cmd, byte[] data, int bufferSize) {
            int response = PTP_RC_DeviceBusy;
            while (response == PTP_RC_DeviceBusy) {
                response = driver.sendWriteCommand(PTP_OC_SonyDiExtCmd_write, new int[] { cmd }, data);
            }
            checkResponse(response);

            if (bufferSize == 0) {
                return new byte[0];
            }

            BaseMtpDriver.ReadResult readRes = null;
            response = PTP_RC_DeviceBusy;
            while (response == PTP_RC_DeviceBusy) {
                readRes = driver.sendReadCommand(PTP_OC_SonyDiExtCmd_read, new int[] { cmd });
                response = readRes.code;
            }
            checkResponse(response);
            return readRes.data;
        }

        public void switchToMsc() {
            int response = driver.sendCommand(PTP_OC_SonyReqReconnect, new int[] { 0 });
            checkResponse(response);
        }
    }

    public static final class SonyExtCmdCamera {
        public static final int[] SONY_CMD_DevInfoSender_GetModelInfo = { 1, 1 };
        public static final int[] SONY_CMD_GpsAssist_InitGps = { 3, 1 };
        public static final int[] SONY_CMD_GpsAssist_WriteGps = { 3, 2 };
        public static final int[] SONY_CMD_ExtBackupCommunicator_ForcePowerOff = { 4, 5 };
        public static final int[] SONY_CMD_ExtBackupCommunicator_GetDeviceNetInfo = { 4, 9 };
        public static final int[] SONY_CMD_ScalarExtCmdPlugIn_NotifyScalarDlmode = { 5, 2 };
        public static final int[] SONY_CMD_LensCommunicator_GetMountedLensInfo = { 6, 2 };

        public static final class CameraInfo {
            public final byte[] plist;
            public final String modelName;
            public final String modelCode;
            public final String serial;

            public CameraInfo(byte[] plist, String modelName, String modelCode, String serial) {
                this.plist = plist;
                this.modelName = modelName;
                this.modelCode = modelCode;
                this.serial = serial;
            }
        }

        public static final class LensInfo {
            public final long type;
            public final long model;
            public final long region;
            public final String version;

            public LensInfo(long type, long model, long region, String version) {
                this.type = type;
                this.model = model;
                this.region = region;
                this.version = version;
            }
        }

        public static final class GpsRange {
            public final String start;
            public final String end;

            public GpsRange(String start, String end) {
                this.start = start;
                this.end = end;
            }
        }

        private static final int EXT_CMD_HEADER_SIZE = 16;
        private static final int DATA_TRANSFER_HEADER_SIZE = 12;

        private final SonyExtCmdDevice dev;

        public SonyExtCmdCamera(SonyExtCmdDevice dev) {
            this.dev = dev;
        }

        private byte[] sendCommand(int[] cmd, byte[] data, int writeBufferSize, int readBufferSize) {
            ByteBuffer hdr = ByteUtil.allocLe(EXT_CMD_HEADER_SIZE);
            hdr.putInt(data.length);
            hdr.putShort((short) cmd[1]);
            hdr.putShort((short) 0); // direction
            byte[] payload = ByteUtil.ljustZero(ByteUtil.concat(hdr.array(), data), writeBufferSize);
            byte[] resp = dev.sendSonyExtCommand(cmd[0], payload, readBufferSize);
            if (readBufferSize == 0) {
                return new byte[0];
            }
            int respSize = (int) ByteUtil.u32le(resp, 0);
            return ByteUtil.slice(resp, EXT_CMD_HEADER_SIZE, EXT_CMD_HEADER_SIZE + respSize);
        }

        public CameraInfo getCameraInfo() {
            byte[] data = sendCommand(SONY_CMD_DevInfoSender_GetModelInfo, new byte[0], 0x2000, 0x2000);
            int pos = 0;
            int plistSize = (int) ByteUtil.u32le(data, pos);
            pos += 4;
            byte[] plist = ByteUtil.slice(data, pos, pos + plistSize);
            pos += plistSize;
            pos += 4;
            int modelSize = ByteUtil.u8(data, pos);
            pos += 1;
            String modelName = new String(data, pos, modelSize, StandardCharsets.ISO_8859_1);
            pos += modelSize;
            String modelCode = ByteUtil.toHex(ByteUtil.slice(data, pos, pos + 5));
            pos += 5;
            String serial = ByteUtil.toHex(ByteUtil.slice(data, pos, pos + 4));
            return new CameraInfo(plist, modelName, modelCode, serial);
        }

        private static String convertGpsTimestamp(long ts) {
            LocalDateTime epoch = LocalDateTime.of(1980, 1, 6, 0, 0, 0);
            return epoch.plusHours(ts & 0xffffffL).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        }

        private static String convertGpsTimestampEnd(long ts) {
            LocalDateTime epoch = LocalDateTime.of(1980, 1, 6, 0, 0, 0);
            return epoch.plusHours((ts & 0xffffffL) + 6).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        }

        public GpsRange getGpsData() {
            ByteBuffer req = ByteUtil.allocLe(20);
            req.putInt(0);
            req.putInt(0);
            req.putInt(1);
            req.putInt(0);
            req.putInt(0x43800);
            byte[] resp = sendCommand(SONY_CMD_GpsAssist_InitGps, req.array(), 0x10000, 0x200);
            ByteBuffer r = ByteUtil.le(resp);
            r.getShort(); // status
            long firstDate = r.getInt() & 0xFFFFFFFFL;
            long lastDate = r.getInt() & 0xFFFFFFFFL;
            return new GpsRange(convertGpsTimestamp(firstDate), convertGpsTimestampEnd(lastDate));
        }

        public void writeGpsData(byte[] assistData) {
            int maxChunk = 0x10000 - EXT_CMD_HEADER_SIZE - DATA_TRANSFER_HEADER_SIZE;
            int offset = 0;
            int sequence = 0;
            int remaining = 0x43800;
            while (remaining > 0) {
                sequence++;
                int chunkLen = Math.min(maxChunk, assistData.length - offset);
                if (chunkLen <= 0) {
                    throw new IllegalArgumentException("assistme.dat file is truncated");
                }
                byte[] chunk = ByteUtil.slice(assistData, offset, offset + chunkLen);
                offset += chunkLen;
                remaining -= chunkLen;

                ByteBuffer hdr = ByteUtil.allocLe(DATA_TRANSFER_HEADER_SIZE);
                hdr.putInt(sequence);
                hdr.putInt(remaining);
                hdr.putInt(chunkLen);
                byte[] response = sendCommand(SONY_CMD_GpsAssist_WriteGps, ByteUtil.concat(hdr.array(), chunk), 0x10000, 0x200);
                byte[] expected = (remaining == 0) ? new byte[] { 0x01, 0x00 } : new byte[] { 0x00, 0x00 };
                if (!Arrays.equals(response, expected)) {
                    throw new IllegalStateException("Invalid GPS write response: " + ByteUtil.toHex(response));
                }
            }
        }

        public void switchToAppInstaller() {
            sendCommand(SONY_CMD_ScalarExtCmdPlugIn_NotifyScalarDlmode, new byte[0], 0x2000, 0);
        }

        public void powerOff() {
            sendCommand(SONY_CMD_ExtBackupCommunicator_ForcePowerOff, new byte[0], 0x2000, 0);
        }

        public String getMacAddress() {
            byte[] data = sendCommand(SONY_CMD_ExtBackupCommunicator_GetDeviceNetInfo, new byte[0], 0x2000, 0x2000);
            StringBuilder sb = new StringBuilder();
            for (int i = 2; i < 8; i++) {
                if (i > 2) sb.append(':');
                sb.append(String.format("%02X", data[i] & 0xFF));
            }
            return sb.toString();
        }

        public LensInfo getLensInfo() {
            byte[] data = sendCommand(SONY_CMD_LensCommunicator_GetMountedLensInfo, new byte[0], 0x2000, 0x2000);
            ByteBuffer b = ByteUtil.le(data);
            long type = b.getInt() & 0xFFFFFFFFL;
            int versionMinor = b.get() & 0xFF;
            int versionMajor = b.get() & 0xFF;
            byte[] modelBytes = new byte[4];
            b.get(modelBytes);
            byte[] regionBytes = new byte[4];
            b.get(regionBytes);
            byte[] reordered = new byte[] { modelBytes[0], modelBytes[1], modelBytes[3], modelBytes[2] };
            long model = ByteUtil.u32be(reordered, 0);
            long region = ByteUtil.u32be(regionBytes, 0);
            String version = String.format("%x.%02x", versionMajor, versionMinor);
            return new LensInfo(type, model, region, version);
        }
    }

    public static final class SonyUpdaterSequenceError extends RuntimeException {
        public SonyUpdaterSequenceError() {
            super("Wrong updater command sequence");
        }
    }

    public static final class SonyUpdaterCamera {
        public static final int SONY_CMD_Updater = 0;
        public static final int CMD_INIT = 0x1;
        public static final int CMD_CHK_GUARD = 0x10;
        public static final int CMD_QUERY_VERSION = 0x20;
        public static final int CMD_SWITCH_MODE = 0x30;
        public static final int CMD_WRITE_FIRM = 0x40;
        public static final int CMD_COMPLETE = 0x100;
        public static final int CMD_GET_STATE = 0x200;

        public static final int ERR_OK = 0x1;
        public static final int ERR_SEQUENCE = 0x101;

        public static final int STAT_OK = 0x1;
        public static final int STAT_BUSY = 0x2;
        public static final int STAT_INVALID_DATA = 0x40;
        public static final int STAT_LOW_BATTERY = 0x100;
        public static final int STAT_BAD_BATTERY = 0x101;
        public static final int STAT_BATTERY_INSERTED = 0x102;
        public static final int STAT_AC_ADAPTER_REQUIRED = 0x103;
        public static final int STAT_DISK_INSERTED = 0x120;
        public static final int STAT_MS_INSERTED = 0x121;
        public static final int STAT_INVALID_MODEL = 0x140;
        public static final int STAT_INVALID_REGION = 0x141;
        public static final int STAT_INVALID_VERSION = 0x142;

        private static final int PACKET_HEADER_SIZE = 32;
        private static final int PROTOCOL_VERSION = 0x100;
        private static final int BUFFER_SIZE = 512;

        public interface CompleteCallback {
            void onComplete(SonyUsbDevice dev) throws Exception;
        }

        public interface ProgressCallback {
            void onProgress(int written, int total);
        }

        private final SonyUsbDevice dev;

        public SonyUpdaterCamera(SonyUsbDevice dev) {
            this.dev = dev;
        }

        private byte[] sendExt(int cmd, byte[] payload, int bufferSize) {
            if (dev instanceof SonyExtCmdDevice) {
                return ((SonyExtCmdDevice) dev).sendSonyExtCommand(cmd, payload, bufferSize);
            } else if (dev instanceof SonyUpdaterDevice) {
                return ((SonyUpdaterDevice) dev).sendSonyExtCommand(cmd, payload, bufferSize);
            }
            throw new IllegalStateException("Unsupported device for updater commands");
        }

        private byte[] sendCommand(int command, byte[] data, int bufferSize) {
            ByteBuffer hdr = ByteUtil.allocLe(PACKET_HEADER_SIZE);
            hdr.putInt(data.length);
            hdr.putShort((short) PROTOCOL_VERSION);
            hdr.putShort((short) command);
            hdr.putShort((short) 0);
            hdr.putShort((short) 0);
            byte[] response = sendExt(SONY_CMD_Updater, ByteUtil.concat(hdr.array(), data), bufferSize);
            if (bufferSize == 0) {
                return new byte[0];
            }
            ByteBuffer rh = ByteUtil.le(response);
            int bodySize = (int) (rh.getInt() & 0xFFFFFFFFL);
            rh.getShort(); // protocolVersion
            rh.getShort(); // commandId
            int responseId = rh.getShort() & 0xFFFF;
            if (responseId != ERR_OK) {
                if (responseId == ERR_SEQUENCE) {
                    throw new SonyUpdaterSequenceError();
                }
                throw new IllegalStateException(String.format("Response error: 0x%x", responseId));
            }
            return ByteUtil.slice(response, PACKET_HEADER_SIZE, PACKET_HEADER_SIZE + bodySize);
        }

        private static final class WriteResp {
            final int windowSize;
            final List<Integer> statuses;

            WriteResp(int windowSize, List<Integer> statuses) {
                this.windowSize = windowSize;
                this.statuses = statuses;
            }
        }

        private WriteResp parseWriteResponse(byte[] data) {
            ByteBuffer b = ByteUtil.le(data);
            int windowSize = (int) (b.getInt() & 0xFFFFFFFFL);
            int numStatus = (int) (b.getInt() & 0xFFFFFFFFL);
            List<Integer> statuses = new ArrayList<>(numStatus);
            for (int i = 0; i < numStatus; i++) {
                statuses.add(b.getShort() & 0xFFFF);
            }
            return new WriteResp(windowSize, statuses);
        }

        private void sendWriteCommands(int command, byte[] firmData, int offset, int size,
                                       CompleteCallback complete, ProgressCallback progress) throws Exception {
            int i = 0;
            int written = 0;
            int windowSize = 0;
            boolean completeCalled = false;
            while (true) {
                i++;
                int toRead = Math.min(windowSize, size - written);
                byte[] chunk = toRead > 0 ? ByteUtil.slice(firmData, offset + written, offset + written + toRead) : new byte[0];
                written += chunk.length;
                if (progress != null && toRead > 0) {
                    progress.onProgress(written, size);
                }

                ByteBuffer param = ByteUtil.allocLe(8);
                param.putInt(i);
                param.putInt(size - written);
                WriteResp resp = parseWriteResponse(sendCommand(command, ByteUtil.concat(param.array(), chunk), BUFFER_SIZE));
                windowSize = resp.windowSize;

                if (complete != null && written == size && !completeCalled) {
                    complete.onComplete(dev);
                    completeCalled = true;
                }

                if (resp.statuses.size() == 1 && resp.statuses.get(0) == STAT_OK) {
                    break;
                } else if (!(resp.statuses.size() == 1 && resp.statuses.get(0) == STAT_BUSY)) {
                    StringBuilder err = new StringBuilder();
                    for (int s : resp.statuses) {
                        if (s != STAT_OK) {
                            if (err.length() > 0) err.append(", ");
                            err.append(statusToStr(s));
                        }
                    }
                    throw new IllegalStateException("Firmware update error: " + err);
                }
            }
        }

        private static String statusToStr(int status) {
            switch (status) {
                case STAT_BUSY: return "Busy";
                case STAT_INVALID_DATA: return "Invalid data";
                case STAT_LOW_BATTERY: return "Low battery";
                case STAT_BAD_BATTERY: return "Bad battery";
                case STAT_BATTERY_INSERTED: return "Battery inserted";
                case STAT_AC_ADAPTER_REQUIRED: return "AC adapter required";
                case STAT_DISK_INSERTED: return "Disk inserted";
                case STAT_MS_INSERTED: return "Memory card inserted";
                case STAT_INVALID_MODEL: return "Invalid model";
                case STAT_INVALID_REGION: return "Invalid region";
                case STAT_INVALID_VERSION: return "Invalid version";
                default: return String.format("Unknown (0x%x)", status);
            }
        }

        public int getState() {
            byte[] resp = sendCommand(CMD_GET_STATE, new byte[0], BUFFER_SIZE);
            return ByteUtil.u16le(resp, 0);
        }

        public void init() {
            sendCommand(CMD_INIT, new byte[0], BUFFER_SIZE);
        }

        public void checkGuard(byte[] firmData, int offset, int size) throws Exception {
            sendWriteCommands(CMD_CHK_GUARD, firmData, offset, size, null, null);
        }

        public String[] getFirmwareVersion() {
            byte[] resp = sendCommand(CMD_QUERY_VERSION, new byte[0], BUFFER_SIZE);
            ByteBuffer b = ByteUtil.le(resp);
            int oldMin = b.getShort() & 0xFFFF;
            int oldMaj = b.getShort() & 0xFFFF;
            int newMin = b.getShort() & 0xFFFF;
            int newMaj = b.getShort() & 0xFFFF;
            return new String[] {
                    String.format("%x.%02x", oldMaj, oldMin),
                    String.format("%x.%02x", newMaj, newMin)
            };
        }

        public void switchMode() {
            WriteResp resp = parseWriteResponse(sendCommand(CMD_SWITCH_MODE, new byte[0], BUFFER_SIZE));
            boolean ok = resp.statuses.size() == 1 && (resp.statuses.get(0) == STAT_OK || resp.statuses.get(0) == STAT_BUSY);
            if (!ok) {
                throw new IllegalStateException("Updater mode switch failed");
            }
        }

        public void writeFirmware(byte[] firmData, int offset, int size, CompleteCallback complete, ProgressCallback progress) throws Exception {
            sendWriteCommands(CMD_WRITE_FIRM, firmData, offset, size, complete, progress);
        }

        public void complete() {
            sendCommand(CMD_COMPLETE, new byte[0], 0);
        }
    }

    public static final class SonyMtpAppInstallDevice extends MtpDevice implements SonyAppInstallDevice {
        public static final int PTP_OC_GetProxyMessageInfo = 0x9488;
        public static final int PTP_OC_GetProxyMessage = 0x9489;
        public static final int PTP_OC_SendProxyMessageInfo = 0x948c;
        public static final int PTP_OC_SendProxyMessage = 0x948d;

        public static final int PTP_RC_NoData = 0xa488;
        public static final int PTP_RC_SonyDeviceBusy = 0xa489;

        private static final int INFO_MSG_HEADER_SIZE = 56;
        private static final int INFO_MSG_MAGIC = 0xb481;

        public SonyMtpAppInstallDevice(BaseMtpDriver driver) {
            super(driver);
        }

        private void writeRaw(byte[] data) {
            ByteBuffer info = ByteUtil.allocLe(INFO_MSG_HEADER_SIZE);
            info.position(4);
            info.putShort((short) INFO_MSG_MAGIC);
            info.position(8);
            info.putInt(data.length);

            int response = PTP_RC_SonyDeviceBusy;
            while (response == PTP_RC_SonyDeviceBusy) {
                response = driver.sendWriteCommand(PTP_OC_SendProxyMessageInfo, new int[0], info.array());
            }
            checkResponse(response);

            response = PTP_RC_SonyDeviceBusy;
            while (response == PTP_RC_SonyDeviceBusy) {
                response = driver.sendWriteCommand(PTP_OC_SendProxyMessage, new int[0], data);
            }
            checkResponse(response);
        }

        private byte[] readRaw() {
            BaseMtpDriver.ReadResult infoRes = driver.sendReadCommand(PTP_OC_GetProxyMessageInfo, new int[] { 0 });
            checkResponse(infoRes.code);
            ByteBuffer b = ByteUtil.le(infoRes.data);
            b.position(4);
            int magic = b.getShort() & 0xFFFF;
            if (magic != INFO_MSG_MAGIC) {
                throw new IllegalStateException(String.format("Wrong proxy message magic: 0x%x", magic));
            }
            b.position(8);
            int dataSize = (int) (b.getInt() & 0xFFFFFFFFL);

            BaseMtpDriver.ReadResult dataRes = driver.sendReadCommand(PTP_OC_GetProxyMessage, new int[] { 0 });
            checkResponse(dataRes.code, PTP_RC_NoData);
            return ByteUtil.slice(dataRes.data, 0, dataSize);
        }

        @Override
        public void sendMessage(int type, byte[] data) {
            byte[] header = ByteUtil.dump16be(type);
            writeRaw(ByteUtil.concat(header, data));
        }

        @Override
        public Msg receiveMessage() {
            byte[] data = readRaw();
            if (data.length == 0) {
                return null;
            }
            int type = ByteUtil.u16be(data, 0);
            return new Msg(type, ByteUtil.slice(data, 2, data.length));
        }
    }

    public static final class SonyAppInstallCamera {
        public static final int SONY_MSG_Common = 0;
        public static final int SONY_MSG_Common_Start = 0x400;
        public static final int SONY_MSG_Common_Hello = 0x401;
        public static final int SONY_MSG_Common_Bye = 0x402;

        public static final int SONY_MSG_Tcp = 1;
        public static final int SONY_MSG_Tcp_ProxyConnect = 0x501;
        public static final int SONY_MSG_Tcp_ProxyDisconnect = 0x502;
        public static final int SONY_MSG_Tcp_ProxyData = 0x503;
        public static final int SONY_MSG_Tcp_ProxyEnd = 0x504;

        public static final int SONY_MSG_Rest = 2;
        public static final int SONY_MSG_Rest_In = 0;
        public static final int SONY_MSG_Rest_Out = 2;

        private static final int COMMON_HEADER_SIZE = 16;

        public interface Message {}

        public static final class InitResponseMessage implements Message {
            public final List<String> protocols;

            public InitResponseMessage(List<String> protocols) {
                this.protocols = protocols;
            }
        }

        public static final class SslStartMessage implements Message {
            public final int connectionId;
            public final String host;
            public final int port;

            public SslStartMessage(int connectionId, String host, int port) {
                this.connectionId = connectionId;
                this.host = host;
                this.port = port;
            }
        }

        public static final class SslSendDataMessage implements Message {
            public final int connectionId;
            public final byte[] data;

            public SslSendDataMessage(int connectionId, byte[] data) {
                this.connectionId = connectionId;
                this.data = data;
            }
        }

        public static final class SslEndMessage implements Message {
            public final int connectionId;

            public SslEndMessage(int connectionId) {
                this.connectionId = connectionId;
            }
        }

        public static final class RequestMessage implements Message {
            public final byte[] data;

            public RequestMessage(byte[] data) {
                this.data = data;
            }
        }

        public static final class ResponseMessage implements Message {
            public final byte[] data;

            public ResponseMessage(byte[] data) {
                this.data = data;
            }
        }

        private final SonyAppInstallDevice dev;

        public SonyAppInstallCamera(SonyAppInstallDevice dev) {
            this.dev = dev;
        }

        public Message receive() {
            SonyAppInstallDevice.Msg msg = dev.receiveMessage();
            if (msg == null) return null;

            if (msg.type == SONY_MSG_Common) {
                ByteBuffer h = ByteUtil.be(msg.data);
                h.getShort(); // version
                int subType = h.getInt();
                int size = h.getInt();
                byte[] payload = ByteUtil.slice(msg.data, COMMON_HEADER_SIZE, size);
                if (subType == SONY_MSG_Common_Hello) {
                    int n = (int) ByteUtil.u32be(payload, 0);
                    List<String> protos = new ArrayList<>(n);
                    int off = 4;
                    for (int i = 0; i < n; i++) {
                        String name = new String(payload, off, 4, StandardCharsets.ISO_8859_1);
                        protos.add(name);
                        off += 6;
                    }
                    return new InitResponseMessage(protos);
                } else if (subType == SONY_MSG_Common_Bye) {
                    throw new IllegalStateException("Bye from camera");
                } else {
                    throw new IllegalStateException(String.format("Unknown common message type: 0x%x", subType));
                }
            } else if (msg.type == SONY_MSG_Tcp) {
                ByteBuffer h = ByteUtil.be(msg.data);
                h.getShort(); // version
                int subType = h.getInt();
                int size = h.getInt();
                byte[] body = ByteUtil.slice(msg.data, COMMON_HEADER_SIZE, size);
                int socketFd = (int) ByteUtil.u32be(body, 0);
                byte[] rest = ByteUtil.slice(body, 4, body.length);
                if (subType == SONY_MSG_Tcp_ProxyConnect) {
                    int port = ByteUtil.u16be(rest, 0);
                    int hostSize = (int) ByteUtil.u32be(rest, 2);
                    String host = new String(rest, 6, hostSize, StandardCharsets.ISO_8859_1);
                    return new SslStartMessage(socketFd, host, port);
                } else if (subType == SONY_MSG_Tcp_ProxyDisconnect) {
                    return new SslEndMessage(socketFd);
                } else if (subType == SONY_MSG_Tcp_ProxyData) {
                    int dataLen = (int) ByteUtil.u32be(rest, 0);
                    return new SslSendDataMessage(socketFd, ByteUtil.slice(rest, 4, 4 + dataLen));
                } else {
                    throw new IllegalStateException(String.format("Unknown tcp message type: 0x%x", subType));
                }
            } else if (msg.type == SONY_MSG_Rest) {
                int restType = ByteUtil.u16be(msg.data, 0);
                int size = ByteUtil.u16be(msg.data, 2);
                byte[] body = ByteUtil.slice(msg.data, 4, 4 + size);
                if (restType == SONY_MSG_Rest_Out) {
                    return new ResponseMessage(body);
                } else if (restType == SONY_MSG_Rest_In) {
                    return new RequestMessage(body);
                } else {
                    throw new IllegalStateException(String.format("Unknown rest message type: 0x%x", restType));
                }
            } else {
                throw new IllegalStateException(String.format("Unknown message type: 0x%x", msg.type));
            }
        }

        @SuppressWarnings("unchecked")
        private <T extends Message> T receiveResponse(Class<T> cls) {
            Message m = null;
            while (m == null) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IllegalStateException("Interrupted");
                }
                m = receive();
            }
            if (!cls.isInstance(m)) {
                throw new IllegalStateException("Wrong response: " + m.getClass().getSimpleName());
            }
            return (T) m;
        }

        private void sendCommonMessage(int subType, byte[] data, int type) {
            ByteBuffer h = ByteUtil.allocBe(COMMON_HEADER_SIZE);
            h.putShort((short) 1);
            h.putInt(subType);
            h.putInt(COMMON_HEADER_SIZE + data.length);
            dev.sendMessage(type, ByteUtil.concat(h.array(), data));
        }

        private void sendTcpMessage(int subType, int socketFd, byte[] data) {
            sendCommonMessage(subType, ByteUtil.concat(ByteUtil.dump32be(socketFd & 0xFFFFFFFFL), data), SONY_MSG_Tcp);
        }

        private void sendRestMessage(int subType, byte[] data) {
            ByteBuffer h = ByteUtil.allocBe(4);
            h.putShort((short) subType);
            h.putShort((short) data.length);
            dev.sendMessage(SONY_MSG_Rest, ByteUtil.concat(h.array(), data));
        }

        public void emptyBuffer() {
            while (receive() != null) {
                // discard pending messages
            }
        }

        public List<String> sendInit() {
            ByteBuffer b = ByteUtil.allocBe(4 + 2 * 6);
            b.putInt(2);
            b.put("TCPT".getBytes(StandardCharsets.ISO_8859_1));
            b.putShort((short) 0x01);
            b.put("REST".getBytes(StandardCharsets.ISO_8859_1));
            b.putShort((short) 0x100);
            sendCommonMessage(SONY_MSG_Common_Start, b.array(), SONY_MSG_Common);
            return receiveResponse(InitResponseMessage.class).protocols;
        }

        public byte[] sendRequest(byte[] data) {
            sendRestMessage(SONY_MSG_Rest_Out, data);
            return receiveResponse(ResponseMessage.class).data;
        }

        public void sendSslData(int req, byte[] data) {
            sendTcpMessage(SONY_MSG_Tcp_ProxyData, req, ByteUtil.concat(ByteUtil.dump32be(data.length & 0xFFFFFFFFL), data));
        }

        public void sendSslEnd(int req) {
            ByteBuffer b = ByteUtil.allocBe(10);
            b.putShort((short) 1);
            b.putInt(1);
            b.putInt(0);
            sendTcpMessage(SONY_MSG_Tcp_ProxyEnd, req, b.array());
        }

        public void sendEnd() {
            ByteBuffer b = ByteUtil.allocBe(10);
            b.putShort((short) 0);
            b.putInt(0);
            b.putInt(0);
            sendCommonMessage(SONY_MSG_Common_Bye, b.array(), SONY_MSG_Common);
        }
    }

    public static final class SonySenserDevice implements SonyUsbDevice {
        private static final int HEADER_SIZE = 12;
        private static final int SENSER_MIN_SIZE = 0x200;
        private static final int SENSER_CHUNK_SIZE = 0x8000;
        private static final int SENSER_MAX_SIZE = 0x100000;

        public static final class SenserResponse {
            public final int response;
            public final byte[] data;

            public SenserResponse(int response, byte[] data) {
                this.response = response;
                this.data = data;
            }
        }

        public final GenericUsbDriver driver;
        private int sequence = 1;

        public SonySenserDevice(GenericUsbDriver driver) {
            this.driver = driver;
            driver.reset();
        }

        private byte[] readAll(int n) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(n);
            while (bos.size() < n) {
                byte[] chunk = driver.read(n - bos.size());
                if (chunk.length == 0) {
                    throw new GenericUsbException("Unexpected empty USB read in SenserDevice");
                }
                bos.write(chunk, 0, chunk.length);
            }
            return bos.toByteArray();
        }

        public SenserResponse sendSenserPacket(int pFunc, byte[] data, OutputStream outStream) throws IOException {
            int offset = 0;
            while (offset < data.length) {
                int len = Math.min(SENSER_MAX_SIZE, data.length - offset);
                ByteBuffer hdr = ByteUtil.allocLe(HEADER_SIZE);
                hdr.putInt(data.length - offset);
                hdr.putShort((short) pFunc);
                hdr.putShort((short) sequence);
                hdr.put((byte) 0);
                hdr.put((byte) 0);
                hdr.put((byte) 0);
                hdr.put((byte) 0);
                driver.write(ByteUtil.concat(hdr.array(), ByteUtil.slice(data, offset, offset + len)));
                offset += len;
            }

            ByteArrayOutputStream localOut = outStream == null ? new ByteArrayOutputStream() : null;
            OutputStream target = outStream != null ? outStream : localOut;
            int minSize = (driver.getProductId() == 0x0336) ? 0 : SENSER_MIN_SIZE;

            int responseCode;
            while (true) {
                int l = Math.max(minSize - HEADER_SIZE, 0);
                byte[] d = driver.read(HEADER_SIZE + l);
                ByteBuffer rh = ByteUtil.le(d);
                int pktSize = (int) (rh.getInt() & 0xFFFFFFFFL);
                rh.getShort(); // pFunc
                int pktSeq = rh.getShort() & 0xFFFF;
                rh.get(); // version
                rh.get(); // miconType
                rh.get(); // offsetType
                responseCode = rh.get() & 0xFF;

                if (pktSeq != sequence) {
                    throw new IllegalStateException("Wrong senser sequence: expected " + sequence + ", got " + pktSeq);
                }
                target.write(d, HEADER_SIZE, d.length - HEADER_SIZE);
                int done = l;

                int dataLen = Math.min(pktSize, SENSER_MAX_SIZE);
                int chunkLen = SENSER_CHUNK_SIZE - minSize;
                while (done < dataLen) {
                    int readLen = Math.min(dataLen - done, chunkLen);
                    byte[] chunk = readAll(readLen);
                    target.write(chunk, 0, chunk.length);
                    done += readLen;
                    if ((readLen & (SENSER_MIN_SIZE - 1)) == 0) {
                        driver.read(SENSER_MIN_SIZE);
                    }
                    chunkLen = SENSER_CHUNK_SIZE;
                }
                if (pktSize <= SENSER_MAX_SIZE) {
                    break;
                }
            }
            sequence++;
            return new SenserResponse(responseCode, localOut != null ? localOut.toByteArray() : null);
        }

        public byte[] readTerminal() {
            try {
                return driver.read(0x40, 1, 100);
            } catch (GenericUsbException e) {
                return new byte[0];
            }
        }

        public void writeTerminal(byte[] data) {
            int off = 0;
            while (off < data.length) {
                int len = Math.min(0x40, data.length - off);
                driver.write(ByteUtil.slice(data, off, off + len), 1);
                off += len;
            }
        }

        @Override
        public void close() {
            driver.close();
        }
    }

    public static final class SonySenserAuthDevice {
        private static final int AUTH_PACKET_SIZE = 516;
        private final GenericUsbDriver driver;

        public SonySenserAuthDevice(GenericUsbDriver driver) {
            this.driver = driver;
            driver.reset();
        }

        public void start() {
            try {
                driver.vendorRequestOut(1, 0x37ff, 0xd7aa, new byte[0]);
            } catch (GenericUsbException ignored) {
            }
        }

        public void stop() {
            try {
                driver.vendorRequestOut(1, 0xc800, 0x2855, new byte[0]);
            } catch (GenericUsbException ignored) {
            }
        }

        private int[] sendAuthPacket(int cmd, byte[] data, byte[] outData) {
            ByteBuffer pkt = ByteUtil.allocBe(AUTH_PACKET_SIZE);
            pkt.putShort((short) ((~cmd) & 0xFFFF));
            pkt.putShort((short) 0);
            pkt.put(ByteUtil.ljustZero(data, 0x200));
            driver.write(pkt.array());

            byte[] raw = driver.read(AUTH_PACKET_SIZE);
            ByteBuffer resp = ByteUtil.be(raw);
            int rCmd = resp.getShort() & 0xFFFF;
            int salt = resp.getShort() & 0xFFFF;
            resp.get(outData);
            int ret = ((~rCmd) & 0xFFFF) - salt;
            return new int[] { ret };
        }

        public void authenticate() {
            byte[] buf = new byte[0x200];
            for (int i = 0; i < 3; i++) {
                int ret = sendAuthPacket(1, new byte[0], buf)[0];
                if (ret != 2 && ret != 8) {
                    throw new IllegalStateException("Invalid senser auth response: " + ret);
                }
                byte[][] keys = (ret == 2) ? SonyConstants.SENSER_KEYS_SHA1 : SonyConstants.SENSER_KEYS_SHA256;
                byte[] input = (driver.getProductId() == 0x0336)
                        ? ByteUtil.concat(buf, keys[i])
                        : ByteUtil.slice(buf, 0, 4);
                byte[] hash = (ret == 2) ? CryptoUtil.sha1Faulty(input) : CryptoUtil.sha256(input);
                ret = sendAuthPacket(3, ByteUtil.concat(ByteUtil.dump8(1), hash), buf)[0];
                if (ret != 4) {
                    throw new IllegalStateException("Invalid senser auth step 3 response: " + ret);
                }
            }
            int ret = sendAuthPacket(5, new byte[0], buf)[0];
            if (ret != 6) {
                throw new IllegalStateException("Invalid senser auth final response: " + ret);
            }
            int res = buf[0] & 0xFF;
            if (res != 1) {
                throw new IllegalStateException("Senser error " + res);
            }
        }
    }

    public static final class SonySenserCamera {
        public static final int SONY_PFUNC_ProductInfo = 0x10;
        public static final int SONY_PFUNC_AdjustControl = 0x40;
        public static final int SONY_PFUNC_FileControl = 0xff01;
        public static final int SONY_PFUNC_MemoryDump = 0xff03;

        public final SonySenserDevice dev;

        public SonySenserCamera(SonySenserDevice dev) {
            this.dev = dev;
        }

        private byte[] sendProductInfoPacket(int category, int command, byte[] data) throws IOException {
            ByteBuffer hdr = ByteUtil.allocLe(4);
            hdr.putShort((short) category);
            hdr.putShort((short) command);
            SonySenserDevice.SenserResponse res = dev.sendSenserPacket(SONY_PFUNC_ProductInfo, ByteUtil.concat(hdr.array(), data), null);
            if (res.response != 1) {
                throw new IllegalStateException("Senser product info error " + res.response);
            }
            return res.data;
        }

        private byte[] sendAdjustControlPacket(int block, int code, byte[] data) throws IOException {
            ByteBuffer hdr = ByteUtil.allocLe(4);
            hdr.putShort((short) block);
            hdr.putShort((short) code);
            SonySenserDevice.SenserResponse res = dev.sendSenserPacket(SONY_PFUNC_AdjustControl, ByteUtil.concat(hdr.array(), data), null);
            if (res.response != 0) {
                throw new IllegalStateException("Senser adjust control error " + res.response);
            }
            return res.data;
        }

        private byte[] sendFileControlPacket(int cmd, String filename, byte[] data, OutputStream outFile) throws IOException {
            byte[] fnBytes = filename.getBytes(StandardCharsets.ISO_8859_1);
            int pad = 4 - (fnBytes.length % 4);
            byte[] paddedFn = ByteUtil.concat(fnBytes, new byte[pad]);
            ByteBuffer hdr = ByteUtil.allocLe(4);
            hdr.putShort((short) cmd);
            hdr.putShort((short) paddedFn.length);
            SonySenserDevice.SenserResponse res = dev.sendSenserPacket(SONY_PFUNC_FileControl, ByteUtil.concat(hdr.array(), paddedFn, data), outFile);
            if (res.response != 1) {
                throw new IllegalStateException("Senser file control error " + res.response);
            }
            return res.data;
        }

        private byte[] sendMemoryDumpPacket(int base, int size, byte[] data, OutputStream outFile) throws IOException {
            ByteBuffer hdr = ByteUtil.allocLe(8);
            hdr.putInt(base);
            hdr.putInt(size);
            SonySenserDevice.SenserResponse res = dev.sendSenserPacket(SONY_PFUNC_MemoryDump, ByteUtil.concat(hdr.array(), data), outFile);
            if (res.response != 0 && res.response != 1) {
                throw new IllegalStateException("Senser memory dump error " + res.response);
            }
            return res.data;
        }

        public byte[] readHasp() throws IOException {
            return sendProductInfoPacket(0, 0x001f, new byte[] { 0 });
        }

        public void readFile(String filename, OutputStream outFile) throws IOException {
            sendFileControlPacket(2, filename, new byte[0], outFile);
        }

        public void writeFile(String filename, byte[] data) throws IOException {
            sendFileControlPacket(1, filename, data, null);
        }

        public void readMemory(int base, int size, OutputStream outFile) throws IOException {
            sendMemoryDumpPacket(base, size, new byte[0], outFile);
        }

        public void setTerminalEnable(boolean enable) throws IOException {
            sendProductInfoPacket(0, 0x00f1, new byte[] { (byte) (enable ? 1 : 0) });
            try {
                sendAdjustControlPacket(0x601, 0x1f, new byte[] { (byte) (enable ? 2 : 0) });
            } catch (Exception ignored) {
            }
        }

        public byte[] readBackup(int id) throws IOException {
            return sendAdjustControlPacket(0x603, 1, ByteUtil.dump32le(id & 0xFFFFFFFFL));
        }

        public void writeBackup(int id, byte[] data) throws IOException {
            sendAdjustControlPacket(0x603, 2, ByteUtil.concat(ByteUtil.dump32le(id & 0xFFFFFFFFL), data));
        }

        public void saveBackup(int subsystem) throws IOException {
            sendAdjustControlPacket(0x603, 3, ByteUtil.dump16le(subsystem));
        }

        public void setBackupPresetData(int protectMode, byte[] data) throws IOException {
            sendAdjustControlPacket(0x603, 4, ByteUtil.concat(ByteUtil.dump32le(protectMode & 0xFFFFFFFFL), data));
        }

        public byte[] getBackupPresetData(boolean fromMemory) throws IOException {
            return sendAdjustControlPacket(0x603, 5, new byte[] { (byte) (fromMemory ? 1 : 0) });
        }

        public byte[] getBackupPresetDataStatus() throws IOException {
            return sendAdjustControlPacket(0x603, 6, new byte[0]);
        }

        public int setBackupId1(boolean value) throws IOException {
            byte[] res = sendAdjustControlPacket(0x603, 15, new byte[] { (byte) (value ? 1 : 0) });
            return res[0] & 0xFF;
        }
    }
}
