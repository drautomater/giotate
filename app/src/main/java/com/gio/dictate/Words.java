package com.gio.dictate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;

/**
 * A word list that can be searched letter by letter, forgiving slips on the way. Words are filed
 * under their plain form (no capitals, accents or apostrophes), so "dont" finds "don't" and
 * "καλημερα" finds "καλημέρα".
 */
final class Words {
    /** Likelihoods are stored as 1..255, twelve steps to a factor of e. */
    static float lnp(int q) { return (q - 255) / 12f; }

    private char[] text;   // every word, end to end
    private int[] at;      // where each word starts, plus one closing entry
    private short[] q;
    private boolean[] rude;
    private int count;

    // The tree, parents before children: a node's first child is the next entry, its sibling is next[]
    private char[] letter;
    private int[] next, firstWord;
    private short[] words, best; // how many words end here, and the likeliest word at or below
    private int nodes;

    private final HashMap<String, String> pairs = new HashMap<>();

    // ---------- plain form ----------
    private static final char[] PLAIN = new char[0x400];
    static {
        for (char c = 0; c < PLAIN.length; c++) {
            String s = Normalizer.normalize(String.valueOf(Character.toLowerCase(c)), Normalizer.Form.NFD);
            char p = s.charAt(0);
            PLAIN[c] = p == '\u03C2' ? '\u03C3' : p;
        }
        PLAIN['\''] = PLAIN['-'] = 0;
    }

    /** 0 for characters that don't count, like the apostrophe in "don't". */
    static char plain(char c) {
        return c < PLAIN.length ? PLAIN[c] : c == '\u2019' ? 0 : Character.toLowerCase(c);
    }

