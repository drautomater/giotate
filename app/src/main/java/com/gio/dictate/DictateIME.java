package com.gio.dictate;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.inputmethodservice.InputMethodService;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Voice keyboard. Tap or hold the mic, talk, and the text is typed. Leaving at any point (switching
 * keyboard, app or screen) never loses words: they are finished in the background and kept for later.
 */
public class DictateIME extends InputMethodService {
    private static final int IDLE = 0, REC = 1, BUSY = 2;
    private static final int MAX_BYTES = Groq.SAMPLE_RATE * 2 * 300; // 5 minutes
    static final int GREEN = 0xFF2FBF71, KEY = 0xFF232A34, TEXT = 0xFF9AA4B1, LIGHT = 0xFFE8ECF1, INK = 0xFF06140C;
    private static final int RED = 0xFFE5484D, AMBER = 0xFFF0A92B, BG = 0xFF0E1116, PURPLE = 0xFF7C5CFF,
            CHIP = 0xFF1A2029, WARN = 0xFFFF8A80, LILAC = 0xFFB9A7FF;
    private static final int BYTES_PER_SEC = Groq.SAMPLE_RATE * 2;
    private static final int NO_LEARNING = 0x1000000; // EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING (API 26)

    private final Handler ui = new Handler(Looper.getMainLooper());
    // cached pool: a stuck network call can never block the next dictation
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private static final long TRANSCRIBE_LIMIT_MS = 35000, POLISH_LIMIT_MS = 15000;

    private WaveView wave;
    private volatile int peak; // loudest sample in this recording, to spot a silent mic
    // static: survives the keyboard being closed and reopened, so the recording can still be used
    private static byte[] retryAudio;
    private static long retryAt;
    private static Ask retryAsk = Ask.JUST_TALK;
    private static boolean retryFailed; // it never went through, so it is what the user needs next
    private static final String AGAIN = ". Tap here to retry";
    private static DictateIME active;
    private volatile String pendingRaw; // transcript waiting on the polish step
    private int watchJob = -1;
    private final Runnable watchdog = () -> onWatchdog();

