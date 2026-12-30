package com.gio.dictate;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.InsetDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/** The full keyboard: letters in English and Greek with suggestions and swiping, numbers, symbols and emoji. */
final class LetterPanel extends LinearLayout {
    static final int LETTERS = 0, NUMBERS = 1, SYMBOLS = 2, EMOJI = 3, PASTE = 4, NUMPAD = 5;
    private static final String[][] PAGES = {null,
            {"1234567890", "@#$_&-+()/", "*\"':;!?"},
            {"~`|^=<>[]", "{}%\\\u20AC\u00A3\u00B0\u2022", "\u00A9\u2026\u00BF\u00A1\u00D7\u00F7,"}};

    /** The signs above the letters, by place: the same ones as on SwiftKey, for both alphabets. */
    private static final String[] SIGNS = {"%^~|[]<>{}", "@#&*-+=()", "_$\"':;/"};

    /** Other forms of a letter, offered after its sign. */
    private static final HashMap<String, String> FORMS = new HashMap<>();
    static {
        for (String s : new String[]{"e\u00E9\u00E8\u00EA", "u\u00FC\u00FA", "i\u00ED\u00EF", "o\u00F3\u00F6", "a\u00E1\u00E0\u00E4", "s\u00DF", "c\u00E7", "n\u00F1", "\u03B5\u03AD", "\u03C5\u03CD\u03CB\u03B0", "\u03B9\u03AF\u03CA\u0390", "\u03BF\u03CC", "\u03B1\u03AC", "\u03B7\u03AE", "\u03C9\u03CE"})
            FORMS.put(s.substring(0, 1), s.substring(1));
    }



    // the look of the keys
    static final int BACK = 0xFF1B1E29;
    private static final int KEY = 0xFF3A3A41, DIGIT = 0xFF2C2D34, WORDS = 0xFF33343C, LINE = 0xFF0A0B0F, FAINT = 0xFF85878F;

    private final DictateIME ime;
    final Typist typist;
    private final Overlay over;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final int rowHeight, tallRow, digitHeight; // letters, the other pages, and the numbers on top
    private final boolean wide;
    private final LinearLayout keys; // everything under the suggestion bar
    private final TextView[] slots = new TextView[3];
    private final LinearLayout words;
    private final TextView note;
    private boolean noteStays;
    private final Runnable noteOff = () -> note(null);

    private final java.util.List<Key> letters = new java.util.ArrayList<>();
    private ImageView shiftKey;
    private int page = -1, shift; // shift: 0 off, 1 next letter, 2 locked
    private boolean greek, builtGreek, builtTwo;
    private long shiftAt;
    private boolean follow; // pick the language from the text when the letters open next
    private Brain.Keys map; // where the letters really are
    private int mapWidth;
    private float unit = 1; // one key width

    /** The finger that is typing right now. */
    private Key held;
    private boolean swiping;
    private float downX, downY, restX, restY; // rest: where the finger last stayed
    private float[] path = new float[256];
    private int points;
    private final Runnable holding = this::openChoices;

    private boolean split; // two halves, one under each thumb
    private static final float GAP = 3; // between the halves, in keys

    LetterPanel(Context c, DictateIME ime, Overlay over, int height, boolean wide, boolean digits, boolean split) {
        super(c);
        this.split = split;
        this.ime = ime;
        this.over = over;
        this.wide = wide;
        int toolHeight = wide ? 0 : ime.dp(38), barHeight = ime.dp(wide ? 34 : 38);
        digitHeight = digits && !wide ? ime.dp(38) : 0;
        rowHeight = (height - toolHeight - barHeight - digitHeight) / 4;
        tallRow = rowHeight + digitHeight / 4;
        this.typist = new Typist(ime, this);
        setOrientation(VERTICAL);
        greek = Prefs.sp(c).getBoolean("letters_greek", false);

        ImageView paste = ime.iconKey(R.drawable.ic_paste, 0, "Paste");
        paste.setOnClickListener(v -> post(() -> open(page == PASTE ? LETTERS : PASTE)));
        bar = new LinearLayout(c);
        if (wide) { // no room for a row of tools
            ImageView mic = ime.iconKey(R.drawable.ic_mic, 0, "Talk");
            mic.setColorFilter(DictateIME.GREEN);
            mic.setOnClickListener(v -> ime.talkFromLetters());
            mic.setOnLongClickListener(v -> { ime.toVoice(); return true; });
            bar.addView(mic, new LayoutParams(ime.dp(48), -1));
        } else {
            addView(tools = tools(paste), new LayoutParams(-1, toolHeight));
        }
        bar.setBackgroundColor(WORDS);
        words = new LinearLayout(c);
        for (int i = 0; i < 3; i++) {
            TextView s = slots[i] = ime.textKey("", 16, DictateIME.LIGHT);
            ime.flat(s);
            s.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            s.setPadding(ime.dp(4), 0, ime.dp(4), 0);
            s.setOnClickListener(v -> {
                Object w = v.getTag();
                if (w == null) return;
                if (w instanceof Saved.Typed) typist.drop((Saved.Typed) w);
                else if (w instanceof EmojiOffer) typist.addEmoji(((EmojiOffer) w).emoji);
                else typist.pick((String) w);
                afterEdit();
            });
            s.setOnLongClickListener(v -> { if (!(v.getTag() instanceof String)) return false; typist.forget((String) v.getTag()); return true; });
            words.addView(s, new LayoutParams(0, -1, 1));
        }
        bar.addView(words, new LayoutParams(0, -1, 1));
        note = ime.textKey("", 13, DictateIME.TEXT);
        ime.flat(note);
        note.setSingleLine(false);
        note.setMaxLines(2);
        note.setEllipsize(TextUtils.TruncateAt.END);
        note.setVisibility(GONE);
        note.setOnClickListener(v -> ime.onBannerTap());
        bar.addView(note, new LayoutParams(0, -1, 1));
        if (wide) bar.addView(paste, new LayoutParams(ime.dp(48), -1));
        addView(bar, new LayoutParams(-1, barHeight));
        keys = new LinearLayout(c);
        keys.setOrientation(VERTICAL);
        addView(keys, new LayoutParams(-1, 0, 1));
    }

