package com.gio.dictate;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.NumberFormat;

/** Setup and settings screen. */
public class MainActivity extends Activity {
    private static final int BG = 0xFF0E1116, CARD = 0xFF171B22, LINE = 0xFF252C36, INK = 0xFFE8ECF1,
            MUTED = 0xFF8C96A3, ACCENT = 0xFF2FBF71, DARK = 0xFF06140C, WARN = 0xFFFF8A80;

    private EditText key, style, vocab, snippets, learned, stt, llm, lang;
    private Switch polish, autoListen, autoReturn;
    private TextView pillMic, pillKb, pillKey, keyStatus;
    private String vocabLoaded = "", learnedLoaded = "";
    private boolean built;
    private LinearLayout updateBox;
    private TextView updateBtn, updateNote;
    private Updater.Info pendingUpdate;
    private long lastCheck;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs.migrate(this);
        Crash.install(this);
        try {
            buildUi();
            built = true;
        } catch (Throwable t) {
            showError("GIOTATE hit an error while opening. Screenshot this for Claude:", Crash.trace(t));
        }
    }

    private void showError(String heading, String detail) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(18), dp(18), dp(18));
        col.addView(text(heading, 16, INK, true));
        TextView t = text(detail, 11, MUTED, false);
        t.setTextIsSelectable(true);
        col.addView(t);
        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        setContentView(sv);
    }

    private boolean setupDone() {
        return micOk() && keyboardOn() && !Prefs.get(this, Prefs.KEY, Prefs.BUILT_IN_KEY).isEmpty();
    }

    private void buildUi() {
        SharedPreferences sp = Prefs.sp(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(28), dp(16), dp(40));

        // header
        TextView title = text("GIOTATE", 30, INK, true);
        col.addView(title);
        long words = sp.getLong(Learner.WORDS, 0);
        TextView sub = text(words > 0
                ? NumberFormat.getIntegerInstance().format(words) + " words dictated"
                : "Talk instead of typing. No limits.", 14, MUTED, false);
        sub.setPadding(0, dp(2), 0, dp(10));
        col.addView(sub);

        updateBox = new LinearLayout(this);
        updateBox.setOrientation(LinearLayout.VERTICAL);
        updateBox.setVisibility(android.view.View.GONE);
        updateNote = caption("");
        updateBtn = button("Update now", true);
        updateBtn.setOnClickListener(v -> doUpdate());
        updateBox.addView(updateNote);
        updateBox.addView(updateBtn);
        col.addView(updateBox);

        boolean done = setupDone();
        if (!done) col.addView(setupCard(sp));

        // try it
        LinearLayout tryCard = card(col, "Try it");
        EditText test = input("", "Tap here, switch to GIOTATE, and talk", true);
        test.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        test.setMinLines(3);
        tryCard.addView(test);
        TextView pick = button("Switch keyboard", false);
        pick.setOnClickListener(v -> ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                .showInputMethodPicker());
        tryCard.addView(pick);

        // behaviour
        LinearLayout beh = card(col, "Behaviour");
        autoListen = toggle("Start listening when I switch to it", sp.getBoolean(Prefs.AUTO_LISTEN, true));
        beh.addView(autoListen);
        autoReturn = toggle("Go back to my normal keyboard after each dictation",
                sp.getBoolean(Prefs.AUTO_RETURN, false));
        beh.addView(autoReturn);
        polish = toggle("AI polish every dictation", sp.getBoolean(Prefs.POLISH, true));
        beh.addView(polish);
        beh.addView(caption("Writing style (optional)"));
        style = input(sp.getString(Prefs.STYLE, ""), "e.g. Casual and short, like a text message", false);
        beh.addView(style);

        // dictionary
        LinearLayout dict = card(col, "Dictionary");
        dict.addView(caption("Names and jargon it should always spell right, comma separated. "
                + "From any app: select a word, then tap + on the keyboard."));
        vocab = input(sp.getString(Prefs.VOCAB, Prefs.DEF_VOCAB), "Acme Ltd, Jane Smith", true);
        dict.addView(vocab);

        // learned
        LinearLayout lrn = card(col, "Learned from your corrections");
        lrn.addView(caption("When you fix a word it got wrong, it notices next time the keyboard opens "
                + "in that app and remembers the fix. Delete any line you don't want."));
        learned = input(sp.getString(Learner.LEARNED, ""), "Nothing learned yet", true);
        lrn.addView(learned);

        // phrases
        LinearLayout phr = card(col, "Phrases");
        phr.addView(caption("One per line: what you say = what it types. For shortcuts like your "
                + "email, and fixes you want applied every time."));
        snippets = input(sp.getString(Prefs.SNIPPETS, Prefs.DEF_SNIPPETS), "my email = you@example.com", true);
        snippets.setMinLines(3);
        phr.addView(snippets);

        // keys guide
        LinearLayout guide = card(col, "The keys");
        guide.addView(guideRow(R.drawable.ic_mic, "Talk", "Tap to start, tap to stop."));
        guide.addView(guideRow(R.drawable.ic_spark, "Edit", "Select text, tap it, say how to change it. "
                + "Nothing selected: say what you want written."));
        guide.addView(guideRow(R.drawable.ic_add, "Learn", "Adds the selected word to your dictionary."));
        guide.addView(guideRow(R.drawable.ic_keyboard, "Keyboard", "Back to your normal keyboard. "
                + "Cancels while recording."));

        // history
        LinearLayout hist = card(col, "Recent dictations");
        boolean any = false;
        try {
            org.json.JSONArray h = new org.json.JSONArray(sp.getString(Prefs.HISTORY, "[]"));
            for (int n = 0; n < h.length() && n < 20; n++) {
                final String item = h.getString(n);
                if (any) hist.addView(divider());
                TextView t = text(item, 14, INK, false);
                t.setPadding(0, dp(10), 0, dp(10));
                t.setMaxLines(4);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setOnClickListener(v -> {
                    ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE))
                            .setPrimaryClip(ClipData.newPlainText("GIOTATE", item));
                    Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
                });
                hist.addView(t);
                any = true;
            }
        } catch (Exception ignored) {
        }
        if (any) {
            hist.addView(caption("Tap one to copy it."));
            TextView clearH = button("Clear history", false);
            clearH.setOnClickListener(v -> { sp.edit().remove(Prefs.HISTORY).apply(); recreate(); });
            hist.addView(clearH);
        } else {
            hist.addView(caption("Nothing yet."));
        }

        if (done) col.addView(setupCard(sp));

        // advanced
        LinearLayout adv = card(col, "Advanced");
        adv.addView(caption("Speech model"));
        stt = input(sp.getString(Prefs.STT_MODEL, Prefs.DEF_STT), Prefs.DEF_STT, false);
        adv.addView(stt);
        adv.addView(caption("Rewrite model"));
        llm = input(sp.getString(Prefs.LLM_MODEL, Prefs.DEF_LLM), Prefs.DEF_LLM, false);
        adv.addView(llm);
        adv.addView(caption("Language code (blank = auto detect)"));
        lang = input(sp.getString(Prefs.LANG, "en"), "en", false);
        adv.addView(lang);
        adv.addView(caption("Settings save automatically. Audio and text go to Groq for processing."));

        String crash = sp.getString(Crash.LAST, "");
        if (!crash.isEmpty()) {
            LinearLayout cr = card(col, "Last crash (screenshot for Claude)");
            TextView c = text(crash, 11, MUTED, false);
            c.setTextIsSelectable(true);
            cr.addView(c);
            TextView clear = button("Clear crash report", false);
            clear.setOnClickListener(v -> { sp.edit().remove(Crash.LAST).apply(); recreate(); });
            cr.addView(clear);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.addView(col);
        setContentView(scroll);
    }

    private View setupCard(SharedPreferences sp) {
        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        LinearLayout c = card(holder, "Setup");
        pillMic = pill();
        c.addView(setupRow("Microphone", pillMic,
                v -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1)));
        c.addView(divider());
        pillKb = pill();
        c.addView(setupRow("GIOTATE keyboard", pillKb,
                v -> startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))));
        c.addView(divider());
        pillKey = pill();
        c.addView(setupRow("Groq key", pillKey, v -> startActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://console.groq.com/keys")))));
        c.addView(caption("Free at console.groq.com. Sign in, tap Create API Key, copy it, paste below."));
        key = input(sp.getString(Prefs.KEY, ""), Prefs.BUILT_IN_KEY.isEmpty() ? "gsk_..." : "Team key built in, leave blank", false);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setTypeface(Typeface.MONOSPACE);
        c.addView(key);
        TextView paste = button("Paste and test key", true);
        keyStatus = caption("");
        paste.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (key.getText().toString().trim().isEmpty() && cm.hasPrimaryClip()
                    && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (clip != null) key.setText(clip.toString().trim());
            }
            testKey();
        });
        c.addView(paste);
        c.addView(keyStatus);
        return holder;
    }

    private void testKey() {
        final String k = key.getText().toString().trim();
        if (k.isEmpty()) { keyStatus.setText("No key yet. Copy it from Groq first."); return; }
        Prefs.sp(this).edit().putString(Prefs.KEY, k).apply();
        keyStatus.setTextColor(MUTED);
        keyStatus.setText("Testing key...");
        new Thread(() -> {
            final String problem = Groq.testKey(k);
            runOnUiThread(() -> {
                keyStatus.setTextColor(problem == null ? ACCENT : WARN);
                keyStatus.setText(problem == null ? "Key works. You are ready to dictate." : problem);
                refreshSteps();
            });
        }).start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!built) return;
        vocabLoaded = Prefs.sp(this).getString(Prefs.VOCAB, Prefs.DEF_VOCAB);
        vocab.setText(vocabLoaded);
        learnedLoaded = Prefs.sp(this).getString(Learner.LEARNED, "");
        learned.setText(learnedLoaded);
        refreshSteps();
        checkForUpdate();
    }

    private void checkForUpdate() {
        if (System.currentTimeMillis() - lastCheck < 60000) return;
        lastCheck = System.currentTimeMillis();
        Updater.check(this, (info, err) -> runOnUiThread(() -> {
            pendingUpdate = info;
            if (info == null) { updateBox.setVisibility(android.view.View.GONE); return; }
            updateNote.setTextColor(ACCENT);
            updateNote.setText("A new version is ready" + (info.name.isEmpty() ? "" : " (" + info.name + ")")
                    + ". It installs over this one and keeps your settings.");
            updateBtn.setText("Update now");
            updateBox.setVisibility(android.view.View.VISIBLE);
        }));
    }

    private void doUpdate() {
        final Updater.Info info = pendingUpdate;
        if (info == null) return;
        if (Updater.needsInstallPermission(this)) {
            updateNote.setTextColor(MUTED);
            updateNote.setText("Turn on 'Allow from this source' for GIOTATE, then come back and tap Update again.");
            Updater.openInstallPermission(this);
            return;
        }
        updateBtn.setText("Downloading...");
        Updater.install(this, info, (ok, err) -> runOnUiThread(() -> {
            if (err != null) {
                updateNote.setTextColor(WARN);
                updateNote.setText(err);
                updateBtn.setText("Try again");
            } else {
                updateBtn.setText("Tap Install on the next screen");
            }
        }));
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) refreshSteps();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        refreshSteps();
        boolean denied = results.length > 0 && results[0] != PackageManager.PERMISSION_GRANTED;
        if (denied && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            // permanently denied: send them to the app's settings page
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        }
    }

    @Override
    protected void onPause() {
        if (built) {
            SharedPreferences.Editor e = Prefs.sp(this).edit()
                    .putString(Prefs.KEY, key.getText().toString().trim())
                    .putBoolean(Prefs.POLISH, polish.isChecked())
                    .putBoolean(Prefs.AUTO_LISTEN, autoListen.isChecked())
                    .putBoolean(Prefs.AUTO_RETURN, autoReturn.isChecked())
                    .putString(Prefs.SNIPPETS, snippets.getText().toString().trim())
                    .putString(Prefs.STYLE, style.getText().toString().trim())
                    .putString(Prefs.STT_MODEL, stt.getText().toString().trim())
                    .putString(Prefs.LLM_MODEL, llm.getText().toString().trim())
                    .putString(Prefs.LANG, lang.getText().toString().trim());
            // only save these if edited here, so things the keyboard learned while this
            // screen was open are not overwritten
            String v = vocab.getText().toString().trim();
            if (!v.equals(vocabLoaded.trim())) e.putString(Prefs.VOCAB, v);
            String l = learned.getText().toString().trim();
            if (!l.equals(learnedLoaded.trim())) e.putString(Learner.LEARNED, l);
            e.apply();
        }
        super.onPause();
    }

    private boolean micOk() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean keyboardOn() {
        try {
            // Reading Settings.Secure directly is blocked for apps targeting Android 14+.
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            for (InputMethodInfo i : imm.getEnabledInputMethodList())
                if (getPackageName().equals(i.getPackageName())) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void refreshSteps() {
        if (!built || pillMic == null) return;
        try {
            mark(pillMic, micOk(), "Allow");
            mark(pillKb, keyboardOn(), "Turn on");
            mark(pillKey, !key.getText().toString().trim().isEmpty(), "Get key");
        } catch (Throwable ignored) {
            // status pills are cosmetic, never crash over them
        }
    }

    // ---------- small view helpers ----------
    private void mark(TextView pill, boolean done, String action) {
        pill.setText(done ? "Done" : action);
        pill.setTextColor(done ? ACCENT : DARK);
        pill.setBackground(shape(done ? 0x222FBF71 : ACCENT, 0, 20));
    }

    private TextView pill() {
        TextView t = text("", 13, DARK, true);
        t.setPadding(dp(14), dp(7), dp(14), dp(7));
        return t;
    }

    private View setupRow(String label, TextView pill, View.OnClickListener action) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        row.addView(text(label, 16, INK, false), new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(pill);
        row.setOnClickListener(action);
        pill.setOnClickListener(action);
        return row;
    }

    private View guideRow(int icon, String name, String what) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(INK);
        iv.setPadding(dp(9), dp(9), dp(9), dp(9));
        iv.setBackground(shape(BG, LINE, 12));
        row.addView(iv, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.setPadding(dp(12), 0, 0, 0);
        txt.addView(text(name, 15, INK, true));
        txt.addView(text(what, 13, MUTED, false));
        row.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }

    private LinearLayout card(LinearLayout parent, String heading) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(shape(CARD, LINE, 20));
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(12), 0, 0);
        TextView h = text(heading.toUpperCase(java.util.Locale.ROOT), 12, MUTED, true);
        h.setLetterSpacing(0.08f);
        h.setPadding(0, 0, 0, dp(6));
        c.addView(h);
        parent.addView(c, p);
        return c;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(1)));
        return v;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView caption(String s) {
        TextView t = text(s, 13, MUTED, false);
        t.setPadding(0, dp(6), 0, dp(6));
        t.setLineSpacing(dp(2), 1f);
        return t;
    }

    private TextView button(String s, boolean primary) {
        TextView t = text(s, 15, primary ? DARK : INK, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), dp(13), dp(16), dp(13));
        t.setBackground(primary ? shape(ACCENT, 0, 14) : shape(0, LINE, 14));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(10), 0, 0);
        t.setLayoutParams(p);
        return t;
    }

    private Switch toggle(String label, boolean on) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextSize(15);
        s.setTextColor(INK);
        s.setChecked(on);
        s.setPadding(0, dp(10), 0, dp(10));
        return s;
    }

    private EditText input(String value, String hint, boolean multiline) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setHint(hint);
        e.setTextSize(15);
        e.setTextColor(INK);
        e.setHintTextColor(0xFF5C6672);
        e.setBackground(shape(BG, LINE, 12));
        e.setPadding(dp(12), dp(11), dp(12), dp(11));
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(4), 0, dp(4));
        e.setLayoutParams(p);
        return e;
    }

    private GradientDrawable shape(int fill, int stroke, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
