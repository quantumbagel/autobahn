<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Autobahn decisions

Project choices, the reasons for them and the [questions still open](#open-questions). A decision says what we intend, not
what has been tested; that's in [docs/TESTED.md](docs/TESTED.md).

- [Product and scope](#product-and-scope) · [App windows](#app-windows) · [Dashboard](#dashboard)
- [Architecture](#architecture) · [Transport](#transport) · [Projection](#projection)
- [Driving state](#driving-state) · [Automations](#automations) · [Assistant](#assistant)
- [Privacy and release](#privacy-and-release) · [Performance and evidence](#performance-and-evidence)
- [Open questions](#open-questions)

## Product and scope

- **One APK, two displays.** We need both a local Home on a phone or tablet and interactive projection onto a compatible
  car's factory screen. During projection the phone stays available for settings and Stop. Neither mode requires AI. The
  simulated receiver is a development tool, not a substitute for projection. The product isn't complete until both modes and
  independent third-party apps have been demonstrated on their intended hardware.
- **Autobahn, 2026-12-26.** The Android ID is `dev.quantumbagel.autobahn`. Read and write only Autobahn's own replay
  timeline format.
- **Independent and publicly buildable.** No AARE fork, copied protocol implementation, Raspberry Pi target or dependency on
  a private checkout. Anyone must be able to build, simulate and test without a car, account or secret. Record derived
  behavior and its source in the module's provenance file.

## App windows

**Required by default, 2026-12-26.** Windows must hold real, independent apps that keep their state and support input, audio
and voice operation. A shortcut, widget, screenshot, mirror or imitation doesn't count. Ordinary Android apps can't host
arbitrary apps this way, so the companion is a prerequisite. Since 2026-12-31 there is no other way to show an app, in the
code and in what is stored either: while App windows is off, one that is asked for is refused with how to turn it on.

- Wait for a live connection before Home. No skip or shortcut-only dashboard. On loss, Turn off,
  reboot or update, show setup on the phone and directions on the car display. Resume the previous destination on
  reconnection. Keep Stop, Android's Home-app chooser and crash recovery reachable.
- The user starts the companion from the same APK, through Shizuku or a computer over `adb`. No boot hook, background start,
  persistent installer, root or disabled lock screen.
- **Android 13 is the minimum, 2026-12-31.** The shell user may make trusted displays from 13 on. On 12 and 12L the companion connected, setup let
  people through, and then every app failed. Without a trusted display an app does run there, but Android refuses it the keyboard, which opens on the
  phone instead: no use in a car. An app that installs and then can't do anything is worse than one that doesn't install
  ([runs](docs/evidence/app/emulator-api31-36-20261231/README.md)).
- **Then Home, without a question, 2026-12-31.** A stored certificate says that somebody uses Autobahn in a car, since no car connects without one. While nothing is
  open, one line on Home leads to what isn't set up: first the car, which can be put away, then the assistant.
- **One Setup page, 2026-12-31.** A row for each thing that is still missing, with what it is for and a button at its side, gone once it is there. What nothing would use yet has
  no row. Below them is only App windows, whose page can end it. Two pages, a list of what is done and a second round of the first steps answered the same question.
- **Autobahn doesn't open when charging starts, 2026-12-31.** Android lets only the home app do that, and as the home app it is there anyway.
- **Starting again, 2026-12-29.** Once the user has turned App windows on, the setup page starts the companion again through
  Shizuku without a tap, while the page is in front. Repeating a tap after every restart and update added no consent.
  Turn off holds until the user turns it on. One automatic try, then a tap, unless the companion had run for a minute.
- The companion runs as the shell user, serves only the verified Autobahn caller and acts only on its own panes. Check the
  target, pane generation and input permission at the time of each operation. Never grant permissions or expose a general
  shell. See the [trust model](docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off), and
  questions [5](#5-target-policy), [6](#6-public-displays) and [9](#9-shizuku-exposure) for what's still undecided.
- **The one setting the companion writes, 2026-12-30.** It may reconnect Autobahn's own accessibility service after an update, by taking its entry
  out of Android's list and putting it back. Only an entry that is there, only when Android is stuck with it, once. Autobahn can't do it itself:
  Android takes the permission away from an app that disables its own service. It restores what the person chose and grants nothing.
- **Apps in the car behind the phone's lock, 2026-12-30.** As with CarPlay: Autobahn asks once for each car whether it may be used while
  the phone is locked. With a yes that car works from then on right after it connects. The [reasons](#4-locked-phones) are with the question
  it settles.

## Dashboard

- **Apps stand still,** since 2026-12-29. One shell for car, tablet and phone: apps, a narrow edge with six places, and sets of windows that keep themselves. Every gesture has a button, a press on a line or a key that
  does the same. Back closes one level at a time, what lies on top first, and Escape on a keyboard is Back.
- **While a line is dragged, the live surfaces keep their size,** and the edit waits until it rests, so a catch doesn't save a passing position. Cover only the resize, because a display can show incomplete frames while
  changing size.
- An app is one app, whichever sets it is in. Closing it closes it everywhere; nothing else closes an app.
- A new installation opens nothing. **Home with nothing open is the Apps page,** without sets, because a set ends with its last window.
- The time opens notifications and Exit. Everything else is in Settings on the phone, and the edge only shows a sign when the connection has a problem. No background pictures: the field between the windows is one tone, so that
  their corners can be drawn on it.
- **No widgets, 2026-12-29.** Every window is an app. The edge has the time, the next turn, music, calls and notifications, and Talk does the rest, for a simpler product and less code to keep working. No small video
  window yet.
- **An app that doesn't open says so in its window, 2026-12-31,** with the reason and what can be done there. No notice repeats it.
- **No page for destinations, 2026-12-30.** Talk and automations go to saved places, and a place shared from another app can be saved or gone to. Sharing one again under its name corrects it; renaming and removing one is left to Talk.
  A route goes to a map window on the same display. The car opens one if none is there. On the phone it goes to the app that is guiding already, else to the one chosen by asking Talk, else to Android's default app. Where
  somebody went isn't kept, 2026-12-31: a place is saved when they say so.
- **One look, 2026-12-31.** One theme and one text size for the phone and every car. Automatic follows the phone's day and night, and in a car the car's night signal. The accent is one green, icons grow with the text, and Android's bars are hidden on
  Home, where a swipe brings them back. The edge goes left or right by choice, and along the bottom only by itself, on an upright display. Settings have one page for all of that, and no picture of it: the page shows it.
- Phone and car each own their sets, edge position, Undo and open pages. Saved layouts are shared and open as sets. A car opens as it was left; an automation can switch its layout when it connects. Keep missing apps in saved layouts and offer a
  repair; don't silently change the layout.
- **An app asked for by voice, or opened to show something, gets a window it can be used in,** else a set of its own. A tap still puts it beside the others.
- **One yes for notifications, 2026-12-31.** It covers which app has a message, calls on the car display, the next turn, reading and answering by the assistant, and seeing and controlling what plays. Android gives all of it with
  one access, and five switches over one access were hard to tell apart. The sentence above the button names all five, wherever it is asked for, and says that passengers see and hear it and what goes to the AI service.
  `BannerAccess` is its only owner. The price: nobody can have one of them and refuse another. What is left for that is muting an app, which ends its alerts, its calls, its next turn and the reading of its messages.
- **How much a message shows is one choice** for phone and car, 2026-12-31: only the app (the default), who wrote, or all of it, also of messages Android marks private. While
  the phone is locked it goes by whether the car [is allowed](#4-locked-phones): others show only the app. Opening a message needs its app, and so the unlock.
- **An alert opens where its app opens, 2026-12-31.** The icon can be pulled out to a place.
- **Each app has one page, 2026-12-31:** its alerts, its text size, whether the assistant may use it and gets its screen. Two lists of the same apps were one too many. Window shape and frame rate are automatic.
- Talk acts on the display where it was opened. An automation runs on the car's display while one is connected, else on the phone's. [Design](docs/DESIGN.md) specifies the controls, sizes and motion.

## Architecture

- **One owner per feature.** Keep `:core`, `:vehicle`, `:link` and `:assistant` Android-free. Use adapters in the module
  that sees both sides. Touch, voice and automation go through `ScreenEditor.submit`; one renderer draws the
  phone, car and preview. Extend registries rather than introducing a general plugin runtime: an
  assistant tool is a class and its registration, a car reading a descriptor. There's no slot for extensions. See the
  [ownership map](docs/ARCHITECTURE.md#ownership-rule).
- **Keep platform integration in the Android modules.** The adopted app draft connected sensors, link lifecycle,
  cross-display intents and Back to the app. We left out the parts that duplicated `:car`.
- **Keep startup independent of optional services.** Load the saved dashboard without waiting for a provider, network,
  notification access or car identity. App windows still gates access to the normal dashboard. Keep simulators, probes,
  experiments and test-only policies out of production builds.

## Transport

**Decided 2026-12-17.** Implement the phone protocol in pure Kotlin in `:link`, using the platform `SSLEngine`, a small
protobuf reader/writer and `:headunit-sim` as the deterministic receiver. Don't vendor the existing unpublished Rust crates;
they have no public build.

Reconsider JNI only if **all** of the following hold:

1. The Rust sources and patches are GPL-3.0-or-later, and we've checked the licenses of the
   [protocol sources](link/PROVENANCE.md).
2. The code is public and pinned, with reproducible Gradle and CI builds using pinned Rust and NDK versions per ABI.
3. The boundary carries bytes and plain events only. No native I/O, threads, clocks or Android calls. Kotlin retains USB,
   whole-frame writes, session lifetime, cancellation, rendering, input and audio.
4. Differential tests feed identical byte streams to both engines before any switch.

## Projection

- Android accessory handling, the foreground service, video and audio stay in `:car`. A single session owns the connection.
  Wireless setup is manual, and the user approves pairing and network selection. No unattended or locked wireless start.
  Offer a switch to USB; don't take over silently. See [connection behavior](car/README.md).
- For the wireless bootstrap protocol, accept known major versions 1, 4, 5 and 6; reject mismatches explicitly. Echo an
  offered channel selection without claiming measured radio support. Bound messages and fields, serialize reports and
  redact failures. The [protocol sources and uncertainties](link/PROVENANCE.md) don't prove compatibility.
- Wait for video focus without timing out the session. Build video output only when first requested. On focus loss,
  suspend drawing and touches; on return, send configuration and a sync frame. This saves encoder work at the cost of
  starting it after the receiver switches. [Video focus](car/README.md#waiting-for-the-cars-screen-video-focus).
- A production receiver needs a projection certificate and private key it accepts, separate from any AI credentials.
  Never extract, share, bundle or commit one. A locally generated self-signed identity is only for receivers that
  accept it. The Keystore-backed vault does not require authentication on every use so USB can start while locked after
  first unlock. That start alone unlocks no app: see [locked phones](#4-locked-phones). See [release blockers](STATUS.md#release-blockers).

## Driving state

**Decided 2026-12-23; motion clarified 2026-12-24.** Driving state informs displays and automations. It must not restrict
anything the user asks for, including settings, app launches, touch, video, typing, editing, assistant output and motion.
The checks that asked about it and always said yes are gone since 2026-12-31; don't add one.
We still check permissions, opt-ins, confirmations, device lock, layout fit and allowed targets. Test interactions only in
simulation or parked.

- Never assume Park on connection, stale data, missing gear or zero speed alone. Accept positive evidence only from a
  trusted source, and contrary evidence from any source. A dropped link is not off-trip; wait for surface release.
- Stamp signals and link events at receipt on the same monotonic clock used by monitoring and automation. A slow worker
  must not make old evidence fresh.
- Resolve gear delivery by explicit per-car setting, learned behavior, built-in table, then undetermined. Periodic gear
  expires after 2 s. On-change and undetermined cars may retain a trusted Park only on a continuously live link with
  observable movement data and no contradiction. A lapse needs a fresh Park report. See the
  [Park rule](vehicle/README.md#the-park-rule) and questions 1, 2 and 12 below.

## Automations

- Rules are local, deterministic, previewable and approved before execution. The person approves each rule. Asking the
  assistant for one is that approval, unless they want to be asked first ([When to ask](#assistant)): it says what the rule does, and "undo that" deletes it.
- **Three simple conditions, no formulas, 2026-12-31.** Only while parked or driving, only at some times or on some days, only if a reading is above or below a level; all of them count. The assistant, the editor, the stored rule and
  what is approved say them the same way. A rule can open an app, switch layout, play, pause or navigate, and runs at most once a minute. A state, time or reading nobody knows never lets one run.
- “Whenever I park” requires positive driving evidence in the same session, then verified Park for the dwell. A sensor
  gap neither fires nor disarms it. Require fresh evidence after the gap and another drive before firing again.
- `open_app` requires an available window. Without one it fails with the reason and changes nothing. It goes where a tap on
  the app would.
- Persist enabling changes before applying them. A failed pause, deletion or approval withdrawal still stops the rule
  in memory; warn that it may return on restart and offer Retry. Preserve execution claims across recovery rather than
  replaying an action that might already have happened. See [storage](vehicle/README.md#storage-rule-changes-the-run-ledger-and-their-files).

## Assistant

**Basics**

- **Off by default.** Voice and text share one session. Providers are replaceable, and credentials are bound to the chosen service. No account comes with a
  suggested model, and a saved model never changes without a press. Say who receives data and what may cost money.
- **One voice path, 2026-12-30.** Android's speech recognition hears, the chosen AI service gets text, and Android's speech engine reads the replies. Three ways to
  listen (Gemini Live and duplex Talk were the others) meant three sets of faults. Autobahn itself sends no sound to any service.
- **Talk is as big as what it says.** A card beside its key, as CarPlay's assistant is, without a header, a cross or a second microphone. Who hears the microphone is said
  in Talk on the phone until the first request, and on the Voice page at any time.
- **Talk is on the phone's edge before the assistant is set up,** because nobody would look in the settings for something they don't know of. It listens to nothing then.
  Whoever set it up and turned it off doesn't see it, and the car display has it only while the assistant is on.
- **Each thing has one place in the assistant's settings:** what Android allows on Autobahn's **Setup**, what goes to the provider on **Privacy**, what the assistant may do in which app
  on that app's page in Settings, Apps.
- **Android's permission is the only switch for using apps and for what plays,** decided 2026-12-31. A second one of Autobahn's asked the same thing twice. Android lists the two services only after a press on their card,
  and each app keeps its own permission.
- **No settings for how it answers,** decided 2026-12-31: a few sentences, shown and spoken as they come. Who wants it shorter tells it to remember that.
- **The tools say what can be said.** The page "What can I say?", Talk's examples and the answer to "What can you do?" come from the tools themselves, because a list kept beside
  them would be wrong with the next tool. An example is sent as soon as it's pressed, so none has a made-up name in it or loses anything.
- **What happens can be recorded, by a switch that is off.** A recording holds everything that explains a turn, also what stays from the provider, on this phone only and bounded.
  Only Autobahn's own keys are never in it. Nothing sends it anywhere.

**In the car**

- **The phone is away.** Everything there works by voice, touch or knob, and no question or permission waits for the phone. What a feature needs from Android is allowed beforehand,
  on **Setup**. A missing permission is said once in the car, with where to allow it.
- **Nothing pressed on the car display opens on the phone,** because nobody would see it until the drive is over. **Open on phone**, **Install** and App windows' setup are only on the
  phone's own screen. Answering a call is up to the calling app, which may still show its own screen on the phone.
- **The assistant changes only the display Talk was opened on.**
- **A route opens in the car during a session, never on the phone's screen,** also when it is asked for on the phone. Only **Go on this phone** for a shared place, and an automation set to
  the phone, still open it there, because somebody chose exactly that.
- **No web page is opened on the car display.** The companion opens links for maps only, on purpose, and Android drops Autobahn's own start without a word while it isn't in front on the phone.
  The text is read out, summed up or shown instead.
- **The microphone opens on a press of Talk, and once by itself for the answer to the assistant's own question,** because each "Which one?" meant finding the button again. The question belongs
  to something the person has just asked by voice, was heard to its end, and Talk is open on a display that is on screen. It closes after 8 s without a word. After four replies in a row that ask
  something, it waits for a press, so that a radio can't keep a conversation going. Never for a question that came from a message, a page or an announcement, and never after a
  restart, a reconnect or Stop.
- One microphone owner at a time. Never silently open capture. Stop cancels work; End also clears transient context. No background phone-microphone service for car Talk. Never replay a tool action after
  reconnection or treat a receipt as success.

**When it asks**

- **It asks only about what does harm, and the person can change that.** Decided 2026-12-30. Dangerous is what loses or gives away something for good: sending, calling, deleting, replacing, forgetting, and
  using an app nobody named, which shares its screen. So are calendar changes, because people want to hear of those first, and closing the car display, because the way back takes the phone or its cable.
  The rest happens, is told, and can be taken back where that is possible. A new kind asks until it is sorted into one side. The person chooses among eleven topics, 2026-12-31. A topic can hold both sides, and by default only its dangerous
  part asks. Turning a question off removes the question, not a check, a permission
  or the report.
- **What always asks:** spending money, and sending or calling when the text or the recipient didn't come from the person's own words. Leave Android's permission dialogs to the person.
- **A stranger's text brings the question back.** Once the model has read a web page or a message, a route, music, an automation, something to remember or closing everything asks, unless the person's own words
  asked for it. A search that repeats private text asks too. Words from public pages never do, because an assistant that asks all the time gets its questions turned off.
- **A locked phone makes no difference to when it asks,** decided 2026-12-30. In the car it is nearly always locked. Whoever can speak in the car can therefore have done what isn't asked about.
- **What can't be taken back is announced where it isn't asked about:** for messages and calls, who and what first, then five seconds for "stop" or Cancel.
- **Naming an app is permission to use it, and to read its screen.** Decided 2026-12-30. Apps about money or passwords, an app nobody named and one the person turned off still ask, the first the first time only. The player that code finds for "play
  some jazz" counts as named. The price: what is read there goes to the provider without a word about it at that moment.
- **An unknown button asks where it could do harm:** in chats, shops, ride and money apps, once per app and request. **Not in the beta** (`cautiousInApps = false`): there it asks only about buttons that say they send, call, buy,
  delete or change an account. The careful mode is built and tested, and comes back for the release. A press is judged for the real control that takes it, again after every yes, and is never repeated where it could order
  or send twice.
- **What decides who sees, hears or may do something isn't changed by voice.** Anyone in the car can speak, and a stranger's text can steer a model. So private data, When to ask, permissions, keys, App windows, which messages
  show and apps behind the lock are set by hand on the phone. How things look and read, and whose messages come up, can be changed by voice, because each can be set back.

**What the AI service gets**

- **Private data may go there, and the person decides by kind.** Decided 2026-12-30, because the assistant is of little use without messages, places or a calendar. Each kind has a switch, on by default, and the page names
  the service. With a switch off the phone tells the result in code's words, and the service learns only that it did and whether it worked. Turning one off clears the conversation. App screens keep their permission per app.
- **Nothing is hidden, masked or refused because of what it says.** Decided 2026-12-31, in place of holding back login codes, card numbers, pages for passwords and payments, and addresses as memories: the owner wants no censoring in 0.1.0, and may add
  some later. A message, an app's screen and a recording are what they are, on screen, by voice and at the AI service. A password or payment field is one like others, and Android shows most passwords as dots. What the person's switches keep on the
  phone stays there, and paying, sending and deleting ask as before. The price: a code or a card number reaches the service when a request needs that message or screen, and is in a recording that somebody shares.
- **An event's notes and guests go there only when a question needs them.** Decided 2026-12-31. They make requests longer, and whoever sent the invitation wrote the notes. Notes can be added by voice. Inviting people can't, because it sends mail.
- **Closed by default.** A tool's result stays on the phone except for the fields it declares, and text counts as outside text unless it is declared Autobahn's own. A consequential call names what it would do or says why
  there is nothing to ask; the gate refuses anything else.
- **Contacts are matched on the phone.** The service gets the name as it was said and at most five people it can mean. What "Mom" means is kept in a file of its own, never among the preferences that go out.
- **Saved preferences are the person's wishes,** not outside text. They shape answers. They never allow an action or skip a question.
- **Names go only to a recognizer on the phone.** An installed recognition service gets none, though it would hear them better.
- **An app that draws its own buttons is shown to the model as a picture,** under the same switch as its text. It is taken only where names are too few, and kept
  nowhere. The price: nothing on the phone can read what is drawn, so a press is judged by the model's words alone.
- **Every tool that can be used is declared, while there are at most 50.** Services cache the list, and picking tools by lists of words did no better in live tasks. What is off is told with where to turn it on.
- **The first request goes out before the words are final.** The recognizer's second of doubt is spent on the request, not cut from the person's pause. The price is a request for nothing now and then, and words the service gets
  although they were taken back. Nothing comes of an answer before the words are final, and at most two are thrown away for one request.

**What it says and does**

- **Verify effects before reporting success.** After a refusal the model's words aren't used: code says what was refused and what the other parts found.
- **A model's words are spoken only when no action can follow them.** Models often announce an action before they take it, and spoken words can't be taken back. A quiet sound fills the wait instead.
- **A message is a stranger's text:** it starts nothing, picks nobody and answers no question. In a car session the assistant reads, replies, sends, calls, answers and hangs up also while the phone is locked, unless Android
  refuses. The notifications page shows only the apps then, except in a car that is [allowed](#4-locked-phones). Outside a car session a locked phone keeps its messages.
- **Emergency numbers are the person's own to dial.** Android allows no other app to. Autobahn says so at once, and opens the dialer where somebody can see it.
- **An event's place is a stranger's text,** because anyone can send an invitation. It is used only when the person asks to go to that event, and Autobahn asks first unless it is plainly an address. Changing an event that others
  are invited to always asks.
- **The model plans the way through an app, and code goes it.** A request costs one to two seconds, so one for every tap can't be quick. Code judges each real control right before it is pressed, so a list is no way round a question.
- **What offers no click is pressed by touch,** only in Autobahn's own windows and by the way a finger's touch takes. Apps made for televisions name their buttons and say of none that it can be pressed.
- **A way through an app that worked is kept without asking, and holds no word of the person's.** Only words from a list in the code can be written down. It is never used for a kind of step that can ask. There is no list of them:
  the Memory page says that they are kept, and **Forget everything** deletes them.
- **The companion may hand an app words to search for, and builds that request itself,** so it is no way to start other things. Left out: links to a site's results, and Android's "play from a search", where the app starts whatever
  it finds before anybody can check it.
- **Music plays by name only where one thing is clearly meant.** Otherwise the person chooses. An app that plays something else than it was told to is reported as that.
- **A changed route is always the whole route,** because map apps take a stop only with a new route. Autobahn asks for the destination rather than guess. It ends a route only by OsmAnd's command or the map app's own, clearly
  labeled button.
- **The position is looked up on request and kept only as the last parking spot.** Android's precise location is the yes to remembering that, decided 2026-12-31: Setup asks for it with those words, and once it is taken back the spot is deleted. No background location and no history.
- **A rule for one time pauses itself, right before it runs.** Deleting it would hide what became of it, and pausing it afterwards could let it run twice after a crash.
- **No recorded or named series of steps.** Saved layouts, automations and the ways through apps that it learns by itself do that already.
- **Of the phone, only its volume, 2026-12-31.** No flashlight, brightness or Do Not Disturb: the phone is away in the car, and "only calls" keeps messages quiet there.
- **The descriptions of the tools stay as long as they are, 2026-12-31.** Cutting them by a twentieth, or leaving empty parts out of their schemas, made two models worse at tasks they did before. Only a tool less makes a request smaller.

**The web, weather and places**

- **Only the person and a search name the pages that are read.** A page's text can't, since an address can carry private words out.
- **A score is shown only as a page says it.** Pages that disagree get no card. A wrong score on a card would look like a fact, and a missing one costs a sentence.
- **Code makes the card for an answer from the web, not the model:** two models answered right and never called the tools that filled a card. The list of results is only for whoever asked for it or has to choose.
- **Search with the AI service's own key, where it returns the pages' words and its rules can be kept:** Anthropic and OpenRouter, not OpenAI and Google
  ([why](assistant-android/README.md#searching-the-web)). Since 2026-12-31 that is on without any setting, always with the service's small model. It takes about 5 seconds longer than a search service with an account of its own,
  and nobody needs a second account for an ordinary question. SearXNG took the place of a search protocol of ours that no server spoke. Tavily stays for whoever wants it or has a key that can't search.
- **Warnings where we have no official source** (2026-12-31): Autobahn says so and where they are, and then searches the web like for anything else. It says whose page it is, how old it is, and that it isn't the official service's word.
- **Weather without a key,** from Open-Meteo, with US warnings from the National Weather Service. MET Norway wants a contact address and a proxy, which don't fit an app without a server. The weather services learn that Autobahn asks,
  in which version, and where its source is. Reading web pages keeps a plain User-Agent.
- **Places without a key,** from OpenStreetMap, on from the start. OpenFreeMap's map tiles say what is there, and the phone picks out what was asked for, so nobody else learns that. Private.coffee's Overpass server adds opening hours,
  addresses and cuisines, but refuses about every other request. Then Nominatim is asked, once for each search. Its policy allows one request a second for all users together, which fits a beta and not many users, so its operators are asked first
  and can turn the app away. Not used, by their own terms: the main Overpass server and Postpass (not for apps that many use) and Photon's demo server ("very occasional searches").
- **No Google Places** (2026-12-31). Its [terms](https://cloud.google.com/maps-platform/terms) rule out text-to-speech and devices built into a vehicle, and the assistant reads its results aloud. Places have no switch and no other service, only
  a field for one's own Overpass server.

### Timers, reminders and lists

- **Ours, not the clock app's** (2026-12-30). Android tells nothing back about a timer in the clock app, so nobody could answer "how long left?". Ours
  ring in the car, count down on the card and work offline. "Wake me at seven" is a reminder of ours that rings, in the
  morning, since 2026-12-31. The phone's clock app couldn't be reached from the car, and didn't say whether it had set anything.
- **`USE_EXACT_ALARM`, not a question.** Timers and alarms are what Android has it for. The other permission is off for new installs from Android
  13 on, and nobody can turn it on while the phone is in a pocket. If Autobahn ever goes to Google Play, that has to be declared there.
- **A reminder is no automation.** It uses the same triggers, but needs no approval and does nothing except remind.
- **Clearing a list isn't asked about,** because "undo" brings it back. After text by a stranger was read, the model can remove only what
  the person's own words ask to remove.
- **An hour that can be morning or evening** is the next one that comes, also for a repeating reminder. The reply always says which.

## Privacy and release

- **The car link's numbers ship as they are, 2026-12-31.** Some ids and values go back to tables taken out of Google's Desktop Head Unit, whose terms forbid that. We copied no code, and other open projects publish the
  same numbers, but that clears nothing, and no lawyer has looked at it. Leaving them out would have cost the wireless connection. [Which ones, and the way out](link/PROVENANCE.md#open-items).
- **0.1.0 is a beta.** What the assistant doesn't ask about yet inside apps, and what no phone or car has shown, is said in [STATUS.md](STATUS.md) and in the changelog, and doesn't hold it up.
- Keep secrets, tokens, transcripts, third-party screenshots, account data, precise locations and personal notifications
  out of ordinary diagnostics and Git. Use synthetic examples. Grant each integration only its own access. Never let
  credentials, app grants, choices of when to ask or what the AI service gets, car permissions, recordings or automation approvals move to another phone.
- **No backup and no shared layouts, 2026-12-31.** A layout, a place or a rule is made again in a minute. Android's own copy to a new phone carries layouts, places, timers, lists and
  display settings, and nothing goes to a cloud. A file that also holds something that must stay, such as the assistant's settings or the automations with their approval, stays whole.
- **One report, and the person shares it, 2026-12-31.** It is a text they read whole and can change, with what a list of tried cars and phones needs. So it names the phone's model and the car's make, model, year and head
  unit without a switch for that, because without them it helps nobody. It never holds names, messages, places, addresses, keys, a car's id or Bluetooth addresses, and a test holds that. Nothing is sent by itself.
- **The app says what leaves the phone, to whom and when, and the document says the rest, 2026-12-31.** What is stored and what each permission is for isn't repeated in the app: Android asks for each permission where it is needed.
- Original work is GPL-3.0-or-later. Keep third-party licenses, notices and provenance. Don't commit real car
  captures, even redacted, or ship anything we don't have the rights to.
- Don't rewrite published history. Don't install, remove, configure or erase anything on a personal device without
  permission. Keep release verification, API checks and secret scanning in the build; review any new exported component
  and document its trust boundary. See [contributing](CONTRIBUTING.md).

## Performance and evidence

- **The release is shrunk by R8, with names left as they are, 2026-12-31.** 37 MB became 9. Shorter names would save 0.7 MB more, but the crash log, the check for developer
  code and anybody who reads a report need the real ones. R8 does merge small classes, ours with a library's too, so the crash log keeps the libraries' frames as well; keeping ours apart would have cost
  another 0.7 MB. [What needs a rule](docs/RELEASE.md#reading-a-crash-report).
- Reference displays: 1744 × 720 at 240 dpi, 800 × 480 dp, tablets and portrait phones. Keep the Amazon Music
  480 / 478 dp regression case. Target p95 under 3 s cold and 1.5 s warm from version request to usable Home over 30
  sessions of each kind on the same hardware, and touch feedback within 100 ms. A splash screen doesn't count.
- A simulated head unit can't prove car support. Keep raw outputs unchanged, apart from one [name replacement](docs/evidence/README.md). The assistant benchmark is our own; its
  scripted model moves measure execution, not model quality. Report live trials and hardware timings separately.

## Open questions

Questions 1–13 keep their original numbers because source comments cite them; 14 and 15 came later.
**Open** entries describe what the code does now, not what we've agreed on. When you settle one, keep its number and record
the date, outcome, reason and anything it supersedes here.

### 1. Movement timeout

**Open.** Keep the always-on 10 s default for held Park? The per-car range is 3 s to 10 min. Longer risks stale Park;
shorter loses Park in quiet cars. See [residual risks](vehicle/README.md#residual-risks).

### 2. Gear reports

**Open.** The built-in setting for the 2023 Honda Accord comes from notes, not a recorded drive. Settle it with the
[observation protocol](docs/DEVICE_CHECKS.md#gear-reports).

### 3. Phone settings

**Settled 2026-12-23.** No driving-state restriction on phone settings. See [driving state](#driving-state).

### 4. Locked phones

**Settled 2026-12-30.** In a car the phone is usually locked, and "take me home" could only answer "Unlock your phone". The model is CarPlay.

- **Each car has its own answer.** A new car needs the phone unlocked once. Then the phone asks "Allow this car while your phone is locked?". With a yes, the dashboard, the assistant, messages and calls work there right after it
  connects. With a no, or without an answer, the phone has to be unlocked once per connection. The first car is asked about like any other, because it could be a rental.
- **Until a new car was seen with the phone unlocked, it shows and says nothing** but "Unlock your phone". That is what protects a stolen phone from a receiver somebody brought along.
- **A car is known only if everything matches:** the certificate whose key its head unit proves to hold, its make, model, year and head unit, the Bluetooth address it states and, over wireless, the paired Bluetooth device. Software
  versions don't count, because an update would make it a stranger. The vehicle id that some cars send stays unread. A car without a certificate can only be allowed with an unlock at each connection, since anybody can repeat names.
- **No stricter switch per car, 2026-12-31.** CarPlay has none either. Whoever wants the unlock at each connection says "Don't allow".
- **The companion decides,** and closes by default: only for windows Autobahn marks as the car's, only while its car display exists, and not while Android asks for more than a lock does (after a restart, Lockdown, a remote or policy
  lock, too many wrong tries). Then every car is closed as a whole until the phone is really unlocked, also if the companion ends or the car is plugged in again.
- **While a car display runs the phone doesn't lock itself, 2026-12-31,** with a cable or without, so the apps in the car go on for the whole drive. "Keep the screen on" is one switch, on: also while the phone charges. The price: whoever holds
  the phone can use it; in a pocket, touches count; without a cable it costs battery. The car's page says so. Not covered: a screen that is turned off by hand.
- **Messages follow "Allow", apps don't.** In an allowed car a message can be read and answered behind the lock. Opening one needs its app, so that asks for the unlock.
- **Apps don't go on behind the lock in 0.1.0.** They can, and that is built. But it makes windows change their display, and Android 17's SystemUI can keep such a display in mind for good and then lay a lock screen over the phone's own,
  which no swipe opens. **About one display in 480 is never forgotten. The phone [got stuck once more](docs/evidence/windows/emulator-api37-20261230-lock-release/README.md#with-the-switch-on-the-lock-screen-got-stuck)
  after 50 connections and 610 displays, two of them never forgotten.** Restarting the phone cures it, disconnecting the car doesn't, and the Emergency button is on the PIN screen that can't be reached. A phone must never get stuck
  behind its lock because of us. *To offer it, windows would have to keep two displays each and change between them, so that none goes away during a drive.* Behind the lock no ordinary display is made, because Android puts its lock
  screen on it.
- **One Forget for a car, 2026-12-31:** its layout, settings, wireless button and this answer go together, so a car that was sold or rented is a new one again. Not while it is connected.
- **The phone stays locked.** System screens such as Settings and permission questions still wait for it.
- **Not a virtual device.** Android's own way needs a stored companion-device record and a role for the shell user, which would outlast Autobahn. See [how it works](windows/README.md#while-the-phone-is-locked).
- Needs calls that Android has since version 15; only 17 has been tried.

### 5. Target policy

**Open.** Keep the companion's fixed and device-resolved deny list of system surfaces, or maintain a narrower allowlist?
The app cannot widen the current policy.

### 6. Public displays

**Open.** Keep `PUBLIC` for keyboard support? The companion evicts foreign tasks, but one appeared for 131 ms in an
emulator measurement. Overlays are untested. See the [trust model](docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off).

### 7. Debug runs

**Open.** Keep simulated drives and bench sessions from running automations by default? A developer can already opt into real actions.
Changing the default risks unexpected actions during tests.

### 8. Release approval

**Blocked.** The [release blockers](STATUS.md#release-blockers) come first. A passing build doesn't clear them.

### 9. Shizuku exposure

**Open.** We've settled on Shizuku as a start method, but not on the exposure it brings. The exported provider, permission
and probe on startup mean another app allowed in Shizuku could start the companion. That doesn't let it operate Autobahn's
panes.

### 10. Emulator coverage

**Open.** Android 12 to 16 were tried once, on 2026-12-31 ([run](docs/evidence/app/emulator-api31-36-20261231/README.md)), which set the minimum. Should
13 to 16 be repeated for every release, or only when App windows changes? The images are deleted after a run and take a few minutes each to install.

### 11. Launching other apps

**Settled 2026-12-23.** App launches don't require Park. Independent grants and target checks remain in force.

### 12. Slow receivers

**Open.** Keep the 2 s link-liveness requirement for held Park? A slow receiver can alternate between Park and unknown,
affecting triggers. This is separate from the [movement timeout](#1-movement-timeout).

### 13. Cooldowns and retention

**Open.** Count wall time after a confirmed reboot, or use uptime only? The current rule, for the one minute between two runs, credits wall time only across
distinct known boots; moving the clock forward can end a cooldown early. Also confirm the [history limits](vehicle/README.md#storage-rule-changes-the-run-ledger-and-their-files)
(50 recent records plus required witnesses, 1,024 retained records and 8 MiB maximum) and whether to expire private
unreadable copies, currently kept indefinitely.

### 14. Back in the car

**Open.** On a car's touchscreen Back has the place that Last set has on a phone or tablet, because some app screens have no way back of
their own. Sets are changed by swiping the edge or from Apps. Decide once it has been used in a car or on the simulated display: if Back is
rarely needed, Last set stays there and Back gets a quieter place.

### 15. Predictive Back

**Open.** Should pages and sheets follow the finger during predictive Back? Today Back acts on release.
