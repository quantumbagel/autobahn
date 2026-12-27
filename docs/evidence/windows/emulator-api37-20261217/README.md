<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Window-hosting experiments: Android 17 emulator, 2026-12-17

**This is an emulator, not hardware.** Everything below was observed on a `userdebug` / `test-keys` emulator image. It is
not a stock retail phone and none of it is hardware verification. See
[`docs/COMPATIBILITY.md`](../../../COMPATIBILITY.md) for how these observations are used.

## Device

| Property                          | Value                                                                                                         |
| --------------------------------- | ------------------------------------------------------------------------------------------------------------- |
| `ro.build.version.release`        | 17                                                                                                            |
| `ro.build.version.sdk`            | 37                                                                                                            |
| `ro.build.type`                   | userdebug                                                                                                     |
| `ro.build.tags`                   | test-keys                                                                                                     |
| `ro.product.model`                | Android SDK built for arm64                                                                                   |
| `ro.build.fingerprint`            | `Android/sdk_phone64_arm64/emu64a:17/CE2A.260420.051.A3/16571990:userdebug/test-keys`                         |
| `ro.hardware`                     | ranchu                                                                                                        |
| `ro.build.version.security_patch` | 2026-08-05                                                                                                    |
| Display                           | physical 1280x720 at 240 dpi; the AVD ships with an override of 1280x530 at 176 dpi (left as found)           |
| Emulator                          | AVD `car-test` started `-read-only -no-snapshot -no-window -no-audio -no-boot-anim`; the AVD was not modified |
| Apps seen                         | AOSP `com.android.deskclock` (the clock), no map app, no Amazon Music, no Moonfin                             |

Pre-existing on the image and left untouched: `org.example.settings` (it appears as one row in the E1 census).

## What was installed

Only autobahn's own packages, installed fresh for this run (`adb uninstall` first, both are ours):

- `dev.quantumbagel.autobahn.probe` from `probe/build/outputs/apk/debug/probe-debug.apk`
- `dev.quantumbagel.autobahn.labs.test` from `labs/build/outputs/apk/androidTest/debug/labs-debug-androidTest.apk`
  (the `:labs` library plus its instrumented tests; it is also the package whose `LabsRunnerActivity` runs the suite as a normal app)

Both are signed with the same debug key, which is what lets the lab hold the probe's signature-level
`dev.quantumbagel.autobahn.probe.permission.CONTROL`. No permission, appop or setting was granted or changed through adb.

## Commands (exact)

```sh
./gradlew --offline :probe:assembleDebug :labs:assembleDebug :labs:assembleDebugAndroidTest :probe:lintDebug :labs:lintDebug

adb -s emulator-5554 install probe/build/outputs/apk/debug/probe-debug.apk
adb -s emulator-5554 install -t labs/build/outputs/apk/androidTest/debug/labs-debug-androidTest.apk

# 1. instrumented run (12 tests, all passed)
adb -s emulator-5554 shell am instrument -w dev.quantumbagel.autobahn.labs.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 pull /sdcard/Android/data/dev.quantumbagel.autobahn.labs.test/files/labs/labs-instrumented.json

# 2. the same experiments as an ordinary, non-instrumented app
adb -s emulator-5554 shell am start -n dev.quantumbagel.autobahn.labs.test/dev.quantumbagel.autobahn.labs.LabsRunnerActivity
adb -s emulator-5554 pull /sdcard/Android/data/dev.quantumbagel.autobahn.labs.test/files/labs/labs-ordinary.json

adb -s emulator-5554 logcat -d -v time -s AutobahnLabs:V AutobahnProbe:V > logcat-autobahn-tags.txt
python3 docs/evidence/windows/summarize.py labs-instrumented.json > summary-instrumented.txt
python3 docs/evidence/windows/summarize.py labs-ordinary.json > summary-ordinary.txt
```

