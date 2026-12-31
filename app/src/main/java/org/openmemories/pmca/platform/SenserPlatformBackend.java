package org.openmemories.pmca.platform;

import org.openmemories.pmca.usb.SonyUsb;
import org.openmemories.pmca.util.ByteUtil;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public final class SenserPlatformBackend implements PlatformBackend,
        PlatformBackend.FileCapable,
        PlatformBackend.MemoryCapable,
        PlatformBackend.BackupCapable {

    private final SonyUsb.SonySenserCamera camera;

    public SenserPlatformBackend(SonyUsb.SonySenserCamera camera) {
        this.camera = camera;
    }

    @Override
    public void start() throws Exception {
        camera.readHasp();
    }

    @Override
    public void stop() {
        // Senser auth device is stopped by caller
    }

    @Override
    public void writeFile(String path, InputStream in) throws IOException {
        camera.writeFile(path, ByteUtil.readAll(in));
    }

    @Override
    public void readFile(String path, OutputStream out, SizeCallback sizeCb) throws IOException {
        camera.readFile(path, out);
    }

    @Override
    public void readMemory(int offset, int size, OutputStream out) throws IOException {
        camera.readMemory(offset, size, out);
    }

    @Override
    public byte[] readBackup(int id) throws IOException {
        return camera.readBackup(id);
    }

    @Override
    public void writeBackup(int id, byte[] data) throws IOException {
        camera.writeBackup(id, data);
    }

    @Override
    public void syncBackup() throws IOException {
        camera.saveBackup(0);
    }

    @Override
    public byte[] getBackupStatus() throws IOException {
        return camera.getBackupPresetDataStatus();
    }

    @Override
    public byte[] getBackupData() throws IOException {
        return camera.getBackupPresetData(true);
    }

    @Override
    public void setBackupData(byte[] data) throws IOException {
        camera.setBackupPresetData(2, data);
    }

    @Override
    public void setBackupProtection(boolean enable) throws IOException {
        camera.setBackupId1(enable);
    }
}
