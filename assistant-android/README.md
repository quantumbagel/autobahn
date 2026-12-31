<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:assistant-android`: Android ports, Talk and settings for `:assistant`

This is an Android library, package `dev.quantumbagel.autobahn.assistant.android`. It depends on `:assistant` (and
through it `:core` and `:vehicle`), AndroidX activity/core/lifecycle, Compose Material 3 and `androidx.media`, and never
on `:app`, `:car`, `:link` or `:labs`. [What has been tested](../docs/TESTED.md) is tracked in one place. To check it:

```sh
./gradlew --offline :assistant-android:testDebugUnitTest :assistant-android:lintDebug :assistant-android:assembleDebug :assistant-android:assembleRelease
```

## Where to look

[The Android package](src/main/kotlin/dev/quantumbagel/autobahn/assistant/android/) starts with `AssistantAndroid` and
`AssistantRuntime`. Conversation rules and tool definitions live in [the JVM assistant](../assistant/README.md).

| Packages | What they own |
| --- | --- |
| `ui/`, `settings/` | Talk surface, controller, setup, model choices and saved preferences |
| `audio/` | Phone and car audio, speech recognition, replies and Talk's sounds |
| `provider/` | Credentials, endpoint policy and HTTP connections |
| `journal/` | [Recordings](#recordings): the files, their bounds, sharing and deleting |
| `ports/`, `control/` | Android adapters for apps, media, navigation and storage; opt-in assisted control |

[src/main/res/](src/main/res/) holds strings, icons, backup rules and service configuration. [Debug](src/debug/) and
[release](src/release/) supply different build policies and platform implementations. [Local tests](src/test/) cover
provider connections, credentials and audio; [device tests](src/androidTest/) try this device's own speech recognition.

## Setting up Talk (opt in)

**The provider.** In **Settings → Assistant**, choose the service and paste its key. **Get a key** opens
the service's own key page where there is one. **Save, test and turn on** (`SettingsIntent.Connect`) stores both,
sends one short request and turns the assistant on only if that passes. Charges can apply.

Model and address are under Advanced. The suggested model IDs are offline and editable, not looked up from your
account. `settings/ModelChoices.kt` lists them, with the date they were checked on the services' own pages. A key belongs to the address it was entered for: if you switch service, the old key is removed before the
address changes, and you have to enter a new one.

No service is chosen for the user. Under each stands in one line what it costs and what happens to the data (`TaskPreset.terms`, with the pages it is from).
The rest of the setup appears with the choice, as steps 2 and 3: what a key is, how it is made at that service (`TaskPreset.steps`) and where to paste it. After the test passed,
**Ask your first question** opens Talk with a few examples. To switch to another service, open **Provider
and key**, select it, enter its API key and choose **Save and test**. This replaces the old key. After saving, test tool calling under Advanced. The opt-in, billable
`S27_LiveWindowTasksTest` needs **Gemini chat (Google)** with `gemini-3.5-flash-lite`; see the [tablet test
command](../docs/evidence/assistant-tablet-2026-12-25.md#live-app-windows-tasks).

**A model that shuts down.** `retiredModels`, next to the suggestions, names the ones Autobahn used to suggest, with their
last day. If one is saved, the main page and **Provider and key** say so and offer today's suggestion. Pressing it goes
through `SettingsIntent.Connect` with the saved key, so it is saved, tested and turned on like any other choice. The model
never changes without that press. When a service answers 404 to a request, Talk says that the model may have shut down
and opens these settings.

The test declares one tool and carries the model's
[`reasoning_effort`](../assistant/README.md#provider-compatibility-caveats), as every request does. So a model that only
takes plain text fails here, not on the first request.

A failed test stays on the main page and on **Provider and key** until a test passes or the setup changes. It is kept
in memory only. An assistant that is on can be turned off whatever is wrong with its setup.

**The voice.** Android's speech recognition hears you and Android's speech engine reads the replies; the provider gets text. There is
[one voice path](../DECISIONS.md#assistant), so nothing has to be chosen. **Voice** has the language, the reply voice and length, Talk's sounds and whether
the microphone opens for the answer to a question.

**Voice services that are gone.** Gemini Live and duplex Talk were ways to listen until December 2026. `AssistantSettingsStore` drops their settings
as it loads. Whoever used one reads so once on the assistant's main page (`AssistantSettings.voiceServiceGone`). `AssistantPlatform.removeOldKey`
destroys their two keys at the first start, by name and without opening them, and each later start tries again until that is verified. Every credential
has its own file and Keystore key, so a task key with the same text stays.

**Local commands and cost.** Exact playback controls, undo, explicit saved-layout
switches, supported window edits and saved workflows run without the model. **Provider and key → Session usage** shows task requests, latency, local turns, rate
limits, workflow runs, skipped calls and token totals with coverage. It doesn't count speech recognition or estimate a
bill.

**Finding the end of a request.** On the phone the recognizer does it. For the car's microphone `audio/SpeechDetector.kt` does. It measures 20 ms
windows of 16 kHz PCM, however the car batches its packets. After three seconds, the quietest recent 100 ms can raise the
detection threshold, so that steady road noise counts as quiet. A brief bump doesn't restart the end pause of
1.5 s, which is that long so that a pause inside a name doesn't cut it off. Without any speech it ends after 7 s, and
always after 30 s. After 400 ms of quiet it says so (`onQuiet`), which ends nothing: the [first request](../assistant/README.md#what-is-heard-of-a-turn) can go out
then, and Talk shows "Got it, still listening". So the long pause costs little time. If the recognizer gave the final words during that pause, they are used as it ends; it takes 0.2 s more to end its session. On the phone the recognizer's own end of speech says it. Ambient sound can still cause false starts, especially in the first seconds, and a passenger who goes on
talking keeps it open. The numbers haven't been measured in a car.

## Saved workflows

After a successful task, say or type **Remember that as Workbench** in Talk. For a sequence across turns, use **Start
recording workflow Workbench**, give the requests, then **Finish recording**. The confirmation lists what will be saved.
See [supported actions and commands](../assistant/README.md#remembering-a-workflow).

Talk shows the recording step count separately from the microphone state. Expand it for **Finish** or **Cancel**. Both
send local commands, not a provider request.

**Assistant → Memory** lists, previews, renames and forgets saved workflows. Its Markdown is only for review or explicit
copying; it can't be run. `WorkflowFiles` stores a bounded, versioned JSON file under the app's no-backup directory.
Workflow names and steps are never added to model instructions. A new workflow doesn't overwrite an unreadable file.
The ways through apps that worked (`assistant/ways.json`) are listed there by app, each with **Forget**; what is in them is told
[there](../assistant/README.md#ways-that-are-known). Forget everything clears saved preferences, workflows, names for people and these ways.

There is an opt-in offline device test in `:app`: `S27_LiveWindowTasksTest#savedWorkflowReplaysWithFreshText` with
`-e offlineWorkflow true` and optional `-e probeRunner true`. It needs the same App windows setup and probe as the live
test, but uses a temporary store, scripted training turns and no provider connection. It restores the dashboard but can
change Undo history.

