<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Talk on a Samsung SM-X730, API 37 — 2026-12-25

The debug APK was updated in place. These checks used built-in devices, not projection, and changed no grants or data.
Microphone tests and provider tests were separate: no captured room audio was stored or sent to a service. No actual
app action was executed.

## Observed on the tablet

- `DuplexRouteDeviceTest`: five checks passed twice with `silentPlayback` enabled. One eligible AEC implementation.
  Each run included 24 release cycles. In the final run all routes released, the worst release took 998 ms, and audio
  mode returned to normal. Denied permission opened no recorder.
- `DuplexHardwareTest`: six cycles across two runs. Capture with echo cancellation enabled continued through silent
  playback and afterward. First nonempty capture packet in 393, 667, 340, 399, 985 and 262 ms from starting capture.
  This excludes the network and Talk opening sound. It does **not** measure acoustic echo suppression or speech quality.
- `DuplexStressDeviceTest`: after fixing a test that accessed the first connection before it was created, five batches
  passed (300 overlap/drop/cancellation scenarios, 200 rapid stops). Four batches were on the final build. These use
  accelerated fake audio and fake sockets on the device. Final four batch p95 interruption processing times ranged from
  12.57 to 13.13 ms; these are **not** speech onset to audible silence. No duplicate action or stale playback observed.

## Live Google checks (one-off debug harness, not part of either installed APK)

The credential was sealed in the app vault and the tests used its normal provider clients. Short synthesized English
speech requested a comparison of two museums. Responses were counted, not played. The tool was a harmless test fixture.
The harness and input were removed after use. Requests can incur charges; no provider usage or price measured.

- Chat completions: `gemini-2.5-flash` returned `NOT_FOUND` for the test request. `gemini-3.5-flash-lite` produced the
  correct structured call in 633 ms. Another account may see different availability.
- Socket checks: `gemini-3.8-live`, `gemini-4-live` and `gemini-2.5-flash-native-audio-latest` returned audio and a
  function call. None produced a usable `FinalInput`. The inspected 3.8 and 2.5 input transcription objects carried
  `text`, not `finished`. 2.5 fragmented even a short utterance. These checks answered calls with a simulated result.
- Controller comparison: same `gemini-3.8-live` synthetic input via `LiveConversation`, `GeminiSocket` and a test
  `LiveActions` wired to a real `VaultChatProvider` with only a dummy comparison tool. Times in ms from test start,
  **including the spoken request**; one trial per mode, not a benchmark.

| Mode        | First mic fixture | Voice call | Task handoff |              Task result | First reply audio |
| ----------- | ----------------: | ---------: | -----------: | -----------------------: | ----------------: |
| Turn-taking |               357 |       5877 |         5884 |      7209, expected call |              7852 |
| Duplex      |               369 |       6024 |         None | `please_repeat` at 11030 |             11667 |

## Retest: independent final transcript

The same tablet's unsegmented on-device recognizer returned no words for supplied PCM. Segmented recognition of
the same audio through a paced pipe worked. The controller now checks the local final transcript against Gemini's
words and requires a call bound to that turn. Two live trials with `gemini-3.8-live` and `gemini-3.5-flash-lite`
produced one handoff, one task-model request, one expected dummy tool proposal and reply audio each.

| Trial                                      | Voice call | Local final | Task handoff | Task result | First reply audio |
| ------------------------------------------ | ---------: | ----------: | -----------: | ----------: | ----------------: |
| Fixture text after recognition check       |       5247 |        5839 |         5841 |        7044 |              7422 |
| Recognized text after full word comparison |       5312 |        5967 |         5968 |        8966 |              9452 |

Times are milliseconds from each harness start, **not** from the end of speech. The previous five-second wait
ending in `please_repeat` became 594 and 656 ms from call to handoff. The dummy tool had no effects. These are
not whole-app success rates. The separate on-device recognizer tests passed cancellation, repeated speech and
added pauses of 150–1500 ms without leaking pipes. Those tests feed one clip, not the live detector, which splits
after 900 ms of quiet. Another 100 fake-transport stress repetitions passed. Under heavy load recognition may be
refused. None of this tests a real cabin, spoken barge-in or live Realtime GA.

## Repeat the offline portions

Use a dedicated unlocked tablet with no active calls, recording, music, Bluetooth output or projection. Select the
intended device with `adb -s SERIAL` if more than one is attached. Build `:assistant-android:assembleDebugAndroidTest`
and install `assistant-android/build/outputs/apk/androidTest/debug/assistant-android-debug-androidTest.apk` with
`adb install -r -t` (no `-g`). These two classes use a separate test UID without microphone permission:

```sh
adb shell am instrument -w -r -e class dev.quantumbagel.autobahn.assistant.android.live.DuplexStressDeviceTest dev.quantumbagel.autobahn.assistant.android.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -r -e silentPlayback true -e class dev.quantumbagel.autobahn.assistant.android.audio.DuplexRouteDeviceTest dev.quantumbagel.autobahn.assistant.android.test/androidx.test.runner.AndroidJUnitRunner
```

