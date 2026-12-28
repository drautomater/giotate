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
        changed = false;
        return b.toString();
    }

    void clear() {
        words.clear();
        after.clear();
        never.clear();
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

    void forget(String word) {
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
