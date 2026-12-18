package com.gio.dictate;

import android.content.Context;

import java.io.PrintWriter;
import java.io.StringWriter;

/** Saves the last crash so it can be read inside the app instead of needing a PC. */
final class Crash {
    static final String LAST = "last_crash";
    private static boolean installed;

    static synchronized void install(Context ctx) {
        if (installed) return;
        installed = true;
        final Context app = ctx.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                Prefs.sp(app).edit().putString(LAST, trace(e)).commit();
            } catch (Throwable ignored) {
            }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    static String trace(Throwable e) {
        StringWriter w = new StringWriter();
        e.printStackTrace(new PrintWriter(w));
        String s = "Android " + android.os.Build.VERSION.RELEASE + " (SDK "
                + android.os.Build.VERSION.SDK_INT + "), " + android.os.Build.MANUFACTURER + " "
                + android.os.Build.MODEL + "\n" + w;
        return s.length() > 6000 ? s.substring(0, 6000) : s;
    }

    private Crash() {}
}
