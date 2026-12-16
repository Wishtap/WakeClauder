# Wake Claude

Say a wake word, and your Android phone opens Claude. That's the same thing that happens when you long-press the power button with Claude set as your default assistant.

Detection runs **on the phone and offline**, using [Picovoice Porcupine](https://picovoice.ai/platform/porcupine/). No audio ever leaves the device.

## 1. Get an AccessKey (free)
1. Sign up at https://console.picovoice.ai/
2. Copy your **AccessKey** from the dashboard.

### Optional: a real "Hey Claude" wake word
The app ships with Porcupine's built-in words (jarvis, computer, bumblebee, terminator…). For "Hey Claude":
1. In the Picovoice Console, go to **Porcupine → train a keyword**, type `Hey Claude`, and pick **Android** as the platform.
2. Download the `.ppn` file to your phone.
3. In the app, tap **Import custom .ppn**. It gets selected automatically.

## 2. Build the APK

**Option A: GitHub Actions (no Android Studio needed)**
1. Make a new GitHub repo and push this folder to it.
2. Go to **Actions → Build APK**. It runs on every push, or you can start it with *Run workflow*.
3. When it finishes, download the `wake-claude-apk` artifact, unzip it, and copy `app-debug.apk` to your phone.

**Option B: Android Studio**
Open this folder and let it sync (accept the prompt to set up the Gradle wrapper), then press **Run** with your phone plugged in.

## 3. Install & set up
1. Open the APK on your phone and allow "install unknown apps" when asked.
2. Paste your AccessKey and pick a wake word.
3. Grant **Microphone**, **Notifications**, and **Display over other apps**. The last one is what lets a background app open Claude on Android 10+.
4. Tap **Battery** and set the app to *Unrestricted*. Samsung, Xiaomi and OnePlus phones like to kill background services.
5. Tap **Test launch now** to check that Claude opens. If "Default assistant" opens the wrong app, switch to "The Claude app directly".
6. Tap **Start listening**. A small notification stays up while it's listening. Android requires that for any background mic use.

## How it behaves
- **Wake word heard:** the phone buzzes, the screen wakes, and Claude opens. The listener lets go of the mic so Claude can use it.
- **The mic is shared nicely:** the listener stays paused while *any* other app is recording, like a Claude voice call running in the background or a phone call. It starts again only once the mic is free, so it never cuts into your Claude conversation.
- **Pause after detection** (3–60s) gives Claude time to grab the mic before the listener checks again.

## Known limits
- **After a reboot**, open the app and tap Start. Android 14+ doesn't let apps reopen the mic by themselves at boot.
- **Locked phone:** the screen wakes, but Claude opens behind the lock screen until you unlock.
- Changes to the wake word, sensitivity or key apply the next time you tap Start.
- The Picovoice free tier covers personal use. Check their current terms if you share the app.

## Files
| File | What it does |
|---|---|
| `WakeWordService.kt` | Foreground mic service: runs Porcupine, handles detection, pauses for mic sharing |
| `AssistantLauncher.kt` | Opens Claude: tries the assistant (`ACTION_ASSIST`) first, then falls back to the Claude app |
| `MainActivity.kt` | Settings screen, permissions, start/stop |
| `Prefs.kt` | Saved settings |
