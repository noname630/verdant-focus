# Verdant Focus (Android)

A **100% local, offline Android focus app** crafted in **dark forest green & silk gold** — inspired by Regain, with **zero third-party servers, zero Firebase, zero trackers**, and optional direct backup to **your own Google Drive**.

## Download APK
Grab the pre-built, security-hardened **`verdant-focus-android.apk`** from **[GitHub Releases](../../releases)** (Android 8.0+ / API 26–35).

## Features
- **Focus Studio Timer**: Pomodoro (25m), Deep Work (50m), and Custom focus blocks with a **Strict Mode** hold-to-unlock lock and urge-resistance counter.
- **Native Android App Blocker & Mindful Pause**: Guard any installed Android app (YouTube, Instagram, X, Reddit, etc.) with a Regain-style *"Take a slow breath"* countdown overlay, Hard Block, or Daily Limit.
- **Recurring Scheduled Focus Blocks**: Automated weekly distraction-free windows enforced offline by `FocusGuardService`.
- **Smart Reminders & Nudges**: Configurable 20-20-20 eye rest, posture/breath, hydration, doomscroll drift alerts, and custom nudges delivered as native Android notifications.
- **Zero-Server Google Drive Vault**: All data stays offline in private on-device storage (`verdant_vault.json`) and optionally syncs directly to your own Google Drive via Android's native Drive file picker (SAF) or direct OAuth 2.0 PKCE (`drive.file` scope).

## Project Structure
```text
├── android-app/        # Pure Android SDK 35 Java app (LocalVaultStore, GoogleDriveSyncManager, FocusGuardService, MindfulPauseActivity)
├── android-web/        # 100% offline mobile-first React + TypeScript UI bundled into android-app/app/src/main/assets/www
├── docs/privacy.html   # GitHub Pages-ready Privacy Policy
└── .github/workflows/  # Automated GitHub Actions APK build & release workflow
```

## Security Verification
- **Gitleaks**: 0 secrets across APK, DEX/resource strings, and git history.
- **Semgrep SAST**: 0 code vulnerabilities across TypeScript, React, and Android Java.
- **Android WebView Hardening**: Navigation & requests locked strictly to `https://appassets.verdant.local/`, path-traversal protection, `allowBackup="false"`, `usesCleartextTraffic="false"`.
- **OAuth 2.0 PKCE + CSRF State**: Cryptographic `S256` PKCE + constant-time `state` verification + in-memory-only access tokens + 5 MiB vault cap.
- **Dependencies**: 0 `npm audit` vulnerabilities.

## Building Locally
```bash
cd android-web && npm install && npm run build
cd ../android-app && ./build-apk.sh
```
Or open `android-app/` in **Android Studio** to build a signed `.aab` for store distribution.

## Privacy Policy
See [PRIVACY.md](./PRIVACY.md) or enable **GitHub Pages** (`Settings → Pages → main / docs`) to host `docs/privacy.html`.
