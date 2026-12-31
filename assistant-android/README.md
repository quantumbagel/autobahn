<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:assistant-android`: Android ports, Talk and settings for `:assistant`

An Android library, package `dev.quantumbagel.autobahn.assistant.android`. It depends on `:assistant` (and through it `:core` and
`:vehicle`), AndroidX, Compose Material 3 and `androidx.media`, and never on `:app`, `:car` or `:link`. [What has been
tested](../docs/TESTED.md) is tracked in one place. To check it:

```sh
./gradlew --offline :assistant-android:testDebugUnitTest :assistant-android:lintDebug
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

[Debug](src/debug/) and [release](src/release/) supply different build policies. [Local tests](src/test/) cover provider connections,
credentials and audio; [device tests](src/androidTest/) try this device's own speech recognition.

## Setting up Talk

In **Settings → Assistant**, choose the service and paste its key. **Save, test and turn on** (`SettingsIntent.Connect`) stores both,
sends one short request that can be billed, and turns the assistant on only if that passes. The request declares one tool and carries the
model's [`reasoning_effort`](../assistant/README.md#provider-compatibility-caveats), as every request does, so a model that only takes
plain text fails here and not on the first request.

`settings/ModelChoices.kt` lists the suggested models, with the date they were checked on the services' own pages; they aren't looked up
from an account. No service is chosen for the user. Under each stands what it costs and what happens to the data (`TaskPreset.terms`). A
key belongs to the address it was entered for: switching service removes the old key before the address changes.

