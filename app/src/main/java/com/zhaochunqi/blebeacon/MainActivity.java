package com.zhaochunqi.blebeacon;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Dark compact control panel (d2) for the iBeacon foreground service. */
public class MainActivity extends Activity {
    private static final int REQ_PERMS = 100;
    private static final int BG = Color.parseColor("#0F172A");
    private static final int CARD = Color.parseColor("#1E293B");
    private static final int BORDER = Color.parseColor("#334155");
    private static final int ACCENT = Color.parseColor("#38BDF8");
    private static final int TEXT = Color.parseColor("#F8FAFC");
    private static final int MUTED = Color.parseColor("#94A3B8");
    private static final int DIM = Color.parseColor("#64748B");
    private static final int OK = Color.parseColor("#34D399");
    private static final int WARN = Color.parseColor("#FBBF24");

    private TextView stateText;
    private TextView subtitleText;
    private TextView batteryStatus;
    private TextView batteryHint;
    private TextView updateHint;
    private TextView nameHint;
    private TextView mfgText;
    private View statusDot;
    private Button primary;
    private Button lockButton;
    private boolean afterPermissionLockPulse = false;
    private long optimisticLockPulseUntilMs = 0L;
    private LinearLayout details;
    private TextView expandHint;

    private long pendingDownloadId = -1;
    private Uri pendingInstallUri = null;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable uiRefreshRunnable = new Runnable() {
        @Override public void run() {
            refresh();
            uiHandler.postDelayed(this, BeaconService.isLockPulseActive() ? 500 : 2000);
        }
    };

