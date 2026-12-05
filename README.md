# TV Remote (org.ed22.tvremote)

A small Android phone/tablet app that sets up an **Ed22 TV** (the HOL Kiosk TV app, `org.ed22.holkiosk`) **without a computer**.
It speaks adb over Wi-Fi itself ([dadb](https://github.com/mobile-dev-inc/dadb), Apache-2.0) and does what docs/SETUP.md in
ed22-hol-kiosk does from a PC:

1. Shows the steps to do on the TV (basic TV setup without a Google account, click "Android TV OS build" 7 times, turn on USB debugging).
2. Finds the TV on the Wi-Fi (scans this device's /24 for port 5555) or takes a typed address (`192.168.1.54` or `192.168.1.54:5555`).
3. Connects (the TV asks once "Allow USB debugging?"; the key is named `Ed22-TV-Remote`, kept in the app's private storage).
4. Checks the TV: refuses if another app is Device Owner or an account is signed in (Device Owner needs none).
5. Downloads the latest Ed22 TV app from
   `https://github.com/apex2060/ed22-hol-kiosk-releases/releases/latest/download/update.json` and installs it only if the
   file's sha256 = the manifest's, the package is `org.ed22.holkiosk` and it's signed by the HOL Kiosk release cert
   (SHA-256 `9c9efd58…a8f983`). Skipped if the TV already has that version or newer.
6. `dpm set-device-owner org.ed22.holkiosk/.AdminReceiver` (skipped if it already is), turns on the key-filter accessibility
   service (keeps any others), then starts the app, which shows its pairing code. The parent types it on ed22.org
   (Real Things → TVs → Add a TV).

Every step is safe to run again. Errors are shown in plain words (account on the TV, another owner, can't reach the TV, the TV
didn't allow, bad download, install errors).

Not built yet: a Remote tab (D-pad / keys over adb).

## What it looks like (0.2)
- **Starts on a remote:** D-pad, OK, Back, Home, Vol −/Mute/Vol +, Power, sent as adb key events to the saved TV
  (the address saved by the last successful setup). One adb connection is kept and made again if it drops. No TV saved:
  "No TV yet" and a Setup button.
- **Child screen keys go through the TV's Firestore doc, not adb (AE-21, Ryan t824u).** Under a child's app tiles (while their session
  runs) each button writes a command to `share/library/myItems/kiosk_<owner>_<device>` (`command`), the same shapes the /me web remote
  sends: `key {keys:['DPAD_UP'|'DPAD_DOWN'|'DPAD_LEFT'|'DPAD_RIGHT'|'DPAD_CENTER'|'BACK'|'HOME']}`, `media {action:'toggle'}` (Play/Pause),
  `volume {delta:1|-1}` and `volume {mute:<opposite of status.muted>}`. The app never touches Firestore itself: it asks Little Explorer's
  bridge (`request sendCommand`, which writes as the parent, or through tvShare for a shared TV, and stamps id / at / by). The HOL Kiosk TV
  app (0.3.18+) relays each key through its own adb and answers in `status.remote`; the app reads that answer (`getCommandResult`) and shows
  only a problem. Status (online, `window.open`, `keyService.paired`, `muted`) comes from the doc through `request getTvStatus` (needs the
  Little Explorer that has it; an older one answers `getCommandResult`, which still carries `childSession`). No "Allow USB debugging" is
  needed for this. Outside the child's window the TV refuses keys ("keys only work while a window is open"; the child sees "The TV isn't
  open for you right now."), and the keys are hidden when the session ends. adb is still used for Setup (finding / setting up a TV) and for the
  parent remote on this phone (no child on the tablet, or no Little Explorer): that phone has no Firestore sign-in. Code: `TvDoc.kt`, tests `TvDocTest`.
- **[Setup]** (bottom of the remote) asks for the **parent PIN** first. The PIN is chosen the first time (4 to 8 digits, typed twice),
  kept as a salted PBKDF2 hash in this app's private storage, with the same lockout as Little Explorer (5 wrong = 1 min, then 2, 4, 8, max 15).
  Little Explorer's own PIN can't be reused: it is a hash in that app's private storage and its bridge has no "check this PIN" call.
  Forgot it: clear this app's data (Settings → Apps → TV Remote → Storage).
- **Cancel / Back on every setup screen.** While setting up, Cancel (or the Back key) closes the adb connection and the download at once and
  returns to the Find screen. Every step can be run again.
- Colors are Messages' Ed22 tokens (blue-to-brown fade, cream, gold, navy text, #0B5FFF accent).

## Install and update (same pattern as 22 Web and Messages)
- Repo is public: `apex2060/ed22-tv-remote`. Every push to `main` runs **Build APK** (`.github/workflows/build.yml`): unit tests, lint,
  a release APK signed with the repo secrets `ED22_KEYSTORE_B64`, `ED22_KEYSTORE_PASSWORD`, `ED22_KEY_ALIAS`, `ED22_KEY_PASSWORD`,
  and a GitHub Release `build-<versionCode>` (versionCode = run number, versionName = `tvremote.versionBase` + `.` + run number)
  with `ed22-tv-remote.apk` (fixed name), `ed22-tv-remote-<n>.apk`, a `.sha256` for each and `update.json`
  (`{package, versionCode, versionName, url, sha256}`). No signing secret = debug-signed and not published.
- **Install link (latest):** https://github.com/apex2060/ed22-tv-remote/releases/latest/download/ed22-tv-remote.apk
  (manifest: https://github.com/apex2060/ed22-tv-remote/releases/latest/download/update.json). Any Android phone: open the link,
  allow "install unknown apps" for the browser once.
- **Little Explorer tablets:** the app list is the public Firestore doc `content/apps` (`apps[]` = `{package, label, versionName,
  versionCode, url, sha256, updatedOn}`; no `selfUpdates`, no `itemId`: it has no library page). /me -> Devices shows an
  Install / Update button per device; the parent's tap sends `policy.command {type:'installApp', url, sha256, package, versionCode}`
  and the kiosk installs it silently (kiosk README, "Installing other apps"). After each release the entry is updated by hand
  (Grok Bot, with the build's sha256 checked); CI never writes to Firestore. Then the parent allows `org.ed22.tvremote` for a child
  in /me like any other app.
- No in-app self-update (22 Web and Messages have none; the tablet's Update button does it).

## Build
- `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` (JDK 17). Keystore backup is on Grok Bot's box, never in the repo.

## Notes / limits
- Device Owner can only be set on a TV with no accounts: new TV or factory reset, "Set up basic TV", no Google sign-in.
- USB debugging stays on afterwards (only keys that were allowed on the TV can connect).
- Android 11+ phones' "Wireless debugging" (pairing code + TLS) is not used; Google TV's USB debugging opens plain adb on port 5555.
