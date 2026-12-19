package com.gio.dictate;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Slim voice keyboard: opens listening, tap to finish, text is typed, then it steps aside. */
public class DictateIME extends InputMethodService {
    private static final int IDLE = 0, REC = 1, BUSY = 2;
    private static final int MAX_BYTES = Groq.SAMPLE_RATE * 2 * 300; // 5 minutes
    private static final int GREEN = 0xFF2FBF71, RED = 0xFFE5484D, AMBER = 0xFFF0A92B,
            KEY = 0xFF1B2028, BG = 0xFF0E1116, PURPLE = 0xFF7C5CFF;
    private static final int TEXT = 0xFF8C96A3, WARN = 0xFFFF8A80, INK = 0xFF06140C;

    private final Handler ui = new Handler(Looper.getMainLooper());
    // cached pool: a stuck network call can never block the next dictation
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private static final long TRANSCRIBE_LIMIT_MS = 35000, POLISH_LIMIT_MS = 15000;

    private WaveView wave;
    private volatile int peak; // loudest sample in this recording, to spot a silent mic
    private byte[] retryAudio; // kept after a failure so a tap on the banner can retry
    private boolean retryCommand;
    private String retrySel = "";
    private volatile String pendingRaw; // transcript waiting on the polish step
    private int watchJob = -1;
    private final Runnable watchdog = () -> onWatchdog();

    private TextView status, micLabel;
    private LinearLayout mic;
    private ImageView micIcon, ai, globe;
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
    private boolean commandMode;
    private String selected = "";
    private int job; // bumps on cancel so stale results are dropped
    private boolean fresh; // true right after the user switched to this keyboard

    @Override
    public void onCreate() {
        super.onCreate();
        Prefs.migrate(this);
        Crash.install(this);
        fresh = true;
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
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(8), dp(4), dp(8), dp(10));

