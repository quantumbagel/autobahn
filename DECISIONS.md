<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Autobahn decisions

Project choices, the reasons for them and the [questions still open](#open-questions). A decision says what we intend, not
what has been tested; that's in [docs/TESTED.md](docs/TESTED.md).

- [Product and scope](#product-and-scope) · [App windows](#app-windows) · [Dashboard](#dashboard)
- [Architecture](#architecture) · [Transport](#transport) · [Projection](#projection)
- [Driving state](#driving-state) · [Automations](#automations) · [Assistant](#assistant)
- [Privacy and release](#privacy-and-release) · [Performance and evidence](#performance-and-evidence)
- [Open questions](#open-questions) · [Superseded choices](#superseded-choices)

## Product and scope

- **One APK, two displays.** We need both a local Home on a phone or tablet and interactive projection onto a compatible
  car's factory screen. During projection the phone stays available for settings and Stop. Neither mode requires AI. The
  simulated receiver is a development tool, not a substitute for projection. The product isn't complete until both modes and
  independent third-party apps have been demonstrated on their intended hardware.
- **Autobahn, 2026-12-26.** The Android ID is `dev.quantumbagel.autobahn`. Read and write only Autobahn's own backup, shared
  layout and replay timeline formats.
- **Independent and publicly buildable.** No AARE fork, copied protocol implementation, Raspberry Pi target or dependency on
  a private checkout. Anyone must be able to build, simulate and test without a car, account or secret. Record derived
  behavior and its source in the module's provenance file.

## App windows

**Required by default, 2026-12-26.** Windows must hold real, independent apps that keep their state and support input, audio
and voice operation. A shortcut, widget, screenshot, mirror or imitation doesn't count. Ordinary Android apps can't host
arbitrary apps this way, so the companion is a prerequisite.

- Wait for a live connection before the first question or Home. No skip or shortcut-only dashboard. On loss, Turn off,
  reboot or update, show setup on the phone and directions on the car display. Resume the previous destination on
  reconnection. Keep Stop, Android's Home-app chooser and crash recovery reachable.
- The user starts the companion from the same APK, through Shizuku or a computer over `adb`. No boot hook, background start,
  persistent installer, root or disabled lock screen. The APK's minimum is API 29, but normal use needs Android 12+ because
  the companion depends on newer task and display APIs.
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

- Divider trial, 2026-12-27: keep the live surfaces at their committed size while dragging and settling. Defer the
  edit until rest so a catch doesn't save a passing position. Cover only the resize, because a display can show
  incomplete frames while changing size. This doesn't choose a new window model.
- **Still, 2026-12-29.** One shell for car, tablet and phone: apps that stand still, a narrow edge with six places, and sets of windows
  that keep themselves. It replaces the rail, the Apps grid, Overview, edit mode, window handles and temporary windows. Every gesture has a
  button, a press on a line or a key that does the same. Back closes one level at a time.
- An app is one app, whichever sets it is in. Closing it closes it everywhere; nothing else closes an app.
- A new installation opens nothing. No starter layout. **Home with nothing open is the Apps page,** since 2026-12-30, instead of a button in the middle of an empty display.
  It is the page itself that stays out, not a second list. There are no sets on it then, because a set ends with its last window.
- Control Center is gone. The time opens notifications and Exit. Day or night, connection and credentials are in Settings on the phone, and
  the edge only shows a sign when the connection has a problem.
- **No widgets, 2026-12-29.** Every window is an app. The edge has the time, the next turn, music, calls and notifications, and Talk does
  the rest. Navigation, Trip, Vehicle, Tire pressure, Clock, Media and Counter are gone with nothing in their place, for a simpler product
  and less code to keep working. Extensions can add signals and assistant tools, not windows. A widget in a layout, backup or shared layout
  from an earlier version is dropped when it is read, since nothing could repair it, and the other windows take its room. No small video
  window yet.
- **No "Where to?", 2026-12-30.** The page for typing, saying or picking a destination is gone, with its place editor, its choice of map
  app and Autobahn's own keyboard on the car display. Only the Navigation widget opened it. Saved places stay, Home and Work too: Talk and
  automations go to them, and a place shared from another app can be saved or gone to. Sharing one again under its name corrects it.
  Renaming and removing one is left to Talk. A route goes to a map window on the same display. The car opens one if
  none is there, because the phone is meant to be away while it is connected. On the phone it goes to the app that is guiding already, else to the one chosen by asking Talk, else to Android's default app. An app chosen on the page before no longer counts. The last eight places gone to are
  still kept, because automations offer them and use their addresses.
- Background pictures are gone: apps fill the display, and the field between them is one tone so that window corners can be drawn on it.
- Phone and car each own their sets, edge position, Undo and open pages. Saved layouts are shared and open as sets. A car resumes its sets
  unless an opening layout is configured. Keep missing apps in saved layouts and offer a repair; don't silently change the layout.
- **Message previews on a locked phone, 2026-12-29.** The car display goes on showing what it may show of a message while the phone is
  locked. It can be turned off. Nothing can be opened or answered until the phone is unlocked, unless the car
  [is allowed](#4-locked-phones) while it is locked.
  Pictures of apps are dropped where the apps stop.
- Talk acts on the display where it was opened. Make automation targets explicit. Keep phone and car input separate even
  when they share a renderer. [Design](docs/DESIGN.md) specifies the controls, sizes and motion.

## Architecture

- **One owner per feature.** Keep `:core`, `:vehicle`, `:link` and `:assistant` Android-free. Use adapters in the module
  that sees both sides. Touch, voice, automation and import go through `ScreenEditor.submit`; one renderer draws the
  phone, car and preview. Extend registries rather than introducing a general plugin runtime. See the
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
  assistant for one is that approval, unless they want to be asked first ([When to ask](#assistant)): it says what the rule does, and "undo that" deletes it. Imported rules always need new approval. Preserve
  conditions already approved as `VERIFIED_PARK_ONLY`. A dry run must not perform real actions.
- “Whenever I park” requires positive driving evidence in the same session, then verified Park for the dwell. A sensor
  gap neither fires nor disarms it. Require fresh evidence after the gap and another drive before firing again.
- `open_app` requires an available window even for a legacy shortcut rule. Don't mutate a stored approval or substitute
  a shortcut on failure. It goes where a tap on the app would. A window that an earlier version minimized is restored as it was.
- Persist enabling changes before applying them. A failed pause, deletion or approval withdrawal still stops the rule
  in memory; warn that it may return on restart and offer Retry. Preserve execution claims across recovery rather than
  replaying an action that might already have happened. See [storage](vehicle/README.md#storage-rule-changes-the-run-ledger-and-their-files).

## Assistant

- **Off by default.** Voice and text share one session for conversation and actions. Providers are replaceable, and
  credentials are bound to the chosen service. Suggested models don't come with an
  account. A saved model never changes without a press, even after its maker shuts it down. Say who receives data and what
  may cost money.
- **One voice path, 2026-12-30.** Android's speech recognition hears, the chosen AI service gets text, and Android's speech engine reads the
  replies. Three ways to listen meant three sets of faults. Duplex Talk went first. Gemini Live went once Android speech had passed
  [its voice test](docs/TESTED.md#results-worth-knowing) on the tablet: every request, check and answer is in one place now, whoever the provider is.
  Autobahn itself sends no sound to any service. Whoever used one of the two gets Android speech, never another paid service, and reads so once. Their old
  key is destroyed.
- **Private data may go to the AI service, and the person decides by kind.** Decided 2026-12-30, because the assistant is of little use
  without messages, places or a calendar. Each kind has a switch, on by default, and the page names the service. With a switch off the phone
  tells the result in code's words, and the service learns only that it did and whether it worked; the model's own words are used only
  where it read something else. Turning one off clears the conversation. Login codes never go out, whatever is chosen: better too much hidden than a code that gets
  through. App screens keep their permission per app.
- **Each thing has one place in the assistant's settings.** Since 2026-12-30, because the same switches and sentences stood on several pages. What Android allows is only on
  **Ready for the car**, with what is missing first; what goes where, with private data and recordings, on **Privacy**; what the assistant may do in which app on **Apps**. The pages Private data, Media
  access, Assisted control and Record what happens are gone. Ask the assistant for one of them, and the page that has it now opens. **When to ask** shows its presets and the single questions only on demand.
- **The tools say what can be said.** Since 2026-12-30. The page "What can I say?", Talk's examples and the answer to "What can you do?" come from the tools themselves, because a list kept beside them would be wrong
  with the next tool. An example is sent as soon as it's pressed, so none has a made-up name in it or loses anything. Messages aren't looked at to offer one.
- **Talk is as big as what it says.** Decided 2026-12-30, after the owner saw it: "The screen space usage is horrible." It was a page of one size, a third of a wide car display for
  four words. Now it is a card beside its key, as CarPlay's assistant is, without a header, a cross or a second microphone. Who hears the microphone is said in Talk on the phone until
  the first request, and on the Voice page at any time.
- **Talk is on the phone's edge before the assistant is set up.** Since 2026-12-30, because nobody would look in the settings for something they don't know of. It says that nothing is set up and leads there,
  and listens to nothing. Whoever set it up and turned it off doesn't see it, and the car display has it only while the assistant is on.
- **In the car the phone is away.** Decided 2026-12-30. Everything there works by voice, touch or knob, and no question or permission waits for the phone. What a feature needs from
  Android is allowed beforehand on the phone, on one page, **Ready for the car**, with a card for each access that is missing. A missing permission is said once in the car, with where to allow it.
- **Nothing pressed on the car display opens on the phone.** Decided 2026-12-30, for the same reason: nobody would see it until the drive is over. A window that can't show its app
  says why, and can be closed or tried again. **Open on phone**, **Install** and the way to App windows' setup are only on the phone's own screen. A notification that can't be opened in the
  car stays in the list. What only the phone can do is said in a few words. Answering a call is up to the calling app, which may still show its own screen on the phone.
- Verify effects before reporting success. Ask before what loses or gives away something for good, unless the person has turned that question off.
  Leave passwords, payments and permission dialogs to the person. Require separate grants for app operation and sharing app content. Keep remembered workflows
  local and structured, and save one only when the person says so; exported Markdown is for review, not execution.
- **It asks only about what does harm, and the person can change that.** Decided 2026-12-30. The owner's reason: "it should only ask on those dangerous things, there's no harm in it not doing anything."
  On the tablet one website had taken two or three spoken answers. Dangerous is what loses or gives away something for good: sending, calling, deleting, replacing, forgetting, and the first use of an
  app, which shares its screen. So are calendar changes, also an added event, because people want to hear of those first, and closing the car display, because the way back takes the phone or its cable. The rest happens, is told, and can be taken back where that is possible. The person can have it ask about everything or nothing, by kind of action. A new kind asks until
  it is sorted into one side. Turning a question off removes the question, not a check, a permission or the report. Spending money always asks. So does sending or calling when the
  text or the recipient didn't come from the person's own words.
- **A stranger's text brings the question back.** Since 2026-12-30. Those questions were also what kept a web page or message from giving orders. Once the model has read one, a route, music, an
  automation, something to remember or closing everything asks, unless the person's own words asked for it.
- **A locked phone makes no difference to when it asks.** Decided 2026-12-30. The owner: "locked phone should have NO bearing." In the car it is nearly always locked, so a rule for it would have asked all the time.
  Whoever can speak in the car can therefore have done what isn't asked about.
- **In the car the phone's lock has no bearing on messages and calls by the assistant.** Decided 2026-12-30. It reads, replies, sends, calls, answers and hangs up the same, unless Android itself refuses, and then says so.
  What the notifications page shows and does while the phone is locked stays a setting of its own; its Reply by touch waits for the lock, except in a car that is [allowed](#4-locked-phones). Outside a car session a locked phone keeps its messages. A message is a stranger's text: it starts nothing, picks nobody and answers no question.
- **What can't be taken back is announced where it isn't asked about.** Since 2026-12-30, for messages and calls: who and what first, then five seconds for "stop" or Cancel. A chat inside an app that the person
  didn't name, or that can't be seen, is asked about whatever they chose.
- **Contacts are matched on the phone.** The service gets the name as it was said and at most five people it can mean. What "Mom" means is kept in a file of its own, never among the preferences that go out.
- **Emergency numbers are the person's own to dial.** Android allows no other app to. Autobahn says so at once, and opens the dialer where somebody can see it.
- **A stranger's text can't send private words out in a search.** Since 2026-12-30. Once a page, a message or an app's screen was read, a
  search that repeats private text asks first, unless the person asked for that to be looked up. Words from public pages never ask, and
  neither does one word that may be chance, because an assistant that asks all the time gets its questions turned off.
- **A score is shown only as a page says it.** Since 2026-12-30. Code finds the score in the page's own words and compares it with the one the model names. Pages that
  disagree get no card. A wrong score on a card would look like a fact, and a missing one costs a sentence.
- **Code makes the card for an answer from the web, not the model.** Decided 2026-12-30, after live runs: two models answered right and never called the tools that
  filled a card. The list of results is only for whoever asked for it or has to choose.
- **Only the person and a search name the pages that are read,** decided 2026-12-30. A page's text can't, since an address can carry private words out.
- **Search with the AI service's own key, where it returns the pages' words and its rules can be kept.** Decided 2026-12-30: Anthropic and OpenRouter. OpenAI's and Google's are left out
  ([why](assistant-android/README.md#search-and-places-endpoint-contracts)).
- **No web page is opened on the car display.** Since 2026-12-30. The companion opens links for maps only, on purpose. Autobahn's own start is dropped by Android without a word
  while it isn't in front on the phone, and the phone is away in the car. The text is read out, summed up or shown instead.
- **After a refusal the model's words aren't used.** If one part of a request is refused, code says so and tells what the other parts
  found. Filtering the model's sentences instead would let some false "done" through.
- **A request declares the tools it is about, not all of them.** Since 2026-12-30. Models choose worse from long lists, and more tools are coming.
  Code on the phone picks the groups from the person's words; no second model is asked. A wrong guess costs one request and never a
  refusal: the model can fetch a group, and every tool still runs when it is called. What is off is told with where to turn it on.
- **Naming an app is permission to use it, and to read its screen.** Decided 2026-12-30 by the owner, after half of all questions in a test were "may I use this app?". Only dangerous things ask.
  Apps about money or passwords, an app nobody named and one the person turned off still do. The player that code finds for "play some jazz" counts as named: harmless things just happen. The price: what is read there goes to the provider without a word about it at that moment.
- **The model plans the way through an app, and code goes it.** Since 2026-12-30. A request costs one to two seconds whatever the model, so one for every tap can't be quick. Controls are named as a person
  would, because the model hasn't seen the pages yet. Code judges each real control right before it is pressed, so a list is no way round a question.
- **An unknown button asks where it could do harm, and only there.** Since 2026-12-30, after a review found 19 ways past the first rules. Media apps, browsers and maps stay without questions. In chats, shops, ride and money apps
  "nobody knows what it does" means ask, once per app and request. A press is judged for the real control that takes it, again after every yes, and is never repeated where it could order or send twice.
- **What offers no click is pressed by touch,** only in Autobahn's own windows and by the way a finger's touch takes. Since 2026-12-30. Apps made for televisions name their buttons and say of none that it can be pressed.
- **A way through an app that worked is kept without asking, and holds no word of the person's.** Since 2026-12-30. The second "play X in that app" needs no model, which saves about four seconds and works without a network to
  the AI service. That it can hold nothing private is so by construction: only words from a list in the code can be written down. It is never used for a kind of step that can ask.
- **The companion may hand an app words to search for, and builds that request itself.** Since 2026-12-30. Autobahn can't choose an action, an address or an activity, so the companion is no way to start other things. Left out: links to a site's
  results, which need a rule for every site, and Android's "play from a search", where the app starts whatever it finds before anybody can check it.
- **An app that draws its own buttons is shown to the model as a picture,** under the same switch as its text. Decided 2026-12-30 by the owner. Without one, games can't be used at all. It is taken only where names are too few,
  never with a password or payment field that Android reports, and kept nowhere. The price: nothing on the phone can read what is drawn, so a press is judged by the model's words alone.
- **What decides who sees, hears or may do something isn't changed by voice.** Since 2026-12-30. Anyone in the car can speak, and a stranger's text can steer a model. So
  private data, When to ask, permissions, keys, App windows, which messages show and apps behind the lock are set by hand on the phone, and the assistant says where. How things look
  and read, and whose messages come up, can be changed by voice, because each can be set back.
- **An event's place is a stranger's text,** because anyone can send an invitation. It is used only when the person asks to go to that event, and Autobahn asks first unless it is
  plainly an address. Nothing else in an event can start anything. Changing an event that others are invited to always asks, whatever was chosen.
- **A rule for one time pauses itself, right before it runs.** Deleting it would hide what became of it, and pausing it afterwards could let it run twice after a crash.
- **Music plays by name only where one thing is clearly meant.** Otherwise the person chooses. An app that plays something else than it was
  told to is reported as that.
- **A model's words are spoken only when no action can follow them.** Since 2026-12-30. Models often announce an action before they take it,
  and spoken words can't be taken back. So nothing is said while a response still streams, though that would be sooner. A quiet
  sound fills the wait instead.
- **The first request goes out before the words are final.** Since 2026-12-30. The owner: "is there a way to cut that latency?" The recognizer's second of doubt is spent on the request, not cut
  from the person's pause: cutting somebody off is worse than waiting. The price is a request for nothing now and then, and words the service gets although they were
  taken back. Nothing comes of an answer before the words are final, at most two are thrown away for one request, and both are counted.
- **Names go only to a recognizer on the phone.** An installed recognition service gets none, though it would hear them better: a list of
  someone's apps and places is not worth that. Its guesses are compared with the names on the phone.
- **The assistant changes only the display Talk was opened on,** decided 2026-12-30. The owner's reason: "Ideally your phone or tablet is away
  when plugged into the car." Asked for something on the other display, it says that it can't.
- **A route opens in the car during a session, never on the phone's screen,** decided 2026-12-30, also when it is asked for on the phone. Only the button **Go on this phone** for a shared place, and an
  automation set to the phone, still open it there, because somebody chose exactly that.
- **A changed route is always the whole route.** Since 2026-12-30. Map apps take a stop only with a new route. Autobahn sends one only if it knows where it ends, and says all of it. It asks for the
  destination rather than guess. It ends a route only by OsmAnd's command or the map app's own, clearly labeled button.
- **The position is looked up on request and kept only as the last parking spot,** with a switch of its own. Since 2026-12-30. No background location and no history of where someone was. A spot that
  may be wrong is said to be.
- **Weather without a key,** from Open-Meteo, with US warnings from the National Weather Service. Since 2026-12-30. MET Norway wants a contact address and a proxy, which don't fit an app without a server.
  The weather services learn that Autobahn asks, in which version, and where its source is. Reading web pages keeps a plain User-Agent.
- **Places without a key,** from OpenStreetMap, on from the start. Since 2026-12-30. The map tiles of OpenFreeMap, which may be used by any app without a limit, say what is there; the phone picks out what was asked for, so nobody else
  learns that. Private.coffee's Overpass server adds opening hours, addresses and cuisines, by the numbers of the places. It allows any project, but is often too busy, so nothing depends on it. Not used, by their own
  terms: the main Overpass server and Postpass (not for apps that many use), Nominatim (one request a second for all users together) and Photon's demo server ("very occasional searches").
- **Saved preferences are the person's wishes,** not outside text. They shape answers. They never allow an action or skip a question.
- Closed by default. A tool's result stays on the phone except for the fields it declares, and text counts as outside text
  unless it is declared Autobahn's own. A consequential call names what it would do or says why there is nothing to ask;
  the gate refuses anything else.
- **The microphone opens on a press of Talk, and once by itself for the answer to the assistant's own question.** Since 2026-12-30, because in a car each "Which one?" meant finding the
  button again. Exactly: the question belongs to something the person has just asked by voice, it was spoken aloud and heard to its end a moment ago, and Talk is open on a display that is on
  screen. It opens with Talk's sound and sign, and closes after 8 s without a word. "No", "stop" and "never mind" end it; so does silence, and nothing more is said. A question whose
  answer wasn't understood is asked once more; after four replies in a row that ask something, it waits for a press, so that a radio can't keep a conversation going. Never for a
  question that came from a message or a page, a scheduled call or an announcement, and never after a restart, a reconnect, Stop or a sentence that a call cut off. It can be turned off.
- **What happens can be recorded, by a switch that is off.** Since 2026-12-30. After the first test on a tablet nobody could say why a turn failed. A recording holds everything that explains it, also what stays
  from the provider, on this phone only and bounded. Keys, passwords, login codes and pages to pay on are taken out in one place, rather too much than too little. Nothing sends it anywhere.
- One microphone owner at a time. Never silently open capture. Stop cancels work; End also ends capture and clears
  transient context. Don't add a background phone-microphone service for car Talk. Never replay a tool action after
  reconnection or treat a receipt as success.

### Timers, reminders and lists

- **Ours, not the clock app's** (2026-12-30). Android tells nothing back about a timer in the clock app, so nobody could answer "how long left?". Ours
  ring in the car, count down on the card and work offline. A morning alarm goes to the phone's clock app, which people trust to wake
  them. Where that can't be reached, as always in the car, the assistant says so and offers to ring itself.
- **`USE_EXACT_ALARM`, not a question.** Timers and alarms are what Android has it for. The other permission is off for new installs from Android
  13 on, and nobody can turn it on while the phone is in a pocket. If Autobahn ever goes to Google Play, that has to be declared there.
- **A reminder is no automation.** It uses the same triggers, but needs no approval and does nothing except remind.
- **Clearing a list isn't asked about,** because "undo" brings it back. After text by a stranger was read, the model can remove only what
  the person's own words ask to remove.
- **Lists and notes aren't in the backup.** That file is plain text, often in a folder that syncs, and a note can hold a garage code. A list can be
  shared as text instead.
- **An hour that can be morning or evening** is the next one that comes, also for a repeating reminder. The reply always says which.

## Privacy and release

- **The car link's numbers ship as they are, 2026-12-31.** Some ids and values go back to tables taken out of Google's Desktop Head Unit, whose terms forbid that. We copied no code, and other open projects publish the
  same numbers, but that clears nothing, and no lawyer has looked at it. Leaving them out would have cost the wireless connection. [Which ones, and the way out](link/PROVENANCE.md#open-items).
- **0.1.0 is a beta.** What the assistant doesn't ask about yet inside apps, and what no phone or car has shown, is said in [STATUS.md](STATUS.md) and in the changelog, and doesn't hold it up.
- Keep secrets, tokens, transcripts, third-party screenshots, account data, precise locations and personal notifications
  out of ordinary diagnostics and Git. Use synthetic examples. Grant each integration only its own access. Never put
  credentials, app grants, choices of when to ask or what the AI service gets, or automation approvals into portable backups. A shared layout is not a full backup.
- Original work is GPL-3.0-or-later. Keep third-party licenses, notices and provenance. Don't commit real car
  captures, even redacted, or ship anything we don't have the rights to.
- Don't rewrite published history. Don't install, remove, configure or erase anything on a personal device without
  permission. Keep release verification, API checks and secret scanning in the build; review any new exported component
  and document its trust boundary. See [contributing](CONTRIBUTING.md).

## Performance and evidence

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

**Settled 2026-12-30.** In a car the phone is usually locked, and "take me home" could only answer "Unlock your phone". A first version had
one switch for all cars and needed one unlock at every connection. The same day the owner asked for "a setting JUST LIKE CARPLAY".

- **Each car has its own answer.** A new car needs the phone unlocked once. Then the phone asks "Allow this car while your phone is locked?".
  With a yes, the dashboard, the assistant, messages and calls work there right after it connects, without unlocking. With a no, or without an answer, the phone has to
  be unlocked once per connection. The first car is asked about like any other: the setup only explains it, because the first car could be a rental.
- **Until a new car was seen with the phone unlocked, it shows and says nothing** but "Unlock your phone". That is what protects a stolen phone
  from a receiver somebody brought along. The same holds for a car that isn't allowed, once per connection.
- **A car is known only if everything matches:** the certificate whose key its head unit proves to hold, its make, model, year and head unit,
  the Bluetooth address it states and, over wireless, the paired Bluetooth device. If any of it changes it is a new car, with the plain
  question. Software versions don't count, because an update would make it a stranger. The vehicle id that some cars send stays unread.
  A car without a certificate can only be allowed with an unlock at each connection, since names alone can be repeated by anybody.
- **Stricter, per car:** "Unlock your phone each time you connect", off by default. That is the first version's rule.
- **The companion still decides**, and closes by default: only for windows Autobahn marks as the car's, only while its car display exists, and not
  while Android asks for more than a lock does (after a restart, Lockdown, a remote or policy lock, too many wrong tries). Then every car is
  closed as a whole, also one that was allowed or already in use, until the phone is really unlocked: Autobahn remembers it when the companion ends or the car is
  plugged in again. Autobahn tells the companion of every car, with what the person lets it do.
- **With a cable the phone doesn't lock itself.** "Keep screen on: While charging" is the default for everybody, so a running car display holds the phone on and open, whatever is in front on it, and the apps in the
  car go on for the whole drive without anything having to go on behind the lock. Before, it was off for people who mainly use a car display. The price: the phone stays unlocked, and whoever holds it can use
  it; in a pocket, touches count. The car's page says so. Not covered: a wireless car without a charger, unless "Always" is chosen, and a screen that is turned off by hand. A choice somebody made stays.
- **Messages follow "Allow", apps don't.** In an allowed car a message can be read and answered behind the lock. Opening one needs its app, so that asks for the unlock.
- **Behind the lock no ordinary display is made.** Android puts its lock screen on such a display. A window that may not go on loses its picture and its touches at
  once, on the display it has, and is closed or waits for the phone.
- **Apps don't go on behind the lock in 0.1.0.** They can, and a switch for it was there, off by default. It is the one thing that makes windows change their display, and Android 17's SystemUI can keep such a display
  in mind for good and then lay a lock screen over the phone's own, which no swipe opens. **About one display in 480 is never forgotten. The phone [got stuck once more](docs/evidence/windows/emulator-api37-20261230-lock-release/README.md#with-the-switch-on-the-lock-screen-got-stuck)
  after 50 connections and 610 displays, two of them never forgotten.** Restarting the phone cures it, disconnecting the car doesn't, and the Emergency button is on the PIN screen that can't be reached. By the time
  Autobahn could notice, the next lock can already get stuck. A phone must never get stuck behind its lock because of us. *To offer it, windows would have to keep two displays each and change between them, so that
  none goes away during a drive.*
- **From the one switch:** a yes or no stays with the cars Autobahn had seen, a yes with the unlock at each connection it had then. New cars are asked about.
- **The phone stays locked.** System screens such as Settings and permission questions still wait for it.
- **Not a virtual device.** Android's own way needs a stored companion-device record and a role for the shell user, which would
  outlast Autobahn. We use the display flags, a display that is replaced when the phone's screen goes off, and a virtual
  touchscreen; nothing of these stays. See [how it works](windows/README.md#while-the-phone-is-locked).
- Needs calls that Android has since version 15; only 17 has been tried. Where Android refuses, apps stop behind the lock as before.

### 5. Target policy

**Open.** Keep the companion's fixed and device-resolved deny list of system surfaces, or maintain a narrower allowlist?
The app cannot widen the current policy.

### 6. Public displays

**Open.** Keep `PUBLIC` for keyboard support? The companion evicts foreign tasks, but one appeared for 131 ms in an
emulator measurement. Overlays are untested. See the [trust model](docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off).

### 7. Debug runs

**Open.** Keep simulated drives and bench sessions dry-run by default? A developer can already opt into real actions.
Changing the default risks unexpected actions during tests.

### 8. Release approval

**Blocked.** The [release blockers](STATUS.md#release-blockers) come first. A passing build doesn't clear them.

### 9. Shizuku exposure

**Open.** We've settled on Shizuku as a start method, but not on the exposure it brings. The exported provider, permission
and probe on startup mean another app allowed in Shizuku could start the companion. That doesn't let it operate Autobahn's
panes.

### 10. Emulator coverage

**Open.** Should we create Android 10–16 images? Only API 37 has been used. Android 10–11 can test the unsupported path;
Android 12–16 need real companion coverage.

### 11. Launching other apps

**Settled 2026-12-23.** App launches don't require Park. Independent grants and target checks remain in force.

### 12. Slow receivers

**Open.** Keep the 2 s link-liveness requirement for held Park? A slow receiver can alternate between Park and unknown,
affecting triggers. This is separate from the [movement timeout](#1-movement-timeout).

### 13. Cooldowns and retention

**Open.** Count wall time after a confirmed reboot, or use uptime only? The current rule credits wall time only across
distinct known boots; moving the clock forward can end a cooldown early. Also confirm the [history limits](vehicle/README.md#storage-rule-changes-the-run-ledger-and-their-files)
(50 recent records plus required witnesses, 1,024 retained records and 8 MiB maximum) and whether to expire private
unreadable copies, currently kept indefinitely.

### 14. Back in the car

**Open.** On a car's touchscreen Back has the place that Last set has on a phone or tablet, because some app screens have no way back of
their own. Sets are changed by swiping the edge or from Apps. Decide once it has been used in a car or on the simulated display: if Back is
rarely needed, Last set stays there and Back gets a quieter place.

### 15. Predictive Back

**Open.** Should pages and sheets follow the finger during predictive Back? Today Back acts on release.

## Superseded choices

| Date       | Change                                                                                                                                   |
| ---------- | ---------------------------------------------------------------------------------------------------------------------------------------- |
| 2026-12-20 | Allowed Shizuku alongside `adb` for the then-optional companion, relaxing the original no-debugging requirement.                         |
| 2026-12-23 | Removed Park-only restrictions on user actions, including questions 3 and 11. Park detection remains.                                    |
| 2026-12-26 | Required App windows. The earlier optional mode, post-reboot dashboard without a helper and automatic shortcut fallback no longer apply. |
| 2026-12-26 | Dropped the older names of the backup, shared layout and replay timeline formats.                                                        |
| 2026-12-26 | Replaced former names in recorded evidence, once. See [evidence](docs/evidence/README.md).                                               |
| 2026-12-29 | Replaced "No silent start" of the companion. It may start again on its own after the user has turned it on, only with the setup page in front.                                                                            |
| 2026-12-29 | Replaced the rail, Apps grid, Overview, edit mode, handles and temporary windows by the edge, sets and lines. This also settled the former question 14: the launcher that hid search and placement while driving is gone. |
| 2026-12-29 | Removed the built-in widgets. Before, Navigation, Trip and Vehicle were in Apps like any app, and extensions could add more.           |
| 2026-12-30 | Apps in the car's windows may go on while the phone is locked, if allowed. Before, every app stopped with the lock, on the car display too (question 4). |
| 2026-12-30 | Replaced one switch for all cars, with an unlock at each connection, by an answer for each car (question 4). |
| 2026-12-30 | Removed the "Where to?" page. Before, it also edited and removed saved places, cleared recent ones and chose the map app for routes.     |
| 2026-12-30 | Replaced "ask before consequential actions" and "each automation is approved" as fixed rules: the person can turn these questions off, by kind. What always asks is under [Assistant](#assistant). |
| 2026-12-30 | Replaced "it asks about everything until the person chooses, and always while the phone is locked". It asks only about what does harm, locked or not. See [Assistant](#assistant). |
| 2026-12-30 | The assistant opens, sizes and puts away windows by the rules of a tap and a line, in the words of the interface. Before, it had its own placement, size steps, minimizing and pins. Pins stay in the file unused, and a minimized window counts as put away. |
| 2026-12-30 | An app asked for by voice, or opened to show something, gets a window it can be used in, else a set of its own. Before, it went where a tap puts it, which on a tablet held upright made each new app one more strip of 200 dp. |
| 2026-12-30 | Replaced "messages, the next turn and what plays never reach the assistant's provider" by a switch for each kind of private data. See [Assistant](#assistant). |
| 2026-12-30 | Replaced "only a fresh Talk opens the microphone". It also opens once for the answer to the assistant's own spoken question. See [Assistant](#assistant). |
| 2026-12-30 | Replaced "nothing can be answered until the phone is unlocked" for the assistant in a car session. By touch it still holds. Autobahn now asks for contacts, calls and text messages. See [Assistant](#assistant). |
| 2026-12-30 | Removed duplex Talk with its Realtime connection. Before, it was a third, experimental way to listen that heard you during replies and tasks. |
| 2026-12-30 | Removed Gemini Live, with its key, follow-ups and name sharing. Before, it was the opt-in way to talk to Google's voice model, which passed tasks on. |
| 2026-12-30 | The assistant can change some of Autobahn's settings by voice. Before, only the theme and the edge's side.                                |
| 2026-12-30 | In the beta the assistant doesn't ask about buttons nobody knows inside apps (`cautiousInApps = false`). It asks about those that say they send, call, buy, delete or change an account. The careful mode is built and tested, and comes back for the release. |
