# Privacy Policy — Hallan Hot Manager

**Last updated:** 2026-12-24
**Developer:** Musa Wayn (Wayncypher), Mbale, Uganda
**Contact:** wayncypher@gmail.com · WhatsApp +256781838308 · https://wayncypher.infinityfreeapp.com

## Overview
Hallan Hot Manager is designed to process your files directly on your device. The developer does not run a central backend server, require an account, collect your files, or sell personal information.

The app uses the `INTERNET` permission for three purposes only:
1. Displaying ads from **Google AdMob** (with consent controls where legally required).
2. Local device-to-device **MWC Share** transfers over your Wi-Fi network.
3. Connecting directly to remote servers or cloud accounts **you explicitly add** (FTP, FTPS, SFTP, WebDAV, or Google Drive).

## BABY BOX (Encrypted Private Vault)
- Files placed into BABY BOX are stored in app-private storage and encrypted with **AES-256-GCM** using a key generated inside **Android Keystore**.
- Temporary decrypted preview files are stored in the app's private cache while viewing and automatically wiped when BABY BOX locks.
- Your PIN, pattern, and recovery code are stored only as salted **PBKDF2WithHmacSHA256** hashes (120,000 iterations) — the developer cannot recover them.
- Uninstalling the app or clearing app data permanently removes BABY BOX files. Always restore important files first.

## Remote Servers & Cloud Accounts
- Saved FTP, FTPS, SFTP, and WebDAV passwords are encrypted on your device with an **Android Keystore** AES-GCM key.
- SFTP connections pin the server's SSH host key on first connect (TOFU) to help detect unexpected key changes.
- Google Drive sign-in uses Google's official sign-in flow; the app receives a temporary access token and never sees your Google password.
- Transfers happen directly between your device and the chosen server/cloud provider.

## Advertising (Google AdMob)
The app uses Google AdMob for banner and occasional interstitial ads. Google's SDK may collect device advertising ID, IP address (for approximate location), device/app info, and ad interactions for personalized or non-personalized ads depending on your choice. Users in the EEA/UK can manage consent via Google's consent prompt and **Settings → Ad Privacy Preferences**.

## Local Diagnostics (Crash Logs)
Hallan Hot Manager includes an on-device crash recorder that stores up to 10 stack trace files inside private app storage (`filesDir/crash_logs`) so you can inspect or share them if a problem occurs. No crash logs or analytics are uploaded automatically.

## Data Retention & Deletion
All app data (settings, vault files, saved server profiles, and local crash logs) lives on your device and is deleted when you clear app data or uninstall the app.

## Changes & Contact
Any updates to this policy will be posted with an updated date. For questions, contact **wayncypher@gmail.com**.
