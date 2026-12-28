package com.zhaochunqi.blebeacon;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Restart advertising after reboot / app update, if the service was running before. */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "BleBeacon";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!BeaconService.isRunningPreference(context)) return;
        try {
            BeaconService.start(context);
        } catch (Exception e) {
            // Some vendor ROMs block foreground-service start from boot; user can open the app.
            Log.w(TAG, "cannot start service from boot: " + e);
        }
    }
}
