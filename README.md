# Sony PMCA for Android

A standalone Android app that brings **Sony-PMCA-RE** to your phone over **USB OTG**, styled with **Material 3** (including Material You Dynamic Color on Android 12–14+).

## Built APK

- Output: `android/build/SonyPMCA.apk`
- Package: `org.openmemories.pmca` (`minSdk 26`, `targetSdk 35`)
- Signed with APK Signature Scheme v2 & v3 (debug key generated at `android/debug.keystore`)

## Features

- **Camera**: Auto-detects connected Sony cameras (`0x054c`) over USB OTG, requests Android USB permission, reads model/product code/serial/firmware/lens/GPS/MAC info.
- **Apps**:
  - Browse and install apps directly from `ma1co/OpenMemories-AppList` (e.g., *OpenMemories: Tweak*).
  - Or pick a local `.apk` file (parses `AndroidManifest.xml` & signing cert, warns if `minSdk > 10`).
  - Includes a built-in pure-Java **TLS 1.0/1.1/1.2 server** (`MiniTlsServer`) with the bundled `localtest.me.pem` cert so legacy Android 2.3.7 Sony cameras can handshake over USB without modern Android TLS 1.0 restrictions.
- **Tweaks**:
  - Supports **Updater Mode** (with all 121 bundled camera `.hdr` headers and `fdat` payloads) and **Service (Senser) Mode** (with full SHA-1 faulty / SHA-256 authentication).
  - Toggle switches to disable video/4K recording limits, unlock all languages, enable PAL/NTSC selector, and enable USB app installer.
  - Patches `Backup.bin` safely (temporarily unlocks read-only attributes, updates checksum, verifies write-back, restores attributes).
- **Tools & Log**:
  - Flash `.dat` firmware files (FDAT chunk validation + safety confirmation dialog).
  - Update GPS assist data (`assistme.dat`) online or from a local file.
  - Convert `APK → SPK` and `SPK → APK`, inspect `Backup.bin` files, and copy/clear the live activity console.

## Build from CLI

```bash
./android/build-apk.sh
```

Requires Android SDK (`platforms/android-35` and `build-tools/35.0.0`) and JDK 11+.
The project also includes Gradle files (`settings.gradle`, `build.gradle`, `app/build.gradle`) with zero external AAR dependencies if you prefer opening `android/` in Android Studio.

## Notes

- Connect your camera via a USB OTG cable/adapter with **USB Connection** set to **Mass Storage** or **MTP**.
- When switching modes (e.g., Mass Storage → App Install or Updater mode), Android may prompt once more for USB permission on the re-enumerated device ID.
