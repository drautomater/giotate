package com.gio.dictate;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Learns from your corrections. After a dictation is typed we remember it. Next time the keyboard
 * opens in the same app we compare what is in the field with what we typed. Small word swaps
 * (a fixed spelling, a fixed name) are saved and used on future dictations.
 */
final class Learner {
    static final String LEARNED = "learned";
    static final String WORDS = "total_words";
    private static final String LAST_TEXT = "last_text", LAST_PKG = "last_pkg", LAST_TIME = "last_time";
    private static final String SEP = " => ";
    private static final int MAX_PAIRS = 60;

    static void remember(Context c, String text, String pkg) {
        Prefs.sp(c).edit().putString(LAST_TEXT, text).putString(LAST_PKG, pkg == null ? "" : pkg)
                .putLong(LAST_TIME, System.currentTimeMillis()).apply();
    }

    /** Undone or rewritten text must not be mistaken for a correction. */
    static void forget(Context c) {
        Prefs.sp(c).edit().remove(LAST_TEXT).apply();
    }

    static void countWords(Context c, int n) {
        SharedPreferences sp = Prefs.sp(c);
        sp.edit().putLong(WORDS, sp.getLong(WORDS, 0) + n).apply();
    }

    /** Compares the field with the last dictation. Returns a short message if something was learned. */
    static String check(Context c, String field, String pkg) {
        try {
            SharedPreferences sp = Prefs.sp(c);
            String last = sp.getString(LAST_TEXT, "");
            if (last.isEmpty() || field == null || field.trim().isEmpty()) return null;
            if (!sp.getString(LAST_PKG, "").equals(pkg == null ? "" : pkg)) return null;
            if (System.currentTimeMillis() - sp.getLong(LAST_TIME, 0) > 30 * 60 * 1000L) {
                sp.edit().remove(LAST_TEXT).apply();
                return null;
            }
            List<String[]> found = diff(last, field);
            if (found == null) return null; // untouched or unrelated text, keep watching
            String learned = null;
            for (String[] p : found) {
                if (!worthKeeping(p[0], p[1])) continue;
                save(c, p[0], p[1]);
                if (!p[1].equals(p[1].toLowerCase(Locale.ROOT)) || p[1].matches(".*\\d.*")) Prefs.addWord(c, p[1]);
                learned = "Learned: " + p[0] + " \u2192 " + p[1];
            }
            sp.edit().remove(LAST_TEXT).apply();
            return learned;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Word swaps between what we typed and what is there now. Null means nothing to conclude yet. */
    static List<String[]> diff(String last, String field) {
        String[] a = tokens(last), b = tokens(field);
        if (a.length < 3 || a.length > 400 || b.length == 0) return null;
        if (b.length > 900) b = java.util.Arrays.copyOfRange(b, b.length - 900, b.length);
        int[][] dp = new int[a.length + 1][b.length + 1];
        for (int i = a.length - 1; i >= 0; i--)
            for (int j = b.length - 1; j >= 0; j--)
                dp[i][j] = a[i].equals(b[j]) ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1]);
        int lcs = dp[0][0];
        if (lcs == a.length) return null;          // untouched so far
        if (lcs < a.length * 0.6) return null;     // field was cleared or rewritten
        List<int[]> match = new ArrayList<>();
        match.add(new int[]{-1, -1});
        for (int i = 0, j = 0; i < a.length && j < b.length; ) {
            if (a[i].equals(b[j])) {
                if (match.size() == 1) match.set(0, new int[]{-1, j - (i + 0) - 1 < -1 ? -1 : Math.max(-1, j - i - 1)});
                match.add(new int[]{i, j}); i++; j++;
            }
            else if (dp[i + 1][j] >= dp[i][j + 1]) i++;
            else j++;
        }
        // closing anchor so a fix to the very last word still counts
        int[] lastM = match.get(match.size() - 1);
        int tailA = a.length - lastM[0] - 1;
        match.add(new int[]{a.length, Math.min(b.length, lastM[1] + 1 + tailA)});
        List<String[]> out = new ArrayList<>();
        for (int m = 0; m + 1 < match.size(); m++) {
            int i1 = match.get(m)[0], j1 = match.get(m)[1];
            int i2 = match.get(m + 1)[0], j2 = match.get(m + 1)[1];
            int ga = i2 - i1 - 1, gb = j2 - j1 - 1;
            if (ga < 1 || gb < 1 || ga > 3 || gb > 3) continue;
            String from = join(a, i1 + 1, i2), to = join(b, j1 + 1, j2);
            if (similar(from, to)) out.add(new String[]{from, to});
        }
        return out;
    }