Android's speech recognition hears the user and Android's speech engine reads the replies; the provider gets text. There is
[one voice path](../DECISIONS.md#assistant).

## What each port implementation does

### Model provider and network

**`provider.VaultChatProvider`** uses one `ChatCompletionsProvider` per endpoint and model. The vault is opened for each request, so no
config holds the key. Without a key or a usable setup nothing is sent.

**`provider.UrlConnectionHttpPort`**: plain HTTP works only to `localhost` or `127.0.0.1` with a path, and **only in debug builds**. No
redirects and no retry. 10 s to connect, 45 s for a silent read, 4 MiB for a body, 256 KiB for a line, 16 MiB for a stream.

**`AssistantPlatform.offline`** is true only if Android has no network for the app, or a suspended mobile one. A Wi-Fi without internet
counts as a network, because the provider can be a server on it.

**`provider.CredentialVault` + `KeystoreSecretCipher`**: AES-256-GCM with a non-exportable Keystore key per credential, in a sealed file
in `noBackupFilesDir/assistant/`. A credential is opened only inside `use { }` and the buffer is wiped afterwards. Removal is
**verified**: key and file are read back gone, or you get a typed `RemovalUnverified` and the key isn't used.

**`provider.ConnectionTester`** gives a typed result that never contains the key or the body. It works while the assistant is off.

### Audio

**On the phone** (`audio.PhoneAudioPort`): Android's `SpeechRecognizer` and `TextToSpeech`.

- The on-device recognizer comes first. If it lacks the language, the installed recognition service takes over for that
  language. The Talk surface says which is in use.
- The recognizer gets at most 50 names it may hear. **Only the on-device recognizer gets them**, because an installed
  service may send what it is given to its servers.
- Each utterance gets a new recognizer, because destroying it is what guarantees release. Late callbacks are dropped by token.
- `RECORD_AUDIO` is asked on the first Talk only, never without a recognizer, and never in the car (`PERMISSION_NEEDS_PHONE`).

**In the car** (`audio.CarAudioPort` + `PipedPcmRecognizer` + `FileSynthesizer`):

- Microphone PCM goes into a pipe whose read end is `RecognizerIntent.EXTRA_AUDIO_SOURCE`. The read end must stay open
  until the recognizer is done: closing it right after `startListening` is too early.
- The session is **segmented** (`EXTRA_SEGMENTED_SESSION`). On the one tablet tried, an ordinary session decoded supplied audio and then
  delivered no words. The audio is handed over at most six times as fast as speech, with a second of silence at the end: given all at
  once, that recognizer dropped what followed a pause.
- If the on-device recognizer lacks the language, the installed service gets the same audio from its beginning. If a stretch of speech is
  lost, or words come from a recognizer that hasn't read the audio, nothing is acted on.
- `audio/SpeechDetector.kt` finds the end of a request in 20 ms windows of 16 kHz PCM. After three seconds the quietest recent 100 ms can
  raise the threshold, so that steady road noise counts as quiet. It ends after a pause of 1.5 s, 7 s without any speech, or 30 s. After
  400 ms of quiet it says so (`onQuiet`), and the [first request](../assistant/README.md#what-is-heard-of-a-turn) can go out. The numbers
  haven't been measured in a car.
- Replies go through `synthesizeToFile`, one sentence at a time, because the real WAV header is written last, which a pipe can't take.
  Files are deleted, and leftovers are removed at start. The car doesn't say how far it has played, so which sentence was heard is worked
  out from the length of the sound.
- Autobahn never opens the phone's microphone for a car Talk. A recognizer that ignores the supplied source could still open it on its
  own; [the voice checks](../docs/DEVICE_CHECKS.md#assistant-and-voice) show whether one does.

**During a call** (`audio.CallFocus`) Android refuses the sound to every other app. Talk then opens the microphone without asking for the
sound, so that "answer" and "hang up" can be said, and nothing is spoken.

### Apps, media and navigation

**`ports.AndroidAppCatalog`** lists launcher activities and media browser services via `<queries>`, without `QUERY_ALL_PACKAGES`. Don't
add `MATCH_DEFAULT_ONLY`; it hides most apps. What an app is for (`AppKindLookup`) is its category, else what it opens. Hosting is read
at every call. An app counts as "media browsable" only after its service has accepted Autobahn.

**`ports.AndroidMediaCatalog`** connects with `MediaBrowserCompat` and calls `search` only.

- Play, pause and skip go to the app's active session first, as media keys, because some players ignore `transportControls`.
- Playback is read through notification access or the open connection. Otherwise it is `UNKNOWN`, never inferred.
- If an active app gives no results but says it plays by name (`ACTION_PLAY_FROM_SEARCH`), the answer is `MediaSearchResponse.ByName`:
  it can be played, but wasn't found, so the result says so.

**`ports.IntentNavigation`, `MapLinks`, `MapHost`:**

- A map window on the display that asked comes first. Otherwise the phone opens a link in the map app that guides already or that the user
  chose, or Android's default.
- During a car session nothing opens on the phone's own screen. Behind the phone's lock a place goes to a window or nowhere.
- A link replaces the route that runs, so `MapLinks` gives an app all of a route or nothing. `MapLinks.takes` says what each takes: Google
  Maps nine stops, tolls, highways and ferries; Waze the last three; others neither. Written from the makers' documentation, unverified on
  a device. Organic Maps' route link needs a starting point, so only its place and search links are used.
- It reports the typed `NavigationShown` and never reports guidance as observed.

**`ports.OpenPlaces`** finds places without a key. It loads squares of the map (`TileId`, zoom 14) from OpenFreeMap, at most 4 at a time,
and picks the places out itself, a ring at a time until nothing beyond could be nearer. Hours, addresses and cuisines come from other
servers, by the places' numbers and within 3.5 s, or the answer says that they aren't known:

1. **Private.coffee's Overpass server.** On 31 December 2026 about half of all requests got error 504, "too busy", within 0.4 s. Several machines answer there, and some
   refuse. It made no difference how small the question was or which limits it named. After some 20 requests in 40 s it refused all (429). It asks for ten seconds of rest, and gets them.
2. **Nominatim,** only where the first one fails, with one `/lookup` for each search. [Its policy](https://operations.osmfoundation.org/policies/nominatim/) allows **one request a second for all users
   of an app together**, and an app has to be able to stop without an update. A phone keeps to one a second for itself, and after a 403, 418 or 429 it doesn't ask again for a day. Nothing counts all users together.

Who enters the address of their own Overpass server (Settings, Assistant, Search) has it asked instead of both. OpenFreeMap's terms are about maps to look at and
don't mention a search like this one. **Ask OpenFreeMap and Nominatim's operators, and tell Private.coffee, before a release that many people install.**

**`ports.WeatherServices`**: Open-Meteo for forecasts and names of towns, and the US National Weather Service for warnings. Elsewhere than in
US time zones the answer about warnings is null, which the tool never tells as "none". Open-Meteo's limits (10,000 calls a day) count by
address and application. Ask them before a release that many people install. [What each service
gets](../docs/PRIVACY_AND_SECURITY.md#weather-and-places-near-you).

**`ports.WebPages`** over `HttpsPageFetcher` gets a page and keeps the text ([below](#reading-a-page)).

### Ports supplied by the app, and the rest

The app passes `player`, `savedPlaces`, `route`, `here`, `parked`, `messages`, `calls`, `phoneControls`, `autobahn` and `pageOpener` in
`AssistantDeps`, the same objects a tap uses. [Its README](../app/README.md#messages-and-calls-for-the-assistant-banners) says how messages
and calls work.

- **`ports.AndroidContacts`, `AndroidTexting`, `AndroidTelecom`.** Contacts are read anew for each request and not kept. A text message goes
  through `SmsManager` on the SIM set for texts, else the one for calls; each part's result is awaited, 15 s at most. Emergency numbers are
  recognized by Android, and 911 and 112 always.
- **`ports.AndroidCalendar`** reads `CalendarContract.Instances`, so repeating events come expanded, and writes through `Events`. Only the
  chosen calendar's id is stored. Tried on an emulator only.
- **`LongTermMemoryFile`** and the other JSON files are written through `:vehicle`'s `StoreFiles.replace`. An unreadable one is set aside
  (`.unreadable`, `-2`, ...) and never replaced; if it can't be moved, nothing is saved over it.
- **`ui.UiConfirmationPort`** states exactly what will happen, with No and the affirmative answer side by side. After 60 s without an answer it
  is No. Stop and End answer No at once. Closing Talk answers nothing: the question is there again when Talk is opened.

## Searching the web

`SearchServices` asks one service, and no other one if that fails. By default (`WebSearch.AI_KEY`) it is the AI service, with the key that is there anyway, so nobody has to set anything up. The page
says what that costs and who gets the search words. **OpenAI's and Google's keys can't do it, and neither can a server of one's own.** Then the page says so and offers the other two, and the model
is told that there is no search. The person can also turn it off.

| Service | Request | What is used |
| --- | --- | --- |
| [Claude's web search tool](https://platform.claude.com/docs/en/agents-and-tools/tool-use/web-search-tool) | The Messages API, `claude-haiku-5-5`, `web_search_20250305` with one use | Title, URL, page age, and the first 150 characters of each passage it cites. Not what the model writes |
| [OpenRouter's search tool](https://openrouter.ai/docs/guides/features/server-tools/web-search) (beta) | `anthropic/claude-haiku-5.5`, `openrouter:web_search` with the Exa engine, one use | Title, URL and excerpts. Not what the model writes, and no dates |
| [SearXNG](https://docs.searxng.org/dev/search_api.html), on the person's own server | A form with `format=json` | Title, URL, its line or two of the page, and the date if known, which it rarely is |
| [Tavily Search](https://docs.tavily.com/documentation/api-reference/endpoint/search) | Basic depth, up to 10 results, no generated answer. With fewer than three pages in the person's language it searches once more in all of them | Title, URL, a bounded snippet, the date if known |
| [Tavily Extract](https://docs.tavily.com/documentation/api-reference/endpoint/extract) | One address, for a page the phone got no text from. Only while Tavily is the chosen search | The page's text and date |

All are limited to 400 characters of search words, 15 s (18 s where a model searches, 8 s for one page) and a 4 MiB answer, with no
redirects. An error never repeats the service's own text.

**Searching with the key of the AI service** (`ports/ServiceSearch.kt`) is a request of its own, with nothing of the conversation. The service's small model always searches,
whatever model answers: it found the same, for a quarter of the price. Its own sentences are thrown away, so a snippet always has the page's words, and [scores and numbers can be
checked](../assistant/README.md#searching-reading-and-showing-the-web) against it. Claude's was tried through a proxy, OpenRouter's never:

| Service | Works | Cost, besides the tokens |
| --- | --- | --- |
| Anthropic | Yes, but only in the Messages API. An organization can have it turned off | $10 for 1,000 searches |
| OpenRouter | Yes, in beta | $7 for 1,000 with Exa |
| OpenAI | **Left out.** It returns its model's words and no words of the pages, so no score could be checked. It wants links that can be pressed next to what is shown, and [the car has none](../DECISIONS.md) | $10 for 1,000 |
| Google | **Left out.** The [terms](https://aistudio.google.com/docs/terms) want results unchanged, together with Google's own suggestions in HTML | 5,000 a month free on a paid account, then $14 for 1,000 |

**SearXNG** (`ports/SearxngSearch.kt`). The address is `https`, with or without `/search` at its end. The access is optional, and it goes to that address only: `name:password` becomes basic authentication, anything
else a bearer token. A new address removes it first. SearXNG answers in JSON only if its `settings.yml` lists it:

```yaml
search:
  formats: [html, json]
```

Without that it answers 403, and Autobahn says what to change. It also says when its limiter refuses (429), and when its engines are paused, which happens after some searches: DuckDuckGo and others then want to see a person.
Its lines about a page are short. Reading the first three pages by itself with every search was tried and taken out again: 14 questions had the same answers without it, because the model has a page [read](#reading-a-page) where it needs one.

**Tavily** gives 1,000 searches a month for free, then takes $8 for 1,000. Its [terms](https://www.tavily.com/terms) let it keep the searches and train AI on them, which the page says. They also forbid telling others how well it performs, so
don't write that down here. Before you distribute a build, check the services' current terms, prices and key restrictions.

### Reading a page

`HttpsPageFetcher` does one GET, and `WebPages` decides what to do with the answer.

- **Where to:** `https` on port 443, at a name. No address in numbers, no name of a local network, no user or password. Every address the name
  has must be on the internet, and the one that was connected to is checked again before the first byte is sent. No proxy is used, because it
  would hide that. At most five redirects, each by the same rules.
- **What is sent:** `User-Agent: Mozilla/5.0` and the types it reads. No cookies, language, referrer or anything else.
- **Limits:** 2 MB, 6 s to connect, 8 s of silence, 10 s in all. HTML and plain text only. Scripts don't run.
- **If there is next to no text,** Tavily gets one try, if it is the chosen search. An address that was refused for where it leads goes to
  nobody.

## What each setting and permission enables

[Privacy and security](../docs/PRIVACY_AND_SECURITY.md#over-the-internet) says what each one sends, and to whom. With the assistant off there is no
session, HTTP port, recognizer, speech engine, media connection or accessibility listener; only **Test connection** still does something.

| Step | How | What it enables |
| --- | --- | --- |
| Assistant on + provider | Settings, Assistant | Typed conversation and all data tools |
| Microphone | `RECORD_AUDIO`, asked on first Talk | Speech in, spoken replies |
| Notification access | The row for it on Setup enables a disabled listener component and opens Android's switch. Not needed if another listener of the app has the access | Playback state, and play and pause for apps whose browser refuses Autobahn. This listener never reads notifications |
| Contacts | `READ_CONTACTS` | Finding who the user names |
| Calls | `CALL_PHONE`, `ANSWER_PHONE_CALLS` | Placing, answering and ending calls |
| Text messages | `SEND_SMS`. From Android 15 a sideloaded copy needs "Allow restricted settings" first | Sending a text message |
| Messages | The app's notification listener | Reading and answering what waits in the notifications |
| Accessibility (assisted control) | Turning the assistant on enables a disabled service, so that Android lists it by the time the row on Setup opens the switch (a copy opened as a file needs "Allow restricted settings" first) | Operating apps that have the per-app control grant |

The app's page Settings, Setup is where the user allows all of this beforehand, because in the car nobody can be asked.
Register a `CarNeed` and it has a row there: in `ownNeeds` (`settings/CarNeeds.kt`), or in `AssistantDeps.needs` for one of the app's. It names
permissions, an `AndroidSwitch`, or both, and when something would use it: what nothing uses has no row. Don't ask for a permission because of
something done in the car.

The per-app switches for control and screen sharing are on the app's own page among the host's settings (`SettingsIntent.SetGrant`), both off by default; turning on control turns on both.
**When to ask** (`settings/AskingSettings.kt`) has eleven topics, each a switch or a few choices ([rules](../assistant/README.md#when-to-ask)); a choice that can't be read
asks. **Privacy** (`settings/SharingSettings.kt`) has a switch for each kind of data a tool can bring in
([rules](../assistant/README.md#what-stays-on-the-phone)), and the recordings. A new kind of a built-in tool goes into
`BuiltInTools.PRIVATE_DATA`, or its switch isn't shown. A page or switch that moves keeps its old name in
`OwnPage.also`, so that the assistant still opens the right one.

Unless the user turns on [Record what happens](#recordings), this module never stores transcripts or conversations. It never stores sound or
location, and never stores screenshots or account data.

## Assisted control (shipped, off until Android allows it)

`AssistedAppControl` works through `AssistedControlService`. It reads a bounded tree of a granted app's windows (120 nodes, depth 30), on the
phone's display or the display its Autobahn window runs on (`getWindowsOnAllDisplays()`). App stores restrict this use (Play
prohibits autonomous actions for non-accessibility tools).

**What it refuses:** everything while a permission prompt is on that display. That is the user's to answer, so `:assistant`'s loop ends as well.

**Fields for passwords and cards** are read and typed into as others are. Android tells a password as dots, and `UiNode.shows` compares them by their number.

**What pays asks.** A button that says it pays gets `SPEND_MONEY`, and so does one without a name that only takes touches, on a page that pays or takes a card. Entries in a menu or dialog over the app and a row in the phone's
calling app are judged by what they do.

**Finding the target.** Each act re-reads its node. If the node only moved, it is used when exactly one node in that window still looks the
same; otherwise nothing is done and the model gets the new screen. After an act it waits up to 1.2 s for a first change, then for 350 ms without
one, at most 4 s. Oversized input is refused, never cut.

**Manual takeover.** The user's touch in that app ends the run and calls `session.manualTakeover`. In a window, Autobahn sees every finger and
every press of the knob itself, so only that counts. A click that Android reports by itself doesn't, and the recording says why.

**Pressing by touch.** Some apps, mostly those made for a television or that draw themselves, name their buttons but offer no click. In a window
such a control gets one tap (`Touchable`, `AppPaneHosting.tap`) through the companion and the same gate, in the control and under nothing else.
An ordinary click that nothing comes of within 1.2 s is tried the same way, but not where a second press could count twice.

- A text field that takes text only with the focus is tapped first. Ctrl and L go only to a browser. A title to look up goes to the app itself, if
  it [takes one from other apps](../windows/README.md#the-interface-iwindowscompanionaidl-call-by-call).
- An app that draws its buttons itself is seen as a picture (`AppPaneHosting.picture`), and `touch` presses a place in it. Neither happens while
  something else is in front on that display, or while Android asks for a permission.
- Android keeps a copy of its list of windows in Autobahn's process, which on a tablet went stale after an update. If a window's display isn't in
  it, the service sets its own `serviceInfo` again, which drops the copy.
- A child that is gone between reading and using a list makes Android throw. It counts as gone, and the walk looks again.

**On, but not connected.** Android stops an app twice while it updates it and binds the service again in between. The second stop can end that
binding, and Android then waits for the service for good. On the tablet that happened in one of three updates. After 5 s `ServiceLink` is `STUCK`,
and `:windows`' companion [reconnects it](../docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off), once per start.
Never disable the component to mend it: Android then removes the service from its list, and the person's permission is gone.

**Android 13 and 14 don't list a service that an app has just enabled.** Their accessibility manager looks again only when an app changes as a whole, so
`AssistedControlService.offer` switches the app between two states that both mean "enabled". From 15 on Android looks by itself.

**Where a device reports no windows** of other displays, `app_action` returns `UNSUPPORTED` with that reason. The service starts
deaf: `AssistedControlHub` applies the list of apps whose events it reports whenever it connects.

## The Talk panel

`TalkSurface` (phone) and `CompactTalkSurface` (car) are what stands in the card that the app lets out of its edge (`EdgePage`). Neither paints a
background, and both are only as big as what they say. They show, as needed: sentences that fit the moment, the last exchange with what code saw each
action do, a confirmation or a clarification, one problem with at most one action, and what the microphone does.

The phone's one row at the foot is a text field with the microphone in it, which is Stop while something runs and Send while something is typed. The
car's only microphone button is the edge's Talk key. The rules are pure functions (`ui.talkButton`, `ui.canStartOver`, `ui.stateWord`).

**Cards.** A result's `Card` is drawn in `ui/TalkCards.kt` by its shape, never by the tool's name. A newer one with the same `about` replaces the
old one. A press on a card's button (`TalkIntent.Press`) runs its tool through the gate without asking the model.

## The Talk lifecycle

`:assistant`'s `Microphone` and `AssistantSession` own capture and work. `TalkController` maps the Talk intents onto them. The app owns whether Talk
is open and on screen and reports it. The indicator (`TalkUiState.mic`) shows only the `Microphone`'s own state.

| Event | Capture | Active work | History | Transient context |
| --- | --- | --- | --- | --- |
| `TalkIntent.Close` (Close, Back) | released at once | cancelled; a spoken reply stops. A turn that waits for an answer goes on waiting, in silence | kept | kept, with a waiting confirmation |
| `TalkIntent.Rest` (Talk closes by itself) | stays closed | nothing runs; if something does after all, as Close | kept | kept |
| `TalkIntent.Stop` | released | cancelled; a spoken reply stops | kept | kept; a confirmation is dismissed |
| `TalkIntent.End` | released | cancelled | cleared | cleared |
| `onDisconnect` (car link lost) | released (phone and car) | cancelled | kept | kept; a confirmation is dismissed |
| `onReconnect` | stays closed | nothing restarts | kept | kept |
| `onTalkHidden` (rotation, background, car's own screen) | released; Talk refused while hidden | kept; the reply is spoken | kept | kept, with a waiting confirmation |
| Permission lost | released; `ERROR` with a plain message; no retry | cancelled if capture was open | kept | kept |
| Provider removed while listening or working | released | cancelled | kept | kept |
| `TalkIntent.Talk` while a confirmation waits | opens for a yes or no | kept until it is answered | kept | kept |

**Confirmations** are answered by touch or voice. Code writes exactly what will happen, the gate asks, and only Yes runs it. A press in the first 0.4 s
of a question is ignored, because it was meant for what stood there before. A question about a message shows who gets it and the whole text, with **No**,
**Change** and **Send**; `TalkIntent.Answer` brings back the text that stood on the screen, and that is what is sent.

**The microphone and the background.** Capture opens only while a Talk surface is open and on screen (`captureAllowed`). Talk on the car surface uses the
**car's** microphone, never the phone's, and a car that offers none gets no Talk. Only the simulated car uses the phone's, and
[tools/voice.py](../tools/README.md#requests-by-voice) gives it one of its own in debug builds. No `microphone` foreground-service type is added; see
[assistant policy](../DECISIONS.md#assistant).

### Sounds and other audio

Autobahn computes its short sounds (`audio.TalkTones`; no audio files): before the microphone opens, when it closes, when Talk couldn't listen, and a soft
one every 2 s while the assistant works on a spoken request, played as one long sound so that music goes quieter once. The microphone waits for the first
one to end, so it isn't recognized as speech. Nothing sounds while the phone rings or another app took the audio. `TalkSounds` owns them on every route.

| Meanwhile | The phone's audio (`AudioFocus`) | The car's own audio (`:link`) |
| --- | --- | --- |
| Listening, phone or car | paused; it comes back as soon as listening ends | up to the car while its microphone is open |
| A sound, a reply | lowered during a reply and the sound of work | asked to lower it, or once to pause it; given back afterwards |
| A call, or another player | takes the audio: listening or the reply ends (`FOCUS_LOST`) | takes the channel: the reply ends |

A reply in the car counts as finished when the car has had time to play it (`PcmSink.drain`), not when the last packet was sent.

### Failures: what the user sees and hears

Every turn ends in a terminal state with capture released, and nothing retries by itself. The surface shows the sentence for the failure's kind
(`ui.failureText`) with at most one action (`ui.failureAction`: Try again or Open settings), and a voice turn says one short line (`:assistant`'s
`FailureWords`). No sentence contains a status code or an exception's text; the connection test shows the HTTP status under "Details". A 404 says that the
address or model wasn't found and opens the settings, because models shut down.

## Recordings

**Record what happens** (`settings/RecordingSettings.kt`) is off by default and never exported. While it is on, `JournalFiles` is the sink of
[`:assistant`'s journal](../assistant/README.md#the-journal). It writes a file per conversation into `noBackupFilesDir/assistant-journal/`, a line per
entry, on a thread of its own.

- **A turn never waits for it.** More than 2,000 waiting entries are left out and counted in the file.
- **It stays bounded:** 14 days and 100 MB, oldest files first. After 8 MB a conversation goes on in another file (`….2.jsonl`).
- **A full phone** (less than 200 MB free) or a failed write ends the recording, turns the switch off and shows why on the page.
- **Turning it off keeps the files.** **Delete recordings** removes all of them and the copy that was shared last.
- **Autobahn's own keys aren't in it,** also if a service says one back: `CredentialVault.takenOutOf` goes over each line. Nothing else is taken out.
- **The first line of a file** says the version, the commit if the build has it, Android, the display, the settings without any key, and what is allowed
  or missing.

`AssistantDeps.journal` is the host's `Journal`, so that the app can note what comes by itself: announcements, timers, reminders and automations.

## Wiring it into the app

`:app`'s `AppContainer` creates it with `AssistantAndroid.create(context, editorScope, AssistantDeps(...))` and shows `TalkSurface`, `CompactTalkSurface` and
`AssistantSettingsScreen`.

**Threading.** `editorScope` must run on the dispatcher that owns `:core`'s `ScreenEditor`, which isn't thread-safe. You can call every `AssistantRuntime`
entry from any thread; calls are posted in order onto that dispatcher. `OwnerThreadSpeechInput`/`Output` make every `SpeechRecognizer` and `TextToSpeech`
call on the main thread.

| Call | When |
| --- | --- |
| `onEditorReady()` | Home has opened its store |
| `onDisconnect()/onReconnect()` | the car link drops or returns |
| `onTalkHidden()` | the Talk surface goes off screen without being closed |
| `TalkIntent.Close`, `TalkIntent.Rest` | someone or something closes Talk; Talk closes by itself, because it is done |
| `onPaneTapped(pane)` | a tap selects a pane |
| `onManualTakeover(pane)` | a touch lands in an app pane (stops control, keeps the selection) |
| `onMicPermissionRevoked()` | on resume, if the permission is gone |
| `setMicMutedByPolicy()` | calls |

Pass `captureAllowed` = "Talk is open on a surface that is on screen".

`AssistantPlatformSeam` (`src/debug`; the `src/release` variant returns the platform unchanged) lets a device test build the phone's audio port from fakes.
The app never sets it.
