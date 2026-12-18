# GIOTATE

A free voice keyboard for Android. Tap the mic, talk, and clean text lands in whatever app you are typing in. It fixes grammar, drops filler words, learns your names and spellings, and can rewrite selected text from a spoken instruction.

![GIOTATE setup walkthrough: download, install, allow the mic, turn on the keyboard, add a Groq key, talk](docs/setup-walkthrough.gif)

Illustrated walkthrough. You can also [download the video](../../raw/main/docs/setup-walkthrough.mp4) (52 seconds, no sound) or follow the [written setup guide](docs/setup-guide.md).

## What it does

- **Mic key:** talk, tap stop, and the cleaned-up text is typed into the app. Works in any text box.
- **AI polish:** fixes punctuation and grammar, removes "um" and false starts, and applies corrections like "no wait, I mean".
- **Edit key (purple):** select text, tap it, say "make this more professional". With nothing selected, say what you want written.
- **Dictionary and phrases:** names and jargon to always spell right, plus shortcuts like "my email = you@example.com".
- **Learns from your fixes:** if you correct a word, it remembers for next time.
- **Space, backspace and enter** are on the bar, so you rarely need to switch keyboards.

## Install (about 3 minutes)

1. Download **GIOTATE.apk** from the [latest release](../../releases/latest) on your Android phone.
2. Open it. Android will ask you to allow installs from your browser or Files app. This is normal for apps outside the Play Store.
3. Open GIOTATE and do the first two setup steps: allow the microphone and turn the keyboard on.
4. Get a free Groq key (below) and paste it in the app.
5. Open any app, tap a text box, and switch to GIOTATE with the keyboard icon in the bottom corner. It starts listening by itself. Talk, then tap the red stop button. Tap the mic to go again.

## Get your free Groq key

GIOTATE uses [Groq](https://console.groq.com) for speech to text and the AI cleanup. It is **Groq with a q**, not Grok.

1. Go to https://console.groq.com/keys and sign in.
2. Tap **Create API Key**, name it anything, and copy it. It starts with `gsk_`.
3. In GIOTATE, tap **Paste and test key**. You should see "Key works".

Groq's free tier covers normal personal use. Check their pricing page for current limits. The key stays on your phone.

## Privacy

- Your recordings and the text you dictate are sent to Groq to be transcribed and cleaned up. Do not use it for banking, passwords or anything you would not send to a cloud service. It will not start listening on its own in password fields, but switch to your normal keyboard for those anyway.
- There is no GIOTATE server and no analytics. The app talks only to Groq, and to GitHub to check for updates.
- Your key, dictionary and history are stored only on your phone.

## Updates

GIOTATE checks this repository for a newer release when you open the app. If there is one, it shows an **Update now** button. Android always asks you to confirm the install.

## Build it yourself

1. Install Android Studio (or the Android SDK and JDK 17).
2. Open this folder and use Build, Build APK in Android Studio, or run `gradle assembleRelease`.
3. To sign a release with your own key, add `GIOTATE_STORE_FILE`, `GIOTATE_STORE_PASSWORD`, `GIOTATE_KEY_ALIAS` and `GIOTATE_KEY_PASSWORD` to `~/.gradle/gradle.properties`. Never commit a keystore.
4. If you fork it, change `OWNER` and `REPO` in `Updater.java`.

## Notes

- Android 8.0 or newer.
- This is a hobby project and comes with no warranty. See [LICENSE](LICENSE).
