package org.openmemories.pmca.platform;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

public interface PlatformBackend extends AutoCloseable {
    void start() throws Exception;
    void stop() throws Exception;

    @Override
    default void close() {
        try {
            stop();
        } catch (Exception ignored) {
        }
    }

    interface SizeCallback {
        void onSize(int size);
    }

    interface FileCapable {
        void writeFile(String path, InputStream in) throws IOException;
        void readFile(String path, OutputStream out, SizeCallback sizeCb) throws IOException;
    }

    interface MemoryCapable {
        void readMemory(int offset, int size, OutputStream out) throws IOException;
    }

    interface BootloaderCapable {
        List<byte[]> readBootloader() throws IOException;
    }

    interface AndroidCapable {
        String mountAndroidData() throws IOException;
        void unmountAndroidData(boolean commitBackup) throws IOException;
    }

    interface BackupCapable {
        byte[] readBackup(int id) throws IOException;
        void writeBackup(int id, byte[] data) throws IOException;
        void syncBackup() throws IOException;
        byte[] getBackupStatus() throws IOException;
        byte[] getBackupData() throws IOException;
        void setBackupData(byte[] data) throws IOException;
        void setBackupProtection(boolean enable) throws IOException;
    }

    interface ShellCapable {
        void runCommandLine(String command, OutputStream out) throws IOException;
    }
}
