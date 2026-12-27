# Hallan Hot Manager

File manager with Kotlin UI and a C++ (NDK) core.

## Build APK on GitHub (No Android Studio Needed)
This project includes a ready-to-run GitHub Actions workflow at `.github/workflows/build-apk.yml`:
1. Create a GitHub repository and push all extracted project files (including the `.github/` folder) to `main` or `master`.
2. Open the **Actions** tab on GitHub — the **Build Hallan Hot Manager APK** workflow starts automatically (or click **Run workflow** manually to choose `both`, `release`, or `debug`, and optionally bundle `libv2ray.aar`).
3. When the build finishes, download `HallanHotManager-v7.0-release.apk` or `HallanHotManager-v7.0-debug.apk` from the workflow **Artifacts** section or the GitHub **Releases** tab.
4. *(Optional custom signing)* Add repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` under **Settings -> Secrets and variables -> Actions** so Release APKs are signed with your own keystore (otherwise CI signs with a fallback PKCS12 keystore).

## Build Locally (Android Studio)
1. Open this folder in Android Studio (compatible with AGP 8.7.3 & Gradle 8.9). Let it sync: it downloads Gradle 8.9, the NDK (`26.1.10909125`), CMake `3.22.1`, Media3, ML Kit, and archive/network libraries.
2. If Android Studio asks, install **NDK (Side by side)** (`26.1.10909125`) and **CMake 3.22.1** from SDK Manager -> SDK Tools.
3. Run on a device (Android 7.0+, API 24 through Android 15). On first launch grant **All files access** and notifications.

## Release APK (Local)
Build -> Generate Signed App Bundle / APK, or copy `keystore.properties.example` to `keystore.properties` (or set `HALLAN_STORE_FILE`, `HALLAN_STORE_PASS`, `HALLAN_KEY_ALIAS`, `HALLAN_KEY_PASS`) and run `gradle assembleRelease`.

## Features
Storage and OTG drives (backup, restore, erase, eject help; drives Android blocks are browsed through the folder picker) -
categories with real thumbnails, folder previews and APK icons - list/grid, sort, search, favorites, hidden files -
copy/move with speed meter and background service - zip/rar/7z/tar extract (password-protected zip, 7z and rar too) and zip create -
Recycle Bin - Duplicate Finder - Device Info - text viewer/editor - image viewer - music player (background, notification,
shuffle, repeat, queue, playlists, lyrics, sleep timer) - video player (gestures, subtitles, PiP, audio-only, lock) -
Cloud (Google Drive and others via the Android picker) - equalizer - themes - BABY BOX ? (PIN and/or pattern) with fingerprint unlock and a recovery code.

## BABY BOX: what to know
* The first time you set a lock you get a **recovery code**: write it down. It is the only way to reset a forgotten PIN/pattern.
  Vaults created with an older build have no code: open BABY BOX -> ? -> "New recovery code" while it is unlocked.
* If both the lock and the code are lost, the only option is "Reset BABY BOX", which deletes everything inside.
* BABY BOX files are **hidden and locked, not encrypted**: they sit in the app's private storage. Uninstalling the app or clearing its data deletes them; restore first.

## USB drives
If a drive appears with "Tap to grant access", Android is not letting the app read it directly. Tap it, choose the drive in the picker and tap "Use this folder".
The drive browser supports open, copy to/from the phone, rename, delete and new folder. Backup / Restore / Erase need direct access.

## About / contact
Musa Wayn - Wayncypher - Mbale, Uganda - wayncypher@gmail.com - WhatsApp +256781838308 - https://wayncypher.infinityfreeapp.com - Telegram t.me/wayncyphertec - Facebook: Musa Wayn.
The in-app screen is `AboutActivity.kt`: edit the constants at the top to change any text or link.

## Publishing on Google Play
See `docs/PLAY_STORE.md` (permission justifications, data-safety answers, listing text) and `docs/PRIVACY_POLICY.md` (template).

## Known limits
* Opening media on a USB drive that needs the folder picker uses another app's viewer (or "Copy to phone" first).
* Archive progress for tar/gz/rar is an estimate. Creating password-protected archives is not supported.

## v4.0 - Look & feel
- Clear vector icons in every header (round, ripple-pressed buttons; long-press shows the action name).
- Font picker in Settings: Inter (default), Space Grotesk, JetBrains Mono, Roboto, Condensed, Serif, Casual. Bundled fonts are SIL OFL 1.1 (see `app/src/main/assets/fonts/LICENSE-*`).
- Motion: screen slide transitions, list rows glide in on scroll, home entrance/parallax, skeleton loading, animated empty state, press feedback everywhere.
- Music: spinning cover, album-colour tint, dancing bars, cover thumbnails in the track list, icon controls. Video: speed menu, animated double-tap seek, fading controls.

## Ads (Google AdMob)
Banner ads on Home and the file lists, an occasional full-screen ad after a finished copy/move, and Google's consent form for EU/UK users. No ads in the music/video player, photo viewer or BABY BOX. The app currently shows Google's TEST ads: see `docs/ADS.md` to switch to your own AdMob ids.

## MWC SHARE
Home > **MWC SHARE**, or select files > More > **Send with MWC SHARE**. Tap **Send** on one phone: it makes a hotspot and shows a QR code. On the other phone tap **Receive** and scan it. The phones connect directly (no internet), and both can then pick Photos, Videos, Music, Apps or Files and press **SEND**, with a live percentage bar, speed, a **Stop** button and a **Resume** button in History. If the connection drops, unfinished files continue from where they stopped when the phones connect again. Received files go to Download/MWC SHARE. Phones or computers without the app can open the link under the QR code in a browser. Needs Google Play services for the scanner.

## Cloud: servers and Google Drive sign-in
Home > **Cloud** > **Add**: connect to an **FTP, FTPS or SFTP** server (address, user, password), or **sign in to Google Drive inside the app**. Browse, open, copy to the phone, upload, new folder, rename and delete.
Google Drive in-app sign-in needs a Google Cloud OAuth client (type Android) for package `com.hallan.hotmanager` and your signing SHA-1, with the Drive API enabled. SFTP does not check the server's identity.

## v7.0 - Hallan Hot Manager V7.0 (Android 7–15, MWCvpn & MWCbroWser)
- **MWeditor Home Tile & Studio Hub (`MwEditorActivity.kt`)**: Added **MWeditor** directly on the home screen, plus shortcuts inside Image Viewer, Video Player, and File List.
- **Full-Featured Video Editor (`VideoEditorActivity.kt`)**: Powered by Media3 `ExoPlayer` + `Transformer` + `media3-effect` (`1.4.1`). Includes visual filmstrip trim/cut with loop playback, 12 GPU shader filters (`Vivid`, `B&W`, `Invert`, `Warm`, `Cool`, `Vintage`, `Sepia`, `Cinema`, `Emerald`, `HyperHue`, `Fade`), Brightness/Contrast/Saturation/Hue adjustments, `0.25x-4x` speed control with synced pitch-preserved audio, rotate & flip, aspect framing (`16:9`, `9:16`, `1:1`, `4:5`), permanent text watermark overlays, mute audio, mix background music track, append/merge clip, extract audio (`.m4a`), capture frame snapshot (`.png`), and export in Original / 1080p / 720p / 480p.
- **Full-Featured Photo Editor (`PhotoEditorActivity.kt`)**: 14 color filters with strength slider, Brightness/Contrast/Saturation/Exposure/Warmth/Vignette/Blur sliders, Rotate/Flip/Straighten/Crop, aspect blur frames (`1:1`, `9:16`, `4:5`, `16:9`) + solid border thickness, normal & neon brush drawing, draggable/pinchable/rotatable text & sticker overlays, Undo/Redo history, hold-to-compare Before/After, and JPEG/PNG/WEBP export.
- **MWeditor Backgrounds**: Photo cutout keeps segmentation masks memory-light and reports failures; the video editor can replace the background throughout the trimmed clip with one of the location scenes or a selected photo.
- **Extra Tools**: Photo Collage Maker (2-4 photos grid), Photos-to-PDF multi-page generator, Batch Rename (`Prefix001.ext`), and File Checksum (MD5 / SHA-256) in file options.
- **`Mwc.kt` & `CropActivity.kt` Fixes**: Fixed `.toUInt()`/non-null `Build.MODEL` issues, hardened `Uri` parsing and port/token safety (`baseWithHost`), added `@Volatile` thread visibility, `AtomicLong` transfer IDs, immediate session-reset cancellation, fixed `CropView` edge-clamping lockups & division-by-zero guards, added atomic backup-safe save for `CropActivity`, WEBP support, rotate/flip/reset controls, and live pixel readout.

