package com.zhaochunqi.blebeacon;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.Executors;

/** Checks GitHub Releases for a newer version. Never throws to the caller UI thread. */
public final class UpdateChecker {
    private static final String API = "https://api.github.com/repos/zhaochunqi/android-ble-beacon/releases/latest";
    private static final long CHECK_INTERVAL_MS = 24L * 3600 * 1000;

    public static final class Result {
        public String tag;
        public String htmlUrl;
        public String apkUrl;
        public String notes;
        public boolean newer;
    }

    public interface Callback {
        void onResult(Result result); // null on failure
    }

    private UpdateChecker() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("beacon", Context.MODE_PRIVATE);
    }

    public static boolean shouldAutoCheck(Context c) {
        long last = prefs(c).getLong("lastUpdateCheckMs", 0);
        return System.currentTimeMillis() - last > CHECK_INTERVAL_MS;
    }

    public static void markChecked(Context c) {
        prefs(c).edit().putLong("lastUpdateCheckMs", System.currentTimeMillis()).apply();
    }

    public static String currentVersion(Context c) {
        try {
            PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return p.versionName == null ? "" : p.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /** Compare dotted version strings, ignoring a leading 'v'. 1 > 0 on error/empty. */
    public static int compareVersions(String a, String b) {
        String[] x = stripV(a).split("\\.");
        String[] y = stripV(b).split("\\.");
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xi = i < x.length ? parseInt(x[i]) : 0;
            int yi = i < y.length ? parseInt(y[i]) : 0;
            if (xi != yi) return xi > yi ? 1 : -1;
        }
        return 0;
    }

    private static String stripV(String s) {
        if (s == null) return "";
        s = s.trim();
        return s.startsWith("v") || s.startsWith("V") ? s.substring(1) : s;
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }

    public static void checkAsync(final Context context, final boolean manual, final Callback cb) {
        if (!manual) markChecked(context);
        final java.util.concurrent.ExecutorService ex = Executors.newSingleThreadExecutor();
        ex.execute(() -> {
            Result r = null;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(API).openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("User-Agent", "ble-beacon-android");
                if (conn.getResponseCode() != 200) throw new IllegalStateException("HTTP " + conn.getResponseCode());
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line).append('\n');
                }
                JSONObject o = new JSONObject(sb.toString());
                r = new Result();
                r.tag = o.optString("tag_name", "");
                r.htmlUrl = o.optString("html_url", "https://github.com/zhaochunqi/android-ble-beacon/releases");
                r.notes = o.optString("body", "");
                JSONArray assets = o.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a == null) continue;
                        String name = a.optString("name", "");
                        if (name.endsWith(".apk")) {
                            r.apkUrl = a.optString("browser_download_url", "");
                            break;
                        }
                    }
                }
                r.newer = !r.tag.isEmpty() && compareVersions(r.tag, currentVersion(context)) > 0;
            } catch (Exception ignored) {
                r = null;
            } finally {
                if (conn != null) conn.disconnect();
            }
            final Result out = r;
            new Handler(Looper.getMainLooper()).post(() -> cb.onResult(out));
            ex.shutdown();
        });
    }
}