    private TextView status, micLabel, purpleWord;
    private LinearLayout mic, purple;
    private ImageView micIcon, purpleIcon;
    private View root, voicePanel;
    private LetterPanel letterPanel;
    private LinearLayout chips;
    private boolean lettersOpen;
    private boolean digits; // built with a row of numbers
    private boolean split; // built with leave to split on a big screen
    private int boxType; // the kind of text box last started in
    private int inset; // room left at each side of a keyboard made narrower
    private String sized = ""; // the size it was built at
    private long recStart;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (state != REC || micLabel == null) return;
            long s = (System.currentTimeMillis() - recStart) / 1000;
            micLabel.setText(String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60));
            ui.postDelayed(this, 500);
        }
    };
    private int state = IDLE;
    private volatile boolean recording;
    private AudioRecord rec;
    private Thread recThread;
    private ByteArrayOutputStream pcm;
    private Vad vad;
    private Ask ask = Ask.JUST_TALK; // what the recording or job in progress is for
    private int job; // bumps on cancel so stale results are dropped
    private boolean fresh; // true right after the user switched to this keyboard
    private volatile boolean autoStarted; // the mic came on by itself, so be gentle about turning it off
    private volatile int waitFrom; // how far in the recording was when we started waiting for speech
    private volatile int saidFirst; // speech there was before the purple key was tapped, 0 if none
    private long autoUntil;
    private boolean destroyed;
    private boolean leaveAfter; // go back to the normal keyboard once the words are typed
    private String targetPkg = ""; // the app the words belong to

    // the last thing typed, for undo and one-tap rewrites
    private String lastOut = "", lastRaw = "", lastReplaced = "";
    private boolean lastWasReply, lastWasTalk;
    private byte[] talkAudio; // the recording behind it, in case it was heard in the wrong language

    // what the purple key would do right now
    private int shownKind; // what the key says now
    private boolean hasSelection;
    private Copied copied; // a message waiting for an answer, or null
    private boolean bannerFree; // the banner shows a hint or a result, not something the user must read
    private final Runnable lookAgain = this::lookAround;
    private final ClipboardManager.OnPrimaryClipChangedListener clipWatch = () -> {
        ui.removeCallbacks(lookAgain);
        ui.post(lookAgain);
    };

    // words shown while still talking
    private final ExecutorService livePool = Executors.newSingleThreadExecutor();
    private volatile int liveId;
    private static volatile long liveBlockedUntil;

    // recordings made without internet
    private static boolean typingUp; // one at a time, also when the keyboard was closed and opened in between
    private int failedTries; // since something last went through: each time it waits longer
    private final java.util.HashMap<Long, String> places = new java.util.HashMap<>(); // the text box as it was, by recording
    private final Runnable typeUp = () -> typeUpWaiting(false);
    private android.net.ConnectivityManager.NetworkCallback network;

    // everything copied, for the Paste page
    private final ClipboardManager.OnPrimaryClipChangedListener clipKeep = () -> ui.post(() -> Clips.look(this));

    private final Runnable hiddenCheck = () -> {
        // some apps close and reopen the text box for a moment: only a real exit ends the recording
        if (state != REC || isInputViewShown()) return;
        if (spoke()) stopRecording(false); else drop();
    };
    private final Runnable lastCheck = () -> {
        if (state == IDLE && !lastOut.isEmpty() && !lastStillThere()) { forgetLast(); showChips(); }
        if (state != BUSY) lookAround();
    };

    /** Listens by itself after you switch in. Slow phones need a moment before the keyboard is up. */
    private final Runnable autoStart = new Runnable() {
        @Override public void run() {
            if (destroyed || state != IDLE || lettersOpen) return;
            boolean on = isInputViewShown() && listen(Ask.JUST_TALK, true);
            if (!on && System.currentTimeMillis() < autoUntil) ui.postDelayed(this, 150);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        Prefs.migrate(this);
        Crash.install(this);
        Typist.load(this, () -> { });
        fresh = true;
        active = this;
        Clips.look(this);
        try {
            ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).addPrimaryClipChangedListener(clipKeep);
        } catch (Throwable ignored) {
        }
        watchNetwork(true);
    }

    /** Landscape would otherwise cover the whole app with a giant text box. */
    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public View onCreateInputView() {
        try {
            return buildView();
        } catch (Throwable t) {
            Prefs.sp(this).edit().putString(Crash.LAST, Crash.trace(t)).apply();
            status = null;
            TextView err = new TextView(this);
            err.setText("GIOTATE keyboard error. Open the GIOTATE app to see the report.");
            err.setTextColor(Color.WHITE);
            err.setBackgroundColor(BG);
            err.setPadding(dp(16), dp(24), dp(16), dp(24));
            err.setOnClickListener(v -> openApp());
            return err;
        }
    }

    private View buildView() {
        // a big screen, such as an unfolded phone, has the room of a tall one whichever way it is held
        boolean big = Prefs.bigScreen(this);
        boolean wide = !big && getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        int rowH = dp(wide ? 38 : 50);
        // big system text makes the banner taller. The keys have a fixed size, so theirs grows less.
        float large = Math.max(1f, Math.min(1.5f, getResources().getConfiguration().fontScale));
        LinearLayout box = new LinearLayout(this);
        root = box;
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(BG);
        box.setPadding(dp(4), dp(4), dp(4), dp(6));
        try {
            getWindow().getWindow().setNavigationBarColor(BG);
        } catch (Throwable ignored) {
        }

        // banner: the status or your words, with the live sound wave underneath. The height is fixed
        // so the app behind never jumps when the message changes length.
        wave = new WaveView(this);
        status = new TextView(this);
        status.setTextColor(TEXT);
        status.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13 * large);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(10), 0, dp(10), 0);
        status.setMaxLines(2);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setOnClickListener(v -> onBannerTap());
        wave.setOnClickListener(v -> onBannerTap());
        int statusH = Math.round(dp(wide ? 20 : 36) * large), waveH = dp(wide ? 16 : 24);
        box.addView(status, new LinearLayout.LayoutParams(-1, statusH));
        if (wide) status.setMaxLines(1);
        box.addView(wave, new LinearLayout.LayoutParams(-1, waveH));

        LinearLayout voice = new LinearLayout(this);
        voicePanel = voice;
        voice.setOrientation(LinearLayout.VERTICAL);
        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setFillViewport(true);
        chips = new LinearLayout(this);
        chips.setGravity(Gravity.CENTER);
        strip.addView(chips, new HorizontalScrollView.LayoutParams(-2, -1));
        voice.addView(strip, new LinearLayout.LayoutParams(-1, dp(wide ? 36 : 44)));

        LinearLayout top = new LinearLayout(this);
        purple = new LinearLayout(this);
        purple.setOrientation(LinearLayout.VERTICAL);
        purple.setGravity(Gravity.CENTER);
        purple.setBackground(keyShape(PURPLE, 12));
        purpleIcon = new ImageView(this);
        purple.addView(purpleIcon, new LinearLayout.LayoutParams(dp(wide ? 20 : 24), dp(wide ? 20 : 24)));
        purpleWord = new TextView(this);
        size(purpleWord, 14);
        purpleWord.setTextColor(Color.WHITE);
        purpleWord.setTypeface(Typeface.DEFAULT_BOLD);
        purpleWord.setSingleLine(true);
        purpleWord.setGravity(Gravity.CENTER);
        purple.addView(purpleWord);
        talkKey(purple, this::tapPurple);
        mic = new LinearLayout(this);
        mic.setGravity(Gravity.CENTER);
        micIcon = new ImageView(this);
        mic.addView(micIcon, new LinearLayout.LayoutParams(dp(28), dp(28)));
        micLabel = new TextView(this);
        size(micLabel, 19);
        micLabel.setTypeface(Typeface.DEFAULT_BOLD);
        micLabel.setSingleLine(true); // never wrap into a column of letters on narrow phones
        mic.addView(micLabel);
        talkKey(mic, this::tapTalk);
        ImageView back = iconKey(R.drawable.ic_back, KEY, "Backspace");
        backspace(back, null);
        top.addView(purple, lp(1.25f));
        top.addView(mic, lp(3.6f));
        top.addView(back, lp(1.25f));
        voice.addView(top, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bottom = new LinearLayout(this);
        TextView abc = textKey("ABC", 15, LIGHT);
        abc.setContentDescription("Letters and numbers");
        abc.setOnClickListener(v -> toLetters());
        TextView space = textKey("space", 14, TEXT);
        spaceBar(space, () -> {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.commitText(" ", 1);
        });
        ImageView enter = iconKey(R.drawable.ic_enter, KEY, "Enter");
        onPress(enter, this::enter);
        bottom.addView(globeKey(), lp(1.25f));
        bottom.addView(abc, lp(1.25f));
        bottom.addView(space, lp(2.35f));
        bottom.addView(enter, lp(1.25f));
        voice.addView(bottom, new LinearLayout.LayoutParams(-1, dp(wide ? 46 : 60)));

        // both panels are exactly the same height, so swapping them never moves the app
        // (the letters take the banner's room as well, for their suggestions)
        Overlay over = new Overlay(this);
        digits = Prefs.sp(this).getBoolean(Prefs.NUMBERS, true);
        int height = Math.max(statusH + waveH + rowH * 4, wide ? 0 : dp(digits ? 306 : 268));
        sized = size();
        height = height * Prefs.size(this, Prefs.HEIGHT) / 100;
        inset = getResources().getDisplayMetrics().widthPixels * (100 - Prefs.size(this, Prefs.WIDTH)) / 200;
        box.setPadding(dp(4) + inset, dp(4), dp(4) + inset, dp(6));
        split = Prefs.sp(this).getBoolean(Prefs.SPLIT, true);
        letterPanel = new LetterPanel(this, this, over, height, wide, digits, big && split);
        box.addView(voice, new LinearLayout.LayoutParams(-1, height - statusH - waveH));
        box.addView(letterPanel, new LinearLayout.LayoutParams(-1, height));
        if (lettersOpen) showLetters(LetterPanel.LETTERS); else showVoice();

        // the system can rebuild the view mid-dictation: keep the real state, never reset to idle
        setState(state, state == REC ? prompt() : state == BUSY ? "Transcribing..." : null);
        FrameLayout all = new FrameLayout(this);
        all.addView(box, new FrameLayout.LayoutParams(-1, -2));
        all.addView(over, new FrameLayout.LayoutParams(-1, -1));
        return all;
    }

    // ---------- keys: every one lights up and ticks when touched ----------
    ImageView iconKey(int res, int color, String name) {
        ImageView v = new ImageView(this);
        v.setImageResource(res);
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setContentDescription(name);
        dress(v, color);
        return v;
    }

    TextView textKey(String label, int size, int color) {
        TextView v = new TextView(this);
        look(v, label, size, color);
        return v;
    }

    void look(TextView v, String label, int size, int color) {
        v.setText(label);
        size(v, size);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        dress(v, KEY);
    }

    /** A key with no shape until it is touched. */
    void flat(View v) {
        v.setBackground(keyShape(0, 10));
    }

    /** Keys follow the phone's text size a little, but never so much that the label is cut off. */
    private void size(TextView v, int sp) {
        float scale = Math.max(0.9f, Math.min(1.15f, getResources().getConfiguration().fontScale));
        v.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp * scale);
    }

    ImageView globeKey() {
        ImageView v = iconKey(R.drawable.ic_keyboard, KEY, "Back to my normal keyboard");
        v.setOnClickListener(x -> leave());
        v.setOnLongClickListener(x -> { showPicker(); return true; });
        return v;
    }

    private void dress(View v, int color) {
        v.setBackground(keyShape(color, 12));
        v.setClickable(true);
        v.setOnTouchListener((x, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) buzz(x);
            return false;
        });
    }

    private void buzz(View v) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    Drawable keyShape(int color, int radius) {
        int lit = color == 0 ? 0x30FFFFFF : Color.rgb(mix(Color.red(color)), mix(Color.green(color)), mix(Color.blue(color)));
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_pressed}, round(lit, radius));
        d.addState(new int[0], round(color, radius));
        return d;
    }

    private static int mix(int c) {
        return c + (255 - c) * 3 / 10;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    /** Acts the moment the finger lands, which is what makes typing feel quick. */
    void onPress(View v, Runnable action) {
        v.setOnClickListener(x -> action.run()); // used by screen readers
        v.setOnTouchListener((x, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { x.setPressed(true); buzz(x); action.run(); }
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) x.setPressed(false);
            return true;
        });
    }

    /** Backspace: one letter per tap, and whole words once it has been held for a while. */
    void backspace(View v, Runnable after) {
        backspace(v, null, after);
    }

    interface Attempt { boolean done(); }

    /** first: something the first tap may do instead, like taking back a correction. */
    void backspace(View v, Attempt first, Runnable after) {
        final int[] count = new int[1];
        final Runnable once = () -> {
            boolean handled = first != null && first.done() && count[0] == 0;
            if (count[0]++ >= 18) deleteWord();
            else if (!handled) sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
            if (after != null) after.run();
        };
        final Runnable[] loop = new Runnable[1];
        loop[0] = () -> {
            if (!v.isPressed() || !v.isAttachedToWindow()) return;
            once.run();
            ui.postDelayed(loop[0], count[0] < 18 ? 55 : 150);
        };
        v.setOnClickListener(x -> { count[0] = 0; once.run(); });
        v.setOnTouchListener((x, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                x.setPressed(true);
                buzz(x);
                count[0] = 0;
                once.run();
                ui.postDelayed(loop[0], Prefs.hold(this) + 60);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                x.setPressed(false);
                ui.removeCallbacks(loop[0]);
            }
            return true;
        });
    }

    private void deleteWord() {
        InputConnection ic = getCurrentInputConnection();
        CharSequence b = ic == null ? null : ic.getTextBeforeCursor(60, 0);
        if (b == null || b.length() == 0) { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL); return; }
        int i = b.length();
        while (i > 0 && Character.isWhitespace(b.charAt(i - 1))) i--;
        while (i > 0 && !Character.isWhitespace(b.charAt(i - 1))) i--;
        ic.deleteSurroundingText(b.length() - i, 0);
    }

    /** A quick slide along the space bar, used to change language. */
    interface Slide {
        /** The finger is far enough to change, or has come back. */
        void over(boolean on);
        void done();
    }

    private Runnable early;

    /** The next key is down before the space bar is up: the space was meant to come first. */
    void spaceFirst() { if (early != null) early.run(); }

    /** Space bar: tap for a space, slide to move the cursor. */
    void spaceBar(View v, Runnable tap) { spaceBar(v, tap, null); }

    /** With slide: a quick slide is that, and holding still first moves the cursor. */
    void spaceBar(View v, Runnable tap, Slide slide) {
        final float[] from = new float[1];
        final boolean[] used = new boolean[1], slid = new boolean[1], cursor = new boolean[1], over = new boolean[1];
        final Runnable hold = () -> {
            if (!v.isPressed() || slid[0]) return;
            cursor[0] = true;
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        };
        v.setOnClickListener(x -> tap.run());
        v.setOnTouchListener((x, e) -> {
            int a = e.getActionMasked();
            if (used[0] && a != MotionEvent.ACTION_DOWN) { // the space is in already
                if (a != MotionEvent.ACTION_MOVE) x.setPressed(false);
                return true;
            }
            if (a == MotionEvent.ACTION_DOWN) {
                x.setPressed(true);
                buzz(x);
                from[0] = e.getX();
                slid[0] = over[0] = false;
                cursor[0] = slide == null;
                if (slide != null) ui.postDelayed(hold, Prefs.hold(this) + 40);
                early = () -> {
                    early = null;
                    if (over[0] || cursor[0] && slid[0]) return;
                    used[0] = true;
                    ui.removeCallbacks(hold);
                    tap.run();
                };
                used[0] = false;
            } else if (a == MotionEvent.ACTION_MOVE && !cursor[0]) {
                float far = Math.abs(e.getX() - from[0]);
                if (far > dp(14)) slid[0] = true;
                if (far > dp(44) != over[0]) { over[0] = !over[0]; slide.over(over[0]); }
            } else if (a == MotionEvent.ACTION_MOVE) {
                float step = dp(slid[0] ? 9 : slide == null ? 18 : 9);
                while (Math.abs(e.getX() - from[0]) >= step) {
                    boolean right = e.getX() > from[0];
                    from[0] += right ? step : -step;
                    slid[0] = true;
                    step = dp(9);
                    moveCursor(right);
                }
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                x.setPressed(false);
                ui.removeCallbacks(hold);
                boolean up = a == MotionEvent.ACTION_UP;
                early = null;
                if (over[0]) { if (up) slide.done(); else slide.over(false); }
                else if (up && !(cursor[0] && slid[0])) tap.run(); // thumbs move a little when they tap fast
            }
            return true;
        });
    }

    private void moveCursor(boolean right) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        // stop at the ends, or the arrow key would jump out of the text box
        CharSequence next = right ? ic.getTextAfterCursor(1, 0) : ic.getTextBeforeCursor(1, 0);
        if (next == null || next.length() == 0) return;
        sendDownUpKeyEvents(right ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT);
    }

    /** Both talking keys: tap to start and tap to stop, or hold down and let go when finished. */
    private void talkKey(View key, Runnable tap) {
        final long[] downAt = new long[1]; // set while this press is the one doing the talking
        final boolean[] undecided = new boolean[1];
        key.setOnClickListener(v -> tap.run()); // used by screen readers
        key.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                v.setPressed(true);
                buzz(v);
                // the mic came on by itself and nothing was said yet: this could be a tap to stop or
                // the start of a hold, so wait for the finger to lift
                undecided[0] = key == mic && state == REC && autoStarted && !spoke();
                if (!undecided[0]) tap.run();
                // still or now recording means this press did not stop it
                downAt[0] = state == REC ? System.currentTimeMillis() : 0;
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                v.setPressed(false);
                boolean held = downAt[0] > 0 && System.currentTimeMillis() - downAt[0] > 600;
                // a slow tap with nothing said is still a tap, so keep listening
                if (held) { if (state == REC && spoke()) stopRecording(false); }
                else if (undecided[0] && a == MotionEvent.ACTION_UP) tap.run();
                undecided[0] = false;
                downAt[0] = 0;
            }
            return true;
        });
    }

    /** Green key. */
    private void tapTalk() {
        if (state == BUSY) { status.setText("Still working on it"); return; }
        if (state == IDLE) { listen(Ask.JUST_TALK, false); return; }
        // it had only just started by itself: this tap meant "listen", not "stop"
        if (autoStarted && !spoke() && System.currentTimeMillis() - recStart < 1000) { autoStarted = false; return; }
        stopRecording(false);
    }

    /** Purple key: Write, Edit or Reply. During a plain recording it turns that into the instruction. */
    private void tapPurple() {
        if (state == BUSY) { status.setText("Still working on it"); return; }
        if (state == IDLE) { listen(purpleAsk(), false); return; }
        if (ask.written()) { stopRecording(false); return; }
        become(purpleAsk());
    }

    private void become(Ask a) {
        ask = a;
        autoStarted = false;
        waitFrom = pcm.size(); // a moment to think is fine
        // they said it, then tapped: that can be all there is. The first reply waits, to say where the message goes
        boolean tellFirst = a.kind == Ask.REPLY && !Prefs.sp(this).getBoolean("reply_told", false);
        saidFirst = vad.voiced >= 8 && !tellFirst ? vad.voiced : 0;
        vad.quiet = 0;
        liveId++; // rough words of plain talk no longer apply
        say(prompt());
        showPurple();
        showChips();
    }

    private Ask purpleAsk() {
        String sel = grabSelection();
        if (!sel.trim().isEmpty()) return new Ask(Ask.EDIT, sel, 0);
        lookAround();
        return copied == null ? new Ask(Ask.WRITE, "", 0) : new Ask(Ask.REPLY, copied.text, copied.at);
    }

    private int purpleKind() {
        return ask.written() && state != IDLE ? ask.kind
                : hasSelection ? Ask.EDIT : copied != null ? Ask.REPLY : Ask.WRITE;
    }

    /** Prints what the purple key will do. */
    private void showPurple() {
        if (purple == null) return;
        int kind = shownKind = purpleKind();
        String word = Ask.word(kind);
        purpleWord.setText(word);
        purpleIcon.setImageResource(kind == Ask.REPLY ? R.drawable.ic_reply
                : kind == Ask.WRITE ? R.drawable.ic_spark : R.drawable.ic_edit);
        purple.setContentDescription(state == REC && ask.written() ? word + ", listening. Tap to stop"
                : kind == Ask.REPLY ? "Reply to the message you copied"
                : kind == Ask.WRITE ? "Write from a spoken instruction" : "Edit by voice");
        boolean on = state == REC && ask.written(); // outlined while it is the one listening
        GradientDrawable ring = round(PURPLE, 12);
        ring.setStroke(dp(2), Color.WHITE);
        purple.setBackground(on ? ring : keyShape(PURPLE, 12));
        purple.setEnabled(state != BUSY);
        purple.setAlpha(state == BUSY ? 0.35f : 1f);
    }

    /** Checks for a selection or a copied message, and updates the purple key and the hint to match. */
    private void lookAround() {
        if (destroyed || status == null) return;
        int before = shownKind;
        Copied old = copied;
        hasSelection = hasSelection && !grabSelection().trim().isEmpty();
        copied = Prefs.sp(this).getBoolean(Prefs.REPLY, true) && canReplyHere() ? Copied.latest(this) : null;
        if (copied != null && fieldText().contains(copied.text)) copied = null; // pasted here already
        ui.removeCallbacks(lookAgain);
        if (copied != null) ui.postDelayed(lookAgain, Math.max(1000, copied.at + Copied.FRESH_MS - System.currentTimeMillis()));
        showPurple();
        boolean newMessage = copied != null && (old == null || old.at != copied.at);
        if (state == IDLE && !lettersOpen && bannerFree && (newMessage || purpleKind() != before)) say(hint());
        else if (state == REC && !ask.written() && (newMessage || purpleKind() != before)) say(prompt());
    }

    /** Boxes where an answer makes sense: not searches, addresses, numbers or passwords. */
    private boolean canReplyHere() {
        EditorInfo ei = getCurrentInputEditorInfo();
        if (ei == null || isPassword(ei)
                || (ei.inputType & InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false;
        int var = ei.inputType & InputType.TYPE_MASK_VARIATION, action = ei.imeOptions & EditorInfo.IME_MASK_ACTION;
        return var != InputType.TYPE_TEXT_VARIATION_URI && var != InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                && var != InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                && var != InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT && var != InputType.TYPE_TEXT_VARIATION_FILTER
                && var != InputType.TYPE_TEXT_VARIATION_PERSON_NAME
                && var != InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
                && action != EditorInfo.IME_ACTION_SEARCH && action != EditorInfo.IME_ACTION_GO;
    }

    /** What the banner says while nothing is happening. */
    private String hint() {
        if (isPrivateField()) return NO_PASSWORDS;
        if (retryFailed && canRetry()) return "Your last recording didn't go through. Tap here to try it again";
        int kind = purpleKind();
        return kind == Ask.EDIT ? "Tap Edit, then say how to change the selected text"
                : kind == Ask.REPLY ? "Tap Reply to answer \u201C" + shorten(copied.text, 48) + "\u201D"
                : Prefs.translate(this) ? TRANSLATING
                : "Talk types what you say. Write writes it up for you";
    }

    /** What the banner says while listening. */
    private String prompt() {
        if (saidFirst > 0) return "Got it. Keep talking if there's more";
        if (ask.canWait() && offline()) return "No internet. Talk anyway: your recording is kept and typed up later";
        if (ask.canWait() && Prefs.translate(this))
            return ask.kind == Ask.TALK ? "Listening. English comes out in Greek, and Greek in English"
                    : "Say it roughly. English comes out in Greek, and Greek in English";
        switch (ask.kind) {
            case Ask.WRITE: return "Say it roughly and I'll write it up. Tap stop when done";
            case Ask.EDIT: return "Say how to change the selected text, then tap stop";
            case Ask.CHANGE: return "Say how to change it, then tap stop";
            case Ask.REPLY:
                if (!Prefs.sp(this).getBoolean("reply_told", false)) {
                    Prefs.sp(this).edit().putBoolean("reply_told", true).apply();
                    return "The copied message goes to Groq with your words. Say what to tell them, then tap stop";
                }
                return "Answering \u201C" + shorten(ask.about, 36) + "\u201D. Say what to tell them, then tap stop";
            default:
                return purpleKind() == Ask.EDIT ? "Listening. Or tap Edit to change the selected text"
                        : purpleKind() == Ask.REPLY ? "Listening. Or tap Reply to answer \u201C" + shorten(copied.text, 36) + "\u201D"
                        : "Listening. Tap stop to type it, or Write to have it written up";
        }
    }

    private void say(String msg) {
        status.setTextColor(TEXT);
        status.setText(msg);
    }

    // ---------- the two panels ----------
    /** ABC while listening finishes what was said, or quietly stops if nothing was. */
    private void toLetters() {
        if (state == REC) { if (spoke()) stopRecording(false); else drop(); }
        showLetters(LetterPanel.LETTERS);
        if (state == IDLE && bannerFree) say(hint());
    }

    void showLetters(int page) {
        lettersOpen = true;
        paint(LetterPanel.BACK, 0);
        letterPanel.setVisibility(View.VISIBLE);
        voicePanel.setVisibility(View.GONE);
        status.setVisibility(View.GONE);
        wave.setVisibility(View.GONE);
        letterPanel.begin();
        letterPanel.open(page);
    }

    private String size() { return Prefs.size(this, Prefs.HEIGHT) + "x" + Prefs.size(this, Prefs.WIDTH); }

    /** The button on the keyboard: two halves, or one piece. */
    void splitTo(boolean on) {
        split = on;
        Prefs.sp(this).edit().putBoolean(Prefs.SPLIT, on).apply();
    }

    /** The letters have their own background and use the full width. */
    private void paint(int color, int side) {
        root.setBackgroundColor(color);
        root.setPadding(dp(side) + inset, dp(4), dp(side) + inset, dp(6));
        try {
            getWindow().getWindow().setNavigationBarColor(color);
        } catch (Throwable ignored) {
        }
    }

    private void showVoice() {
        lettersOpen = false;
        paint(BG, 4);
        voicePanel.setVisibility(View.VISIBLE);
        status.setVisibility(View.VISIBLE);
        wave.setVisibility(View.VISIBLE);
        letterPanel.setVisibility(View.GONE);
        letterPanel.note(null);
    }

    /** From the letters back to the talking screen, without starting to listen. */
    void toVoice() {
        showVoice();
        if (state == IDLE) setState(IDLE, null);
    }

    void talkFromLetters() {
        if (isPassword(getCurrentInputEditorInfo())) { warn(NO_PASSWORDS); return; }
        showVoice();
        if (state == IDLE) listen(Ask.JUST_TALK, false);
    }

    // ---------- the row of buttons above the mic ----------
    private void showChips() {
        if (chips == null) return;
        chips.removeAllViews();
        if (state != IDLE) {
            chip("Cancel", this::cancel);
            if (state == REC && ask.canWait()) translateChip();
            if (state == REC && ask.kind == Ask.REPLY)
                chip("Write something new", () -> { if (state == REC) become(new Ask(Ask.WRITE, "", 0)); });
            return;
        }
        final java.util.List<String> parked = Prefs.allParked(this);
        for (String p : parked) chip("Insert: " + shorten(p, 24), () -> insertParked(p)).setTextColor(GREEN);
        if (!parked.isEmpty())
            chip(parked.size() == 1 ? "Dismiss" : "Dismiss all", () -> { Prefs.unparkAll(this); showChips(); });
        int waiting = Waiting.count(this);
        if (waiting > 0 && !typingUp)
            chip(waiting == 1 ? "1 recording waiting. Try now" : waiting + " recordings waiting. Try now",
                    () -> typeUpWaiting(true)).setTextColor(GREEN);
        if (canRetry()) chip("Use my last recording", this::retry).setTextColor(GREEN);
        if (Updater.waiting(this)) chip("Update GIOTATE", () -> open(MainActivity.class)).setTextColor(GREEN);
        if (!lastOut.isEmpty()) {
            chip("Undo", this::undoLast);
            if (Prefs.translate(this)) translateChip(); // easy to switch off again
            if (Prefs.greek(this)) {
                final String to = Groq.otherLanguage(lastOut);
                chip("To " + to, () -> translateLast(to));
            }
            if (lastWasTalk && talkAudio != null && Prefs.greek(this)) {
                boolean el = Groq.greekPart(lastRaw) > 0.5f;
                chip(el ? "I spoke English" : "I spoke Greek", () -> hearAgain(el ? "en" : "el"));
            }
            if (lastWasTalk && lastRaw.split("\\s+").length >= 3) chip("Write it up", this::writeUpLast).setTextColor(LILAC);
            chip("Change by voice", this::changeLast).setTextColor(LILAC);
            chip("Shorter", () -> changeLast("Make this shorter. Keep every fact, name and number."));
            chip("Friendlier", () -> changeLast("Make this warmer and friendlier. Keep the meaning and length."));
            chip("More formal", () -> changeLast("Make this more professional. Keep the meaning and length."));
            if (!lastRaw.isEmpty() && !lastRaw.equals(lastOut.trim())) chip("My exact words", () -> {
                String raw = lastRaw;
                lastWasTalk = true;
                replaceLast(raw, "Put back exactly what you said");
            });
            if (!Prefs.translate(this)) translateChip();
            pasteChip();
            return;
        }
        translateChip();
        pasteChip();
        if (!parked.isEmpty()) return;
        final String prev = Prefs.lastHistory(this);
        if (!prev.isEmpty()) chip("Type last again", () -> { type(prev, prev, true); setState(IDLE, "\u2713 Typed again"); });
        chip("Learn word", this::addSelectionToDictionary);
        chip("Settings", () -> open(MainActivity.class));
    }

    /** The switch for "speak one language, send the other". */
    private void translateChip() {
        if (!Prefs.greek(this)) return;
        final boolean on = Prefs.translate(this);
        TextView v = chip(on ? "Translate: on" : "Translate", () -> {
            Prefs.sp(this).edit().putBoolean(Prefs.TRANSLATE, !on).apply();
            showChips();
            if (state == REC) say(prompt());
            else if (state == IDLE) say(on ? "Translate is off. Your words are typed in the language you speak" : TRANSLATING);
        });
        v.setTextColor(on ? INK : LIGHT);
        if (on) v.setBackground(keyShape(GREEN, 18));
    }

    private static final String TRANSLATING = "Speak English and it types Greek. Speak Greek and it types English";

    /** Saved messages and copied things. */
    private void pasteChip() {
        if (!Clips.all(this).isEmpty() || !Saved.all(this).isEmpty())
            chip("Paste", () -> {
                if (state != IDLE) return;
                showLetters(LetterPanel.LETTERS);
                letterPanel.openPaste();
            });
    }

    private TextView chip(String label, Runnable action) {
        TextView v = textKey(label, 14, LIGHT);
        v.setBackground(keyShape(CHIP, 18));
        v.setPadding(dp(14), 0, dp(14), 0);
        // the row is rebuilt by most actions, so let this touch finish first
        v.setOnClickListener(x -> ui.post(action));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -1);
        p.setMargins(dp(3), dp(4), dp(3), dp(4));
        chips.addView(v, p);
        return v;
    }

    private static String shorten(String s, int max) {
        s = s.trim().replaceAll("\\s+", " ");
        return s.length() <= max ? s : s.substring(0, max).trim() + "\u2026";
    }

    // ---------- the text we last typed ----------
    private void forgetLast() {
        lastOut = lastRaw = lastReplaced = "";
        lastWasReply = lastWasTalk = false;
        talkAudio = null;
    }

    /** Reads the last recording once more in the other language, and swaps the text when that worked. */
    private void hearAgain(String lang) {
        if (state != IDLE || talkAudio == null) return;
        if (!lastStillThere()) { forgetLast(); showChips(); return; }
        process(talkAudio, Ask.again(lastOut.trim(), lang));
    }

    private void changeLast() {
        if (state != IDLE) return;
        if (lastStillThere()) listen(new Ask(Ask.CHANGE, lastOut.trim(), 0), false);
        else { forgetLast(); showChips(); }
    }

    private boolean lastStillThere() {
        InputConnection ic = getCurrentInputConnection();
        CharSequence b = ic == null || lastOut.isEmpty() ? null : ic.getTextBeforeCursor(lastOut.length(), 0);
        return b != null && b.toString().equals(lastOut);
    }

    /** Swaps the text we just typed for something else, only if it is still right before the cursor. */
    private boolean swapLast(String with) {
        if (!lastStillThere() || !grabSelection().isEmpty()) return false;
        InputConnection ic = getCurrentInputConnection();
        ic.beginBatchEdit();
        ic.deleteSurroundingText(lastOut.length(), 0);
        if (!with.isEmpty()) ic.commitText(with, 1);
        ic.endBatchEdit();
        return true;
    }

    private void undoLast() {
        boolean ok = !lastOut.isEmpty() && swapLast(lastReplaced);
        if (ok && lastWasReply) Copied.unanswered(this); // the message can be answered again
        forgetLast();
        Learner.forget(this);
        setState(IDLE, ok ? "Undone" : "Nothing to undo here");
        lookAround();
    }

    private void replaceLast(String text, String note) {
        String out = (lastOut.startsWith(" ") ? " " : "") + text;
        if (!swapLast(out)) {
            park(text);
            setState(IDLE, "The text has changed since, so the new version is waiting here");
            return;
        }
        lastOut = out;
        if (mayRemember()) Learner.remember(this, text, targetPkg);
        setState(IDLE, note);
    }

    /** One-tap rewrite of the text we just typed. */
    private void changeLast(String instruction) {
        rewriteLast(Groq.CHANGE_SYSTEM, Groq.toChange(lastOut.trim(), instruction), null, "Rewriting...");
    }

    /** The words were typed as spoken, and now the user wants them written up properly. */
    private void writeUpLast() {
        String tone = Prefs.sp(this).getBoolean(Prefs.APP_TONE, true) ? Tone.write(targetPkg) : "";
        // it was translated: write it up in the language it ended up in
        String to = Groq.otherLanguage(lastRaw);
        boolean moved = !Groq.isIn(lastRaw, to) && Groq.isIn(lastOut, to) && lastOut.trim().split("\\s+").length > 2;
        rewriteLast(Groq.WRITE_SYSTEM + tone + extras(), Groq.toWrite(lastRaw) + (moved ? Groq.writeIn(to) : ""), lastRaw,
                "Writing it up...");
    }

    /** One tap: the text just typed, in the other language. */
    private void translateLast(String to) {
        if (state != IDLE || !lastStillThere()) { forgetLast(); showChips(); return; }
        final int myJob = ++job;
        final String key = Prefs.get(this, Prefs.KEY, Prefs.BUILT_IN_KEY), text = lastOut.trim(), extras = extras();
        final String llm = Groq.greekModel(Prefs.get(this, Prefs.LLM_MODEL, Prefs.DEF_LLM));
        final Ask change = new Ask(Ask.CHANGE, text, 0);
        ask = change;
        pendingRaw = null;
        setState(BUSY, "Putting it in " + to + "...");
        armWatchdog(myJob, POLISH_LIMIT_MS + 5000);
        pool.execute(() -> {
            try {
                finish(myJob, inLanguage(myJob, key, llm, Groq.translateSystem(to) + extras, Groq.toTranslate(text, to), to, false),
                        "", change, null);
            } catch (Throwable e) {
                finish(myJob, null, "", change, explain(e));
            }
        });
    }

    /** said: their own words when this is a message to write, or null for a change to what is there. */
    private void rewriteLast(String system, String user, String said, String note) {
        if (state != IDLE || !lastStillThere()) { forgetLast(); showChips(); return; }
        final int myJob = ++job;
        final String key = Prefs.get(this, Prefs.KEY, Prefs.BUILT_IN_KEY);
        final boolean el = Words.isGreek(lastOut);
        final String set = Prefs.get(this, Prefs.LLM_MODEL, Prefs.DEF_LLM), llm = el ? Groq.greekModel(set) : set;
        final String rules = el ? system + Groq.GREEK_RULE : system;
        final Ask change = new Ask(Ask.CHANGE, lastOut.trim(), 0);
        ask = change;
        pendingRaw = null;
        setState(BUSY, note);
        armWatchdog(myJob, POLISH_LIMIT_MS + 5000);
        pool.execute(() -> {
            try {
                String out = said == null ? Groq.noGaps(Groq.chat(key, llm, rules, user))
                        : compose(myJob, key, llm, rules, user, said);
                finish(myJob, out.isEmpty() ? null : out, "", change, "Nothing came back. Try again");
            } catch (Throwable e) {
                finish(myJob, null, "", change, explain(e));
            }
        });
    }

    /** What is in the box now, around the cursor. */
    private String fieldText() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return "";
        CharSequence before = ic.getTextBeforeCursor(4000, 0), after = ic.getTextAfterCursor(1000, 0);
        return (before == null ? "" : before.toString()) + (after == null ? "" : after.toString());
    }

    /** Looks at what is in the field now and learns from any fixes made to the last dictation. */
    private void learn() {
        try {
            InputConnection ic = getCurrentInputConnection();
            EditorInfo ei = getCurrentInputEditorInfo();
            if (ic == null || ei == null || !mayRemember()) return;
            String msg = Learner.check(this, fieldText(), ei.packageName);
            if (msg != null && status != null && state == IDLE) {
                status.setText(msg);
                if (lettersOpen) letterPanel.note(msg);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        ui.removeCallbacks(hiddenCheck);
        if (!restarting) places.clear(); // another text box
        if (state == IDLE && status != null && (digits != Prefs.sp(this).getBoolean(Prefs.NUMBERS, true)
                || split != Prefs.sp(this).getBoolean(Prefs.SPLIT, true) || !sized.equals(size())))
            setInputView(onCreateInputView()); // changed in the settings
        Clips.look(this);
        hasSelection = info.initialSelStart != info.initialSelEnd;
        watchClipboard(true);
        if (state == REC && isPassword(info)) stopRecording(false);
        if (state != IDLE || status == null) return;
        int cls = info.inputType & InputType.TYPE_MASK_CLASS;
        boolean numbers = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
                || cls == InputType.TYPE_CLASS_DATETIME;
        // some screens turn the same box into a number box without starting over
        boolean turned = numbers && info.inputType != boxType;
        boxType = info.inputType;
        if (!restarting || turned) {
            if (!lastStillThere()) forgetLast();
            // numbers first: a PIN is a password too, but it wants digits, not letters
            if (numbers) showLetters(LetterPanel.NUMPAD);
            else if (isPassword(info)) showLetters(LetterPanel.LETTERS);
            else if (Prefs.sp(this).getBoolean(Prefs.LETTERS_FIRST, false)) showLetters(LetterPanel.LETTERS);
            else showVoice();
        }
        ask = Ask.JUST_TALK;
        setState(IDLE, null);
        lookAround();
        learn();
        // words that were just saved for this moment, or never went through, come first
        boolean auto = fresh && Prefs.autoListen(this) && setupProblem() == null && !lettersOpen
                && !Prefs.justParked(this) && !(retryFailed && canRetry());
        fresh = false;
        if (auto) {
            autoUntil = System.currentTimeMillis() + 2500;
            ui.postDelayed(autoStart, 250);
        }
        if (Waiting.count(this) > 0) { ui.removeCallbacks(typeUp); ui.postDelayed(typeUp, 400); }
        Updater.daily(this, () -> ui.post(() -> { if (state == IDLE && !destroyed) showChips(); }));
    }

    private void watchClipboard(boolean on) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.removePrimaryClipChangedListener(clipWatch);
            if (on) cm.addPrimaryClipChangedListener(clipWatch);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        watchClipboard(false);
        ui.removeCallbacks(lookAgain);
        if (state == REC) ui.postDelayed(hiddenCheck, 700);
        Typist.save(this, pool);
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onUpdateSelection(int a, int b, int c, int d, int e, int f) {
        super.onUpdateSelection(a, b, c, d, e, f);
        if (lettersOpen && letterPanel != null) letterPanel.moved();
        boolean had = hasSelection;
        hasSelection = c != d;
        // typing letters moves the cursor all the time: only look closer when something could change
        if (lastOut.isEmpty() && copied == null && had == hasSelection) return;
        ui.removeCallbacks(lastCheck);
        ui.postDelayed(lastCheck, had == hasSelection ? 250 : 60);
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (active == this) active = null;
        watchClipboard(false);
        watchNetwork(false);
        ui.removeCallbacks(typeUp);
        try {
            ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).removePrimaryClipChangedListener(clipKeep);
        } catch (Throwable ignored) {
        }
        ui.removeCallbacks(hiddenCheck);
        ui.removeCallbacks(autoStart);
        ui.removeCallbacks(lookAgain);
        // switched away mid-sentence: finish the words in the background and keep them for the user
        leaveAfter = false;
        if (recording) { if (spoke()) endRecording(false); else drop(); }
        Typist.save(this, pool);
        pool.shutdown();
        livePool.shutdownNow();
        super.onDestroy();
    }

    private static final String NO_PASSWORDS = "GIOTATE does not listen in password boxes";

    /** The app asked keyboards not to learn from this box, for example a private browser tab. */
    boolean mayRemember() {
        EditorInfo ei = getCurrentInputEditorInfo();
        return ei == null || ((ei.imeOptions & NO_LEARNING) == 0 && !isPassword(ei));
    }

    boolean isPrivateField() {
        return isPassword(getCurrentInputEditorInfo());
    }

    private String currentPkg() {
        EditorInfo ei = getCurrentInputEditorInfo();
        return ei == null || ei.packageName == null ? "" : ei.packageName;
    }

    private static boolean isPassword(EditorInfo info) {
        if (info == null) return false;
        int cls = info.inputType & InputType.TYPE_MASK_CLASS;
        int var = info.inputType & InputType.TYPE_MASK_VARIATION;
        return (cls == InputType.TYPE_CLASS_TEXT && (var == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || var == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || var == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
                || (cls == InputType.TYPE_CLASS_NUMBER && var == InputType.TYPE_NUMBER_VARIATION_PASSWORD);
    }

    // ---------- recording ----------
    /** Turns the mic on. Returns false if it could not. auto: nobody tapped, it started on switching in. */
    private boolean listen(Ask what, boolean auto) {
        try {
            return listenInner(what, auto);
        } catch (Throwable t) {
            Prefs.sp(this).edit().putString(Crash.LAST, Crash.trace(t)).apply();
            recording = false;
            if (rec != null) { try { rec.release(); } catch (Throwable ignored) { } rec = null; }
            setState(IDLE, "Error. Open the GIOTATE app to see the report");
            return false;
        }
    }

    /** True once there has been a word or so of real speech, not just a click or a breath. */
    private boolean spoke() {
        return vad != null && vad.voiced >= 3;
    }

    private String grabSelection() {
        InputConnection ic = getCurrentInputConnection();
        CharSequence s = ic == null ? null : ic.getSelectedText(0);
        return s == null ? "" : s.toString();
    }

    private boolean listenInner(Ask what, boolean auto) {
        if (setupProblem() != null) {
            setState(IDLE, null);
            openApp();
            return false;
        }
        if (isPrivateField()) { warn(NO_PASSWORDS); return false; }
        learn();
        ask = what;
        autoStarted = auto;
        leaveAfter = false;
        targetPkg = currentPkg();
        try {
            int min = AudioRecord.getMinBufferSize(Groq.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Groq.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 6400));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException();
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException();
        } catch (Exception e) {
            if (rec != null) rec.release();
            rec = null;
            warn("Mic unavailable. Is another app using it?");
            return false;
        }
        pcm = new ByteArrayOutputStream();
        recording = true;
        peak = waitFrom = saidFirst = 0;
        vad = new Vad();
        quietMusic(true);
        final AudioRecord r = rec;
        final ByteArrayOutputStream out = pcm;
        final WaveView wv = wave;
        final Vad ears = vad;
        final int id = ++liveId;
        final boolean live = !what.written() && Prefs.live(this);
        final boolean autoStop = Prefs.sp(this).getBoolean(Prefs.AUTO_STOP, false);
        recThread = new Thread(() -> {
            byte[] buf = new byte[1280]; // 40 ms per read, smooth enough for the wave
            int from = 0, heard = 0; // where the next live preview starts, and speech before it
            StringBuilder soFar = new StringBuilder();
            while (recording) {
                int n = r.read(buf, 0, buf.length);
                if (n > 0) {
                    synchronized (out) { out.write(buf, 0, n); }
                    double sum = 0;
                    int pk = 0;
                    for (int i = 0; i + 1 < n; i += 2) {
                        int v = (short) ((buf[i] & 0xFF) | (buf[i + 1] << 8));
                        sum += (double) v * v;
                        pk = Math.max(pk, Math.abs(v));
                    }
                    if (pk > peak) peak = pk;
                    double rms = Math.sqrt(sum / Math.max(1, n / 2));
                    double db = 20 * Math.log10(Math.max(rms, 1) / 32768.0);
                    ears.add(db);
                    float lv = (float) Math.max(0, Math.min(1, (db + 58) / 46));
                    if (wv != null) wv.push(lv);
                    int size = out.size(), waiting = size - from;
                    if (live && id == liveId && ears.voiced - heard >= 12
                            && waiting >= (from == 0 ? 3 : 7) * BYTES_PER_SEC
                            && (ears.quiet >= 7 || waiting >= 10 * BYTES_PER_SEC)) {
                        byte[] all;
                        synchronized (out) { all = out.toByteArray(); }
                        preview(id, Arrays.copyOfRange(all, from, all.length), soFar);
                        from = all.length;
                        heard = ears.voiced;
                    }
                    boolean done = size >= MAX_BYTES
                            || (autoStop && ears.voiced >= 8 && ears.quiet >= 50) // 2 seconds of quiet
                            || (saidFirst > 0 && ears.voiced - saidFirst < 3 && ears.quiet >= 40); // nothing to add
                    // nobody talking: give up, so a mic that came on by itself is never left running
                    int patience = autoStop ? 10 : autoStarted ? 20 : 300;
                    boolean nobody = !done && ears.voiced < 8 && size - waitFrom >= patience * BYTES_PER_SEC;
                    if (done || nobody) {
                        ui.post(() -> {
                            if (state != REC || r != rec) return;
                            if (nobody) { drop(); setState(IDLE, "Didn't hear anything. Tap Talk when you're ready"); }
                            else stopRecording(false);
                        });
                        break;
                    }
                } else if (n < 0) { // the phone took the mic away, for a call say: use what we have
                    ui.post(() -> { if (state == REC && r == rec) stopRecording(false); });
                    break;
                }
            }
        });
        recThread.start();
        if (auto && root != null) root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        setState(REC, prompt());
        return true;
    }

    /** Rough words while still talking. Uses the spare speech model, never the final one's quota. */
    private void preview(int id, byte[] part, StringBuilder soFar) {
        if (System.currentTimeMillis() < liveBlockedUntil || !Prefs.takeLive(this)) return;
        final String key = Prefs.get(this, Prefs.KEY, Prefs.BUILT_IN_KEY);
        final String lang = Prefs.speech(this);
        final String vocab = Prefs.sp(this).getString(Prefs.VOCAB, Prefs.DEF_VOCAB).trim();
        try {
            livePool.execute(() -> {
                if (id != liveId || !recording) return;
                try {
                    String t = Groq.transcribeOnce(key, Groq.TURBO, lang, vocab, part);
                    soFar.append(soFar.length() == 0 ? "" : " ").append(t);
                    final String all = soFar.toString();
                    ui.post(() -> {
                        if (id != liveId || state != REC || status == null) return;
                        status.setTextColor(LIGHT);
                        status.setText(all.length() <= 90 ? all
                                : "\u2026" + all.substring(all.indexOf(' ', all.length() - 90) + 1));
                    });
                } catch (Throwable e) {
                    // a preview is a bonus: go quiet for a while and leave the real dictation alone
                    liveBlockedUntil = System.currentTimeMillis() + 10 * 60000L;
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    /** Music and videos play on while the mic is on, unless the user would rather they paused. */
    @SuppressWarnings("deprecation")
    private void quietMusic(boolean on) {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (on) { if (Prefs.sp(this).getBoolean(Prefs.PAUSE_MUSIC, false)) am.requestAudioFocus(null, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE); }
            else am.abandonAudioFocus(null);
        } catch (Throwable ignored) {
        }
    }

    /** Ends a recording nobody spoke into. Quiet speech we may have missed can still be used. */
    private void drop() {
        boolean keep = !autoStarted && peak >= 60 && pcm != null && pcm.size() > 2 * BYTES_PER_SEC;
        endRecording(true);
        if (keep) keepForRetry(pcm.toByteArray(), ask);
        setState(IDLE, null);
    }

    private void cancel() {
        leaveAfter = false;
        if (rec != null) endRecording(true);
        else if (state == BUSY) {
            job++;
            Groq.abortAll();
            setState(IDLE, "Cancelled");
        }
    }

    private void stopRecording(boolean cancel) {
        if (!cancel && recording) {
            if (isInputViewShown() && !isPrivateField()) targetPkg = currentPkg();
            // people tap stop while still finishing the last word: keep the mic open a beat longer
            setState(BUSY, "Transcribing...");
            final int j = ++job;
            ui.postDelayed(() -> { if (j == job && state == BUSY) endRecording(false); }, 400);
            return;
        }
        endRecording(cancel);
    }

    private void endRecording(boolean cancel) {
        if (rec == null && !recording) return;
        recording = false;
        try {
            if (recThread != null) recThread.join(600);
        } catch (InterruptedException ignored) {
        }
        try {
            if (rec != null) rec.stop();
        } catch (Exception ignored) {
        }
        if (rec != null) rec.release();
        rec = null;
        quietMusic(false);
        byte[] data = new byte[0];
        if (pcm != null) { synchronized (pcm) { data = pcm.toByteArray(); } }
        boolean tooShort = data.length < BYTES_PER_SEC * 4 / 10, leaving = leaveAfter;
        if (cancel) {
            job++;
            if (!tooShort && spoke()) keepForRetry(data, ask);
            setState(IDLE, "Cancelled");
            return;
        }
        if (tooShort) setState(IDLE, "Too short, try again");
        else if (peak < 60) // the recorder ran but got pure silence: the mic is blocked, muted or held by another app
            warn("The mic picked up no sound. Check the phone's mic privacy switch or close other apps using the mic");
        else if (!spoke()) { // the speech model makes words up when it is given silence
            keepForRetry(data, ask);
            setState(IDLE, "Didn't hear any words, try again");
        } else {
            process(data, ask);
            return;
        }
        if (leaving) switchKeyboard(); // nothing to type, so don't get in the way
    }

    private static void keepForRetry(byte[] data, Ask what) {
        retryAudio = data;
        retryAt = System.currentTimeMillis();
        retryAsk = what;
        retryFailed = false;
    }

    private static boolean canRetry() {
        if (retryAudio != null && System.currentTimeMillis() - retryAt > 10 * 60000L) retryAudio = null;
        return retryAudio != null;
    }

    private void retry() {
        if (state != IDLE || !canRetry()) return;
        if (isPrivateField()) { warn(NO_PASSWORDS); return; }
        if ((retryAsk.kind == Ask.CHANGE || retryAsk.isAgain()) && !(lastStillThere() && lastOut.trim().equals(retryAsk.about))) {
            retryAudio = null; // the text it was about is gone
            setState(IDLE, "The text has changed. Tap Talk to start again");
            return;
        }
        targetPkg = currentPkg();
        process(retryAudio, retryAsk);
    }

    // ---------- transcription + rewrite ----------
    /** What came out of a recording. */
    private static final class Made {
        String text, raw = "", error;
        boolean scratch; // "scratch that"
        boolean saved;   // a saved message, word for word
        String untidied; // why it was typed as heard
    }

    /** A recording and all the settings it is to be worked out with, read before leaving the main thread. */
    private final class Work {
        final int myJob; // -1 when nobody is waiting for it on the screen
        final byte[] data;
        final Ask what;
        final Context ctx = getApplicationContext();
        final String key = Prefs.get(ctx, Prefs.KEY, Prefs.BUILT_IN_KEY);
        final String stt = Prefs.get(ctx, Prefs.STT_MODEL, Prefs.DEF_STT);
        final String setLlm = Prefs.get(ctx, Prefs.LLM_MODEL, Prefs.DEF_LLM);
        final String lang, tone, extras = extras();
        final String vocab = Prefs.sp(ctx).getString(Prefs.VOCAB, Prefs.DEF_VOCAB).trim();
        final String style = Prefs.sp(ctx).getString(Prefs.STYLE, "").trim();
        final boolean polish = Prefs.sp(ctx).getBoolean(Prefs.POLISH, true);

        Work(int myJob, byte[] data, Ask what, String pkg) {
            this.myJob = myJob;
            this.data = data;
            this.what = what;
            lang = what.isAgain() ? what.lang : Prefs.speech(ctx);
            tone = !Prefs.sp(ctx).getBoolean(Prefs.APP_TONE, true) ? ""
                    : what.kind == Ask.REPLY ? Tone.reply(pkg)
                    : what.kind == Ask.WRITE ? Tone.write(pkg) : Tone.hint(pkg);
        }

        /** Runs in the background. */
        Made run() throws java.io.IOException {
            Made m = new Made();
            String text = Groq.transcribe(key, stt, lang, vocab, data);
            if (text.isEmpty()) { m.error = "Didn't catch that, try again"; return m; }
            text = m.raw = Learner.apply(ctx, Prefs.applySnippets(ctx, text));
            if (what.kind != Ask.EDIT && what.kind != Ask.CHANGE) {
                Saved s = Saved.said(ctx, text);
                if (s != null) { m.text = s.text; m.saved = true; return m; }
            }
            if (!what.written()) {
                String order = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z ]", "").trim();
                m.scratch = order.equals("scratch that") || order.equals("undo that") || order.equals("delete that");
                if (m.scratch) return m;
                if (order.equals("new line") || order.equals("new paragraph")) {
                    m.text = order.equals("new line") ? "\n" : "\n\n";
                    return m;
                }
                // if polishing stalls we still type this, but never the wrong language
                if (myJob >= 0 && !what.flip) pendingRaw = text;
            }
            heard(myJob, "\u201C" + text + "\u201D");
            String out = text;
            final String to = what.flip ? Groq.otherLanguage(text) : null;
            boolean el = to != null || Words.isGreek(text) || Words.isGreek(what.about);
            String llm = el ? Groq.greekModel(setLlm) : setLlm;
            String extra = el && to == null ? Groq.GREEK_RULE + extras : extras, in = to == null ? "" : Groq.writeIn(to);
            if (what.written()) {
                ui.post(() -> armWatchdog(myJob, POLISH_LIMIT_MS + 5000));
                if (what.kind == Ask.CHANGE || what.kind == Ask.EDIT) {
                    out = Groq.chat(key, llm, Groq.CHANGE_SYSTEM + extra, Groq.toChange(what.about, text));
                } else {
                    String system = what.kind == Ask.REPLY ? Groq.REPLY_SYSTEM + tone + extra + Groq.REPLY_EXAMPLES
                            : Groq.WRITE_SYSTEM + tone + extra;
                    String user = (what.kind == Ask.REPLY ? Groq.toReply(what.about, text) : Groq.toWrite(text)) + in;
                    out = to == null ? compose(myJob, key, llm, system, user, text)
                            : inLanguage(myJob, key, llm, system, user, to, true);
                }
                if (out.isEmpty()) { m.error = "Nothing came back" + AGAIN; return m; }
            } else if (to != null) {
                ui.post(() -> armWatchdog(myJob, POLISH_LIMIT_MS + 5000));
                out = inLanguage(myJob, key, llm, Groq.translateSystem(to) + tone + extra, Groq.toTranslate(text, to), to, false);
            } else if (polish && text.split("\\s+").length >= 5 && !(style.isEmpty() && Groq.clean(text) && !Learner.touches(ctx, text))) {
                ui.post(() -> armWatchdog(myJob, POLISH_LIMIT_MS));
                try {
                    String p = Groq.chat(key, llm, Groq.POLISH_SYSTEM + tone + extra,
                            "<dictation>\n" + text + "\n</dictation>")
                            .replaceAll("</?dictation>", "").trim();
                    boolean sane = !p.isEmpty() && p.length() <= text.length() * 1.6 + 80
                            && p.length() >= text.length() * 0.4
                            && Math.abs(Groq.greekPart(p) - Groq.greekPart(text)) < 0.35f; // never translated
                    if (sane) out = p;
                } catch (Groq.Refused e) {
                    if (e.code == 429) m.untidied = e.getMessage();
                } catch (Exception ignored) {
                    // keep the raw transcript if the rewrite fails
                }
            }
            m.text = Learner.apply(ctx, Prefs.applySnippets(ctx, out));
            return m;
        }
    }

    private void process(byte[] data, Ask asked) {
        final int myJob = ++job;
        final Ask what = asked.flipped(Prefs.translate(this));
        if (what.kind == Ask.TALK) talkAudio = data;
        ask = what;
        keepForRetry(data, what);
        pendingRaw = null;
        final Work work = new Work(myJob, data, what, targetPkg);
        final boolean mayWait = what.canWait() && mayRemember();
        final String pkg = targetPkg;
        setState(BUSY, "Transcribing...");
        armWatchdog(myJob, TRANSCRIBE_LIMIT_MS);
        pool.execute(() -> {
            try {
                final Made m;
                try { m = work.run(); } finally { Prefs.saveLeft(getApplicationContext()); }
                if (m.scratch) {
                    ui.post(() -> { if (myJob == job) { ui.removeCallbacks(watchdog); job++; retryAudio = null; undoLast(); } });
                    return;
                }
                finish(myJob, m.text, m.raw, what, m.error, m.saved);
                if (m.untidied != null && m.text != null) ui.post(() -> {
                    if (myJob + 1 == job && state == IDLE) warn("Typed as you said it, not tidied up. " + m.untidied);
                });
            } catch (Throwable e) {
                if (mayWait && Waiting.noSignal(e)) putAside(myJob, data, what, pkg, explain(e));
                else finish(myJob, null, "", what, explain(e) + AGAIN);
            }
        });
    }

    /** Translated text, or writing in a language other than the one spoken. Asks again if it comes back in the wrong one. */
    private String inLanguage(int myJob, String key, String llm, String system, String user, String to, boolean write)
            throws java.io.IOException {
        final boolean el = to.equals("Greek");
        String effort = write || el ? "medium" : "low";
        String out = greekMarks(clean(el ? Groq.chatNoSpare(key, llm, system, user, effort)
                : Groq.chat(key, llm, system, user, effort)), to);
        if (!out.isEmpty() && Groq.isIn(out, to)) return out;
        ui.post(() -> armWatchdog(myJob, POLISH_LIMIT_MS + 5000));
        user += Groq.wrongLanguage(to);
        out = greekMarks(clean(el ? Groq.chatNoSpare(key, llm, system, user, effort)
                : Groq.chat(key, llm, system, user, effort)), to);
        if (out.isEmpty() || !Groq.isIn(out, to)) throw new java.io.IOException("It didn't come back in " + to);
        return out;
    }

    /** A question in Greek ends in ; and models often forget. */
    private static String greekMarks(String s, String to) {
        return to.equals("Greek") ? s.replaceAll("(?<=[\\u0370-\\u03FF\\u1F00-\\u1FFF])\\?(?=\\s|$)", ";") : s;
    }

    private static String clean(String s) {
        return Groq.noGaps(Groq.unquote(s.replaceAll("</?(text|said|message)>", "").trim()));
    }

    // ---------- no signal: recordings that are typed up later ----------
    /** Puts a recording aside until there is internet. Runs in the background. */
    private void putAside(int myJob, byte[] data, Ask what, String pkg, String why) {
        final Waiting.Item kept = Waiting.keep(getApplicationContext(), data, what, pkg);
        ui.post(() -> {
            if (kept == null) { finish(myJob, null, "", what, why + AGAIN); return; }
            if (myJob != job) { Waiting.delete(this, kept); return; } // cancelled
            ui.removeCallbacks(watchdog);
            job++;
            retryAudio = null;
            boolean leaving = leaveAfter || Prefs.sp(this).getBoolean(Prefs.AUTO_RETURN, false);
            if (!destroyed && isInputViewShown() && currentPkg().equals(pkg)) places.put(kept.at, fieldText());
            warn((why.startsWith("No internet") ? "No internet" : "Weak signal") + ". Your recording is safe and will be typed up when you're back online");
            if (leaving && !destroyed) ui.postDelayed(() -> { if (state == IDLE && !destroyed) switchKeyboard(); }, 1200);
            tryLater();
        });
    }

    /** The phone says when it is back online, but a weak signal can come back without a word. */
    private void tryLater() {
        ui.removeCallbacks(typeUp);
        if (destroyed || Waiting.count(this) == 0) return;
        long[] secs = {30, 120, 300, 900};
        if (failedTries < 12) ui.postDelayed(typeUp, secs[Math.min(failedTries, 3)] * 1000);
    }

    private void typeUpWaiting(boolean asked) {
        ui.removeCallbacks(typeUp);
        if (destroyed || typingUp || Waiting.count(this) == 0) return;
        if (Prefs.get(this, Prefs.KEY, Prefs.BUILT_IN_KEY).isEmpty()) return;
        final java.util.List<Waiting.Item> all = Waiting.all(this);
        if (all.isEmpty()) return;
        final Waiting.Item it = all.get(0);
        final Context app = getApplicationContext();
        typingUp = true;
        if (asked) say("Typing up your recording...");
        showChips();
        pool.execute(() -> {
            Made m = null;
            Throwable problem = null;
            try {
                m = new Work(-1, Waiting.sound(app, it), it.ask, it.pkg).run();
                if (m.text == null && !m.scratch && m.raw.isEmpty()) m.text = ""; // there were no words in it
                else if (m.error != null) problem = new java.io.IOException("Nothing came back");
            } catch (Throwable e) {
                problem = e;
            }
            final Made made = m;
            final Throwable failed = problem;
            ui.post(() -> {
                typingUp = false;
                if (failed != null) {
                    failedTries++;
                    if (asked && state == IDLE) warn(explain(failed) + ". Your recording is still safe");
                    else if (active != null) active.showChips();
                    tryLater();
                    return;
                }
                failedTries = 0;
                Waiting.delete(app, it);
                DictateIME now = active != null ? active : this; // the keyboard may have been reopened meanwhile
                String text = made.text == null ? "" : made.text;
                if (text.trim().isEmpty()) {
                    if (made.raw.isEmpty() && now.state == IDLE) now.setState(IDLE, "There were no words in your saved recording");
                    else now.showChips();
                } else now.deliver(it, made);
                now.ui.post(now.typeUp); // the next one
            });
        });
    }

    /** Types it where it was meant to go if nothing has changed there, and otherwise offers it on a button. */
    private void deliver(Waiting.Item it, Made m) {
        Prefs.addHistory(this, m.text);
        String place = places.remove(it.at);
        boolean here = place != null && !destroyed && state == IDLE && isInputViewShown() && getCurrentInputConnection() != null
                && !isPrivateField() && grabSelection().isEmpty() && fieldText().equals(place);
        if (!here) {
            park(m.text);
            if (destroyed) return;
            if (isInputViewShown() && state == IDLE) setState(IDLE, "Your saved recording is typed up. Tap Insert to use it");
            else Toast.makeText(getApplicationContext(), "Your saved recording is typed up. Open GIOTATE and tap Insert",
                    Toast.LENGTH_LONG).show();
            return;
        }
        type(m.text, m.raw, true);
        lastWasTalk = it.ask.kind == Ask.TALK;
        Learner.countWords(this, m.text.trim().split("\\s+").length);
        String now = fieldText(); // the next recording follows on from this one
        for (java.util.Map.Entry<Long, String> e : places.entrySet()) if (e.getValue().equals(place)) e.setValue(now);
        setState(IDLE, "\u2713 " + m.text.trim().replaceAll("\\s+", " "));
    }

    private void watchNetwork(boolean on) {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (!on) { if (network != null) cm.unregisterNetworkCallback(network); network = null; return; }
            network = new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(android.net.Network n) {
                    // a moment for the connection to settle
                    ui.removeCallbacks(typeUp);
                    ui.postDelayed(() -> { failedTries = 0; typeUpWaiting(false); }, 1500);
                }
            };
            cm.registerNetworkCallback(new android.net.NetworkRequest.Builder()
                    .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), network);
        } catch (Throwable ignored) { // the timer and opening the keyboard still do it
        }
    }

    /** Only for what the banner says. Recordings are always sent first, whatever the phone thinks. */
    private boolean offline() {
        try {
            return ((android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetwork() == null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Writes a message or a reply. If nothing or only their own words come back, it asks once more. */
    private String compose(int myJob, String key, String llm, String system, String user, String said)
            throws java.io.IOException {
        String out = Groq.noGaps(Groq.unquote(Groq.chat(key, llm, system, user, "medium")));
        final boolean nothing = out.isEmpty();
        if (!nothing && !Groq.sameWords(said, out)) return out;
        ui.post(() -> armWatchdog(myJob, POLISH_LIMIT_MS + 5000));
        try {
            String again = Groq.noGaps(Groq.unquote(Groq.chat(key, llm, system,
                    nothing ? user : user + Groq.notMyWords(out), "low")));
            return again.isEmpty() ? out : again;
        } catch (java.io.IOException e) {
            return out;
        }
    }

    /** Names to spell right, fixes it has learned and the user's own style, for every request that writes text. */
    private String extras() {
        String v = Prefs.sp(this).getString(Prefs.VOCAB, Prefs.DEF_VOCAB).trim();
        if (v.length() > 3000) v = v.substring(0, 3000);
        String style = Prefs.sp(this).getString(Prefs.STYLE, "").trim();
        return (v.isEmpty() ? "" : " Spell these names exactly: " + v + ".") + Learner.hints(this)
                + (style.isEmpty() ? "" : " Style: " + style);
    }

    private String explain(Throwable e) {
        if (e instanceof java.net.SocketTimeoutException) return "Groq took too long to answer";
        if (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException)
            return "No internet connection";
        if (e instanceof java.io.IOException) return e.getMessage() == null ? "Connection dropped" : e.getMessage();
        try {
            Prefs.sp(this).edit().putString(Crash.LAST, Crash.trace(e)).apply();
        } catch (Throwable ignored) {
        }
        return "Error. Open the GIOTATE app to see the report";
    }

    private void armWatchdog(int myJob, long ms) {
        if (myJob != job || state != BUSY) return;
        watchJob = myJob;
        ui.removeCallbacks(watchdog);
        ui.postDelayed(watchdog, ms);
    }

    /** Nothing came back in time: never leave the keyboard stuck on the loading state. */
    private void onWatchdog() {
        if (watchJob != job || state != BUSY) return;
        String raw = pendingRaw;
        final byte[] data = retryAudio;
        final Ask what = ask;
        final String pkg = targetPkg;
        final int myJob = job;
        if (raw == null && data != null && retryAsk == what && what.canWait() && mayRemember()) {
            // no answer at all: most likely a weak signal
            watchJob = -1;
            new Thread(() -> putAside(myJob, data, what, pkg, "Groq took too long to answer. Check your internet")).start();
            Groq.abortAll();
            return;
        }
        Groq.abortAll();
        if (raw != null) { // transcript arrived, only the clean-up stalled: type the raw words
            finish(job, raw, raw, ask, null);
            return;
        }
        job++;
        leaveAfter = false;
        retryFailed = true;
        warn("Groq took too long to answer. Check your internet" + AGAIN);
    }

    void onBannerTap() {
        if (setupProblem() != null) { openApp(); return; }
        if (lettersOpen && state == IDLE && !isPrivateField() && (bannerFree || !canRetry())) {
            showVoice();
            setState(IDLE, null);
            return;
        }
        retry();
    }

    private void warn(String msg) {
        setState(IDLE, msg);
        if (status != null) status.setTextColor(WARN);
    }

    private void heard(int myJob, String msg) {
        ui.post(() -> { if (myJob == job && state == BUSY) status.setText(msg); });
    }

    private void finish(int myJob, String text, String raw, Ask what, String error) {
        finish(myJob, text, raw, what, error, false);
    }

    /** saved: a saved message, which says nothing about how they talk. */
    private void finish(int myJob, String text, String raw, Ask what, String error, boolean saved) {
        ui.post(() -> {
            if (myJob != job) return; // cancelled
            ui.removeCallbacks(watchdog);
            job++; // a late reply for this dictation can never type twice
            boolean asked = leaveAfter, leaving = asked || Prefs.sp(this).getBoolean(Prefs.AUTO_RETURN, false);
            leaveAfter = false;
            if (text == null) {
                retryFailed = error.endsWith(AGAIN);
                warn(error);
                return;
            }
            retryAudio = null;
            if (what.kind == Ask.REPLY) { Copied.answered(this, what.at); copied = null; }
            boolean spacing = text.trim().isEmpty();
            boolean here = !destroyed && isInputViewShown() && getCurrentInputConnection() != null
                    && currentPkg().equals(targetPkg) && !isPrivateField();
            if (!spacing && mayRemember()) Prefs.addHistory(this, text);
            if (!here) { // never type into a different app or a password box
                if (!spacing) keepForLater(text);
                setState(IDLE, "Your words are saved. Tap Insert to use them");
                return;
            }
            int words = text.trim().split("\\s+").length;
            if (what.kind == Ask.CHANGE) {
                replaceLast(text, "\u2713 Changed");
            } else if (what.isAgain()) {
                lastRaw = raw;
                lastWasTalk = true;
                replaceLast(text, "\u2713 " + text.trim().replaceAll("\\s+", " "));
            } else {
                type(text, what.kind == Ask.EDIT ? "" : raw, what.kind != Ask.EDIT);
                lastWasReply = what.kind == Ask.REPLY;
                lastWasTalk = what.kind == Ask.TALK;
                if (!spacing) Learner.countWords(this, words);
                if (!spacing && !saved && !what.written() && mayRemember()) Learner.remember(this, text, targetPkg);
                // suggestions while typing pick up the way they talk
                if (!spacing && !saved && mayRemember() && Typist.brain != null) Typist.brain.read(text);
                setState(IDLE, spacing ? "\u2713 New line" : "\u2713 " + text.trim().replaceAll("\\s+", " "));
            }
            if (Waiting.count(this) > 0) ui.post(typeUp); // there is internet after all
            if (leaving) ui.postDelayed(() -> {
                if (state != IDLE || destroyed) return;
                if (!asked) sayWhyLeaving();
                switchKeyboard();
            }, 250);
        });
    }

    /** The "go back" switch is easy to forget about, so the first few times say why the keyboard changed. */
    private void sayWhyLeaving() {
        int told = Prefs.sp(this).getInt("told_go_back", 0);
        if (told >= 3) return;
        Prefs.sp(this).edit().putInt("told_go_back", told + 1).apply();
        Toast.makeText(getApplicationContext(), "Back to your normal keyboard. To stay in GIOTATE, turn that off "
                + "in its settings", Toast.LENGTH_LONG).show();
    }

    /** Puts text at the cursor and remembers it for undo. gap: keep it apart from the word before. */
    private void type(String text, String raw, boolean gap) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        String out = text;
        String replaced = grabSelection();
        CharSequence before = ic.getTextBeforeCursor(1, 0);
        if (gap && before != null && before.length() > 0 && !Character.isWhitespace(text.charAt(0))) {
            char c = before.charAt(0);
            if (!Character.isWhitespace(c) && "([{\"'\u201C\u2018/@#".indexOf(c) < 0) out = " " + out;
        }
        ic.commitText(out, 1);
        lastOut = out;
        lastRaw = raw;
        lastReplaced = replaced;
        lastWasReply = lastWasTalk = false;
    }

    private void park(String text) {
        Prefs.park(this, text);
        if (active != null) active.showChips();
    }

    /** The words have nowhere to go right now: keep them here and on the clipboard. */
    private void keepForLater(String text) {
        park(text);
        try {
            boolean busy = Copied.justCopied(this); // don't wipe something the user has just copied
            if (!busy) ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText(Copied.LABEL, text));
            Toast.makeText(getApplicationContext(), busy ? "Your words are saved in GIOTATE. Tap Insert to use them"
                    : "Your words are copied. Paste them anywhere", Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }

    private void insertParked(String text) {
        if (text.isEmpty() || getCurrentInputConnection() == null) return;
        if (isPrivateField()) { warn("Not in a password box"); return; }
        type(text, text, true);
        Prefs.unpark(this, text);
        setState(IDLE, "\u2713 " + text);
    }

    /** A saved message or something copied goes in just as it is. over: how much typed text it takes the place of. */
    void insertWhole(String text, int over) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        CharSequence b = over == 0 ? "" : ic.getTextBeforeCursor(over, 0);
        String replaced = over == 0 ? grabSelection() : b == null ? "" : b.toString();
        ic.beginBatchEdit();
        if (over > 0) ic.deleteSurroundingText(over, 0);
        ic.commitText(text, 1);
        ic.endBatchEdit();
        forgetLast();
        if (isPrivateField()) return;
        lastOut = text;
        lastReplaced = replaced;
        showChips();
    }

    /** Back from the Paste page to the talking screen. */
    void pasted() {
        showVoice();
        setState(IDLE, "\u2713 Pasted");
    }

    // ---------- keys ----------
    private void addSelectionToDictionary() {
        String sel = grabSelection().trim();
        if (sel.isEmpty()) {
            status.setText("Select a word or name first, then tap Learn word");
        } else if (sel.length() > 40 || sel.contains("\n") || sel.contains(",")) {
            status.setText("Too long. Select just the word or name");
        } else if (Prefs.addWord(this, sel)) {
            status.setText("Learned \"" + sel + "\"");
        } else {
            status.setText("\"" + sel + "\" is already in your dictionary");
        }
    }

    void enter() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (enterSends()) ic.performEditorAction(getCurrentInputEditorInfo().imeOptions & EditorInfo.IME_MASK_ACTION);
        else sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
    }

    /** Enter sends, searches or moves on here, rather than starting a new line. */
    boolean enterSends() {
        EditorInfo ei = getCurrentInputEditorInfo();
        if (ei == null || (ei.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return false;
        int action = ei.imeOptions & EditorInfo.IME_MASK_ACTION;
        return action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED;
    }

    /** InputMethodService.switchToPreviousInputMethod (API 28), called by name. */
    private boolean switchPrev() {
        try {
            Object r = android.inputmethodservice.InputMethodService.class
                    .getMethod("switchToPreviousInputMethod").invoke(this);
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            return false;
        }
    }

    /** The way out. Mid-sentence it finishes and types the words first, then goes back. */
    private void leave() {
        if (state == IDLE || leaveAfter) { switchKeyboard(); return; } // a second tap leaves right now
        if (state == REC && !spoke()) { drop(); switchKeyboard(); return; }
        if (state == REC) stopRecording(false);
        leaveAfter = true;
        status.setText("Typing your words, then back to your keyboard");
    }

    private void switchKeyboard() {
        if (Build.VERSION.SDK_INT >= 28 && (switchPrev() || switchNext())) return;
        showPicker();
    }

    /** InputMethodService.switchToNextInputMethod (API 28), called by name. */
    private boolean switchNext() {
        try {
            return Boolean.TRUE.equals(android.inputmethodservice.InputMethodService.class
                    .getMethod("switchToNextInputMethod", boolean.class).invoke(this, false));
        } catch (Throwable t) {
            return false;
        }
    }

    private void showPicker() {
        ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE)).showInputMethodPicker();
    }

    /** Returns what is missing, or null when ready to dictate. */
    private String setupProblem() {
        if (Prefs.get(this, Prefs.KEY, Prefs.BUILT_IN_KEY).isEmpty())
            return "No Groq key yet. Add it in the GIOTATE app (tap here)";
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return "Mic not allowed yet. Open the GIOTATE app (tap here)";
        return null;
    }

    void openSettings() { open(MainActivity.class); }

    private void openApp() {
        boolean needsMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                && !Prefs.get(this, Prefs.KEY, Prefs.BUILT_IN_KEY).isEmpty();
        open(needsMic ? MicPermissionActivity.class : MainActivity.class);
    }

    private void open(Class<?> screen) {
        try {
            startActivity(new Intent(this, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {
        }
    }

    // ---------- ui helpers ----------
    private void setState(int s, String msg) {
        state = s;
        if (s == IDLE) leaveAfter = false;
        if (s != BUSY) ui.removeCallbacks(watchdog);
        if (status == null) return;
        if (wave != null)
            wave.setMode(s == REC ? WaveView.LIVE : s == BUSY ? WaveView.WORKING : WaveView.IDLE,
                    s == REC ? GREEN : s == BUSY ? AMBER : GREEN);
        bannerFree = msg == null || msg.startsWith("\u2713") || msg.equals("Undone") || msg.equals("Cancelled");
        String problem = msg == null ? setupProblem() : null;
        say(problem != null ? problem : msg != null ? msg : hint());
        if (problem != null) { status.setTextColor(WARN); bannerFree = false; }
        if (lettersOpen) letterPanel.note(msg, s == BUSY);
        ui.removeCallbacks(tick);
        int color = s == REC ? RED : s == BUSY ? AMBER : GREEN;
        int ink = s == REC ? Color.WHITE : INK;
        mic.setBackground(keyShape(color, 16));
        mic.setContentDescription(s == REC ? "Stop" : s == BUSY ? "Working" : "Talk");
        root.setKeepScreenOn(s == REC); // the screen going to sleep would end the recording
        micIcon.setImageResource(s == REC ? R.drawable.ic_stop : R.drawable.ic_mic);
        micIcon.setColorFilter(ink);
        micLabel.setTextColor(ink);
        micLabel.setText(s == REC ? "0:00" : s == BUSY ? "Working" : "Talk");
        // while working the label stands alone so it has the whole key to itself
        micIcon.setVisibility(s == BUSY ? View.GONE : View.VISIBLE);
        micLabel.setPadding(s == BUSY ? 0 : dp(10), 0, 0, 0);
        if (s == REC) { recStart = System.currentTimeMillis(); ui.postDelayed(tick, 500); }
        showPurple();
        showChips();
    }

    private LinearLayout.LayoutParams lp(float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, weight);
        p.setMargins(dp(3), dp(3), dp(3), dp(3));
        return p;
    }

    int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
