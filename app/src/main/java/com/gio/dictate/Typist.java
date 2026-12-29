package com.gio.dictate;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns key taps and swipes into text: spaces, corrections, suggestions and taking them back.
 * What is in the text box is always read back from the box, so it also works on dictated words.
 */
final class Typist {
    private static final String FILE = "typing.txt";
    private static final String ENDS = ".,!?:;)\u2026\u0387"; // these belong right after a word

    /** Shared by every opening of the keyboard. Null until the word lists have been read. */
    static volatile Brain brain;
    private static boolean loading;

    private final DictateIME ime;
    private final LetterPanel panel;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable look = this::look;

    private String tapped = ""; // the word as typed since the last space, to match it to where fingers landed
    private final float[] spots = new float[80];
    private int spotCount; // -1 when the word was not typed here
    private boolean ownSpace; // the space before the cursor was put there by us
    private long spaceAt;
    private String before = "", fixedFrom = "", fixedTo = ""; // the last correction, so backspace can take it back
    private String swiped = ""; // the last swipe, with its space, while it can still be swapped
    private String swipedWord = "";
    private List<String> others = new ArrayList<>();

    Typist(DictateIME ime, LetterPanel panel) { this.ime = ime; this.panel = panel; }

    // ---------- word lists ----------
    /** Reads the word lists in the background. ready runs on the main thread, also when they were there already. */
    static void load(Context c, Runnable ready) {
        final Context app = c.getApplicationContext();
        final Handler ui = new Handler(Looper.getMainLooper());
        final boolean el = Prefs.greek(app);
        final Brain now = brain;
        if (now != null && (!el || now.hasGreek())) { ui.post(ready); return; }
        synchronized (Typist.class) {
            if (loading) return;
            loading = true;
        }
        new Thread(() -> {
            try {
                final Words greek = el ? words(app, "el") : null;
                if (now != null) {
                    ui.post(() -> { now.addGreek(greek); ready.run(); });
                    return;
                }
                final Brain b = new Brain(words(app, "en"), greek);
                File f = new File(app.getFilesDir(), FILE);
                if (f.exists()) {
                    b.mine.load(Words.read(new FileInputStream(f)));
                    b.leanX = Prefs.sp(app).getFloat("lean_x", 0);
                    b.leanY = Prefs.sp(app).getFloat("lean_y", 0);
                }
                else { // the first time, start from what has been dictated
                    org.json.JSONArray h = new org.json.JSONArray(Prefs.sp(app).getString(Prefs.HISTORY, "[]"));
                    for (int i = h.length() - 1; i >= 0; i--) b.read(h.getString(i));
                }
                ui.post(() -> { brain = b; ready.run(); });
            } catch (Throwable t) {
                Prefs.sp(app).edit().putString(Crash.LAST, Crash.trace(t)).apply(); // typing still works without help
            } finally {
                synchronized (Typist.class) { loading = false; }
            }
        }).start();
    }

    private static Words words(Context c, String lang) throws java.io.IOException {
        Words w = new Words(Words.read(c.getAssets().open(lang + ".words")));
        w.addPairs(Words.read(c.getAssets().open(lang + ".pairs")));
        return w;
    }

    private static final Object SAVING = new Object();

    static void save(Context c, java.util.concurrent.Executor pool) {
        final Brain b = brain;
        if (b == null || !b.mine.changed) return;
        Prefs.sp(c).edit().putFloat("lean_x", b.leanX).putFloat("lean_y", b.leanY).apply();
        final byte[] data = b.mine.save().getBytes(StandardCharsets.UTF_8);
        final File to = new File(c.getFilesDir(), FILE), part = new File(c.getFilesDir(), FILE + ".new");
        pool.execute(() -> {
            synchronized (SAVING) {
                try (FileOutputStream o = new FileOutputStream(part)) {
                    o.write(data);
                } catch (java.io.IOException e) {
                    return;
                }
                part.renameTo(to); // never leaves half a file behind
            }
        });
    }

    static void forgetAll(Context c) {
        Brain b = brain;
        if (b != null) b.mine.clear();
        try (FileOutputStream o = new FileOutputStream(new File(c.getFilesDir(), FILE))) {
            o.flush(); // an empty file, so the dictation history is not read in again
        } catch (java.io.IOException ignored) {
        }
    }

