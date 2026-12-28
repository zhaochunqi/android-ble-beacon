package com.zhaochunqi.blebeacon;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.zhaochunqi.blebeacon.UpdateChecker;

/** One-screen control panel: start/stop the iBeacon advertisement. */
public class MainActivity extends Activity {
    private static final int REQ_PERMS = 100;

    private TextView status;
    private TextView detail;
    private Button toggle;
    private long pendingDownloadId = -1;
    private final BroadcastReceiver downloadReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (!DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) return;
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
            if (id != pendingDownloadId) return;
            DownloadManager dm = (DownloadManager) ctx.getSystemService(DOWNLOAD_SERVICE);
            DownloadManager.Query q = new DownloadManager.Query().setFilterById(id);
            try (Cursor c = dm.query(q)) {
                if (c == null || !c.moveToFirst()) return;
                int status = c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS));
                if (status != DownloadManager.STATUS_SUCCESSFUL) {
                    Toast.makeText(ctx, "更新包下载失败", Toast.LENGTH_SHORT).show();
                    return;
                }
                Uri uri = dm.getUriForDownloadedFile(id);
                if (uri == null) return;
                Intent install = new Intent(Intent.ACTION_VIEW);
                install.setDataAndType(uri, "application/vnd.android.package-archive");
                install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(install);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(32), dp(24), dp(24));

        TextView title = new TextView(this);
        title.setText("BLE Beacon");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(18);
        status.setPadding(0, dp(20), 0, dp(4));
        root.addView(status);

        detail = new TextView(this);
        detail.setTextSize(13);
        detail.setPadding(0, 0, 0, dp(16));
        root.addView(detail);

        toggle = new Button(this);
        toggle.setTextSize(18);
        toggle.setOnClickListener(v -> onToggle());
        root.addView(toggle, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        TextView uuid = new TextView(this);
        uuid.setText("iBeacon UUID\n" + BeaconService.BEACON_UUID);
        uuid.setTypeface(Typeface.MONOSPACE);
        uuid.setTextSize(13);
        uuid.setPadding(0, dp(24), 0, dp(4));
        root.addView(uuid);

        TextView mac = new TextView(this);
        mac.setText("Mac 端 mfgPrefix:\n4c000215" + BeaconService.BEACON_UUID.replace("-", ""));
        mac.setTypeface(Typeface.MONOSPACE);
        mac.setTextSize(12);
        mac.setPadding(0, dp(8), 0, dp(16));
        root.addView(mac);

        TextView hint = new TextView(this);
        hint.setText("要让锁屏后继续广播：\n" +
                "1. 在系统设置里把本应用设为「电池无限制」（不省电）\n" +
                "2. 允许自启动 / 后台运行（ColorOS: 手机管家 → 权限 → 自启动）\n" +
                "3. 保持蓝牙开启（不要开飞行模式）");
        hint.setTextSize(13);
        hint.setPadding(0, dp(8), 0, dp(16));
        root.addView(hint);

        Button battery = new Button(this);
        battery.setText("打开电池优化设置");
        battery.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(this, "无法打开设置", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(battery);

        Button checkUpdate = new Button(this);
        checkUpdate.setText("检查更新");
        checkUpdate.setOnClickListener(v -> UpdateChecker.checkAsync(this, true, this::onUpdateChecked));
        root.addView(checkUpdate);

        setContentView(root);
        IntentFilter dlFilter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(downloadReceiver, dlFilter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(downloadReceiver, dlFilter);
            }
        } catch (Exception ignored) {
            // Download notifications are best-effort; never crash the app.
        }
        try {
            if (UpdateChecker.shouldAutoCheck(this)) {
                UpdateChecker.checkAsync(this, false, this::onUpdateChecked);
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(downloadReceiver); } catch (Exception ignored) {}
        super.onDestroy();
    }

    private void onUpdateChecked(UpdateChecker.Result r) {
        if (r == null) {
            Toast.makeText(this, "检查更新失败（网络不可用）", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!r.newer) {
            Toast.makeText(this, "已是最新版本 " + UpdateChecker.currentVersion(this), Toast.LENGTH_SHORT).show();
            return;
        }
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        b.setTitle("发现新版本 " + r.tag);
        b.setMessage("当前版本 v" + UpdateChecker.currentVersion(this)
                + "\n\n" + (r.notes == null ? "" : r.notes.substring(0, Math.min(r.notes.length(), 300))));
        if (r.apkUrl != null && !r.apkUrl.isEmpty()) {
            b.setPositiveButton("下载安装", (d, w) -> startDownload(r.apkUrl));
        }
        b.setNegativeButton("稍后", null);
        b.setNeutralButton("打开 Release 页", (d, w) -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(r.htmlUrl))); }
            catch (Exception ignored) {}
        });
        b.show();
    }

    private void startDownload(String apkUrl) {
        try {
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(apkUrl));
            req.setTitle("BLE Beacon 更新");
            req.setDescription(apkUrl.substring(apkUrl.lastIndexOf('/') + 1));
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            pendingDownloadId = dm.enqueue(req);
            Toast.makeText(this, "开始下载，完成后请确认安装", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "下载失败，请打开 Release 页手动下载", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void onToggle() {
        if (BeaconService.running) {
            BeaconService.stop(this);
            getSharedPreferences("beacon", MODE_PRIVATE).edit().putBoolean("running", false).apply();
            new android.os.Handler().postDelayed(this::refresh, 400);
            return;
        }
        if (!ensurePermissions()) return;
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(this, "蓝牙未开启", Toast.LENGTH_SHORT).show();
            return;
        }
        BeaconService.start(this);
        getSharedPreferences("beacon", MODE_PRIVATE).edit().putBoolean("running", true).apply();
        new android.os.Handler().postDelayed(this::refresh, 800);
    }

    private void refresh() {
        boolean on = BeaconService.running;
        status.setText(on ? (BeaconService.advertising ? "● 正在广播" : "◐ 启动中…") : "○ 未广播");
        toggle.setText(on ? "停止广播" : "开始广播");
        String err = BeaconService.lastError;
        detail.setText(on
                ? (err == null ? "锁屏/息屏后广播会继续（屏幕熄灭不影响蓝牙芯片广播）" : "错误：" + err)
                : "点击开始：广播一个固定 UUID 的 iBeacon");
    }

    private boolean ensurePermissions() {
        if (Build.VERSION.SDK_INT < 31) return true;
        java.util.List<String> need = new java.util.ArrayList<>();
        for (String p : new String[]{Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT}) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (need.isEmpty()) return true;
        requestPermissions(need.toArray(new String[0]), REQ_PERMS);
        return false;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMS) return;
        boolean all = true;
        for (int r : grantResults) if (r != PackageManager.PERMISSION_GRANTED) all = false;
        if (all) {
            onToggle();
        } else {
            Toast.makeText(this, "需要蓝牙与通知权限才能广播", Toast.LENGTH_SHORT).show();
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
