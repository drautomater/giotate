# GIOTATE

A free voice keyboard for Android. Tap the mic, talk, and clean text lands in whatever app you are typing in. It fixes grammar, drops filler words, learns your names and spellings, rewrites text when you say how, and answers a message you copied.

![GIOTATE setup walkthrough: download, install, allow the mic, turn on the keyboard, add a Groq key, talk](docs/setup-walkthrough.gif)

Illustrated walkthrough. You can also [download the video](../../raw/main/docs/setup-walkthrough.mp4) (52 seconds, no sound) or follow the [written setup guide](docs/setup-guide.md).

## What it does

- **Mic key:** tap to start and tap to stop, or hold it, talk, and let go. The cleaned-up text is typed into the app.
- **Words while you talk:** a rough preview appears as you speak. The final text is made from the whole recording.
- **One-tap changes:** after you dictate, undo it, make it shorter, friendlier or more formal, get your exact words back, or change it by voice ("make it Tuesday").
- **AI polish:** fixes punctuation and grammar, removes "um" and false starts, and applies corrections like "no wait, I mean".
- **Purple key:** it changes its word to match what you are doing.
  - **Write:** say it roughly, like "tell Sam I'm running ten minutes late", and it writes a proper message. Already talking? Tap Write and it uses what you said.
  - **Edit:** select text first, then say how to change it, like "make this more professional".
  - **Reply:** copy a message someone sent you, tap Reply and say what to tell them, like "yes, but Friday". It writes the reply with that message in mind.
- **A full keyboard built in:** tap ABC to type. It suggests words, corrects slips when you press space (backspace puts yours back), lets you swipe across the letters, and learns the words you use. Hold a key for the sign above it. The layout has a number row and a big space bar. All of this works without internet.
- **English and Greek:** switch on "I also speak and type Greek" for Greek letters and suggestions (slide the space bar to change), and for Greek speech next to English.
- **Never loses your words:** switch keyboard, app or screen mid-sentence and the text is kept for you to insert.
- **Hands-free (optional):** starts when you switch to it, stops when you go quiet, and types, with no taps. GIOTATE stays open until you leave it. If you would rather go back to your normal keyboard after each dictation, there is a switch for that in settings.
- **Dictionary and phrases:** names and jargon to always spell right, plus shortcuts like "my email = you@example.com".
- **No signal, no problem:** a recording made without internet is kept on your phone and typed up when you are back online.
- **Translate:** if you use both English and Greek, turn on Translate to speak one and send the other, or tap "To Greek" or "To English" after dictating.
- **Saved messages:** give a message you send often a short name. Say the name, or type it and tap it above the letters, and the whole message goes in.
- **Clipboard history:** paste any of the last 10 things you copied in the past day. Pin the ones you want to keep.
- **Learns from your fixes:** if you correct a word, it remembers for next time.

## Install (about 3 minutes)

1. Download **GIOTATE.apk** from the [latest release](../../releases/latest) on your Android phone.
2. Open it. Android will ask you to allow installs from your browser or Files app. This is normal for apps outside the Play Store.
3. Open GIOTATE and tap through the three setup steps: allow the microphone, turn the keyboard on, switch to it.
4. Get a free Groq key (below) and paste it in the app.
5. Open any app, tap a text box, switch to GIOTATE with the keyboard icon in the bottom corner, and tap the mic.

## Get your free Groq key

GIOTATE uses [Groq](https://console.groq.com) for speech to text and the AI cleanup. It is **Groq with a q**, not Grok.

1. Go to https://console.groq.com/keys and sign in.
2. Tap **Create API Key**, name it anything, and copy it. It starts with `gsk_`.
3. In GIOTATE, tap **Paste and test key**. You should see "Key works".

Groq's free tier has a daily limit on requests. When one model runs out, GIOTATE switches to another automatically. Check their [rate limits page](https://console.groq.com/docs/rate-limits) for current numbers. The key stays on your phone.

## Privacy

- Your recordings and the text you dictate are sent to Groq to be transcribed and cleaned up. Do not use it for banking, passwords or anything you would not send to a cloud service. It does not listen in password fields.
- **Edit** also sends the text you selected. **Reply** also sends the message you copied, and only when you tap Reply. Before that, the message is only looked at on your phone, to decide whether to offer Reply. Clips marked as private, such as passwords from a password manager, are skipped, and you can turn Reply off in settings.
- **Kept on your phone only:** recordings made without internet (deleted once typed up), your saved messages, and the last things you copied (for a day, longer if pinned, and you can switch this off). Clips marked as private are never kept.
- There is no GIOTATE server and no analytics. The app talks only to Groq, and to GitHub to check for updates.
- Your key, dictionary, history and the words the keyboard has learned are stored only on your phone. It does not learn in password boxes or private browser tabs.

## Updates

GIOTATE checks this repository for a newer release when you open the app, and once a day while you use the keyboard. If there is one, it shows an **Update** button. Android always asks you to confirm the install.

## Build it yourself

1. Install Android Studio (or the Android SDK and JDK 17).
2. Open this folder and use Build, Build APK in Android Studio, or run `gradle assembleRelease`.
3. To sign a release with your own key, add `GIOTATE_STORE_FILE`, `GIOTATE_STORE_PASSWORD`, `GIOTATE_KEY_ALIAS` and `GIOTATE_KEY_PASSWORD` to `~/.gradle/gradle.properties`. Never commit a keystore.
4. If you fork it, change `OWNER` and `REPO` in `Updater.java`.

## Notes

- Android 8.0 or newer.
- This is a hobby project and comes with no warranty. See [LICENSE](LICENSE).
