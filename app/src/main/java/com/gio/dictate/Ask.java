package com.gio.dictate;

/** What a recording is for, and the text it is about. */
final class Ask {
    static final int TALK = 0, WRITE = 1, EDIT = 2, CHANGE = 3, REPLY = 4;
    static final Ask JUST_TALK = new Ask(TALK, "", 0);

    final int kind;
    final String about; // EDIT: the selection. CHANGE: what was just typed. REPLY: the copied message.
    final long at;      // REPLY: when that message was copied
    final String lang;  // set when the same recording is read again, in the language the user named
    final boolean flip; // put the result in the other language: English into Greek, Greek into English

    Ask(int kind, String about, long at) {
        this(kind, about, at, "", false);
    }

    /** Plain talk again: about is what was typed the first time. */
    static Ask again(String about, String lang) {
        return new Ask(TALK, about, 0, lang, false);
    }

    /** The same, translated or not. Changes to text that is already there are never translated on the way. */
    Ask flipped(boolean on) {
        on &= kind == TALK || kind == WRITE || kind == REPLY;
        return on == flip ? this : new Ask(kind, about, at, lang, on);
    }

    /** Can be typed up later: it does not depend on text that may be gone by then. */
    boolean canWait() {
        return !isAgain() && (kind == TALK || kind == WRITE || kind == REPLY);
    }

    private Ask(int kind, String about, long at, String lang, boolean flip) {
        this.flip = flip;
        this.lang = lang;
        this.kind = kind;
        this.about = about;
        this.at = at;
    }

    boolean isAgain() {
        return !lang.isEmpty();
    }

    /** Spoken instructions are written up by the rewrite model. Plain talk is typed as said. */
    boolean written() {
        return kind != TALK;
    }

    /** The word on the purple key. */
    static String word(int kind) {
        return kind == REPLY ? "Reply" : kind == EDIT || kind == CHANGE ? "Edit" : "Write";
    }
}
