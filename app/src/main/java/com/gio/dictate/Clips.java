package com.gio.dictate;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The last few things that were copied, so an older one can still be pasted. They never leave the
 * phone, and are forgotten after a day unless they are pinned.
 */
final class Clips {
    static final String PREF = "remember_copied";
    private static final int MOST = 10, MOST_PINNED = 20, LONGEST = 50000;
    private static final long DAY = 24 * 3600 * 1000L;

    final String text;
    final long at;
    final boolean pinned;

    private Clips(String text, long at, boolean pinned) {
        this.text = text;
        this.at = at;
        this.pinned = pinned;
    }

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("clips", Context.MODE_PRIVATE); }

    static boolean on(Context c) { return Prefs.sp(c).getBoolean(PREF, true); }

    /** Pinned ones first, then the newest. */
    static List<Clips> all(Context c) {
        List<Clips> pins = new ArrayList<>(), rest = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Clips k = new Clips(o.getString("text"), o.getLong("at"), o.optBoolean("pin"));
                if (k.pinned) pins.add(k);
                else if (System.currentTimeMillis() - k.at < DAY && rest.size() < MOST) rest.add(k);
            }
        } catch (Exception ignored) {
        }
        pins.addAll(rest);
        return pins;
    }

    private static void store(Context c, List<Clips> l) {
        try {
            JSONArray a = new JSONArray();
            for (Clips k : l) a.put(new JSONObject().put("text", k.text).put("at", k.at).put("pin", k.pinned));
            sp(c).edit().putString("list", a.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** Remembers what is on the clipboard now. Skips private clips, pictures and text GIOTATE put there itself. */
    static void look(Context c) {
        if (!on(c)) return;
        try {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipDescription d = cm.getPrimaryClipDescription();
            if (d == null || !d.hasMimeType("text/*") || Copied.sensitive(d)) return;
            if (d.getLabel() != null && Copied.LABEL.contentEquals(d.getLabel())) return;
            long at = Copied.time(d);
            if (at == sp(c).getLong("seen", -1)) return; // also keeps a deleted one from coming back
            ClipData clip = cm.getPrimaryClip();
            CharSequence t = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
            if (t == null) return;
            sp(c).edit().putLong("seen", at).apply();
            String s = t.toString();
            if (s.trim().isEmpty() || s.length() > LONGEST) return;
            List<Clips> l = all(c);
            boolean pinned = false;
            for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).text.equals(s)) pinned = l.remove(i).pinned;
            l.add(0, new Clips(s, at > 0 ? at : System.currentTimeMillis(), pinned));
            store(c, l);
        } catch (Throwable ignored) {
        }
    }

    /** False when there are too many pinned already. */
    static boolean pin(Context c, Clips k) {
        List<Clips> l = all(c);
        int pins = 0;
        for (Clips o : l) if (o.pinned) pins++;
        if (!k.pinned && pins >= MOST_PINNED) return false;
        for (int i = 0; i < l.size(); i++)
            // an old one that is unpinned stays around for another day
            if (l.get(i).text.equals(k.text)) l.set(i, new Clips(k.text, k.pinned ? System.currentTimeMillis() : k.at, !k.pinned));
        store(c, l);
        return true;
    }

    static void remove(Context c, Clips k) {
        List<Clips> l = all(c);
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).text.equals(k.text)) l.remove(i);
        store(c, l);
    }

    static void clear(Context c) { sp(c).edit().remove("list").apply(); }
}
