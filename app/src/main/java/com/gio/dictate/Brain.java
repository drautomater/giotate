package com.gio.dictate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Works out which word was meant: suggestions, corrections, next words and swipes. All on the phone. */
final class Brain {
    static final String[] ENGLISH = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    static final String[] GREEK = {";\u03C2\u03B5\u03C1\u03C4\u03C5\u03B8\u03B9\u03BF\u03C0",
            "\u03B1\u03C3\u03B4\u03C6\u03B3\u03B7\u03BE\u03BA\u03BB", "\u03B6\u03C7\u03C8\u03C9\u03B2\u03BD\u03BC"};

    /** Where the keys are, measured in key widths. */
    static final class Keys {
        final float[] x = new float[0x400], y = new float[0x400];
        final boolean[] has = new boolean[0x400];

        void put(char c, float cx, float cy) {
            if (c >= 0x400) return;
            x[c] = cx; y[c] = cy; has[c] = true;
        }

        /** The usual three rows, for when nothing has been measured yet. */
        static Keys of(String... rows) {
            Keys k = new Keys();
            float widest = rows[0].length();
            for (int r = 0; r < rows.length; r++)
                for (int i = 0; i < rows[r].length(); i++)
                    k.put(rows[r].charAt(i), (widest - rows[r].length()) / 2f + i + 0.5f, r * 1.5f + 0.75f);
            return k;
        }
    }

    static final class Word {
        final String text;
        final float score;
        final boolean whole; // as long as what was typed, not a guess at the ending
        final float spent; // how much of a slip it takes to get here from what was typed
        Word(String text, float score, boolean whole) { this(text, score, whole, 0); }
        Word(String text, float score, boolean whole, float spent) {
            this.text = text;
            this.score = score;
            this.whole = whole;
            this.spent = spent;
        }
    }

    static final class Answer {
        /** Best first, spelled the way they would be typed. */
        final List<String> words = new ArrayList<>();
        /** What the typed word should become when it is finished, or null to leave it alone. */
        String fix;
        /** Nothing in the lists is even close: most likely a name or a word of their own. */
        boolean alone = true;
        /** The typed letters are a word already. */
        boolean known;
    }

    private Words english, greek;
    final Mine mine = new Mine();
    private final Keys flat = Keys.of(ENGLISH), flatGreek = Keys.of(GREEK);

    Brain(Words english, Words greek) { this.english = english; this.greek = greek; }

    void addGreek(Words w) { greek = w; }
    boolean hasGreek() { return greek != null; }

    private Words base(boolean wantGreek) { return wantGreek ? greek : english; }

    // ---------- context ----------
    /** The two words in front of the cursor's word. "^" is the start of a sentence, null is unknown. */
    static String[] before(CharSequence text) {
        String[] out = new String[2];
        int i = text.length();
        for (int k = 0; k < 2; k++) {
            boolean stop = false;
            while (i > 0 && !inWord(text.charAt(i - 1))) {
                char c = text.charAt(--i);
                if (".!?;\u2026\n".indexOf(c) >= 0) stop = true;
                else if (!Character.isWhitespace(c) && "\"'\u201C\u201D\u2018()".indexOf(c) < 0) return out;
            }
            if (stop || i == 0) { out[k] = "^"; return out; }
            int end = i;
            while (i > 0 && inWord(text.charAt(i - 1))) i--;
            out[k] = text.subSequence(i, end).toString().toLowerCase(Locale.ROOT).replace('\u2019', '\'');
        }
        return out;
    }

    /** Every word here is an everyday word, written the everyday way. "tesla" is not, "the" and "The" are. */
    boolean ordinary(String phrase) {
        for (String w : phrase.trim().split("\\s+"))
            if (Math.max(english.known(w), english.known(w.toLowerCase(Locale.ROOT))) == 0) return false;
        return true;
    }

    /** An everyday word, or a slip of the finger away from one. */
    boolean meansWord(String w) {
        return !Words.isGreek(w) && (ordinary(w) || look(w, null, null, new String[]{null, null}, false).fix != null);
    }

    static boolean inWord(char c) { return Character.isLetterOrDigit(c) || c == '\'' || c == '\u2019'; }

