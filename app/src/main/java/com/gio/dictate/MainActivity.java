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
            showPrivacyOnce();
        } catch (Throwable t) {
            showError("GIOTATE hit an error while opening. Screenshot this for Claude:", Crash.trace(t));
        }
    }

    /** One-time notice: what leaves the phone and when the mic is on. */
    private void showPrivacyOnce() {
        final SharedPreferences sp = Prefs.sp(this);
        if (sp.getBoolean("privacy_ok_120", false)) return;
        new android.app.AlertDialog.Builder(this)
                .setTitle("How GIOTATE uses your voice")
                .setMessage("The microphone is only on while the big button is red. "
                        + (Prefs.autoListen(this) ? "It comes on by itself when you switch to GIOTATE. You can turn that "
                        + "off below, under Behaviour. " : "You can make it start by itself when you switch to GIOTATE, "
                        + "under Behaviour. ")
                        + "What you say is sent to Groq (groq.com) to turn it into text, and the text may be sent once "
                        + "more to tidy it up.\n\n"
                        + "Edit also sends the text you selected. Reply also sends the message you copied, and only "
                        + "when you tap Reply.\n\n"
                        + "Three things stay on this phone only: recordings made without internet (until they can be "
                        + "typed up), your saved messages, and the last few things you copied, for a day, so you can "
                        + "paste them again. You can turn that last one off under Copy and paste.\n\n"
                        + "Nothing else you type or copy is sent anywhere, and GIOTATE never listens in password boxes.")
                .setCancelable(false)
                .setPositiveButton("Got it", (d, w) -> sp.edit().putBoolean("privacy_ok_120", true).apply())
                .show();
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
        TextView title = text(getString(R.string.app_name), 30, INK, true);
        col.addView(title);
        long words = sp.getLong(Learner.WORDS, 0);
        TextView sub = text(words > 0
                ? NumberFormat.getIntegerInstance().format(words) + " words dictated"
                : "Talk instead of typing.", 14, MUTED, false);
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
        final Switch listen = toggle("Start listening when I switch to it", Prefs.AUTO_LISTEN, Prefs.autoListen(this));
        beh.addView(listen);
        final Switch stop = toggle("Stop by itself when I go quiet", Prefs.AUTO_STOP, sp.getBoolean(Prefs.AUTO_STOP, false));
        beh.addView(stop);
        TextView hands = button("Turn on hands-free (both above)", false);
        hands.setOnClickListener(v -> {
            listen.setChecked(true);
            stop.setChecked(true);
            Toast.makeText(this, "Switch to GIOTATE and just talk", Toast.LENGTH_SHORT).show();
        });
        beh.addView(hands);
        beh.addView(caption("Hands-free: switch to GIOTATE, talk, stop talking. Your words are typed with no taps."));
        beh.addView(toggle("Go back to my normal keyboard after each dictation", Prefs.AUTO_RETURN,
                sp.getBoolean(Prefs.AUTO_RETURN, false)));
        beh.addView(caption("Leave this off and GIOTATE stays until you tap the keyboard key."));
        beh.addView(toggle("Offer Reply when I copy a message", Prefs.REPLY, sp.getBoolean(Prefs.REPLY, true)));
        beh.addView(caption("Copy a message someone sent you and the purple button says Reply. "
                + "The message goes to Groq only if you tap it."));
        beh.addView(toggle("Show my words while I talk", Prefs.LIVE, Prefs.live(this)));
        beh.addView(caption("A rough preview. The final text is still made from the whole recording. "
                + "Uses up to 40 extra Groq requests a day, out of about 100 on a free key."));
        beh.addView(toggle("Match the app (chat or email)", Prefs.APP_TONE, sp.getBoolean(Prefs.APP_TONE, true)));
        beh.addView(toggle("Tidy up every dictation", Prefs.POLISH, sp.getBoolean(Prefs.POLISH, true)));
        if (Prefs.greek(this)) {
            beh.addView(toggle("Translate as I talk", Prefs.TRANSLATE, Prefs.translate(this)));
            beh.addView(caption("Speak English and it types Greek. Speak Greek and it types English. The Translate button "
                    + "above the mic is the same switch."));
        }
        beh.addView(caption("No internet? Keep talking. Your recording stays on this phone and is typed up when you are "
                + "back online."));
        final int waiting = Waiting.count(this);
        if (waiting > 0) {
            TextView del = button(waiting == 1 ? "Delete the recording that is waiting" : "Delete the " + waiting
                    + " recordings that are waiting", false);
            del.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                    .setMessage("Delete without typing up? This can't be undone.")
                    .setNegativeButton("Keep", null)
                    .setPositiveButton("Delete", (d, w) -> { Waiting.deleteAll(this); del.setVisibility(View.GONE); })
                    .show());
            beh.addView(del);
        }
        beh.addView(caption("Writing style (optional)"));
        style = input(sp.getString(Prefs.STYLE, ""), "e.g. Casual and short, like a text message", false);
        beh.addView(style);

        // typing
        LinearLayout typ = card(col, "Typing");
        typ.addView(toggle("Correct my spelling as I type", Prefs.AUTO_FIX, sp.getBoolean(Prefs.AUTO_FIX, true)));
        typ.addView(caption("The green word in the middle is what space will type. Backspace straight after puts "
                + "yours back, and it won't change that word again."));
        typ.addView(toggle("Swipe across the letters to type", Prefs.SWIPE, sp.getBoolean(Prefs.SWIPE, true)));
        typ.addView(toggle("Show a row of numbers", Prefs.NUMBERS, sp.getBoolean(Prefs.NUMBERS, true)));
        typ.addView(toggle("Split the keyboard on a big or unfolded screen", Prefs.SPLIT, sp.getBoolean(Prefs.SPLIT, true)));
        size(typ, "Keyboard height", Prefs.HEIGHT, Prefs.MIN_HEIGHT, Prefs.MAX_HEIGHT);
        size(typ, "Keyboard width", Prefs.WIDTH, Prefs.MIN_WIDTH, Prefs.MAX_WIDTH);
        typ.addView(caption("Folded and unfolded remember their own sizes: change them with the phone the way you want them for."));
        typ.addView(toggle("Pause music and videos while I talk", Prefs.PAUSE_MUSIC, sp.getBoolean(Prefs.PAUSE_MUSIC, false)));
        final TextView holdLabel = caption("");
        android.widget.SeekBar hold = new android.widget.SeekBar(this);
        hold.setMax((Prefs.MAX_HOLD - Prefs.MIN_HOLD) / 20);
        hold.setProgress((Prefs.hold(this) - Prefs.MIN_HOLD) / 20);
        hold.setContentDescription("How long to hold a key");
        hold.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        hold.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        final Runnable say = () -> holdLabel.setText("How long to hold a key for its sign, or the comma to talk: "
                + String.format(java.util.Locale.ROOT, "%.2f", Prefs.hold(this) / 1000f) + " seconds. Left is quicker. If signs pop up when you only "
                + "meant to tap, move it right.");
        hold.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int at, boolean user) {
                if (user) Prefs.sp(MainActivity.this).edit().putInt(Prefs.HOLD, Prefs.MIN_HOLD + at * 20).apply();
                say.run();
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        say.run();
        typ.addView(holdLabel);
        typ.addView(hold);
        typ.addView(toggle("I also speak and type Greek", Prefs.GREEK, Prefs.greek(this)));
        typ.addView(caption("Slide along the space bar to change between English and Greek letters. It also tells apart English and Greek when you talk."));
        typ.addView(toggle("Open on the letters instead of Talk", Prefs.LETTERS_FIRST, sp.getBoolean(Prefs.LETTERS_FIRST, false)));
        typ.addView(caption("Typing works without internet. It keeps learning from what you type, dictate and correct, and "
                + "keeps them on this phone. Hold a suggestion to remove it."));
        TextView mine = button("See the words it learned", false);
        mine.setOnClickListener(v -> Typist.load(this, () -> runOnUiThread(this::showLearned)));
        typ.addView(mine);
        TextView forget = button("Forget the words it learned", false);
        forget.setOnClickListener(v -> {
            Typist.forgetAll(this);
            Toast.makeText(this, "Forgotten", Toast.LENGTH_SHORT).show();
        });
        typ.addView(forget);

        // saved messages
        LinearLayout msg = card(col, "Saved messages");
        msg.addView(caption("For messages you send again and again. Give each one a short name, like pickup info. Then say "
                + "just the name, or type it and tap it above the letters, and the whole message goes in."));
        savedList = new LinearLayout(this);
        savedList.setOrientation(LinearLayout.VERTICAL);
        msg.addView(savedList);
        TextView addMsg = button("Add a message", true);
        addMsg.setOnClickListener(v -> editSaved(null));
        msg.addView(addMsg);
        showSaved();

        // clipboard
        LinearLayout clip = card(col, "Copy and paste");
        clip.addView(toggle("Remember what I copy", Clips.PREF, Clips.on(this)));
        clip.addView(caption("The last 10 things you copied, for a day, under Paste on the keyboard. Pin one to keep it. They "
                + "stay on this phone, and passwords from a password manager are left out."));
        TextView forgetClips = button("Forget everything I copied", false);
        forgetClips.setOnClickListener(v -> {
            Clips.clear(this);
            Toast.makeText(this, "Forgotten", Toast.LENGTH_SHORT).show();
        });
        clip.addView(forgetClips);

        // dictionary
        LinearLayout dict = card(col, "Dictionary");
        dict.addView(caption("Names and jargon it should always spell right, comma separated. "
                + "From any app: select a word, then tap Learn word on the keyboard."));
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
        phr.addView(caption("One per line: what you say = what it types. For small things in the middle of a sentence, like "
                + "your email, and fixes you want applied every time."));
        snippets = input(sp.getString(Prefs.SNIPPETS, Prefs.DEF_SNIPPETS), "my email = you@example.com", true);
        snippets.setMinLines(3);
        phr.addView(snippets);

        // keys guide
        LinearLayout guide = card(col, "The keys");
        guide.addView(guideRow(R.drawable.ic_mic, "Talk", "Tap to start, tap to stop. Or hold it down, "
                + "talk, and let go."));
        guide.addView(caption("The purple button changes its word to match what you are doing:"));
        guide.addView(guideRow(R.drawable.ic_spark, "Write", "Say it roughly, like \"tell Sam I'm running ten "
                + "minutes late\", and it writes a proper message. Already talking? Tap Write and it uses what you said."));
        guide.addView(guideRow(R.drawable.ic_edit, "Edit", "Shows when text is selected. Say how to change it, "
                + "like \"make it shorter\"."));
        guide.addView(guideRow(R.drawable.ic_reply, "Reply", "Shows when you have just copied a message. Say what "
                + "to tell them, like \"yes, but Friday\", and it writes the reply."));
        guide.addView(guideRow(R.drawable.ic_keyboard, "Keyboard", "Back to your normal keyboard. If you are "
                + "talking, it finishes, types your words, then goes back. Hold to pick any keyboard."));
        guide.addView(guideRow(R.drawable.ic_back, "Backspace", "Hold to delete faster, a word at a time."));
        guide.addView(caption("ABC opens the full keyboard: tap or swipe the letters, and hold one for the sign above it. Hold the full stop and slide for ! , or ?. Hold "
                + "the space bar, then slide, to move the cursor. After you dictate, the buttons above the mic undo it, write it up, change it "
                + "by voice or put back your exact words. Say \"scratch that\" to undo. Hold the comma to talk. The clipboard button opens your saved "
                + "messages and the last things you copied."));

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
        adv.addView(caption("Version " + version()));
        adv.addView(caption("Word lists made from the Android keyboard (Apache 2.0), FrequencyWords and Wikipedia (CC BY-SA), "
                + "MASSIVE by Amazon (CC BY 4.0) and Common Voice (CC0)."));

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

    private LinearLayout savedList;

    private void showSaved() {
        savedList.removeAllViews();
        for (final Saved s : Saved.all(this)) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(10), 0, dp(10));
            row.addView(text(s.name, 15, ACCENT, true));
            TextView t = text(s.text, 14, INK, false);
            t.setMaxLines(3);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(t);
            row.setOnClickListener(v -> editSaved(s));
            savedList.addView(row);
            savedList.addView(divider());
        }
        if (savedList.getChildCount() > 0) savedList.addView(caption("Tap one to change or delete it."));
    }

    private void editSaved(final Saved old) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText name = input(old == null ? "" : old.name, "Short name, like pickup info", false);
        final EditText body = input(old == null ? "" : old.text, "The whole message", true);
        body.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        body.setMinLines(5);
        body.setMaxLines(12);
        box.addView(name);
        box.addView(body);
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                .setTitle(old == null ? "New message" : "Change message").setView(box)
                .setCancelable(false) // a tap outside must not throw a long message away
                .setNegativeButton("Cancel", null).setPositiveButton("Save", null);
        if (old != null) b.setNeutralButton("Delete", (d, w) -> { Saved.remove(this, old.name); showSaved(); });
        final android.app.AlertDialog d = b.show();
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Saved now = new Saved(name.getText().toString(), body.getText().toString());
            if (Saved.key(now.name).length() < 2) { name.setError("Give it a name of at least two letters"); return; }
            if (now.text.isEmpty()) { body.setError("Write the message here"); return; }
            for (Saved s : Saved.all(this)) if (Saved.key(s.name).equals(Saved.key(now.name))
                    && (old == null || !Saved.key(old.name).equals(Saved.key(now.name)))) {
                name.setError("You already have one with this name");
                return;
            }
            Saved.put(this, old == null ? null : old.name, now);
            showSaved();
            d.dismiss();
        });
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
        boolean shared = !Prefs.BUILT_IN_KEY.isEmpty();
        c.addView(caption(shared ? "The team's key is built in, so leave this blank. To get your own daily limit, "
                + "make a free key at console.groq.com and paste it here."
                : "Free at console.groq.com. Sign in, tap Create API Key, copy it, paste below."));
        key = input(sp.getString(Prefs.KEY, ""), shared ? "Built in, leave blank" : "gsk_...", false);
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
        String left = sp.getString("left", "");
        if (!left.isEmpty()) c.addView(caption("Groq requests left, as of " + android.text.format.DateFormat.format("d MMM, h:mm a",
                sp.getLong("left_at", 0)) + (shared ? ". Everyone on the team's key shares these:\n" : ":\n") + left));
        return holder;
    }

    private void size(LinearLayout into, String name, String which, int min, int max) {
        final TextView label = caption("");
        final android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax((max - min) / 5);
        bar.setProgress((Prefs.size(this, which) - min) / 5);
        bar.setContentDescription(name);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        bar.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        final Runnable say = () -> label.setText(name + ": " + Prefs.size(this, which) + "%");
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int at, boolean user) {
                if (user) Prefs.sp(MainActivity.this).edit().putInt(Prefs.sizeKey(MainActivity.this, which), min + at * 5).apply();
                say.run();
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        say.run();
        into.addView(label);
        into.addView(bar);
    }

    private void showLearned() {
        final Brain b = Typist.brain;
        if (b == null || isFinishing()) return;
        final java.util.List<String> all = b.learned();
        android.app.AlertDialog.Builder box = new android.app.AlertDialog.Builder(this).setPositiveButton("Close", null);
        if (all.isEmpty()) box.setTitle("Nothing yet").setMessage("Names are learned the first time you type them in a sentence, "
                + "and other new words the second time.");
        else box.setTitle("Tap a word to remove it").setItems(all.toArray(new String[0]), (x, i) -> {
            b.mine.forget(all.get(i));
            Typist.save(this, r -> new Thread(r).start());
            showLearned();
        });
        box.show();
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
        loadWords();
        refreshSteps();
        checkForUpdate();
    }

    private String version() {
        String name = "";
        try {
            name = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        return name + ("team".equals(Prefs.EDITION) ? ", team" : "own".equals(Prefs.EDITION) ? ", yours" : "");
    }

    private void loadWords() {
        vocabLoaded = Prefs.sp(this).getString(Prefs.VOCAB, Prefs.DEF_VOCAB);
        vocab.setText(vocabLoaded);
        learnedLoaded = Prefs.sp(this).getString(Learner.LEARNED, "");
        learned.setText(learnedLoaded);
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
        try {
            Updater.open(this, info);
            updateNote.setTextColor(MUTED);
            updateNote.setText("Your browser downloads it. Open the file, then tap Update. Your settings stay.");
        } catch (Throwable t) {
            updateNote.setTextColor(WARN);
            updateNote.setText("Could not open the browser. Get the update from " + Updater.PAGE);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!built) return;
        // the keyboard picker opens on top without closing this screen, so save before it does
        if (hasFocus) refreshSteps(); else save();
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
        if (built) save();
        super.onPause();
    }

    /** Text boxes. The switches save themselves the moment they are tapped. */
    private void save() {
        SharedPreferences.Editor e = Prefs.sp(this).edit()
                .putString(Prefs.KEY, key.getText().toString().trim())
                .putString(Prefs.SNIPPETS, snippets.getText().toString().trim())
                .putString(Prefs.STYLE, style.getText().toString().trim())
                .putString(Prefs.STT_MODEL, stt.getText().toString().trim())
                .putString(Prefs.LLM_MODEL, llm.getText().toString().trim())
                .putString(Prefs.LANG, lang.getText().toString().trim());
        // only save these if edited here, so things the keyboard learned while this
        // screen was open are not overwritten
        String v = vocab.getText().toString().trim();
        if (!v.equals(vocabLoaded.trim())) { e.putString(Prefs.VOCAB, v); vocabLoaded = v; }
        String l = learned.getText().toString().trim();
        if (!l.equals(learnedLoaded.trim())) { e.putString(Learner.LEARNED, l); learnedLoaded = l; }
        e.apply();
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
            mark(pillKey, !key.getText().toString().trim().isEmpty() || !Prefs.BUILT_IN_KEY.isEmpty(), "Get key");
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

    private Switch toggle(String label, String pref, boolean on) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextSize(15);
        s.setTextColor(INK);
        s.setChecked(on);
        s.setPadding(0, dp(10), 0, dp(10));
        s.setOnCheckedChangeListener((b, now) -> Prefs.sp(this).edit().putBoolean(pref, now).apply());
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
