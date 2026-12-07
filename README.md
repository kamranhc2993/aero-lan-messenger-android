# Aero LAN Messenger — Android Edition

Native Android (Kotlin + Jetpack Compose) client that communicates directly with **Aero LAN Messenger (Windows Desktop v1.5.6)** over your office Wi-Fi / LAN using **AES-256-GCM** encryption.

## Features
- **Zero-Config LAN Discovery**: UDP port `37020` heartbeats (with `WifiManager.MulticastLock`) + TCP port `37021` presence probe fallback.
- **100% Protocol & Crypto Compatible**: Uses PBKDF2-HMAC-SHA256 (`100,000` iterations, salt `ConfidentialBranchLAN2026Salt`) and AES-256-GCM matching `lan_messenger.py` byte-for-byte.
- **1-to-1 & All-Stations Broadcast Chat**: Send and receive encrypted text messages and emojis directly with Windows PCs.
- **Status & Profile Persistence**: Set your Name, Department/Desk, Branch Secret Passphrase, and Status (`Available`, `Busy`, `Away`).

---

## How to Build the `.apk` on GitHub (No Android Studio Needed)

1. Create a new repository on **GitHub** (Private or Public).
2. Upload the entire contents of this `Android APK` folder to the repository (including the `.github/workflows/build-apk.yml` file!).
3. Go to the **Actions** tab in your GitHub repository.
4. Click **Build Android APK** → **Run workflow** (or it will start automatically on push).
5. Once the green checkmark appears (~2–3 minutes), click the workflow run and download **`Aero-LAN-Messenger-Android`** under **Artifacts**.
6. Unzip it to get `app-debug.apk`, copy it to your Android phone, and install it (enable *"Install from unknown sources"* if prompted).

## Important Office Wi-Fi Notes
- Your Android phone must be connected to the **office Wi-Fi** on the same subnet as your Windows PCs (`172.16.12.x`), with **AP/Client Isolation** disabled on the Wi-Fi router.
- Make sure the **Branch Secret Passphrase** in Android (`⋮` → Settings) matches your Windows desktop passphrase (default: `AeroNetworkSecret`).
