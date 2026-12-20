# Aero LAN Messenger — Android Edition (v1.7.1)

Native Android (Kotlin + Jetpack Compose) client engineered for seamless compatibility with **Aero LAN Messenger Windows Desktop (v1.7.2)** over your local Wi-Fi / LAN using **AES-256-GCM** encryption.

## Features
- **Zero-Config LAN Discovery:** UDP port `37020` heartbeats (with `WifiManager.MulticastLock`) + TCP port `37021` peer probe fallback and plain-language connection diagnostics.
- **Protocol & Crypto Compatibility:** PBKDF2-HMAC-SHA256 (`100,000` iterations, salt `ConfidentialBranchLAN2026Salt`) and AES-256-GCM matching Desktop `aero_core/crypto.py`.
- **Messaging & Media:** 1-to-1, Group, and All-Stations Broadcast chat, voice notes, inline images, and 4 MB-chunk encrypted file streaming with Accept/Decline + Downloads/folder picker.
- **Licensing:** Supports salted hardware-ID (`hw_hash`) licenses and Floating Master Delegation from a licensed Windows Master Host on the same LAN.
- **Platform Scope:** Desktop-only remote screen control is intentionally excluded from Android; voice/video calls and screen viewing remain supported.

## Building the Release APK
1. Ensure Android SDK is configured (`ANDROID_HOME` set).
2. From `Android APK\`:
   ```powershell
   gradle assembleRelease
   ```
3. The signed release APK is output to:
   `app/build/outputs/apk/release/app-release.apk`

## Office Wi-Fi & Connection Checklist
- Connect Android and Windows PCs to the **same Wi-Fi / LAN subnet** (not a Guest Wi-Fi with AP/Client Isolation enabled).
- Verify your **Workspace Passphrase** in **Settings** matches your Desktop PCs.
- Disable VPNs/proxies for local LAN traffic, and ensure Windows Firewall allows UDP `37020` and TCP `37021`.
