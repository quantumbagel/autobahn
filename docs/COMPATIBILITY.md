<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Compatibility: which apps can Autobahn host?

What works for a clock, a map app, Amazon Music, Moonfin and our own test app (the probe), on the phone's own screen
(local mode) and in the picture sent to the car (projected mode). Results that were **observed** are kept apart from what
is still **desk research**. There are two sets:

- **What an ordinary app can do** (the matrices down to [Not tested for an ordinary app](#not-tested-for-an-ordinary-app)):
  observed on one Android 17 `userdebug` / `test-keys` emulator image only
  ([evidence](evidence/windows/emulator-api37-20261217/README.md)). Nothing in them is verified on hardware, and Amazon
  Music, Moonfin and a map app were not installed there.
- **What the required [App windows mode](#app-windows-mode-companion-started-with-shizuku-or-over-adb) can do:** partly
  **verified on hardware**, on one retail tablet, with those three apps.

## Verdict

- **Projected mode, third-party windows: blocked.** On the emulator, `startActivity` with `setLaunchDisplayId` onto a
  `VirtualDisplay` our app owns was refused with a `SecurityException` for Clock, for our own opted-in probe activity
  (`android:allowEmbedded="true"`), and for our own plain activity. An ordinary app cannot place any third-party app in
  Autobahn's encoded surface, so "independent, resizable, side-by-side third-party windows in the car surface" stays
  **blocked** without App windows mode.
- **What did work with no privilege** (all `emulator, not hardware`):
  - our own UI on our own virtual display, with frames in an `ImageReader` and an in-process tap;
  - a **cooperating app in its own process** rendering into a `SurfaceControlViewHost` that we parent under our own
    `SurfaceView`: real pixels, resize (480 dp to 478 dp and back), real touch routed by the framework on the phone
    screen, forwarded touch on a virtual display;
  - **system split-screen** of real apps in local mode (Android decides placement; Autobahn controls nothing afterwards);
  - media browse and search of an app that accepts us, with playback left stopped (control app only);
  - asking to bind an app widget: Android refuses until the user approves it in a system dialog, which was not tested.
- **Open for an ordinary app:** lock-screen behaviour, voice operation, Amazon Music, Moonfin, a map app, and every retail
  device. App windows mode answers some of these, [below](#app-windows-mode-companion-started-with-shizuku-or-over-adb).

## Status vocabulary

The six statuses come from [CONTRIBUTING.md](../CONTRIBUTING.md#evidence-vocabulary). Here they mean:

| Status | Meaning here |
| --- | --- |
| **verified on hardware** | Observed on a stock retail device. So far one tablet: App windows mode and the car encoder, never the ordinary-app matrices |
| **verified on bench** | Observed on bench hardware (e.g. a head unit). _None yet._ |
| **simulated** | Observed on the emulator. Always carries _emulator, not hardware_ and a link to the evidence |
| **implemented but unverified** | The experiment or platform call exists in `:labs`/`:probe` (or is plain platform behaviour Autobahn would simply use) but it has not been observed for this target |
| **blocked** | Refused, or known to need a capability an ordinary app cannot get. Names the missing capability |
| **deferred** | Not tested and not yet built, or nothing installed to test with |

A cell based only on documentation says **desk research** and cites our research notes by section: R1 (stock Android
feasibility) and R2 (window layout). These notes are not distributed.
Evidence links `[E…]` point at an experiment id inside `labs-instrumented.json` or `labs-ordinary.json`
(same experiments, run under `am instrument` and as a normal app; they agree on every outcome except the finger test).

## Observations that contradict the desk research

Where the two disagree, the observation counts.

1. **An app cannot start the first activity on a virtual display it owns.** The research (R1 §1) concluded that an
   app that owns a `VirtualDisplay` can launch its own activities, and that other apps' opted-in activities can then join.
   Observed ([E2/own-display-presence]): our own activity refused whether or not it sets `allowEmbedded`; refused after a
   `Presentation` of ours was already showing on the display (a Presentation shows fine, an activity still is not allowed);
   the same call with `setLaunchDisplayId(0)` works. The probe's opted-in activity was refused on a `PUBLIC | OWN_CONTENT_ONLY` display
   too, where not even a Presentation can be shown (`InvalidDisplayException`). The source the research read explains the refusal: on an
   untrusted display the caller must hold `ACTIVITY_EMBEDDING` or already be "present" on the display, and a Presentation window did not
   count as present, so nothing lets the first activity in. Consequence: the matrix rows that planned "cooperating app via
   `allowEmbedded` on our virtual display" are **not available** to an ordinary app on this build. The cooperating route that
   works is `SurfaceControlViewHost`. (The Android 10 source read by the research exempted the display's owner; whether Android
   10 to 12 phones still behave that way is untested.)
2. **`ALWAYS_UNLOCKED` was accepted.** R1 §1 expects `SecurityException: Requires ADD_ALWAYS_UNLOCKED_DISPLAY`. Creating a
   display with raw flag value `1<<12 | OWN_CONTENT_ONLY` returned a display with no exception ([E2e]). Either the bit does not
   mean `ALWAYS_UNLOCKED` on this build or it is dropped. We did not find out which, so this says nothing about lock behaviour.
   `TRUSTED`, `OWN_DISPLAY_GROUP`, `SECURE` and `PUBLIC` alone were refused exactly as the research said.
3. **Input injection fails differently from the harness.** R1 B3 expected a `SecurityException` from
   `Instrumentation.sendPointerSync`. From an ordinary, non-instrumented process it is exactly that:
   `Injecting input events requires the caller (or the source of the instrumentation, if any) to have the INJECT_EVENTS permission.`
   From the instrumented lab process it is an `IllegalArgumentException`: `Targeted input event injection ... was not directed at a
window owned by uid ...`. So instrumentation cannot touch another app's window either ([E2c]). `MotionEvent` has no public
   `setDisplayId`, so no public API can aim an injected event at our virtual display.
4. **The platform media-browse API has no search.** The fallback first planned ("use `android.service.media.MediaBrowserService`") cannot
   implement `search`: `MediaBrowserService` and `MediaBrowser` have no search method. Search exists only in `androidx.media`
   (`MediaBrowserServiceCompat.onSearch` / `MediaBrowserCompat.search`) and Media3. `:probe` and `:labs` therefore depend on
   `androidx.media:media:1.7.1` (already in the Gradle cache; `androidx.collection` is pinned to cached 1.6.0).
5. **`ActivityInfo.resizeMode` is not readable.** It is not in the public `ActivityInfo` API (checked against the API 37 `android.jar`), so
   the census records it as unavailable instead of using reflection.
6. **An IME did not connect to the embedded pane.** R1 §5 marked IME in a `SurfaceControlViewHost` as unverified. Observed: the
   probe's `EditText` takes view focus but gets no IME connection and no keyboard, both on our virtual display and in a pane on the
   default display ([E2d-keyboard], [E2c-scvh/direct-default-display]), while the same probe as a normal activity gets one. Tested with the
   host token passed and default window flags; other host setups were not tried.

The rest agreed with the research: no third-party app opts in to embedding (15 launcher activities, only our probe, [E1]);
`PUBLIC`, `SECURE`, `TRUSTED`, `OWN_DISPLAY_GROUP` displays are refused; binding a widget needs the user's approval ([E5]); adjacent launch is a
system split the launcher cannot control ([E4]); another app's media sessions are not readable ([E3b]).

## Local mode (the phone's own screen)

Cell = **status**: mechanism, evidence. `emulator` means _emulator, not hardware_. Experiment ids come from the task brief and are
numbered differently from the research note's E1 to E10.

| Target | Launch | Independent window | Resize | Input | Keyboard | Audio | Search | State restoration | Voice | Locked |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **Clock** (AOSP `com.android.deskclock` on the emulator; Google/OEM clocks untested) | **simulated**: `startActivity` from our activity, launcher intent; emulator [E4/clock] | **simulated**: system split from `FLAG_ACTIVITY_LAUNCH_ADJACENT`; our window 1280x530 to 635x530, Clock task `mode=multi-window` (dumpsys, observation only); Android decides; emulator [E4/clock] | **blocked**: no API; we only see our own tasks (`appTasksVisibleToUs`); needs `MANAGE_ACTIVITY_TASKS` (signature\|recents); [E4/clock], desk research R1 §4 | **implemented but unverified**: ordinary touch to a real system window; not exercised on Clock; desk research R1 §4 | **implemented but unverified**: system IME in a real window (works for the probe's activity, [E2d-keyboard] control); Clock not exercised | **implemented but unverified**: its own output; not exercised | **deferred**: Clock has no search; actions go through `AlarmClock` intents, not run here; desk research R1 §10 | **deferred**: the app's own; not exercised | **implemented but unverified**: `AlarmClock` intents are display-independent (`SET_ALARM` is a normal permission); not wired; desk research R1 §10 | **deferred**: not tested; desk research R1 §1: keyguard covers other apps' windows |
| **Map app** (none installed) | **implemented but unverified**: `geo:` VIEW resolution and launch intent exist; nothing answered: `TARGET_NOT_INSTALLED` [E1/map] | **implemented but unverified**: adjacent launch [E4] would apply; not run | **blocked**: same as Clock, desk research R1 §4 | **deferred**: nothing to test | **deferred**: nothing to test | **deferred**: nothing to test | **deferred**: `geo:0,0?q=` shows results only in the app's UI; desk research R1 §10 | **deferred** | **implemented but unverified**: navigation intents; desk research R1 §10 | **deferred** |
| **Amazon Music** (`com.amazon.mp3`, not installed) | **implemented but unverified**: `getLaunchIntentForPackage`; `TARGET_NOT_INSTALLED` [E1], [E2] | **implemented but unverified**: adjacent launch [E4] would apply; `TARGET_NOT_INSTALLED` | **blocked**: same as Clock | **deferred** | **deferred** | **deferred** | **implemented but unverified**: `MediaBrowserCompat` browse+search code exists; `TARGET_NOT_INSTALLED` [E3]. Whether Amazon accepts our caller is unknown and was not guessed | **deferred** | **deferred**: transport control of its session needs notification access, turned on in Android settings, or `MEDIA_CONTENT_CONTROL` (signature\|privileged); without either: `Missing permission to control media.` [E3b] | **deferred** |
| **Moonfin** (`org.moonfin.androidtv`, not installed) | **implemented but unverified**: as Amazon; `TARGET_NOT_INSTALLED` [E1] | **implemented but unverified**: as Amazon | **blocked**: same as Clock | **deferred** | **deferred** | **deferred** | **implemented but unverified**: its public manifest exports an `audio_service` `MediaBrowserService` (fetched 2026-12-17), so browse is plausible; `onSearch` support unknown; `TARGET_NOT_INSTALLED` [E3] | **deferred** | **deferred**: as Amazon [E3b] | **deferred** |
| **Probe** (ours) | **simulated**: explicit intent; emulator [E4/probe-plain], [E6] | **simulated**: (a) system split, probe reports 640x530 and `inMultiWindow=true` [E4/probe-plain]; (b) cooperating pane: probe process renders via `SurfaceControlViewHost` into our `SurfaceView`, separate pid [E2c-scvh/direct-default-display]. Emulator | **simulated** for the pane (we relayout it, [E2b]); **blocked** for the split: `setLaunchBounds` 600x600 asked, 634x530 got [E4/probe-plain]. Emulator | **simulated**: finger (`input tap` stand-in) over the pane; probe counter 0 to 1; our window saw 0 touch-downs, so the framework delivered it to the embedded surface [E2c-scvh/direct-default-display]. Emulator | **simulated**: as a normal activity the EditText gets IME focus, connection and keyboard (`mInputShown=true`) [E2d-keyboard control]; **blocked** inside the pane: view focus but no IME connection [E2c-scvh/direct-default-display]. Emulator | **simulated**: generated tone routed to `BUILTIN_SPEAKER` [E2d-audio]. Emulator | **simulated**: `MediaBrowserCompat` connect, browse, search; playback `STOPPED` before and after; caller recorded [E3/probe-embeddable]. Emulator | **simulated**: `recreate()` keeps the count and shows the RESTORED marker; process death not tested [E6]. Emulator | **deferred**: the assistant was not part of these runs; it has operated the probe in App windows mode (below) | **deferred**: not tested |

## Projected mode (composited into Autobahn's own encoded surface)

An `ImageReader` on an app-owned `VirtualDisplay` stands in for the encoder. A "mirror" (MediaProjection) is not an
independent window and is not counted anywhere in this table.

| Target | Launch | Independent window | Resize | Input | Keyboard | Audio | Search | State restoration | Voice | Locked |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **Clock** | **blocked**: `SecurityException: Permission Denial: starting Intent {... com.android.deskclock/.DeskClock} ... with launchDisplayId=N` on private and public displays; emulator [E2/clock/private], [E2/clock/public] | **blocked**: nothing placed, no frames; same cause | **blocked**: nothing placed | **blocked**: `INJECT_EVENTS` (signature); ordinary-process attempt throws `Injecting input events requires ... INJECT_EVENTS`; an accessibility service, which the user has to turn on in Android settings, was not tried [E2c] | **blocked**: nothing placed | **deferred**: capturing app audio needs a MediaProjection, which the user approves each session; desk research R1 §6 | **deferred**: as local mode | **blocked**: nothing placed | **implemented but unverified**: `AlarmClock` intents work with no display; desk research R1 §10 | **deferred** |
| **Map app** | **blocked**: inferred from [E2/own-display-presence]; the refusal applies to any activity, nothing to observe directly | **blocked**: same | **blocked**: same | **blocked**: `INJECT_EVENTS` [E2c] | **blocked**: same | **deferred** | **deferred** | **blocked**: same | **implemented but unverified**: navigation intents run on the phone display; desk research R1 §10 | **deferred** |
| **Amazon Music** | **blocked**: inferred from [E2/own-display-presence]; app not installed, `TARGET_NOT_INSTALLED` [E2/amazon-music/private] | **blocked**: same | **blocked**: same | **blocked**: `INJECT_EVENTS` [E2c] | **blocked**: same | **deferred**: MediaProjection audio capture, which the user approves each session | **implemented but unverified**: browse/search is display-independent, so the local result applies [E3] | **blocked**: same | **deferred** | **deferred** |
| **Moonfin** | **blocked**: inferred as for Amazon; Moonfin's public manifest also sets neither `allowEmbedded` nor `allowUntrustedActivityEmbedding` on `MainActivity` | **blocked**: same | **blocked**: same | **blocked**: `INJECT_EVENTS` [E2c] | **blocked**: same | **deferred** | **implemented but unverified**: as Amazon [E3] | **blocked**: same | **deferred** | **deferred** |
| **Probe** (ours) | Activity: **blocked**, even with `allowEmbedded="true"` and a `Presentation` showing first [E2/probe-embeddable/private], [E2/own-display-presence]. Cooperating pane: **simulated**, we bind the probe's `EmbedService` and show its `SurfaceControlViewHost` content in a Presentation of ours [E2c-scvh/forwarded-virtual-display]. Emulator | **simulated**: probe pixels (separate pid) reached our `ImageReader`, 7 non-uniform frames before the tap [E2c-scvh/forwarded-virtual-display]. Emulator | **simulated**: virtual display 1280x720 to 1280x717 at 240 dpi; the probe reports 480.0 dp then 478.0 dp then 480.0 dp [E2b]. Emulator | **simulated**: we forward the car touch over the probe's Messenger; counter 0 to 1 at (640, 327), frame changed [E2c-scvh/forwarded-virtual-display]. Injection by anyone else: **blocked** [E2c]. Emulator | **blocked**: view focus but `imeActive=false`, `imeVisible=false`, `mInputShown=false`, while the same probe on the default display connects [E2d-keyboard]. Fallback (Autobahn draws the keyboard, commits text over IPC) is **deferred** | **simulated**: tone goes to the phone's `BUILTIN_SPEAKER`, the same route as on the default display, so it is **not** in the encoded stream; putting it there needs MediaProjection capture or PCM over IPC [E2d-audio]. Emulator | **simulated**: browse and search are display-independent [E3/probe-embeddable]. Emulator | **deferred**: activity recreation was only observed on the default display [E6]; the pane keeps its state in the probe's memory and was not exercised | **deferred** | **deferred**: not tested |

## Blocked cells: exact missing capability and minimal reproduction

Experiment ids are in `labs-instrumented.json` (and `labs-ordinary.json`). Run them from `:labs` (`ExperimentSuite`).

| What is blocked | Missing capability (protection level) | Minimal reproduction and exact observed text |
| --- | --- | --- |
| Any activity, third-party or our own, on an app-owned virtual display (projected launch, independent window, resize) | `INTERNAL_SYSTEM_WINDOW` (signature\|module\|recents) lets a caller launch anything anywhere. Otherwise the target needs `android:allowEmbedded="true"` **and** the caller needs `ACTIVITY_EMBEDDING` (signature\|privileged) or an activity already on the display, which an ordinary app cannot get (source read in R1 §1) | `E2/clock/private`: `SecurityException: Permission Denial: starting Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] ... cmp=com.android.deskclock/.DeskClock } from ProcessRecord{...} (pid=..., uid=...) with launchDisplayId=N`. Controls: `E2/own-display-presence` (own activities refused; `control-default-display` succeeds) and `E2/probe-embeddable/private` |
| Touch or keys into another app's window | `INJECT_EVENTS` (signature). No public API addresses another display (`MotionEvent` has no public `setDisplayId`) | `E2c/ordinary-process-sendPointerSync`: `SecurityException: Injecting input events requires the caller (or the source of the instrumentation, if any) to have the INJECT_EVENTS permission.` Accessibility `dispatchGesture` needs a service the user turns on in Android settings (`E2c/accessibility`, not attempted) |
| Trusted, always-unlocked, mirror or secure virtual displays | `ADD_TRUSTED_DISPLAY` (signature\|role), `CAPTURE_VIDEO_OUTPUT` (signature) or `ADD_MIRROR_DISPLAY` (internal\|role), `CAPTURE_SECURE_VIDEO_OUTPUT` | `E2e`: `Requires ADD_TRUSTED_DISPLAY permission to create a trusted virtual display.`; `Requires ADD_MIRROR_DISPLAY, CAPTURE_VIDEO_OUTPUT or CAPTURE_SECURE_VIDEO_OUTPUT permission, or an appropriate MediaProjection token ...`; `Requires CAPTURE_SECURE_VIDEO_OUTPUT or an appropriate MediaProjection token to create a secure virtual display.` (`1<<12` was accepted, see contradiction 2) |
| Resizing or placing another app's task in local mode | `MANAGE_ACTIVITY_TASKS` (signature\|recents), desk research R1 §4 | `E4/probe-plain`, `E4/clock`: system split happened, `appTasksVisibleToUs` lists only our task, `setLaunchBounds` (600x600) ignored (634x530 observed) |
| Keyboard in a cooperating pane on our display | Controlling display IME policy and focus needs `INTERNAL_SYSTEM_WINDOW` / `MANAGE_ACTIVITY_TASKS` (desk research R1 §1, R2 §8e); the observation itself is that no IME connection is made | `E2d-keyboard` (`virtualDisplayScvh.imeActive = false`), `E2c-scvh/direct-default-display` (`embeddedKeyboard.imeActive = false`) |
| Another app's media sessions | `MEDIA_CONTENT_CONTROL` (signature\|privileged), or a notification listener the user has allowed in Android settings | `E3b`: `SecurityException: Missing permission to control media.` |
| Virtual-device streaming, automotive-projection privileges | Roles `SYSTEM_AUTOMOTIVE_PROJECTION`, `COMPANION_DEVICE_APP_STREAMING` (`systemOnly`; desk research R1 §2) | `E7`: each role is available on the device and `heldByThisApp = false`. No request was started |

Still unknown: whether Amazon Music's browse service accepts our caller (needs the app installed).

## What an Autobahn pane can be

1. **Autobahn's own tiles**, drawn by Autobahn on its own surface (a `Presentation` on our own virtual display for the car). Observed: frames
   in the encoder stand-in and an in-process tap incrementing our counter [E2a]. Label: the tile's own name, e.g. "Autobahn Clock".
2. **Third-party app widgets, once the user approves them in Android's dialog.** `bindAppWidgetIdIfAllowed` returned `false` for the
   stock clock widget, and `ACTION_APPWIDGET_BIND` resolves to that dialog, the system's `AllowBindAppWidgetActivity` [E5]. Rendering into the encoder and tapping
   were not tested. Label: "Widget from <app>".
3. **Cooperating apps** that render through `SurfaceControlViewHost` and accept input from Autobahn (the probe is the working example):
   own process, own rendering, real pixels, resize, touch (framework-routed on the phone, forwarded on the car surface). Not usable for
   keyboard as built. Label: "Partner app".
4. **System split-screen in local mode**, controlled by Android. `FLAG_ACTIVITY_LAUNCH_ADJACENT` made Clock and the probe real, independent
   windows beside Autobahn [E4]; afterwards Autobahn can neither read nor change their bounds. Label: "System window: arranged by Android".
5. **A phone mirror**, labelled as a mirror and never counted as an independent app. Not tested here (the user has to approve
   MediaProjection each session; it stops when the phone locks, desk research R1 §6).
6. **Shortcuts**, labelled as shortcuts. They open the real app on the phone display and nothing more.

Autobahn can also **browse and search media apps as data**, without hosting their UI, if the app accepts it. The control case
did; the real apps are untested.

## What would unblock each blocked cell

- **Third-party windows on our virtual display.** Needs platform or vendor cooperation: one of `INTERNAL_SYSTEM_WINDOW`, `ACTIVITY_EMBEDDING`,
  a `systemOnly` projection/streaming role, or a trusted display. Android's own app granting those to itself is how Android Auto does it
  (R1 §11); a car certificate does not give Autobahn any of them. The only routes are a vendor partnership or a system-image build, and
  neither is a supported install.
- **Target opt-in, where the target can change.** On this build `allowEmbedded` alone is not enough (the caller also needs presence), so the
  realistic opt-in is a cooperating renderer: the target ships a `SurfaceControlViewHost` provider like the probe's `EmbedService`.
  - **Open source, could take an upstream change:** Moonfin (GPL-3.0, Flutter; its UI is a Flutter view, so the work is real), Organic Maps
    (Apache-2.0, already has a `CarAppService`; templates are a native re-rendering, not its window), AOSP DeskClock (Apache-2.0; OEM and Google clocks are separate, closed builds).
  - **Closed, vendor cooperation only:** Amazon Music, Google Maps, Google Clock.
- **Local mode embedding.** Activity Embedding (`knownActivityEmbeddingCerts` / `allowUntrustedActivityEmbedding`) is a target opt-in too, and the
  `ASSISTANT`-role "embed any app" route (R1 §3) would need the user to make Autobahn their assistant. Neither was run. The assistant role
  exists on the device and is not held (`E7`).
- **Input into a hosted app.** Only the cooperating route (the app accepts events over its own interface) or an accessibility service the
  user turns on in Android settings (Play policy limits autonomous use, R1 §7). Autobahn reads the window's display with `getWindowsOnAllDisplays()` (Android 11);
  the emulator reported it in App windows mode ([S26](evidence/app/emulator-api37-20261224/README.md)), a phone is **unverified**, and
  the assistant says so where it does not.
- **Keyboard.** Autobahn could draw a keyboard and commit text over IPC to a cooperating app. Not built (`CarKeyboard` types
  only into Autobahn's own fields).
- **Other apps' media sessions.** The user has to allow notification access in Android settings. On the emulator Autobahn then paused and
  resumed Fossify Music Player; the player ignored the session's own pause and obeyed media keys
  ([2026-12-26](evidence/assistant-emulator-2026-12-26.md)). Amazon Music and Moonfin are untested.

## Not yet tested on a real phone

**Everything above**, for an ordinary app. Repeat on at least two stock retail phone families (for example one Pixel-class and one other-OEM skin) and on Android 10, 13,
15 and 16 or later where available, with the real targets installed: a clock, Google Maps or Organic Maps, Amazon Music, Moonfin
(`org.moonfin.androidtv`).

Highest value first:

1. `E2/own-display-presence` and `E2/clock/*`: does the "first window is refused" result hold on retail builds, and on Android 10 to 12?
2. `E2c-scvh/direct-default-display`: a real finger on a real touchscreen over the cooperating pane; then keyboard in the pane.
3. `E3/amazon-music`, `E3/moonfin`: does the real app accept our `MediaBrowser`, and does `search` return results with playback left alone?
4. `E4/*` for each installed target on phone and tablet: does the system split, and how does the device vendor treat `FLAG_ACTIVITY_LAUNCH_ADJACENT`?
5. `E5`: Android's widget approval dialog and what the bound widget does when tapped.
6. Lock-screen behaviour of everything (not tested even on the emulator), voice operation, process-death restoration.

**How.** `:labs` is not part of the app. Its test package holds `LabsRunnerActivity`, which runs the suite as a normal app but
has no launcher icon, so starting it takes `adb`:

1. Build and install `:probe` and the `:labs` test APK ([Reproducing](#reproducing)), both from the same checkout: the probe's
   control permission is `signature` level, so they need the same key. Install the real target apps from their store.
2. Unlock the phone and run
   `adb shell am start -n dev.quantumbagel.autobahn.labs.test/dev.quantumbagel.autobahn.labs.LabsRunnerActivity`. Leave it alone
   for about two minutes, and tap the large blue counter panel once when it fills the screen.
3. Pull `labs-ordinary.json` from that package's external files directory (`files/labs/`). Keep it with the Android version,
   build fingerprint and device model. It counts as `verified on hardware` only for that phone and OS build.

## Not tested for an ordinary app

Lock-screen and screen-off behaviour; voice operation; process-death restoration; Amazon Music, Moonfin and any map app (not installed);
MediaProjection mirror and audio capture; accessibility; Activity Embedding with `WindowManager`; Car App Library hosting (no `CarAppService` on the
image, `carAppServicePackages = none` in [E1]); Companion Device Manager association; `prepareFromSearch`; widget rendering in the encoder; reboot behaviour.

## Car link

This section covers Autobahn's own picture reaching a car screen, not hosting other apps. A car certificate and key do not
lift any blocked cell above: they authenticate Autobahn to a head unit and grant no Android system privilege.

| Status | What |
| --- | --- |
| **verified on hardware** | The encoder and frame pacing only: a Galaxy Tab S11 made 1080p Baseline pictures at 30 and 60 fps for a **simulated** receiver ([2026-12-20](evidence/car-link/tab-s11-api37-20261220-pacing/README.md)). The dashboard with Amazon Music, Moonfin or Maps in it was also acknowledged by simulated receivers on that tablet. No phone and no car has run the car link. |
| **verified on bench** | Nothing. No physical head unit or desk bench has been used. (The "bench" in `:car` is a software harness.) |
| **simulated** | **Emulator (API 37, `userdebug`), simulated head unit over an in-memory link, not hardware.** Latest run, [2026-12-24](evidence/app/emulator-api37-20261224/README.md): `:car` 26 of 31 passed, 5 skipped by design; `:app` 54 of 55, 1 skipped by design. They cover a receiver tap that changes the decoded picture, corner and margin taps, keys, reply and microphone audio, sensors and the loss of their channel, liveness, detach at every stage, the Keystore vault, screen off and on, the real dashboard in the encoded picture and a layout per car. Startup timing is below. Also the JVM tests of `:link`, `:headunit-sim`, `:car` and `:app`, with hostile-peer streams against the link's caps. |
| **implemented but unverified** | Manual wireless projection (no wireless hardware tests). The USB accessory path: the emulator has no USB accessory support and the service path has no instrumented test. Also a secure PIN lock, OEM power and task management, encoders other than that tablet's, API 29 to 36 behavior, a car that keeps a Park reading when it reports its gear only on change (rests on our notes about one car, not a recorded run; whether that car sends speed or driving status, which the hold now needs, is unrecorded; see [`vehicle/README.md`](../vehicle/README.md)), and every real head-unit behavior listed as uncertain in [`link/PROVENANCE.md`](../link/PROVENANCE.md). |
| **blocked** | Connecting to a production head unit needs a projection certificate and key it accepts. This repository doesn't include a pair. |
| **deferred** | The timing run and the 100-cycle endurance run on a device and a real head unit, automatic and locked wireless startup. |

**Manual wireless.** With the car parked and phone unlocked, select a paired car. Bluetooth RFCOMM carries WPP setup;
Autobahn requests the car's local WPA2 Wi-Fi and opens TCP on that network for the existing session.
Only one session can run. If you plug in a cable during wireless, Autobahn offers to switch and waits for you to choose.
[Parked 2026 Accord check](../car/README.md#parked-2026-accord-wireless-check) (not run).

The head unit is not authenticated to the phone (`PeerCertificatePolicy.ACCEPT_ANY`): every reading and touch the car
link delivers comes from an unauthenticated peer, even with Bluetooth pairing and WPA2. The link bounds what such a peer can
make it hold ([car-link hardening](evidence/car-link/emulator-api37-20261219-hardening/README.md)).

Startup timing, 30 cold and 30 warm sessions per configuration, 2026-12-19
([evidence](evidence/car-link/emulator-api37-20261219-endurance/README.md)). **Label: emulator (API 37, userdebug),
simulated head unit, in-memory link, test composable (not the real dashboard). It says nothing about a real head unit,
a car, a phone, USB or wireless.** "Cold" is the only session of a freshly started test process; "warm" is 30 sessions in one
process after a discarded warm-up. Milliseconds from the head unit's version request (VR), median / p95; 0 failures in
240 sessions.

| Profile | Startup | Kind | VR → first acknowledged picture | VR → first working tap | Slowest tap |
| --- | --- | --- | --- | --- | --- |
| wide | serial | cold | 409 / 531 | 468 / 594 | 817 |
| wide | serial | warm | 138 / 153 | 198 / 211 | 216 |
| wide | concurrent | cold | 321 / 350 | 379 / 410 | 468 |
| wide | concurrent | warm | 122 / 142 | 181 / 205 | 208 |
| compact | serial | cold | 327 / 379 | 385 / 435 | 442 |
| compact | serial | warm | 116 / 152 | 172 / 205 | 255 |
| compact | concurrent | cold | 304 / 373 | 362 / 443 | 445 |
| compact | concurrent | warm | 110 / 134 | 168 / 192 | 198 |

Under this label only, the [targets](../DECISIONS.md#performance-and-evidence) (p95 under 3 s cold and 1.5 s warm from VR to usable Home) were met in all
eight groups. None of this predicts a real head unit: real USB, a real car's TLS and discovery timing, a hardware encoder
and the real dashboard are all absent. The earlier 10 + 10 session figures (2026-12-18) are superseded by this run. The
earlier project's 5.34 s and 1.34 s first-frame figures came from a desktop acting as the receiver, so they are context and
not a baseline.

Evidence: [`docs/evidence/car-link/emulator-api37-20261218/`](evidence/car-link/emulator-api37-20261218/README.md) (device,
exact commands, raw output, `car-timing.json`, `car-screen-off.json`);
[`…-20261219-fixes/`](evidence/car-link/emulator-api37-20261219-fixes/README.md) (the reconnect leak and the 22-test run);
[`…-20261219-endurance/`](evidence/car-link/emulator-api37-20261219-endurance/README.md) (the timing run);
[`…-20261219-hardening/`](evidence/car-link/emulator-api37-20261219-hardening/README.md) (untrusted-peer caps, sensor
channel, USB trampoline); the app driving the car session:
[`app/…20261219`](evidence/app/emulator-api37-20261219/README.md),
[`…-b`](evidence/app/emulator-api37-20261219-b/README.md), [`…-c`](evidence/app/emulator-api37-20261219-c/README.md).
Module details and the first real-phone and parked-car test lists: [`car/README.md`](../car/README.md).

## App windows mode (companion started with Shizuku or over adb)

[App windows is required](../DECISIONS.md#app-windows). The matrices above still describe what an ordinary app can do; this
mode goes further because you start a companion from Autobahn's own APK. There are two ways to start it, and you have to do
it again after every reboot and update:

- **On the phone, with Shizuku:** install and start it, allow Autobahn in Shizuku's dialog, then tap **Turn on**.
- **From a computer:** turn on USB debugging and run one `adb shell ... app_process ...` command.

The companion runs as the adb shell user (uid 2000). It gives each pane a trusted virtual display, starts the app on it,
forwards touch and keeps the keyboard in the pane ([`windows/README.md`](../windows/README.md)). Both ways have started it:
the computer route on the emulator, and Shizuku 13.6.0 (already allowed, shell user) once on the tablet.

**Where the cells come from.**

- **[T]** One retail tablet, Samsung Galaxy Tab S11 (SM-X730, Android 17), 2026-12-20: 31 of 45 cases completed, 12 were skipped
  and 2 failed (the new processes under State restoration). No tap, Back or text was sent to a third-party app and no playback was
  started, so **launching and resizing are verified, using the apps is not**. Each app also went to two **simulated** receivers
  and back with the same display and process.
- **[L]** The same tablet, 2026-12-25: Gemini arranged Samsung Calculator and Clock beside the probe from text requests and typed
  into the probe. The test supplied the accessibility connection, because Android reported Autobahn's service as crashed.
- **[W]** The Android 17 `userdebug` emulator, 2026-12-19, companion started by plain `adb shell`: AOSP Clock and the probe. The
  latest emulator run ([2026-12-24](evidence/app/emulator-api37-20261224/README.md)) passed 49 of 52, with 2 skipped and one
  unexplained lost tap; its S26 had the real accessibility service type into the probe's window.

Phones, other manufacturers and Android 12 to 16 are untested. Android 10 and 11 are reported as not supported, so
Autobahn installs there but cannot get past App windows setup.

| Target | Launch | Independent window | Resize | Input | Keyboard | Audio | Search | State restoration | Voice | Locked |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **Clock** (AOSP `com.android.deskclock`) | **simulated**: launcher activity started on the pane's trusted display; `com.android.deskclock/.DeskClock` reported on top; emulator [W] | **simulated**: one virtual display per pane, beside the probe; a tap in Clock's pane did not reach the probe; 20 open/close cycles left no display or task; emulator [W] | **implemented but unverified**: `VirtualDisplay.resize` as for the probe; Clock's own reaction to a new size was not checked | **simulated**: a forwarded tap changed Clock's picture (it opened Clock's notification settings; the pane then reported another app on top, and Back returned to Clock); emulator [W] | **implemented but unverified**: keyboard policy local on every pane display; no Clock text field was exercised | **deferred**: no alarm or timer sound was played | **deferred**: Clock has no search | **deferred**: not exercised | **simulated**: placed beside the probe by one typed sentence, scripted model (S26); Samsung's Clock was placed by a live model on the tablet [L] | **deferred**: not tested; the probe stops while locked |
| **Map app** (Google Maps) | **verified on hardware**: 3 of 3, first frame after a median 240 ms [T] | **verified on hardware**: a display of its own beside the probe and beside each of the other two, in both orders [T] | **verified on hardware**: 480 × 480, 480 × 478, 400 × 360 dp and back, and full screen, in the same process [T] | **implemented but unverified**: no tap or Back was sent [T] | **implemented but unverified**: a focus request was accepted, nothing was typed [T] | **deferred**: no playback was started [T] | **deferred**: not exercised in a window | **verified on hardware**: runs again after closing or recreating its host, but in a new process; what the user sees was not compared [T] | **implemented but unverified**: the assistant's app control has only typed into the probe | **deferred**: not tested; the probe stops while locked |
| **Amazon Music** (`com.amazon.mp3`) | **verified on hardware**: 3 of 3, first frame after a median 289 ms [T] | **verified on hardware**: a display of its own beside the probe and beside each of the other two, in both orders [T] | **verified on hardware**: 480 × 480, 480 × 478, 400 × 360 dp and back, and full screen, in the same process [T] | **implemented but unverified**: no tap or Back was sent [T] | **implemented but unverified**: a focus request was accepted, nothing was typed [T] | **deferred**: no playback was started [T] | **deferred**: not exercised in a window | **verified on hardware**: same process after closing, reopening and recreating its host; what the user sees was not compared [T] | **implemented but unverified**: the assistant's app control has only typed into the probe | **deferred**: not tested; the probe stops while locked |
| **Moonfin** (`org.moonfin.androidtv`) | **verified on hardware**: 3 of 3, first frame after a median 445 ms [T] | **verified on hardware**: a display of its own beside the probe and beside each of the other two, in both orders [T] | **verified on hardware**: 480 × 480, 480 × 478, 400 × 360 dp and back, and full screen, in the same process [T] | **implemented but unverified**: no tap or Back was sent [T] | **implemented but unverified**: a focus request was accepted, nothing was typed [T] | **deferred**: no playback was started [T] | **deferred**: not exercised in a window | **verified on hardware**: runs again after closing or recreating its host, but in a new process; what the user sees was not compared [T] | **implemented but unverified**: the assistant's app control has only typed into the probe | **deferred**: not tested; the probe stops while locked |
| **Probe** (ours) | **simulated**: named components `EmbeddableActivity` and `PlainActivity`; emulator [W] | **simulated**: beside Clock; kept running when Clock's pane closed; its task moved into another pane (after a 1 px relayout the companion does, see below); emulator [W] | **simulated**: 480 dp to 478 dp reported as 480.0 x 478.18 dp, counter kept; 600x560 at 160 dpi inside a `Presentation`; emulator [W] | **simulated**: one tap, one increment, at the exact pixel (center and four corners); a touch in the car display's coordinates reached it through a `Presentation` on our own `VirtualDisplay`, whose `ImageReader` held the probe's pixels; emulator [W] | **simulated**: a tap on its text field opened the keyboard on the pane's display; typed text arrived (key events into that display stand in for key taps); Back closed the keyboard; emulator [W] | **simulated**: its tone was routed to `BUILTIN_SPEAKER`, the phone's output, not Autobahn's (observation only); emulator [W] | **deferred**: not part of this mode | **deferred**: its activity was not recreated by the resizes; process death not tested | **verified on hardware** for typing into it from text requests to a live model, with the test's own accessibility connection [L]; the real service only on the emulator (S26) | **simulated**: it stops drawing and taking input while the phone is locked, on the phone and on a stand-in car display ([lock screen](evidence/windows/emulator-api37-20261219-hardening/README.md)). Screen off: `Suspended`, and interactive again within 1 s of screen on [W] |

Observed limits on this build (emulator only): right after `moveRootTaskToDisplay` the input dispatcher still listed
the moved windows on the old display and dropped touches (`No new touched window ... in display N`) until the app laid
out again. Since companion 1.4.0 it resizes the target display by 1 px and back only when the moved app is still listed on
the old display or that cannot be told. `FLAG_SECURE` windows were not tested (the
shell user does not hold `CAPTURE_SECURE_VIDEO_OUTPUT`, so they are expected to show black). Since companion 1.5.0 Autobahn
reads that flag and says "This app can't be shown in a window" with Open on phone (simulated: JVM tests with synthetic
dump text). Next: touch, keyboard, audio, Back, the lock screen and a secure app in the three real apps on the tablet, then
the same on a retail phone ([next checks](../STATUS.md#next-checks)).

[T]: evidence/windows/tab-s11-api37-20261220/README.md
[L]: evidence/assistant-tablet-2026-12-25.md#live-app-windows-tasks
[W]: evidence/windows/emulator-api37-20261219-app-windows/README.md

## Reproducing

```sh
./gradlew --offline :probe:assembleDebug :labs:assembleDebugAndroidTest
adb install probe/build/outputs/apk/debug/probe-debug.apk
adb install -t labs/build/outputs/apk/androidTest/debug/labs-debug-androidTest.apk
adb shell am instrument -w dev.quantumbagel.autobahn.labs.test/androidx.test.runner.AndroidJUnitRunner
```

Full commands, the harness's use of adb and the shell, and the device description are in the
[evidence README](evidence/windows/emulator-api37-20261217/README.md). `python3 docs/evidence/windows/summarize.py <result.json>` prints one line per experiment.

[E1]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2/own-display-presence]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2/clock/private]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2/clock/public]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2/probe-embeddable/private]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2/amazon-music/private]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2a]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2b]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2c]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2c-scvh/direct-default-display]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2c-scvh/forwarded-virtual-display]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2d-keyboard]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2d-audio]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E2e]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E3]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E3/probe-embeddable]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E3b]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E4]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E4/clock]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E4/probe-plain]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E5]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E6]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
[E1/map]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
