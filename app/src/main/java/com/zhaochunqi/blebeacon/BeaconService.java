package com.zhaochunqi.blebeacon;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.os.Build;
import android.provider.Settings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.AdvertisingSet;
import android.bluetooth.le.AdvertisingSetCallback;
import android.bluetooth.le.AdvertisingSetParameters;
import android.os.ParcelUuid;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.UUID;

/**
 * Foreground service that continuously advertises an iBeacon.
 *
 * BLE advertising is done by the Bluetooth controller, so it keeps working while the screen is
 * locked/asleep as long as this process lives and the advertiser was not dropped by the Bluetooth
 * stack or the OEM power manager. The 10 s watchdog verifies the controller state with
 * BluetoothLeAdvertiser.isAdvertising() and restarts advertising if it silently disappeared.
 */
public class BeaconService extends Service {
    private static final String TAG = "BleBeacon";
    private static final String CHANNEL_ID = "beacon";
    private static final int NOTIFICATION_ID = 42;
    private static final long RETRY_INTERVAL_MS = 5000L;
    private static final long WATCHDOG_INTERVAL_MS = 10000L;
    private static final long START_PENDING_MS = 3000L;
    private static final long BT_OFF_LOG_INTERVAL_MS = 60000L;

    static final String PREFS_NAME = "beacon";
    static final String PREF_RUNNING = "running";
    static final String PREF_NAME = "broadcast_name";

    static final String ACTION_START = "com.zhaochunqi.blebeacon.START";
    static final String ACTION_STOP = "com.zhaochunqi.blebeacon.STOP";
    static final String ACTION_RESTART = "com.zhaochunqi.blebeacon.RESTART";

    // Fixed iBeacon identity. The Mac side matches manufacturer data prefix
    // "4c000215" + this UUID (32 hex chars, no dashes).
    static final String BEACON_UUID = "7a1c3e5f-9b2d-4c6e-8f01-23a4b5c6d7e8";
    static final int MAJOR = 1;
    static final int MINOR = 1;
    static final int TX_POWER = -59; // dBm at 1 m, written as a signed byte into the payload
    // Service-data UUID carrying the advertised name in the scan response. setIncludeDeviceName()
    // always sends the system Bluetooth name, so a custom name has to travel as data instead.
    static final UUID NAME_SERVICE_UUID = UUID.fromString("0000bea1-0000-1000-8000-00805f9b34fb");

    static volatile boolean running = false;
    static volatile boolean advertising = false;
    static volatile String lastError = null;
    static volatile long lastWatchdogRecoveryMs = 0L;

    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback callback;
    private AdvertisingSet currentSet;
    private AdvertisingSetCallback setCallback;
    private long lastStartAttemptMs = 0L;
    private long lastBtOffLogMs = 0L;
    private int watchdogTicks = 0;
    private String lastAdvertisedName = "";
    private final Handler monitorHandler = new Handler(Looper.getMainLooper());

