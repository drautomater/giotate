package com.gio.dictate;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    static final String KEY = "groq_key";
    static final String POLISH = "polish";
    static final String STYLE = "style";
    static final String VOCAB = "vocab";
    static final String STT_MODEL = "stt_model";
    static final String LLM_MODEL = "llm_model";
    static final String LANG = "lang";
    static final String AUTO_LISTEN = "auto_listen";
    static final String AUTO_RETURN = "auto_return_v2";
    static final String SNIPPETS = "snippets";
    static final String HISTORY = "history";
    /** Filled in only for the shared team build. */
    /** Kept empty in the public source. Every user pastes their own free Groq key. */
    static final String BUILT_IN_KEY = "";
    static final String DEF_SNIPPETS = "";

    static final String DEF_VOCAB = "";
    static final String DEF_STT = "whisper-large-v3";
    static final String DEF_LLM = "openai/gpt-oss-20b";

    /** v1.4: move people on the old default (turbo) to the more accurate full model. */
    static void migrate(Context c) {
        SharedPreferences s = sp(c);
        if (s.getBoolean("mig14", false)) return;
        SharedPreferences.Editor e = s.edit().putBoolean("mig14", true);
        if ("whisper-large-v3-turbo".equals(s.getString(STT_MODEL, "").trim())) e.remove(STT_MODEL);
        e.apply();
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
                text = java.util.regex.Pattern.compile("(?i)(?<!\\w)" + java.util.regex.Pattern.quote(from)
                        + "(?!\\w)").matcher(text).replaceAll(java.util.regex.Matcher.quoteReplacement(to));
            } catch (Exception ignored) {
            }
        }
        return text;
    }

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

    private Prefs() {}
}