    // ---------- the text box ----------
    private static String str(CharSequence s) { return s == null ? "" : s.toString(); }
    private InputConnection ic() { return ime.getCurrentInputConnection(); }
    private String behind(int n) { InputConnection ic = ic(); return ic == null ? "" : str(ic.getTextBeforeCursor(n, 0)); }
    private String ahead(int n) { InputConnection ic = ic(); return ic == null ? "" : str(ic.getTextAfterCursor(n, 0)); }

    private static String head(String s) {
        int i = s.length();
        while (i > 0 && Brain.inWord(s.charAt(i - 1))) i--;
        return s.substring(i);
    }

    private static String tail(String s) {
        int i = 0;
        while (i < s.length() && Brain.inWord(s.charAt(i))) i++;
        return s.substring(0, i);
    }

    /** Boxes with ordinary writing in them: not passwords, addresses, numbers or code. */
    boolean smart() {
        EditorInfo ei = ime.getCurrentInputEditorInfo();
        if (ei == null || ime.isPrivateField()) return false;
        int cls = ei.inputType & InputType.TYPE_MASK_CLASS, var = ei.inputType & InputType.TYPE_MASK_VARIATION;
        return cls == InputType.TYPE_CLASS_TEXT && (ei.inputType & InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) == 0
                && var != InputType.TYPE_TEXT_VARIATION_URI && var != InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                && var != InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS;
    }

    void begin() {
        startWord();
        done = redo = null;
        dropped = null;
        ownSpace = markLast = false;
        spaceAt = 0;
        fixedTo = swiped = kept = "";
        Brain b = brain;
        if (b != null) b.mine.give(Prefs.sp(ime).getString(Prefs.VOCAB, Prefs.DEF_VOCAB));
    }

    private String kept = ""; // put back by hand, so not to be corrected again right away

    private void startWord() { tapped = ""; spotCount = 0; }

    private boolean markLast; // a ? or ! or , was the last key

    /** "you?" and then a letter: the space was forgotten. Not in "a.com/?q" and the like, and never after a full stop. */
    private boolean gapAfterMark() { return markLast && !marks().isEmpty() && !Brain.inWord((ahead(1) + " ").charAt(0)); }

    /** The next letter starts a sentence, though there is no space yet. */
    boolean newSentence() { return gapAfterMark() && !marks().endsWith(","); }

    /** The ?, ! or , at the end of an ordinary word, or nothing. */
    private String marks() {
        if (!smart()) return "";
        String b = behind(60);
        int end = b.length(), i = end;
        while (i > 0 && "?!,;".indexOf(b.charAt(i - 1)) >= 0) i--;
        if (i == end || i == 0 || !Character.isLetter(b.charAt(i - 1))) return "";
        boolean greek = Character.UnicodeBlock.of(b.charAt(i - 1)) == Character.UnicodeBlock.GREEK;
        if (!greek && b.indexOf(';', i) >= 0) return ""; // a question mark in Greek only
        int from = i;
        while (from > 0 && Brain.inWord(b.charAt(from - 1))) from--;
        return from == 0 || Character.isWhitespace(b.charAt(from - 1)) || "(\"\u201C".indexOf(b.charAt(from - 1)) >= 0 ? b.substring(i) : "";
    }

    private void moveOn() { fixedTo = swiped = ""; }

    // ---------- keys ----------
    /** x, y: where the finger landed, in key widths. */
    void letter(String ch, float x, float y) {
        InputConnection ic = ic();
        if (ic == null) return;
        ic.commitText(gapAfterMark() ? " " + ch : ch, 1);
        markLast = false;
        moveOn();
        ownSpace = false;
        spaceAt = 0;
        if (spotCount >= 0 && Words.plain(ch.charAt(0)) != 0) {
            if (spotCount < 39) { spots[spotCount * 2] = x; spots[spotCount * 2 + 1] = y; spotCount++; } else spotCount = -1;
        }
        tapped += ch;
        letterAt = System.currentTimeMillis();
        refresh();
    }

