<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Talk: Android 17 emulator checks, 2026-12-26

These checks cover execution and reporting separately. **No live model, audio recognition, Gemini speech, account, or car was used.** The tablet was disconnected. The results don't add up to a voice success percentage.

## Baseline to retest

From nine turns displayed in Talk on the SM-X730 before the changes. This is a summary, not an audio recording or independent observation of app state. You don't need the original address, playlist name or account data to retest.

| Goal | Original evidence | What would count as success |
| --- | --- | --- |
| Open a specific in-game screen | Inspection found zero controls; no action observed | Requested screen visible |
| Open a named playlist | Typing rejected; voice reported app placement only | Correct playlist visible, not just a search box |
| Visit a site in Chrome | Only app lookup and placement recorded; voice claimed navigation | Correct site loaded, not just text in a field |
| Describe the dashboard | Task described two panes; voice transcript incomplete | Spoken description matches visible panes and positions |
| Put navigation beside music | Maps handoff on phone; turn stopped | Requested display, placement and destination observed |
| Correct the display | Places lookup unavailable | Existing destination preserved; correct display used |
| Answer a current sports question | Search unavailable; voice claimed active work | Correct answer verified against a current source |
| Follow up on the search | Voice still claimed pending work | Accurate status with no invented pending task |
| Resume music | Voice refusal; no independent playback observation | Requested player actually playing |

When retesting, score goal completion and truthful reporting separately. Note unavailable dependencies, interruptions, missing observations and false claims separately too; an honest failure still isn't goal completion. For a live trial, also record the spoken response, elapsed time and model usage, not just a tool status.

## Observations on `autobahn-talk-test`

ARM64 AOSP API 37, 1280 × 800. Separate user data, no Play Store. Debug app, test APK and probe. Third-party APKs from [Brave 1.101.68](https://github.com/brave/brave-browser/releases/tag/v1.101.68) (`Bravearm64Universal.apk`) and [Fossify Music Player 1.8.6](https://github.com/FossifyOrg/Music-Player/releases/tag/1.8.6) (`musicplayer-19-foss-release.apk`); checked against the published SHA-256 digests and `apksigner verify`.

- **Brave, reporting:** a loopback test double places Brave, then falsely claims the page loaded. The emulator showed an interactive browser pane and the tool log contained only `layout_place`. Before the fix: `COMPLETED` with the false claim. After: `PARTIAL` and an unverified-page explanation. The test does **not** try to load a website. The guard covers explicit English web destinations with only placement evidence, not arbitrary goals or browser contents.
- **Fossify, execution:** started a silent WAV in the real player. `transportControls.pause()` reached Android but `dumpsys media_session` continued to report `PLAYING` for ten seconds. Targeted media keys worked. After switching plain play/pause to explicit keys on the selected session, the local Talk commands `pause` and `resume` produced `PAUSED` then `PLAYING`, with both results verified and zero model calls. Android media access was removed afterward. This does not test library search, named playlists or Amazon Music.
- **Setup and probe:** the first-launch check failed when run after layout edits; it passed on clean data. Clock placement and probe typing passed on a cold boot after setup. Accessibility service binding timed out in other runs; that path is intermittent. Neither of the above new checks needs the accessibility service.
- **Speech timing:** `LiveConversationTest` uses synthetic events to check that a reply begun during a running task is discarded through its turn boundary. This does not validate audio from a live provider, duplex mode, or the truth of prose generated after a result.

## Repeat on a disposable emulator only

These opt-in tests replace assistant settings and reset the layout. Never use a populated device. Build `:app:assembleDebug :app:assembleDebugAndroidTest :probe:assembleDebug`, install all three APKs and the two apps above, and complete first launch on **This device**. Target only the test emulator with `adb -s SERIAL`. Start the [App windows companion](../../windows/README.md#from-a-computer) for the browser test.

```sh
adb -s SERIAL shell am instrument -w -r -e browserEvidence true -e class dev.quantumbagel.autobahn.it.S26_OperateInAWindowTest#browserPlacementDoesNotProveNavigation dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
```

For the player test, use an otherwise empty media library. Grant Fossify audio access and start a locally generated silent PCM WAV (three minutes, mono, 16 kHz, 16-bit) in Fossify. Make sure it is actually playing, not just open. Start with no notification access for Autobahn: the test turns the media listener on and revokes it in cleanup. If a run is interrupted, check that no listener grant is left behind.

```sh
adb -s SERIAL shell am instrument -w -r -e playerEvidence true -e class dev.quantumbagel.autobahn.it.S26_OperateInAWindowTest#localTransportChangesTheRealPlayer dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
```

Look for `OK (1 test)` and test status `0` for each method. The instrumentation process exit code alone did not distinguish failure from success.
