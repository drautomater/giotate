package com.gio.dictate;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.PersistableBundle;

import java.lang.Character.UnicodeBlock;

/**
 * The message you just copied, when it looks like something you would want to answer. It is only
 * looked at on the phone. It goes to Groq if you tap Reply, and never otherwise.
 */
final class Copied {
    static final long FRESH_MS = 5 * 60000L;
    static final String LABEL = "GIOTATE"; // marks text GIOTATE itself put on the clipboard
    private static final String USED = "reply_used";

    final String text;
    final long at;

    private Copied(String text, long at) {
        this.text = text;
        this.at = at;
    }

    boolean fresh() {
        long age = System.currentTimeMillis() - at;
        return age > -60000L && age < FRESH_MS;
    }

    /** The message waiting for an answer, or null. */
    static Copied latest(Context c) {
        try {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipDescription d = cm.getPrimaryClipDescription();
            if (d == null || !d.hasMimeType("text/*") || sensitive(d)) return null;
            if (d.getLabel() != null && LABEL.contentEquals(d.getLabel())) return null;
            long at = time(d);
            if (at == Prefs.sp(c).getLong(USED, -1)) return null; // already answered
            if (!new Copied("", at).fresh()) return null;
            ClipData clip = cm.getPrimaryClip();
            CharSequence t = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
            String s = t == null ? "" : t.toString().trim();
            if (!isMessage(s)) return null;
            // a very long thread: the start says who and what, the end is what needs an answer
            if (s.length() > 8000) s = s.substring(0, 2000) + "\n[...]\n" + s.substring(s.length() - 6000);
            return new Copied(s, at);
        } catch (Throwable t) {
            return null;
        }
    }

    /** True if something other than GIOTATE's own text was copied in the last few minutes. */
    static boolean justCopied(Context c) {
        try {
            ClipDescription d = ((ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE))
                    .getPrimaryClipDescription();
            return d != null && !(d.getLabel() != null && LABEL.contentEquals(d.getLabel()))
                    && new Copied("", time(d)).fresh();
        } catch (Throwable t) {
            return false;
        }
    }

    static void answered(Context c, long at) {
        Prefs.sp(c).edit().putLong(USED, at).apply();
    }

    static void unanswered(Context c) {
        Prefs.sp(c).edit().remove(USED).apply();
    }

    /** A sentence, or a short question. Not a link, an email address, a phone number or a code. */
    static boolean isMessage(String s) {
        String plain = s.replaceAll("(?i)\\b(https?://|www\\.)\\S+|\\S+@\\S+\\.\\S+", " ").trim();
        int noSpaces = 0, words = 0;
        for (int i = 0; i < plain.length(); i += Character.charCount(plain.codePointAt(i)))
            if (unspaced(plain.codePointAt(i))) noSpaces++;
        for (String w : plain.split("\\s+")) if (w.matches(".*\\p{L}.*")) words++;
        return words >= 3 || noSpaces >= 3 || (words > 0 && (plain.endsWith("?") || plain.endsWith("\uFF1F")));
    }

    /** Scripts that are written without gaps between words, so words can't be counted. */
    private static boolean unspaced(int ch) {
        if (Character.isIdeographic(ch)) return true;
        UnicodeBlock b = UnicodeBlock.of(ch);
        return b == UnicodeBlock.HIRAGANA || b == UnicodeBlock.KATAKANA || b == UnicodeBlock.THAI
                || b == UnicodeBlock.LAO || b == UnicodeBlock.KHMER || b == UnicodeBlock.MYANMAR;
    }

    /** ClipDescription.getTimestamp (API 26), called by name. */
    static long time(ClipDescription d) throws Exception {
        return (Long) ClipDescription.class.getMethod("getTimestamp").invoke(d);
    }

    /** Password managers and Android itself mark private clips. ClipDescription.getExtras is API 24. */
    static boolean sensitive(ClipDescription d) throws Exception {
        PersistableBundle x = (PersistableBundle) ClipDescription.class.getMethod("getExtras").invoke(d);
        return x != null && x.getBoolean("android.content.extra.IS_SENSITIVE", false);
    }
}
