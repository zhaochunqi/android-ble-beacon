# android-ble-beacon

A tiny Android app (Java, no third-party libraries) that makes the phone broadcast a fixed
**iBeacon** advertisement continuously, including while the screen is locked/asleep.

It exists so [ble-proximity-lock](../ble-proximity-lock) on macOS has a stable, always-on BLE
presence signal that does not depend on OEM advertising doze (OnePlus/ColorOS stops its own
vendor broadcast when the screen has been off for a while).

## What it broadcasts

- iBeacon manufacturer data (Apple company id 0x004C): `02 15` + UUID + major + minor + tx power
- UUID: `7a1c3e5f-9b2d-4c6e-8f01-23a4b5c6d7e8` (fixed, `BeaconService.BEACON_UUID`)
- major 1, minor 1, tx power -59 dBm
- So the full manufacturer data is
  `4c0002157a1c3e5f9b2d4c6e8f0123a4b5c6d7e800010001c5`
  (Mac side matcher: `mfgPrefix = 4c0002157a1c3e5f9b2d4c6e8f0123a4b5c6d7e8`)

## Build

No Gradle/AGP needed: `scripts/build.sh` uses the Android SDK build-tools directly
(aapt2 + javac + d8 + zipalign + apksigner), producing `build/ble-beacon-debug.apk`.

Requirements on the build machine:
- Android SDK at `~/Library/Android/sdk` with `build-tools/35.0.0` and `platforms/android-34`
- A JDK 17+ (`JAVA_HOME`, defaults to Android Studio's bundled JBR)

## Install

```sh
# USB debugging on, phone connected:
~/Library/Android/sdk/platform-tools/adb install -r build/ble-beacon-debug.apk
```

Or copy `build/ble-beacon-debug.apk` to the phone and open it (allow install from unknown sources).

## Use

1. Open **BLE Beacon**, tap **开始广播**, grant Bluetooth + notification permissions.
2. For reliable background advertising on ColorOS/OxygenOS:
   - 电池 → BLE Beacon → 设为「无限制」
   - 手机管家 → 权限 → 自启动 → 允许 BLE Beacon
   - 最近任务里给它上锁（后台锁定）
3. On the Mac: `proximity-lock scan 20` should show a device with
   `mfg=[4c0002157a1c3e5f9b2d4c6e8f0123a4b5c6d7e8…]`. Add it as a device in the Mac config with
   that `mfgPrefix`, `rssiThreshold: -62`, `participates: true`, and set `absentSeconds` back to 60.

## Files

```
app/src/main/AndroidManifest.xml
app/src/main/java/com/zhaochunqi/blebeacon/MainActivity.java   one-screen control panel
app/src/main/java/com/zhaochunqi/blebeacon/BeaconService.java  foreground service + advertising
app/src/main/java/com/zhaochunqi/blebeacon/BootReceiver.java   restart after reboot (if it was on)
scripts/build.sh                                               SDK-only APK build
```

## Updates & logo

- The app checks `https://api.github.com/repos/zhaochunqi/android-ble-beacon/releases/latest`
  automatically once every 24 h (and via the `检查更新` button). If a newer tag is found it shows a
  dialog with release notes and a `下载安装` button (DownloadManager + system install confirmation),
  plus `打开 Release 页`. Network errors fail silently on background checks. Requires `INTERNET`.
- Launcher icon: adaptive icon (`res/mipmap-anydpi-v26/ic_launcher.xml`) with a vector beacon glyph
  (`res/drawable/ic_launcher_foreground.xml`) on blue `#2E5BFF`.