    /**
     * "tesla" to "Tesla" is a fix for next time. "The" to "the", "well" to "we'll" or "there" to "their" was right
     * for one sentence only, and would spoil the next ones.
     */
    static boolean worthKeeping(String from, String to) {
        Brain b = Typist.brain;
        if (b == null) return true;
        if (!b.ordinary(from)) return true;
        String[] w = to.split("\\s+");
        if (w.length > 1 && Character.isUpperCase(w[w.length - 1].charAt(0))) return true; // Gold Coast
        return !b.ordinary(to) && !norm(from).equals(norm(to)); // a name that was heard as an ordinary word
    }

    /** Hard-applies only the safe fixes: same letters, different capitals or spacing. */
    static String apply(Context c, String text) {
        for (String[] p : pairs(c)) {
            if (!norm(p[0]).equals(norm(p[1])) || !worthKeeping(p[0], p[1])) continue;
            try {
                text = Pattern.compile("(?iu)(?<![\\p{L}\\p{N}_])" + Pattern.quote(p[0]) + "(?![\\p{L}\\p{N}_])")
                        .matcher(text).replaceAll(Matcher.quoteReplacement(p[1]));
            } catch (Exception ignored) {
            }
        }
        return text;
    }

    /** A past correction may matter for this text. */
    static boolean touches(Context c, String text) {
        String low = text.toLowerCase(Locale.ROOT);
        for (String[] p : pairs(c)) if (low.contains(p[0].toLowerCase(Locale.ROOT))) return true;
        return false;
    }

    /** Hint for the AI rewrite so it applies past corrections when the same word is meant. */
    static String hints(Context c) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String[] p : pairs(c)) {
            if (n++ >= 30) break;
            sb.append(n == 1 ? "" : "; ").append("\"").append(p[0]).append("\" -> \"").append(p[1]).append("\"");
        }
        if (sb.length() == 0) return "";
        return " The user has corrected these transcription mistakes before. Apply the same fix when "
                + "the same word is clearly meant: " + sb + ".";
    }

    static List<String[]> pairs(Context c) {
        List<String[]> out = new ArrayList<>();
        for (String line : Prefs.sp(c).getString(LEARNED, "").split("\n")) {
            int i = line.indexOf("=>");
            if (i <= 0) continue;
            String from = line.substring(0, i).trim(), to = line.substring(i + 2).trim();
            if (!from.isEmpty() && !to.isEmpty()) out.add(new String[]{from, to});
        }
        return out;
    }

    private static void save(Context c, String from, String to) {
        StringBuilder sb = new StringBuilder(from + SEP + to);
        int n = 1;
        for (String[] p : pairs(c)) {
            if (p[0].equalsIgnoreCase(from) || n >= MAX_PAIRS) continue;
            sb.append("\n").append(p[0]).append(SEP).append(p[1]);
            n++;
        }
        Prefs.sp(c).edit().putString(LEARNED, sb.toString()).apply();
    }

    private static boolean similar(String from, String to) {
        if (from.equals(to) || to.length() > 40) return false;
        String x = norm(from), y = norm(to);
        if (x.isEmpty() || y.isEmpty()) return false;
        if (x.equals(y)) return true; // only capitals, spacing or punctuation changed
        int max = Math.max(x.length(), y.length());
        return max >= 4 && lev(x, y) <= max * 0.4; // a respelling, not a different word
    }

    private static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private static String[] tokens(String s) {
        List<String> out = new ArrayList<>();
        for (String t : s.trim().split("\\s+")) {
            t = t.replaceAll("^[\\p{Punct}\u201C\u201D\u2018\u2019]+|[\\p{Punct}\u201C\u201D\u2018\u2019]+$", "");
            if (!t.isEmpty()) out.add(t);
        }
        return out.toArray(new String[0]);
    }

    private static String join(String[] w, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) sb.append(i > from ? " " : "").append(w[i]);
        return sb.toString();
    }

    private static int lev(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }

    private Learner() {}
}