`./gradlew :labs:connectedDebugAndroidTest` was not used: Gradle uninstalls the test APK (and its result files) when it
finishes, so the run goes through `am instrument` directly.

## Files

| File                       | What it is                                                                                                           |
| -------------------------- | -------------------------------------------------------------------------------------------------------------------- |
| `labs-instrumented.json`   | Result of the `am instrument` run, exactly as the device wrote it                                                    |
| `labs-ordinary.json`       | Result of the same experiments launched as a normal app (`runContext: "ordinary"`), exactly as written               |
| `summary-*.txt`            | One line per experiment, generated from the JSON by `../summarize.py` (read-only)                                    |
| `logcat-autobahn-tags.txt` | Logcat filtered to the two fixed tags `AutobahnLabs` and `AutobahnProbe`. No screenshots, no third-party app content |

Nothing in this folder was edited by hand. No screenshot, frame or pixel of any third-party app was saved: frames are
analysed in memory by a sampled luma-variance check and discarded.

## Where adb or the shell touched anything

The code under test is an ordinary installed app and never uses a privileged permission, root, Shizuku or a hidden API.
The harness did the following, and none of it changes whether an app-level call succeeds:

- adb: install/uninstall of our two packages, `am instrument`, `am start` of the labs screen, `pull`, `logcat`, `getprop`, `pm list packages`, `wm size`, `wm density`.
- In the instrumented run only, through `UiAutomation.executeShellCommand` (the shell identity of `am instrument`):
  - wake the screen: `input keyevent KEYCODE_WAKEUP`, `wm dismiss-keyguard` (the emulator has no secure lock);
  - **read-only observations**, recorded next to results and never used to decide them: `dumpsys activity activities`, `dumpsys input_method`, `dumpsys display`. Only short excerpts of lines naming our own packages or displays, or the target under test, are stored. They are labelled `(observation only)` in the JSON;
  - the **finger stand-in** for the one test that needs a real touch (`E2c-scvh/direct-default-display`): `input tap x y` on the default display, which is how a person's touch would arrive. The experiment records that the framework, not the host, delivered it into the embedded surface (`hostWindowSawTouchDowns = 0`).

## Harness caveats

- `am instrument` runs the lab with the shell as instrumentation source. That grants some extra abilities (e.g. starting activities from the background). To check that this did not create or hide a result, the same experiments were also run as a normal launch (`labs-ordinary.json`). The two files agree on every outcome except where a finger or the shell is needed (`E2c/instrumentation-sendPointerSync` is not attempted in the ordinary run; `E2c-scvh/direct-default-display` is `INCONCLUSIVE` there because it waits 25 s for a person to tap the panel and nobody did). All 57 results, children included, agree between the two files apart from that one.
- `Instrumentation.sendPointerSync` from the instrumented process was rejected with `IllegalArgumentException: Targeted input event injection ... was not directed at a window owned by uid ...`. That is a property of the harness, not an ordinary-app result. The ordinary-app attempt was made from the probe's own, non-instrumented process (`E2c/ordinary-process-sendPointerSync`).
- Third-party experiments for Amazon Music, Moonfin and a map app all return `TARGET_NOT_INSTALLED`: none of them is on this image, so there is nothing to report for them.
- Lock-screen behaviour and voice operation were not tested at all.

## Moonfin's package id

From the public repository, fetched on 2026-12-17:
`https://raw.githubusercontent.com/Moonfin-Client/Moonfin-Core/main/android/app/build.gradle.kts` sets `baseAppId = "org.moonfin.androidtv"`
for the `mobile` flavor and `"$baseAppId.beta"` for `mobile-beta`. The `:labs` `<queries>` lists both packages.
`android/app/src/main/AndroidManifest.xml` on the same branch declares no `allowEmbedded` or
`allowUntrustedActivityEmbedding` on `MainActivity`, and exports `com.ryanheise.audioservice.AudioService` as a `MediaBrowserService`.
