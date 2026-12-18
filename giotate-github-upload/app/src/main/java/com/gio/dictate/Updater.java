package com.gio.dictate;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Checks a small version file and installs newer builds. Android still asks for one tap. */
final class Updater {
    /** Change these two lines if you fork the project. */
    static final String OWNER = "drautomater", REPO = "giotate";
    static final String VERSION_URL = "https://raw.githubusercontent.com/" + OWNER + "/" + REPO + "/main/version.json";
    static final String APK_URL = "https://github.com/" + OWNER + "/" + REPO + "/releases/latest/download/GIOTATE.apk";

    static final class Info {
        int code;
        String name, apk;
    }

    interface Done {
        void run(Info info, String error);
    }

    static int installedCode(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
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
                done.run(i.code > installedCode(app) ? i : null, null);
            } catch (Exception e) {
                done.run(null, null); // offline or no file yet: stay quiet
            }
        }).start();
    }

    /** True if Android must first be told to allow installs from GIOTATE. */
    static boolean needsInstallPermission(Context c) {
        if (Build.VERSION.SDK_INT < 26) return false;
        try {
            Object ok = android.content.pm.PackageManager.class.getMethod("canRequestPackageInstalls")
                    .invoke(c.getPackageManager());
            return Boolean.FALSE.equals(ok);
        } catch (Throwable t) {
            return false;
        }
    }

    static void openInstallPermission(Context c) {
        c.startActivity(new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES",
                Uri.parse("package:" + c.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** Downloads and hands the APK to Android's installer. Runs on a background thread. */
    static void install(Context c, Info info, Done done) {
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(info.apk).openConnection();
                h.setConnectTimeout(10000);
                h.setReadTimeout(30000);
                if (h.getResponseCode() != 200) throw new Exception("Download failed (" + h.getResponseCode() + ")");
                PackageInstaller pi = app.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams p =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                int id = pi.createSession(p);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    try (InputStream in = h.getInputStream(); OutputStream out = s.openWrite("giotate", 0, -1)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        s.fsync(out);
                    }
                    Intent cb = new Intent(app, InstallReceiver.class).setPackage(app.getPackageName());
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 31 ? 0x02000000 : 0);
                    IntentSender sender = PendingIntent.getBroadcast(app, id, cb, flags).getIntentSender();
                    s.commit(sender);
                }
                done.run(info, null);
            } catch (Exception e) {
                done.run(null, e.getMessage() == null ? "Update failed" : e.getMessage());
            }
        }).start();
    }

    private static String readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        in.close();
        return new String(o.toByteArray(), "UTF-8");
    }

    /** Receives the installer's result and shows Android's confirm screen. */
    public static final class InstallReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        }
    }

    private Updater() {}
}