## What each port implementation does

### Model provider and network

**`ModelProvider`: `provider.VaultChatProvider`.** Uses one `:assistant` `ChatCompletionsProvider` per endpoint and
model. A **key supplier** opens the vault for each request, so no config holds the key. Without a key, the request fails
as `AUTH` and nothing is sent. If the provider isn't set up or is unusable, the result is `NOT_CONFIGURED` and nothing
is sent. The endpoint is the policy's normalised URL (`HTTPS://...` works). There are no defaults in code.

**`HttpPort`: `provider.UrlConnectionHttpPort`.** Uses `HttpsURLConnection`.

- Plain HTTP works only to `localhost` or `127.0.0.1` with a path, and **only in debug builds**. Release builds refuse
  every `http://` address, and only the debug build ships a network security config that permits cleartext to those two
  names.
- No redirects and no retry. Timeouts are 10 s to connect and 45 s for a silent read. Caps are 4 MiB for a body, 256 KiB
  for a line and 16 MiB for a stream.
- Uploads use fixed-length streaming and can't be replayed. Cancellation and failures disconnect; a completed exchange
  leaves the connection to the keep-alive pool. Lines read before a cut are still handed over.

**No network: `AssistantPlatform.offline`.** True only if Android has no network for the app, or a mobile one that is suspended, as in
a tunnel. Then the session doesn't ask the provider. A Wi-Fi without internet counts as a network, because the provider can be a
server on it. A server on the phone itself is always asked.

**Credentials: `provider.CredentialVault` + `KeystoreSecretCipher`.** AES-256-GCM with a non-exportable Keystore key per
credential, in a sealed file in `noBackupFilesDir/assistant/`.

- A credential can be set, replaced or checked as configured. It is opened only inside `use { }` and the buffer is wiped
  afterwards.
- Removal is **verified**: the key is destroyed and read back gone, and the file is overwritten, deleted and read back
  gone. Otherwise you get a typed `RemovalUnverified` and the key isn't used.
- The mask shows at most the last four characters, and never more than a quarter.
- If Keystore or the file fails while saving, the page shows it (`SecretProblem.STORAGE`) and nothing is stored.

**Test connection: `provider.ConnectionTester`.** Sends one short chat POST ("ping") that declares one trivial tool, as
every turn declares tools. The typed result is ok, unauthorized, **tools refused** (the model doesn't accept tool
calling), unreachable (no host, refused, timeout, TLS, network), malformed, unexpected status or not configured. It
never contains the key or the body. It works while the assistant is off, and pressing it sends the key.

### Audio

**`AudioPort` (phone): `audio.PhoneAudioPort`.** Uses the platform `SpeechRecognizer` behind `FallbackSpeechInput`, and
`TextToSpeech` with the configured voice. If Android lost the speech engine, as after its update, `AndroidSpeechOutput` connects it anew and says what was refused.

- The on-device recognizer comes first on Android 12+ when present. If it fails with "language not
  supported/unavailable" before any speech, the installed recognition service takes over for that Talk and from then on, for that
  language. The Talk surface says which is in use.
- **Language.** The phone's, or one chosen under **Voice → Language you speak**. The list is what the recognizers say they know
  (`SpeechLanguages.kt`).
- **Names.** On Android 13+ the recognizer gets at most 50 names it may hear (`EXTRA_BIASING_STRINGS`): what is open, saved layouts, kept
  places, and the apps in saved layouts. **Only the on-device recognizer gets them** (`SpeechPreferences.namesFor`), because an installed
  service may send what it is given to its servers. Its other guesses are compared with these names on the phone, whichever recognizer
  it is.
- Words so far (`EXTRA_PARTIAL_RESULTS`) go to `TalkUiState.hearing` and nowhere else.
- Each utterance gets a new recognizer, because destroying it is what guarantees release. Reuse is **deferred**.
- A reply is spoken by sentences (`SpeechChunks`), all in the voice for the language of the whole reply. One longer than
  `getMaxSpeechInputLength()` is split further.
- `RECORD_AUDIO` is asked on the first Talk only, and not at all without a recognizer. If there is no phone screen to
  ask on, and always in the car, the problem is "allow it on the phone" (`PERMISSION_NEEDS_PHONE`), not
  "denied".
