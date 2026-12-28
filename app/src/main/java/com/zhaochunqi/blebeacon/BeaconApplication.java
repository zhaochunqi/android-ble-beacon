package com.zhaochunqi.blebeacon;

import android.app.Application;
import android.util.Log;

/**
 * Resume advertising when the process is recreated after an OEM kill.
 * BeaconService persists the user's intent, so a cold process start with "running" still true
 * brings the foreground service back without waiting for a reboot or Bluetooth toggle.
 */
public class BeaconApplication extends Application {
    private static final String TAG = "BleBeacon";

    @Override
    public void onCreate() {
        super.onCreate();
        if (!BeaconService.running && BeaconService.isRunningPreference(this)) {
            try {
                BeaconService.start(this);
            } catch (Exception e) {
                // Android 12+ can refuse foreground-service start from a cold background process;
                // BootReceiver, BluetoothBroadcastReceiver and the UI remain as retry paths.
                Log.w(TAG, "cannot resume service on process start: " + e);
            }
        }
    }
}
