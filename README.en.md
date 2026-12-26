[中文](README.md) | English

# BYD BLE Key "Auto Unlock / Auto Lock" — LSPosed Module + Companion App (Unofficial Research)

> **Version v0.20.0** · Unofficial project, not affiliated with BYD. For research and personal use only on your own vehicle and devices.

## What It Is

A third-party enhancement for the **BYD official app's Bluetooth key**. The official, originally-signed app stays untouched: an LSPosed module is injected into the official app process and hooks its BLE key layer to add **hands-free unlock when you approach the car and lock when you leave**, plus notifications when locking cannot be confirmed.

- Requires **root + LSPosed** (Zygisk / Vector or similar) and an environment where root can be hidden from the official app.
- Does not modify or re-sign the official APK; ships no official APK, decompiled artifacts, signing keys, or vehicle/privacy data.
- Personal research project, not a product; see "Risks & Disclaimer" below.

## Features

- **Auto unlock on approach**: after discovering the car's BLE advertisement, connecting, and authenticating, the companion app evaluates link RSSI and sends the unlock command (9001).
- **Auto lock on leave**: when the link weakens after you walk away, it sends the lock command (9002); at most 2 attempts plus a state verification, with an alert if locking is unconfirmed.
- **Alerts**: a dedicated notification channel (`proxguard_alert`) for "lock unconfirmed" and "locked but a door is open".
- **Background operation**: a persistent foreground service keeps the companion app alive across screen-off/background; the official app is never force-stopped or brought to the foreground.
- **HyperOS (Xiaomi) adaptation**: because HyperOS suspends third-party BLE scans while the screen is off, discovery uses CompanionDeviceManager presence events gated by recent motion (within 120 s). If the system blocks starting the official app's service via `bindService`, it falls back to starting the service as root, and the module injects into the restarted process.
- **Tunable thresholds**: unlock/lock RSSI anchors are adjustable in the companion app's settings to fit your car and occlusion conditions.
- **Manual control & usage log**: Connect / Unlock / Lock / Disconnect / Query lock state buttons in the app (requires the module injected and session alive); local usage log for observation and troubleshooting.

## How It Works

1. **Official originally-signed BYD app 9.19.0** stays installed and logged in as-is.
2. **LSPosed module** (packaged in the same APK as the companion app, module entry `com.byd.proxmod` via `assets/xposed_init`) is injected into the official app process and hooks the BLE key connect/auth/RSSI/command/car-status callbacks. It reports events over a signature-permission-protected broadcast channel (HELLO / READY / AUTH_OK / RSSI / LOCK / CMD_RESULT / APP_CMD, etc.).
3. **Standalone companion app `com.byd.proxguard`**: a single-activity UI plus an FSM (IDLE / ARMED / NEAR / LAUNCHED / WATCH_LEFT / COOLDOWN) handles scan discovery, distance gating, background bring-up of the official service, connect/auth gating, unlock/lock pacing, lock verification, and notifications.
4. **Connection flow**: BLE scan finds the car's advertisement → background-bind the official `BleICCEService` (root `am start-foreground-service` fallback if needed) → the module directly connects to the known car MAC and authenticates → unlock when link RSSI meets the threshold; after leaving, sends 9002 and verifies lock state via LOCKSTATE when needed.

## Verified Environment & Limitations

**Verified setup**

| Item | Environment |
|---|---|
| Phone A | OnePlus 3T (LineageOS 22.2 / Android 15, Magisk + LSPosed) |
| Phone B | Xiaomi 13 (HyperOS / Android 17, KernelSU + Vector / LSPosed API 102) |
| Vehicle | BYD **Seal 06 DM-i** |
| Official app | BYD 9.19.0 (versionCode 590) |

- Verified: unlock on approach, lock on leave (including lock verification and unconfirmed/door-open alerts), screen-off/background operation, the three screen-off checks on the OnePlus 3T (scan / direct connect / connected RSSI), and full CDM-based screen-off unlock/lock on the Xiaomi 13.
- On the Xiaomi 13, **even with "Autostart" enabled, `bindService` can still be rejected by the system's `WakePathChecker`**; the root service-start fallback is the norm on HyperOS. A new module version only takes effect after the official app process restarts.
- Verified only on this vehicle and the two devices above; other vehicles, head units, app versions, ROMs, or frameworks are untested.
- BLE signal is strongly affected by pockets, cases, and metal occlusion. Locking over BLE is best-effort; if you receive a "lock unconfirmed" alert, verify the car manually.
- On the Xiaomi 13, a completely stationary phone will not trigger CDM discovery while the screen is off (by design, to avoid false triggers at home); walking toward the car produces steps/motion and triggers it immediately.

## Installation & Usage

> Prerequisites: rooted device, working LSPosed (Zygisk / Vector or similar), official BYD app 9.19.0 installed and logged in to your vehicle, and an environment where the official app process can be injected (hide root from it as appropriate for your setup).

