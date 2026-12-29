package com.gio.dictate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The words and word pairs this person uses. Kept in one file on the phone and never sent anywhere. */
final class Mine {
    private static final int MAX_WORDS = 4000, MAX_PAIRS = 12000;
    /**
     * How often a new word has to be typed to count as a real one. Picking it or putting it back once is
     * enough. (It used to be twice, which taught it people's typing mistakes.)
     */
    static final int REAL = 4;

    private final HashMap<String, Integer> words = new HashMap<>();
    private final HashMap<String, HashMap<String, Integer>> after = new HashMap<>();
    private final HashSet<String> never = new HashSet<>();
    private final HashSet<String> given = new HashSet<>(); // from the dictionary in settings
    private int pairs;
    private static final int MAX_FIXES = 500;
    /** How often the same word has to be typed over by hand before it is put right without asking. */
    private static final int SURE = 2;
    /** Mistyped, then what was typed over it and how often. Oldest first. */
    private final java.util.LinkedHashMap<String, String[]> fixes = new java.util.LinkedHashMap<>();
    /** "wanted rejected": this word was chosen over that one after a swipe. Oldest first. */
    private final java.util.LinkedHashSet<String> swipes = new java.util.LinkedHashSet<>();
    private String givenFrom = "";
    private Words latin, greek; // built when needed
    boolean changed; // since it was last saved

    void load(String file) {
        for (String line : file.split("\n")) {
            String[] p = line.split("\t");
            try {
                if (p.length == 3 && p[0].equals("w")) words.put(p[1], Integer.parseInt(p[2]));
                else if (p.length == 2 && p[0].equals("x")) never.add(p[1]);
                else if (p.length == 4 && p[0].equals("n")) follow(p[1], p[2], Integer.parseInt(p[3]));
                else if (p.length == 4 && p[0].equals("f")) fixes.put(p[1], new String[]{p[2], String.valueOf(Integer.parseInt(p[3]))});
                else if (p.length == 2 && p[0].equals("s")) swipes.add(p[1]);
            } catch (NumberFormatException ignored) {
            }
        }
        latin = greek = null;
    }