- **Listen after a question** (Voice, on by default): the microphone opens once by itself for the answer to a question the assistant asked aloud. The
  [rule](../assistant/README.md#after-a-question) is `:assistant`'s; the ports only have to report `Heard` for what was really heard, and `PlaybackFinished` when the sound is over.
- Late callbacks are dropped by token. Everything is released on Stop, End, disconnect, permission loss, focus loss and
  error.

**`AudioPort` (car seam): `audio.CarAudioPort` + `PipedPcmRecognizer` + `FileSynthesizer`.** Handles the car's
microphone and spoken replies in the car.

- Microphone PCM from `:car` goes into a pipe whose read end is `RecognizerIntent.EXTRA_AUDIO_SOURCE`. This needs
  **Android 13 (API 33+)**; below that, Talk fails with "Your car's microphone needs Android 13 or later." The read
  end must stay open until the recognizer is done: closing it right after `startListening` is too early.
- The session is **segmented** (`EXTRA_SEGMENTED_SESSION`) and ends with the audio. On the one tablet tried, an ordinary session decoded
  supplied audio and then delivered no words. So `SpeechDetector` ends the request, or Talk pressed again, and the car's
  microphone closes then, before the recognizer answers. Its segments are joined into one request.
- The audio is handed over as it is read, at most six times as fast as speech, with a second of silence at the end. Given all at once,
  that recognizer dropped what followed a pause. If a stretch of speech is lost all the same, or words come from a
  recognizer that hasn't read the audio, nothing is acted on and Talk says that speech recognition failed.
- The on-device recognizer comes first. If it lacks the language, the installed recognition service gets the same audio
  from its beginning, for that request and from then on. The request is kept in memory for this until it ends, and the microphone
  isn't opened again.
- **Limits.** A request may take 30 s, and the recognizer has 10 s to answer after its end. Past either, everything is released,
  Talk says "That took too long." and nothing is acted on. On the phone's own microphone the limit is 60 s in all.
- A reply dictated in the car (`:app`'s `MessageEar`) uses the same `PipedPcmRecognizer`.
- Reply audio goes through `synthesizeToFile` into a temporary file in the app's cache (`cacheDir/assistant-tts/`), one
  sentence at a time, with the configured voice. A file is read only after the engine reports it complete, because
  the real WAV header is written last, which a pipe can't take. While the first sentence plays, the next is made. All of them are
  one stream to the car, without anything a file holds beside its sound. Every file is deleted, and leftovers are removed at start.
- The car doesn't say how far it has played. Which sentence was heard is worked out from the length of the sound.
- Autobahn never opens the phone microphone for a car Talk. If the car's audio disappears between the choice and the
  capture, Talk fails and says so. A recognizer that ignores the supplied source could still open the phone's
  microphone on its own, until it is released at its first sign of speech; [check 1](../docs/DEVICE_CHECKS.md#assistant-and-voice) shows whether one does.

### Apps, media and navigation

**`AppCatalogPort`: `ports.AndroidAppCatalog`.** Lists launcher activities and media browser services via `<queries>`,
without `QUERY_ALL_PACKAGES`.

- Launcher activities come from the host's own list when it passes `AssistantDeps.launcherApps`, as Autobahn does, and
  are read again after `onPackagesChanged()`. Otherwise they're queried as Home's picker does:
  `queryIntentActivities(MAIN+LAUNCHER, 0)`. Don't add `MATCH_DEFAULT_ONLY`; it hides most apps.
- **What an app is for** (`AppKindLookup`) is its category, which it or its store declares. Without one, an app that opens `geo:` links is a map, and one that takes
  `CATEGORY_APP_MUSIC` or has a media browser service plays music. Sharing a layout goes by the same rule.
- Hosting is read at every call: `EMBEDDED` only while `AssistantDeps.appPaneHosting` says App windows are available,
  split screen in local mode if the host offers it, a shortcut always, and never `MIRROR`.
- `installed_apps` says once whether App windows is `on`, `off` or `unsupported` (`app_windows`). While it's off or unsupported,
  placing a new app pane returns `UNSUPPORTED` with that hint (`ports.AppWindowsTools`).
- An app counts as "media browsable" only after its service has actually accepted Autobahn.

**`MediaCatalogPort`: `ports.AndroidMediaCatalog` (+ `AndroidMediaBrowserGateway`, `MediaAccess`).** Connects with
`MediaBrowserCompat` and calls `search` only, never play or prepare.

- Refusal, no service, timeout and "no result list" are each `Unsupported` with the reason.
- Play, pause and skip go to the app's active session first, as the playback keys do, if notification access shows one. An item or
  the queue goes through the library it came from. Play and pause are sent as media keys on both ways, because some players ignore
  `transportControls`.
- Playback is read through notification access (opt-in) or the open connection's controller. Otherwise it is `UNKNOWN`,
  never inferred, and the search's `playback_change` is `unverified`.
- If an active app gives no results but says it plays by name (`ACTION_PLAY_FROM_SEARCH`), the answer is
  `MediaSearchResponse.ByName` with the user's own words. They can be played but weren't found, so the result says so
  and isn't verified. Playing them calls `playFromSearch`. Playback then reads `UNKNOWN` until the app names another song than before,
  for five seconds at most. If it names the one that was asked for, playing it is verified.
- `PlaybackState` carries the title and artist from the app's metadata, since a player's ids are often not its library's. An entry that is
  only a folder isn't played by name.

An app can refuse Autobahn or not support search. App-by-app details are in
[docs/COMPATIBILITY.md](../docs/COMPATIBILITY.md).

**`NavigationPort`: `ports.IntentNavigation`, `MapLinks`, `MapHost`.**

- The host's map window on the display that asked comes first (`MapHost.window`; the app opens it through `:windows`)
  and is reported as `SHOWN_IN_PANE`. Asked for in the car, the app opens one there if none is open. Otherwise the phone opens a route link, if the map app that is guiding already or that the user chose
  (`MapHost.guiding`), or without one Android's default, takes it, or else a link that shows the place (`PLACE_ONLY`).
- During a car session (`MapHost.inCar`) nothing opens on the phone's own screen: a map window in the car takes the route, or it isn't started.
- **Stops and what to avoid** are part of the destination (`NavDestination.way`). A link replaces the route that runs, so `MapLinks` gives an app all of a route or
  nothing. `MapLinks.takes` says what each takes: Google Maps nine stops, tolls, highways and ferries; Waze the last three; others neither.
  `MapLinks.end` is OsmAnd's link to end its route. Written from Google's, Waze's and OsmAnd's documentation, unverified on a device.
- `MapHost.started` hears of every route that was handed over, so that the app knows where it goes.
- Behind the phone's lock `:assistant` doesn't ask this port (`AssistantDeps.phoneLock`), unless it is asked from the car and apps go on
  there. The place then goes to a window or nowhere: while the phone's own screen is locked or off (`MapHost.phoneAway`), nothing is opened
  on it, for an automation or a shared place either.
- Every app can get `google.navigation:` and `geo:`. Waze (`waze:`), OsmAnd (`osmand.api:`) and Organic Maps (`om:`)
  also have links of their own, written from their public documentation. Organic Maps' route link needs a starting
  point, so only its place and search links are used.
- Starting or previewing a route needs confirmation unless the user asked for that place. Starting one while another
  route runs (`MapHost.routeRunning`) always does.
- It reports the typed `NavigationShown` and never reports guidance as observed. Android's background-launch rules may
  silently hold the start back.

**`WebSearchPort`, `PlacesPort`: `ports.SearchServices`.** Web (the key of the AI service, or Tavily) and places (OpenStreetMap, or Google Places Text Search) each
have independent choices, with Off and custom JSON. New installs have no web search, and OpenStreetMap for places (`SearchMode.OPEN`). Whoever had "Off" saved from before it existed gets it too, because until then that was only the default.

**Places without a key: `ports.OpenPlaces`.** It loads the squares of the map around the user (`TileId`, zoom 14) from OpenFreeMap, at most 4 at a time, and picks the places out itself (`PlaceTile`). It goes on outwards, a ring at a time,
until there are enough that nothing beyond could be nearer; towards a destination it goes along the straight line instead. `PlaceKinds` in `:assistant` knows the kinds in people's words. The rest comes from Private.coffee's Overpass
server by the places' numbers, within 2.5 s or not at all: `OsmHours` reads the hours that a plain week can say, everything else is unknown. The comment on the class has both services' terms and why it isn't one of the others.
The address of the tiles changes weekly and is asked for, but only one on the same host is used. Tiles stay in memory only. OpenFreeMap's terms are about maps to look at and areas to download and don't mention a search like this one.
**Ask them, and tell Private.coffee, before a release that many people install.**

**`WebPagePort`: `ports.WebPages` over `HttpsPageFetcher`.** Gets a page from its site and keeps the text ([below](#reading-a-page)).

**`PageOpener`** has no implementation here; the app passes one (`AssistantDeps.pageOpener`).

**`WeatherPort`: `ports.WeatherServices`.** Open-Meteo for forecasts and names of towns, and the US National Weather Service for warnings, both without a key. Positions go out
with two decimals, the User-Agent names the app, its version (`AssistantDeps.version`) and its repository, and nothing of the user or phone, and answers are kept in memory for 20 minutes (warnings 2). Warnings are asked for only in US time zones; elsewhere the
answer is null, which the tool tells as "I can only look up official warnings in the US", never as "none". An answer that can't be read is a failure, not good weather. The card links to Open-Meteo, as its licence
asks. [What each service gets](../docs/PRIVACY_AND_SECURITY.md#weather-and-places-near-you).

Open-Meteo's limits (10,000 calls a day) count by address and application. Ask them before a release that many people install.

**`AppControlPort`: `control.UnavailableAppControl` (default), `control.AssistedAppControl` (opt-in).** See [Assisted
control](#assisted-control-shipped-opt-in-off-by-default).

### Ports supplied by the app, and the rest

**`PlayerPort`, `SavedPlacesPort`, `RoutePort`, `HerePort`, `ParkedCarPort`.** This module has no implementation; the app passes its own (`AssistantDeps.player`,
`savedPlaces`, `route`, `here`, `parked`). Autobahn passes the same objects a tap uses: the player its playback keys press (`CarMediaKeys`) and the
saved places (`PlacesService`). The route is what the map app's notification says (`AppRoutes`), and `AndroidHere` is the only code that looks up a position.

**`MessagesPort`, `CallsPort`.** The app passes both (`AssistantDeps.messages`, `calls`), because it has the notification access.
[Its README](../app/README.md#messages-and-calls-for-the-assistant-banners) says how they work.

**`ContactsPort`, `TextingPort`: `ports.AndroidContacts`, `AndroidTexting`; `ports.AndroidTelecom` for the app's calls.** Contacts are read anew for each request and not kept. A text message goes through
`SmsManager` on the SIM the user set for texts, else the one for calls; with neither it isn't sent, and they are told why. Long ones go in parts, and each part's result is awaited, 15 s at most.
Android puts them in the phone's messages app. `placeCall`, `acceptRingingCall` and `endCall` are for the phone's own calls. Emergency numbers are recognized by Android, and 911 and 112 always.

**During a call** (`audio.CallFocus`) Android refuses the sound to every other app. A press of Talk then opens the microphone without asking for the sound, so that "answer" and "hang up" can be said, and
nothing is spoken. Whether the phone or the car lets another app hear the microphone meanwhile isn't known yet ([device checks](../docs/DEVICE_CHECKS.md#assistant-and-voice)).

**`PhoneControlsPort`, `AutobahnPort`.** The app's too (`AssistantDeps.phoneControls`, `autobahn`).

**`CalendarPort`: `ports.AndroidCalendar`.** Reads Android's `CalendarContract.Instances`, so repeating events come expanded, from every calendar the user shows, without declined and cancelled ones.
It writes through `Events`, and changes one time of a repeating event with an exception to it. Needs `READ_CALENDAR` and `WRITE_CALENDAR`, asked for on **Ready for the car** or, on the phone, at
the first question (`AssistantDeps.permissions`; null in the car). A new event gets no reminder, as Android adds none. Only the chosen calendar's id is stored. Tried on an emulator only.

**`Today`, `RailNavigator`, `OutcomeWatcher`, `PreferenceStore`: `ports.ClockToday`, `CallbackRailNavigator`,
`PollingOutcomeWatcher`, `PreferenceFiles`.** `ClockToday` takes the weekday from the clock and zone,
`CallbackRailNavigator` calls back into the app, and `PollingOutcomeWatcher` polls `ScreenEditor.outcome` until it isn't
pending (5 s). `LongTermMemoryFile` lives in `noBackupFilesDir`, uses `:assistant`'s `JsonFilePreferenceStore` format
and is written through `:vehicle`'s `StoreFiles.replace` (fsync before the rename). An unreadable file is set aside
(`.unreadable`, `-2`, ...) and never replaced; if it can't be moved, nothing is saved over it.

**`ConfirmationPort`: `ui.UiConfirmationPort` + the confirmation in both Talk panels.** States exactly what will happen,
with No and the affirmative answer ("Yes" or the verb, `ui.confirmVerb`) side by side. The user answers by touch on the
phone or car, or with Talk and a spoken yes or no. After 60 s without an answer it times out as No, and neither a tool's nor
the turn's bound cuts that wait short. The 60 s start again when the user opens Talk on the question or changes its message.
Stop and End answer No at once. Closing Talk, or Talk going off screen, answers nothing: the question is there again when Talk
is opened on either display. If the phone it was asked on is locked meanwhile (`AssistantDeps.questionLost`), it ends as not done.

## Search and places endpoint contracts

Web and places are set up separately. Each is **Off** (the web in new installs), a direct service or **My own server**
(`SearchMode.CUSTOM`, Autobahn's JSON). The web has one choice more, the key of the AI service (`SearchMode.SERVICE`). The page shows one way
for the web, the one that fits the service in use, with its price and one button that saves, turns on and tests (`WebSearchSetup`,
`SettingsIntent.UseWebSearch`). Everything else is under **All ways to search**. A custom address saved before this choice existed stays custom. OpenStreetMap for places needs no key. Every other service has
its own key in the vault, and Off keeps the settings. A saved key of a service that isn't chosen can be removed without
turning that service on. Nothing falls back to another service.

**A custom server's access token belongs to its address.** It can be saved only once the address is. Changing or clearing
the address removes the token first, and the new address is saved only when the token is verified gone. If that fails,
the old address stays and the page asks to remove the token again. The other kind's token isn't touched.

Turning one on lets the model search during Talk, more than once per request, and each search can cost money. A query
can contain words from the conversation and a named area. A places search also has the position, with two decimals, if the user asked for something near them or on their way. Results go back to the task
provider, marked as outside text.

| Direct service | Request | What is used |
| --- | --- | --- |
| [Tavily Search](https://docs.tavily.com/documentation/api-reference/endpoint/search) | `POST https://api.tavily.com/search`, bearer key, basic depth, up to 10 results, no generated answer or raw pages. News, a first day, a site, a country (not for news) and the person's language narrow it. With fewer than three pages in that language it searches once more in all of them | Title, URL, a bounded snippet and the date it was published, if Tavily knows it |
| [Tavily Extract](https://docs.tavily.com/documentation/api-reference/endpoint/extract) | `POST https://api.tavily.com/extract` with one address, for a page the phone got no text from. Only while Tavily is the chosen search | The page's text and date |
| [Claude's web search tool](https://platform.claude.com/docs/en/agents-and-tools/tool-use/web-search-tool) | `POST https://api.anthropic.com/v1/messages`, `x-api-key`, the saved model, `web_search_20250305` with one use and at most one site | Title, URL, page age, and the sentences it cites. Not what the model writes |
| [OpenRouter's search tool](https://openrouter.ai/docs/guides/features/server-tools/web-search) (beta) | The chat completions address, the saved model, `openrouter:web_search` with the Exa engine, one use and at most one site | Title, URL and excerpts from the annotations. Not what the model writes, and no dates: the service gives none |
| [Google Places Text Search (New)](https://developers.google.com/maps/documentation/places/web-service/text-search) | `POST https://places.googleapis.com/v1/places:searchText`, `X-Goog-Api-Key`, one page of at most 20 | The field mask: ID, name, address, Maps link and [regular opening periods](https://developers.google.com/maps/documentation/places/web-service/reference/rest/v1/places#OpeningHours). No holidays or exceptions; a schedule that can't be read is unknown |

All of them are limited to 400 characters of search words, 160 for the area, 15 s (18 s where a model searches, 8 s for one page) and a 4 MiB answer, with no redirects
and no retry, but for a country or language Tavily doesn't know: that search is sent once more without it. An error never repeats the service's own text.

**Searching with the key of the AI service** (`ports/ServiceSearch.kt`). The search is a request of its own: the search words, today's date, what narrows it and
fixed instructions, and nothing of the conversation. The key goes only to the service it was given for. The model's own sentences are thrown away, so
a snippet always has the page's words, and [scores and numbers can be checked](../assistant/README.md#searching-reading-and-showing-the-web) against it.
Read in the services' documentation on 30 December 2026, and never tried with a live service:

| Service | Works | Cost, besides the tokens | What it wants shown |
| --- | --- | --- | --- |
| Anthropic | Yes, with every current model, but only in the Messages API. The chat completions address has no such tool. An organization can have it turned off | $10 for 1,000 searches | The source of what is cited: the site is on every card |
| OpenRouter | Yes, with every model there. The tool is in beta, and the plugin before it is deprecated | $7 for 1,000 with Exa | Nothing |
| OpenAI | **Left out.** `gpt-6-luna` has it in the Responses API. It returns its model's words and no words of the pages, so no score could be checked. It wants links that can be pressed next to what is shown, and [the car has none](../DECISIONS.md) | $10 for 1,000 | Visible links that can be pressed |
| Google | **Left out.** Not in the free tier. The [terms](https://aistudio.google.com/docs/terms) want results unchanged, with nothing mixed in, and together with Google's own suggestions in HTML. A summary by the assistant is none of that | 5,000 a month free on a paid account, then $14 for 1,000 | Google's suggestions |

For these two, and any other address, the page offers Tavily: 1,000 searches a month free, without a credit card, then $8 for 1,000.

### Reading a page

`HttpsPageFetcher` does one GET, and `WebPages` decides what to do with the answer.

- **Where to:** `https` on port 443, at a name. No address in numbers, no name of a local network, no user or password. `http` becomes `https`.
  Every address the name has must be on the internet, and the one that was connected to is checked again before the first byte is sent, since a name can lead
  elsewhere a moment later. No proxy is used, because it would hide that.
- **Redirects:** at most five, each by the same rules.
- **What is sent:** `User-Agent: Mozilla/5.0` and the types it reads. No cookies, language, referrer or anything else.
- **Limits:** 2 MB (the rest is left out), 6 s to connect, 8 s of silence, 10 s in all. HTML and plain text only. Scripts don't run.
- **If there is next to no text,** or the site refuses the phone, Tavily gets one try, if it is the chosen search. An address that was
  refused for where it leads goes to nobody.

**The two checks in settings** need the assistant on and can be billed. Neither says how well a conversation works.

- **Test tool calling** sends one request that declares only `sample_number`. It passes only for exactly one call with 7
  and a finished answer within 20 s. Nothing is run.
- **Test connection** under a search service sends the fixed sample shown there and needs one usable result.

Before you distribute a build, check the direct services' current terms (for Google Maps: attribution, storage, and
passing results to a model), prices and key restrictions.

### Custom JSON

Both endpoints take a `POST` with `Content-Type: application/json` at an `https` URL (in debug builds also
`http://localhost/...` or `http://127.0.0.1/...`). `Authorization: Bearer <token>` is sent only if the user stored a
token for that address. A non-2xx or non-JSON answer, or one without the list, is reported as unavailable with that reason. Nothing is
repaired or guessed.

Web search request: `{"query": "why do leaves turn red", "limit": 5}`. If the search is narrowed, it also has any of `"news": true`, `"days": 7`,
`"site": "example.org"`, `"country": "US"` and `"language": "en"`; a server that doesn't know them can leave them out. Answer:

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

`published` (ISO-8601) or `published_at_ms` are optional. `snippet` should be the page's own words: scores are checked against it. A result without a title or an `http(s)` URL is dropped.

Places request: `{"query": "botanical gardens", "near": "Columbus, Ohio", "limit": 10}`. `near` may be null. If the user wants what is near them, it is, and
`"latitude"` and `"longitude"` (two decimals) are there. `"open_now": true` is there if the place should be open; Autobahn checks the hours itself too. Answer:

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
| Notification access | On Ready for the car or under Apps. Opting in inside Autobahn enables a disabled listener component; then turn on Android's switch, unless another listener of the app already has it | Playback state and play/pause for apps whose browser refuses Autobahn | Nothing by itself. This listener never reads notifications |
| Contacts | `READ_CONTACTS`, on Ready for the car | Finding who the user names | Up to five names that fit, with number and kind, if **Calls and contacts** is on. Never the list |
| Calls | `CALL_PHONE`, `ANSWER_PHONE_CALLS`, on Ready for the car | Placing, answering and ending calls | The same |
| Text messages | `SEND_SMS`, on Ready for the car. From Android 15 a sideloaded copy needs "Allow restricted settings" first | Sending a text message | The text goes to the carrier. The provider has it too, since the user dictated it |
| Messages | The app's notification listener, on Ready for the car | Reading and answering what waits in the notifications | The messages that were asked for, if **Messages** is on |
| Accessibility (assisted control) | On Ready for the car or under Apps. Opting in inside Autobahn enables a disabled service; then turn on Android's switch (for sideloads on 13+, "Allow restricted settings" first) | Operating apps that have the per-app control grant, on the phone and in windows | That app's screen text goes to the provider only if its separate screen-sharing grant is on |

With the assistant off, two user actions still do something. **Test connection** sends the stored key and a short
request to the endpoint the user entered. The settings **Apps** page lists installed apps from `PackageManager`; nothing
leaves the phone.

The provider also gets tool results: installed apps (package names and labels, up to 40 at a time, `installed_apps`), vehicle
readings (`vehicle_reading`), web results, and media and places unless the user keeps those on the phone (below). The context message names every
pane's app by package and label, whatever the sharing grant. Only screen _contents_ depend on the grant.

**What can I say?** (`settings/SayingsPage.kt`) shows what the tools say about themselves, while the assistant is on. A press puts a sentence into Talk's text field (`TalkIntent.Write`), because
the names in it are made up. What isn't set up is dimmed, and a press opens the page for it (`SettingsIntent.SetUp`).

**Each other thing has one page too:** Ready for the car, Apps, Privacy and When to ask, below. A page or switch that moves keeps its old name in `OwnPage.also` (`:assistant`), so that
the assistant still opens the right page for it.

**Apps** has the two opt-ins that go for all apps (using them, and seeing what plays) and each app. Control and screen sharing are separate per-app switches, both off by default;
turning on control turns on both, as a yes does. They are stored in the assistant settings
and read and written by `:assistant`'s `AppPermissions` through `AssistantSettingsStore.grantStore`. The store also keeps
which of them were turned off again.

**Ready for the car** (`settings/ReadyForCarPage.kt`) is where the user allows beforehand what features need from Android, because in the car nobody can be asked.
What is missing comes first, a card each; what is there is one line that opens. Register a `CarNeed` and it is on the page: in `ownNeeds` (`settings/CarNeeds.kt`) for a feature of this module, in `AssistantDeps.needs` for one of the app's. It names permissions, which Android
asks for one after another from one press, or an `AndroidSwitch`, for access that is turned on in Android's settings, or both. Features whose switch has the same `SharedAccess` share a card, on which the user unchecks what they don't want; one press
turns on Autobahn's own switch for each of the others and opens Android's once. `CarNeeds` finds the next step of each: ask, open the switch,
allow restricted settings in App info (after a try, as Android wants it), or App info when Android doesn't ask any more. Don't ask for a permission because of something done in the car.
A last row leads to **Apps**, where the one question per app can be answered beforehand.
`CarAudioPort` never asks: Talk ends with `PERMISSION_NEEDS_PHONE`, and `:app` says so aloud once per connection.

**When to ask** (`settings/AskingSettings.kt`) is where the user decides what the assistant asks about: three presets, and closed below them a
switch per topic, in one line. `AskingTopic.unasked` adds a second line to one that is off, if more follows from that than its label says. The choices are stored beside the grants (`AssistantSettings.asking`), never exported, and read by the gate at
each question. What can't be read asks. [`:assistant`](../assistant/README.md#when-to-ask) has the rules.

**Privacy** (`settings/SharingSettings.kt`) has everything about what goes where, and the recordings. First a switch for each kind of data a tool can bring in (`AssistantSettings.onPhone`, stored and
kept out of exports in the same way). A new kind of a built-in tool goes into `BuiltInToolNames.PRIVATE_DATA`, or its switch isn't shown; a test compares
the two. Turning one off is an End first, as for a shared screen. The page and the setup say what Google's free tier does with the data when the address
is Google's (`EndpointPolicy.isGoogle`). [`:assistant`](../assistant/README.md#what-stays-on-the-phone) has the rules.

Unless the user turns on [Record what happens](#recordings), this module never stores transcripts or conversations. It never stores sound or location, and never stores or sends screenshots or account data. Diagnostics are only `:assistant`'s numeric/enum metrics. For backups,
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

**Manual takeover.** The user's touch in that app ends the run and calls `session.manualTakeover`; the selection doesn't move.
In a window, Autobahn sees every finger and every press of the knob itself, so only that counts there. Events of the app don't: a
browser reports new text when it writes an address into its own bar. On the phone's own display a click or a long press that Autobahn
didn't cause (within 1 s, or while a slow app still answers one click) counts. A scroll and new text don't, because apps do both by
themselves. Accessibility doesn't report raw touches there without touch exploration, so a touch that produces no such event goes
unseen. A touch in the same app on another display doesn't stop the run.

**Pressing by touch.** Some apps, mostly those made for a television or that draw themselves, name their buttons but offer no click. In
a window (`AppPaneHosting.touches`) `Touchable` makes such a control one that can be clicked: a button, tab or the like, or anything with a
name that can have the focus. It gets one tap (`AppPaneHosting.tap`), which takes a finger's way into the window through the companion and meets
the same gate. The place is in the control, on the window and under nothing else: no other window, no other control. If there is none,
nothing is pressed. An ordinary click that the app refuses, or that nothing comes of within 1.2 s, is tried the same way, but not where
a second press could count twice (sending, switches, "Next").

- Everything else is as for any click: the same words decide whether it asks, and what it never presses stays out of reach. A control without
  a name isn't tapped while the screen has a password or payment control.
- A text field that takes text only with the focus is tapped first. A search field without an Enter of its own gets the
  keyboard's Enter key (`AppPaneHosting.enter`). Ctrl and L (`addressBar`) go only to a browser. A title to look up (`search`) goes to the
  app itself, if it [takes one from other apps](../windows/README.md#the-interface-iwindowscompanionaidl-call-by-call).
- A list can be filled anew between being read and being used. A child that is gone by then counts as gone (Android throws for it), and the walk looks again. A long name keeps its end, where many apps say what a press does.
- A slider is set by Android's own action for it, on the slider's own scale. A long press uses the control's own action if it has one. Otherwise, and for a drag, a finger goes in at free places of both controls (`AppPaneHosting.hold`).
- An app that draws its buttons itself is seen as a picture (`AppPaneHosting.picture`), and `touch` presses a place in it. Neither happens while something else is in front on that display, such as the
  Play Store's page for paying, or while Android reports a password or payment field. The app takes the picture from its own window's surface, once it stands still or after 1.8 s (`WindowPictures`).
- Android's question for a permission is the person's to answer. While it lies over an app, `reach` says so at once.
- Android keeps a copy of its list of windows in Autobahn's process. On a tablet that copy went on without the window of a running app after an update. If the display of a window isn't in it, the service sets its
  own `serviceInfo` again, which drops the copy, at most twice a second (`AssistedControlService`).
- An app that a window only links to is on the phone itself, where nothing is tapped.

**Store policy.** App stores restrict this use (Play prohibits autonomous actions for non-accessibility tools), and the
settings page says so.

**What it can operate.** An app running in a window, on that window's own display, also while a car display runs. An app
that a window only links to, while it is open in front on the phone itself.

For an app in a window, it reads `AccessibilityService.getWindowsOnAllDisplays()` (Android 11) for the display
`:windows` made for that window (`AppPaneHosting.window`, from `WindowHost.displayOf`). Its Back is the companion's Back
into that window, never the phone's. A run's token names the display, the window's attempt and the user's last touch, so
an app that was started again, moved or covered by a system screen ends the run.

A device may not report those displays to an accessibility service. There, and on Android 10, `app_action` returns
`UNSUPPORTED` with that reason (`ControlReasons.WINDOW_NOT_REPORTED`, `WINDOWS_NEED_ANDROID_11`). Once an app was seen in any window, the device does report them. An app that isn't
to be seen then hasn't come up yet: it gets up to 12 s, and the model is told to try once more.

**On, but not connected.** Android stops an app twice while it updates it, and its accessibility manager binds the service again in between. The second
stop can end that binding, and Android then waits for the service for good: it is on in the settings, and nothing is connected. On the tablet that
happened in one of three updates. `ServiceLink` tells this from a service that is off, by the setting behind the switch: Android's own query names connected
services only. After 5 s it is `STUCK`. Then `:windows`' companion [reconnects it](../docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off),
once per start. Without the companion, "Ready for the car" and the assistant say to turn it off and on again. Never disable the component to
mend it: Android then removes the service from its list, and the person's permission is gone.

**Event filter.** The service starts deaf. `AssistedControlHub` keeps the list of apps whose events it reports and
applies it whenever the service connects, so manual takeover still works if the service is turned on in Android's
settings after the apps were chosen.

**A run in progress** shows on both Talk surfaces ("Using <app> for you", `TalkUiState.controlling`). On the phone the
microphone is Stop while it lasts, in the car Back and a press beside the card end the run. App-action steps and handovers are counted in the session's metrics.

## The Talk panel

`TalkSurface` (phone) and `CompactTalkSurface` (car) are what stands in the card that the app lets out of its edge (`EdgePage`). Neither paints a background, and both are only as big
as what they say. `talkWidth` is how wide the card may be, and in the car the width follows what is in it in steps.

1. While nothing was said yet: up to four sentences that fit the moment, each to be pressed, and on the phone **What can I say?** (`ui/TalkExamples.kt`). The car shows
   three, or as many as fit whole, without scrolling, and answers a press aloud. For somebody who has never asked anything (`AssistantSettings.asked`) the card comes out
   by itself for this; later only when it is pulled out, or stays out after Start over.
2. The last exchange: on the phone what you said and the reply, with **Earlier** for what was before; in the car the reply alone, and what you said only until it comes. Under the
   reply stands what code saw each action do, but not a look-up that went well: its results or its answer are there (`ui.extraLines`).
3. A confirmation with its answers under it, in sight however long the question is, or a clarification. While a message is typed, and in large letters on a phone on its side, the
   answers scroll with it.
4. One problem sentence with at most one action.
5. What the microphone does (`StateLine`): the words as they are heard, how a question can be answered, or a word such as Listening, with three level bars while it is open. The phone has it in
   its one row at the foot, the text field with the microphone in it (`TalkField`).
6. On the phone, until the first request: whose microphone listens and who hears it (`voiceNote`).

| Control | When | Does |
| --- | --- | --- |
| Microphone in the phone's field ("Talk") | nothing in progress | `TalkIntent.Talk` |
| The same, filled with the accent ("Stop listening") | `REQUESTING`, `LISTENING`, `HEARING_SPEECH` | `TalkIntent.Talk`, as the edge's Talk: closes a capture that heard nothing, finishes an utterance |
| Stop glyph in its place ("Stop") | thinking, speaking, operating an app | `TalkIntent.Stop` |
| Send in its place | something is typed | `TalkIntent.Send` |
| Separate microphone during a spoken reply or a question | speaking, or a confirmation waits | `TalkIntent.Talk` through the normal permission and visibility checks |
| Start over, beside the field | a conversation exists, nothing is in progress and nothing is typed | `TalkIntent.End` (forgets the conversation) |
| The Talk key at the edge | always | `TalkIntent.Talk`. The car has no other microphone button |
| A press beside the card, Back | always | the host's close: `TalkIntent.Close` (cancels what runs, keeps the conversation) |

The rules are pure functions (`ui.talkButton`, `ui.canStartOver`, `ui.stateWord`). Test tags: `TAG_MAIN_BUTTON`, `TAG_START_OVER`. The level bars show the microphone's state, not its loudness (the state carries no
level), and stand still when Android's animations are off.

## The Talk lifecycle

Each layer has one owner. `:assistant`'s `Microphone` and `AssistantSession` own capture and work. `TalkController` maps
the Talk intents onto them. The app owns whether Talk is open and on screen and reports it
(`AssistantDeps.captureAllowed`, `AssistantRuntime.onTalkHidden`). The indicator (`TalkUiState.mic`) shows only the
`Microphone`'s own state.

| Event | Capture | Active work | History | Transient context |
| --- | --- | --- | --- | --- |
| `TalkIntent.Close` (the app's Close control, phone Back, car Back key) | released at once | cancelled; a spoken reply stops. A turn that waits for an answer goes on waiting, in silence | kept | kept, with a waiting confirmation |
| `TalkIntent.Rest` (Talk closes by itself: nothing is left to do, say or read) | stays closed | nothing runs; if something does after all, as Close | kept | kept, with the last request's steps and a recording |
| `TalkIntent.Stop` | released | cancelled; a spoken reply stops | kept | kept; a confirmation is dismissed |
| `TalkIntent.End` | released | cancelled | cleared | cleared |
| `onDisconnect` (car link lost) | released (phone and car) | cancelled | kept | kept; a confirmation is dismissed |
| `onReconnect` (same or new car session) | stays closed | nothing restarts | kept | kept |
| `onTalkHidden` (rotation, recreation, background, car's own screen) | released; Talk refused while hidden | kept; the reply is spoken | kept | kept, with a waiting confirmation |
| Permission lost (recognizer error, `onMicPermissionRevoked`, `SecurityException`) | released; `ERROR` with a plain message; no retry | cancelled if capture was open | kept | kept |
| Provider removed while listening or working | released (the surface hides the indicator then) | cancelled | kept | kept |
| `TalkIntent.Talk` while a confirmation waits | opens for a yes or no | kept: the question stays until it is answered (Stop answers No) | kept | kept |

**Confirmations** appear inside the Talk panel, on the phone (56 dp answers) and on the car (76 dp), and are answered by
touch or voice. Code writes exactly what will happen, the gate asks, and only Yes runs it. An in-app step names the
control by its label and the app by its name, even with screen sharing off, since that text stays on the phone. After a
spoken request, the phone's voice reads the question aloud. Talk pressed while one waits listens for yes or no
(`:assistant`'s `SpokenAnswer`). If the microphone can't open, Talk says so (`TalkNotice.CONFIRMATION_PENDING`). Stop answers
No at once, and so do 60 s without an answer. A press in the first 0.4 s of a question is ignored, because it was meant for
what stood there before.

**A question about a message** (`ConfirmationUi.draft`) shows who gets it, their number or app, and the whole text, with
**No**, **Change** and **Send**. On the phone, Change turns the text into a field. In the car, it opens the microphone for the
new text, or for what to change in it. `TalkIntent.Answer` brings back the text that stood on the screen, and that is what is sent.

**A question that outlives Talk.** The turn that asked waits with it. Nothing listens or speaks while Talk is closed, and the
edge shows Talk as busy. If nobody comes back, the turn ends and the conversation says why nothing was done. What a question is
about stays the display it was asked on, wherever it is answered; the next request is about the display Talk is open on.

**Cards.** A result's `Card` (`:assistant`'s `tool/Card.kt`) is drawn in `ui/TalkCards.kt` by its shape, never by the tool's
name: rows, facts (one large value, a countdown, or lines of a name and a value) or a text. The phone keeps every card in the
conversation, and a newer one with the same `about` replaces the old one. The timers' card is drawn anew whenever the timers change, also from
their own window (`TalkController`). The car shows the last one. Card text is drawn as plain
text. A press on a card's button (`TalkIntent.Press`) runs its tool through the gate without asking the model. Buttons that
don't fit beside each other with whole words stand below each other. For the knob, a long text has a stop every three lines.

### Sounds and other audio

Autobahn computes its short sounds (`audio.TalkTones`; no audio files): one before the microphone opens, one when it
is closed, and a low one when Talk couldn't listen. A soft one repeats every 2 s while the
assistant works on a spoken request ([when](../assistant/README.md#what-is-heard-of-a-turn)); it plays as one long sound, so that music and the
car's radio go quieter once and not with every note. Another comes before something Autobahn says by itself. The microphone (and "Listening")
waits for the first one to end, at most 1.2 s, so it isn't recognized as speech. They use the same route as a reply:
this phone's output or the car's reply channel. Turn them off with "Talk sounds" in Settings, Assistant, Voice (on by
default). Nothing sounds when another app or a call took the audio, or while the phone rings (`AssistantDeps.ringing`).

`TalkSounds` owns them on every route, for Talk and anything else in the app that opens the
microphone or speaks. `:app` also plays them around a dictated reply and lets each end before it reads a message aloud
(`AssistantRuntime.sounds`). A later sound replaces an earlier one, except that a closing sound never covers an opening
one, because something else is listening by then.

| Meanwhile | The phone's audio (`AudioFocus`) | The car's own audio (`:link`) |
| --- | --- | --- |
| Listening, phone or car | paused; it comes back as soon as listening ends | up to the car while its microphone is open |
| A sound, a reply | lowered during a reply and the sound of work | asked to lower it, or once to pause it; given back afterwards |
| A call, or another player | takes the audio: listening or the reply ends (`FOCUS_LOST`) | takes the channel: the reply ends |
| Talk during a call | refused (`FOCUS_DENIED`) | |

A reply in the car counts as finished when the car has had time to play it (`PcmSink.drain`), not when the last packet
was sent. That way its end isn't cut off, and a microphone that opens for the answer doesn't hear it.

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

### Phone microphone with the app in the background

Capture opens only while a Talk surface is open and on screen (`captureAllowed`), and is released when it goes off
screen. On the phone, that means Autobahn's activity is in the foreground, where `RECORD_AUDIO` is usable. Talk on the
car surface, while the phone is locked or Autobahn is behind another app, uses the **car's** microphone (supplied
audio), never the phone's.

A car that offers no microphone gets no Talk: it says "Couldn't use your car's microphone." and never opens the phone's. Only the
simulated car uses the phone's microphone, with Autobahn possibly in the background, where Android may not let the recognizer
record. [tools/voice.py](../tools/README.md#requests-by-voice) gives it a microphone and speaker of its own, in debug builds only. No `microphone` foreground-service type is added; see [assistant policy](../DECISIONS.md#assistant).
[Check 5](../docs/DEVICE_CHECKS.md#assistant-and-voice) covers both.

## Recordings

**Record what happens** (`settings/RecordingSettings.kt`, `AssistantSettings.record`) is off by default and never exported. While it is on, `JournalFiles` is the sink of
[`:assistant`'s journal](../assistant/README.md#the-journal). It writes a file per conversation into `noBackupFilesDir/assistant-journal/`, a line per entry, on a thread of its own.

- **A turn never waits for it.** `put` only hands over. More than 2,000 waiting entries are left out and counted in the file. A line is with Android once it is written, so a killed app
  loses only what still waited, normally nothing or a line. If the app crashes, the exception is written last.
- **It stays bounded:** 14 days and 100 MB, oldest files first, checked whenever a file begins. After 8 MB a conversation goes on in another file (`….2.jsonl`), which can be read by itself.
- **A full phone** (less than 200 MB free) or a failed write ends the recording, turns the switch off and shows why on the page. Nothing else notices.
- **Turning it off keeps the files.** **Delete recordings** removes all of them and the copy that was shared last. A tap on one opens Android's share sheet. That works on the phone only:
  the car display has no settings pages.
- **The first line of a file** says the version, the commit if the build has it (release builds made from a normal checkout do; otherwise the install time tells builds apart), Android, the display, the settings without any key, and what is allowed or missing.
- **Pictures** of an app's screen would go into a folder beside the file, with its name without `.jsonl`. Counting, pruning, deleting and `assistant_log.py pull` already take that folder along.

`AssistantDeps.journal` is the host's `Journal`, so that the app can note what comes by itself: announcements, timers, reminders and automations.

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
| `TalkIntent.Close` | someone or something closes Talk |
| `TalkIntent.Rest` | Talk closes by itself, because it is done |
| `onPaneTapped(pane)` | a tap selects a pane |
| `onManualTakeover(pane)` | a touch lands in an app pane (stops control, keeps the selection) |
| `onMicPermissionRevoked()` | on resume, if the permission is gone |
| `setMicMutedByPolicy()` | calls |

`AssistantSettingsScreen` handles Android's Back on its own sub-pages: like the arrow, it returns to the main page. On
the main page Back is the host's.

Also pass `captureAllowed` = "Talk is open on a surface that is on screen", and use `assistant.rail` for
Home/Back/Talk/Stop. The UI reads only `MaterialTheme`, so inside the app's `AutobahnTheme` it follows day, night and
high contrast. `AssistantTheme` supplies the same tokens elsewhere.

**What the app passes today:** `focus` (Home's focused app pane) and `showAgain` (`HomeController.showAgain`: a new
attempt for a window's app, on the display Talk was last opened on, so "try again" works after an app failed to appear), but no
`panes` (Home's pane runtime is private to `HomeController`). `app_action` therefore takes a window's attempt from
`AppPaneHosting` (see [Assisted control](#assisted-control-shipped-opt-in-off-by-default)).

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