1. **Download** `ProxGuard-v0.20.0.apk` (release build; one APK contains both the companion app and the LSPosed module) from [Releases](https://github.com/JellyPoi/byd-ble-proximity-lsp/releases).
2. **Install & enable the module**: install the APK → open the LSPosed manager → enable the **ProxGuard** module → check the official app (`com.byd.aeri.caranywhere`) in its scope → restart the official app (or reboot).
3. **Configure the companion app (first-time setup)**: open ProxGuard:
   - Allow the **5 runtime permission popups**: Bluetooth scan (Nearby devices), Bluetooth connect, location, activity recognition/steps, and notifications (some ROMs split them into two dialogs);
   - Tap "Associate vehicle" → pick the car's Bluetooth device in the CompanionDeviceManager system dialog and confirm;
   - **Configure these manually in system settings** (current version shows **no battery-optimization popup and no setup guide**):
     - Battery policy "Unrestricted" / ignore battery optimization: Xiaomi: Settings → Apps → Manage apps → ProxGuard → Battery saver → "Unrestricted"; AOSP-like: Settings → Apps → ProxGuard → Battery → Unrestricted;
     - Enable "Autostart" (Xiaomi: Manage apps → ProxGuard → Autostart; other ROMs under Autostart / background management);
     - If your ROM has "Background pop-up / overlay" switches, allow as needed;
   - Turn on the master switch "Enable guard"; a persistent notification appears when it is running.
4. **Use**: keep the official app logged in and use it normally; approach the car to unlock, walk away to lock. If you get a "lock unconfirmed" or "locked, door open" alert, check the car manually.
5. **Uninstall / rollback**: turn off the master switch → uninstall ProxGuard → disable the module in LSPosed → the official app returns to stock behavior. No system files or official app files are modified; uninstalling the app is sufficient to revert (any companion association can be removed in system settings or the app).

## Permissions & System Settings

| Item | How | If denied |
|---|---|---|
| Bluetooth scan (Nearby devices) | System popup on first launch | Cannot discover the car's advertisement / scan; approach unlock fails |
| Bluetooth connect | System popup on first launch | Cannot bind/connect the official service and car; feature unusable |
| Location (precise) | System popup on first launch (also required by Android 12+ BLE scanning) | System may withhold scan results; car not discovered |
| Activity recognition / steps | System popup on first launch | Motion gate ineffective: no step-based re-arm; HyperOS screen-off CDM triggering affected |
| Notifications | System popup on first launch (Android 13+) | Persistent guard notification and "lock unconfirmed / door open" alerts not visible (background may still work, but no alerts) |
| Associate vehicle (CDM) | Tap "Associate vehicle" in the app → pick the car's Bluetooth device in the system dialog and confirm | No system device-presence events while screen is off; HyperOS screen-off approach unlock cannot trigger (screen-on scanning may still work) |
| Battery policy "Unrestricted" / ignore battery optimization | **Manual system settings** (no popup / no guide in current version) | Background may be restricted or killed; screen-off guard / background bring-up of official service unstable |
| Autostart | **Manual system settings** (Xiaomi and similar ROMs) | Background may be blocked; cold-starting the official service may fail (even when enabled on HyperOS it may still be rejected; root fallback applies) |
| Background pop-up / overlay (if ROM has it) | **Manual system settings** (ROM-dependent) | May affect background wake-up or notification display (possible) |

> Note: v0.20.0 only shows the 5 runtime permission popups above plus the "Associate vehicle" system dialog when opening the app. **Battery policy "Unrestricted", Autostart and background pop-up are NOT prompted by the app and must be set manually in system settings.** A battery-optimization popup and a manual setup guide are planned for a future version.

## Risks & Disclaimer

- This is an **unofficial personal research project**, not affiliated with, authorized by, or endorsed by BYD.
- It **may violate BYD's terms of service** and may affect vehicle behavior/warranty; evaluate the risks and comply with local laws yourself.
- **For your own vehicle and devices only.** Do not use it on other people's vehicles or to bypass manufacturer security mechanisms.
- Root, LSPosed, and injecting the official app carry system/app stability risks (lag, battery drain, crashes, breakage after updates); **use at your own risk**.
- Locking relies on the BLE link and can fail due to signal occlusion, phone sleep, or OS restrictions; no guarantee of locking is provided. Always confirm the vehicle state manually when in doubt.
- This repository contains no official APKs, decompiled artifacts, signing keys, or vehicle/VIN/MAC/location data.
- Licensed under **GPL-3.0** (see `LICENSE`).

## Documentation

- The root `README.md` (Chinese) and `README.en.md` (English) are for end users.
- Files under `docs/` are Chinese **developer notes**, not a user manual; they may be outdated and use internal codenames. Design spec: `docs/14-守候端设计规格.md`; implementation & test records: `docs/15-第1步守候端G与模块v0.9实现.md`; historical developer README: `docs/16-旧README开发记录归档.md`.
- See [CONTRIBUTING.md](CONTRIBUTING.md) for contribution, build environment, and leak-prevention rules.
