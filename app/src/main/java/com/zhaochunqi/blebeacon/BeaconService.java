package com.zhaochunqi.blebeacon;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.UUID;

/**
 * Foreground service that continuously advertises an iBeacon.
 * BLE advertising is done by the Bluetooth chip, so it keeps working while the screen is
 * locked/asleep as long as this process lives (keep the app exempt from battery optimization).
 */
public class BeaconService extends Service {
    private static final String TAG = "BleBeacon";
    private static final String CHANNEL_ID = "beacon";
    private static final int NOTIFICATION_ID = 42;

    static final String ACTION_START = "com.zhaochunqi.blebeacon.START";
    static final String ACTION_STOP = "com.zhaochunqi.blebeacon.STOP";
    static final String ACTION_RESTART = "com.zhaochunqi.blebeacon.RESTART";

    // Fixed iBeacon identity. The Mac side matches manufacturer data prefix
    // "4c000215" + this UUID (32 hex chars, no dashes).
    static final String BEACON_UUID = "7a1c3e5f-9b2d-4c6e-8f01-23a4b5c6d7e8";
    static final int MAJOR = 1;
    static final int MINOR = 1;
    static final int TX_POWER = -59; // dBm at 1 m, written as a signed byte into the payload

    static volatile boolean running = false;
    static volatile boolean advertising = false;
    static volatile String lastError = null;

    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback callback;
    private final android.os.Handler retryHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable retryRunnable = new Runnable() {
        @Override public void run() {
            if (running && !advertising) startAdvertising();
            if (running) retryHandler.postDelayed(this, 5000);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }

        startInForeground();
        running = true;
        if (ACTION_RESTART.equals(action) || !advertising) {
            stopAdvertising();
            startAdvertising();
        }
        retryHandler.removeCallbacks(retryRunnable);
        retryHandler.postDelayed(retryRunnable, 5000);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        retryHandler.removeCallbacks(retryRunnable);
        stopAdvertising();
        running = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // --- notification ---

    private void createChannel() {
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "BLE beacon", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Keeps the iBeacon advertisement running");
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, BeaconService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("BLE beacon advertising")
                .setContentText("UUID " + BEACON_UUID)
                .setContentIntent(pi)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build())
                .build();
    }

    private void startInForeground() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    // --- advertising ---

    private void startAdvertising() {
        lastError = null;
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            fail("Bluetooth is off");
            return;
        }
        if (!adapter.isMultipleAdvertisementSupported()) {
            fail("BLE advertising not supported by this device");
            return;
        }
        advertiser = adapter.getBluetoothLeAdvertiser();
        if (advertiser == null) {
            fail("cannot get BluetoothLeAdvertiser");
            return;
        }

        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(false)
                .setTimeout(0)
                .build();

        AdvertiseData data = new AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addManufacturerData(0x004C, iBeaconPayload())
                .build();

        callback = new AdvertiseCallback() {
            @Override
            public void onStartSuccess(AdvertiseSettings s) {
                advertising = true;
                lastError = null;
                Log.i(TAG, "advertising started, uuid=" + BEACON_UUID);
            }

            @Override
            public void onStartFailure(int errorCode) {
                advertising = false;
                fail("advertise failed: code " + errorCode);
            }
        };
        advertiser.startAdvertising(settings, data, callback);
    }

    private void stopAdvertising() {
        if (advertiser != null && callback != null) {
            try {
                advertiser.stopAdvertising(callback);
            } catch (Exception ignored) {
            }
        }
        callback = null;
        advertiser = null;
        advertising = false;
    }

    /** iBeacon manufacturer data: 02 15 + UUID(16) + major(2) + minor(2) + tx power(1). */
    private static byte[] iBeaconPayload() {
        UUID u = UUID.fromString(BEACON_UUID);
        ByteBuffer b = ByteBuffer.allocate(23);
        b.put((byte) 0x02);
        b.put((byte) 0x15);
        b.putLong(u.getMostSignificantBits());
        b.putLong(u.getLeastSignificantBits());
        b.putShort((short) MAJOR);
        b.putShort((short) MINOR);
        b.put((byte) TX_POWER);
        return b.array();
    }

    private void fail(String msg) {
        lastError = msg;
        Log.w(TAG, msg);
    }

    private void shutdown() {
        stopAdvertising();
        running = false;
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        stopSelf();
    }

    static void start(Context ctx) {
        Intent i = new Intent(ctx, BeaconService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    static void restart(Context ctx) {
        Intent i = new Intent(ctx, BeaconService.class).setAction(ACTION_RESTART);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    static void stop(Context ctx) {
        ctx.startService(new Intent(ctx, BeaconService.class).setAction(ACTION_STOP));
    }
}
