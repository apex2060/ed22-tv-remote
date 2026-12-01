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

## Install
Public link (latest): https://github.com/apex2060/ed22-tv-remote-releases/releases/latest/download/ed22-tv-remote.apk
(`update.json` next to it has `package`, `versionCode`, `url`, `sha256`, `certSha256`).

**Little Explorer tablets** (Device Owner): use the kiosk's normal app install (ed22-kiosk README, "Installing other apps"):
from an ed22.org page `kiosk.install(url, {sha256, package: 'org.ed22.tvremote', versionCode, certSha256})`, or the remote
`policy.command {id, type: 'installApp', url, sha256, package, versionCode, certSha256}`. Then allow `org.ed22.tvremote`
for the child/parent in /me (policy.allowedApps) like any other app. Any other Android phone can open the link and install it
(allow "install unknown apps" for the browser).

## Build
- Release signing: secrets `TVREMOTE_KEYSTORE_B64`, `TVREMOTE_KEYSTORE_PASSWORD`, `TVREMOTE_KEY_ALIAS`, `TVREMOTE_KEY_PASSWORD`
  (backup of the keystore is on Grok Bot's box, never in the repo). Cert SHA-256
  `73:10:57:FB:90:A1:B6:8F:D1:A5:9E:3A:D2:85:1D:59:D1:C8:BF:88:02:60:2D:40:37:0C:CC:A4:3E:A3:47:37`.
- Push to main -> release `build-N` (versionName `0.1.N`) here; copied to the public repo by CI if `TVREMOTE_RELEASES_TOKEN`
  is set, otherwise by `tools/publish-public.sh N`.
- `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` (JDK 17).

## Notes / limits
- Device Owner can only be set on a TV with no accounts: new TV or factory reset, "Set up basic TV", no Google sign-in.
- USB debugging stays on afterwards (only keys that were allowed on the TV can connect).
- Android 11+ phones' "Wireless debugging" (pairing code + TLS) is not used; Google TV's USB debugging opens plain adb on port 5555.
