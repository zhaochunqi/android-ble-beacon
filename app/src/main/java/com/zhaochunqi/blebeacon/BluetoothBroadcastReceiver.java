package com.zhaochunqi.blebeacon;

import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restart advertising when Bluetooth is turned back on (ColorOS may drop the advertiser). */
public class BluetoothBroadcastReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) return;
        int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
        if (state == BluetoothAdapter.STATE_OFF) {
            BeaconService.advertising = false;
        } else if (state == BluetoothAdapter.STATE_ON) {
            boolean wasRunning = BeaconService.running
                    || context.getSharedPreferences("beacon", Context.MODE_PRIVATE).getBoolean("running", false);
            if (wasRunning) {
                BeaconService.restart(context);
            }
        }
    }
}