    private final BroadcastReceiver downloadReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (!DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) return;
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
            if (id != pendingDownloadId) return;
            DownloadManager dm = (DownloadManager) ctx.getSystemService(DOWNLOAD_SERVICE);
            try (Cursor c = dm.query(new DownloadManager.Query().setFilterById(id))) {
                if (c == null || !c.moveToFirst()) return;
                if (c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS)) != DownloadManager.STATUS_SUCCESSFUL) {
                    Toast.makeText(ctx, "更新包下载失败", Toast.LENGTH_SHORT).show();
                    return;
                }
                Uri uri = dm.getUriForDownloadedFile(id);
                if (uri == null) return;
                pendingDownloadId = -1;
                installPendingApk(ctx, uri);
            }
        }
    };

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("afterPermissionLockPulse", afterPermissionLockPulse);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            afterPermissionLockPulse = savedInstanceState.getBoolean("afterPermissionLockPulse", false);
        }
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(16), dp(16), dp(20));

        // App bar
        LinearLayout bar = row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, 0, 0, dp(14));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_launcher_foreground);
        icon.setBackground(card(CARD, BORDER, 10));
        icon.setPadding(dp(6), dp(6), dp(6), dp(6));
        bar.addView(icon, lp(dp(38), dp(38)));
        TextView title = label("BLE Beacon", 19, TEXT, true);
        title.setPadding(dp(12), 0, 0, 0);
        bar.addView(title);
        TextView ver = label("v" + UpdateChecker.currentVersion(this), 11, DIM, false);
        ver.setGravity(Gravity.RIGHT);
        bar.addView(ver, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(bar);

        // Status hero card
        LinearLayout hero = cardLayout(CARD, BORDER, 18);
        hero.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout statusRow = row(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        statusDot.setBackground(dot(ACCENT));
        statusRow.addView(statusDot, lp(dp(11), dp(11)));
        stateText = label("正在广播", 26, TEXT, true);
        stateText.setPadding(dp(10), 0, 0, 0);
        statusRow.addView(stateText);
        hero.addView(statusRow);
        subtitleText = label("iBeacon · 锁屏后持续运行", 12, MUTED, false);
        subtitleText.setPadding(0, dp(8), 0, dp(16));
        hero.addView(subtitleText);

        primary = new Button(this);
        primary.setTextColor(BG);
        primary.setTextSize(15);
        primary.setTypeface(Typeface.DEFAULT_BOLD);
        primary.setBackground(card(ACCENT, Color.TRANSPARENT, 12));
        primary.setOnClickListener(v -> onToggle());
        hero.addView(primary, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        lockButton = new Button(this);
        lockButton.setText("立即锁屏 Mac");
        lockButton.setTextSize(14);
        lockButton.setTextColor(TEXT);
        lockButton.setBackground(card(BORDER, Color.TRANSPARENT, 12));
        lockButton.setOnClickListener(v -> onLockNow());
        LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        lockLp.topMargin = dp(10);
        hero.addView(lockButton, lockLp);

        batteryStatus = label("", 11, MUTED, false);
        batteryStatus.setPadding(dp(4), dp(10), dp(4), 0);
        hero.addView(batteryStatus);
        root.addView(hero, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        space(root, 14);

        // rows card
        LinearLayout menuCard = cardLayout(CARD, BORDER, 18);
        menuCard.setPadding(dp(16), 0, dp(16), 0);
        nameHint = label(BeaconService.advertisedName(this) + " ›", 13, ACCENT, false);
        addRow(menuCard, label("广播名称（Mac 上显示）", 13, TEXT, false), nameHint, v -> showNameDialog());
        divider(menuCard);
        batteryHint = label("去设置 ›", 13, ACCENT, false);
        addRow(menuCard, label("电池优化白名单", 13, TEXT, false), batteryHint,
                v -> requestBatteryOptimization());
        divider(menuCard);
        updateHint = label("检查更新", 13, TEXT, false);
        addRow(menuCard, updateHint, "已是 v" + UpdateChecker.currentVersion(this) + " ›", MUTED,
                v -> UpdateChecker.checkAsync(this, true, this::onUpdateChecked));
        divider(menuCard);
        expandHint = label("展开 ›", 13, MUTED, false);
        addRow(menuCard, label("详细信息（UUID / mfgPrefix）", 13, TEXT, false), expandHint, v -> {
            int next = details.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE;
            details.setVisibility(next);
            expandHint.setText(next == View.VISIBLE ? "收起 ›" : "展开 ›");
        });
        root.addView(menuCard);
        space(root, 14);

        // details (collapsed by default)
        details = cardLayout(CARD, BORDER, 18);
        details.setPadding(dp(16), dp(14), dp(16), dp(14));
        details.setVisibility(View.GONE);
        String prefix = "4c000215" + BeaconService.BEACON_UUID.replace("-", "");
        details.addView(label("Mac 端 mfgPrefix", 11, MUTED, true));
        details.addView(mono(prefix, 11, TEXT));
        space(details, 10);
        details.addView(label("iBeacon UUID", 11, MUTED, true));
        details.addView(mono(BeaconService.BEACON_UUID, 12, TEXT));
        space(details, 10);
        details.addView(label("当前广播数据（mfg）", 11, MUTED, true));
        mfgText = mono(BeaconService.manufacturerDataHex(this), 10, TEXT);
        details.addView(mfgText);
        Button copy = new Button(this);
        copy.setText("复制 mfgPrefix");
        copy.setTextSize(12);
        copy.setBackground(card(BORDER, Color.TRANSPARENT, 10));
        copy.setTextColor(TEXT);
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("mfgPrefix", prefix));
            Toast.makeText(this, "已复制 mfgPrefix", Toast.LENGTH_SHORT).show();
        });
        details.addView(copy, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        root.addView(details);

        TextView hint = label("保持蓝牙开启并允许自启动，锁屏后广播不会中断。", 11, DIM, false);
        hint.setPadding(dp(4), dp(12), dp(4), 0);
        root.addView(hint);

        setContentView(root);
        refresh();

        IntentFilter dlFilter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        try {
            // DownloadManager broadcasts come from another process (downloads provider),
            // so the receiver must be exported to receive ACTION_DOWNLOAD_COMPLETE.
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(downloadReceiver, dlFilter, Context.RECEIVER_EXPORTED);
            else registerReceiver(downloadReceiver, dlFilter);
        } catch (Exception ignored) {}
        try {
            if (UpdateChecker.shouldAutoCheck(this)) UpdateChecker.checkAsync(this, false, this::onUpdateChecked);
        } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(downloadReceiver); } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        uiHandler.removeCallbacks(uiRefreshRunnable);
        uiHandler.postDelayed(uiRefreshRunnable, 2000);
        // Returning from the "install unknown apps" settings screen -> continue installing.
        if (pendingInstallUri != null && getPackageManager().canRequestPackageInstalls()) {
            Uri uri = pendingInstallUri;
            pendingInstallUri = null;
            installPendingApk(this, uri);
        }
        // Fallback if the download-complete broadcast was missed: poll the download status.
        if (pendingDownloadId != -1) {
            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            try (Cursor c = dm.query(new DownloadManager.Query().setFilterById(pendingDownloadId))) {
                if (c != null && c.moveToFirst()
                        && c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL) {
                    long id = pendingDownloadId;
                    pendingDownloadId = -1;
                    Uri uri = dm.getUriForDownloadedFile(id);
                    if (uri != null) installPendingApk(this, uri);
                }
            } catch (Exception ignored) {}
        }
    }

    /** Launch the system package installer, handling the "unknown sources" special access. */
    private void installPendingApk(Context ctx, Uri uri) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                pendingInstallUri = uri;
                Toast.makeText(this, "请允许「安装未知应用」后再返回", Toast.LENGTH_LONG).show();
                Intent allow = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                allow.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(allow);
                return;
            }
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(uri, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(install);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开安装界面，请到「下载」里手动安装", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onPause() {
        uiHandler.removeCallbacks(uiRefreshRunnable);
        super.onPause();
    }

    private boolean isBluetoothReady() {
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        if (bm == null || bm.getAdapter() == null || !bm.getAdapter().isEnabled()) {
            Toast.makeText(this, "蓝牙未开启", Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    private void onToggle() {
        if (BeaconService.running) {
            BeaconService.stop(this);
            BeaconService.setRunningPreference(this, false);
            new android.os.Handler().postDelayed(this::refresh, 400);
            return;
        }
        afterPermissionLockPulse = false;
        if (!ensurePermissions()) return;
        if (!isBluetoothReady()) return;
        BeaconService.start(this);
        BeaconService.setRunningPreference(this, true);
        new android.os.Handler().postDelayed(this::refresh, 800);
    }

    private void onLockNow() {
        if (BeaconService.isLockPulseActive()
                || optimisticLockPulseUntilMs > System.currentTimeMillis()) return;
        afterPermissionLockPulse = true;
        if (!ensurePermissions()) return;
        if (!isBluetoothReady()) return;
        sendLockPulse();
    }

    private void sendLockPulse() {
        // Optimistically block double taps until the service publishes its pulse deadline.
        optimisticLockPulseUntilMs = System.currentTimeMillis() + BeaconService.LOCK_PULSE_DURATION_MS;
        lockButton.setEnabled(false);
        BeaconService.startLockPulse(this);
        refresh();
        uiHandler.removeCallbacks(uiRefreshRunnable);
        uiHandler.postDelayed(uiRefreshRunnable, 500);
        Toast.makeText(this, "已发送锁屏信号", Toast.LENGTH_SHORT).show();
    }

    private boolean isIgnoringBatteryOptimizations() {
        PowerManager pm = getSystemService(PowerManager.class);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void requestBatteryOptimization() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
                Toast.makeText(this, "无法打开设置，请手动关闭电池优化", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void refresh() {
        boolean on = BeaconService.running;
        stateText.setText(on ? (BeaconService.advertising ? "正在广播" : "启动中…") : "未广播");
        statusDot.setBackground(dot(on ? ACCENT : DIM));
        primary.setText(on ? "停止广播" : "开始广播");
        String err = BeaconService.lastError;
        long pulseLeft = BeaconService.lockPulseRemainingMs();
        if (pulseLeft <= 0 && optimisticLockPulseUntilMs > System.currentTimeMillis()) {
            pulseLeft = optimisticLockPulseUntilMs - System.currentTimeMillis();
        }
        if (BeaconService.isLockPulseActive()) optimisticLockPulseUntilMs = 0L;
        boolean pulsing = pulseLeft > 0;
        if (pulsing) {
            long secs = (pulseLeft + 999L) / 1000L;
            subtitleText.setText("已发送锁屏信号，" + secs + " 秒后恢复");
        } else {
            subtitleText.setText(on
                    ? (err == null ? "iBeacon · 锁屏后持续运行" : "错误：" + err)
                    : "iBeacon · 点击开始后常驻广播");
        }
        lockButton.setEnabled(!pulsing);
        lockButton.setText(pulsing ? "锁屏信号已发送…" : "立即锁屏 Mac");
        lockButton.setTextColor(pulsing ? MUTED : TEXT);
        nameHint.setText(BeaconService.advertisedName(this) + " ›");
        if (mfgText != null) mfgText.setText(BeaconService.manufacturerDataHex(this));
        boolean exempt = isIgnoringBatteryOptimizations();
        batteryHint.setText(exempt ? "已豁免 ›" : "去设置 ›");
        batteryHint.setTextColor(exempt ? OK : WARN);
        batteryStatus.setText(exempt
                ? "电池优化：已豁免（后台运行更稳定）"
                : "电池优化：未豁免 · 可能被系统冻结");
        batteryStatus.setTextColor(exempt ? OK : WARN);
    }

    private void showNameDialog() {
        final EditText input = new EditText(this);
        input.setText(BeaconService.advertisedName(this));
        input.setSelection(input.getText().length());
        input.setHint("广播名称（最多 26 字）");
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("广播名称")
                .setMessage("留空 / 恢复默认 = 使用手机蓝牙名")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> applyAdvertisedName(input.getText().toString()))
                .setNeutralButton("恢复默认", (d, w) -> applyAdvertisedName(""))
                .setNegativeButton("取消", null)
                .show();
    }

    private void applyAdvertisedName(String name) {
        BeaconService.setAdvertisedName(this, name);
        if (BeaconService.running) BeaconService.restart(this);
        refresh();
        Toast.makeText(this, "广播名称：" + BeaconService.advertisedName(this), Toast.LENGTH_SHORT).show();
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
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("发现新版本 " + r.tag);
        b.setMessage("当前版本 v" + UpdateChecker.currentVersion(this)
                + "\n\n" + (r.notes == null ? "" : r.notes.substring(0, Math.min(r.notes.length(), 300))));
        if (r.apkUrl != null && !r.apkUrl.isEmpty()) b.setPositiveButton("下载安装", (d, w) -> startDownload(r.apkUrl));
        b.setNegativeButton("稍后", null);
        b.setNeutralButton("打开 Release 页", (d, w) -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(r.htmlUrl))); } catch (Exception ignored) {}
        });
        b.show();
    }

    private void startDownload(String apkUrl) {
        try {
            String name = apkUrl.substring(apkUrl.lastIndexOf('/') + 1);
            if (!name.endsWith(".apk")) name = "ble-beacon-update.apk";
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(apkUrl));
            req.setTitle("BLE Beacon 更新");
            req.setDescription(name);
            req.setMimeType("application/vnd.android.package-archive");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            pendingDownloadId = ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(req);
            Toast.makeText(this, "开始下载，完成后会弹出安装确认", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "下载失败，请打开 Release 页手动下载", Toast.LENGTH_SHORT).show();
        }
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
        for (int r : grantResults) if (r != PackageManager.PERMISSION_GRANTED) {
            afterPermissionLockPulse = false;
            Toast.makeText(this, "需要蓝牙与通知权限才能广播", Toast.LENGTH_SHORT).show();
            return;
        }
        if (afterPermissionLockPulse) {
            afterPermissionLockPulse = false;
            if (!isBluetoothReady()) return;
            sendLockPulse();
            return;
        }
        onToggle();
    }

    // --- UI helpers ---

    private static LinearLayout row(Context c) { return new LinearLayout(c); }

    private static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }

    private TextView label(String text, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView mono(String text, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.MONOSPACE);
        return t;
    }

    private LinearLayout cardLayout(int bg, int stroke, int radius) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(card(bg, stroke, radius));
        return l;
    }

    private GradientDrawable card(int bg, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(bg);
        d.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) d.setStroke(1, stroke);
        return d;
    }

    private GradientDrawable dot(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private void addRow(LinearLayout parent, String text, String hint, int hintColor, View.OnClickListener click) {
        addRow(parent, label(text, 13, TEXT, false), hint, hintColor, click);
    }

    private void addRow(LinearLayout parent, TextView text, String hint, int hintColor, View.OnClickListener click) {
        LinearLayout r = row(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(14), 0, dp(14));
        r.addView(text);
        TextView h = label(hint, 13, hintColor, false);
        h.setGravity(Gravity.RIGHT);
        r.addView(h, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.setOnClickListener(click);
        parent.addView(r);
    }

    private void addRow(LinearLayout parent, TextView text, TextView hint, View.OnClickListener click) {
        LinearLayout r = row(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(14), 0, dp(14));
        r.addView(text);
        hint.setGravity(Gravity.RIGHT);
        r.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.setOnClickListener(click);
        parent.addView(r);
    }

    private void divider(LinearLayout parent) {
        View v = new View(this);
        v.setBackgroundColor(BORDER);
        parent.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
    }

    private void space(LinearLayout parent, int d) {
        View v = new View(this);
        parent.addView(v, lp(1, dp(d)));
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
}
