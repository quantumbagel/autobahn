#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Full local verification of every module, then the secret scan:
#   - JVM tests:            :core :vehicle :link :headunit-sim :assistant
#   - Android unit tests:   :app :car :assistant-android :windows (JVM, no device)
#   - lint:                 every Android module (:app :car :assistant-android :windows :probe :labs)
#   - debug assembly:       :app :probe :labs
#   - device tests:         compiled, so that they don't fall behind the code; not run
#   - release assembly:     :app, and the :car, :assistant-android and :windows libraries
#   - API levels:           tools/api-level-check.py on the debug and release APKs of :app (compiled DEX against minSdk)
#   - release contents:     tools/release.py --verify on the unsigned release APK (no development classes, the expected
#                           exported components, a license for every library), and that tool's own tests
#   - tooling self-tests, local documentation links and a scan of tracked and non-ignored untracked files
# Usage: tools/check.sh [--offline]
#
# Instrumented (device or emulator) tests are NOT run here. They need an emulator image or a device, they are separate
# evidence (see CONTRIBUTING.md and docs/evidence/), and none of them counts as hardware verification on an emulator.
# Run them with `am instrument` (not connectedDebugAndroidTest, which uninstalls the test package and its result files),
# with one emulator or device attached. Build each test APK first, install it with -r -t, never with -g, never uninstall.
#
# The suites are written to be safe on a device you use (a PIN, real accounts, alarms and apps):
#   - Unlock the device by hand before every `am instrument`. A test fails at once, saying so, when it is locked; none
#     enters a PIN or touches a lock, a setting, a permission or an app-op.
#   - The only packages a run clears, stops or removes a task of are Autobahn's own (dev.quantumbagel.autobahn*) and the
#     probe. `pm clear dev.quantumbagel.autobahn` (Autobahn's own data only) is run by hand before S1a.
#     Closing a pane removes the hosted app's task (the product's own behavior); no app is force-stopped.
#   - No tap, Back or text is forwarded into a third-party app (the real Clock, Maps, a music app) unless asked:
#     -e matrixTap true / -e matrixBack true. Tap-accuracy checks use the probe.
#   - -e clockPackage <pkg> overrides the Clock app (default: whoever answers ACTION_SHOW_ALARMS).
#   - Tests that turn the screen off (windows G_ObservationsTest#t2_screenOffAndOn, V_LockScreenObservationTest,
#     X_AppMatrixLockTest, car ScreenOffObservationTest) are skipped on a device with a secure keyguard unless
#     -e allowScreenOff true. They leave the device LOCKED (a test cannot unlock a PIN): run them alone, last, one per
#     instrumentation, and unlock by hand afterwards.
#
#   :car (no companion, no probe; keeps the screen on with its own window)
#     ./gradlew :car:assembleDebugAndroidTest
#     adb install -r -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
#     adb shell am instrument -w -r -e timingSessions 10 \
#         dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner
#     (the screen-off test is skipped; last, alone: -e class dev.quantumbagel.autobahn.car.ScreenOffObservationTest
#      -e allowScreenOff true)
#
#   :assistant-android (microphone and audio tests: review the individual classes before running on a device)
#     ./gradlew :assistant-android:assembleDebugAndroidTest
#     adb install -r -t assistant-android/build/outputs/apk/androidTest/debug/assistant-android-debug-androidTest.apk
#     adb shell am instrument -w -r dev.quantumbagel.autobahn.assistant.android.test/androidx.test.runner.AndroidJUnitRunner
#
#   :labs (window-feasibility experiments; needs :probe, signed with the same debug key; with the default only the
#     probe is used, -e allowLabsThirdParty true also launches/browses your real apps: not on a device you use)
#     ./gradlew :probe:assembleDebug :labs:assembleDebugAndroidTest
#     adb install -r probe/build/outputs/apk/debug/probe-debug.apk
#     adb install -r -t labs/build/outputs/apk/androidTest/debug/labs-debug-androidTest.apk
#     adb shell am instrument -w \
#         dev.quantumbagel.autobahn.labs.test/androidx.test.runner.AndroidJUnitRunner
#
#   :windows (App windows mode; needs :probe and, except where noted, the companion started first, see below)
#     ./gradlew :probe:assembleDebug :windows:assembleDebugAndroidTest
#     adb install -r probe/build/outputs/apk/debug/probe-debug.apk
#     adb install -r -t windows/build/outputs/apk/androidTest/debug/windows-debug-androidTest.apk
#     Order on a device you use:
#       1. Companion NOT running: -e class dev.quantumbagel.autobahn.windows.A_ModeOffTest, then start the companion
#          (command below, with THIS test APK's path), and M_FirstPaneAfterConnectTest needs -e companionStartsLater true.
#       2. Companion running: everything that does not end it or leave the device locked, in one instrumentation
#          (P = dev.quantumbagel.autobahn.windows):
#          adb shell am instrument -w -r -e notClass \
#              P.A_ModeOffTest,P.M_FirstPaneAfterConnectTest,P.J_CompanionLostTest,P.K_TurnOffTest,\
#              P.L_OutdatedCompanionTest,P.U_ForeignAppAccessTest,P.X_AppMatrixDisconnectTest,P.X_AppMatrixLockTest,\
#              P.V_LockScreenObservationTest \
#              dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner
#          (J_, K_ and L_ end the companion or need it ended: one per instrumentation, start the companion again
#          after; U_ needs -e foreignHoldMillis; the Y_ classes follow their own KDoc.)
#       3. The compatibility matrix (same device state as 2):
#          -e class dev.quantumbagel.autobahn.windows.X_AppMatrixTest -e packages <pkg,pkg,...> [-e matrixLaunches 5]
#          [-e matrixTap true] [-e matrixBack true] [-e matrixPairs true] [-e allowRotation false]
#          (packages default to the probe; a package that is not installed is reported "not installed")
#       4. Endurance: -e class dev.quantumbagel.autobahn.windows.R_EnduranceTest -e cycles 100
#       5. Opt-in, one per instrumentation, last: X_AppMatrixDisconnectTest (-e matrixDisconnect true; stops the
#          companion through the app's Turn off and waits -e matrixRestartWaitSec for you to start it again),
#          then X_AppMatrixLockTest / G_ObservationsTest#t2_screenOffAndOn / V_LockScreenObservationTest
#          (-e allowScreenOff true; they leave the device locked).
#
#   :app (first launch, edit round trip, simulated drive, car bench, App windows off and on, assistant off)
#     It runs inside the real app process on the app's real data: before S1a, clear Autobahn's own data
#     (adb shell pm clear dev.quantumbagel.autobahn), and only that package's.
#     Autobahn requires App windows: without the companion a full-screen setup page replaces the first question and Home.
#     So every class needs the companion running, except S1a and S5a, which need it stopped.
#     ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
#     adb install -r -t app/build/outputs/apk/debug/app-debug.apk
#     adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
#     Order, each step its own instrumentation (P = dev.quantumbagel.autobahn.it):
#         adb shell am instrument -w -r -e class <classes> \
#             dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
#       1. First launch without the companion (pkill fails harmlessly when none runs):
#          adb shell pkill autobahn-appwin
#          adb shell pm clear dev.quantumbagel.autobahn
#          then P.S1a_FirstLaunchBlockedTest. It answers nothing, so do not clear again before step 2.
#       2. Start the companion (command below), then P.S1_FirstLaunchTest,P.S2_EditRoundTripTest. To skip step 1, run its
#          pm clear first.
#       3. adb shell am force-stop dev.quantumbagel.autobahn (Autobahn's own package), then
#          P.S2b_RestoredAfterForceStopTest.
#       4. adb shell pkill autobahn-appwin, then P.S5a_AppWindowsOffTest.
#       5. The other classes, in the order of docs/evidence/app/*/README.md (older than this requirement: ignore their
#          companion states). S12 and S13 also need :probe.
#       6. P.S5b_AppWindowsOnTest,P.S5c_RelaunchAndLostTest (S5c needs the app window S5b leaves).
#     S1a, S5a, S5b and S5c start the companion themselves at the end and leave it running. If one of them fails, start it
#     by hand before the next step. Never pass --no-restart.
#
# The App windows start command. The :windows and :app suites need the companion running as the adb shell user (not after
# `adb root`), except where noted above. <package> is the one that holds the library: for :app it is
# dev.quantumbagel.autobahn; for the :windows suite it is its OWN TEST APK, dev.quantumbagel.autobahn.windows.test (the
# app's command would connect the companion to the app, and the suite would time out in awaitOn). Keep the single quotes,
# so the phone's shell looks up the installed APK:
#     adb shell 'CLASSPATH=$(pm path <package> | cut -d: -f2) app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain'
# It returns within seconds, also while the app is not running ("waiting for ... to start"), and connects by itself
# whenever the app's process starts: pm clear, force-stop and each am instrument leave it running. It ends when the phone
# restarts or that package is installed again, so start it after the last install. Starting it again replaces the one that
# runs. Stop it with Autobahn's "Turn off" or `adb shell pkill autobahn-appwin`. A timed-out wait for App windows prints
# the exact command for the APK it ran from.
set -eu

