package com.zhaochunqi.blebeacon;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;

/** Restart advertising after reboot / app update, if the service was running before. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        boolean wasRunning = context.getSharedPreferences("beacon", Context.MODE_PRIVATE).getBoolean("running", false);
        if (!wasRunning) return;
        try {
            BeaconService.start(context);
        } catch (Exception ignored) {
            // Some vendor ROMs block foreground-service start from boot; user can open the app.
        }
    }
}
