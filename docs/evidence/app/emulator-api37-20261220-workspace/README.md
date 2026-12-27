<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Home workspace — 2026-12-20

**Simulated.** Android 17 API 37, `Android/sdk_phone64_arm64/emu64a:17/CE2A.260420.051.A3/16571990:userdebug/test-keys`, emulator-5554. Existing 1280 × 530 logical override at 176 dpi. Working tree based on `ebed90e`, including experimental wireless. Installed debug APK and final local APK SHA-256 both `bb67a33a4ffe26c80d4616cd47637927af783c11bf42e6a53e81da476b2a3975`. No USB car, Bluetooth pairing, Wi-Fi setup or live head unit; in-memory simulated receiver only. No production identity, account or provider credential was used or inspected, and the tests granted no notification access. The probe was already installed, and Home was already set up with a tile-only layout. Use a test device for this, not a personal one.

## Reproduction

```sh
tools/check.sh --offline
./gradlew --offline :app:assembleDebug :app:assembleDebugAndroidTest :windows:assembleDebugAndroidTest
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 shell pm path dev.quantumbagel.autobahn
# Substitute the base.apk path from the preceding command (without package:).
adb -s emulator-5554 shell CLASSPATH=/data/app/~~3ino3jPlSHHWLtRTVWEa0g==/dev.quantumbagel.autobahn-Aa9PerIMPl4vlwUuk_IfKQ==/base.apk app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
adb -s emulator-5554 shell am instrument -w -e workspaceProbe true -e class dev.quantumbagel.autobahn.it.S20_WorkspaceTest dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 shell pkill -x autobahn-appwin
adb -s emulator-5554 shell am instrument -w -e simulatorHome true -e panes 0 -e syntheticBanner true -e class dev.quantumbagel.autobahn.it.S18_SimulatorHomeTest,dev.quantumbagel.autobahn.it.S19_NotificationContextTest dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
```

## Observations and limits

- S20: `OK (2 tests)`, 14.905 s. Immersive system bars, a silent alert and the center, expanding and dismissing a temporary probe window, rail reveal and auto-hide with the same guest claim, and compact receiver guest and history cleanup. The dashboard document was unchanged in the local test. Preferences restored in `finally`.
- Earlier S20 attempts at the center of the left edge closed the probe or failed to reveal the rail. A window callback saw no input there; `dumpsys input` showed a separate Back overlay from another app intercepting the center. The emulator was not reconfigured. The final test swipes inward from the exposed portion of that same edge. A competing overlay can still intercept gestures.
- S18/S19: `OK (2 tests)`, 14.314 s. S18 used zero hosted panes, a wide simulated receiver, the regular driving switch restored after use, and synthetic preview redaction and expiry. S19 used a synthetic notification and a real local Android activity token with a fixture conversation identifier, not a third-party message. No shade access or message send. The notification-to-new-window route is unit tested; these runs test context delivery and window hosting separately.
- The tests launch Autobahn, inject test input, wake the emulator, start/stop the simulated receiver, and open/close the probe. During debugging the app and test APKs were updated in place, the companion started under adb shell, and diagnostic reads included probe logs, window/input state and Autobahn's test observation file. No AVD settings, other app data or permission grants were changed.
- Not verified here: live message delivery, replies, speech engine output, third-party app retention, refresh rates, retail device behavior, or projection over real USB or wireless hardware.