    private final LinearLayout bar;
    private View tools;

    /** The row on top: talking first, then the other things that are not letters. */
    private View tools(ImageView paste) {
        LinearLayout row = new LinearLayout(getContext());
        row.setPadding(ime.dp(4), ime.dp(2), ime.dp(4), ime.dp(2));
        LinearLayout talk = new LinearLayout(getContext());
        talk.setGravity(Gravity.CENTER);
        talk.setBackground(ime.keyShape(DictateIME.GREEN, 17));
        talk.setContentDescription("Talk");
        ImageView mic = new ImageView(getContext());
        mic.setImageResource(R.drawable.ic_mic);
        mic.setColorFilter(DictateIME.INK);
        talk.addView(mic, new LayoutParams(ime.dp(20), ime.dp(20)));
        TextView word = new TextView(getContext());
        ime.look(word, "Talk", 15, DictateIME.INK);
        word.setBackground(null);
        word.setClickable(false);
        word.setOnTouchListener(null);
        word.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        word.setPadding(ime.dp(6), 0, 0, 0);
        talk.addView(word);
        talk.setOnClickListener(v -> ime.talkFromLetters());
        row.addView(talk, new LayoutParams(0, -1, 1.7f));
        ImageView screen = ime.iconKey(R.drawable.ic_wave, 0, "Talk screen");
        screen.setOnClickListener(v -> ime.toVoice());
        row.addView(screen, new LayoutParams(0, -1, 1));
        row.addView(paste, new LayoutParams(0, -1, 1));
        ImageView gear = ime.iconKey(R.drawable.ic_gear, 0, "Settings");
        gear.setOnClickListener(v -> ime.openSettings());
        if (Prefs.bigScreen(getContext())) {
            final ImageView halves = ime.iconKey(split ? R.drawable.ic_join : R.drawable.ic_split, 0, split ? "Unsplit" : "Split");
            halves.setOnClickListener(v -> post(() -> {
                split = !split;
                ime.splitTo(split);
                halves.setImageResource(split ? R.drawable.ic_join : R.drawable.ic_split);
                halves.setContentDescription(split ? "Unsplit" : "Split");
                drop();
                build(page);
                autoShift();
                typist.refresh();
            }));
            row.addView(halves, new LayoutParams(0, -1, 1));
        }
        row.addView(gear, new LayoutParams(0, -1, 1));
        ImageView out = ime.globeKey();
        ime.flat(out);
        row.addView(out, new LayoutParams(0, -1, 1));
        return row;
    }

    boolean greek() { return greek; }
    boolean capitals() { return shift > 0; }

    void open(int which) {
        drop();
        shiftAt = 0;
        boolean two = Prefs.greek(ime);
        fromTalk = false;
        tab = 0;
        if (which == LETTERS) {
            if (!two) greek = false;
            else if (follow) followText();
            follow = false;
        }
        if (which != page || which == EMOJI || which == PASTE || which == LETTERS && greek != builtGreek || two != builtTwo) build(which);
        shift = 0;
        autoShift();
        typist.refresh();
    }

    /** A new text box, or the cursor's surroundings changed for some other reason than typing here. */
    void begin() {
        drop();
        tintEnter();
        typist.begin();
        Typist.load(ime, typist::refresh);
        ui.removeCallbacks(lateShift);
        ui.postDelayed(lateShift, 220);
        follow = true;
    }

    /** Opens on the language of the words that are there already. */
    private void followText() {
        InputConnection ic = ime.getCurrentInputConnection();
        CharSequence b = ic == null ? null : ic.getTextBeforeCursor(40, 0);
        for (int i = b == null ? -1 : b.length() - 1; i >= 0; i--)
            if (Character.isLetter(b.charAt(i))) { greek = Words.isGreek(b.charAt(i)); return; }
    }

    // ---------- the keys ----------
    /** A key with the sign you get by holding it above the letter. */
    private final class Key extends TextView {
        final String ch, hold;
        final boolean isLetter;
        private final String above;
        private final android.graphics.drawable.Drawable icon;
        private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);

