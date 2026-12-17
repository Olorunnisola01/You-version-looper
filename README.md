# Bible Loop Helper

A companion app that repeats a chapter, a range of chapters, or one or more verses while
YouVersion (com.sirma.mobile.bible.android) plays audio. It never modifies YouVersion: it only
uses Android's public media-session controls (seekTo, skipToPrevious, skipToNext, pause), the same
ones your headphone buttons and lock screen use.

## Loop modes

- **Chapter** – repeats one chapter. Shortly before it ends (the "pre-end buffer", 800 ms by
  default) the app seeks back to 0:00, so the next chapter never starts.
- **Chapters** – plays e.g. Romans 8 → 9 → 10, then at the end of 10 steps back to 8.
- **Verses** – an A–B loop. Verse timings aren't published by YouVersion, so you mark them:
  tap **Mark start** when the first verse begins and **Mark end** when the last verse finishes.
  Use the ±0.5 s buttons to fine-tune.

If the player still rolls into the next chapter, the app steps back with skipToPrevious
(sending a second press if the first only restarted the chapter). A 1.2 s cooldown and a
5-command retry guard stop it from fighting you if you change chapters yourself.

## Build the APK

### Option A – on GitHub (works from a phone)
1. Create a new GitHub repository and upload everything in this folder (keep the folder structure,
   including `.github/workflows/build-apk.yml`).
2. Open the repository's **Actions** tab. The "Build debug APK" job runs on every upload
   (or press **Run workflow**).
3. When it finishes (about 5 minutes), open the run and download **BibleLoopHelper-debug-apk**.
   Unzip it to get `app-debug.apk`.

### Option B – on a computer
Requires JDK 17 and the Android SDK (Android Studio installs both).

```bash
cd BibleLoopHelper
echo "sdk.dir=$HOME/Android/Sdk" > local.properties   # macOS: $HOME/Library/Android/sdk
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or open the folder in Android Studio and press Run.

## First run on the phone

1. Install `app-debug.apk` (allow "Install unknown apps" for your browser or file manager).
2. Open Bible Loop Helper and tap **Open** next to *Notification access*, then enable
   Bible Loop Helper.
   - On Android 13+ the switch may be greyed out with "Restricted setting". Tap **Open App info**
     in the app, then the ⋮ menu → **Allow restricted settings**, and try again.
3. Allow notifications and tap **Exempt** for battery optimization so looping keeps working with
   the screen off.
4. Play a chapter in YouVersion. The *Now playing* card shows what was detected. Tap
   **Set as loop target**, choose a mode, and turn on **Loop enabled**.

## If something doesn't work

Open **Live event log** → **Copy log**. It shows the exact metadata YouVersion sends (title,
duration, etc.), how the app parsed it, and every command it sent.
