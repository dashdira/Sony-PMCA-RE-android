package org.openmemories.pmca.platform;

import org.openmemories.pmca.util.ByteUtil;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TweakInterface {
    public static final class TweakItem {
        public final String id;
        public final String description;
        public final boolean enabled;
        public final String valueText;

        public TweakItem(String id, String description, boolean enabled, String valueText) {
            this.id = id;
            this.description = description;
            this.enabled = enabled;
            this.valueText = valueText;
        }
    }

    public abstract static class BaseTweak {
        public boolean available() {
            try {
                enabled();
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        public abstract boolean enabled() throws IOException;
        public abstract void setEnabled(boolean enabled) throws IOException;

        public String strValue() throws IOException {
            return enabled() ? "Enabled" : "Disabled";
        }
    }

    public abstract static class BackupTweak extends BaseTweak {
        protected final BackupInterface backup;
        private final String name;
        private final boolean checkValue;

        protected BackupTweak(BackupInterface backup, String name, boolean checkValue) {
            this.backup = backup;
            this.name = name;
            this.checkValue = checkValue;
        }

        protected byte[] read() throws IOException {
            return backup.readProp(name);
        }

        @Override
        public boolean available() {
            try {
                byte[] data = read();
                if (checkValue) {
                    return Arrays.equals(data, onValue()) || Arrays.equals(data, offValue());
                }
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @Override
        public boolean enabled() throws IOException {
            return Arrays.equals(read(), onValue());
        }

        @Override
        public void setEnabled(boolean enabled) throws IOException {
            backup.writeProp(name, enabled ? onValue() : offValue());
        }

        protected abstract byte[] offValue() throws IOException;
        protected abstract byte[] onValue() throws IOException;
    }

    public static final class BooleanBackupTweak extends BackupTweak {
        public BooleanBackupTweak(BackupInterface backup, String name) {
            super(backup, name, true);
        }

        @Override
        protected byte[] offValue() {
            return new byte[] { 0x00 };
        }

        @Override
        protected byte[] onValue() {
            return new byte[] { 0x01 };
        }
    }

    public static final class RecLimitTweak extends BackupTweak {
        public RecLimitTweak(BackupInterface backup) {
            super(backup, "recLimit", false);
        }

        @Override
        protected byte[] offValue() {
            return new byte[] { 0, 29, 50 };
        }

        @Override
        protected byte[] onValue() {
            return new byte[] { 13, 1, 0 };
        }

        @Override
        public String strValue() throws IOException {
            byte[] d = read();
            return String.format("%dh %02dm %02ds", d[0] & 0xFF, d[1] & 0xFF, d[2] & 0xFF);
        }
    }

    public static final class RecLimit4kTweak extends BackupTweak {
        public RecLimit4kTweak(BackupInterface backup) {
            super(backup, "recLimit4k", false);
        }

        @Override
        protected byte[] offValue() {
            return ByteUtil.dump16le(5 * 60);
        }

        @Override
        protected byte[] onValue() {
            return ByteUtil.dump16le(0x7fff);
        }

        @Override
        public String strValue() throws IOException {
            int limit = ByteUtil.u16le(read(), 0);
            int hours = limit / 3600;
            int minutes = (limit - hours * 3600) / 60;
            int seconds = limit % 60;
            return String.format("%dh %02dm %02ds", hours, minutes, seconds);
        }
    }

    public static final class LanguageTweak extends BackupTweak {
        private static final int LANG_ENABLED = 1;
        private static final int LANG_DISABLED = 2;

        public LanguageTweak(BackupInterface backup) {
            super(backup, "language", false);
        }

        @Override
        public boolean available() {
            try {
                byte[] val = read();
                for (byte b : val) {
                    int v = b & 0xFF;
                    if (v != LANG_ENABLED && v != LANG_DISABLED) {
                        return false;
                    }
                }
                offValue();
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        private byte[] getLangs(String region) {
            int[] arr = backup.getDefaultLanguages(region);
            byte[] out = new byte[arr.length];
            for (int i = 0; i < arr.length; i++) {
                out[i] = (byte) (arr[i] != 0 ? LANG_ENABLED : LANG_DISABLED);
            }
            return out;
        }

        @Override
        protected byte[] offValue() throws IOException {
            String region = backup.getRegion();
            int idx = region.indexOf('_');
            if (idx < 0) throw new IllegalArgumentException("Invalid region format: " + region);
            return getLangs(region.substring(idx + 1));
        }

        @Override
        protected byte[] onValue() {
            return getLangs("ALLLANG");
        }

        @Override
        public String strValue() throws IOException {
            byte[] val = read();
            int active = 0;
            for (byte b : val) {
                if ((b & 0xFF) == LANG_ENABLED) active++;
            }
            return active + " / " + val.length + " languages activated";
        }
    }

    private static final class Entry {
        final String desc;
        final BaseTweak tweak;

        Entry(String desc, BaseTweak tweak) {
            this.desc = desc;
            this.tweak = tweak;
        }
    }

    private final PlatformBackend backend;
    private BackupPatchDataInterface backupPatch;
    private final Map<String, Entry> tweaks = new LinkedHashMap<>();

    public TweakInterface(PlatformBackend backend) {
        this.backend = backend;
        if (!(backend instanceof PlatformBackend.BackupCapable)) {
            return;
        }
        try {
            this.backupPatch = new BackupPatchDataInterface((PlatformBackend.BackupCapable) backend);
        } catch (Exception e) {
            this.backupPatch = null;
            return;
        }
        BackupInterface backup = new BackupInterface(this.backupPatch);
        tweaks.put("recLimit", new Entry("Disable video recording limit", new RecLimitTweak(backup)));
        tweaks.put("recLimit4k", new Entry("Disable 4K video recording limit", new RecLimit4kTweak(backup)));
        tweaks.put("language", new Entry("Unlock all languages", new LanguageTweak(backup)));
        tweaks.put("palNtscSelector", new Entry("Enable PAL / NTSC selector & warning", new BooleanBackupTweak(backup, "palNtscSelector")));
        tweaks.put("usbAppInstaller", new Entry("Enable USB app installer", new BooleanBackupTweak(backup, "usbAppInstaller")));
    }

    public List<TweakItem> getTweaks() {
        List<TweakItem> list = new ArrayList<>();
        for (Map.Entry<String, Entry> e : tweaks.entrySet()) {
            BaseTweak t = e.getValue().tweak;
            if (t.available()) {
                try {
                    list.add(new TweakItem(e.getKey(), e.getValue().desc, t.enabled(), t.strValue()));
                } catch (Exception ignored) {
                }
            }
        }
        return list;
    }

    public void setEnabled(String id, boolean enabled) throws IOException {
        Entry entry = tweaks.get(id);
        if (entry != null) {
            entry.tweak.setEnabled(enabled);
        }
    }

    public void apply() throws IOException {
        if (backupPatch != null && backend instanceof PlatformBackend.BackupCapable) {
            BackupPatchDataInterface patch = new BackupPatchDataInterface((PlatformBackend.BackupCapable) backend);
            patch.setPatch(backupPatch.getPatch());
            patch.setProtection(true);
            patch.apply();
        }
    }
}