    static String plain(CharSequence s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char p = plain(s.charAt(i));
            if (p != 0) b.append(p);
        }
        return b.toString();
    }

    static boolean isGreek(char c) { return c >= 0x370 && c < 0x400 || c >= 0x1F00 && c < 0x2000; }

    static boolean isGreek(CharSequence s) {
        for (int i = 0; i < s.length(); i++) if (isGreek(s.charAt(i))) return true;
        return false;
    }

    // ---------- loading ----------
    static String read(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(1 << 20);
        byte[] b = new byte[32768];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        in.close();
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Lines of "word likelihood", with a ! after words that are never offered. Must be sorted by plain form. */
    Words(String list) {
        char[] s = list.toCharArray();
        int lines = 0;
        for (char c : s) if (c == '\n') lines++;
        text = new char[s.length];
        at = new int[lines + 1];
        q = new short[lines];
        rude = new boolean[lines];
        int room = Math.max(16, s.length);
        letter = new char[room];
        next = new int[room];
        firstWord = new int[room];
        words = new short[room];
        best = new short[room];
        int[] open = new int[128]; // the branch being filled
        int depth = 0, out = 0;
        char[] key = new char[128];
        nodes = 1; // the root
        for (int i = 0; i < s.length; ) {
            int from = out, k = 0, same = 0;
            boolean matching = true;
            while (s[i] != ' ') {
                char p = plain(s[i]);
                if (p != 0 && k < 126) {
                    if (matching && k < depth && key[k] == p) same++; else matching = false;
                    key[k++] = p;
                }
                text[out++] = s[i++];
            }
            i++;
            int v = 0;
            while (s[i] >= '0' && s[i] <= '9') v = v * 10 + s[i++] - '0';
            boolean bad = s[i] == '!';
            if (bad) i++;
            i++;
            while (depth > same) next[open[depth--]] = nodes;
            while (depth < k) {
                letter[nodes] = key[depth];
                open[++depth] = nodes++;
            }
            int node = open[depth];
            if (words[node]++ == 0) firstWord[node] = count;
            for (int d = 0; !bad && d <= depth; d++) if (best[open[d]] < v) best[open[d]] = (short) v;
            q[count] = (short) v;
            rude[count] = bad;
            at[count++] = from;
        }
        at[count] = out;
        while (depth > 0) next[open[depth--]] = nodes;
        next[0] = nodes;
        text = java.util.Arrays.copyOf(text, out);
        letter = java.util.Arrays.copyOf(letter, nodes);
        next = java.util.Arrays.copyOf(next, nodes);
        firstWord = java.util.Arrays.copyOf(firstWord, nodes);
        words = java.util.Arrays.copyOf(words, nodes);
        best = java.util.Arrays.copyOf(best, nodes);
    }

    /** Lines of "word[ word]TAB next likelihood next likelihood...". */
    void addPairs(String list) {
        for (int i = 0, end; i < list.length(); i = end + 1) {
            end = list.indexOf('\n', i);
            if (end < 0) end = list.length();
            int tab = list.indexOf('\t', i);
            if (tab > 0 && tab < end) pairs.put(list.substring(i, tab), list.substring(tab + 1, end));
        }
    }

    /** What tends to follow, as word to likelihood. */
    void following(String context, float weight, HashMap<String, Float> into) {
        String line = pairs.get(context);
        if (line == null) return;
        String[] p = line.split(" ");
        for (int i = 0; i + 1 < p.length; i += 2) {
            Float had = into.get(p[i]);
            into.put(p[i], (had == null ? 0 : had) + weight * (float) Math.exp(lnp(Integer.parseInt(p[i + 1]))));
        }
    }

    // ---------- looking up ----------
    int size() { return count; }
    String word(int i) { return new String(text, at[i], at[i + 1] - at[i]); }
    int q(int i) { return q[i]; }
    boolean rude(int i) { return rude[i]; }

    private int find(CharSequence plain) {
        int node = 0;
        for (int i = 0; i < plain.length(); i++) {
            int c = node + 1, end = next[node];
            while (c < end && letter[c] != plain.charAt(i)) c = next[c];
            if (c >= end) return -1;
            node = c;
        }
        return node;
    }

    /** Likelihood of exactly this spelling (capitals aside at the start of a sentence), or 0. */
    int known(String w) {
        int node = find(plain(w));
        if (node <= 0) return 0;
        String low = w.toLowerCase(java.util.Locale.ROOT);
        int top = 0;
        for (int i = firstWord[node], end = i + words[node]; i < end; i++) {
            String x = word(i);
            // "tesla" is not how Tesla is written, but "Hello" and "HELLO" are fine for hello
            if (x.equals(w) || x.equals(low)
                    || w.length() > 1 && w.equals(w.toUpperCase(java.util.Locale.ROOT)) && x.equalsIgnoreCase(w))
                top = Math.max(top, q[i]);
        }
        return top;
    }

    interface Found { void word(int index, float cost, int more); }

    /** How far apart keys are, and where the finger really landed. */
    interface Cost { float of(int typedIndex, char wanted); }

    private String typed;
    private Cost cost;
    private Found found;
    private float limit;
    private float floor; // the score something needs to be worth reporting, raised as good words turn up
    private final float[] top = new float[8];

    /** Finds words close to what was typed, and likely endings for it. */
    void search(String plain, Cost cost, float limit, Found found) {
        if (count == 0) return;
        this.typed = plain;
        this.cost = cost;
        this.found = found;
        this.limit = limit;
        java.util.Arrays.fill(top, -99);
        floor = -99;
        walk(0, 0, 0, 0, (char) 0);
    }

    private static final float EXTRA = 4.6f, MISSED = 3.8f, SWAPPED = 2.4f, ENDING = 1.2f;

    private void walk(int node, int i, float spent, int slips, char last) {
        if (spent > limit || spent > 0 && lnp(best[node]) - spent < floor) return;
        int n = typed.length();
        if (i == n) {
            if (words[node] > 0) report(node, spent, 0);
            if (slips == 0 || spent < 3.2f && n > 2) endings(node, spent, 1);
            if (slips < (n > 5 ? 3 : 2) && node > 0) missed(node, i, spent, slips);
            return;
        }
        char want = typed.charAt(i);
        int end = next[node];
        // the straight road first, so that good words are found early and poor ones are skipped
        for (int c = node + 1; c < end; c = next[c])
            if (letter[c] == want) walk(c, i + 1, spent, slips, want);
        if (n < 2) return;
        if (slips < 2 || n > 5 && slips < 3 || n > 9 && slips < 4) {
            for (int c = node + 1; c < end; c = next[c])
                if (letter[c] != want) {
                    float d = cost.of(i, letter[c]);
                    if (i == 0) d += 0.8f;
                    walk(c, i + 1, spent + d, slips + 1, letter[c]);
                }
            // two letters the wrong way round
            if (i + 1 < n && typed.charAt(i + 1) != want)
                for (int c = node + 1; c < end; c = next[c])
                    if (letter[c] == typed.charAt(i + 1))
                        for (int g = c + 1; g < next[c]; g = next[g])
                            if (letter[g] == want) walk(g, i + 2, spent + SWAPPED, slips + 1, want);
            // ...and one of the two also hit next to its key
            if (n > 4 && i > 0 && i + 1 < n && spent + SWAPPED + 1 < limit)
                for (int c = node + 1; c < end; c = next[c]) {
                    float first = letter[c] == typed.charAt(i + 1) ? 0 : cost.of(i + 1, letter[c]);
                    if (first > 3.5f || letter[c] == want) continue;
                    for (int g = c + 1; g < next[c]; g = next[g]) {
                        float second = letter[g] == want ? 0 : first > 0 ? 9 : cost.of(i, letter[g]);
                        if (first + second > 0 && second < 3.5f && letter[g] != typed.charAt(i + 1))
                            walk(g, i + 2, spent + SWAPPED + first + second, slips + 2, letter[g]);
                    }
                }
            // a letter too many
            if (n > 2) walk(node, i + 1, spent + (want == last ? 2.2f : i == 0 ? EXTRA + 1.5f : cost.of(i, last) < 3.5f ? 3.4f : EXTRA),
                    slips + 1, last);
            if (node > 0) missed(node, i, spent, slips);
        }
    }

    /** A letter too few. */
    private void missed(int node, int i, float spent, int slips) {
        if (typed.length() < 2) return;
        for (int c = node + 1, end = next[node]; c < end; c = next[c]) {
            float d = letter[c] == letter[node] ? 2.2f : MISSED;
            if (i < typed.length() ? letter[c] == typed.charAt(i) && letter[c] != letter[node] : false) continue; // no slip at all
            walkOn(c, i, spent + d, slips + 1);
        }
    }

    private void walkOn(int c, int i, float spent, int slips) {
        walk(c, i, spent, slips, letter[c]);
    }

    /** Longer words that start like this. */
    private void endings(int node, float spent, int more) {
        for (int c = node + 1, end = next[node]; c < end; c = next[c]) {
            float s = spent + ENDING + 0.12f * more;
            if (lnp(best[c]) - s < floor) continue;
            if (words[c] > 0) report(c, s, more);
            endings(c, spent, more + 1);
        }
    }

    private void report(int node, float spent, int more) {
        for (int i = firstWord[node], end = i + words[node]; i < end; i++) {
            if (rude[i]) continue;
            found.word(i, spent, more);
            float score = lnp(q[i]) - spent;
            if (score <= top[0]) continue;
            int k = 0;
            while (k + 1 < top.length && top[k + 1] < score) { top[k] = top[k + 1]; k++; }
            top[k] = score;
            floor = top[0] - 3.5f; // the words around it can still lift a word this far
        }
    }

    /** Every word whose plain form starts with this letter, for matching swipes. */
    void starting(char first, List<int[]> ranges) {
        int c = 1;
        while (c < nodes && letter[c] != first) c = next[c];
        if (c >= nodes) return;
        ranges.add(new int[]{firstIn(c), next[c] < nodes ? firstIn(next[c]) : count});
    }

    private int firstIn(int node) {
        while (words[node] == 0) node++;
        return firstWord[node];
    }

    /** First and last letters that count, without making a string. */
    char lastLetter(int i) {
        for (int k = at[i + 1] - 1; k >= at[i]; k--) {
            char p = plain(text[k]);
            if (p != 0) return p;
        }
        return 0;
    }

    int spell(int i, char[] into) {
        int n = 0;
        for (int k = at[i]; k < at[i + 1] && n < into.length; k++) {
            char p = plain(text[k]);
            if (p != 0) into[n++] = p;
        }
        return n;
    }
}