    /** Anything that is not a letter or a space. */
    void symbol(String ch) {
        InputConnection ic = ic();
        if (ic == null) return;
        spaceAt = 0;
        markLast = false;
        if (ch.equals("'")) { letter(ch, 0, 0); return; }
        markLast = "?!,;".contains(ch);
        if (!smart() || ch.length() > 1 || ENDS.indexOf(ch.charAt(0)) < 0) {
            ic.commitText(ch, 1);
            moveOn();
            ownSpace = false;
            startWord();
            refresh();
            return;
        }
        ic.beginBatchEdit();
        String b = behind(2);
        // a space of ours, or one typed before noticing that the sentence ends here
        boolean ours = b.endsWith(" ") && (ownSpace || ".,!?".contains(ch) && b.length() == 2 && Character.isLetterOrDigit(b.charAt(0)));
        if (ours) ic.deleteSurroundingText(1, 0); else finishWord(ch);
        String next = ahead(1);
        boolean gap = ours && (next.isEmpty() || !Character.isWhitespace(next.charAt(0)));
        ic.commitText(gap ? ch + " " : ch, 1);
        ic.endBatchEdit();
        ownSpace = gap;
        if (ours) moveOn();
        startWord();
        refresh();
    }

    void space() {
        InputConnection ic = ic();
        if (ic == null) return;
        long now = System.currentTimeMillis();
        if (!smart()) { // two quick spaces still make a full stop, except in a password
            String b = behind(2);
            if (now - spaceAt < 500 && !ime.isPrivateField() && fullStop(ic, b)) return;
            ic.commitText(" ", 1);
            spaceAt = now;
            startWord();
            return;
        }
        String b = behind(2);
        if (now - spaceAt < 500 && fullStop(ic, b)) { refresh(); return; }
        if (ownSpace && b.endsWith(" ")) { // there is a space already, and the next one makes a full stop
            ownSpace = false;
            spaceAt = now;
            moveOn();
            refresh();
            return;
        }
        ic.beginBatchEdit();
        finishWord(" ");
        ic.commitText(" ", 1);
        ic.endBatchEdit();
        ownSpace = false;
        spaceAt = now;
        startWord();
        refresh();
    }

    private boolean fullStop(InputConnection ic, String b) {
        if (b.length() < 2 || b.charAt(1) != ' ' || !Character.isLetterOrDigit(b.charAt(0))) return false;
        ic.beginBatchEdit();
        ic.deleteSurroundingText(1, 0);
        ic.commitText(". ", 1);
        ic.endBatchEdit();
        spaceAt = 0;
        ownSpace = false;
        moveOn();
        startWord();
        return true;
    }

    void enter() {
        InputConnection ic = ic();
        if (ic != null && smart()) finishWord("");
        ime.enter();
        begin();
        refresh();
    }

    /** The word is done: put right what was mistyped, and learn it. end is what comes right after it. */
    private void finishWord(String end) {
        moveOn();
        Brain br = brain;
        InputConnection ic = ic();
        if (br == null || ic == null || !str(ic.getSelectedText(0)).isEmpty()) return;
        String all = behind(90), word = head(all);
        if (late(all, word)) { // the app is a letter or two behind: go by what was tapped
            all = all.substring(0, all.length() - word.length()) + tapped;
            word = tapped;
        }
        if (word.isEmpty() || !tail(ahead(1)).isEmpty()) return;
        String rest = all.substring(0, all.length() - word.length());
        // part of an address, a handle or a file name
        boolean joined = false;
        if (!rest.isEmpty() && "@/\\#_.".indexOf(rest.charAt(rest.length() - 1)) >= 0) {
            joined = rest.endsWith(".") && forgottenSpace(br, rest, word);
            if (!joined && !rest.endsWith(" .") && !rest.equals(".")) return;
        }
        String[] ctx = Brain.before(rest);
        String now = word;
        int times = 1;
        if (Prefs.sp(ime).getBoolean(Prefs.AUTO_FIX, true) && word.equals(tapped)
                && !Saved.hasWord(ime, word)) { // the name of a saved message is never a typing mistake
            Brain.Answer a = br.look(word, touches(), panel.keys(), ctx, false);
            if (a.fix != null && !word.equals(kept)) now = a.fix;
            else if (!a.known && a.alone && word.length() > 2) // a name is learned at once, any other new word the second time
                times = Character.isUpperCase(word.charAt(0)) && ctx[0] != null && !"^".equals(ctx[0]) ? Mine.REAL : Mine.REAL / 2;
            br.landed(now, touches(), panel.keys());
        }
        if (now.equals(word) && word.equals(tapped)) now = Brain.sigma(word);
        if (ime.mayRemember() && word.equals(tapped)) {
            if (redo != null && redo[0].equals(rest)) {
                if (near(redo[1], word) || near(redo[2], word)) {
                    br.mine.typedOver(redo[1], now);
                    if (!redo[2].equals(redo[1]) && !redo[2].equals(now)) br.mine.unlearn(redo[2]);
                }
                redo = null;
            }
            done = new String[]{rest, word, now};
        }
        if (joined && !word.equals(kept)) now = " " + Brain.capital(now);
        if (!now.equals(word)) {
            ic.deleteSurroundingText(word.length(), 0);
            ic.commitText(now, 1);
            if (!now.equals(Brain.sigma(word))) {
                before = rest;
                fixedFrom = Brain.sigma(word);
                fixedTo = now + end;
            }
        }
        if (ime.mayRemember() && word.equals(tapped)) for (String w : now.trim().split(" ")) br.learn(ctx, w, times);
    }

