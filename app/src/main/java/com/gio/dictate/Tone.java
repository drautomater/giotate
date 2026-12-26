package com.gio.dictate;

/** Turns the app being typed into into a formatting hint. Only the kind of app is ever sent on. */
final class Tone {
    private static final String[] CHAT = {"whatsapp", "telegram", "facebook.orca", "securesms", "instagram",
            "messaging", "slack", "discord", "viber", "snapchat", "imo.android", "microsoft.teams"};
    private static final String[] MAIL = {"android.gm", "outlook", "protonmail", "yahoo.mobile.client.android.mail",
            "email", "spark"};

    private static boolean in(String[] apps, String pkg) {
        if (pkg != null) for (String s : apps) if (pkg.contains(s)) return true;
        return false;
    }

    /** For a reply to a copied message. */
    static String reply(String pkg) {
        if (in(MAIL, pkg))
            return " The reply is going into an email: open with a short greeting, using the sender's name if the message "
                    + "shows it, use short paragraphs and close politely. Do not write a subject line or a name after "
                    + "the closing.";
        if (in(CHAT, pkg))
            return " The reply is going into a chat, so keep it relaxed, with no sign-off.";
        return "";
    }

    /** For something the user asked to have written. */
    static String write(String pkg) {
        if (in(MAIL, pkg))
            return " It is going into an email: open with a short greeting, use short paragraphs and close politely. "
                    + "Do not write a subject line or a name after the closing.";
        if (in(CHAT, pkg))
            return " It is going into a chat, so keep it relaxed, with no subject line and no sign-off.";
        return "";
    }

    static String hint(String pkg) {
        if (in(MAIL, pkg))
            return " It is going into an email: use full sentences and short paragraphs, and put a spoken "
                    + "greeting or sign-off on its own line. Never add a greeting or sign-off that was not spoken.";
        if (in(CHAT, pkg))
            return " It is going into a chat message: keep it relaxed and compact, the way the speaker said it.";
        return "";
    }

    private Tone() {}
}
