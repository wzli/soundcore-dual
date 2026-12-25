# Soundcore Dual

A lightweight Android quick-switcher (launcher popup + Quick Settings tile) to toggle multipoint (**Dual Connections**) devices on Soundcore headphones in one tap—without navigating through the official Soundcore app.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="260" alt="Soundcore Dual floating switcher" />
  &nbsp;&nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="260" alt="Reorder mode" />
</p>

## Features

- **Floating Quick-Switch Card:** Opens as a translucent, dimmed-backdrop card over your current app from the home-screen shortcut or the **Soundcore Dual** Quick Settings tile (unhighlighted `STATE_INACTIVE` tile with subtitle `Dual Devices`).
- **Auto-Discovery:** Finds bonded Bluetooth devices whose name contains `soundcore` or `anker` (case-insensitive) or whose cached SDP UUID starts with `0cf12d31-` or `011cf5da-`, falling back to SPP (`00001101-`) and known Soundcore service UUIDs.
- **Multi-Device Picker:** Switch between paired Bluetooth/Soundcore headphones via the **Device** button; the selected headphone MAC is persisted across launches.
- **Live Sync & Safe Toggling:** A persistent RFCOMM reader thread updates device states in real time. While a connect/disconnect handshake is in flight, rows and controls lock to prevent accidental double-taps, with a backup poll at 3 s and a 7 s timeout.
- **Persistent Custom Order:** Tap **Order** to rearrange rows with `↑` / `↓` buttons, then **Done**—order is saved per headphone MAC address.
- **System Theme Support:** Programmatically styled UI with automatic light and dark palettes matching the system night-mode setting.
- **Minimal Permissions & Zero Dependencies:** Built purely on Android framework APIs with no external runtime libraries, no internet permission, no ads, and no analytics.

## Compatibility

Works with Soundcore headphones that expose the Soundcore RFCOMM/SPP service and use the `0x0b` Dual Connections protocol (verified on **soundcore Space 2**). Models that rely exclusively on BLE GATT or a different protocol handler are not supported yet.

## Overview & Protocol Flow

Opening the app icon or tapping the Quick Settings tile launches `MainActivity` (`singleTask`, excluded from Recents). `MainActivity` delegates Bluetooth I/O to `SoundcoreClient` on a single background executor, while a daemon reader thread (`SoundcoreReader`) continuously parses incoming RFCOMM frames and notifies the UI.

`SoundcoreClient` resolves candidate service UUIDs from the paired device's SDP records (`0cf12d31-` / `011cf5da-` first, otherwise `00001101-` plus fallback UUIDs `011cf5da-0000-1000-8000-00805f9b34fb`, `0cf12d31-facb-4e8e-bd80-9ba9118dd66a`, and `00001101-0000-1000-8000-00805f9b34fb`) and tries a standard RFCOMM socket before falling back to an insecure RFCOMM socket.

```mermaid
flowchart LR
    Tile["SoundcoreTileService (Quick Settings tile)"] --> UI["MainActivity (Floating card UI)"]
    Launcher["Launcher shortcut"] --> UI
    UI <-->|"Commands and Listener"| Client["SoundcoreClient (RFCOMM / SPP)"]
    Client <-->|"0x0b RFCOMM frames"| Headphones["Soundcore Headphones (Dual Connections)"]
```

### RFCOMM Protocol Reference

All multi-byte frame lengths are little-endian unsigned 16-bit integers (`data[i+7] | (data[i+8] << 8)`), giving the total frame length including header and checksum.

- **Outgoing (TX) frame prefix:** `0x08 0xee 0x00 0x00 0x00` + `cmdGroup` + `cmdId` + `len_lo` + `len_hi` + optional payload + `checksum`
- **Incoming (RX) frame prefix:** `0x09 0xff 0x00 0x00 0x01` + `cmdGroup` + `cmdId` + `len_lo` + `len_hi` + payload + `checksum` (accepted lengths: `10`–`1024` bytes)
- **Checksum (TX):** Single trailing byte equal to `(sum of all preceding bytes in the frame) & 0xff` (`withChecksum` in [`SoundcoreClient.java`](app/src/main/java/li/wenzheng/soundcoredual/SoundcoreClient.java)). Incoming frames are validated by header prefix and length bounds; their checksum byte is not verified.

| Direction | Command / Event | Frame (`cmdGroup = 0x0b`) | Payload & Behavior |
| --- | --- | --- | --- |
| TX | Request paired device list | `08 ee 00 00 00 0b 01 0a 00 <sum>` | Length `10` bytes (`0x000a`), no payload. |
| TX | Disconnect device | `08 ee 00 00 00 0b 81 10 00 <mac[0..5]> <sum>` | Length `16` bytes (`0x0010`), 6-byte device MAC in wire order. |
| TX | Connect device | `08 ee 00 00 00 0b 82 10 00 <mac[0..5]> <sum>` | Length `16` bytes (`0x0010`), 6-byte device MAC in wire order. |
| RX | Paired device list entry | `09 ff 00 00 01 0b 01 <len_lo> <len_hi> ...` | Minimum length `52` bytes. Offsets: `9` = `total`, `10` = `idx`, `12` = `connected` (`1` = connected), `13..18` = 6-byte MAC, `19..min(frameLen-1, 51)` = null-terminated UTF-8 name (falls back to reversed colon-separated MAC if empty). Batches are emitted once `pendingBatch.size() >= total` (reset when `idx == 1` or `total` changes). |
| RX | Connection state update | `09 ff 00 00 01 0b 02 <len_lo> <len_hi> ...` | Minimum length `17` bytes. Offsets: `9` = `connected` (`1` = connected), `10..15` = 6-byte MAC. Ignores `000000000000` and updates matching entries already in `knownDevices`. |

