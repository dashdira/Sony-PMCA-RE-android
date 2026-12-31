package org.openmemories.pmca.apk;

public final class ApkInfo {
    public final String packageName;
    public final int versionCode;
    public final String versionName;
    public final int minSdkVersion;
    public final byte[] certificateDer;
    public final String certError;

    public ApkInfo(String packageName, int versionCode, String versionName,
                   int minSdkVersion, byte[] certificateDer, String certError) {
        this.packageName = packageName;
        this.versionCode = versionCode;
        this.versionName = versionName;
        this.minSdkVersion = minSdkVersion;
        this.certificateDer = certificateDer;
        this.certError = certError;
    }
}
