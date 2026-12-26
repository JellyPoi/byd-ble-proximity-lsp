[中文](README.md) | English

# BYD BLE Key "Auto Unlock / Auto Lock" — LSPosed Module + Companion App (Unofficial Research)

> **Version v0.21.0** · Unofficial project, not affiliated with BYD. For research and personal use only on your own vehicle and devices.
>
> **Release status**: v0.21.0 is still under real-world verification and has **not been published as a GitHub Release yet**; the current Release is v0.20.0 (`ProxGuard-v0.20.0.apk`). v0.21.0 will be published after verification and this note updated.

## Read Before Installing

> Four pitfalls to avoid before you start.

1. **Root + LSPosed are required, and your environment must be able to hide root and injection from the official app**: if hiding is insufficient, opening the BYD official app will crash immediately or show a "non-secure environment / risk" warning — that is the official app's packer detection (SecNeo), not a ProxGuard crash. Disable the ProxGuard module in LSPosed and the official app returns to stock behavior.
2. **Allow ProxGuard's root request in your root manager after installing** (Magisk / KernelSU / APatch superuser list): needed on HyperOS for a cold start (when the BYD app process is not running); not needed when the BYD process is already running (hot bind); root permission may be lost after reinstalling / updating the APK — grant it again.
3. **First-time setup**: allow the 5 system permission popups (Bluetooth scan, Bluetooth connect, location, activity recognition/steps, notifications) and tap "Associate vehicle" to complete the system dialog; then **manually** set battery policy to "Unrestricted" and enable "Autostart" in system settings — the current version has **no** battery-optimization popup and no setup guide.
4. **For your own vehicle and devices only, at your own risk**: unofficial personal research, not affiliated with BYD; may violate the terms of service and affect warranty — see "Risks & Disclaimer" below.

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
- **v0.21.0 fact state & false-trigger guards**: a persisted fact state (UNKNOWN / IN_USE / LEFT_OBSERVED) replaces timeout-based arming — the link is kept after unlock, and the 3-minute timeout / silence / no-sample events no longer end observation; approach unlock needs a far→near trajectory (a single strong sample never triggers); after a successful leave-lock the app only stops monitoring and unbinds (it no longer sends DISCONNECT to the official app); automatic/driving relock is not treated as leaving; if the car is still powered after locking, a notification asks you to power off manually (**no automatic power-off**).
- **Logging & diagnostics**: three log levels (detail / daily / compact, full usage kept 7 days); segmented `guard.log` rotation (no full delete); one-tap redacted diagnostic zip (logs, best-effort module logcat/LSPosed log, config and version; includes the latest 3 days of usage while the device keeps 7 days).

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
- On the Xiaomi 13, HyperOS distinguishes cold vs. hot binding: when the BYD process is already running, `bindService` succeeds (hot bind, 3–4 ms); when it is not running (rebooted / reclaimed / swiped away), cold binding is rejected by `WakePathChecker` (**even with "Autostart" enabled**) and must fall back to starting the service as root. CDM association only handles screen-off discovery / wake-up of the companion app and does not change this. A new module version only takes effect after the official app process restarts.
- Verified only on this vehicle and the two devices above; other vehicles, head units, app versions, ROMs, or frameworks are untested.
- BLE signal is strongly affected by pockets, cases, and metal occlusion. Locking over BLE is best-effort; if you receive a "lock unconfirmed" alert, verify the car manually.
- On the Xiaomi 13, a completely stationary phone will not trigger CDM discovery while the screen is off (by design, to avoid false triggers at home); walking toward the car produces steps/motion and triggers it immediately.
- On first enable or after upgrading from an older version, the fact state is UNKNOWN: one far→near trajectory (approach with screen on, or unlock manually once) is required to establish eligibility; a first screen-off CDM approach will not auto-unlock by design.
- After a link-loss grace expires, leave detection without a prior weak trend only accepts step-type motion (cycling or leaving without steps may be missed — prefer missing over false lock); the speed veto needs a car snapshot ≤10 s old and speed is not exposed by the module yet (treated as unknown).
- Car-condition semantics confirmed so far: power gear only (`powerGear=3` powered / `1` power off), used for the after-lock "still powered" reminder; **power-off is never required for unlock**. Speed is not exposed yet and is treated as unknown (the >2 km/h veto hook is reserved).
- A lock sent by the official app itself (9002 response) is recorded only and does not change the companion fact state; if the official app connects/unlocks manually, the companion enters IN_USE directly without sending 9001 again.

