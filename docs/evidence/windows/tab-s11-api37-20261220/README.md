<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Galaxy Tab S11 app windows, 2026-12-20

**Verified on hardware:** local App windows on Samsung SM-X730, Android 17 (API 37, retail), portrait 1600 × 2560 at 340 dpi. **Simulated:** the receiver in S17, with the tablet's own dashboard, in-memory link and synthetic receiver identity. No real car, production projection identity or AI credentials used. Third-party account status was not inspected.

Build fingerprint: `samsung/gts11wifixx/gts11wifi:17/CP2A.260605.016/X730XXS9CZK4_OXM9CZK4:user/release-keys`. Base `ebed90e` plus working-tree theme, probe sizing, driving hint and instrumentation changes. Debug APK SHA-256: `209b0b8bf22ff6f452a3f1eff19e4a12546a6efb6955c6238aeac56c92b43f60`.

## Results

| App (version code) | Launch to Interactive | Median bind to first frame (3 separate samples) | Same process on resize | Same process across close/reopen and host recreation | Live handover, real-shaped + compact |
| --- | --- | --- | --- | --- | --- |
| Amazon Music (526440110) | 3/3 | 289 ms | Yes | Yes | 2/2 |
| Moonfin (30000165) | 3/3 | 445 ms | Yes | No | 2/2 |
| Google Maps (1068929364) | 3/3 | 240 ms | Yes | No | 2/2 |

`X_AppMatrixTest`: 45 instrumented cases. 31 completed without an assertion or skip (including three update placeholders with no observation), 12 skipped and two failed. The observation stream includes six additional ordered pairs: 34 pass, 2 fail, 12 skipped and 3 not observed. Both apps were confirmed on distinct displays in all six pair orders. All three passed the 480 × 480 → 480 × 478 → 400 × 360 → 480 × 480 dp sequence and fullscreen/restore in the test host. No new playback stream was observed in the passive audio checks.

The two failures were item 08: Moonfin and Maps stayed interactive on resize and became interactive again after reopening, but their PIDs differed from the original. The test removes the task before reopening, then clears the host's panes before recreating it. This is not a crash observation. The test compares PIDs with the original, not the app's user-visible state.

`S17_AppReceiverTest`: 3/3. Each app went from the tablet to each simulator and back, one app at a time. The app was identified on the destination host, the virtual display, process and pane generation were preserved, and frames were acknowledged. This does not verify the contents of the encoded app pixels, touch inside a third-party app, keyboard entry, playback, navigation, or USB. No third-party text, credentials or screenshots were collected. The original tile layout was restored; the Shizuku-started helper remained on.

## Reproduction

Use an unlocked test tablet; `-s SERIAL` is omitted from the commands below. The probe and debug app were already installed. The matrix needs its own helper; starting it replaces the app's helper. It also opens and closes these apps' tasks, so use a setup where that is fine. This run sent no taps or Back to third-party apps, did no rotation or lock tests, cleared no app data and changed no system grants.

```sh
./gradlew --offline :windows:assembleDebugAndroidTest
adb install -r -t windows/build/outputs/apk/androidTest/debug/windows-debug-androidTest.apk
adb shell pm path dev.quantumbagel.autobahn.windows.test
# Substitute the path above without the package: prefix.
adb shell CLASSPATH=<test-apk-path> app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
adb shell am instrument -w -r -e class dev.quantumbagel.autobahn.windows.X_AppMatrixTest -e packages com.amazon.mp3,org.moonfin.androidtv,com.google.android.apps.maps -e matrixLaunches 3 -e matrixPairs true -e matrixTap false -e matrixBack false -e allowRotation false dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner
```

Then Home → Autobahn settings → Apps → App windows → Turn on via Shizuku 13.6.0 (already authorized on the tablet; shell UID). Use the developer tile layout with a clock tile, no active car, and no simulated car layout overrides. S17 temporarily replaces the clock and undoes the edit. It does not tap inside an app.

```sh
./gradlew --offline :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e receiverApps true -e class dev.quantumbagel.autobahn.it.S17_AppReceiverTest dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -v brief -s AutobahnAppIt:I | grep -F 'S17 |'
```

`matrix.txt` contains the unmodified observation lines from the matrix run. `handover.txt` contains S17's filtered log lines. `receiver.txt` is the S17 runner output.
