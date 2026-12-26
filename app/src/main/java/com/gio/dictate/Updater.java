package com.gio.dictate;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Checks a small version file and points the user to newer builds. */
final class Updater {
    /** Change these two lines if you fork the project. */
    static final String OWNER = "drautomater", REPO = "giotate";
    static final String VERSION_URL = "https://raw.githubusercontent.com/" + OWNER + "/" + REPO + "/main/version.json";
    static final String PAGE = "https://github.com/" + OWNER + "/" + REPO + "/releases/latest";
    static final String APK_URL = "https://github.com/" + OWNER + "/" + REPO + "/releases/latest/download/GIOTATE.apk";

    static final class Info {
        int code;
        String name, apk;
    }

    interface Done {
        void run(Info info, String error);
    }

    private static int installed;

    static int installedCode(Context c) {
        if (installed > 0) return installed; // an update always starts a new process
        try {
            return installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    /** Looks for a newer version on a background thread. info is null when up to date. */
    static void check(Context c, Done done) {
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(VERSION_URL).openConnection();
                h.setConnectTimeout(8000);
                h.setReadTimeout(8000);
                if (h.getResponseCode() != 200) { done.run(null, null); return; }
                JSONObject j = new JSONObject(readAll(h.getInputStream()));
                Info i = new Info();
                i.code = j.getInt("code");
                i.name = j.optString("name", "");
                i.apk = APK_URL;
                Prefs.sp(app).edit().putInt("upd_code", i.code).apply();
                done.run(i.code > installedCode(app) ? i : null, null);
            } catch (Exception e) {
                done.run(null, null); // offline or no file yet: stay quiet
            }
        }).start();
    }

    /** From the keyboard, once a day at most, so nobody has to open the app to hear about an update. */
    static void daily(Context c, Runnable found) {
        long now = System.currentTimeMillis(), last = Prefs.sp(c).getLong("upd_checked", 0);
        if (now > last && now - last < 20 * 3600000L) return;
        Prefs.sp(c).edit().putLong("upd_checked", now).apply();
        check(c, (info, error) -> { if (info != null) found.run(); });
    }

    /** True when the last check found something newer than what is installed. */
    static boolean waiting(Context c) {
        return Prefs.sp(c).getInt("upd_code", 0) > installedCode(c);
    }

    /** Opens the new version in the browser. Android's own installer does the rest, so GIOTATE
     *  never downloads or installs apps itself. */
    static void open(Context c, Info info) {
        c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(PAGE))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private static String readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        in.close();
        return new String(o.toByteArray(), "UTF-8");
    }

    private Updater() {}
}