        // banner: the status or your words, with the live sound wave underneath (never overlapping)
        LinearLayout banner = new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        wave = new WaveView(this);
        status = new TextView(this);
        status.setTextColor(TEXT);
        status.setTextSize(13);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(10), dp(2), dp(10), dp(2));
        status.setMaxLines(2);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setOnClickListener(v -> onBannerTap());
        wave.setOnClickListener(v -> onBannerTap());
        banner.addView(status, new LinearLayout.LayoutParams(-1, -2));
        banner.addView(wave, new LinearLayout.LayoutParams(-1, dp(30)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.setMargins(0, dp(2), 0, dp(6));
        root.addView(banner, blp);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        globe = iconKey(R.drawable.ic_keyboard, KEY);
        globe.setOnClickListener(v -> {
            if (state == REC) { stopRecording(true); return; }
            if (state == BUSY) { job++; setState(IDLE, "Cancelled"); return; }
            switchKeyboard();
        });
        globe.setOnLongClickListener(v -> { showPicker(); return true; });
        ImageView add = iconKey(R.drawable.ic_add, KEY);
        add.setOnClickListener(v -> addSelectionToDictionary());
        ai = iconKey(R.drawable.ic_spark, PURPLE);
        ai.setOnClickListener(v -> onMic(true));

        mic = new LinearLayout(this);
        mic.setGravity(Gravity.CENTER);
        mic.setClickable(true);
        micIcon = new ImageView(this);
        micIcon.setImageResource(R.drawable.ic_mic);
        mic.addView(micIcon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        micLabel = new TextView(this);
        micLabel.setTextSize(15);
        micLabel.setTypeface(Typeface.DEFAULT_BOLD);
        micLabel.setPadding(dp(8), 0, 0, 0);
        micLabel.setSingleLine(true); // never wrap into a column of letters on narrow phones
        micLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mic.addView(micLabel);
        mic.setOnClickListener(v -> onMic(false));

        ImageView back = iconKey(R.drawable.ic_back, KEY);
        repeatable(back, () -> sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL));
        ImageView enter = iconKey(R.drawable.ic_enter, KEY);
        enter.setOnClickListener(v -> enter());
        row.addView(globe, lp(1.15f));
        row.addView(add, lp(1.15f));
        row.addView(ai, lp(1.15f));
        TextView space = new TextView(this);
        space.setText("space");
        space.setTextColor(TEXT);
        space.setTextSize(14);
        space.setGravity(Gravity.CENTER);
        space.setBackground(round(KEY));
        space.setClickable(true);
        repeatable(space, () -> {
            InputConnection sic = getCurrentInputConnection();
            if (sic != null) sic.commitText(" ", 1);
        });
        row.addView(mic, lp(2.6f));
        row.addView(space, lp(1.3f));
        row.addView(back, lp(1.2f));
        row.addView(enter, lp(1.2f));
        root.addView(row, new LinearLayout.LayoutParams(-1, -2));
        // the system can rebuild the view mid-dictation: keep the real state, never reset to idle
        setState(state, state == REC ? "Listening. Tap stop when done"
                : state == BUSY ? "Transcribing..." : null);
        return root;
    }

    private ImageView iconKey(int res, int color) {
        ImageView v = new ImageView(this);
        v.setImageResource(res);
        v.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        v.setPadding(dp(2), dp(18), dp(2), dp(18)); // icon stays about 24dp even on narrow keys
        v.setBackground(round(color));
        v.setClickable(true);
        return v;
    }

    private GradientDrawable round(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(14));
        return g;
    }

    /** Looks at what is in the field now and learns from any fixes made to the last dictation. */
    private void learn() {
        try {
            InputConnection ic = getCurrentInputConnection();
            EditorInfo ei = getCurrentInputEditorInfo();
            if (ic == null || ei == null) return;
            CharSequence before = ic.getTextBeforeCursor(4000, 0), after = ic.getTextAfterCursor(1000, 0);
            String field = (before == null ? "" : before.toString()) + (after == null ? "" : after.toString());
            String msg = Learner.check(this, field, ei.packageName);
            if (msg != null && status != null && state == IDLE) status.setText(msg);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        if (state != IDLE) return;
        setState(IDLE, null);
        learn();
        boolean auto = fresh && Prefs.sp(this).getBoolean(Prefs.AUTO_LISTEN, true)
                && setupProblem() == null && !isPassword(info);
        fresh = false;
        if (auto) ui.postDelayed(() -> { if (state == IDLE && isInputViewShown()) onMic(false); }, 250);
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        if (state == REC) stopRecording(true);
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onDestroy() {
        if (state == REC) stopRecording(true);
        pool.shutdownNow();
        super.onDestroy();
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
    private void onMic(boolean command) {
        try {
            onMicInner(command);
        } catch (Throwable t) {
            Prefs.sp(this).edit().putString(Crash.LAST, Crash.trace(t)).apply();
            recording = false;
            if (rec != null) { try { rec.release(); } catch (Throwable ignored) { } rec = null; }
            setState(IDLE, "Error. Open the GIOTATE app to see the report");
        }
    }

    private String grabSelection() {
        InputConnection ic = getCurrentInputConnection();
        CharSequence s = ic == null ? null : ic.getSelectedText(0);
        return s == null ? "" : s.toString();
    }

    private void onMicInner(boolean command) {
        if (state == BUSY) { status.setText("Still working. Tap X to cancel"); return; }
        if (state == REC) {
            if (command && !commandMode) { // switch the live recording into an edit instruction
                commandMode = true;
                selected = grabSelection();
                status.setText(selected.isEmpty() ? "Say what to write, then tap stop"
                                                  : "Say how to change the selection, then tap stop");
                ai.setAlpha(0.35f);
                ai.setEnabled(false);
                return;
            }
            stopRecording(false);
            return;
        }
        String problem = setupProblem();
        if (problem != null) {
            setState(IDLE, null);
            openApp();
            return;
        }
        mic.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        learn();
        commandMode = command;
        selected = command ? grabSelection() : "";
        try {
            int min = AudioRecord.getMinBufferSize(Groq.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Groq.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 6400));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException();
            rec.startRecording();
        } catch (Exception e) {
            if (rec != null) rec.release();
            rec = null;
            setState(IDLE, "Mic unavailable. Is another app using it?");
            status.setTextColor(WARN);
            return;
        }
        pcm = new ByteArrayOutputStream();
        recording = true;
        peak = 0;
        retryAudio = null;
        final AudioRecord r = rec;
        final ByteArrayOutputStream out = pcm;
        final WaveView wv = wave;
        recThread = new Thread(() -> {
            byte[] buf = new byte[1280]; // 40 ms per read, smooth enough for the wave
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
                    float lv = (float) Math.max(0, Math.min(1, (db + 58) / 46));
                    if (wv != null) wv.push(lv);
                    if (out.size() >= MAX_BYTES) {
                        ui.post(() -> { if (state == REC) stopRecording(false); });
                        break;
                    }
                } else if (n < 0) {
                    break;
                }
            }
        });
        recThread.start();
        String hint = command
                ? (selected.isEmpty() ? "Say what to write, then tap stop"
                                      : "Say how to change the selection, then tap stop")
                : "Listening. Tap stop when done";
        setState(REC, hint);
    }

    private void stopRecording(boolean cancel) {
        if (!cancel && recording) {
            // people tap stop while still finishing the last word: keep the mic open a beat longer
            setState(BUSY, "Transcribing...");
            final int j = ++job;
            ui.postDelayed(() -> endRecording(j != job || state != BUSY), 400);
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
        byte[] data = new byte[0];
        if (pcm != null) { synchronized (pcm) { data = pcm.toByteArray(); } }
        if (cancel) { setState(IDLE, "Cancelled"); return; }
        if (data.length < Groq.SAMPLE_RATE * 2 * 4 / 10) { setState(IDLE, "Too short, try again"); return; }
        if (peak < 60) {
            // the recorder ran but got pure silence: the mic is blocked, muted or held by another app
            warn("The mic picked up no sound. Check the phone's mic privacy switch or close other apps using the mic");
            return;
        }
        process(data, commandMode, selected);
    }

    // ---------- transcription + rewrite ----------
    private void process(byte[] data, boolean command, String sel) {
        final int myJob = ++job;
        final Context ctx = getApplicationContext();
        final String key = Prefs.get(this, Prefs.KEY, Prefs.BUILT_IN_KEY);
        final String stt = Prefs.get(this, Prefs.STT_MODEL, Prefs.DEF_STT);
        final String llm = Prefs.get(this, Prefs.LLM_MODEL, Prefs.DEF_LLM);
        final String lang = Prefs.sp(this).getString(Prefs.LANG, "en").trim();
        final String vocab = Prefs.sp(this).getString(Prefs.VOCAB, Prefs.DEF_VOCAB).trim();
        final String hints = Learner.hints(this);
        final String style = Prefs.sp(this).getString(Prefs.STYLE, "").trim();
        final boolean polish = Prefs.sp(this).getBoolean(Prefs.POLISH, true);
        retryAudio = data;
        retryCommand = command;
        retrySel = sel;
        pendingRaw = null;
        setState(BUSY, "Transcribing...");
        armWatchdog(myJob, TRANSCRIBE_LIMIT_MS);
        pool.execute(() -> {
            try {
                String text = Groq.transcribe(key, stt, lang, vocab, data);
                if (text.isEmpty()) { finish(myJob, null, "Didn't catch that, try again"); return; }
                text = Learner.apply(ctx, Prefs.applySnippets(ctx, text));
                if (!command) pendingRaw = text; // if polishing stalls we still type this
                say(myJob, "\u201C" + text + "\u201D");
                String v = vocab.length() > 3000 ? vocab.substring(0, 3000) : vocab;
                String extra = (v.isEmpty() ? "" : " Spell these names exactly: " + v + ".")
                        + hints + (style.isEmpty() ? "" : " Style: " + style);
                String out = text;
                if (command) {
                    ui.post(() -> armWatchdog(myJob, POLISH_LIMIT_MS + 5000));
                    String user = "<instruction>\n" + text + "\n</instruction>";
                    if (!sel.trim().isEmpty())
                        user = "<selected_text>\n" + sel + "\n</selected_text>\n" + user;
                    out = Groq.chat(key, llm, Groq.COMMAND_SYSTEM + extra, user);
                    if (out.isEmpty()) { finish(myJob, null, "AI returned nothing"); return; }
                } else if (polish && text.split("\\s+").length >= 5) {
                    ui.post(() -> armWatchdog(myJob, POLISH_LIMIT_MS));
                    try {
                        String p = Groq.chat(key, llm, Groq.POLISH_SYSTEM + extra,
                                "<dictation>\n" + text + "\n</dictation>")
                                .replaceAll("</?dictation>", "").trim();
                        boolean sane = !p.isEmpty() && p.length() <= text.length() * 1.6 + 80
                                && p.length() >= text.length() * 0.4;
                        if (sane) out = p;
                    } catch (Exception ignored) {
                        // keep the raw transcript if the rewrite fails
                    }
                }
                finish(myJob, Learner.apply(ctx, Prefs.applySnippets(ctx, out)), null);
            } catch (Throwable e) {
                String m = e.getMessage();
                if (e instanceof java.net.SocketTimeoutException) m = "Groq took too long to answer";
                else if (e instanceof java.net.UnknownHostException
                        || e instanceof java.net.ConnectException) m = "No internet connection";
                else if (!(e instanceof java.io.IOException)) {
                    try { Prefs.sp(ctx).edit().putString(Crash.LAST, Crash.trace(e)).apply(); }
                    catch (Throwable ignored) { }
                    m = "Error. Open the GIOTATE app to see the report";
                }
                finish(myJob, null, (m == null ? "Something went wrong" : m) + ". Tap here to retry");
            }
        });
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
        Groq.abortAll();
        if (raw != null) { // transcript arrived, only the clean-up stalled: type the raw words
            int j = job;
            finish(j, raw, null);
            return;
        }
        job++;
        warn("Groq took too long to answer. Check your internet, then tap here to retry");
    }

    private void onBannerTap() {
        if (setupProblem() != null) { openApp(); return; }
        if (state == IDLE && retryAudio != null) {
            byte[] a = retryAudio;
            commandMode = retryCommand;
            process(a, retryCommand, retrySel);
        }
    }

    private void warn(String msg) {
        setState(IDLE, msg);
        status.setTextColor(WARN);
    }

    private void say(int myJob, String msg) {
        ui.post(() -> { if (myJob == job && state == BUSY) status.setText(msg); });
    }

    private void finish(int myJob, String text, String error) {
        ui.post(() -> {
            if (myJob != job) return; // cancelled
            ui.removeCallbacks(watchdog);
            job++; // a late reply for this dictation can never type twice
            if (text == null) {
                warn(error);
                return;
            }
            retryAudio = null;
            Prefs.addHistory(this, text);
            InputConnection ic = getCurrentInputConnection();
            int words = text.trim().split("\\s+").length;
            if (ic == null) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("GIOTATE", text));
                retryAudio = null;
                setState(IDLE, "Copied to clipboard (" + words + " words)");
                return;
            }
            String out = text;
            if (!commandMode) {
                CharSequence before = ic.getTextBeforeCursor(1, 0);
                if (before != null && before.length() > 0) {
                    char c = before.charAt(0);
                    if (!Character.isWhitespace(c) && c != '(' && c != '"' && c != '\'') out = " " + out;
                }
            }
            ic.commitText(out, 1);
            Learner.countWords(this, words);
            EditorInfo ei = getCurrentInputEditorInfo();
            if (!commandMode) Learner.remember(this, text, ei == null ? "" : ei.packageName);
            setState(IDLE, "\u2713 " + text.trim().replaceAll("\\s+", " "));
            if (Prefs.sp(this).getBoolean(Prefs.AUTO_RETURN, false) && Build.VERSION.SDK_INT >= 28) {
                ui.postDelayed(() -> {
                    try {
                        if (state == IDLE) switchPrev();
                    } catch (Throwable ignored) {
                    }
                }, 300);
            }
        });
    }

    // ---------- keys ----------
    private void addSelectionToDictionary() {
        String sel = grabSelection().trim();
        if (sel.isEmpty()) {
            status.setText("Select a word or name first, then tap +");
        } else if (sel.length() > 40 || sel.contains("\n") || sel.contains(",")) {
            status.setText("Too long. Select just the word or name");
        } else if (Prefs.addWord(this, sel)) {
            status.setText("Learned \"" + sel + "\"");
        } else {
            status.setText("\"" + sel + "\" is already in your dictionary");
        }
    }

    private void enter() {
        InputConnection ic = getCurrentInputConnection();
        EditorInfo ei = getCurrentInputEditorInfo();
        if (ic == null) return;
        if (ei != null) {
            int action = ei.imeOptions & EditorInfo.IME_MASK_ACTION;
            boolean noAction = (ei.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0;
            if (!noAction && action != EditorInfo.IME_ACTION_NONE
                    && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                ic.performEditorAction(action);
                return;
            }
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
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

    private void switchKeyboard() {
        boolean ok = false;
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                ok = switchPrev();
            } catch (Exception ignored) {
            }
        }
        if (!ok) showPicker();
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

    private void openApp() {
        try {
            Class<?> target = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED && !Prefs.get(this, Prefs.KEY, Prefs.BUILT_IN_KEY).isEmpty()
                    ? MicPermissionActivity.class : MainActivity.class;
            startActivity(new Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {
        }
    }

    // ---------- ui helpers ----------
    private void setState(int s, String msg) {
        state = s;
        if (s != BUSY) ui.removeCallbacks(watchdog);
        if (status == null) return;
        if (wave != null)
            wave.setMode(s == REC ? WaveView.LIVE : s == BUSY ? WaveView.WORKING : WaveView.IDLE,
                    s == REC ? GREEN : s == BUSY ? AMBER : GREEN);
        status.setTextColor(TEXT);
        if (msg == null) {
            msg = setupProblem();
            if (msg != null) status.setTextColor(WARN);
            else msg = "Tap the mic and talk";
        }
        status.setText(msg);
        ui.removeCallbacks(tick);
        int color = s == REC ? RED : s == BUSY ? AMBER : GREEN;
        int ink = s == REC ? Color.WHITE : INK;
        mic.setBackground(round(color));
        micIcon.setImageResource(s == REC ? R.drawable.ic_stop : R.drawable.ic_mic);
        micIcon.setColorFilter(ink);
        micLabel.setTextColor(ink);
        micLabel.setText(s == REC ? "0:00" : s == BUSY ? "Working" : "Talk");
        // while working the label stands alone so it has the whole key to itself
        micIcon.setVisibility(s == BUSY ? View.GONE : View.VISIBLE);
        micLabel.setPadding(s == BUSY ? 0 : dp(8), 0, 0, 0);
        if (s == REC) { recStart = System.currentTimeMillis(); ui.postDelayed(tick, 500); }
        globe.setImageResource(s == IDLE ? R.drawable.ic_keyboard : R.drawable.ic_close);
        boolean aiOn = s == IDLE || (s == REC && !commandMode);
        ai.setAlpha(aiOn ? 1f : 0.35f);
        ai.setEnabled(aiOn);
    }

    private LinearLayout.LayoutParams lp(float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(60), weight);
        p.setMargins(dp(3), 0, dp(3), 0);
        return p;
    }

    private void repeatable(View v, Runnable action) {
        final Runnable[] loop = new Runnable[1];
        loop[0] = () -> { action.run(); ui.postDelayed(loop[0], 60); };
        v.setOnTouchListener((view, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                action.run();
                ui.postDelayed(loop[0], 400);
            } else if (e.getAction() == MotionEvent.ACTION_UP
                    || e.getAction() == MotionEvent.ACTION_CANCEL) {
                ui.removeCallbacks(loop[0]);
            }
            return true;
        });
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
