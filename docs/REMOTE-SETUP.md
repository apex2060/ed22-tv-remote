# Remote buttons with no tap on the TV (AE-24, Ryan t492u, TEST, not released)

Setup has a last step, **Set up the remote** (shown as "Setting up remote…"). It turns on the Ed22 TV app's remote keys (the
pad on ed22.org) without anyone pressing anything on the TV. It never fails the setup: if it can't finish, Done shows one short
line and Setup → **Set up remote on TV at …** tries again later (only that step).

How (see RemoteSetup.kt and the kiosk's docs/ADB-KEYS.md):
1. `am broadcast -n org.ed22.holkiosk/.AdbSetupReceiver --es step begin` → the TV app connects to its own adb and answers with
   its public key (checked against a strict pattern before it goes into a shell command; never logged).
2. `service call adb 1 i32 1 s16 '<key>'` (IAdbManager.allowDebugging, Android 11+) accepts exactly that waiting key, as the
   prompt's "Always allow" + Allow would. Works while the TV is locked (the prompt can't show then, and isn't needed).
3. Fallback for older TVs: OK, Down, Left, OK on the prompt, only while it has focus.

Emulator: fresh key 1–2 s, already allowed ~0.3 s, keys fallback ~7 s; wrong focus / adb dropped / no prompt end in ~21–25 s
with the remote off and a working retry. Needs a TV app with AdbSetupReceiver (kiosk PR #5); older TV apps are skipped.
