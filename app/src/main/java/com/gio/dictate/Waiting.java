package com.gio.dictate;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Recordings made while there was no internet. They stay on this phone, each as a sound file with a
 * small note next to it, and are deleted as soon as they have been typed up.
 */
final class Waiting {
    private static final int MOST = 20;
    private static final long MOST_BYTES = 60L << 20; // about half an hour of talking

    static final class Item {
        final long at; // when it was recorded, which is also its name
        final Ask ask;
        final String pkg;

        Item(long at, Ask ask, String pkg) {
            this.at = at;
            this.ask = ask;
            this.pkg = pkg;
        }
    }

    private static int count = -1; // so the keyboard need not look on disk each time

    private static File folder(Context c) { return new File(c.getFilesDir(), "waiting"); }
    private static File sound(Context c, long at) { return new File(folder(c), at + ".pcm"); }
    private static File note(Context c, long at) { return new File(folder(c), at + ".json"); }

    /** Saves a recording. Null when there is no room, so it has to be kept some other way. */
    static synchronized Item keep(Context c, byte[] pcm, Ask ask, String pkg) {
        File dir = folder(c);
        if (!dir.isDirectory() && !dir.mkdirs()) return null;
        long bytes = pcm.length, at = System.currentTimeMillis();
        for (Item i : all(c)) bytes += sound(c, i.at).length();
        if (count >= MOST || bytes > MOST_BYTES) return null;
        while (note(c, at).exists()) at++;
        try {
            write(sound(c, at), pcm);
            // the note comes last: without it the recording does not count
            write(note(c, at), new JSONObject().put("kind", ask.kind).put("about", ask.about).put("copied", ask.at)
                    .put("flip", ask.flip).put("pkg", pkg).toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            sound(c, at).delete();
            note(c, at).delete();
            return null;
        }
        count++;
        return new Item(at, ask, pkg);
    }

    /** Oldest first. */
    static synchronized List<Item> all(Context c) {
        List<Item> out = new ArrayList<>();
        String[] names = folder(c).list();
        if (names == null) names = new String[0];
        Arrays.sort(names);
        for (String n : names) {
            if (!n.endsWith(".json")) continue;
            try {
                long at = Long.parseLong(n.substring(0, n.length() - 5));
                if (!sound(c, at).exists()) throw new IOException();
                JSONObject o = new JSONObject(new String(read(note(c, at)), StandardCharsets.UTF_8));
                Ask ask = new Ask(o.getInt("kind"), o.getString("about"), o.getLong("copied")).flipped(o.getBoolean("flip"));
                out.add(new Item(at, ask, o.getString("pkg")));
            } catch (Exception e) {
                new File(folder(c), n).delete(); // half a file, left by a phone that went flat
            }
        }
        count = out.size();
        return out;
    }

    static synchronized int count(Context c) {
        return count >= 0 ? count : all(c).size();
    }

    static byte[] sound(Context c, Item i) throws IOException {
        return read(sound(c, i.at));
    }

    static synchronized void delete(Context c, Item i) {
        note(c, i.at).delete();
        sound(c, i.at).delete();
        all(c);
    }

    static synchronized void deleteAll(Context c) {
        File[] files = folder(c).listFiles();
        if (files != null) for (File f : files) f.delete();
        count = 0;
    }

    /** No signal, or one too weak to get through. Groq saying no is something else. */
    static boolean noSignal(Throwable e) {
        return e instanceof java.net.UnknownHostException || e instanceof java.net.SocketException
                || e instanceof java.net.SocketTimeoutException || e instanceof java.net.ProtocolException
                || e instanceof javax.net.ssl.SSLException || e instanceof java.io.EOFException;
    }

    private static void write(File f, byte[] data) throws IOException {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(data);
        }
    }

    private static byte[] read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream((int) f.length());
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }

    private Waiting() {}
}
