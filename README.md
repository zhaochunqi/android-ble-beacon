# android-ble-beacon

A tiny Android app (Java, no third-party libraries) that makes the phone broadcast a fixed
**iBeacon** advertisement continuously, including while the screen is locked/asleep.

It exists so [ble-proximity-lock](../ble-proximity-lock) on macOS has a stable, always-on BLE
presence signal that does not depend on OEM advertising doze (OnePlus/ColorOS stops its own
vendor broadcast when the screen has been off for a while).

## What it broadcasts

- iBeacon manufacturer data (Apple company id 0x004C): `02 15` + UUID + major + minor + tx power
- UUID: `7a1c3e5f-9b2d-4c6e-8f01-23a4b5c6d7e8` (fixed, `BeaconService.BEACON_UUID`)
- major 1, tx power -59 dBm (`0xC5`)
- minor encodes the signal (the phone only has "lock Mac now"; it never forces "unlocked"):
  - `1` → auto（按距离，default/backward compatible）
  - `3` → lock pulse（点击「立即锁屏 Mac」后广播 10 秒，然后恢复 `1`）
  - any other value, including reserved `2` → treated as auto by the Mac side
- So the full manufacturer data is `4c000215` + UUID + `0001` + minor + `c5`, where minor is:
  - auto (default): `4c0002157a1c3e5f9b2d4c6e8f0123a4b5c6d7e800010001c5`
  - lock pulse (10 s): `4c0002157a1c3e5f9b2d4c6e8f0123a4b5c6d7e800010003c5`
  (Mac side matcher prefix stays `4c0002157a1c3e5f9b2d4c6e8f0123a4b5c6d7e8`)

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
   Tap **立即锁屏 Mac** to send a one-shot lock pulse: the iBeacon minor switches to `3`
   immediately for 30 seconds at the same MEDIUM TX power as normal auto mode (so RSSI measured
   during calibration is not distorted), the screen shows a countdown ("已发送锁屏信号，N 秒后恢复"),
   then advertising returns to minor `1` (auto). If broadcasting was stopped, the pulse only advertises minor `3` for those 30 seconds
   and then returns to the stopped state (it does not start permanent broadcasting).
2. Tap **电池优化白名单** in the app to request the battery-optimization exemption directly
   (or fall back to the system settings list). The status line under the main button shows whether
   the exemption is currently granted. On ColorOS/OxygenOS also:
   - 电池 → BLE Beacon → 设为「无限制」
   - 手机管家 → 权限 → 自启动 → 允许 BLE Beacon
   - 最近任务里给它上锁（后台锁定）
3. On the Mac: `proximity-lock scan 20` should show a device with
   `mfg=[4c0002157a1c3e5f9b2d4c6e8f0123a4b5c6d7e8…]`. Add it as a device in the Mac config with
   that `mfgPrefix`, `rssiThreshold: -62`, `participates: true`, and set `absentSeconds` back to 60.

## Reliability

`BeaconService` is a foreground service (`connectedDevice` type) that advertises with
`ADVERTISE_MODE_LOW_LATENCY` and `setTimeout(0)`. A 10 s watchdog checks
`BluetoothLeAdvertiser.isAdvertising()` and restarts advertising if the Bluetooth stack or OEM
power manager silently dropped it while the process was still alive; a 5 s retry handles failed
starts. The user's running state is persisted in SharedPreferences (`beacon` / `running`) by the
service itself, and `BeaconApplication`, `BootReceiver` and `BluetoothBroadcastReceiver` resume
advertising on process start, reboot, app update and Bluetooth toggle. No `PARTIAL_WAKE_LOCK` is
held: BLE advertising is controller-level and a CPU wakelock does not stop OEM freezing.

## Files

```
app/src/main/AndroidManifest.xml
app/src/main/java/com/zhaochunqi/blebeacon/MainActivity.java   one-screen control panel (d2)
app/src/main/java/com/zhaochunqi/blebeacon/BeaconService.java  foreground service + advertising + watchdog
app/src/main/java/com/zhaochunqi/blebeacon/BeaconApplication.java  resume on process start
app/src/main/java/com/zhaochunqi/blebeacon/BootReceiver.java   restart after reboot (if it was on)
app/src/main/java/com/zhaochunqi/blebeacon/BluetoothBroadcastReceiver.java  restart on Bluetooth on
app/src/main/java/com/zhaochunqi/blebeacon/UpdateChecker.java  GitHub Releases auto-update
scripts/build.sh                                               SDK-only APK build
```

## Updates & logo

- The app checks `https://api.github.com/repos/zhaochunqi/android-ble-beacon/releases/latest`
  automatically once every 24 h (and via the `检查更新` button). If a newer tag is found it shows a
  dialog with release notes and a `下载安装` button (DownloadManager + system install confirmation),
  plus `打开 Release 页`. Network errors fail silently on background checks. Requires `INTERNET`.
- Launcher icon: adaptive icon (`res/mipmap-anydpi-v26/ic_launcher.xml`) with a vector beacon glyph
  (`res/drawable/ic_launcher_foreground.xml`) on blue `#2E5BFF`.