offline=""
for arg in "$@"; do
    case "$arg" in
        --offline) offline="--offline" ;;
        -h|--help)
            echo "usage: tools/check.sh [--offline]"
            exit 0
            ;;
        *)
            echo "tools/check.sh: unknown argument: $arg" >&2
            exit 2
            ;;
    esac
done

cd "$(dirname "$0")/.."

# $offline is intentionally unquoted: it is either empty or a single flag.
./gradlew $offline \
  compileDebugAndroidTestKotlin \
    :core:test :vehicle:test :link:test :headunit-sim:test :assistant:test \
    :app:testDebugUnitTest :car:testDebugUnitTest :assistant-android:testDebugUnitTest :windows:testDebugUnitTest \
    :app:lintDebug :car:lintDebug :assistant-android:lintDebug :windows:lintDebug :probe:lintDebug :labs:lintDebug \
    :app:assembleDebug :probe:assembleDebug :labs:assembleDebug \
    :app:assembleRelease :car:assembleRelease :assistant-android:assembleRelease :windows:assembleRelease

# Lint's NewApi never inspects the plain Kotlin/JVM modules, yet their classes ship in these APKs: read the compiled DEX.
python3 tools/api-level-check.py --self-test
python3 tools/api-level-check.py

python3 -B tools/test_headunit.py
python3 -B tools/test_ui.py
python3 -B tools/test_voice.py
python3 -B tools/test_assistant_log.py
python3 -B tools/test_release.py
python3 tools/release.py --verify app/build/outputs/apk/release/app-release-unsigned.apk

python3 tools/check-docs.py
python3 tools/secret-scan.py --self-test
python3 tools/secret-scan.py --all