    private final Runnable retryRunnable = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (!advertising && !startPending()) startAdvertising();
            monitorHandler.postDelayed(this, RETRY_INTERVAL_MS);
        }
    };

    private final Runnable watchdogRunnable = new Runnable() {
        @Override public void run() {
            if (!running) return;
            checkAdvertising();
            monitorHandler.postDelayed(this, WATCHDOG_INTERVAL_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        // A recreated service (or one started by a receiver before its intent arrives)
        // must resume advertising if the user's persisted intent is still "running".
        if (isRunningPreference(this)) {
            running = true;
            try {
                startInForeground();
            } catch (Exception e) {
                fail("foreground start failed: " + e);
            }
            startAdvertising();
            startMonitors();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // START_STICKY restarts deliver a null intent; treat it as START.
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }

        setRunningPreference(this, true);
        running = true;
        try {
            startInForeground();
        } catch (Exception e) {
            fail("foreground start failed: " + e);
        }
        if (ACTION_RESTART.equals(action) || (!advertising && !startPending())) {
            stopAdvertising();
            startAdvertising();
        }
        startMonitors();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopMonitors();
        stopAdvertising();
        running = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    static boolean isRunningPreference(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(PREF_RUNNING, false);
    }

    static void setRunningPreference(Context ctx, boolean value) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(PREF_RUNNING, value).apply();
    }

    private boolean startPending() {
        return lastStartAttemptMs != 0L && System.currentTimeMillis() - lastStartAttemptMs < START_PENDING_MS;
    }

    private void startMonitors() {
        monitorHandler.removeCallbacks(retryRunnable);
        monitorHandler.removeCallbacks(watchdogRunnable);
        monitorHandler.postDelayed(retryRunnable, RETRY_INTERVAL_MS);
        monitorHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS);
    }

    private void stopMonitors() {
        monitorHandler.removeCallbacks(retryRunnable);
        monitorHandler.removeCallbacks(watchdogRunnable);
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
                .setSmallIcon(com.zhaochunqi.blebeacon.R.drawable.ic_launcher_foreground)
                .setContentTitle("BLE Beacon")
                .setContentText("iBeacon 正在广播 · 锁屏后继续")
                .setContentIntent(pi)
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE)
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

    // --- advertising + watchdog ---

    /** Verify the controller is actually advertising, not just that onStartSuccess once fired. */
    private void checkAdvertising() {
        BluetoothAdapter adapter = bluetoothAdapter();
        if (adapter == null || !isBluetoothEnabled(adapter)) {
            advertising = false;
            lastError = "Bluetooth is off";
            long now = System.currentTimeMillis();
            if (now - lastBtOffLogMs >= BT_OFF_LOG_INTERVAL_MS) {
                lastBtOffLogMs = now;
                Log.w(TAG, "watchdog: Bluetooth off, waiting for STATE_ON");
            }
            return;
        }
        // BluetoothLeAdvertiser.isAdvertising() is @hide in the public SDK (verified against
        // android-34/android-37 android.jar); call it reflectively and degrade gracefully.
        // Phone Bluetooth name (or in-app broadcast name) changed? Restart so the scan
        // response carries the new name (the controller caches it at startAdvertising time).
        if (advertising) {
            String want = advertisedName(this);
            if (!want.equals(lastAdvertisedName)) {
                Log.i(TAG, "name changed: " + lastAdvertisedName + " -> " + want + ", restarting");
                watchdogTicks = 0;
                stopAdvertising();
                startAdvertising();
                return;
            }
        }
        Boolean stackAdvertising = queryControllerAdvertising();
        if (advertising && currentSet != null) {
            // AdvertisingSet path: hidden isAdvertising() may not cover sets, so refresh the
            // advertisement every ~30 s to recover from silent stack/OEM stops.
            watchdogTicks++;
            if (watchdogTicks >= 3) {
                watchdogTicks = 0;
                Log.w(TAG, "watchdog: periodic refresh (advertising set)");
                lastWatchdogRecoveryMs = System.currentTimeMillis();
                stopAdvertising();
                startAdvertising();
            }
            return;
        }
        if (advertising && (stackAdvertising == null || stackAdvertising)) {
            watchdogTicks++;
            if (stackAdvertising == null && watchdogTicks >= 2) {
                // No controller-state query available: refresh advertising every ~20 s so a
                // silent stack/OEM stop cannot last longer than the Mac's 30 s absence timeout.
                watchdogTicks = 0;
                Log.w(TAG, "watchdog: isAdvertising() unavailable, periodic refresh");
                lastWatchdogRecoveryMs = System.currentTimeMillis();
                stopAdvertising();
                startAdvertising();
            }
            return;
        }
        watchdogTicks = 0;
        if (!advertising && startPending()) return; // start callback still in flight

        Log.w(TAG, "watchdog: advertising inactive (callback=" + advertising
                + ", isAdvertising=" + stackAdvertising + "), restarting");
        lastWatchdogRecoveryMs = System.currentTimeMillis();
        stopAdvertising();
        startAdvertising();
    }

    /** null when the hidden API is unavailable or blocked by hidden-API enforcement. */
    private Boolean queryControllerAdvertising() {
        if (advertiser == null) return Boolean.FALSE;
        try {
            java.lang.reflect.Method m = BluetoothLeAdvertiser.class.getDeclaredMethod("isAdvertising");
            Object result = m.invoke(advertiser);
            return result instanceof Boolean ? (Boolean) result : null;
        } catch (NoSuchMethodException e) {
            return null;
        } catch (Exception e) {
            Log.d(TAG, "isAdvertising() reflection unavailable: " + e);
            return null;
        }
    }

    private BluetoothAdapter bluetoothAdapter() {
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        return bm != null ? bm.getAdapter() : null;
    }

    private boolean isBluetoothEnabled(BluetoothAdapter adapter) {
        try {
            return adapter.isEnabled();
        } catch (SecurityException e) {
            Log.w(TAG, "Bluetooth permission denied: " + e.getMessage());
            return false;
        }
    }

    /** Phone's own Bluetooth name (Settings > Bluetooth name), falling back to adapter/model. */
    static String defaultDeviceName(Context ctx) {
        String n = null;
        // The adapter's own name is what the user edits as "Bluetooth name"; prefer it.
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter a = bm != null ? bm.getAdapter() : null;
            if (a != null) n = a.getName();
        } catch (Exception ignored) { }
        if (n == null || n.trim().isEmpty()) {
            try {
                n = Settings.Global.getString(ctx.getContentResolver(), Settings.Global.DEVICE_NAME);
            } catch (Exception ignored) { }
        }
        if (n == null || n.trim().isEmpty()) n = Build.MODEL;
        if (n == null) n = "Android";
        return n.trim();
    }

    static String customName(Context ctx) {
        String n = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(PREF_NAME, "");
        return n == null ? "" : n.trim();
    }

    static void setAdvertisedName(Context ctx, String name) {
        String v = name == null ? "" : name.trim();
        if (v.length() > 26) v = v.substring(0, 26);
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(PREF_NAME, v).apply();
    }

    /** Name actually sent in the BLE scan response: user override, else the phone's name. */
    static String advertisedName(Context ctx) {
        String c = customName(ctx);
        return c.isEmpty() ? defaultDeviceName(ctx) : c;
    }

    private void startAdvertising() {
        lastError = null;
        lastStartAttemptMs = System.currentTimeMillis();
        advertising = false;
        try {
            BluetoothAdapter adapter = bluetoothAdapter();
            if (adapter == null || !isBluetoothEnabled(adapter)) {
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

            final String name = advertisedName(this);
            AdvertiseData data = new AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .setIncludeTxPowerLevel(false)
                    .addManufacturerData(0x004C, iBeaconPayload())
                    .build();

            // The iBeacon manufacturer data fills the 31-byte legacy packet, so the custom name
            // travels as service data 0xBEA1. Try three paths in order:
            //  1) extended advertising: iBeacon + name in one >31-byte packet (no scan response)
            //  2) legacy advertising + scan response carrying the name
            //  3) legacy iBeacon only (guarantees the lock signal even if name is unavailable)
            if (Build.VERSION.SDK_INT >= 26 && adapter.isLeExtendedAdvertisingSupported()) {
                AdvertiseData all = new AdvertiseData.Builder()
                        .setIncludeDeviceName(false)
                        .setIncludeTxPowerLevel(false)
                        .addManufacturerData(0x004C, iBeaconPayload())
                        .addServiceData(new ParcelUuid(NAME_SERVICE_UUID), truncateUtf8(name, 27))
                        .build();
                AdvertisingSetParameters ext = new AdvertisingSetParameters.Builder()
                        .setLegacyMode(false)
                        .setConnectable(false)
                        .setScannable(false)
                        .setInterval(AdvertisingSetParameters.INTERVAL_MIN)
                        .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MEDIUM)
                        .build();
                if (startSetAdvertising(ext, all, null, name, 2)) return;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                startLegacySet(name);
                return;
            }
            startLegacyAdvertising(false);
        } catch (SecurityException e) {
            fail("Bluetooth permission denied: " + e.getMessage());
        } catch (Exception e) {
            fail("startAdvertising error: " + e);
        }
    }

    private void cleanupSet() {
        setCallback = null;
        currentSet = null;
    }

    private void startLegacySet(String name) {
        AdvertiseData data = new AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addManufacturerData(0x004C, iBeaconPayload())
                .build();
        AdvertisingSetParameters legacy = new AdvertisingSetParameters.Builder()
                .setLegacyMode(true)
                .setConnectable(false)
                .setScannable(true)
                .setInterval(AdvertisingSetParameters.INTERVAL_MIN)
                .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MEDIUM)
                .build();
        AdvertiseData scanResponse = new AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceData(new ParcelUuid(NAME_SERVICE_UUID), truncateUtf8(name, 27))
                .build();
        if (!startSetAdvertising(legacy, data, scanResponse, name, 1)) {
            startLegacyAdvertising(false);
        }
    }

    /** Returns true if the start request was submitted; false if the API rejected it. */
    private boolean startSetAdvertising(AdvertisingSetParameters params, AdvertiseData adv,
                                        AdvertiseData scanResponse, final String name, final int mode) {
        try {
            setCallback = new AdvertisingSetCallback() {
                @Override
                public void onAdvertisingSetStarted(AdvertisingSet set, int txPower, int status) {
                    if (status == AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                        currentSet = set;
                        advertising = true;
                        lastAdvertisedName = name;
                        lastStartAttemptMs = 0L;
                        lastError = null;
                        Log.i(TAG, "advertising started (mode=" + mode + "), uuid=" + BEACON_UUID + ", name=" + name);
                    } else {
                        advertising = false;
                        lastStartAttemptMs = 0L;
                        Log.w(TAG, "advertise set failed mode=" + mode + " status=" + status);
                        cleanupSet();
                        if (mode == 2) {
                            startLegacySet(name);
                        } else {
                            startLegacyAdvertising(false);
                        }
                    }
                }

                @Override
                public void onAdvertisingSetStopped(AdvertisingSet set) {
                    if (currentSet == set) currentSet = null;
                }
            };
            advertiser.startAdvertisingSet(params, adv, scanResponse, null, null, setCallback);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "startAdvertisingSet failed mode=" + mode + ": " + e);
            cleanupSet();
            return false;
        }
    }

    /** Legacy single-packet advertising (no scan response). Name only if it fits. */
    private void startLegacyAdvertising(boolean includeName) {
        try {
            AdvertiseSettings settings = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                    .setConnectable(false)
                    .setTimeout(0)
                    .build();
            final boolean withName = includeName;
            AdvertiseData data = new AdvertiseData.Builder()
                    .setIncludeDeviceName(withName)
                    .setIncludeTxPowerLevel(false)
                    .addManufacturerData(0x004C, iBeaconPayload())
                    .build();
            callback = new AdvertiseCallback() {
                @Override
                public void onStartSuccess(AdvertiseSettings s) {
                    advertising = true;
                    lastAdvertisedName = advertisedName(BeaconService.this);
                    lastStartAttemptMs = 0L;
                    lastError = null;
                    Log.i(TAG, "advertising started (legacy), uuid=" + BEACON_UUID + ", name=" + (withName ? advertisedName(BeaconService.this) : "(off)"));
                }

                @Override
                public void onStartFailure(int errorCode) {
                    advertising = false;
                    lastStartAttemptMs = 0L;
                    if (withName && errorCode == AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE) {
                        Log.w(TAG, "advertise with name too large (code " + errorCode + "), retrying without name");
                        startLegacyAdvertising(false);
                        return;
                    }
                    fail("advertise failed: code " + errorCode);
                }
            };
            advertiser.startAdvertising(settings, data, callback);
        } catch (Exception e) {
            fail("startLegacyAdvertising error: " + e);
        }
    }

    private void stopAdvertising() {
        if (advertiser != null) {
            if (setCallback != null) {
                try {
                    advertiser.stopAdvertisingSet(setCallback);
                } catch (Exception ignored) {
                }
            }
            if (callback != null) {
                try {
                    advertiser.stopAdvertising(callback);
                } catch (Exception ignored) {
                }
            }
        }
        callback = null;
        setCallback = null;
        currentSet = null;
        advertiser = null;
        advertising = false;
    }

    /** UTF-8 bytes capped at maxBytes without splitting a multi-byte character. */
    private static byte[] truncateUtf8(String s, int maxBytes) {
        byte[] all = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (all.length <= maxBytes) return all;
        int end = maxBytes;
        // Back off continuation bytes (10xxxxxx) so the cut lands on a character boundary.
        while (end > 0 && (all[end] & 0xC0) == 0x80) end--;
        return java.util.Arrays.copyOf(all, end);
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
        // Persist the STOP first so process-start / boot receivers do not resurrect the service.
        setRunningPreference(this, false);
        stopMonitors();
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