        /** hold: what holding it offers, the first one if you just let go. above: what is printed over it. */
        Key(String ch, String hold, String above) {
            super(ime);
            this.ch = ch;
            this.hold = hold;
            this.above = above;
            isLetter = Character.isLetter(ch.charAt(0));
            ime.look(this, ch, wide ? 19 : 23, 0xFFFFFFFF);
            setPadding(0, ime.dp(wide ? 6 : 12), 0, 0);
            if (!isLetter && !ch.equals(";")) ime.flat(this); else skin(this, KEY);
            small.setColor(FAINT);
            small.setTextSize(ime.dp(wide ? 9 : 12));
            small.setTextAlign(Paint.Align.CENTER);
            icon = !ch.equals(",") ? null : getResources().getDrawable(R.drawable.ic_mic, null).mutate();
            if (icon != null) icon.setTint(DictateIME.GREEN);
            setOnClickListener(v -> commit(this, midX(this), midY(this))); // used by screen readers
            setOnTouchListener((v, e) -> touch(this, e, 0));
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float x = getScrollX() + getWidth() / 2f, y = getScrollY();
            if (icon != null) {
                int r = ime.dp(wide ? 5 : 7), top = Math.round(y) + ime.dp(wide ? 2 : 6);
                icon.setBounds(Math.round(x) - r, top, Math.round(x) + r, top + 2 * r);
                icon.draw(c);
            } else c.drawText(above, x, y + ime.dp(wide ? 11 : 17), small);
        }
    }

    /** What a letter offers when held, from where it sits. */
    private Key letter(String ch, int row, int i) {
        String sign = String.valueOf(SIGNS[row].charAt(i)), digit = row == 0 ? String.valueOf((i + 1) % 10) : "";
        if (ch.equals(";")) return new Key(ch, ":" + sign + digit, ":");
        String forms = FORMS.containsKey(ch) ? FORMS.get(ch) : "";
        boolean number = digitHeight == 0 && row == 0; // the numbers have no row of their own
        return new Key(ch, (number ? digit + sign : sign + digit) + forms, number ? digit : sign);
    }

    private void skin(View v, int color) {
        android.graphics.drawable.StateListDrawable d = new android.graphics.drawable.StateListDrawable();
        d.addState(new int[]{android.R.attr.state_pressed}, face(0xFF55565F, DictateIME.GREEN));
        d.addState(new int[0], face(color, LINE));
        v.setBackground(d);
    }

    private android.graphics.drawable.Drawable face(int color, int edge) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(ime.dp(6));
        g.setStroke(ime.dp(1), edge);
        return g;
    }

    private void build(int which) {
        page = which;
        builtGreek = greek;
        builtTwo = Prefs.greek(ime);
        letters.clear();
        shiftKey = null;
        map = null;
        keys.removeAllViews();
        if (which == EMOJI) buildEmoji(); else if (which == PASTE) buildPaste(); else if (which == NUMPAD) buildPad(); else buildRows(which);
        bar.setVisibility(which == PASTE ? GONE : VISIBLE);
        if (tools != null) tools.setVisibility(which == PASTE ? GONE : VISIBLE);
        if (which != PASTE && which != NUMPAD) buildBottom(which); // those two have the whole space to themselves
    }

    private void buildRows(int which) {
        String[] rows = which == LETTERS ? greek ? Brain.GREEK : Brain.ENGLISH : PAGES[which];
        if (which == LETTERS && digitHeight > 0) {
            LinearLayout row = row(digitHeight);
            for (int i = 1; i <= 10; i++) {
                final String d = String.valueOf(i % 10);
                TextView k = ime.textKey(d, 19, 0xFFB9BBC4);
                skin(k, DIGIT);
                ime.onPress(k, () -> { typist.symbol(d); afterEdit(); });
                if (split && i == 6) gap(row);
                add(row, k, 1);
            }
        }
        for (int r = 0; r < 3; r++) {
            LinearLayout row = row(which == LETTERS ? rowHeight : tallRow);
            boolean inset = which == LETTERS && r == 1;
            View before = inset ? edge(row) : null;
            if (r == 2) {
                if (which == LETTERS) {
                    shiftKey = ime.iconKey(R.drawable.ic_shift, 0, "Shift");
                    ime.onPress(shiftKey, this::tapShift);
                    add(row, shiftKey, 1.5f);
                } else {
                    add(row, page(which == NUMBERS ? "=\\<" : "123", which == NUMBERS ? SYMBOLS : NUMBERS), 1.4f);
                }
            }
            Key first = null, last = null;
            // where the right hand starts: qwert|yuiop, asdfg|hjkl, zxcv|bnm
            int half = which != LETTERS ? (rows[r].length() + 1) / 2 : r == 2 ? 4 : 5;
            for (int i = 0; i < rows[r].length(); i++) {
                if (split && i == half) gap(row);
                final String ch = String.valueOf(rows[r].charAt(i));
                if (which == LETTERS) {
                    Key k = letter(ch, r, i);
                    letters.add(k);
                    add(row, k, 1);
                    if (first == null) first = k;
                    last = k;
                } else {
                    TextView k = ime.textKey(ch, 21, 0xFFFFFFFF);
                    skin(k, KEY);
                    ime.onPress(k, () -> { typist.symbol(ch); afterEdit(); });
                    add(row, k, 1);
                }
            }
            if (inset) { // no dead spots at the ends of the middle row
                lead(before, first);
                lead(edge(row), last);
            }
            if (r == 2) add(row, backKey(), which == LETTERS ? 1.5f : 1.4f);
        }
    }

    private ImageView backKey() {
        ImageView back = ime.iconKey(R.drawable.ic_back_line, 0, "Backspace");
        ime.backspace(back, typist::backspace, this::afterEdit);
        return back;
    }

    /** The same row as on SwiftKey: a big space bar, with everything else kept small around it. */
    private void buildBottom(int which) {
        LinearLayout row = row(which == LETTERS ? rowHeight : tallRow);
        boolean two = builtTwo && which == LETTERS;
        add(row, page(which == LETTERS ? "123" : "ABC", which == LETTERS ? NUMBERS : LETTERS), 1.05f);
        ImageView smile = ime.iconKey(R.drawable.ic_smile, 0, "Emoji");
        smile.setOnClickListener(v -> post(() -> open(page == EMOJI ? LETTERS : EMOJI)));
        add(row, smile, 1);
        add(row, new Key(",", "", ""), 1);
        TextView space = ime.textKey("GIOTATE", 12, 0xFFB9BBC4);
        if (two) space.setText(name(greek));
        skin(space, KEY);
        space.setContentDescription("Space");
        space.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        space.setPadding(0, 0, 0, ime.dp(wide ? 5 : 9));
        Runnable tap = () -> { typist.space(); afterEdit(); };
        if (two) ime.spaceBar(space, tap, new DictateIME.Slide() {
            @Override public void over(boolean on) { space.setText(name(greek != on)); }
            @Override public void done() { post(LetterPanel.this::swapLanguage); }
        });
        else ime.spaceBar(space, tap);
        if (split) { // a space bar for each thumb
            add(row, space, 2.45f);
            gap(row);
            TextView other = ime.textKey("", 12, 0xFFB9BBC4);
            skin(other, KEY);
            other.setContentDescription("Right space");
            if (two) ime.spaceBar(other, tap, new DictateIME.Slide() {
                @Override public void over(boolean on) { space.setText(name(greek != on)); }
                @Override public void done() { post(LetterPanel.this::swapLanguage); }
            });
            else ime.spaceBar(other, tap);
            add(row, other, 2);
        } else add(row, space, 4.45f);
        if (which == EMOJI) add(row, backKey(), 1.1f);
        else add(row, new Key(".", greek && which == LETTERS ? "!,.;" : "!,.?", greek && which == LETTERS ? ",;!" : ",!?"), 1);
        ImageView enter = ime.iconKey(R.drawable.ic_enter, 0, "Enter");
        enterKey = enter;
        tintEnter();
        ime.onPress(enter, () -> { typist.enter(); afterEdit(); });
        add(row, enter, 1.35f);
    }

    private ImageView enterKey;

    /** Green where it sends or searches, plain where it starts a new line. */
    private void tintEnter() {
        if (enterKey != null) enterKey.setColorFilter(ime.enterSends() ? DictateIME.GREEN : DictateIME.LIGHT);
    }

    /** On the space bar, with arrows to say that it slides. */
    private static CharSequence name(boolean greek) {
        android.text.SpannableString s = new android.text.SpannableString("\u2039   " + (greek ? "\u0395\u03BB\u03BB\u03B7\u03BD\u03B9\u03BA\u03AC" : "English") + "   \u203A");
        int n = s.length();
        s.setSpan(new android.text.style.ForegroundColorSpan(DictateIME.GREEN), 0, 1, 0);
        s.setSpan(new android.text.style.ForegroundColorSpan(DictateIME.GREEN), n - 1, n, 0);
        return s;
    }

    private int emojiTab = -1; // the recent ones, or a page number

    private void buildEmoji() {
        String recent = Prefs.sp(ime).getString("emoji_recent", "").trim();
        if (emojiTab < 0 && recent.isEmpty()) emojiTab = 0;
        if (emojiTab >= 0 && recent.isEmpty()) recent = null;
        final ScrollView scroll = new ScrollView(getContext());
        final LinearLayout grid = new LinearLayout(getContext());
        grid.setOrientation(VERTICAL);
        final LinearLayout tabs = new LinearLayout(getContext());
        final int first = recent == null || recent.isEmpty() ? 0 : -1;
        for (int i = first; i < Emoji.PAGES.length; i++) {
            final int page = i;
            TextView t = ime.textKey(i < 0 ? "\uD83D\uDD52" : Emoji.TABS[i], 17, 0xFFFFFFFF);
            ime.flat(t);
            t.setContentDescription(i < 0 ? "Recent emojis" : "Emojis " + i);
            t.setAlpha(i == emojiTab ? 1 : 0.45f);
            t.setOnClickListener(v -> {
                emojiTab = page;
                for (int k = 0; k < tabs.getChildCount(); k++) tabs.getChildAt(k).setAlpha(k == page - first ? 1 : 0.45f);
                fill(grid, page);
                scroll.scrollTo(0, 0);
            });
            tabs.addView(t, new LayoutParams(0, -1, 1));
        }
        keys.addView(tabs, new LayoutParams(-1, ime.dp(wide ? 28 : 36)));
        fill(grid, emojiTab);
        scroll.addView(grid);
        keys.addView(scroll, new LayoutParams(-1, tallRow * 3 - ime.dp(wide ? 28 : 36)));
    }

    private void fill(LinearLayout grid, int page) {
        grid.removeAllViews();
        List<String> all = page < 0 ? java.util.Arrays.asList(Prefs.sp(ime).getString("emoji_recent", "").trim().split(" "))
                : Emoji.page(ime, Emoji.PAGES[page]);
        LinearLayout row = null;
        int n = 0;
        for (String e : all) {
            if (e.isEmpty()) continue;
            if (n++ % 8 == 0) grid.addView(row = new LinearLayout(getContext()), new LayoutParams(-1, tallRow * 3 / 4));
            TextView k = ime.textKey(e, 25, 0xFFFFFFFF);
            ime.flat(k);
            k.setOnClickListener(v -> { typist.symbol(e); keepRecent(e); });
            row.addView(k, new LayoutParams(0, -1, 1));
        }
        while (row != null && n++ % 8 != 0) row.addView(new View(getContext()), new LayoutParams(0, -1, 1));
    }

    // ---------- saved messages and copied things ----------
    /** Opens from the talking screen, and goes back there once something is pasted. */
    void openPaste() {
        open(PASTE);
        fromTalk = true;
    }

    private boolean fromTalk;
    private int tab; // 0 not chosen since the page was opened, 1 copied, 2 saved messages

    private void buildPaste() {
        ScrollView scroll = new ScrollView(getContext());
        LinearLayout list = new LinearLayout(getContext());
        list.setOrientation(VERTICAL);
        list.setPadding(ime.dp(4), 0, ime.dp(4), 0);
        LinearLayout head = new LinearLayout(getContext());
        ImageView back = ime.iconKey(R.drawable.ic_arrow_back, 0, "Back");
        back.setOnClickListener(v -> post(() -> { if (fromTalk) ime.toVoice(); else open(LETTERS); }));
        head.addView(back, new LayoutParams(ime.dp(52), -1));
        keys.addView(head, new LayoutParams(-1, ime.dp(wide ? 38 : 46)));
        android.app.KeyguardManager lock = (android.app.KeyguardManager) ime.getSystemService(Context.KEYGUARD_SERVICE);
        if (lock != null && lock.isDeviceLocked()) { // anyone can pull up a keyboard on a locked phone
            list.addView(line("Unlock your phone to see saved messages and copied text"));
        } else {
            java.util.List<Saved> saved = Saved.all(ime);
            java.util.List<Clips> clips = Clips.all(ime);
            // the side used last, unless there is nothing on it
            boolean mine = Prefs.sp(ime).getBoolean("paste_saved", false) ? !saved.isEmpty() || clips.isEmpty()
                    : clips.isEmpty() && !saved.isEmpty();
            if (tab != 0) mine = tab == 2;
            head.addView(tab("Copied", 1, !mine), new LayoutParams(0, -1, 1));
            head.addView(tab("Saved messages", 2, mine), new LayoutParams(0, -1, 1.3f));
            head.addView(new View(getContext()), new LayoutParams(ime.dp(20), -1));
            if (mine) {
                for (Saved s : saved) {
                    TextView t = item(s.text);
                    android.text.SpannableString both = new android.text.SpannableString(s.name + "\n" + flat(s.text));
                    both.setSpan(new android.text.style.ForegroundColorSpan(DictateIME.GREEN), 0, s.name.length(), 0);
                    both.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, s.name.length(), 0);
                    t.setText(both);
                    list.addView(t, tall());
                }
                TextView add = line(saved.isEmpty() ? "Add a message you send often, like pickup info. Tap here"
                        : "Add or change saved messages");
                add.setTextColor(DictateIME.GREEN);
                add.setOnClickListener(v -> ime.openSettings());
                list.addView(add);
            } else {
                for (Clips k : clips) list.addView(clipRow(k), tall());
                if (clips.isEmpty()) list.addView(line(Clips.on(ime) ? "Things you copy show up here for a day"
                        : "Remembering what you copy is switched off in the settings"));
            }
        }
        scroll.addView(list);
        keys.addView(scroll, new LayoutParams(-1, 0, 1));
    }

    private TextView tab(String name, int which, boolean on) {
        TextView t = ime.textKey(name, 13, on ? DictateIME.GREEN : DictateIME.TEXT);
        ime.flat(t);
        t.setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        t.setOnClickListener(v -> post(() -> {
            tab = which;
            Prefs.sp(ime).edit().putBoolean("paste_saved", which == 2).apply();
            again();
        }));
        return t;
    }

    private View clipRow(Clips k) {
        LinearLayout row = new LinearLayout(getContext());
        row.setBackground(face(KEY, LINE));
        TextView text = item(k.text);
        ime.flat(text);
        row.addView(text, new LayoutParams(0, -1, 1));
        ImageView pin = ime.iconKey(R.drawable.ic_pin, 0, k.pinned ? "Unpin" : "Keep this one");
        pin.setColorFilter(k.pinned ? DictateIME.GREEN : 0xFF6F7A88);
        pin.setOnClickListener(v -> post(() -> {
            if (!Clips.pin(ime, k)) android.widget.Toast.makeText(ime, "That's the most you can pin. Unpin one first", android.widget.Toast.LENGTH_SHORT).show();
            again();
        }));
        row.addView(pin, new LayoutParams(ime.dp(44), -1));
        ImageView x = ime.iconKey(R.drawable.ic_close, 0, "Remove");
        x.setColorFilter(0xFF6F7A88);
        x.setOnClickListener(v -> post(() -> { Clips.remove(ime, k); again(); }));
        row.addView(x, new LayoutParams(ime.dp(44), -1));
        return row;
    }

    private void again() { if (page == PASTE) build(PASTE); }

    private static String flat(String s) {
        if (s.length() > 200) s = s.substring(0, 200);
        return s.trim().replaceAll("\\s+", " ");
    }

    private TextView item(String text) {
        TextView t = ime.textKey("", 14, DictateIME.LIGHT);
        t.setSingleLine(false);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        t.setPadding(ime.dp(12), 0, ime.dp(12), 0);
        t.setText(flat(text));
        skin(t, KEY);
        t.setOnClickListener(v -> post(() -> paste(text)));
        return t;
    }

    private void paste(String text) {
        typist.begin();
        ime.insertWhole(text, 0);
        if (fromTalk) ime.pasted(); else open(LETTERS);
    }

    private LayoutParams tall() {
        LayoutParams p = new LayoutParams(-1, ime.dp(48));
        p.setMargins(0, ime.dp(2), 0, ime.dp(2));
        return p;
    }

    private TextView line(String s) {
        TextView t = ime.textKey(s, 13, DictateIME.TEXT);
        ime.flat(t);
        t.setSingleLine(false);
        t.setGravity(Gravity.START);
        t.setPadding(ime.dp(8), ime.dp(8), ime.dp(8), ime.dp(8));
        return t;
    }

    private void keepRecent(String e) {
        StringBuilder b = new StringBuilder(e);
        int n = 1;
        for (String o : Prefs.sp(ime).getString("emoji_recent", "").split(" "))
            if (!o.isEmpty() && !o.equals(e) && n++ < 16) b.append(' ').append(o);
        Prefs.sp(ime).edit().putString("emoji_recent", b.toString()).apply();
    }

    private void swapLanguage() {
        greek = !greek;
        Prefs.sp(ime).edit().putBoolean("letters_greek", greek).apply();
        page = LETTERS;
        drop();
        build(LETTERS);
        showShift();
        typist.refresh();
    }

    private TextView page(String label, int to) {
        TextView k = ime.textKey(label, 15, DictateIME.LIGHT);
        ime.flat(k);
        // swapping pages removes this very key, so wait until its touch has finished
        k.setOnClickListener(v -> post(() -> open(to)));
        return k;
    }

    private LinearLayout row(int height) {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        keys.addView(row, new LayoutParams(-1, height));
        return row;
    }

    /** Keys touch each other, and only their picture is smaller: a finger between two keys still types. */
    private void add(LinearLayout row, View v, float weight) {
        int l = v.getPaddingLeft(), t = v.getPaddingTop(), b = v.getPaddingBottom();
        v.setBackground(new InsetDrawable(v.getBackground(), ime.dp(1), ime.dp(2), ime.dp(1), ime.dp(2)));
        v.setPadding(l, t, l, b);
        row.addView(v, new LayoutParams(0, -1, weight));
    }

    private void gap(LinearLayout row) {
        row.addView(new View(getContext()), new LayoutParams(0, -1, GAP));
    }

    /** Big digits for PINs, amounts and phone numbers. */
    private void buildPad() {
        EditorInfo ei = ime.getCurrentInputEditorInfo();
        boolean phone = ei != null && (ei.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_PHONE;
        String[][] pad = {{"1", "2", "3", null}, {"4", "5", "6", phone ? "+" : "-"}, {"7", "8", "9", phone ? "#" : ","},
                {"ABC", "0", phone ? "*" : ".", null}};
        int height = tallRow;
        for (int r = 0; r < 4; r++) {
            LinearLayout row = row(height);
            if (split) gap(row); // no halves here: the pad sits in the middle
            for (int i = 0; i < 4; i++) {
                final String ch = pad[r][i];
                if (ch == null) {
                    if (r == 0) add(row, backKey(), 1);
                    else {
                        ImageView enter = ime.iconKey(R.drawable.ic_enter, 0, "Enter");
                        enterKey = enter;
                        tintEnter();
                        ime.onPress(enter, () -> { typist.enter(); afterEdit(); });
                        add(row, enter, 1);
                    }
                } else if (ch.equals("ABC")) {
                    add(row, page(ch, LETTERS), 1.3f);
                } else {
                    TextView k = ime.textKey(ch, i < 3 ? 26 : 21, 0xFFFFFFFF);
                    skin(k, i < 3 && (r < 3 || i == 1) ? KEY : DIGIT);
                    ime.onPress(k, () -> { typist.symbol(ch); afterEdit(); });
                    add(row, k, i < 3 ? 1.3f : 1);
                }
            }
            if (split) gap(row);
        }
    }

    private View edge(LinearLayout row) {
        View v = new View(getContext());
        row.addView(v, new LayoutParams(0, -1, 0.5f));
        return v;
    }

    private void lead(View edge, Key to) {
        edge.setOnTouchListener((v, e) -> touch(to, e, v.getLeft() - to.getLeft()));
    }

    // ---------- fingers ----------
    private float nudgeX, nudgeY; // for the touch going on now

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        // a second finger comes down before the first is up: the first letter was meant to come first
        if (e.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
            if (held != null) finish();
            ime.spaceFirst();
        }
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // thumbs land a little off, always the same way: move the touch to where it was aimed
            Brain b = Typist.brain;
            measure();
            boolean aim = page == LETTERS && b != null && unit > 1 && e.getY() > keys.getTop() + ime.dp(6);
            nudgeX = aim ? Math.max(-0.15f, Math.min(0.15f, -b.leanX)) * unit : 0;
            nudgeY = aim ? Math.max(-0.3f, Math.min(0.3f, -b.leanY)) * unit : 0;
        }
        if (nudgeX == 0 && nudgeY == 0) return super.dispatchTouchEvent(e);
        e.offsetLocation(nudgeX, nudgeY);
        boolean used = super.dispatchTouchEvent(e);
        e.offsetLocation(-nudgeX, -nudgeY);
        return used;
    }

    private float midX(View k) { return k.getLeft() + k.getWidth() / 2f; }
    private float midY(View k) { return ((View) k.getParent()).getTop() + k.getHeight() / 2f; }

    /** x and y of a touch among the keys, wherever the event was delivered. */
    private boolean touch(Key k, MotionEvent e, int shiftX) {
        int a = e.getActionMasked(), p = e.getActionIndex();
        float ox = k.getLeft() + shiftX, oy = ((View) k.getParent()).getTop();
        if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
            if (held != null) finish();
            measure();
            held = k;
            swiping = false;
            points = 0;
            downX = ox + e.getX(p);
            downY = oy + e.getY(p);
            restX = downX;
            restY = downY;
            point(downX, downY);
            k.setPressed(true);
            k.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            note(noteStays ? note.getText().toString() : null);
            if (k.isLetter && !ime.isPrivateField()) bubble(k);
            ui.postDelayed(holding, Prefs.hold(ime));
            downAt = e.getEventTime();
            upAt = 0; // not lifted yet
        } else if (a == MotionEvent.ACTION_MOVE) {
            if (held != k) return true;
            if (over.choices != null) {
                float by = ox + e.getX() - downX;
                if (over.wide) { // the choices lie under the finger, so the one it points at counts
                    roaming |= Math.abs(by) > ime.dp(10);
                    if (roaming) over.choice(over.at(choicesFrom + by));
                } else {
                    over.choice(Math.max(0, Math.min(over.choices.length - 1, startChoice + Math.round(by / over.cell()))));
                }
                return true;
            }
            for (int h = 0; h < e.getHistorySize(); h++) moved(ox + e.getHistoricalX(h), oy + e.getHistoricalY(h));
            moved(ox + e.getX(), oy + e.getY());
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP) {
            upAt = e.getEventTime();
            endX = ox + e.getX(p);
            endY = oy + e.getY(p);
            if (held == k && swiping) point(endX, endY);
            if (held == k) finish(); else k.setPressed(false);
        } else if (a == MotionEvent.ACTION_CANCEL) {
            drop();
        }
        return true;
    }

    private void moved(float x, float y) {
        if (held.isLetter) point(x, y);
        if (!swiping) {
            // a key is only held while the finger rests: one that is setting off on a swipe waits for no pop-up
            if (held.isLetter && Math.hypot(x - restX, y - restY) > unit * 0.2f) {
                restX = x;
                restY = y;
                ui.removeCallbacks(holding);
                ui.postDelayed(holding, Prefs.hold(ime));
            }
            boolean away = Math.hypot(x - downX, y - downY) > unit * 0.75f;
            if (!away || !held.isLetter || unit <= 1 || Typist.brain == null || !typist.smart()
                    || !Prefs.sp(ime).getBoolean(Prefs.SWIPE, true)) return;
            swiping = true;
            ui.removeCallbacks(holding);
            held.setPressed(false);
            Rect r = place(held);
            over.trailFrom(r.left + downX - held.getLeft(), r.top + downY - ((View) held.getParent()).getTop());
        }
        if (!held.isLetter) return;
        Rect r = place(held);
        over.trailTo(r.left + x - held.getLeft(), r.top + y - ((View) held.getParent()).getTop());
    }

    private void point(float x, float y) {
        x /= unit;
        y /= unit;
        if (points > 0 && Math.hypot(x - path[points * 2 - 2], y - path[points * 2 - 1]) < 0.08) return;
        if (points * 2 + 2 > path.length) path = java.util.Arrays.copyOf(path, path.length * 2);
        path[points * 2] = x;
        path[points * 2 + 1] = y;
        points++;
    }

    /** The finger went up, or the next one came down. */
    private void finish() {
        Key k = held;
        held = null;
        ui.removeCallbacks(holding);
        k.setPressed(false);
        String choice = over.choices == null ? null : over.choices[over.chosen];
        over.clear();
        if (choice != null) {
            char c = choice.charAt(0);
            if (Character.isLetter(c)) typist.letter(choice, (downX - nudgeX) / unit, (downY - nudgeY) / unit); else typist.symbol(choice);
            if (shift == 1) shift = 0;
            afterEdit();
        } else if (swiping) {
            swiping = false;
            // a quick tap that slipped a little is still a tap. When the next thumb lands before this one has lifted,
            // the two are rolling: that is typing, unless this one has drawn a long way
            boolean lifted = upAt >= downAt;
            boolean slipped = lifted ? upAt - downAt < 130 && Math.hypot(endX - downX, endY - downY) < unit * 1.3f
                    : points < 2 || Math.hypot(path[points * 2 - 2] * unit - downX, path[points * 2 - 1] * unit - downY) < unit * 1.8f;
            if (slipped || !typist.swipe(path, points, greek, shift)) { commit(k, downX, downY); return; }
            if (shift == 1) shift = 0;
            afterEdit();
        } else {
            commit(k, downX, downY);
        }
    }

    /** Forgets the finger without typing anything. */
    private void drop() {
        ui.removeCallbacks(holding);
        if (held != null) held.setPressed(false);
        held = null;
        swiping = false;
        over.clear();
    }

    private void commit(Key k, float x, float y) {
        if (k.isLetter) {
            typist.letter(shift > 0 ? k.ch.toUpperCase(Locale.ROOT) : k.ch, (x - nudgeX) / unit, (y - nudgeY) / unit);
            if (shift == 1) shift = 0;
            showShift();
        } else {
            typist.symbol(k.ch);
            afterEdit();
        }
    }

    /** Where a key is on the overlay. (Centred labels are scrolled, which throws off the ready-made way.) */
    private Rect place(View k) {
        int x = 0, y = 0;
        for (View v = k; v != over.getParent() && v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            x += v.getLeft();
            y += v.getTop();
        }
        return new Rect(x, y, x + k.getWidth(), y + k.getHeight());
    }

    private void bubble(Key k) {
        Rect r = place(k);
        over.bubble(k.getText().toString(), r.exactCenterX(), r.top, r.width(), r.height());
    }

    private long downAt, upAt;
    private float endX, endY;

    /** A finger is on a key. */
    boolean touched() { return held != null; }

    private int startChoice;
    private float choicesFrom; // where the finger was when they opened
    private boolean roaming;

    private void openChoices() {
        Key k = held;
        if (k == null || swiping) return;
        String h = k.hold;
        if (k.ch.equals(",")) { // the little mic above it
            k.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            drop();
            ime.talkFromLetters();
            return;
        }
        String[] list = new String[h.length()];
        Rect r = place(k);
        if (k.ch.equals(".")) {
            for (int i = 0; i < list.length; i++) list[i] = String.valueOf(h.charAt(i));
            startChoice = 0;
            roaming = false;
            choicesFrom = r.left + downX - k.getLeft();
            k.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            over.chooseWide(list, h.indexOf('.'), r);
            return;
        }
        // near the right edge the choices open to the left
        boolean flip = r.centerX() > over.getWidth() * 0.6f;
        for (int i = 0; i < list.length; i++) {
            String c = String.valueOf(h.charAt(i));
            list[flip ? list.length - 1 - i : i] = shift > 0 && k.isLetter ? c.toUpperCase(Locale.ROOT) : c;
        }
        startChoice = flip ? list.length - 1 : 0;
        k.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        over.choose(list, startChoice, r.exactCenterX(), r.top, r.height());
    }

    /** Finds out where the letters are, once the keys have been laid out. */
    private void measure() {
        if (letters.isEmpty() || letters.get(0).getWidth() == 0) { unit = 1; map = null; return; }
        if (map != null && mapWidth == getWidth()) return;
        mapWidth = getWidth();
        unit = letters.get(0).getWidth();
        map = new Brain.Keys();
        for (Key k : letters) if (k.isLetter) map.put(k.ch.charAt(0), midX(k) / unit, midY(k) / unit);
    }

    Brain.Keys keys() { return map; }

    // ---------- suggestion bar ----------
    /** The best guess goes in the middle. fixing: the middle one is what space will type. */
    void suggest(String left, String middle, String right, boolean fixing) {
        String[] w = {left, middle, right};
        for (int i = 0; i < 3; i++) {
            slots[i].setText(w[i] == null ? "" : i == 0 && fixing ? "\u201C" + w[i] + "\u201D" : w[i]);
            slots[i].setTag(w[i]);
            int n = w[i] == null ? 0 : w[i].length() + (i == 0 && fixing ? 2 : 0);
            slots[i].setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, n < 10 ? 16 : n < 13 ? 13.5f : 11.5f);
            slots[i].setTextColor(i == 1 && fixing ? DictateIME.GREEN : i == 1 ? 0xFFFFFFFF : DictateIME.LIGHT);
            slots[i].setTypeface(i == 1 ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
            slots[i].setClickable(w[i] != null);
        }
    }

    private static final class EmojiOffer {
        final String emoji;
        EmojiOffer(String emoji) { this.emoji = emoji; }
    }

    /** The emoji that goes with the word just typed, on the right. */
    void emoji(String e) {
        if (e == null) return;
        TextView s = slots[2];
        s.setText(e);
        s.setTag(new EmojiOffer(e));
        s.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 22);
        s.setTextColor(0xFFFFFFFF);
        s.setClickable(true);
    }

    /** The name of a saved message has been typed: tapping this puts the message there instead. */
    void offer(Saved.Typed t) {
        if (t == null) return;
        TextView s = slots[2];
        s.setText("\u21B5 " + t.saved.name);
        s.setTag(t);
        s.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, t.saved.name.length() < 9 ? 15 : 12);
        s.setTextColor(0xFFB9A7FF);
        s.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        s.setClickable(true);
    }

    /** A message in place of the suggestions, for a few seconds or until the next letter. Null takes it away. */
    void note(String msg) { note(msg, false); }

    void note(String msg, boolean stays) {
        if (msg == null && note.getVisibility() == GONE) return;
        ui.removeCallbacks(noteOff);
        noteStays = msg != null && (stays || noteStays && note.getText().toString().equals(msg));
        note.setText(msg == null ? "" : msg);
        note.setVisibility(msg == null ? GONE : VISIBLE);
        words.setVisibility(msg == null ? VISIBLE : GONE);
        if (msg != null && !noteStays) ui.postDelayed(noteOff, 4000);
    }

    // ---------- capitals ----------
    private void afterEdit() { autoShift(); }

    private void tapShift() {
        long now = System.currentTimeMillis();
        if (shift == 1 && now - shiftAt < 350) shift = 2;
        else shift = shift == 0 ? 1 : 0;
        shiftAt = now;
        showShift();
    }

    /** The cursor or the text moved. */
    void moved() {
        autoShift();
        ui.removeCallbacks(lateShift);
        ui.postDelayed(lateShift, 220);
        typist.refresh();
    }

    /** Once more when things are quiet: some apps empty their box or move the cursor a moment later. */
    private final Runnable lateShift = () -> {
        if (isShown() && held == null && System.currentTimeMillis() - shiftAt > 600) autoShift();
    };

    /** Capital at the start of a sentence, where the text box asks for it. */
    void autoShift() {
        // the box often reports the last letter late: don't let that undo a shift tapped since
        if (shift == 1 && System.currentTimeMillis() - shiftAt < 600) return;
        if (shift != 2) {
            shift = 0;
            InputConnection ic = ime.getCurrentInputConnection();
            EditorInfo ei = ime.getCurrentInputEditorInfo();
            if (ic != null && ei != null && (ei.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
                    && (ic.getCursorCapsMode(ei.inputType) != 0
                    || (ei.inputType & InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0 && typist.newSentence())) shift = 1;
        }
        showShift();
    }

    private void showShift() {
        if (shiftKey == null) return;
        for (Key k : letters) {
            if (!k.isLetter) continue;
            String want = shift > 0 ? k.ch.toUpperCase(Locale.ROOT) : k.ch;
            if (!k.getText().toString().equals(want)) k.setText(want);
        }
        shiftKey.setColorFilter(shift == 0 ? DictateIME.LIGHT : DictateIME.GREEN);
        shiftKey.setImageResource(shift == 2 ? R.drawable.ic_shift_lock : R.drawable.ic_shift);
    }
}
