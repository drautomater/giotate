package com.gio.dictate;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Whole messages the user has saved under a short name, to type or say instead of the full text. */
final class Saved {
    private static final String PREF = "saved_messages";

    final String name, text;

    Saved(String name, String text) {
        this.name = name.trim();
        this.text = text.trim();
    }

    private static String readFrom = ""; // looked at with every letter typed, so only read again after a change
    private static List<Saved> lastRead = new ArrayList<>();

    static synchronized List<Saved> all(Context c) {
        String now = Prefs.sp(c).getString(PREF, "[]");
        if (now.equals(readFrom)) return new ArrayList<>(lastRead);
        List<Saved> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(now);
            for (int i = 0; i < a.length(); i++)
                out.add(new Saved(a.getJSONObject(i).getString("name"), a.getJSONObject(i).getString("text")));
        } catch (Exception ignored) {
        }
        readFrom = now;
        lastRead = new ArrayList<>(out);
        return out;
    }

    /** True for "pu" when a message is called "PU airport": not a typing mistake. */
    static boolean hasWord(Context c, String word) {
        for (Saved s : all(c)) for (String w : s.name.split("\\s+")) if (key(w).equals(key(word))) return true;
        return false;
    }

    /** Adds a message, or changes the one that was called old. A name is only used once. */
    static void put(Context c, String old, Saved now) {
        List<Saved> l = all(c);
        int at = l.size();
        for (int i = l.size() - 1; i >= 0; i--) {
            String k = key(l.get(i).name);
            if (k.equals(key(now.name)) || old != null && k.equals(key(old))) { l.remove(i); at = i; }
        }
        l.add(at, now);
        store(c, l);
    }

    static void remove(Context c, String name) {
        List<Saved> l = all(c);
        for (int i = l.size() - 1; i >= 0; i--) if (key(l.get(i).name).equals(key(name))) l.remove(i);
        store(c, l);
    }

    private static void store(Context c, List<Saved> l) {
        try {
            JSONArray a = new JSONArray();
            for (Saved s : l) a.put(new JSONObject().put("name", s.name).put("text", s.text));
            Prefs.sp(c).edit().putString(PREF, a.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** "Pick-up info." and "pickup info" are the same name: only letters and digits count, without accents. */
    static String key(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "")
                .replace('\u03C2', '\u03C3');
    }

    /** The saved message whose name is all that was said, or null. "Send the pickup info message" works too. */
    static Saved said(Context c, String words) {
        if (words.length() > 90) return null;
        List<Saved> all = all(c);
        if (all.isEmpty()) return null;
        String bare = words.trim().replaceAll("(?i)^(please )?(insert|send|paste|type|drop in|put in|use)\\b( (the|my|our))?", "")
                .replaceAll("(?i)[\\s,]*\\b(message|text|please)[.!]?$", "");
        String[] heard = {key(words), key(bare)};
        for (String h : heard) for (Saved s : all) if (!h.isEmpty() && h.equals(key(s.name))) return s;
        Saved best = null; // the speech model can get a letter or two wrong
        int least = 3;
        for (String h : heard) for (Saved s : all) {
            String k = key(s.name);
            int off = apart(h, k);
            if (off <= (k.length() >= 9 ? 2 : k.length() >= 6 ? 1 : 0) && off < least) { best = s; least = off; }
        }
        return best;
    }

    /** How many letters have to change to turn one into the other. */
    private static int apart(String a, String b) {
        if (Math.abs(a.length() - b.length()) > 2) return 9;
        int[] row = new int[b.length() + 1];
        for (int j = 0; j < row.length; j++) row[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int corner = row[0];
            row[0] = i;
            for (int j = 1; j < row.length; j++) {
                int d = Math.min(Math.min(row[j], row[j - 1]) + 1, corner + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                corner = row[j];
                row[j] = d;
            }
        }
        return row[b.length()];
    }

    /** A saved message whose name has just been typed, and how much of the text that name takes up. */
    static final class Typed {
        final Saved saved;
        final int length;

        Typed(Saved saved, int length) {
            this.saved = saved;
            this.length = length;
        }
    }

    static Typed typed(Context c, String before) {
        if (before.isEmpty()) return null;
        List<Saved> all = all(c);
        Typed best = null; // the longest name wins: "pickup info airport" over "airport"
        for (int i = before.length() - 1, from = Math.max(0, before.length() - 60); !all.isEmpty() && i >= from; i--) {
            char ch = before.charAt(i);
            if (ch == '\n') break;
            if (!Character.isLetterOrDigit(ch) || i > 0 && Character.isLetterOrDigit(before.charAt(i - 1))) continue;
            String k = key(before.substring(i));
            if (k.length() >= 2) for (Saved s : all) if (key(s.name).equals(k)) best = new Typed(s, before.length() - i);
        }
        return best;
    }
}
