package com.gio.dictate;

import android.content.Context;
import android.graphics.Paint;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * The emoji that goes with a word, offered beside the suggestions, and every emoji for the emoji page.
 * assets/emoji.txt is made from emojibase-data (MIT).
 */
final class Emoji {
    private static final HashMap<String, String> OF = new HashMap<>(), ALL = new HashMap<>();
    /** The pages of the emoji keyboard, by their number in the file: the order here is the order of the tabs. */
    static final int[] PAGES = {0, 1, 3, 4, 6, 5, 7, 8, 9};
    static final String[] TABS = {"😀", "👋", "🐶", "🍔", "⚽", "🚗", "💡", "❤️", "🏁"};
    private static final HashMap<Integer, String> GROUPS = new HashMap<>();
    private static final Paint PAINT = new Paint();
    private static boolean loaded;

    static {
        // each entry: the emoji, then the words that call for it
        for (String s : new String[]{
                "🎄 christmas xmas χριστούγεννα", "🌳 tree trees δέντρο", "🌙 moon", "🌟 weekend", "🎅 santa", "🎁 present presents gift gifts δώρο", "🎂 birthday cake γενέθλια",
                "🎉 party congrats congratulations celebrate μπράβο συγχαρητήρια", "🥳 yay woohoo", "🎆 fireworks", "🎃 halloween pumpkin", "🐣 easter πάσχα",
                "🥂 cheers", "🍺 beer beers μπύρα", "🍷 wine κρασί", "☕ coffee καφέ καφές", "🍵 tea", "🍕 pizza πίτσα", "🍔 burger burgers", "🍟 chips fries",
                "🍣 sushi", "🍜 noodles ramen", "🥩 steak", "🍗 chicken", "🥗 salad", "🍦 icecream", "🍫 chocolate", "🍎 apple apples", "🍌 banana", "🥑 avocado", "🍳 breakfast", "🍽️ dinner lunch φαγητό",
                "❤️ love heart αγάπη", "😘 kiss kisses φιλιά", "🤗 hug hugs", "😂 haha hahaha lol funny", "😊 happy", "😢 sad", "😭 crying", "😡 angry", "😴 sleep sleeping tired", "🤒 sick", "😎 cool", "🤔 hmm thinking", "😮 wow", "🙄 whatever", "😅 oops",
                "👍 ok okay yes perfect great sweet", "👌 sorted", "🙏 please thanks thank ευχαριστώ", "👏 bravo", "👋 hello hi bye γεια", "🤝 deal agreed", "💪 gym strong", "🤞 luck fingers", "✅ done confirmed", "❌ cancelled", "⚠️ warning careful", "❓ question",
                "🔥 fire hot", "💯 hundred", "⭐ star", "✨ magic", "☀️ sun sunny", "🌧️ rain raining rainy", "⛈️ storm", "❄️ snow cold", "🌈 rainbow", "🌙 night goodnight", "🏖️ beach παραλία", "🌊 sea ocean waves θάλασσα", "🌴 holiday holidays vacation", "✈️ flight plane airport", "🧳 luggage",
                "🚗 car cars drive driving αυτοκίνητο", "🚕 taxi uber", "🔑 key keys", "⚡ charge charging charger electric", "🔋 battery", "🔧 repair fix mechanic service", "🧼 clean cleaning wash", "🛞 tyre tyres", "⛽ fuel petrol", "🚦 traffic", "🅿️ parking", "💥 crash accident",
                "💰 money cash bond", "💳 card payment", "🧾 invoice receipt", "📅 calendar booking appointment", "⏰ alarm late", "⌛ waiting", "📞 call ring", "📱 phone mobile", "📧 email", "📷 photo photos picture pictures", "📍 location address pin", "📄 document contract paperwork", "✍️ sign signature", "🔒 lock locked", "💡 idea", "🎵 music song", "🎬 movie", "⚽ soccer footy", "🏀 basketball", "🏠 home house σπίτι", "🏢 office", "💼 work job δουλειά", "🚀 launch rocket", "📈 growth", "🐶 dog puppy σκύλος", "🐱 cat kitten γάτα", "👶 baby μωρό", "💍 wedding engaged", "🌹 flowers rose"}) {
            String[] w = s.split(" ");
            for (int i = 1; i < w.length; i++) OF.put(Words.plain(w[i]), w[0]);
        }
    }

    private static synchronized void load(Context c) {
        if (loaded) return;
        try {
            for (String line : Words.read(c.getAssets().open("emoji.txt")).split("\n")) {
                int tab = line.indexOf('\t');
                if (tab < 0) continue;
                if (line.charAt(0) == '#') GROUPS.put(Integer.parseInt(line.substring(1, tab)), line.substring(tab + 1).trim());
                else ALL.put(line.substring(0, tab), line.substring(tab + 1).trim());
            }
            loaded = true;
        } catch (IOException ignored) { // the short list above still works
        }
    }

    /** Newer emojis than the phone knows would show as empty boxes. */
    private static boolean drawable(String emoji) {
        return android.os.Build.VERSION.SDK_INT < 23 || PAINT.hasGlyph(emoji);
    }

    /** Null when no emoji belongs to the word. */
    static String of(Context c, String word) {
        if (word.length() < 2) return null;
        load(c);
        String w = Words.plain(word);
        String e = find(w);
        // "guitars" means the guitar, but leave short words such as "gas" alone
        if (e == null && w.length() > 3 && w.endsWith("s")) e = find(w.substring(0, w.length() - 1));
        return e != null && drawable(e) ? e : null;
    }

    private static String find(String w) {
        String e = OF.get(w);
        return e != null ? e : ALL.get(w);
    }

    static List<String> page(Context c, int page) {
        load(c);
        List<String> out = new ArrayList<>();
        String all = GROUPS.get(page);
        if (all != null) for (String e : all.split(" ")) if (drawable(e)) out.add(e);
        return out;
    }
}