## Installation & Usage

> Prerequisites: rooted device, working LSPosed (Zygisk / Vector or similar), **ProxGuard's root request allowed in your root manager** (needed for cold start on HyperOS; may need re-granting after reinstall/update), official BYD app 9.19.0 installed and logged in to your vehicle, and an environment where the official app process can be injected (hide root and injection from it as appropriate for your setup).

1. **Download** the latest published release (currently `ProxGuard-v0.20.0.apk`; v0.21.0 will be published after verification; one APK contains both the companion app and the LSPosed module) from [Releases](https://github.com/JellyPoi/byd-ble-proximity-lsp/releases).
2. **Install & enable the module**: install the APK → open the LSPosed manager → enable the **ProxGuard** module → check the official app (`com.byd.aeri.caranywhere`) in its scope → restart the official app (or reboot). Then allow ProxGuard's root request in your root manager (Magisk / KernelSU / APatch).
3. **Configure the companion app (first-time setup)**: open ProxGuard:
   - Allow the **5 runtime permission popups**: Bluetooth scan (Nearby devices), Bluetooth connect, location, activity recognition/steps, and notifications (some ROMs split them into two dialogs);
   - Tap "Associate vehicle" → pick the car's Bluetooth device in the CompanionDeviceManager system dialog and confirm;
   - **Configure these manually in system settings** (current version shows **no battery-optimization popup and no setup guide**):
     - Battery policy "Unrestricted" / ignore battery optimization: Xiaomi: Settings → Apps → Manage apps → ProxGuard → Battery saver → "Unrestricted"; AOSP-like: Settings → Apps → ProxGuard → Battery → Unrestricted;
     - Enable "Autostart" (Xiaomi: Manage apps → ProxGuard → Autostart; other ROMs under Autostart / background management);
     - If your ROM has "Background pop-up / overlay" switches, allow as needed;
   - Turn on the master switch "Enable guard"; a persistent notification appears when it is running;
   - Other settings (v0.21.0): out-of-range anchors are **rejected** with the valid range shown (U/L∈[-100,-30], L∈[U-17,U-7]) and derived thresholds previewed live; "Log level" cycles detail/daily/compact; "Export diagnostic package (zip)" builds a redacted zip and opens the system share sheet; "No-root cold start" is off by default (skips the `su` fallback and `pidof` diagnostics — HyperOS cold start normally needs root, or a background-startable official app).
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
| Root permission | Allow when your root manager prompts on first use (or grant ProxGuard in the superuser list manually; may need re-granting after reinstall/update) | On HyperOS, cold start (BYD process not running) is rejected by `bindService` and without root the official app cannot be started (log `code=127`); hot bind does not need root when the BYD process is already running; cold binding may also succeed on AOSP-like ROMs |
| Battery policy "Unrestricted" / ignore battery optimization | **Manual system settings** (no popup / no guide in current version) | Background may be restricted or killed; screen-off guard / background bring-up of official service unstable |
| Autostart | **Manual system settings** (Xiaomi and similar ROMs) | Background may be blocked; cold-starting the official service may fail (even when enabled on HyperOS it may still be rejected; root fallback applies) |
| Background pop-up / overlay (if ROM has it) | **Manual system settings** (ROM-dependent) | May affect background wake-up or notification display (possible) |

> Note: v0.21.0 only shows the 5 runtime permission popups above plus the "Associate vehicle" system dialog when opening the app. **Battery policy "Unrestricted", Autostart and background pop-up are NOT prompted by the app and must be set manually in system settings.** A battery-optimization popup and a manual setup guide are planned for a future version.
>
> Root permission is requested by your root manager (Magisk / KernelSU / APatch etc.), not by ProxGuard itself; if you accidentally denied it, re-enable ProxGuard in the root manager's superuser list.

## FAQ & Troubleshooting

- **① Why is root required? Can I use only LSPosed without root?** The companion app invokes root in only two places (`su -M -c`, falling back to `su -c`): ① cold-start fallback — on HyperOS, when the BYD process is not running, `bindService` is rejected by `WakePathChecker` (even with "Autostart" enabled), so root runs `am start-foreground-service` to start the official service (log `code=127` means this path failed); ② session-timeout diagnostics — `pidof` to check the official app process. Scanning, CDM, RSSI, the FSM, 9001/9002 and notifications need no root; a hot bind when the BYD process is already running succeeds without root; the module itself never calls root. However, LSPosed itself requires a root framework (Magisk / KernelSU / APatch + Zygisk / Vector), so LSPosed cannot be installed without root; the only rootless alternative is LSPatch (repackaging and re-signing the official app), which this project does not do; Shizuku-style approaches are unverified.
- **② Nothing happens on approach after installing / reinstalling, and the log shows `code=127 / su unavailable or denied`?** Usually, when HyperOS cold-starts the official app, the root manager has not granted ProxGuard (or the grant was lost after reinstall/update). Allow ProxGuard in the root manager's (Magisk / KernelSU / APatch) superuser list and try again — it self-heals. The log typically shows `bg launch ... fallback failed code=127`, followed by `CDM appeared ignored (mac mismatch/unknown ...)`.
- **③ Log shows `CDM appeared ignored (mac mismatch/unknown (auto=…))`?** The companion app has not yet received the car MAC reported by the official app (autoMac is empty): usually the official app process is not up, the module is not injected, the vehicle is not logged in, or root is not granted (see above). Check that the official app opens and is logged in → the LSPosed module is enabled and scoped to the official app → root is granted; it recovers once the official app process restarts and reports HELLO.
- **④ Opening the BYD official app crashes / shows "non-secure environment" / risk warning?** This is the official app's packer (SecNeo) detecting root or injection, not a ProxGuard crash. To confirm: disable the ProxGuard module in LSPosed (or remove the official app from its scope) and open the official app again — if it opens, that proves it; the official app returns to stock after disabling. Fix: hide root/injection from the official app (root hiding / DenyList / SuSFS / Shamiko or similar) and scope LSPosed only to the official app; userdebug / test-keys ROMs such as LineageOS also need property spoofing. Android 9 and older are verified not to work; running Momo / Ruru first can show whether your environment passes.
- **⑤ The module is installed but nothing happens?** A new module version only loads after the official app process restarts (next launch or system reclaim). Make sure the module is enabled in LSPosed and its scope is the official app (`com.byd.aeri.caranywhere`); otherwise check the LSPosed log to see whether the module was injected.
- **⑥ Why does locking report "lock unconfirmed"?** After leaving, 9002 is sent at most 2 times (3 s wait each); with no ack it queries LOCKSTATE: still unlocked, query timeout or link lost → an alert on the `proxguard_alert` channel asks you to confirm manually. The text may include a reason (e.g. power gear not OFF, BLE control conflict). Verify the car manually. The alert clears after the next successful lock / unlock / manual lock.
- **⑦ Why "locked, door open"?** 9002 succeeded but the door-state bitmask in the response was non-zero (`doorStates & 0x3F != 0`). The flow still counts as a successful lock and does not retry; check the doors. No false alarm when the door state is unavailable.
- **⑧ Why does a stationary phone not trigger on approach?** By design: HyperOS stops third-party BLE scans while the screen is off, so triggering relies on CompanionDeviceManager presence events plus **motion/steps within the last 120 s** (to avoid repeated false triggers at home / by the window). Walking produces steps and triggers immediately; a completely stationary phone does not trigger.
- **⑨ How do I set battery optimization / why is there no popup in the app?** In v0.21.0, opening the app only shows the 5 runtime permission popups plus the "Associate vehicle" system dialog; battery policy "Unrestricted", Autostart, and background pop-up / overlay are NOT prompted by the app and must be set manually in system settings (paths in "Permissions & System Settings" above). The root permission prompt comes from the root manager, not the app. A battery-optimization popup and setup guide are planned for a future version.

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
- See [CHANGELOG.md](CHANGELOG.md) for version history.
- See [CONTRIBUTING.md](CONTRIBUTING.md) for contribution, build environment, and leak-prevention rules.
