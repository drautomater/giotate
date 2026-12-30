package com.gio.dictate;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    /** This is the "public" edition. Other builds start listening by themselves unless told not to. */
    static final String EDITION = "public";
    private static final boolean PRIVATE = !"public".equals(EDITION);

    static final String KEY = "groq_key";
    static final String POLISH = "polish";
    static final String STYLE = "style";
    static final String VOCAB = "vocab";
    static final String STT_MODEL = "stt_model";
    static final String LLM_MODEL = "llm_model";
    static final String LANG = "lang";
    static final String AUTO_LISTEN = "auto_listen";
    static final String AUTO_RETURN = "auto_return_v2";
    static final String AUTO_STOP = "auto_stop";
    static final String LIVE = "live_words";
    static final String APP_TONE = "app_tone";
    static final String REPLY = "smart_reply";
    static final String AUTO_FIX = "auto_fix";
    static final String NUMBERS = "number_row";
    static final String SPLIT = "split_keys";
    static final String PAUSE_MUSIC = "pause_music";
    static final String HEIGHT = "keys_height", WIDTH = "keys_width"; // in percent of the usual size
    static final int MIN_HEIGHT = 80, MAX_HEIGHT = 140, MIN_WIDTH = 60, MAX_WIDTH = 100;
    static final String HOLD = "hold_ms";
    static final int DEF_HOLD = 260, MIN_HOLD = 120, MAX_HOLD = 600;
    static final String SWIPE = "swipe_typing";
    static final String GREEK = "greek";
    static final String LETTERS_FIRST = "letters_first";
    static final String TRANSLATE = "translate";
    static final String SNIPPETS = "snippets";
    /** Finished dictations that had nowhere to go, waiting for the user to insert them. */
    private static final String PENDING = "pending_list", PENDING_AT = "pending_at";
    static final String HISTORY = "history";
    /** Kept empty in the public source. Every user pastes their own free Groq key. */
    static final String BUILT_IN_KEY = "";
    static final String DEF_SNIPPETS = "";
    static final String DEF_VOCAB = "";
    static final String DEF_STT = "whisper-large-v3";
    static final String DEF_LLM = "openai/gpt-oss-20b";

    /** v1.4: move people on the old default (turbo) to the more accurate full model. */
    static void migrate(Context c) {
        SharedPreferences s = sp(c);
        String one = s.getString("pending", ""); // until v1.19 only one text could wait
        if (!one.isEmpty()) { s.edit().remove("pending").apply(); park(c, one); }
        if (!s.getBoolean("mig14", false)) {
            SharedPreferences.Editor e = s.edit().putBoolean("mig14", true);
            if ("whisper-large-v3-turbo".equals(s.getString(STT_MODEL, "").trim())) e.remove(STT_MODEL);
            e.apply();
        }
        if (!s.getBoolean("mig24", false)) s.edit().putBoolean("mig24", true).remove(LIVE).apply(); // see live()
        // v1.17: private builds listen on switching in again. 1.15 and 1.16 stored "off" by themselves.
        String done = "mig17_" + EDITION;
        if (PRIVATE && !s.getBoolean(done, false)) {
            SharedPreferences.Editor e = s.edit().putBoolean(done, true).remove(AUTO_LISTEN);
            if ("own".equals(EDITION)) e.remove(LIVE);
            e.apply();
        }
    }

    /** Start listening by itself after switching to this keyboard. */
    static boolean autoListen(Context c) {
        return sp(c).getBoolean(AUTO_LISTEN, PRIVATE);
    }

    /** Greek letters, Greek suggestions and Greek speech next to English. */
    static boolean greek(Context c) {
        return sp(c).getBoolean(GREEK, "own".equals(EDITION));
    }

    /** What the speech model is told to expect. */
    static String speech(Context c) {
        String lang = sp(c).getString(LANG, "en").trim();
        return greek(c) && (lang.equals("en") || lang.equals("el")) ? Groq.TWO : lang;
    }

    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("gio", Context.MODE_PRIVATE);
    }

    static String get(Context c, String k, String def) {
        String v = sp(c).getString(k, def);
        return v == null || v.trim().isEmpty() ? def : v.trim();
    }

    /** Adds a word or phrase to the front of the dictionary. Returns false if already there. */
    static boolean addWord(Context c, String word) {
        String cur = sp(c).getString(VOCAB, DEF_VOCAB);
        for (String w : cur.split(",")) if (w.trim().equalsIgnoreCase(word)) return false;
        sp(c).edit().putString(VOCAB, cur.trim().isEmpty() ? word : word + ", " + cur.trim()).apply();
        return true;
    }

    /** Applies "heard = write" lines to the text, ignoring case. */
    static String applySnippets(Context c, String text) {
        String raw = sp(c).getString(SNIPPETS, DEF_SNIPPETS);
        for (String line : raw.split("\n")) {
            int i = line.indexOf('=');
            if (i <= 0) continue;
            String from = line.substring(0, i).trim(), to = line.substring(i + 1).trim();
            if (from.isEmpty() || to.isEmpty()) continue;
            try {
                text = java.util.regex.Pattern.compile("(?iu)(?<![\\p{L}\\p{N}_])" + java.util.regex.Pattern.quote(from)
                        + "(?![\\p{L}\\p{N}_])").matcher(text).replaceAll(java.util.regex.Matcher.quoteReplacement(to));
            } catch (Exception ignored) {
            }
        }
        return text;
    }

    /** Keeps what Groq said about today's allowance, for the settings screen. */
    static void saveLeft(Context c) {
        if (Groq.LEFT.isEmpty()) return;
        StringBuilder b = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : new java.util.TreeMap<>(Groq.LEFT).entrySet())
            b.append(b.length() == 0 ? "" : "\n").append(e.getKey().replace("openai/", "")).append(": ").append(e.getValue());
        sp(c).edit().putString("left", b.toString()).putLong("left_at", System.currentTimeMillis()).apply();
    }

    /** How long a key is held before it does its other job, in milliseconds. */
    /** A big screen, such as an unfolded phone, remembers its own size. */
    static boolean bigScreen(Context c) { return c.getResources().getConfiguration().smallestScreenWidthDp >= 520; }

    static String sizeKey(Context c, String which) { return bigScreen(c) ? which + "_big" : which; }

    static int size(Context c, String which) { return sp(c).getInt(sizeKey(c, which), 100); }

    static int hold(Context c) { return sp(c).getInt(HOLD, DEF_HOLD); }

    static void addHistory(Context c, String text) {
        try {
            org.json.JSONArray old = new org.json.JSONArray(sp(c).getString(HISTORY, "[]"));
            org.json.JSONArray out = new org.json.JSONArray();
            out.put(text.trim());
            for (int i = 0; i < old.length() && i < 49; i++) out.put(old.getString(i));
            sp(c).edit().putString(HISTORY, out.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** Live words cost extra Groq requests, and since December 2026 a free key gets about 100 a day. */
    static boolean live(Context c) {
        return sp(c).getBoolean(LIVE, false);
    }

    /** Counts one live preview against today's allowance. False once the allowance is used. */
    static synchronized boolean takeLive(Context c) {
        long day = System.currentTimeMillis() / 86400000L;
        SharedPreferences s = sp(c);
        int used = s.getLong("live_day", 0) == day ? s.getInt("live_used", 0) : 0;
        if (used >= 40) return false;
        s.edit().putLong("live_day", day).putInt("live_used", used + 1).apply();
        return true;
    }

    static void park(Context c, String text) {
        java.util.List<String> l = allParked(c);
        l.remove(text);
        l.add(text);
        while (l.size() > 20) l.remove(0);
        storeParked(c, l).putLong(PENDING_AT, System.currentTimeMillis()).apply();
    }

    static void unpark(Context c, String text) {
        java.util.List<String> l = allParked(c);
        l.remove(text);
        storeParked(c, l).apply();
    }

    static void unparkAll(Context c) {
        sp(c).edit().remove(PENDING).remove(PENDING_AT).apply();
    }

    private static SharedPreferences.Editor storeParked(Context c, java.util.List<String> l) {
        return sp(c).edit().putString(PENDING, new org.json.JSONArray(l).toString());
    }

    /** True when words were saved in the last couple of minutes, so they are what the user came back for. */
    static boolean justParked(Context c) {
        return !allParked(c).isEmpty() && System.currentTimeMillis() - sp(c).getLong(PENDING_AT, 0) < 2 * 60000L;
    }

    /** Oldest first. They are kept for three days after the last one came in. */
    static java.util.List<String> allParked(Context c) {
        java.util.List<String> out = new java.util.ArrayList<>();
        SharedPreferences s = sp(c);
        if (System.currentTimeMillis() - s.getLong(PENDING_AT, 0) > 3 * 24 * 3600 * 1000L) return out;
        try {
            org.json.JSONArray a = new org.json.JSONArray(s.getString(PENDING, "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) {
        }
        return out;
    }

    /** The latest one, or nothing. */
    static String parked(Context c) {
        java.util.List<String> l = allParked(c);
        return l.isEmpty() ? "" : l.get(l.size() - 1);
    }

    /** Swap English and Greek on the way: only for people who use both. */
    static boolean translate(Context c) {
        return greek(c) && sp(c).getBoolean(TRANSLATE, false);
    }

    static String lastHistory(Context c) {
        try {
            return new org.json.JSONArray(sp(c).getString(HISTORY, "[]")).optString(0, "");
        } catch (Exception e) {
            return "";
        }
    }

    private Prefs() {}
}
