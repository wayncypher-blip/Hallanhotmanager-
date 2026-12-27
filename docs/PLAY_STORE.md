# Publishing Hallan Hot Manager on Google Play

Updated to match Hallan Hot Manager **v7.0** (`minSdk` **23** / `compileSdk` & `targetSdk` **35**).
Google's policies evolve — verify each requirement inside Play Console before submitting.

## 1. Before you upload
- Restore `gradle/wrapper/gradle-wrapper.jar` if missing (run `gradle wrapper` or open the project in Android Studio and Sync).
- Replace Google's public **TEST AdMob IDs** in `app/src/main/res/values/strings.xml` and `Ads.kt` (`TEST_MODE = false`) — see `docs/ADS.md`.
- Build a signed **App Bundle (.aab)**: *Build → Generate Signed App Bundle*. Keep the keystore and passwords backed up.
- Host `docs/PRIVACY_POLICY.md` on a public HTTPS URL and paste it in Play Console.
- Category: **Tools**. Content rating: answer honestly (includes Google AdMob ads, local LAN file sharing, and optional user-configured FTP/FTPS/SFTP/WebDAV/Google Drive connections).

## 2. Permission declarations (paste-ready text)

### All files access: `MANAGE_EXTERNAL_STORAGE`
Core use case: **File manager**.
> Hallan Hot Manager is a full file manager. Its core function is to browse, copy, move, rename, delete, compress, extract, inspect (PDF/Hex/SQLite), and search files across device storage and connected USB/OTG drives. Scoped storage cannot cover these core workflows because users manage files created by any app in any folder.

### Listing installed apps: `QUERY_ALL_PACKAGES`
> The app includes an "Apps" manager screen that lists installed apps so the user can launch them, open system app info, or uninstall them. The list stays strictly on the device.

### Installing APK files: `REQUEST_INSTALL_PACKAGES`
> When a user explicitly taps an `.apk` file in the file manager, the app hands it to Android's system package installer after the user grants "Allow from this source". Nothing is downloaded or installed silently.
> *(Note: If Play review objects to combining APK repackaging with `REQUEST_INSTALL_PACKAGES`, publish a Play flavor without `ApkStudioActivity` / `REQUEST_INSTALL_PACKAGES` and distribute the full edition directly.)*

### Uninstalling apps: `REQUEST_DELETE_PACKAGES`
> Used only when the user taps Uninstall in the Apps screen. Android always shows its own confirmation dialog.

### Foreground services
- `mediaPlayback`: keeps audio playing with the screen off and displays Media3 notification controls.
- `dataSync`: keeps large copy, move, extract, compress, and MWC Share jobs running in the background with live progress notifications.

### Other permissions
- `INTERNET`: used for **Google AdMob ads**, **MWC Share** (device-to-device LAN Wi-Fi HTTP server), and **user-configured remote connections** (FTP, FTPS, SFTP, WebDAV, and Google Drive).
- `POST_NOTIFICATIONS`: playback and file-transfer notifications.
- `WAKE_LOCK`: keeps audio playback smooth with the screen off.
- `USE_BIOMETRIC`: optional fingerprint/biometric unlock for the BABY BOX encrypted vault.
- `AD_ID`: Google AdMob advertising ID.
- USB Host (`android:required="false"`): optional OTG drive support.

## 3. Data safety form (accurate for v7.0)
- **Advertising (Google AdMob):** Declare *Device or other IDs* (Advertising ID), approximate location (derived from IP), and app interactions as collected/shared for *Advertising or marketing* per Google's AdMob guide.
- **No developer servers / no analytics / no remote crash reporting:** Crash logs (`CrashHandler`) are stored locally on the device only (`filesDir/crash_logs`) unless the user chooses to copy/share them.
- **BABY BOX vault:** Files are encrypted with **AES-256-GCM** using a hardware-backed AndroidKeyStore key (`hhm_vault_master`). PIN, pattern, and recovery code are stored as salted **PBKDF2WithHmacSHA256** (120,000 iterations) hashes. Uninstalling or clearing app data permanently deletes vault files — advise users to restore before uninstalling.
- **Remote credentials:** Saved FTP/FTPS/SFTP/WebDAV passwords are encrypted with AndroidKeyStore AES-GCM. SFTP enforces TOFU host-key pinning and supports SSH private keys.

## 4. Open-source notices
Media3, commons-compress, commons-net, zip4j, JSch (`mwiede/jsch`), ZXing, and bundled fonts (Inter, JetBrains Mono, Space Grotesk) are Apache-2.0 / MIT / BSD / OFL licensed. `junrar` uses the UnRAR license (extraction only).
