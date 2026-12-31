package org.openmemories.pmca.platform;

import org.openmemories.pmca.usb.SonyUsb;
import org.openmemories.pmca.usb.UsbExceptions;
import org.openmemories.pmca.util.ByteUtil;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class UsbPlatformBackend implements PlatformBackend,
        PlatformBackend.FileCapable,
        PlatformBackend.MemoryCapable,
        PlatformBackend.BootloaderCapable,
        PlatformBackend.AndroidCapable,
        PlatformBackend.BackupCapable {

    private static final int USB_FEATURE_SHELL = 0x23;
    private static final int USB_RESULT_ERROR_PROTECTION = -2;

    private final UsbSequenceTransfer transfer;

    public UsbPlatformBackend(SonyUsb.SonyUpdaterDevice dev) {
        this.transfer = new UsbSequenceTransfer(dev, USB_FEATURE_SHELL);
    }

    private int req(String cmd, byte[] data) {
        ByteBuffer buf = ByteUtil.allocLe(4 + 0xfff8);
        buf.put(ByteUtil.ljustZero(cmd.getBytes(StandardCharsets.ISO_8859_1), 4));
        buf.put(ByteUtil.ljustZero(data, 0xfff8));
        byte[] resp = transfer.send(buf.array(), 4);
        int result = ByteUtil.i32le(resp, 0);
        if (result < 0) {
            if (result == USB_RESULT_ERROR_PROTECTION) {
                throw new IllegalStateException("Protection enabled");
            }
            throw new IllegalStateException("Updater shell error: " + result);
        }
        return result;
    }

    @Override
    public void start() throws Exception {
        for (int i = 0; i < 10; i++) {
            try {
                req("TEST", new byte[0]);
                return;
            } catch (UsbExceptions.InvalidCommandException | UsbExceptions.UnknownMscException ignored) {
                Thread.sleep(500);
            }
        }
        throw new IllegalStateException("Shell not connected");
    }

    @Override
    public void stop() {
        req("EXIT", new byte[0]);
    }

    @Override
    public void writeFile(String path, InputStream in) throws IOException {
        req("PUSH", path.getBytes(StandardCharsets.ISO_8859_1));
        transfer.writeStream(in);
    }

    @Override
    public void readFile(String path, OutputStream out, SizeCallback sizeCb) throws IOException {
        int size = req("PULL", path.getBytes(StandardCharsets.ISO_8859_1));
        if (sizeCb != null) {
            sizeCb.onSize(size);
        }
        transfer.readStream(out);
    }

    @Override
    public void readMemory(int offset, int size, OutputStream out) throws IOException {
        ByteBuffer b = ByteUtil.allocLe(8);
        b.putInt(offset);
        b.putInt(size);
        req("RMEM", b.array());
        transfer.readStream(out);
    }

    @Override
    public List<byte[]> readBootloader() throws IOException {
        int count = req("BLDR", new byte[0]);
        List<byte[]> parts = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            transfer.readStream(bos);
            parts.add(bos.toByteArray());
        }
        return parts;
    }

    @Override
    public byte[] readBackup(int id) {
        int size = req("BKRD", ByteUtil.dump32le(id & 0xFFFFFFFFL));
        return transfer.send(new byte[0], size);
    }

    @Override
    public void writeBackup(int id, byte[] data) {
        ByteBuffer b = ByteUtil.allocLe(8 + 0xfff4);
        b.putInt(id);
        b.putInt(data.length);
        b.put(ByteUtil.ljustZero(data, 0xfff4));
        req("BKWR", b.array());
    }

    @Override
    public void syncBackup() {
        req("BKSY", new byte[0]);
    }

    @Override
    public byte[] getBackupStatus() {
        int size = req("BKST", new byte[0]);
        return transfer.send(new byte[0], size);
    }

    @Override
    public byte[] getBackupData() throws IOException {
        req("BKDA", new byte[0]);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        transfer.readStream(bos);
        return bos.toByteArray();
    }

    @Override
    public void setBackupData(byte[] data) throws IOException {
        req("BKDW", ByteUtil.dump32le(data.length));
        transfer.writeStream(new ByteArrayInputStream(data));
    }

    @Override
    public void setBackupProtection(boolean enable) {
        req("BKPR", ByteUtil.dump32le(enable ? 1 : 0));
    }

    @Override
    public String mountAndroidData() {
        int size = req("AMNT", new byte[0]);
        return new String(transfer.send(new byte[0], size), StandardCharsets.ISO_8859_1);
    }

    @Override
    public void unmountAndroidData(boolean commitBackup) {
        req("AUMT", ByteUtil.dump32le(commitBackup ? 1 : 0));
    }
}