## Permissions & Privacy

Declared in [`AndroidManifest.xml`](app/src/main/AndroidManifest.xml):

| Permission | Scope | Purpose |
| --- | --- | --- |
| `android.permission.BLUETOOTH_CONNECT` | Runtime (Android 12+) | List bonded devices and open RFCOMM sockets to the selected Soundcore headphones. |
| `android.permission.BLUETOOTH` | `maxSdkVersion="30"` | Legacy manifest declaration (not requested on `minSdk 31`+). |
| `android.permission.BLUETOOTH_ADMIN` | `maxSdkVersion="30"` | Legacy manifest declaration (not requested on `minSdk 31`+). |
| `android.permission.BIND_QUICK_SETTINGS_TILE` | Service binding on `SoundcoreTileService` | Restricts binding of the Quick Settings tile service to the Android system. |

- **Offline only:** No `INTERNET` permission is declared; all communication stays on local Bluetooth RFCOMM.
- **No tracking & no backups:** No ads, no analytics, and `android:allowBackup="false"`. Only the selected headphone MAC (`selected_headphone_mac`) and per-headphone row order (`device_order_<MAC without colons>`, or `device_order_default`) are stored locally in `SharedPreferences` (`soundcore_dual_prefs`).

## Requirements & Build

### Build Configuration

- **Android SDK:** `minSdk 31` (Android 12+), `compileSdk 35`, `targetSdk 35`
- **Application ID / Version:** `li.wenzheng.soundcoredual`, `versionName '1.0.0'` (`versionCode 1`)
- **Java:** Source/target compatibility `JavaVersion.VERSION_11` (CI builds with Temurin JDK `17`)
- **Gradle / AGP:** Gradle `8.9`, Android Gradle Plugin `8.7.3`
- **Reproducibility:** `dependenciesInfo { includeInApk = false; includeInBundle = false }`, `minifyEnabled false`, `shrinkResources false`

> **Note:** The repository includes `gradle/wrapper/gradle-wrapper.properties` (targeting Gradle `8.9`), but does not commit `gradlew`, `gradlew.bat`, or `gradle-wrapper.jar`. Use a local `gradle` installation (as CI does in [`.github/workflows/release.yml`](.github/workflows/release.yml)).

### Build APKs

```bash
# Debug APK -> app/build/outputs/apk/debug/app-debug.apk
gradle assembleDebug

# Release APK -> app/build/outputs/apk/release/app-release-unsigned.apk
gradle assembleRelease
```

On pushes to `v*` tags, [`.github/workflows/release.yml`](.github/workflows/release.yml) builds the release APK, runs `zipalign` + `apksigner` when signing secrets are configured (otherwise copies the unsigned APK), and attaches `SoundcoreDual.apk` to a GitHub Release.

### Installing an APK via ADB

```bash
adb install -r SoundcoreDual.apk
adb shell pm grant li.wenzheng.soundcoredual android.permission.BLUETOOTH_CONNECT
```

## Project Structure

| Path | Description |
| --- | --- |
| `app/src/main/AndroidManifest.xml` | Permissions, `allowBackup="false"`, `MainActivity`, and `SoundcoreTileService` declarations. |
| `app/src/main/java/li/wenzheng/soundcoredual/MainActivity.java` | Translucent floating card UI, device picker, reorder mode, pending toggle lock/timeout, and `SharedPreferences` persistence. |
| `app/src/main/java/li/wenzheng/soundcoredual/SoundcoreClient.java` | Bonded device discovery, SDP UUID resolution, RFCOMM socket connection, frame parser, and `0x0b` command builders. |
| `app/src/main/java/li/wenzheng/soundcoredual/SoundcoreTileService.java` | Unhighlighted Quick Settings tile that opens `MainActivity` and collapses the shade. |
| `app/src/main/res/` | Vector adaptive launcher icon and Quick Settings tile drawable (`ic_tile.xml`). |
| `app/build.gradle`, `build.gradle`, `settings.gradle`, `gradle.properties` | Android application and Gradle build configuration. |
| `gradle/wrapper/gradle-wrapper.properties` | Gradle `8.9` version pin (`gradlew` scripts are not checked in). |
| `.github/workflows/release.yml` | GitHub Actions workflow to build, optionally sign, and release `SoundcoreDual.apk`. |
| `fdroid-metadata.yml` | F-Droid build and metadata definition. |
| `fastlane/metadata/android/en-US/` | Store title, descriptions, changelog, icon, and phone screenshots. |

## License

[MIT License](LICENSE)
