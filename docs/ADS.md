# Going live with AdMob

The app ships with Google's official **test ads** (safe to click). Before publishing:

1. Sign in at https://admob.google.com and **Add app** (Android, package `com.hallan.hotmanager`). Copy the **App ID** (`ca-app-pub-XXXXXXXXXXXXXXXX~YYYYYYYYYY`).
2. In that app create two ad units: **Banner** and **Interstitial**. Copy both **Ad unit IDs** (`ca-app-pub-XXXXXXXXXXXXXXXX/YYYYYYYYYY`).
3. `app/src/main/res/values/strings.xml`: replace `admob_app_id` with your App ID.
4. `app/src/main/java/com/hallan/hotmanager/Ads.kt` (object `AdConfig`): paste the two ad unit IDs into `BANNER_ID` and `INTERSTITIAL_ID`, then set `TEST_MODE = false`.
5. AdMob > Privacy & messaging: create the **GDPR** message (and **US states** if you wish) so the consent form appears for EU/UK users. Without a published message the form cannot show and EU/UK ads will not load.
6. Play Console: fill the **Data safety** form and **Advertising ID** declaration as described in `docs/PLAY_STORE.md`, and publish `docs/PRIVACY_POLICY.md`.

Never click your own live ads while testing: use test mode, or add your phone as a test device in AdMob.
Where ads appear: `addBanner(root)` (Home, file lists) and `Ads.maybeInterstitial(this)` (after a finished copy/move, at most every 3rd time and once per 5 minutes).
