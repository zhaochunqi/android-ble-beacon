package com.zhaochunqi.blebeacon;

import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Restart advertising when Bluetooth is turned back on (ColorOS may drop the advertiser). */
public class BluetoothBroadcastReceiver extends BroadcastReceiver {
    private static final String TAG = "BleBeacon";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if ("android.bluetooth.adapter.action.LOCAL_NAME_CHANGED".equals(action)) {
            if (BeaconService.running || BeaconService.isRunningPreference(context)) {
                try {
                    BeaconService.restart(context);
                } catch (Exception e) {
                    Log.w(TAG, "cannot restart after name change: " + e);
                }
            }
            return;
        }
        if (!BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) return;
        int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
        if (state == BluetoothAdapter.STATE_OFF) {
            BeaconService.advertising = false;
            BeaconService.lastError = "Bluetooth is off";
        } else if (state == BluetoothAdapter.STATE_ON) {
            boolean wasRunning = BeaconService.running
                    || BeaconService.isRunningPreference(context);
            if (wasRunning) {
                try {
                    BeaconService.restart(context);
                } catch (Exception e) {
                    Log.w(TAG, "cannot restart after Bluetooth on: " + e);
                }
            }
        }
    }
}
