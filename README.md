# Soundcore Dual

A lightweight Android quick-switcher (launcher popup + Quick Settings tile) to toggle multipoint (**Dual Connections**) devices on Soundcore headphones in one tap—without navigating through the official Soundcore app.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="260" alt="Soundcore Dual floating switcher" />
  &nbsp;&nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="260" alt="Reorder mode" />
</p>

## Features
- **Floating Quick-Switch Card:** Opens directly over your current app from a home-screen shortcut or Quick Settings tile (`Soundcore Dual`).
- **Auto-Discovery:** Automatically finds bonded Soundcore/Anker headphones and inspects their Bluetooth SDP UUIDs (`0cf12d31-...` / `011cf5da-...` / SPP fallback).
- **Multi-Device Picker:** Switch between multiple paired Soundcore headphones via the **Device** button.
- **Live Sync & Safe Toggling:** Continuous RFCOMM listener updates states in real time and locks the pending row while a Bluetooth handshake is underway.
- **Persistent Custom Order:** Tap **Order** to rearrange rows with `↑` / `↓` buttons—saved per headphone MAC address.
- **Minimal Permissions:** Only requests `BLUETOOTH_CONNECT`. No internet permission, no ads, no analytics.

## Compatibility
Works with Soundcore headphones that expose the Soundcore RFCOMM/SPP service and use the `0x0b` Dual Connections protocol (verified on **soundcore Space 2**). Models that rely exclusively on BLE GATT or a different protocol handler are not supported yet.

## Building
### Standard Android Gradle (CI / F-Droid)
```bash
gradle assembleRelease
```

### Installing an APK via ADB
```bash
adb install -r SoundcoreDual.apk
adb shell pm grant li.wenzheng.soundcoredual android.permission.BLUETOOTH_CONNECT
```

## License
[MIT](LICENSE)