    private static final java.util.Set<String> SITES = new java.util.HashSet<>(java.util.Arrays.asList(("com au net org io co app uk gr info "
            + "gov edu me tv ai html pdf jpg png doc docx xls csv txt zip apk site store shop online dev page link live cloud tech "
            + "biz us nz eu ly to be in it is no so my").split(" ")));

    /** "good.actually": two everyday words with only a full stop between them, and not a web address or a file. */
    private static boolean forgottenSpace(Brain br, String rest, String word) {
        String first = head(rest.substring(0, rest.length() - 1));
        int from = rest.length() - 1 - first.length();
        return first.length() > 1 && word.length() > 2 && (from == 0 || Character.isWhitespace(rest.charAt(from - 1)))
                && !SITES.contains(word.toLowerCase(Locale.ROOT)) && br.ordinary(first) && br.meansWord(word);
    }

    private long letterAt;
    /** The last word finished: what was in front of it, as typed, as it came out. */
    private String[] done, redo;
    /** A swiped word that was just taken out again, and the other words that swipe could have been. */
    private String dropped;
    private List<String> droppedOthers;

    /** Alike enough that one was meant where the other stands: a slip or two apart. */
    private static boolean near(String a, String b) {
        a = Words.plain(a);
        b = Words.plain(b);
        if (a.length() < 2 || b.length() < 2 || Math.abs(a.length() - b.length()) > 2) return false;
        int[] row = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) row[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int above = row[j];
                row[j] = Math.min(Math.min(above, row[j - 1]) + 1, diagonal + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                diagonal = above;
            }
        }
        return row[b.length()] <= (Math.min(a.length(), b.length()) < 4 ? 1 : 2);
    }

    /** Some apps answer with the text as it was a moment ago when someone types fast. */
    private boolean late(String all, String word) {
        return spotCount > 0 && !word.equals(tapped) && typing() && (tapped.startsWith(word) || word.startsWith(tapped));
    }

    /** A key was hit so recently that the app may not have caught up with it. */
    private boolean typing() { return System.currentTimeMillis() - letterAt < 1200; }

    private float[] touches() {
        return spotCount <= 0 ? null : java.util.Arrays.copyOf(spots, spotCount * 2);
    }

    /** Takes back a correction or a whole swiped word. False when an ordinary backspace is wanted. */
    boolean backspace() {
        markLast = false;
        ownSpace = false;
        spaceAt = 0;
        InputConnection ic = ic();
        boolean done = false;
        // the finger has gone back to the word just finished: what replaces it says what was meant
        if (this.done != null) {
            String b = behind(90), was = this.done[0] + this.done[2];
            if (b.startsWith(was) && b.length() <= was.length() + 1) { redo = this.done; this.done = null; }
        }
        if (ic != null && !fixedTo.isEmpty() && behind(fixedTo.length()).equals(fixedTo)) {
            swap(ic, fixedTo.length(), 0, fixedFrom);
            tapped = kept = fixedFrom;
            spotCount = -1;
            if (brain != null && ime.mayRemember()) {
                brain.learn(Brain.before(before), fixedFrom, Mine.REAL); // they meant it
                brain.mine.unlearn(fixedTo.trim());
                brain.mine.unfix(fixedFrom);
            }
            redo = null; // taking a correction back is a lesson already
            if (brain != null) {
            }
            done = true;
        } else if (ic != null && !swiped.isEmpty() && behind(swiped.length()).equals(swiped)) {
            ic.deleteSurroundingText(swiped.length(), 0);
            if (brain != null) brain.mine.unlearn(swipedWord);
            dropped = swipedWord;
            droppedOthers = others;
            startWord();
            done = true;
        }
        moveOn();
        if (!done) {
            // keep the finger spots in step with the letters that are left
            if (!tapped.isEmpty()) {
                if (spotCount > 0 && Words.plain(tapped.charAt(tapped.length() - 1)) != 0) spotCount--;
                tapped = tapped.substring(0, tapped.length() - 1);
                letterAt = System.currentTimeMillis();
            }
        }
        refresh();
        return done;
    }

    private static void swap(InputConnection ic, int back, int on, String with) {
        ic.beginBatchEdit();
        ic.deleteSurroundingText(back, on);
        ic.commitText(with, 1);
        ic.endBatchEdit();
    }

    /** capital: 0 as it comes, 1 first letter, 2 all of it. */
    /** False when it looks like no word at all. */
    boolean swipe(float[] path, int points, boolean greek, int capital) {
        Brain br = brain;
        InputConnection ic = ic();
        if (br == null || ic == null) return false;
        ic.beginBatchEdit();
        if (!head(behind(60)).isEmpty() && !ownSpace) finishWord("");
        String all = behind(90);
        boolean gap = !all.isEmpty() && !Character.isWhitespace(all.charAt(all.length() - 1)) && "([{\"\u201C'@#/-".indexOf(all.charAt(all.length() - 1)) < 0;
        List<String> words = br.swipe(path, points, panel.keys(), Brain.before(gap ? all + " " : all), greek, capital == 1);
        if (capital == 2) for (int i = 0; i < words.size(); i++) words.set(i, words.get(i).toUpperCase(Locale.ROOT));
        moveOn();
        startWord();
        // a word chosen over another after an earlier swipe goes in front of it from then on
        for (int i = 1; i < words.size(); i++) if (br.mine.prefers(words.get(i), words.get(0))) { words.add(0, words.remove(i)); break; }
        // swiped again where the last one was deleted: that one was wrong and this one is what was meant
        if (dropped != null && !words.isEmpty() && ime.mayRemember() && droppedOthers.contains(words.get(0))) br.mine.chose(words.get(0), dropped);
        dropped = null;
        if (!words.isEmpty()) {
            String next = ahead(1);
            boolean room = next.isEmpty() || Brain.inWord(next.charAt(0));
            swipedWord = words.get(0);
            swiped = swipedWord + (room ? " " : "");
            ic.commitText((gap ? " " : "") + swiped, 1);
            others = words;
            ownSpace = room;
            spaceAt = 0;
            if (ime.mayRemember()) br.learn(Brain.before(gap ? all + " " : all), swipedWord, 1);
        }
        ic.endBatchEdit();
        refresh();
        return !words.isEmpty();
    }

    /** A suggestion was tapped. */
    void pick(String word) {
        InputConnection ic = ic();
        if (ic == null || word.isEmpty()) return;
        Brain br = brain;
        String all = behind(90), on = ahead(40);
        int back, over = 0;
        boolean asTyped = false;
        if (!swiped.isEmpty() && all.endsWith(swiped)) {
            back = swiped.length();
            if (br != null) br.mine.unlearn(swipedWord);
            if (br != null && ime.mayRemember()) br.mine.chose(word, swipedWord);
        } else {
            String h = head(all), t = tail(on);
            back = h.length();
            over = t.length();
            asTyped = word.equals(Brain.sigma(h)) && !h.isEmpty();
        }
        String rest = all.substring(0, all.length() - back), then = on.substring(over);
        boolean gap = then.isEmpty() || !Character.isWhitespace(then.charAt(0)) && ENDS.indexOf(then.charAt(0)) < 0;
        swap(ic, back, over, gap ? word + " " : word);
        moveOn();
        ownSpace = gap;
        spaceAt = 0;
        startWord();
        if (br != null && ime.mayRemember()) for (String w : word.split(" ")) br.learn(Brain.before(rest), w, asTyped ? Mine.REAL : 1);
        refresh();
    }

    /** The name of a saved message was typed, and the message tapped: it takes the place of its name. */
    void drop(Saved.Typed t) {
        Saved.Typed now = Saved.typed(ime, behind(90));
        if (now == null || !now.saved.text.equals(t.saved.text)) { refresh(); return; }
        moveOn();
        ownSpace = false;
        spaceAt = 0;
        startWord();
        ime.insertWhole(now.saved.text, now.length);
        refresh();
    }

    void forget(String word) {
        if (brain == null) return;
        brain.mine.forget(word);
        panel.note("Won't suggest \u201C" + word + "\u201D again");
    }

    // ---------- the suggestion bar ----------
    void refresh() {
        ui.removeCallbacks(look);
        // suggestions ask the app for its text, which can take a while: never in the way of the next key
        ui.postDelayed(look, System.currentTimeMillis() - letterAt < 250 ? 40 : 0);
    }

    private int waits;

    private void look() {
        if (panel.touched() && waits++ < 8) { ui.postDelayed(look, 30); return; }
        waits = 0;
        if (!panel.isShown() && panel.getVisibility() != android.view.View.VISIBLE) return;
        words();
        Saved.Typed saved = ic() == null || !smart() || !tail(ahead(1)).isEmpty() ? null : Saved.typed(ime, behind(90));
        panel.offer(saved);
        if (saved == null && ic() != null && smart() && tail(ahead(1)).isEmpty()) panel.emoji(Emoji.of(ime, lastWord()));
    }

    /** The word being typed, or the one just finished with a space. */
    private String lastWord() {
        String b = behind(40);
        if (typing() && !tapped.isEmpty() && !head(b).equals(tapped)) return tapped; // the app has not caught up
        return head(b.endsWith(" ") ? b.substring(0, b.length() - 1) : b);
    }

    /** The emoji was tapped: it goes after the word, which stays. */
    void addEmoji(String emoji) {
        InputConnection ic = ic();
        if (ic == null) return;
        ic.beginBatchEdit();
        if (!head(behind(60)).isEmpty()) finishWord(" ");
        String b = behind(1);
        ic.commitText((b.isEmpty() || Character.isWhitespace(b.charAt(0)) ? "" : " ") + emoji + " ", 1);
        ic.endBatchEdit();
        moveOn();
        startWord();
        ownSpace = true;
        spaceAt = 0;
        refresh();
    }

    private void words() {
        Brain br = brain;
        InputConnection ic = ic();
        if (br == null || ic == null || !smart()) { panel.suggest(null, null, null, false); return; }
        String all = behind(90), h = head(all), t = tail(ahead(40));
        if (late(all, h)) { all = all.substring(0, all.length() - h.length()) + tapped; h = tapped; }
        if (!h.equals(tapped) && spotCount > 0 && typing()) { // still catching up: decide once it has
            ui.postDelayed(look, 150);
            return;
        }
        if (!h.equals(tapped)) { tapped = h; spotCount = h.isEmpty() ? 0 : -1; } // the cursor was moved
        if (!swiped.isEmpty() && all.endsWith(swiped)) { // other readings of the last swipe
            panel.suggest(get(others, 1), get(others, 0), get(others, 2), false);
            return;
        }
        String word = h + t, rest = all.substring(0, all.length() - h.length());
        if (word.isEmpty()) {
            Brain.Answer n = br.next(Brain.before(all), panel.greek() && br.hasGreek(), panel.capitals());
            panel.suggest(get(n.words, 1), get(n.words, 0), get(n.words, 2), false);
            return;
        }
        Brain.Answer a = br.look(word, t.isEmpty() ? touches() : null, panel.keys(), Brain.before(rest), !t.isEmpty());
        List<String> w = a.words;
        String typed = Brain.sigma(word);
        boolean fixing = a.fix != null && Prefs.sp(ime).getBoolean(Prefs.AUTO_FIX, true) && spotCount >= 0 && !word.equals(kept)
                && !Saved.hasWord(ime, word);
        // what was typed is always on offer, so a correction can be refused before it happens
        w.remove(typed);
        if (a.known) w.add(w.isEmpty() || typed.length() > 1 ? 0 : 1, typed);
        if (a.known) panel.suggest(get(w, 1), get(w, 0), get(w, 2), false);
        else panel.suggest(typed, get(w, 0), get(w, 1), fixing);
    }

    private static String get(List<String> l, int i) { return i < l.size() ? l.get(i) : null; }
}
