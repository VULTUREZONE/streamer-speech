# StreamerSpeech (Android)

100% **free & lifetime unlimited** live chat TTS app for **YouTube**, **Twitch**, and **Kick** — compact, smooth, game-friendly dark UI with simple icons and full SpeechChat-style controls.

## Highlights
- **Smart Auto-Fallback (YouTube):**
  - Public streams run in a hidden `WebView` (**0 API quota, unlimited lifetime**).
  - Supports **Video URL, Video ID, and `@handle`** (e.g. `@VULTUREZONE`).
  - Automatically switches to **Google OAuth Mode** only when a **Private / Members-Only / Login-walled** chat is detected.
- **Per-User Controls on Every Row (3 Simple Icons):**
  - `▶` **Play:** Read that specific viewer's message immediately.
  - `⏭` **Skip:** Skip that user's current + queued messages (without muting them).
  - `🔇` **Mute:** 1-tap mute/unmute that user.
- **Target / Focus User Mode:** Tap any username to inspect them or lock TTS to **Focus Mode** (read only that user!).
- **Unique Chatters Counter & List (`👤 N`):** See how many unique viewers chatted and tap to view every username with quick Play / Skip / Mute / Focus actions.
- **Multi-Platform Combined Feed:** YouTube + Twitch (anonymous IRC WebSocket) + Kick (Pusher WebSocket).
- **SpeechChat-Style Voices & Filters:** Google TTS voices, Personality Voice (unique pitch per user), Speed, Pitch, Role filters (`Owner`, `Mods`, `Members`, `Super`, `Viewers`), Priority Queue, Keyword Mute, Max Chars, Skip links/emojis/`!commands`.
- **Google Drive–Style Sync (Free):** Local JSON + **Export / Import JSON**.
- **Background Service:** Notification bar controls (`Pause/Resume`, `Skip`, `Clear`).

## Build APK on GitHub Actions
1. Create a new GitHub repo and upload all files from this zip (including `.github/workflows/build-apk.yml`).
2. Go to **Actions → Build StreamerSpeech APK → Run workflow**.
3. Wait ~3–4 min, then download `StreamerSpeech-APK`, unzip, and install `app-debug.apk`.
4. *(For Private/Members YouTube login)*:
   - In Google Cloud Console (free), enable **YouTube Data API v3**.
   - Add your Gmail under **OAuth consent screen → Test users**.
   - Create **OAuth Client ID → Android** with:
     - **Package name:** `com.ice.streamerspeech`
     - **SHA-1:** Copy from the Actions log step **"Print Debug SHA-1"**.
5. *(For SpeechChat-style voices)*: Phone **Settings → Text-to-speech output → Speech Recognition & Synthesis from Google**.