For `TurnTranscriberDeviceTest`, supply synthetic 16 kHz mono PCM16 saying “Please delegate this task now.
Compare the two museums.” with the pause at 1.8 s and a second of trailing silence. Put `turn-check.pcm` in the
library test package's private cache, run that class with `-e turnCheck true`, then remove the fixture. The test
requires that package to have **no** microphone permission.

To test real mic capture, install matching app and app test APKs, grant mic access in the Android
UI, then run **only** the class below. `localDuplexMic` opts in to short real captures, discarded locally. Do not run
the full app instrumentation suite on a populated tablet: other scenarios replace credentials or change saved layouts.

```sh
adb shell am instrument -w -r -e localDuplexMic true -e class dev.quantumbagel.autobahn.it.DuplexHardwareTest dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
```

## Live App windows tasks

Same SM-X730, App windows companion 1.7.0 on, Samsung Calculator and Clock plus the embeddable probe. The test
used a separate `AssistantSession` with the real task provider, editor, layout tools and display hosts, a three-app
catalog and seven allowed tools. No named screen list, personal preferences or app text was sent. Touching Clock
or Calculator was not allowed. Only the probe could receive one of the two fixture strings. Android reported the
enabled Autobahn accessibility service as crashed during instrumentation, so the runner supplied the probe-only
accessibility connection to `AssistedAppControl`. This verifies actual editing on a virtual display, **not** the
production service's ability to bind. The original screen was restored and saved layouts compared after each run;
test edits are still in revision/Undo history.

Initial failures included a probe startup timeout, an abbreviated name that prompted for clarification, and HTTP
400 after a successful first tool. An isolated Gemini request confirmed the missing `thought_signature`: 400 without,
200 when returned on the original call. After that fix all five effects were visible, but one final response hit a
rate limit. The strict rerun checked both the model outcome and observable effects, spacing turns by 15 seconds to
avoid that burst. Times exclude those pauses. These five turns started from transcripts, not audio.

| Task                                                                   | Observed                                                                                    | Requests |    Time |
| ---------------------------------------------------------------------- | ------------------------------------------------------------------------------------------- | -------: | ------: |
| Put Calculator right of the probe and type Orbit 42 without submitting | Two live displays; exact text, one write                                                    |        6 | 5.929 s |
| Swap them and widen Calculator                                         | Calculator left 602 dp, probe right 482 dp                                                  |        3 | 1.954 s |
| Add Clock below Calculator; change the probe text to Lunar 73          | Three interactive displays, 602 × 372 dp left panes, probe unchanged in position, one write |        6 | 7.029 s |
| Close Clock and show the probe fullscreen                              | Clock absent, probe fullscreen, Calculator retained                                         |        3 | 2.093 s |
| Restore the split, swap and widen the probe                            | Two live displays, probe left 661 dp, Calculator right 423 dp                               |        4 | 2.615 s |

**Separate duplex trial:** a one-off, since removed, fixture fed two synthesized requests into one Gemini Live session.
Before the Talk instruction change the first request returned speech but no call. On the rerun each turn delegated
once: place Calculator right of the probe and enlarge it, then swap windows and show the probe fullscreen. The
geometry and fullscreen state were checked on-device. Reply audio was counted, not listened to. No real mic,
third-party app controls or car projection were evaluated in this trial.

**Reproduction (billable, test tablet only):** install matching `:app` debug and androidTest APKs and the probe.
Start the companion from the installed app APK per `windows/README.md`. Use the above Samsung apps, configure
Google's task endpoint and `gemini-3.5-flash-lite`, turn on Assisted control, and leave the tablet unlocked and idle
with a saved dashboard. The test refuses more than 30 requests. Launch only this class, not the whole app suite:

```sh
adb shell am instrument -w -r -e liveWindows true -e probeRunner true -e class dev.quantumbagel.autobahn.it.S27_LiveWindowTasksTest dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
```

Omit `-e probeRunner true` to require the real Android accessibility service. Check `windows.restored=true` and all
five statuses and geometry checks; an interrupted run may need manual restoration from the checkpoint revision.

## Next experiments from the architecture review

1. **Compare turn attribution across providers.** Replay the same recorded correction on both protocols; measure
   disagreement and timeout rates separately from provider response time.
2. **Measure the audio path separately.** Record only stage durations. Investigate the near-one-second route release
   and isolate barge-in from synchronous app work on the serial dispatcher. Preserve one owner and bounded queues.
3. **Test adaptive endpointing.** The turn-taking detector waits for 900 ms of quiet and responds to fixed amplitude.
   Compare 500–600 ms with noise-floor tracking and a short spike tolerance against mid-name pauses before shipping.
4. **Avoid redundant model work.** Evaluate the existing exact-command router outside duplex and remove repeated tool
   descriptions only if the tool schema already carries them. Compare tool accuracy, actual token counts and paid
   calls per successful task. Streaming less silence might save bandwidth; it is not evidence of lower billing.
