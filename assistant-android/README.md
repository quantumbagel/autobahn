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
[one voice path](../DECISIONS.md#assistant). **Provider and key → Session usage** shows requests, latency, local turns, rate limits and
tokens. It doesn't estimate a bill.

## Saved workflows

After a task, say or type **Remember that as Workbench**. For a sequence across turns, use **Start recording workflow Workbench**, give
the requests, then **Finish recording** ([commands](../assistant/README.md#remembering-a-workflow)). **Assistant → Memory** lists,
previews, renames and forgets them, and the [ways through apps](../assistant/README.md#ways-that-are-known) that worked. Names and steps
are never added to model instructions.

`S27_LiveWindowTasksTest#savedWorkflowReplaysWithFreshText` in `:app` tries one on a device without a provider, with `-e offlineWorkflow
true` and optional `-e probeRunner true`. It needs App windows and the probe, and can change Undo history.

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

- The on-device recognizer comes first (Android 12+). If it lacks the language, the installed recognition service takes over for that
  language. The Talk surface says which is in use.
- On Android 13+ the recognizer gets at most 50 names it may hear. **Only the on-device recognizer gets them**, because an installed
  service may send what it is given to its servers.
- Each utterance gets a new recognizer, because destroying it is what guarantees release. Late callbacks are dropped by token.
- `RECORD_AUDIO` is asked on the first Talk only, never without a recognizer, and never in the car (`PERMISSION_NEEDS_PHONE`).

**In the car** (`audio.CarAudioPort` + `PipedPcmRecognizer` + `FileSynthesizer`):

- Microphone PCM goes into a pipe whose read end is `RecognizerIntent.EXTRA_AUDIO_SOURCE` (**Android 13+**). The read end must stay open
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
and picks the places out itself, a ring at a time until nothing beyond could be nearer. Hours, addresses and cuisines come from
Private.coffee's Overpass server by the places' numbers, within 2.5 s or not at all. OpenFreeMap's terms are about maps to look at and
don't mention a search like this one. **Ask them, and tell Private.coffee, before a release that many people install.**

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

## Search and places endpoint contracts

Web and places are set up separately. Each is **Off** (the web in new installs), a direct service or **My own server**
(`SearchMode.CUSTOM`). The web can also use the key of the AI service (`SearchMode.SERVICE`), and places OpenStreetMap (`SearchMode.OPEN`,
the default). Every other service has its own key in the vault. Nothing falls back to another service.

A custom server's access token belongs to its address. Changing the address removes the token first, and the new address is saved only when
the token is verified gone.

Turning one on lets the model search during Talk, more than once per request, and each search can cost money. Results go back to the task
provider, marked as outside text.

| Direct service | Request | What is used |
| --- | --- | --- |
| [Tavily Search](https://docs.tavily.com/documentation/api-reference/endpoint/search) | Basic depth, up to 10 results, no generated answer. With fewer than three pages in the person's language it searches once more in all of them | Title, URL, a bounded snippet, the date if known |
| [Tavily Extract](https://docs.tavily.com/documentation/api-reference/endpoint/extract) | One address, for a page the phone got no text from. Only while Tavily is the chosen search | The page's text and date |
| [Claude's web search tool](https://platform.claude.com/docs/en/agents-and-tools/tool-use/web-search-tool) | The Messages API, the saved model, `web_search_20250305` with one use | Title, URL, page age, and the sentences it cites. Not what the model writes |
| [OpenRouter's search tool](https://openrouter.ai/docs/guides/features/server-tools/web-search) (beta) | The saved model, `openrouter:web_search` with the Exa engine, one use | Title, URL and excerpts. Not what the model writes, and no dates |
| [Google Places Text Search (New)](https://developers.google.com/maps/documentation/places/web-service/text-search) | One page of at most 20 | The field mask: ID, name, address, Maps link and [regular opening periods](https://developers.google.com/maps/documentation/places/web-service/reference/rest/v1/places#OpeningHours) |

All are limited to 400 characters of search words, 15 s (18 s where a model searches, 8 s for one page) and a 4 MiB answer, with no
redirects. An error never repeats the service's own text.

**Searching with the key of the AI service** (`ports/ServiceSearch.kt`) is a request of its own, with nothing of the conversation. The
model's own sentences are thrown away, so a snippet always has the page's words, and [scores and numbers can be
checked](../assistant/README.md#searching-reading-and-showing-the-web) against it. Read in the services' documentation on 30 December 2026,
and never tried with a live service:

| Service | Works | Cost, besides the tokens |
| --- | --- | --- |
| Anthropic | Yes, but only in the Messages API. An organization can have it turned off | $10 for 1,000 searches |
| OpenRouter | Yes, in beta | $7 for 1,000 with Exa |
| OpenAI | **Left out.** It returns its model's words and no words of the pages, so no score could be checked. It wants links that can be pressed next to what is shown, and [the car has none](../DECISIONS.md) | $10 for 1,000 |
| Google | **Left out.** The [terms](https://aistudio.google.com/docs/terms) want results unchanged, together with Google's own suggestions in HTML | 5,000 a month free on a paid account, then $14 for 1,000 |

For these two, and any other address, the page offers Tavily: 1,000 searches a month free, then $8 for 1,000. Before you distribute a build,
check the direct services' current terms (for Google Maps: attribution, storage, and passing results to a model), prices and key
restrictions.

### Reading a page

`HttpsPageFetcher` does one GET, and `WebPages` decides what to do with the answer.

- **Where to:** `https` on port 443, at a name. No address in numbers, no name of a local network, no user or password. Every address the name
  has must be on the internet, and the one that was connected to is checked again before the first byte is sent. No proxy is used, because it
  would hide that. At most five redirects, each by the same rules.
- **What is sent:** `User-Agent: Mozilla/5.0` and the types it reads. No cookies, language, referrer or anything else.
- **Limits:** 2 MB, 6 s to connect, 8 s of silence, 10 s in all. HTML and plain text only. Scripts don't run.
- **If there is next to no text,** Tavily gets one try, if it is the chosen search. An address that was refused for where it leads goes to
  nobody.

### Custom JSON

Both endpoints take a `POST` with `Content-Type: application/json` at an `https` URL (in debug builds also `http://localhost/...` or
`http://127.0.0.1/...`). `Authorization: Bearer <token>` is sent only if the user stored a token for that address. A non-2xx or non-JSON
answer, or one without the list, is reported as unavailable. Nothing is repaired or guessed.

Web search request: `{"query": "why do leaves turn red", "limit": 5}`. If the search is narrowed, it also has any of `"news": true`,
`"days": 7`, `"site": "example.org"`, `"country": "US"` and `"language": "en"`. Answer:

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

`published` (ISO-8601) or `published_at_ms` are optional. `snippet` should be the page's own words: scores are checked against it. A result
without a title or an `http(s)` URL is dropped.

Places request: `{"query": "botanical gardens", "near": "Columbus, Ohio", "limit": 10}`. `near` may be null. If the user wants what is near
them, it is, and `"latitude"` and `"longitude"` (two decimals) are there. `"open_now": true` is there if the place should be open; Autobahn
checks the hours itself too. Answer:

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

`id`, `name` and an `http(s)` `source_url` are required. `status` is `open`, `closed` or `unknown`. Times are `HH:MM`; `24:00` may close, and
`+1` marks the next day (`"02:00+1"`). A weekday that is missing or malformed is **unknown** for that day only.

## What each setting and permission enables

[Privacy and security](../docs/PRIVACY_AND_SECURITY.md#over-the-internet) says what each one sends, and to whom. With the assistant off there is no
session, HTTP port, recognizer, speech engine, media connection or accessibility listener; only **Test connection** and the list of installed
apps on the **Apps** page still do something.

| Step | How | What it enables |
| --- | --- | --- |
| Assistant on + provider | Settings, Assistant | Typed conversation and all data tools |
| Microphone | `RECORD_AUDIO`, asked on first Talk | Speech in, spoken replies |
| Notification access | Opting in inside Autobahn enables a disabled listener component; then Android's switch, unless another listener of the app already has it | Playback state, and play and pause for apps whose browser refuses Autobahn. This listener never reads notifications |
| Contacts | `READ_CONTACTS` | Finding who the user names |
| Calls | `CALL_PHONE`, `ANSWER_PHONE_CALLS` | Placing, answering and ending calls |
| Text messages | `SEND_SMS`. From Android 15 a sideloaded copy needs "Allow restricted settings" first | Sending a text message |
| Messages | The app's notification listener | Reading and answering what waits in the notifications |
| Accessibility (assisted control) | Opting in inside Autobahn enables a disabled service; then Android's switch (for sideloads on 13+, "Allow restricted settings" first) | Operating apps that have the per-app control grant |

**Ready for the car** (`settings/ReadyForCarPage.kt`) is where the user allows all of this beforehand, because in the car nobody can be asked.
Register a `CarNeed` and it is on the page: in `ownNeeds` (`settings/CarNeeds.kt`), or in `AssistantDeps.needs` for one of the app's. It names
permissions, an `AndroidSwitch`, or both. Features with the same `SharedAccess` share a card. Don't ask for a permission because of something
done in the car.

**Apps** has the per-app switches for control and screen sharing, both off by default; turning on control turns on both.
**When to ask** (`settings/AskingSettings.kt`) has a switch per topic ([rules](../assistant/README.md#when-to-ask)); a choice that can't be read
asks. **Privacy** (`settings/SharingSettings.kt`) has a switch for each kind of data a tool can bring in
([rules](../assistant/README.md#what-stays-on-the-phone)), and the recordings. A new kind of a built-in tool goes into
`BuiltInToolNames.PRIVATE_DATA`, or its switch isn't shown; a test compares the two. A page or switch that moves keeps its old name in
`OwnPage.also`, so that the assistant still opens the right one.

Unless the user turns on [Record what happens](#recordings), this module never stores transcripts or conversations. It never stores sound or
location, and never stores screenshots or account data.

## Assisted control (shipped, opt-in, off by default)

`AssistedAppControl` works through `AssistedControlService`. It reads a bounded tree of a granted app's windows (120 nodes, depth 30), on the
phone's display or the display its Autobahn window runs on (`getWindowsOnAllDisplays()`, Android 11). App stores restrict this use (Play
prohibits autonomous actions for non-accessibility tools), and the settings page says so.

**What it refuses.** These are left to the user. `:assistant`'s loop hands over, and this module refuses them as well:

- password fields (flag or input type)
- fields for card or account details (by hint, description or id, in seven languages)
- buttons whose whole label pays ("Pay $12", "Place order")
- any permission prompt on that display

"Subscribe" or "Buy now" on a screen stops nothing, but pressing it needs confirmation. So do entries in a menu or dialog over the app, and a
row in the phone's calling app.

**Finding the target.** Each act re-reads its node. If the node only moved, it is used when exactly one node in that window still looks the
same; otherwise nothing is done and the model gets the new screen. After an act it waits up to 1.2 s for a first change, then for 350 ms without
one, at most 4 s. Oversized input is refused, never cut.

**Manual takeover.** The user's touch in that app ends the run and calls `session.manualTakeover`. In a window, Autobahn sees every finger and
every press of the knob itself, so only that counts there. On the phone's own display a click or a long press that Autobahn didn't cause counts; a
touch that produces no such event goes unseen.

**Pressing by touch.** Some apps, mostly those made for a television or that draw themselves, name their buttons but offer no click. In a window
such a control gets one tap (`Touchable`, `AppPaneHosting.tap`) through the companion and the same gate, in the control and under nothing else.
An ordinary click that nothing comes of within 1.2 s is tried the same way, but not where a second press could count twice.

- A text field that takes text only with the focus is tapped first. Ctrl and L go only to a browser. A title to look up goes to the app itself, if
  it [takes one from other apps](../windows/README.md#the-interface-iwindowscompanionaidl-call-by-call).
- An app that draws its buttons itself is seen as a picture (`AppPaneHosting.picture`), and `touch` presses a place in it. Neither happens while
  something else is in front on that display, or while Android reports a password or payment field.
- Android keeps a copy of its list of windows in Autobahn's process, which on a tablet went stale after an update. If a window's display isn't in
  it, the service sets its own `serviceInfo` again, which drops the copy.
- A child that is gone between reading and using a list makes Android throw. It counts as gone, and the walk looks again.

**On, but not connected.** Android stops an app twice while it updates it and binds the service again in between. The second stop can end that
binding, and Android then waits for the service for good. On the tablet that happened in one of three updates. After 5 s `ServiceLink` is `STUCK`,
and `:windows`' companion [reconnects it](../docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off), once per start.
Never disable the component to mend it: Android then removes the service from its list, and the person's permission is gone.

**Where a device reports no windows** of other displays, and on Android 10, `app_action` returns `UNSUPPORTED` with that reason. The service starts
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

**Adding app tools.** Pass `AssistantDeps(extraTools = listOf(MyTool()))`. They join the same registry as the built-ins, so the same gate applies. A
built-in name, a duplicate or an invalid tool makes `AssistantDeps(...)` throw.

`AssistantPlatformSeam` (`src/debug`; the `src/release` variant returns the platform unchanged) lets a device test build the phone's audio port from fakes.
The app never sets it.