    private HashMap<String, Float> expected(String[] before, boolean wantGreek) {
        HashMap<String, Float> m = new HashMap<>();
        if (before[0] == null) return m;
        Words w = base(wantGreek);
        if (w != null) w.following(before[0], 0.4f, m);
        mine.following(before[0], 0.5f, m);
        if (before[1] != null) {
            String two = before[1] + " " + before[0];
            if (w != null) w.following(two, 0.4f, m);
            mine.following(two, 0.7f, m);
        }
        return m;
    }

    // ---------- next word ----------
    Answer next(String[] before, boolean wantGreek, boolean capital) {
        List<Map.Entry<String, Float>> all = new ArrayList<>(expected(before, wantGreek).entrySet());
        Collections.sort(all, (a, b) -> Float.compare(b.getValue(), a.getValue()));
        Answer a = new Answer();
        for (Map.Entry<String, Float> e : all) {
            if (a.words.size() == 3) break;
            if (Words.isGreek(e.getKey()) == wantGreek && !mine.unwanted(e.getKey())) add(a.words, capital ? capital(e.getKey()) : e.getKey());
        }
        if (a.words.size() < 3 && base(wantGreek) != null) // nothing to go on: the usual ways to begin or carry on
            for (String s : wantGreek ? new String[]{"\u03BA\u03B1\u03B9", "\u03BD\u03B1", "\u03C4\u03BF"} : new String[]{"the", "and", "to"})
                if (a.words.size() < 3) add(a.words, capital ? capital(s) : s);
        return a;
    }

    private static void add(List<String> l, String s) { if (!l.contains(s)) l.add(s); }

    // ---------- the word being typed ----------
    /** Two words that people write as one, and that look too much like another word to be worked out. */
    private static final HashMap<String, String> APART = new HashMap<>();
    static {
        for (String s : new String[]{"alot=a lot", "abit=a bit", "aswell=as well", "infact=in fact", "atleast=at least",
                "incase=in case", "eachother=each other", "noone=no one", "aslong=as long", "upto=up to", "thankyou=thank you"})
            APART.put(s.substring(0, s.indexOf('=')), s.substring(s.indexOf('=') + 1));
    }

    /**
     * typed: the letters so far. touch: x,y of each tap in key widths, or null when they are not known.
     * whole: the cursor is inside or behind a finished word, so offer other words rather than endings.
     */
    float leanX, leanY; // how far from the middle of the keys this person's thumbs usually land

