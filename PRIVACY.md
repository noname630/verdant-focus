# Privacy Policy — Verdant Focus (Android)

**Effective Date:** December 27, 2026

Verdant Focus is built to protect your attention **and** your privacy.

## 1. Local-First Offline Storage
- All focus sessions, streaks, guarded app/site lists, recurring focus schedules, and smart reminders are stored **locally on your Android device** in private internal app storage (`verdant_vault.json`).
- Verdant Focus does **not** send your data to any third-party analytics service, ad network, or external backend server.

## 2. Optional Google Drive Backup
- You may optionally link a file in **your own Google Drive** (`verdant-focus-vault.json`) using Android's native Storage Access Framework picker or direct Google Drive API v3 (`https://www.googleapis.com/auth/drive.file` least-privilege scope).
- When connected, your vault syncs **directly between your phone and your Google Drive**. OAuth access tokens (when using Drive API mode) are kept strictly in RAM and never written to disk.

## 3. Android Permissions Explained
- **Usage Access (`PACKAGE_USAGE_STATS`)**: Used solely on-device to detect when you open an app you chose to guard and to check daily usage limits. Usage data never leaves your phone.
- **Display Over Other Apps (`SYSTEM_ALERT_WINDOW`)**: Used solely to show the Mindful Pause breathing screen or Strict Shield over apps you selected.
- **Notifications (`POST_NOTIFICATIONS`) & Foreground Service**: Used solely to display your active focus timer and trigger your break, posture, hydration, and doomscroll reminders.

## 4. Contact
For privacy questions or support, open an issue in this GitHub repository.
