<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:assistant-android`: Android ports, Talk and settings for `:assistant`

**Only part of this has run on a device.** The [Samsung tablet checks](../docs/evidence/assistant-tablet-2026-12-25.md)
cover phone audio, Keystore and Google provider results. Anything marked unverified below still needs hardware checks.

This is an Android library, package `dev.quantumbagel.autobahn.assistant.android`. It depends on `:assistant` (and
through it `:core` and `:vehicle`), AndroidX activity/core/lifecycle, Compose Material 3, `androidx.media` and OkHttp, and never
on `:app`, `:car`, `:link` or `:labs`. To check it:

```sh
./gradlew --offline :assistant-android:testDebugUnitTest :assistant-android:lintDebug :assistant-android:assembleDebug :assistant-android:assembleRelease
```

## Two-model Talk (opt in)

1. **Set up the task provider.** In **Settings → Assistant**, choose the service and paste its key. **Get a key** opens
   the service's own key page where there is one. **Save, test and turn on** (`SettingsIntent.Connect`) stores both,
   sends one short request and turns the assistant on only if that passes. The tests go to the chosen service, not to
   Gemini Live. Charges can apply.

   Model and address are under Advanced. The suggested model IDs are offline and editable, not looked up from your
   account. A key belongs to the address it was entered for: if you switch service, the old key is removed before the
   address changes, and you have to enter a new one.

   New setups suggest **Claude Sonnet (Example)**: `claude-sonnet-5-6` at
   `https://llm.example.com/v1/chat/completions`. To switch from Flash Lite, open **Provider and key**, select that
   service, enter a Example API key and choose **Save and test**. This replaces the old task key; the Gemini Live voice
   and its separate key stay in place. After saving, test tool calling under Advanced. To run the opt-in, billable
   `S27_LiveWindowTasksTest` with this endpoint and model, add `-e example true` to the [tablet test
   command](../docs/evidence/assistant-tablet-2026-12-25.md#live-app-windows-tasks).

   A failed test stays on the main page and on **Provider and key** until a test passes or the setup changes. It is kept
   in memory only. An assistant that is on can be turned off whatever is wrong with its setup.

2. **Choose a voice.** **Voice → How Talk listens** has three modes: Android speech (the default, no Live key), Gemini
   Live and [duplex Talk](#duplex-talk-experimental-off-by-default). Choosing one only shows its settings, and the page
   says which mode Talk still uses. **Use Android speech** or **Use Gemini Live** switches (`SettingsIntent.UseVoice`),
   as one change that also turns duplex off. Switching ends an open voice conversation.

   For Gemini Live, save a separate Google Gemini API key, then press **Use Gemini Live**; saving the key alone doesn't
   switch. The suggested model, under **Model and voice**, is `gemini-3.8-live`; use an audio model that supports
   BidiGenerateContent and manual activity detection. Talk switches to Android speech only when Gemini can't be reached
   at all, for a minute, and the surface says so (see [Lost signal](#lost-signal)).

3. **Talk.** Turn on Assistant, press Talk and wait for Listening. Google receives the microphone audio; the task
   provider receives typed turns and delegated requests. Simple playback controls, fullscreen/restore and exact-ID app
   placement can run directly through the existing gated tools. For app operation, research and compound requests, Talk
   is told to call `delegate_task` once, even for unfamiliar window names. The session sends the agent the recognized
   utterance, not a generated action plan. App permissions, confirmation, driving checks and virtual-display limits
   still apply. See the [tablet App windows
   checks](../docs/evidence/assistant-tablet-2026-12-25.md#live-app-windows-tasks).

4. **What Gemini hears back.** The agent's reply stays in Talk. Gemini gets the status and one sentence per action, so
   it can say what worked and what didn't. `:assistant`'s `PlainResults` builds those sentences from the tool, the
   status and counts, never from a result's own text, so they name no app, place, page or layout. For a layout
   description, Gemini gets the number of visible windows, and their labels only with name sharing on. While a question
   waits, a model with non-blocking calls is told what kind of question it is (`willContinue`).

   **Share names and answers with Gemini** is off by default. It sends the sentences as the user sees them, plus up to
   800 characters of the final answer of a completed, verified search-only task. That can contain personal information.
   What an app showed and the agent's transcript are never sent.

5. **Interrupt or stop.** Press Talk to interrupt a reply. With a non-blocking model, you can also talk while a task
   runs or ask to cancel it. Use Stop when you need a reliable cancel: it works locally and doesn't depend on a second
   model call. Answer a waiting question on screen, or press Talk and say yes or no. That speech streams to Google like
   any other, but Autobahn matches the transcript itself, plays nothing Gemini says to it and accepts no call from it.

   Live takes turns; it doesn't listen while it speaks. Automatic follow-ups are off by default. When on, they start
   only after playout, while Talk is still visible. Silence, loss of focus, a connection that stays lost, a change of
   route or settings, hiding Talk and a five-minute limit can all end the session. Closing Live discards its remote
   session locally; the task conversation stays until End or a provider change.

`live/LiveConversation.kt` owns the socket and audio jobs on the assistant dispatcher. `audio/LivePcm.kt` uses 16 kHz
mono capture and 24 kHz mono replies. The car route uses the projection seam and never substitutes the phone's
microphone. `live/GeminiSocket.kt` uses a fixed Google WSS endpoint with a header-only key. Asynchronous tool support
depends on the selected model. You can build and run the JVM fixtures without a provider request.

**Tests:** `TwoModelRuntimeTest`, `LiveConversationTest`, `LiveSessionTest` and the Gemini/PCM tests use synthetic
audio, fake transports and fixture providers. The tablet checks above are the only live test, and a limited one.
Billing, road noise, real spoken interruptions and third-party app success remain unverified.

### Lost signal

- **A dropped connection, or Google's `goAway`, doesn't end the conversation.** A new connection resumes it with the
  last handle Google gave (`sessionResumption`, kept in memory only). It tries at once, then every 1 to 8 seconds for 45
  seconds. After a `goAway` it waits until nobody is speaking and nothing is running. The microphone stays closed and
  whatever was being said is lost; a failure sound and "Tap Talk and say that again" tell the user. If Google no longer
  knows the handle, a new conversation starts without the earlier context.
- **A running task continues**, through the reconnect and also when the conversation ends by itself (lost connection, a
  call, silence, the five-minute limit). Only Stop, Close, "cancel" and the like end it. The new connection gets the
  result as a turn from the app. Without a connection, the result is shown in Talk and not spoken.
- **Gemini can't be reached when you press Talk** (no answer, not a refused key; also while a reconnect keeps failing).
  The same press listens with Android's recognizer, and for the next minute Talk goes there directly. If the wait was
  longer than five seconds, you have to press again.
- **The task provider can't be reached** (`NETWORK`, `TIMEOUT`). The session handles
  [simple English commands](../assistant/README.md#without-the-model) itself.

**Implemented but unverified:** resuming an interrupted Gemini session still needs a live fault test.

### Duplex Talk (experimental, off by default)

Duplex listens while it speaks and while a task runs. The tablet sustained real capture during silent playback. Echo
rejection with an audible reply and Realtime GA interoperability are unverified.

- **Separate setup.** Service, address, model, voice and key (`DUPLEX_KEY`) are separate from the task provider's and
  Gemini Live's, and nothing is copied between them. In **Voice**, choose **Duplex Talk**, save **Service, model and
  voice**, save its key, then turn on **Stream this phone's audio continuously**. Changing the service or address turns
  duplex off and removes the key first. There is no connection test. Turning the switch off returns to the mode used
  before; using another mode turns it off too. The task provider must be set up too.
- **Two protocols.** _Gemini Live, duplex_ uses Google's fixed address and only model IDs known to support non-blocking
  calls (suggested: `gemini-3.8-live`). _Realtime voice server_ uses the OpenAI Realtime GA protocol at a `wss://`
  address you enter, without user name, query or fragment. The server must accept `server_vad` with `create_response`
  off and input transcription (`gpt-4o-transcribe` is requested). **NVIDIA is not supported:** there is no adapter for
  its voice models.
- **Phone audio only.** It needs `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, an echo canceller other than AOSP's software
  one, no call, and no output but the phone's own. **Car audio, Bluetooth and wired headsets are unsupported.** With
  those, Talk reports a problem and sends nothing. It never falls back to another voice mode, service or microphone.
- **When it acts.** A tool call runs only if it is bound to the newest user turn and that turn's final transcript
  arrives within 5 s. Otherwise the model is told to ask again. One action per turn. The task agent gets the transcript,
  never the model's arguments. Questions are answered by touch only; a spoken yes doesn't count.
- **Controls.** Speaking over a reply silences it. Talk silences a reply, or else closes or reopens the microphone, and
  the task keeps going. Stop ends the conversation and the task. The conversation also ends after 45 s of quiet (120 s
  while a task runs) or five minutes.
- **Lost connection.** It retries for 45 s with the microphone closed. Gemini can resume; Realtime starts a new
  conversation.

**Local commands and cost.** All Android voice modes can do exact playback controls, undo, explicit saved-layout
switches, supported window edits and saved workflows without the task model. A cloud voice service still hears spoken
commands and may charge for them. **Provider and key → Session usage** shows task requests, latency, local turns, rate
limits, workflow runs, skipped calls and token totals with coverage. It doesn't measure the voice service or estimate a
bill.

**Gemini duplex commands** need Android 13+ and on-device recognition for the spoken language. Three tested Live models
left out `inputTranscription.finished`, so there is no final transcript to rely on. `TurnAudio` therefore copies at most
30 seconds from the same capture, and `AndroidTurnTranscriber` sends that clip to Android's on-device recognizer. Only a
complete segmented result that matches Google's words can authorize a call. If the recognizer is unavailable, the clip
is interrupted or too long, or the two disagree, the user may have to repeat. The Realtime adapter uses its own final
transcript. The [tablet handoff test](../docs/evidence/assistant-tablet-2026-12-25.md) used synthetic speech and a dummy
tool.

**Noise and interruptions.** Live and duplex detection use 20 ms windows of 16 kHz PCM and carry incomplete windows
across packets. After three seconds, the quietest recent 100 ms can raise the detection threshold. A brief bump doesn't
reset the 900 ms end pause. Ambient sound can still cause false starts, especially during warm-up, and the synthetic
`SpeechDetectorTest` is not a cabin test. The Gemini clip uses one-second blocks up to 30 seconds; an overlong clip is
discarded, never truncated into a command. Pausing drops duplex calls that haven't started, but not work already
running.

Tests: `DuplexConversationTest`, `GeminiDuplexTest`, `RealtimeProtocolTest`, `RealtimeSocketTest`, `DuplexPcmTest`,
`DuplexSettingsTest`, `DuplexTalkTest`, `GeminiTranscriberTest`, `AndroidTurnTranscriberTest`,
`TurnTranscriberDeviceTest`.

### Adding a Talk service

The Talk model and the task model are chosen separately, and any Talk service must work with any task provider. For a
new protocol, write one `live/TalkWire` adapter with its own tests. The session, tools and task provider don't change.
The full contract is in `TalkWire`'s KDoc. An adapter may be offered as duplex only if:

- It keeps hearing, speaking and calling while a call is unanswered. If the protocol blocks on a call, the adapter
  acknowledges receipt at once and delivers the result later. An acknowledgement never means that something was done.
- It binds each call to one user turn, or says that it doesn't know. A missing, old or repeated turn runs nothing.
- It never replays an action after a reconnect, and never switches to turn-taking, another service or another
  microphone.
- It keeps vendor events, formats and credentials to itself. The Talk model gets no task key, tool list or screen
  content, and the task model gets no audio. Only `AssistantSession` resolves names, asks, acts and says what happened.

Test it with overlapping speech, a correction, a cancel and a late result while a slow task runs, then on every audio
route you offer it for. An open socket or a passed connection test proves none of this.

We considered NVIDIA's VoiceChat 11B and didn't build it. Its [known
limitations](https://github.com/NVIDIA-NeMo/Speech/tree/nemotron-labs-voicechat#known-limitations) include no
interruption while a tool runs, which fails the first requirement, and its [reference
server](https://github.com/NVIDIA-NeMo/Speech/blob/nemotron-labs-voicechat/voicechat_realtime_instructions/prerequisites.md)
asks for a GPU with 80 GB of memory. Check both again before reconsidering it.

**Before duplex leaves experimental.** The proposed p95 targets, none measured yet, are under 200 ms from speech to
silence, under 500 ms to a verified local playback command, and under one second to a useful reply on a warm connection.
Report cold starts and each route separately. Any unauthorized, repeated or post-cancel action, false success or open
microphone means it stays experimental.

## Saved workflows

After a successful task, say or type **Remember that as Workbench** in Talk. For a sequence across turns, use **Start
recording workflow Workbench**, give the requests, then **Finish recording**. The confirmation lists what will be saved.
See [supported actions and commands](../assistant/README.md#remembering-a-workflow).

Talk shows the recording step count separately from the microphone state. Expand it for **Finish** or **Cancel**. Both
send local commands, not a provider request, and can close the current voice stream. If a workflow handoff is missed,
Talk shows a notice and doesn't treat the spoken reply as a successful action. Make the request again. An app change is
never made from a transcript without a matching provider call.

**Assistant → Memory** lists, previews, renames and forgets saved workflows. Its Markdown is only for review or explicit
copying; it can't be run. `WorkflowFiles` stores a bounded, versioned JSON file under the app's no-backup directory.
Workflow names and steps are never added to model instructions. A new workflow doesn't overwrite an unreadable file.
Forget everything clears both saved preferences and workflows.

`TwoModelRuntimeTest` covers saving and replaying through fake duplex adapters. There is also an opt-in offline device
test in `:app`: `S27_LiveWindowTasksTest#savedWorkflowReplaysWithFreshText` with `-e offlineWorkflow true` and optional
`-e probeRunner true`. It needs the same App windows setup and probe as the live test, but uses a temporary store,
scripted training turns and no provider connection. It restores the dashboard but can change Undo history. No device run
of it is recorded.

## What each port implementation does

**Simulated** means JVM tests with fakes or a loopback server, not a device or a live service.

### Model provider and network

**`ModelProvider`: `provider.VaultChatProvider`.** Uses one `:assistant` `ChatCompletionsProvider` per endpoint and
model. A **key supplier** opens the vault for each request, so no config holds the key. Without a key, the request fails
as `AUTH` and nothing is sent. If the provider isn't set up or is unusable, the result is `NOT_CONFIGURED` and nothing
is sent. The endpoint is the policy's normalised URL (`HTTPS://...` works). There are no defaults in code. _Evidence:_
**simulated** with a recording `HttpPort` and, end to end through the real session, against a loopback server
(`integration/ProviderLoopbackTest`). Also used with Gemini in the tablet checks.

**`HttpPort`: `provider.UrlConnectionHttpPort`.** Uses `HttpsURLConnection`.

- Plain HTTP works only to `localhost` or `127.0.0.1` with a path, and **only in debug builds**. Release builds refuse
  every `http://` address, and only the debug build ships a network security config that permits cleartext to those two
  names.
- No redirects and no retry. Timeouts are 10 s to connect and 45 s for a silent read. Caps are 4 MiB for a body, 256 KiB
  for a line and 16 MiB for a stream.
- Uploads use fixed-length streaming and can't be replayed. Cancellation and failures disconnect; a completed exchange
  leaves the connection to the keep-alive pool. Lines read before a cut are still handed over.

_Evidence:_ **simulated** in `provider/HttpPortTest` and `integration/*` against a `java.net.ServerSocket` server on
127.0.0.1.

**Credentials: `provider.CredentialVault` + `KeystoreSecretCipher`.** AES-256-GCM with a non-exportable Keystore key per
credential, in a sealed file in `noBackupFilesDir/assistant/`.

- A credential can be set, replaced or checked as configured. It is opened only inside `use { }` and the buffer is wiped
  afterwards.
- Removal is **verified**: the key is destroyed and read back gone, and the file is overwritten, deleted and read back
  gone. Otherwise you get a typed `RemovalUnverified` and the key isn't used.
- The mask shows at most the last four characters, and never more than a quarter.
- If Keystore or the file fails while saving, the page shows it (`SecretProblem.STORAGE`) and nothing is stored.

_Evidence:_ vault logic **simulated** with a stand-in cipher. A key was sealed and used on the tablet; removal there is
unverified.

**Test connection: `provider.ConnectionTester`.** Sends one short chat POST ("ping") that declares one trivial tool, as
every turn declares tools. The typed result is ok, unauthorized, **tools refused** (the model doesn't accept tool
calling), unreachable (no host, refused, timeout, TLS, network), malformed, unexpected status or not configured. It
never contains the key or the body. It works while the assistant is off, and pressing it sends the key. _Evidence:_
**simulated**, also against loopback.

### Audio

**`AudioPort` (phone): `audio.PhoneAudioPort`.** Uses the platform `SpeechRecognizer` behind `FallbackSpeechInput`, and
`TextToSpeech` with the configured voice.

- The on-device recognizer comes first on Android 12+ when present. If it fails with "language not
  supported/unavailable" before any speech, the installed recognition service takes over for that Talk and from then on.
  The Talk surface says which is in use.
- Each utterance gets a new recognizer, because destroying it is what guarantees release. Reuse is **deferred**.
- Replies longer than `getMaxSpeechInputLength()` are spoken in parts, split at sentence boundaries.
- `RECORD_AUDIO` is asked on the first Talk only, and not at all without a recognizer. If there is no phone screen to
  ask on (Talk pressed on the car first), the problem is "allow it on the phone" (`PERMISSION_NEEDS_PHONE`), not
  "denied".
- Late callbacks are dropped by token. Everything is released on Stop, End, disconnect, permission loss, focus loss and
  error.

_Evidence:_ **simulated** (`audio/LateCallbackTest`, `PhoneAudioPortTest`, `PhoneAudioFixesTest`, `AudioThreadingTest`).
Platform classes are unverified.

**`AudioPort` (car seam): `audio.CarAudioPort` + `PipedPcmRecognizer` + `FileSynthesizer`.** **Implemented but
unverified on a device.**

- Microphone PCM from `:car` goes into a pipe whose read end is `RecognizerIntent.EXTRA_AUDIO_SOURCE`. This needs
  **Android 13 (API 33+)**; below that, Talk fails with "car recognition unavailable on this Android version". The read
  end must stay open until the recognizer is done: closing it right after `startListening` is too early. The on-device
  recognizer is preferred.
- Reply audio goes through `synthesizeToFile` into a temporary file in the app's cache (`cacheDir/assistant-tts/`), in
  parts under the input limit, with the configured voice. It is read only after the engine reports it complete, because
  the real WAV header is written last, which a pipe can't take. Every file is deleted, and leftovers are removed at
  start.
- Autobahn never opens the phone microphone for a car Talk. If the car's audio disappears between the choice and the
  capture, Talk fails and says so. A recognizer that ignores the supplied source could still record from the phone
  microphone on its own; [check 1](#unverified-on-a-device-and-the-checks-to-run) shows whether one does.

_Evidence:_ logic **simulated** with fakes (`audio/CarAudioPipelineTest`, `CarAudioPortTest`). The platform side is
unverified.

### Apps, media and navigation

**`AppCatalogPort`: `ports.AndroidAppCatalog`.** Lists launcher activities and media browser services via `<queries>`,
without `QUERY_ALL_PACKAGES`.

- Launcher activities come from the host's own list when it passes `AssistantDeps.launcherApps`, as Autobahn does, and
  are read again after `onPackagesChanged()`. Otherwise they're queried as Home's picker does:
  `queryIntentActivities(MAIN+LAUNCHER, 0)`. Don't add `MATCH_DEFAULT_ONLY`; it hides most apps.
- Hosting is read at every call: `EMBEDDED` only while `AssistantDeps.appPaneHosting` says App windows are available,
  split screen in local mode if the host offers it, a shortcut always, and never `MIRROR`.
- With App windows off or unsupported, `installed_apps` items carry `app_windows: app_windows_off |
  app_windows_unsupported`, and placing a new app pane returns `UNSUPPORTED` with that hint (`ports.AppWindowsTools`).
- An app counts as "media browsable" only after its service has actually accepted Autobahn.

_Evidence:_ mapping **simulated** with fakes (`ports/LauncherQueryTest`).

**`MediaCatalogPort`: `ports.AndroidMediaCatalog` (+ `AndroidMediaBrowserGateway`, `MediaAccess`).** Connects with
`MediaBrowserCompat` and calls `search` only, never play or prepare.

- Refusal, no service, timeout and "no result list" are each `Unsupported` with the reason.
- Playback is read through notification access (opt-in) or the open connection's controller. Otherwise it is `UNKNOWN`,
  never inferred, and the search's `playback_change` is `unverified`.
- If an active app gives no results but says it plays by name (`ACTION_PLAY_FROM_SEARCH`), the answer is
  `MediaSearchResponse.ByName` with the user's own words. They can be played but weren't found, so the result says so
  and isn't verified. Playing them calls `playFromSearch`; playback then reads `UNKNOWN` for five seconds, so that
  result isn't verified either.

_Evidence:_ logic **simulated** with a fake browser. Real apps are untested (E3 in
[docs/COMPATIBILITY.md](../docs/COMPATIBILITY.md)).

**`NavigationPort`: `ports.IntentNavigation`, `MapLinks`, `MapHost`.**

- The host's map window on the display that asked comes first (`MapHost.window`; the app opens it through `:windows`)
  and is reported as `SHOWN_IN_PANE`. Otherwise the phone opens a route link, if the user's chosen map app or Android's
  default takes one, or else a link that shows the place (`PLACE_ONLY`).
- Every app can get `google.navigation:` and `geo:`. Waze (`waze:`), OsmAnd (`osmand.api:`) and Organic Maps (`om:`)
  also have links of their own, written from their public documentation. Organic Maps' route link needs a starting
  point, so only its place and search links are used.
- Starting or previewing a route needs confirmation unless the user asked for that place. Starting one while another
  route runs (`MapHost.routeRunning`) always does.
- It reports the typed `NavigationShown` and never reports guidance as observed. Android's background-launch rules may
  silently hold the start back.

_Evidence:_ link building, choice and fallbacks **simulated**. No map app was opened with any of them.

**`WebSearchPort`, `PlacesPort`: `ports.SearchServices`.** Web (Tavily) and places (Google Places Text Search) each have
independent Off / custom JSON / direct choices. New installs have no default provider. _Evidence:_ **simulated** with
synthetic responses and custom endpoint loopback; no live verification.

**`AppControlPort`: `control.UnavailableAppControl` (default), `control.AssistedAppControl` (opt-in).** See [Assisted
control](#assisted-control-shipped-opt-in-off-by-default). _Evidence:_ logic **simulated** with a fake accessibility
tree.

### Ports supplied by the app, and the rest

**`PlayerPort`, `SavedPlacesPort`.** This module has no implementation; the app passes its own (`AssistantDeps.player`,
`savedPlaces`). Autobahn passes the same objects a tap uses: the player its playback keys press (`CarMediaKeys`) and the
Navigation tile's saved places (`PlacesService`). _Evidence:_ **simulated** in `:app` (`talk/OwnPortsTest`).

**`Today`, `RailNavigator`, `OutcomeWatcher`, `PreferenceStore`: `ports.ClockToday`, `CallbackRailNavigator`,
`PollingOutcomeWatcher`, `PreferenceFiles`.** `ClockToday` takes the weekday from the clock and zone,
`CallbackRailNavigator` calls back into the app, and `PollingOutcomeWatcher` polls `ScreenEditor.outcome` until it isn't
pending (5 s). `LongTermMemoryFile` lives in `noBackupFilesDir`, uses `:assistant`'s `JsonFilePreferenceStore` format
and is written through `:vehicle`'s `StoreFiles.replace` (fsync before the rename). An unreadable file is set aside
(`.unreadable`, `-2`, ...) and never replaced; if it can't be moved, nothing is saved over it. _Evidence:_
**simulated**.

**`ConfirmationPort`: `ui.UiConfirmationPort` + the confirmation in both Talk panels.** States exactly what will happen,
with No and the affirmative answer ("Yes" or the verb, `ui.confirmVerb`) side by side. The user answers by touch on the
phone or car, or with Talk and a spoken yes or no. Closing Talk is No. After 60 s without an answer it times out as No,
and neither a tool's nor the turn's bound cuts that wait short. Stop, Close and Talk going off screen answer No at once.
_Evidence:_ **simulated**.

## Search and places endpoint contracts

Web and places are set up separately. Each is **Off** (new installs), a direct service or **My own server**
(`SearchMode.CUSTOM`, Autobahn's JSON). A custom address saved before this choice existed stays custom. Every service has
its own key in the vault, and Off keeps the settings. A saved key of a service that isn't chosen can be removed without
turning that service on. Nothing falls back to another service.

**A custom server's access token belongs to its address.** It can be saved only once the address is. Changing or clearing
the address removes the token first, and the new address is saved only when the token is verified gone. If that fails,
the old address stays and the page asks to remove the token again. The other kind's token isn't touched.

Turning one on lets the model search during Talk, more than once per request, and each search can cost money. A query
can contain words from the conversation and a named area, never the device's position. Results go back to the task
provider, marked as outside text.

| Direct service | Request | What is used |
| --- | --- | --- |
| [Tavily Search](https://docs.tavily.com/documentation/api-reference/endpoint/search) | `POST https://api.tavily.com/search`, bearer key, basic depth, 1 to 8 results, no generated answer or raw pages | Title, URL and a bounded snippet, one per URL. The time shown is when it was fetched, not published |
| [Google Places Text Search (New)](https://developers.google.com/maps/documentation/places/web-service/text-search) | `POST https://places.googleapis.com/v1/places:searchText`, `X-Goog-Api-Key`, one page of at most 20 | The field mask: ID, name, address, Maps link and [regular opening periods](https://developers.google.com/maps/documentation/places/web-service/reference/rest/v1/places#OpeningHours). No holidays or exceptions; a schedule that can't be read is unknown |

All of them are limited to 400 characters of search words, 160 for the area, 15 s and a 4 MiB answer, with no redirects
and no retry. An error never repeats the service's own text.

**The two checks in settings** need the assistant on and can be billed. Neither says how well a conversation works.

- **Test tool calling** sends one request that declares only `sample_number`. It passes only for exactly one call with 7
  and a finished answer within 20 s. Nothing is run.
- **Test connection** under a search service sends the fixed sample shown there and needs one usable result.

Both direct services are **simulated** only. Before you distribute a build, check their current terms (for Google Maps:
attribution, storage, and passing results to a model), prices and key restrictions.

### Custom JSON

Both endpoints take a `POST` with `Content-Type: application/json` at an `https` URL (in debug builds also
`http://localhost/...` or `http://127.0.0.1/...`). `Authorization: Bearer <token>` is sent only if the user stored a
token for that address. A non-2xx or non-JSON answer, or one without the list, is reported as unavailable with that reason. Nothing is
repaired or guessed.

Web search request: `{"query": "why do leaves turn red", "limit": 5}`. Answer:

```json
{
  "service": "my-metasearch",
  "results": [
    {
      "title": "Why leaves change colour",
      "url": "https://botany.example.org/leaves",
      "snippet": "...",
      "published": "2026-10-01T08:00:00Z"
    }
  ]
}
```

`published` (ISO-8601) or `published_at_ms` are optional. A result without a title or an `http(s)` URL is dropped.

Places request: `{"query": "botanical gardens", "near": "Columbus, Ohio", "limit": 10}`. `near` may be null; Autobahn
never sends the device's location. Answer:

```json
{
  "service": "my-places-proxy",
  "places": [
    {
      "id": "garden-a",
      "name": "Example Botanical Garden",
      "address": "1 Park Road",
      "latitude": 39.96,
      "longitude": -83.0,
      "category": "garden",
      "source_url": "https://places.example.org/garden-a",
      "hours": {
        "saturday": {
          "status": "open",
          "intervals": [{ "opens": "09:00", "closes": "17:00" }]
        },
        "sunday": { "status": "closed" }
      }
    }
  ]
}
```

`id`, `name` and an `http(s)` `source_url` are required. Coordinates outside their range are dropped.

`hours` uses `:assistant`'s weekday form (`PlaceHours.fromJson`). `status` is `open`, `closed` or `unknown`. Times are
`HH:MM`; `24:00` may close, and `+1` marks the next day (`"02:00+1"`). A weekday that is missing, `unknown` or malformed
(no intervals, or one that ends before it starts without `+1`) is **unknown** for that day only.

## What each setting and permission enables

| Step | How | What it enables | What leaves the phone |
| --- | --- | --- | --- |
| None (default) | — | Home, screens, car screen. With the assistant off there is no session, HTTP port, recognizer, speech engine, media connection or accessibility listener. | Nothing |
| Assistant on + provider | Settings, Assistant | Typed conversation and all data tools | Words, instructions, the date, time zone and phone language, screen layout, selection and saved preferences go to the chosen provider. Queries go to the search/places endpoints. Search terms go to media apps on the phone |
| Microphone | `RECORD_AUDIO`, asked on first Talk | Speech in, spoken replies | Audio goes to the recognizer. It stays on the phone with on-device recognition; otherwise it goes to the installed service under its terms (the Talk screen says which) |
| Duplex Talk (experimental) | Its own setup, key and switch, then Talk and `RECORD_AUDIO`; phone audio only | Listening during replies and tasks | All microphone audio while it listens goes to the duplex service. See [Privacy and security](../docs/PRIVACY_AND_SECURITY.md) |
| Notification access | Opting in inside Autobahn enables a disabled listener component; then turn on Android's switch, unless another listener of the app already has it | Playback state and play/pause for apps whose browser refuses Autobahn | Nothing; notifications are never read |
| Accessibility (assisted control) | Opting in inside Autobahn enables a disabled service; then turn on Android's switch (for sideloads on 13+, "Allow restricted settings" first) | Operating apps that have the per-app control grant, on the phone and in windows | That app's screen text goes to the provider only if its separate screen-sharing grant is on |

With the assistant off, two user actions still do something. **Test connection** sends the stored key and a short
request to the endpoint the user entered. The settings **Apps** page lists installed apps from `PackageManager`; nothing
leaves the phone.

The provider also gets tool results: the installed-app list (package names and labels, `installed_apps`), vehicle
readings (`vehicle_reading`), media titles and artists, and web and place results. The context message names every
pane's app by package and label, whatever the sharing grant. Only screen _contents_ depend on the grant.

Control and screen sharing are separate per-app switches, both off by default. They are stored in the assistant settings
and read and written by `:assistant`'s `AppPermissions` through `AssistantSettingsStore.grantStore`.

This module never stores transcripts, conversations or recordings, and never stores or sends screenshots, account data
or location. Diagnostics are only `:assistant`'s numeric/enum metrics. For backups,
`res/xml/assistant_data_extraction_rules.xml` and `assistant_full_backup_content.xml` hold the exclusions for the app to
reference or copy.

## Assisted control (shipped, opt-in, off by default)

`AssistedAppControl` works through `AssistedControlService`. It reads a bounded tree of a granted app's windows (120
nodes, depth 30, ordinary labels up to 100 characters, an exact match of the last typed value up to 500), on the phone's
display or the display its Autobahn window runs on. It can click, set text, press Enter (Android 11), scroll and go
Back.

**Finding the target.** The app's front window comes first. One under it is read only while the front one leaves it in
use, as a list of suggestions does. A new activity or dialog of the same app is followed. Each act re-reads its node. If
the node only moved, it is used when exactly one node in that window still looks the same; otherwise nothing is done and
the model gets the new screen.

**Typing.** An ambiguous search/message field doesn't count as a search-only target. A typed value must appear in the
field and not merely be its hint. The Android port rejects oversized input; it doesn't type a prefix. Its private
comparison with the latest inspection is discarded on release.

**Waiting.** After an act it waits up to 1.2 s for a first change, then for 350 ms without one, at most 4 s in all. It
asks for screen-change events only while a run lasts. An app that was just opened in a window gets 5 s to appear.

**Classifying controls.** The platform's own data says whether a control is a list or grid entry (`CollectionItemInfo`),
a tab, a search field or button, or a switch. A control without words is named by the texts inside it. Entries in a menu
or a dialog over the app are menu items, not rows, and a row in the phone's calling app can place a call, so those need
confirmation.

**What it refuses.** These are left to the user. `:assistant`'s loop hands over, and this module refuses them as well:

- password fields (flag or input type)
- fields for card or account details (by hint, description or id, in seven languages)
- buttons whose whole label pays ("Pay $12", "Place order")
- any permission prompt on that display

"Subscribe" or "Buy now" on a screen stops nothing, but pressing it needs confirmation.

**Manual takeover.** A click, a long press or typing in that app that Autobahn didn't cause (within 1 s, or while a slow
app still answers one click) ends the run and calls `session.manualTakeover`; the selection doesn't move. A scroll
doesn't, because apps scroll by themselves. In a window, Autobahn also sees the touch itself. On the phone's own
display, accessibility doesn't report raw touches without touch exploration, so a scroll or a touch that produces no
event goes unseen. A touch in the same app on another display doesn't stop the run.

**Store policy.** App stores restrict this use (Play prohibits autonomous actions for non-accessibility tools), and the
settings page says so.

**What it can operate.** An app running in a window, on that window's own display, also while a car display runs. An app
that a window only links to, while it is open in front on the phone itself.

For an app in a window, it reads `AccessibilityService.getWindowsOnAllDisplays()` (Android 11) for the display
`:windows` made for that window (`AppPaneHosting.window`, from `WindowHost.displayOf`). Its Back is the companion's Back
into that window, never the phone's. A run's token names the display, the window's attempt and the user's last touch, so
an app that was started again, moved or covered by a system screen ends the run.

**Whether Android reports those displays to an accessibility service is not verified on any phone.** It did on the API
37 emulator ([S26](../docs/evidence/app/emulator-api37-20261224/README.md)). On the tablet the service was reported as
crashed under instrumentation, so that run used the test's own connection. Where Android doesn't report them, or on
Android 10, `app_action` returns `UNSUPPORTED` with that reason (`ControlReasons.WINDOW_NOT_REPORTED`,
`WINDOWS_NEED_ANDROID_11`).

**Event filter.** The service starts deaf. `AssistedControlHub` keeps the list of apps whose events it reports and
applies it whenever the service connects, so manual takeover still works if the service is turned on in Android's
settings after the apps were chosen.

**A run in progress** shows on both Talk surfaces ("Using <app> for you", `TalkUiState.controlling`). The round button
is Stop while it lasts, and Stop ends the run. App-action steps and handovers are counted in the session's metrics.

Tests: `control/EventFilterTest`, `ui/ControlRunUiTest` (**simulated**). The service itself ran on the emulator only.

## The Talk panel

`TalkSurface` (phone) and `CompactTalkSurface` (car) are the content of a panel the app places beside its rail. Neither
paints a background or covers anything. From top to bottom:

1. The state in a word (Listening, Thinking, Speaking, nothing when idle), a small microphone with three level bars
   while it is open, and Close.
2. What you last said and the reply. The car shows only the latest exchange, in full, with every result. Both scroll.
3. One problem sentence with at most one action.
4. A confirmation or clarification.
5. Typed input, on the phone only.
6. The controls, and a caption saying which microphone listens.

| Control | When | Does |
| --- | --- | --- |
| Round button, microphone ("Talk") | nothing in progress | `TalkIntent.Talk` |
| Round button filled with the accent ("Stop listening") | `REQUESTING`, `LISTENING`, `HEARING_SPEECH` | `TalkIntent.Talk`, as the rail's Talk: closes a capture that heard nothing, finishes an utterance |
| Round button, stop glyph ("Stop") | thinking, speaking, operating an app, a confirmation waiting | `TalkIntent.Stop` |
| Separate microphone during a spoken reply | speaking, no pending decision or assisted control | `TalkIntent.Talk` interrupts and requests capture through the normal permission and visibility checks. Stop stays separate. |
| Start over | a conversation exists and nothing is in progress | `TalkIntent.End` (forgets the conversation) |
| Close (header) | always | the host's close: `TalkIntent.Close` (keeps the conversation) |

The rules are pure functions (`ui.talkButton`, `ui.canStartOver`, `ui.stateWord`), tested in `ui/TalkControlsTest`. Test
tags: `TAG_MAIN_BUTTON`, `TAG_CLOSE`, `TAG_START_OVER`. The level bars show the microphone's state, not its loudness
(the state carries no level), and stand still when Android's animations are off. **Implemented but unverified** on a
device.

## The Android speech Talk lifecycle

Each layer has one owner. `:assistant`'s `Microphone` and `AssistantSession` own capture and work. `TalkController` maps
the Talk intents onto them. The app owns whether Talk is open and on screen and reports it
(`AssistantDeps.captureAllowed`, `AssistantRuntime.onTalkHidden`). The indicator (`TalkUiState.mic`) shows only the
`Microphone`'s own state.

| Event | Capture | Active work | History | Transient context |
| --- | --- | --- | --- | --- |
| `TalkIntent.Close` (the app's Close control, phone Back, car Back key) | released at once | cancelled; a spoken reply stops | kept | kept; a confirmation is dismissed |
| `TalkIntent.Stop` | released | cancelled; a spoken reply stops | kept | kept; a confirmation is dismissed |
| `TalkIntent.End` | released | cancelled | cleared | cleared |
| `onDisconnect` (car link lost) | released (phone and car) | cancelled | kept | kept; a confirmation is dismissed |
| `onReconnect` (same or new car session) | stays closed | nothing restarts | kept | kept |
| `onTalkHidden` (rotation, recreation, background, car's own screen) | released; Talk refused while hidden | kept; the reply is spoken | kept | kept; a waiting confirmation is answered No at once |
| Permission lost (recognizer error, `onMicPermissionRevoked`, `SecurityException`) | released; `ERROR` with a plain message; no retry | cancelled if capture was open | kept | kept |
| Provider removed while listening or working | released (the surface hides the indicator then) | cancelled | kept | kept |
| `TalkIntent.Talk` while a confirmation waits | opens for a yes or no | kept: the question stays until it is answered (Stop answers No) | kept | kept |

**Confirmations** appear inside the Talk panel, on the phone (56 dp answers) and on the car (76 dp), and are answered by
touch or voice. Code writes exactly what will happen, the gate asks, and only Yes runs it. An in-app step names the
control by its label and the app by its name, even with screen sharing off, since that text stays on the phone. After a
spoken request, the phone's voice reads the question aloud. Talk pressed while one waits listens for yes or no
(`:assistant`'s `SpokenAnswer`). If the microphone can't open, Talk says so (`TalkNotice.CONFIRMATION_PENDING`). Stop,
Close and Talk going off screen answer No at once, and so do 60 s without an answer. Tests:
`ui/PendingConfirmationUiTest`, `:assistant`'s `scenario/PendingConfirmationTest` (**simulated**).

### Sounds and other audio

Autobahn computes three short sounds (`audio.TalkTones`; no audio files): one before the microphone opens, one when it
is closed, and a low one when Talk couldn't listen or a Gemini conversation broke off. The microphone (and "Listening")
waits for the first one to end, at most 1.2 s, so it isn't recognized as speech. They use the same route as a reply:
this phone's output or the car's reply channel. Turn them off with "Talk sounds" in Settings, Assistant, Voice (on by
default). Nothing sounds when another app or a call took the audio, or while the phone rings (`AssistantDeps.ringing`).

`TalkSounds` owns them on every route, for Talk, a Gemini conversation and anything else in the app that opens the
microphone or speaks. `:app` also plays them around a dictated reply and lets each end before it reads a message aloud
(`AssistantRuntime.sounds`). A later sound replaces an earlier one, except that a closing sound never covers an opening
one, because something else is listening by then.

| Meanwhile | The phone's audio (`AudioFocus`) | The car's own audio (`:link`) |
| --- | --- | --- |
| Listening, phone or car | paused; it comes back as soon as listening ends | up to the car while its microphone is open |
| A sound, a reply | lowered during a reply | asked to lower it, or once to pause it; given back afterwards |
| A call, or another player | takes the audio: listening or the reply ends (`FOCUS_LOST`) | takes the channel: the reply ends |
| Talk during a call | refused (`FOCUS_DENIED`) | |

A reply in the car counts as finished when the car has had time to play it (`PcmSink.drain`), not when the last packet
was sent. That way its end isn't cut off and an automatic Gemini follow-up doesn't hear it. **Simulated** with fakes
(`audio/TalkSoundsTest`). How it sounds, and how a car answers the request to lower its audio, are unverified.

### Failures: what the user sees and hears

Every turn ends in a terminal state with capture released, and nothing retries by itself. The surface shows the sentence
for the failure's kind (`ui.failureText`) with at most one action (`ui.failureAction`: Try again or Open settings). On
the phone it is in the reply; on the car, which shows only the latest exchange, it is the panel's one problem line. A
voice turn says one short line (`:assistant`'s `FailureWords`).

| Kind | When | Shown | Said |
| --- | --- | --- | --- |
| `AUTH` | 401/403, no usable key | "Your assistant key wasn't accepted." + Open settings | "Your assistant key wasn't accepted. Check it in Settings." |
| `NOT_FOUND` | 404 | "The assistant's address or model wasn't found." + Open settings | the same |
| `RATE_LIMITED` | 429, rate-limit error object | "The assistant is busy. Try again in a moment." + Try again | the same |
| `SERVER_ERROR` | 5xx, server error object | "The assistant service has a problem." + Try again | the same |
| `HTTP_STATUS` | another 4xx, a 3xx (redirects are not followed) | "The assistant service refused the request." + Open settings | the same |
| `NETWORK` | no connection, dropped, a stream that ended before its end | "Couldn't reach the assistant. Check your connection." + Try again | the same |
| `TIMEOUT` | 45 s without a byte, a 60 s round, the 120 s turn, 408/504 | "The assistant took too long to answer." + Try again | "That took too long, so I stopped." |
| `MALFORMED_RESPONSE` | not the chat-completions shape | "The assistant's answer couldn't be read." + Open settings | the same |
| `TOO_LARGE` | body over the caps | "The assistant's answer was too long to use." | "The assistant's answer was too long." |
| `TRUNCATED` / `CONTENT_FILTERED` | `finish_reason` `length` / `content_filter` | cut off / withheld, "Nothing in it was done."; the partial text stays, no tool call ran | "The reply was cut off." / "The reply was withheld." |
| `PROVIDER_ERROR`, `CANCELLED` | other error object, 499 | reported an error / cancelled the request, + Try again | one line each |
| `NOT_CONFIGURED` | no endpoint, model or key, or a refused address | "The assistant isn't set up." + Open settings | the same |
| `INTERNAL` | an exception in Autobahn's own client | "Something went wrong. Nothing more was done." | the same |

No sentence contains a status code or an exception's text. The provider page's connection test shows the HTTP status on
a separate "Details" line.

A missing or failing speech engine, recognizer errors and a refused car microphone also end idle with capture released.

Tests: `provider/ProviderFailureMappingTest`, `integration/ProviderLoopbackTest`, `:assistant`'s
`scenario/ProviderFailureTest`, and `:app`'s `talk/TalkLifecycleTest` and `talk/TalkInvariantTest` (**simulated**).
`:app`'s instrumented `S14_TalkMicrophoneLifecycleTest` ran with fake audio on the
[emulator](../docs/evidence/app/emulator-api37-20261224/README.md).

### Phone microphone with the app in the background

Capture opens only while a Talk surface is open and on screen (`captureAllowed`), and is released when it goes off
screen. On the phone, that means Autobahn's activity is in the foreground, where `RECORD_AUDIO` is usable. Talk on the
car surface, while the phone is locked or Autobahn is behind another app, uses the **car's** microphone (supplied
audio), never the phone's.

One gap remains. A car that offers no microphone gets phone-microphone Talk (Talk says so), started from the car surface
with Autobahn possibly in the background. Whether Android lets the recognizer record then is **implemented but
unverified**. No `microphone` foreground-service type is added; see [assistant policy](../DECISIONS.md#assistant).
[Check 5](#unverified-on-a-device-and-the-checks-to-run) covers this.

## Wiring it into the app

```kotlin
val assistant = AssistantAndroid.create(context, editorScope, AssistantDeps(
    editor = { home.editorOrNull }, tiles = registry, profile = { activeProfile }, monitor = hub.monitor,
    rail = CallbackRailNavigator(onHome, onBack), focus = { homeFocusedPane }, automation = automationHost,
    displayMode = { mode }, micPermission = { activityRequester },
    carAudio = { carSeam }, useCarAudio = { projecting }, appPaneHosting = appWindowsAdapter))
// Inside a panel the host places beside its rail (the app's TalkOverlay); onClose closes Talk and keeps the conversation.
TalkSurface(talk, assistant::onTalkIntent, onClose = close, onOpenSettings = openSettings, caption = micLine)  // phone
CompactTalkSurface(talk, assistant::onTalkIntent, onClose = close, caption = micLine)                         // car
AssistantSettingsScreen(assistant.settings.collectAsStateWithLifecycle().value, assistant::onSettingsIntent, onBack)
```

**Threading.** `editorScope` must run on the dispatcher that owns `:core`'s `ScreenEditor`, which isn't thread-safe. You
can call every `AssistantRuntime` entry from any thread. Calls are posted in order onto one serialized dispatcher (the
scope's dispatcher narrowed to parallelism 1), where the session, microphone, ports and editor calls run.
`OwnerThreadSpeechInput`/`Output` make every `SpeechRecognizer` and `TextToSpeech` call on the main thread. Release
paths run every step guarded and end by checking `captureClosed`.

**What the host must call:**

| Call | When |
| --- | --- |
| `onEditorReady()` | Home has opened its store |
| `onDisconnect()/onReconnect()` | the car link drops or returns |
| `onTalkHidden()` | the Talk surface goes off screen without being closed |
| `TalkIntent.Close` | Talk is closed |
| `onPaneTapped(pane)` | a tap selects a pane |
| `onManualTakeover(pane)` | a touch lands in an app pane (stops control, keeps the selection) |
| `onMicPermissionRevoked()` | on resume, if the permission is gone |
| `setMicMutedByPolicy()` | calls |

`AssistantSettingsScreen` handles Android's Back on its own sub-pages: like the arrow, it returns to the main page. On
the main page Back is the host's.

Also pass `captureAllowed` = "Talk is open on a surface that is on screen", and use `assistant.rail` for
Home/Back/Talk/Stop. The UI reads only `MaterialTheme`, so inside the app's `AutobahnTheme` it follows day, night and
high contrast. `AssistantTheme` supplies the same tokens elsewhere.

**What the app passes today:** `focus` (Home's focused app pane), but no `panes` (Home's pane runtime is private to
`HomeController`) and no `showAgain`. `layout_recover retry` therefore answers that retrying isn't available here
(Restore works), and `app_action` takes a window's attempt from `AppPaneHosting` (see [Assisted
control](#assisted-control-shipped-opt-in-off-by-default)).

**Adding app tools.** Pass `AssistantDeps(extraTools = listOf(MyTool()))`, a `List<Tool>` of `:assistant`'s `Tool`. They
join the same registry as the built-ins, so the same gate, declarations and prompt line apply. They're registered only
while the assistant is on. A built-in name, a duplicate or an invalid tool makes `AssistantDeps(...)` throw
`IllegalArgumentException` naming it.

## Deliberately not built

- a bundled search service, provider account or key (setup suggests an endpoint and model, but sends nothing before a
  key is saved)
- switching to the phone's microphone when a car's microphone fails
- mirroring and app embedding
- gestures or screenshots through accessibility
- reading notifications
- Robolectric tests
- a settings import path (export is `AssistantSettingsStore.export()`)

## Debug-only seam

`AssistantPlatformSeam` (`src/debug`; the `src/release` variant returns the platform unchanged) lets an instrumented
test set `phoneAudio` to build the phone's audio port from fakes before the assistant is switched on. `:app`'s
`S14_TalkMicrophoneLifecycleTest` uses it to drive Talk without RECORD_AUDIO, a recognizer or the network. The app never
sets it.

## Unverified on a device, and the checks to run

Everything below is **implemented but unverified**; the JVM tests are **simulated**. Use a debug build unless a step
says otherwise, and a provider you have set up yourself. The F numbers are review finding IDs; most also appear in code
or test comments.

1. **Car microphone recognition (F-01).** Use an Android 13+ phone projecting to a real car or head unit that states a
   microphone. Press Talk on the car surface and say "what time is it". Expect the words on the phone's Talk screen.
   - Check that the phone microphone wasn't used: `adb shell dumpsys audio` (recording configurations: no `MIC` source
     session for Autobahn's uid during the Talk) and `adb shell cmd appops get dev.quantumbagel.autobahn RECORD_AUDIO`
     (last access time must not change for a car Talk).
   - Repeat with the on-device recognizer off (Settings, system, languages, on-device recognition) to see whether the
     installed service honours `EXTRA_AUDIO_SOURCE`. If it records from the phone microphone, record that per
     recognizer.
   - On Android 12, Talk on the car shows "car recognition unavailable".
2. **Car reply audio (F-02).** With the same setup, ask anything. Expect the reply through the car's speakers, in the
   voice chosen in Settings.
   - While it speaks, `adb shell run-as dev.quantumbagel.autobahn ls cache/assistant-tts` lists at most one
     `reply-*.wav`; after it, none.
   - A reply over 4000 characters (ask for a long story) must play to the end.
   - With the radio on and music playing on the phone, both are lowered while it speaks and come back after it. The last
     word isn't cut off. The music pauses while Talk listens in the car.
   - Call the phone while Talk listens: Talk stops.
3. **On-device recognizer without the language (F-16).** Use an Android 12+ phone with an on-device recognizer and the
   phone's language model not downloaded. The first Talk on the phone must still hear you, and the Talk screen must then
   say speech is recognized by the installed service.
4. **Microphone permission asked on the car first (F-15).** Fresh install, `RECORD_AUDIO` never asked, Autobahn not in
   front on the phone. Talk on the car surface must say to allow the microphone on the phone, not "denied".
5. **Background phone microphone (F-07).** Use a car without a microphone (or the bench), with the phone locked, and
   Talk from the car surface. Record whether recognition hears anything or fails with a permission error.
6. **Cleartext only to loopback in debug (F-13).** In a debug build, an endpoint
   `http://127.0.0.1:<port>/v1/chat/completions` served on the phone (for example by a test app or `adb reverse
   tcp:<port> tcp:<port>` to a mock server on the computer) must pass Test connection, and the settings page must refuse
   `http://10.0.2.2/...`. A release build refuses any `http://` address with "This version of Autobahn refuses plain
   http addresses."
7. **Launcher apps (F-04).** Ask "which apps do I have" and compare with Home's app picker. The lists must match (minus
   Autobahn).
8. **Assisted control filter on connect (F-09).** Opt in, grant control for an app, then turn the service on in
   Android's settings. Start a run on that app opened full screen and touch it by hand. The run must stop (manual
   takeover), and the Talk screen must show the run while it lasts.
9. **With a configured provider.** Use your own key and never put it in a test. Try:
   - a plain question (text and spoken reply), with streaming on and off
   - a layout edit by voice
   - a wrong key (401: the AUTH sentence is shown and said)
   - a model without tool support (Test connection says it did not accept tools)
   - Stop during a streamed reply (the reply stops at once)
   - airplane mode during a turn (NETWORK, said briefly)
   - Test tool calling, with streaming on and off
10. **Search follow-ups.** With places on: "Find two gardens in Test City open Saturday", "Which closes later?", tap the
    other result, "What are that one's hours on Sunday?", "Put that one beside my trip". The follow-ups should use the
    list without another search, unknown hours must not win a comparison, and the placed window is a place tile.
11. **Saved workflows.** Run the offline S27 method [above](#saved-workflows) with the real accessibility service. Then,
    on a short display and with large text, check that the recording controls and the whole confirmation are reachable
    by touch and knob. Stop during a pending edit, and check that the dashboard and the saved names are as before.
12. **Speech detection.** Get agreement from everyone whose voice will be picked up before you start: Live and duplex
    send microphone audio to the voice service. Cover quiet, road noise, a change in noise, pauses inside names, a
    passenger talking (a passenger's yes must not approve anything in duplex), and an audible reply for echo. Record
    false starts and cut-off words. Car and headset duplex stay unsupported until measured.
13. **Live cost and time.** Set a spending limit first, then see
    [what to measure](../docs/ASSISTANT_EFFICIENCY.md#what-to-measure-live).