    /** A word is finished: see where its letters were hit, to read the next ones better. */
    void landed(String word, float[] touch, Keys keys) {
        String p = Words.plain(word);
        if (touch == null || keys == null || touch.length != p.length() * 2) return;
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c >= 0x400 || !keys.has[c]) continue;
            float x = touch[i * 2] - keys.x[c], y = touch[i * 2 + 1] - keys.y[c];
            if (Math.abs(x) > 1.2f || Math.abs(y) > 1.6f) continue; // some other mistake
            leanX = Math.max(-0.3f, Math.min(0.3f, leanX + (x - leanX) * 0.01f));
            leanY = Math.max(-0.45f, Math.min(0.45f, leanY + (y - leanY) * 0.01f));
        }
    }

    Answer look(String typed, float[] touch, Keys keys, String[] before, boolean whole) {
        final Answer a = new Answer();
        final boolean el = Words.isGreek(typed);
        final String plain = Words.plain(typed);
        final Words base = base(el);
        if (plain.isEmpty() || base == null || plain.length() > 28 || !Mine.isWord(typed)) return a;
        typed = typed.replace('\u2019', '\'');
        final int knownAs = base.known(sigma(typed));
        a.known = knownAs > 0 || mine.known(sigma(typed)) || el && plain.length() == 1;

        final Keys k = keys != null && keys.has[plain.charAt(0)] ? keys : el ? flatGreek : flat;
        final float[] t = touch != null && touch.length == plain.length() * 2 ? touch : null;
        final Words.Cost cost = (i, wanted) -> {
            char hit = plain.charAt(i);
            if (hit == wanted) return 0;
            float c = 6.5f;
            if (hit < 0x400 && wanted < 0x400 && k.has[hit] && k.has[wanted]) {
                float x = t == null ? k.x[hit] : t[i * 2] - leanX, y = t == null ? k.y[hit] : t[i * 2 + 1] - leanY;
                float d = sq(x - k.x[wanted]) + sq(y - k.y[wanted]) * 0.7f, own = sq(x - k.x[hit]) + sq(y - k.y[hit]) * 0.7f;
                c = Math.max(1f, 0.6f + (d - own) * 2.6f);
            }
            float mixUp = SOUNDS.indexOf(hit) >= 0 && SOUNDS.indexOf(wanted) >= 0 ? (el ? soundsSame(hit, wanted) ? 2f : 6.5f : 4.2f) : 6.5f;
            return Math.min(Math.min(c, mixUp), 6.5f);
        };
        final HashMap<String, Float> likely = expected(before, el);
        final HashMap<String, Word> found = new HashMap<>();
        final float limit = plain.length() < 3 ? 3.6f : plain.length() < 5 ? 6.3f : plain.length() < 7 ? 8.5f : 10.5f;
        gather(base, plain, cost, limit, likely, found);
        Words own = mine.list(el);
        gather(own, plain, cost, limit, likely, found);

        List<Word> all = new ArrayList<>(found.values());
        for (Word w : all) if (w.whole && w.spent < CAP + 1.5f) a.alone = false;
        Collections.sort(all, (p, q) -> Float.compare(q.score, p.score));

        // what it should turn into on space
        boolean shouting = plain.length() > 1 && typed.equals(typed.toUpperCase(Locale.ROOT));
        boolean mixed = !shouting && plain.length() > 1 && !typed.substring(1).equals(typed.substring(1).toLowerCase(Locale.ROOT));
        if (!whole && a.known && plain.length() > 1 && !mixed && !shouting && mine.count(sigma(typed)) < Mine.REAL) {
            // a real word, but was it the one they meant? Only when another fits far better
            float asTyped = chance(sigma(typed), Math.max(knownAs, 1), likely);
            for (Word w : all) {
                if (!w.whole || w.text.equalsIgnoreCase(sigma(typed))) continue;
                boolean same = Words.plain(w.text).equals(plain);
                float need = same ? SAME : plain.length() < 3 ? OTHER + 1.5f : OTHER;
                if (!same && t == null) need += 1.5f;
                if (Character.isUpperCase(typed.charAt(0)) && before[0] != null && !"^".equals(before[0])) need += 3;
                if (w.score > asTyped + need) { a.fix = dress(w.text, typed, false); a.known = false; }
                break;
            }
        } else if (!whole && !a.known && !mixed) {
            Word pick = null;
            for (Word w : all) {
                if (!w.whole) continue;
                if (pick == null) pick = w;
                // only an accent or a capital away beats a different word, unless that one is far likelier
                else if (w.score > pick.score - 5 && Words.plain(w.text).equals(plain)) { pick = w; break; }
                if (Words.plain(pick.text).equals(plain)) break;
            }
            if (pick != null) {
                Word w = pick;
                boolean sameLetters = Words.plain(w.text).equals(plain);
                float need = sameLetters ? -99 : plain.length() < 2 ? 99 : plain.length() == 2 ? -9.5f : plain.length() == 3 ? -12f : plain.length() == 4 ? -16.5f
                        : plain.length() == 5 ? -17.5f : plain.length() == 6 ? -19f : -22f;
                if (shouting && !sameLetters && plain.length() < 5) need = 99; // more likely initials
                // a capital in the middle of a sentence is usually a name it hasn't met
                if (!sameLetters && !shouting && Character.isUpperCase(typed.charAt(0)) && before[0] != null && !"^".equals(before[0])) need += 3;
                // a word it has never heard of is better left alone than turned into one that is only a bit like it
                if (w.score > need && (sameLetters || w.spent < CAP + STEP * plain.length())) a.fix = dress(w.text, typed, shouting);
            }
            String two = a.fix != null && found.size() > 0 && all.get(0).whole && Words.plain(a.fix).equals(plain) ? null
                    : split(plain, el, likely);
            if (two != null && (a.fix == null || splitScore > bestWhole(all) + 1)) a.fix = dress(two, typed, false);
        }
        // a letter that is no word by itself, right next to one that is: "s little", "j think"
        if (!whole && !el && typed.length() == 1 && Character.isLowerCase(typed.charAt(0)) && mine.count(typed) < Mine.REAL) {
            String one = "sqwz".contains(typed) ? "a" : "jo".contains(typed) ? "I" : null;
            boolean spelling = before[0] != null && before[0].length() == 1 && !"^".equals(before[0]) && !"ai".contains(before[0].toLowerCase(Locale.ROOT));
            if ("I".equals(one) && likely.get("I") == null) one = null; // only where I does come next
            if (one != null && !spelling && !"'s".equals(before[0])) { a.fix = one; a.known = false; }
        }
        String apart = whole || mine.count(typed.toLowerCase(Locale.ROOT)) >= Mine.REAL ? null : APART.get(plain);
        if (apart != null) { a.fix = dress(apart, typed, shouting); a.known = false; }
        // what they have typed over by hand before beats any guess, unless what they typed is a word
        String theirs = whole || knownAs > 0 || mine.known(sigma(typed)) ? null : mine.fixFor(typed);
        if (theirs != null) { a.fix = dress(theirs, typed, shouting); a.known = false; }
        String asIs = sigma(typed);
        if (asIs.equals(a.fix)) a.fix = null;
        if (a.fix != null) add(a.words, a.fix);
        for (Word w : all) {
            if (a.words.size() >= 4) break;
            if (whole && !w.whole) continue;
            String s = dress(w.text, typed, shouting);
            if (!s.equals(asIs) || a.known) add(a.words, s);
        }
        return a;
    }

    static float SAME = 1.5f, OTHER = 4f, CAP = 5f, STEP = 0.45f;

    private static float bestWhole(List<Word> all) {
        for (Word w : all) if (w.whole) return w.score;
        return -99;
    }

    private void gather(final Words from, String plain, Words.Cost cost, float limit, final HashMap<String, Float> likely,
            final HashMap<String, Word> found) {
        from.search(plain, cost, limit, (i, spent, more) -> {
            String w = from.word(i);
            if (mine.unwanted(w)) return;
            float s = chance(w, from.q(i), likely) - spent;
            Word had = found.get(w);
            if (had == null || had.score < s) found.put(w, new Word(w, s, more == 0, spent));
        });
    }

    private float chance(String w, int q, HashMap<String, Float> likely) {
        int n = mine.count(w);
        double p = Math.exp(Words.lnp(q)) * 0.6;
        if (n >= Mine.REAL) p = Math.max(p, Math.exp(Words.lnp(Mine.likelihood(n))));
        Float f = likely.get(w);
        if (f != null) p += f;
        return (float) Math.log(p);
    }

    private float splitScore;

    /** "inthe" is two words with the space missed, or hit as the letter just above it. */
    private String split(String plain, boolean el, HashMap<String, Float> likely) {
        splitScore = -99;
        String best = null;
        if (plain.length() < 4) return null;
        String nearSpace = el ? "\u03C8\u03C9\u03B2\u03BD" : "cvbn";
        for (int i = 1; i < plain.length(); i++) {
            for (int gap = 0; gap < 2; gap++) {
                if (i + gap >= plain.length() || gap == 1 && nearSpace.indexOf(plain.charAt(i)) < 0) continue;
                String l = common(plain.substring(0, i), el), r = l == null ? null : common(plain.substring(i + gap), el);
                if (r == null) continue;
                HashMap<String, Float> then = new HashMap<>();
                base(el).following(l.toLowerCase(Locale.ROOT), 0.5f, then);
                mine.following(l.toLowerCase(Locale.ROOT), 0.5f, then);
                Float goes = then.get(r);
                // pairs that really go together, or two longer everyday words
                if (goes == null && (l.length() < 3 || r.length() < 3 || commonQ(l, el) < 170 || commonQ(r, el) < 170)) continue;
                float s = chance(l, commonQ(l, el), likely) - 4f - gap
                        + (goes != null ? (float) Math.log(goes) : Words.lnp(commonQ(r, el)) - 1);
                if (s > splitScore) { splitScore = s; best = l + " " + r; }
            }
        }
        return splitScore > -14.5f ? best : null;
    }

    private int commonQ(String w, boolean el) { return Math.max(base(el).known(w), mine.count(w) >= Mine.REAL ? Mine.likelihood(mine.count(w)) : 1); }

    private String common(String plain, boolean el) {
        if (plain.length() == 1 && !(el ? "\u03B7\u03BF" : "ai").contains(plain)) return null;
        final String[] top = new String[1];
        final int[] q = {150};
        final Words b = base(el);
        b.search(plain, (i, c) -> 99, 0, (i, spent, more) -> { if (more == 0 && b.q(i) > q[0]) { q[0] = b.q(i); top[0] = b.word(i); } });
        return top[0];
    }

    // ---------- swipes ----------
    private static final int STEPS = 28;

    /** The words a line drawn across the letters could be, best first. path is x,y,x,y in key widths. */
    List<String> swipe(float[] path, int points, Keys keys, String[] before, boolean wantGreek, boolean capital) {
        List<String> out = new ArrayList<>();
        Words base = base(wantGreek);
        if (points < 2 || base == null) return out;
        if (keys == null) keys = wantGreek ? flatGreek : flat;
        float[] line = new float[STEPS * 2], ideal = new float[STEPS * 2];
        float length = even(path, points, line);
        List<Word> best = new ArrayList<>();
        HashMap<String, Float> likely = expected(before, wantGreek);
        float[] bar = new float[8]; // the best scores so far: no need to look closer at a word that cannot reach them
        java.util.Arrays.fill(bar, -1e9f);
        match(base, line, length, path, points, keys, ideal, likely, best, bar);
        match(mine.list(wantGreek), line, length, path, points, keys, ideal, likely, best, bar);
        Collections.sort(best, (a, b) -> Float.compare(b.score, a.score));
        for (Word w : best) {
            if (out.size() == 4) break;
            add(out, capital ? capital(w.text) : w.text);
        }
        return out;
    }

    private void match(Words from, float[] line, float length, float[] path, int points, Keys keys, float[] ideal,
            HashMap<String, Float> likely, List<Word> best, float[] bar) {
        float sx = path[0], sy = path[1], ex = path[points * 2 - 2], ey = path[points * 2 - 1];
        List<int[]> ranges = new ArrayList<>();
        boolean[] canEnd = new boolean[0x400];
        for (char c = 'a'; c < 0x400; c++) {
            if (!keys.has[c] || Words.plain(c) != c) continue;
            if (sq(sx - keys.x[c]) + sq(sy - keys.y[c]) < 1.7f) from.starting(c, ranges);
            canEnd[c] = sq(ex - keys.x[c]) + sq(ey - keys.y[c]) < 2f;
        }
        if (keys.has['\u03C2'] && sq(ex - keys.x['\u03C2']) + sq(ey - keys.y['\u03C2']) < 2f) canEnd['\u03C3'] = true;
        List<float[]> turns = turns(line);
        char[] s = new char[32];
        float[] corners = new float[66];
        for (int[] r : ranges) for (int i = r[0]; i < r[1]; i++) {
            char l = from.lastLetter(i);
            if (l >= 0x400 || !canEnd[l] || from.rude(i)) continue;
            int n = from.spell(i, s), m = 0;
            float len = 0;
            boolean ok = n > 1;
            for (int k = 0; k < n && ok; k++) {
                char c = s[k];
                if (c >= 0x400 || !keys.has[c]) { ok = false; break; }
                float x = keys.x[c], y = keys.y[c];
                // the end of a Greek word can be swiped to either s
                if (k == n - 1 && c == '\u03C3' && keys.has['\u03C2'] && sq(ex - keys.x['\u03C2']) + sq(ey - keys.y['\u03C2'])
                        < sq(ex - x) + sq(ey - y)) { x = keys.x['\u03C2']; y = keys.y['\u03C2']; }
                if (m > 0 && x == corners[m * 2 - 2] && y == corners[m * 2 - 1]) continue; // double letter
                if (m > 0) len += (float) Math.sqrt(sq(x - corners[m * 2 - 2]) + sq(y - corners[m * 2 - 1]));
                corners[m * 2] = x;
                corners[m * 2 + 1] = y;
                m++;
            }
            if (!ok || m < 2 || len > length * 1.45f + 1.2f || length > len * 1.6f + 1.8f) continue;
            even(corners, m, ideal);
            float off = 0, dx = 0, dy = 0;
            for (int k = 0; k < STEPS; k++) { dx += line[k * 2] - ideal[k * 2]; dy += line[k * 2 + 1] - ideal[k * 2 + 1]; }
            dx /= STEPS;
            dy /= STEPS;
            float shape = 0;
            for (int k = 0; k < STEPS; k++) {
                float a = line[k * 2] - ideal[k * 2], b = line[k * 2 + 1] - ideal[k * 2 + 1];
                float w = k == 0 || k == STEPS - 1 ? 3 : 1;
                off += w * (a * a + b * b);
                shape += sq(a - dx) + sq(b - dy);
            }
            off /= STEPS + 4;
            shape /= STEPS;
            if (off > 1.6f) continue;
            // every letter of the word should have been passed
            float missed = 0;
            for (int k = 1; k < m - 1; k++) missed += Math.max(0, near(path, points, corners[k * 2], corners[k * 2 + 1]) - 0.2f);
            // where the finger came down and where it left say the most
            float cost = off * 5 + shape * 3.5f + missed * 2.5f + Math.abs(length - len) * 0.5f
                    + 1.5f * (sq(sx - corners[0]) + sq(sy - corners[1])) + 2 * (sq(ex - corners[m * 2 - 2]) + sq(ey - corners[m * 2 - 1]));
            // a sharp turn of the finger is nearly always at a letter
            for (float[] t : turns) {
                float d = 9;
                for (int k = 0; k < m; k++) d = Math.min(d, sq(t[0] - corners[k * 2]) + sq(t[1] - corners[k * 2 + 1]));
                cost += t[2] * Math.min(2, Math.max(0, d - 0.15f));
            }
            String w = from.word(i);
            if (mine.unwanted(w)) continue;
            float score = chance(w, from.q(i), likely) * 1.35f - cost;
            if (score <= bar[0]) continue;
            score -= 10 * warped(line, ideal);
            if (score <= bar[0]) continue;
            int at = 0;
            while (at + 1 < bar.length && score > bar[at + 1]) { bar[at] = bar[at + 1]; at++; }
            bar[at] = score;
            best.add(new Word(w, score, true));
        }
    }

    /** How far apart two lines are when each may run a little ahead of the other: a thumb does not move evenly. */
    private static float warped(float[] a, float[] b) {
        float[] last = new float[STEPS], now = new float[STEPS];
        for (int i = 0; i < STEPS; i++) {
            java.util.Arrays.fill(now, 1e9f);
            for (int j = Math.max(0, i - 5); j <= Math.min(STEPS - 1, i + 5); j++) {
                float from = i == 0 && j == 0 ? 0 : 1e9f;
                if (i > 0) from = Math.min(from, last[j]);
                if (j > 0) from = Math.min(from, now[j - 1]);
                if (i > 0 && j > 0) from = Math.min(from, last[j - 1]);
                now[j] = from + sq(a[i * 2] - b[j * 2]) + sq(a[i * 2 + 1] - b[j * 2 + 1]);
            }
            float[] spare = last;
            last = now;
            now = spare;
        }
        return last[STEPS - 1] / STEPS;
    }

    /** Where a line turns sharply: x, y and how much that says. */
    private static List<float[]> turns(float[] line) {
        List<float[]> out = new ArrayList<>();
        float[] angle = new float[STEPS];
        for (int i = 2; i < STEPS - 2; i++) {
            float ax = line[i * 2] - line[i * 2 - 4], ay = line[i * 2 + 1] - line[i * 2 - 3];
            float bx = line[i * 2 + 4] - line[i * 2], by = line[i * 2 + 5] - line[i * 2 + 1];
            double n = Math.hypot(ax, ay) * Math.hypot(bx, by);
            if (n > 1e-6) angle[i] = (float) Math.acos(Math.max(-1, Math.min(1, (ax * bx + ay * by) / n)));
        }
        for (int i = 2; i < STEPS - 2; i++)
            if (angle[i] > 1 && angle[i] >= angle[i - 1] && angle[i] > angle[i + 1])
                out.add(new float[]{line[i * 2], line[i * 2 + 1], Math.min(1, angle[i] - 0.7f)});
        return out;
    }

    private static float near(float[] p, int n, float x, float y) {
        float best = 99;
        for (int i = 0; i + 1 < n; i++) {
            float ax = p[i * 2], ay = p[i * 2 + 1], bx = p[i * 2 + 2] - ax, by = p[i * 2 + 3] - ay, l = bx * bx + by * by;
            float t = l == 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * bx + (y - ay) * by) / l));
            best = Math.min(best, sq(ax + t * bx - x) + sq(ay + t * by - y));
        }
        return best;
    }

    /** Evenly spaced points along a line. Returns its length. */
    private static float even(float[] p, int n, float[] out) {
        float all = 0;
        for (int i = 1; i < n; i++) all += (float) Math.hypot(p[i * 2] - p[i * 2 - 2], p[i * 2 + 1] - p[i * 2 - 1]);
        float gone = 0;
        int seg = 1;
        float len = n > 1 ? (float) Math.hypot(p[2] - p[0], p[3] - p[1]) : 0;
        int steps = out.length / 2;
        for (int k = 0; k < steps; k++) {
            float want = all * k / (steps - 1);
            while (seg < n - 1 && gone + len < want) {
                gone += len;
                seg++;
                len = (float) Math.hypot(p[seg * 2] - p[seg * 2 - 2], p[seg * 2 + 1] - p[seg * 2 - 1]);
            }
            float t = len == 0 ? 0 : Math.max(0, Math.min(1, (want - gone) / len));
            out[k * 2] = p[seg * 2 - 2] + t * (p[seg * 2] - p[seg * 2 - 2]);
            out[k * 2 + 1] = p[seg * 2 - 1] + t * (p[seg * 2 + 1] - p[seg * 2 - 1]);
        }
        return all;
    }

    // ---------- learning ----------
    List<String> learned() { return mine.learned(english, greek); }

    /** Learns a finished word in the form it has in the middle of a sentence. */
    void learn(String[] before, String word, int times) {
        word = word.replace('\u2019', '\'');
        if (!Mine.isWord(word)) return;
        mine.learn(before[1], before[0], settle(word, before[0]), times);
    }

    String settle(String word, String before) {
        String low = word.toLowerCase(Locale.ROOT);
        Words b = base(Words.isGreek(word));
        if (low.equals(word) || b == null) return word;
        boolean shouting = word.length() > 2 && word.equals(word.toUpperCase(Locale.ROOT));
        if ("^".equals(before) || before == null || shouting) {
            low = sigma(low);
            // the capital only says that a sentence began, unless it is a name we know
            if (mine.count(word) == 0 && !exact(b, word, low)) return low;
        }
        return word;
    }

    private static boolean exact(Words b, String word, String low) { return b.known(word) > b.known(low); }

    /** Learns from a whole piece of text, such as a dictation. */
    void read(String text) {
        for (int i = 0; i < text.length(); ) {
            if (!inWord(text.charAt(i))) { i++; continue; }
            int from = i;
            while (i < text.length() && inWord(text.charAt(i))) i++;
            String w = text.substring(from, i);
            // (spelled by the speech model, so worth more than a typed one)
            if (Mine.isWord(w)) learn(before(text.substring(Math.max(0, from - 80), from)), w, 2);
        }
    }

    // ---------- spelling details ----------
    private static final String SOUNDS = "aeiou\u03B9\u03B7\u03C5\u03BF\u03C9";

    private static boolean soundsSame(char a, char b) {
        String i = "\u03B9\u03B7\u03C5", o = "\u03BF\u03C9";
        return i.indexOf(a) >= 0 && i.indexOf(b) >= 0 || o.indexOf(a) >= 0 && o.indexOf(b) >= 0;
    }

    /** Greek words end in the other s. */
    static String sigma(String w) {
        int n = w.length() - 1;
        return n > 0 && w.charAt(n) == '\u03C3' ? w.substring(0, n) + '\u03C2' : w;
    }

    static String capital(String s) {
        return s.isEmpty() || Character.isUpperCase(s.charAt(0)) ? s : s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }

    private static String dress(String w, String like, boolean shouting) {
        if (shouting) return (Words.isGreek(w) ? Words.plain(w) : w).toUpperCase(Locale.ROOT); // Greek capitals have no accents
        return Character.isUpperCase(like.charAt(0)) ? capital(w) : w;
    }

    private static float sq(float v) { return v * v; }
}