    String save() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Integer> e : words.entrySet())
            b.append("w\t").append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        for (String x : never) b.append("x\t").append(x).append('\n');
        for (Map.Entry<String, HashMap<String, Integer>> e : after.entrySet())
            for (Map.Entry<String, Integer> n : e.getValue().entrySet())
                b.append("n\t").append(e.getKey()).append('\t').append(n.getKey()).append('\t').append(n.getValue()).append('\n');
        for (Map.Entry<String, String[]> e : fixes.entrySet())
            b.append("f\t").append(e.getKey()).append('\t').append(e.getValue()[0]).append('\t').append(e.getValue()[1]).append('\n');
        for (String s : swipes) b.append("s\t").append(s).append('\n');
        changed = false;
        return b.toString();
    }

    void clear() {
        words.clear();
        after.clear();
        never.clear();
        fixes.clear();
        swipes.clear();
        pairs = 0;
        latin = greek = null;
        changed = true;
    }

    /** The names and jargon from the settings screen count as known words too. */
    void give(String vocab) {
        if (vocab.equals(givenFrom)) return;
        givenFrom = vocab;
        given.clear();
        for (String name : vocab.split("[,\n]")) for (String w : name.trim().split("\\s+")) if (isWord(w)) given.add(w);
        latin = greek = null;
    }

    static boolean isWord(String w) {
        if (w.isEmpty() || w.length() > 30) return false;
        boolean letter = false;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (Character.isLetter(c)) letter = true;
            else if (c != '\'' && c != '\u2019' && c != '-') return false;
        }
        return letter;
    }

    /** before2 and before1 are the words in front, or null. times: how much it says about the user. */
    void learn(String before2, String before1, String word, int times) {
        if (!isWord(word)) return;
        never.remove(word);
        Integer had = words.get(word);
        words.put(word, Math.min(9999, (had == null ? 0 : had) + times));
        if (before1 != null) {
            follow(before1, word, 1);
            if (before2 != null) follow(before2 + " " + before1, word, 1);
        }
        if (words.size() > MAX_WORDS) trimWords();
        if (pairs > MAX_PAIRS) trimPairs();
        changed = true;
        if (Words.isGreek(word)) greek = null; else latin = null;
    }

    /** A word the user took back or changed straight away. */
    void unlearn(String word) {
        Integer had = words.get(word);
        if (had == null) return;
        if (had <= 1) words.remove(word); else words.put(word, had - 1);
        changed = true;
        latin = greek = null;
    }

    static final String ARROW = " \u2192 ";

    void forget(String word) {
        int arrow = word.indexOf(ARROW);
        if (arrow > 0) { unfix(word.substring(0, arrow)); return; }
        words.remove(word);
        words.remove(word.toLowerCase(Locale.ROOT));
        never.add(word);
        never.add(word.toLowerCase(Locale.ROOT));
        for (HashMap<String, Integer> m : after.values()) {
            if (m.remove(word) != null) pairs--;
            if (m.remove(word.toLowerCase(Locale.ROOT)) != null) pairs--;
        }
        changed = true;
        latin = greek = null;
    }

    private static String low(String w) { return w.toLowerCase(Locale.ROOT); }

    /** The user deleted what came out and typed something else in its place. */
    void typedOver(String wrong, String right) {
        wrong = low(wrong);
        if (!isWord(wrong) || !isWord(right) || wrong.equals(low(right))) return;
        unfix(low(right)); // never two fixes that undo each other
        for (int i = 0; i < REAL / 2; i++) unlearn(wrong); // it was a slip, not a new word
        String[] had = fixes.remove(wrong);
        int n = had != null && low(had[0]).equals(low(right)) ? Integer.parseInt(had[1]) + 1 : 1;
        fixes.put(wrong, new String[]{right, String.valueOf(n)});
        if (fixes.size() > MAX_FIXES) fixes.remove(fixes.keySet().iterator().next());
        changed = true;
    }

    /** What this person always means by it, or null. */
    String fixFor(String typed) {
        String[] f = fixes.get(low(typed));
        return f != null && Integer.parseInt(f[1]) >= SURE ? f[0] : null;
    }

    void unfix(String wrong) { if (fixes.remove(low(wrong)) != null) changed = true; }

    void chose(String wanted, String rejected) {
        wanted = low(wanted);
        rejected = low(rejected);
        if (wanted.equals(rejected) || !isWord(wanted) || !isWord(rejected)) return;
        swipes.remove(rejected + " " + wanted); // the latest choice counts
        swipes.remove(wanted + " " + rejected);
        swipes.add(wanted + " " + rejected);
        if (swipes.size() > MAX_FIXES) swipes.remove(swipes.iterator().next());
        changed = true;
    }

    boolean prefers(String wanted, String over) { return swipes.contains(low(wanted) + " " + low(over)); }

    boolean unwanted(String word) { return !never.isEmpty() && never.contains(word); }

    int count(String word) {
        Integer n = words.get(word);
        return Math.max(n == null ? 0 : n, given.contains(word) ? REAL : 0);
    }

    /** True for a spelling the user has made their own. */
    boolean known(String w) {
        if (count(w) >= REAL) return true;
        String low = w.toLowerCase(Locale.ROOT);
        return !low.equals(w) && count(low) >= REAL;
    }

    private void follow(String context, String word, int times) {
        context = context.toLowerCase(Locale.ROOT);
        HashMap<String, Integer> m = after.get(context);
        if (m == null) after.put(context, m = new HashMap<>());
        Integer had = m.get(word);
        if (had == null) pairs++;
        m.put(word, (had == null ? 0 : had) + times);
    }

    void following(String context, float weight, HashMap<String, Float> into) {
        HashMap<String, Integer> m = after.get(context);
        if (m == null) return;
        int all = 3;
        for (int n : m.values()) all += n;
        for (Map.Entry<String, Integer> e : m.entrySet()) {
            Float had = into.get(e.getKey());
            into.put(e.getKey(), (had == null ? 0 : had) + weight * e.getValue() / all);
        }
    }

    static int likelihood(int count) {
        return Math.max(1, Math.min(190, Math.round(255 + 12 * (-11.5f + 1.5f * (float) Math.log(count)))));
    }

    /** The user's own words as a searchable list. */
    Words list(boolean wantGreek) {
        Words w = wantGreek ? greek : latin;
        if (w != null) return w;
        HashSet<String> all = new HashSet<>(given);
        for (Map.Entry<String, Integer> e : words.entrySet()) if (e.getValue() >= REAL) all.add(e.getKey());
        List<String[]> rows = new ArrayList<>();
        for (String s : all) if (Words.isGreek(s) == wantGreek) {
            String p = Words.plain(s);
            if (!p.isEmpty()) rows.add(new String[]{p, s});
        }
        Collections.sort(rows, (a, b) -> a[0].compareTo(b[0]));
        StringBuilder b = new StringBuilder();
        for (String[] r : rows) b.append(r[1]).append(' ').append(likelihood(count(r[1]))).append('\n');
        w = new Words(b.toString());
        if (wantGreek) greek = w; else latin = w;
        return w;
    }

    /** The words it has made its own that are not in the lists, in order. */
    List<String> learned(Words english, Words greekList) {
        List<String> all = new ArrayList<>();
        for (Map.Entry<String, Integer> e : words.entrySet()) {
            Words b = Words.isGreek(e.getKey()) ? greekList : english;
            if (e.getValue() >= REAL && (b == null || b.known(e.getKey()) == 0)) all.add(e.getKey());
        }
        Collections.sort(all, String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, String[]> e : fixes.entrySet()) if (fixFor(e.getKey()) != null) all.add(e.getKey() + ARROW + e.getValue()[0]);
        return all;
    }

    private void trimWords() {
        for (int least = 1; words.size() > MAX_WORDS * 3 / 4; least++) {
            java.util.Iterator<Integer> it = words.values().iterator();
            while (it.hasNext() && words.size() > MAX_WORDS * 3 / 4) if (it.next() <= least) it.remove();
        }
    }

    private void trimPairs() {
        for (int least = 1; pairs > MAX_PAIRS * 3 / 4; least++) {
            java.util.Iterator<HashMap<String, Integer>> it = after.values().iterator();
            while (it.hasNext() && pairs > MAX_PAIRS * 3 / 4) {
                HashMap<String, Integer> m = it.next();
                java.util.Iterator<Integer> n = m.values().iterator();
                while (n.hasNext()) if (n.next() <= least) { n.remove(); pairs--; }
                if (m.isEmpty()) it.remove();
            }
        }
    }
}
