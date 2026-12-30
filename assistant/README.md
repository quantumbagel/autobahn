<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:assistant`: one conversation for speech and typed text

Pure Kotlin/JVM, with no Android and no HTTP client. It depends on `:core`, `:vehicle`, coroutines and
kotlinx-serialization. Layout edits go through `:core`'s `ScreenEditor`; driving checks and automations go through
`:vehicle`. Anything networked or Android-specific is a port with a deterministic fake, so the whole module runs on
virtual time.

Test with `./gradlew --offline :assistant:test`. Benchmark with `./gradlew --offline :assistant:benchmark`.
[What has been tested](../docs/TESTED.md) is tracked in one place.

## Package map (`dev.quantumbagel.autobahn.assistant`)

Browse [production code](src/main/kotlin/dev/quantumbagel/autobahn/assistant/), [conversation scenarios](src/test/kotlin/dev/quantumbagel/autobahn/assistant/scenario/)
or the [shared test rigs](src/testFixtures/kotlin/dev/quantumbagel/autobahn/assistant/). [Test resources](src/test/resources/)
are grouped by benchmark, corpus, provider and timeline.

| Package | Main types | Role |
| --- | --- | --- |
| `session` | `AssistantSession`, `UserInput`, `TurnOutcome`, `SessionLimits`, `LifecycleAware` | The conversation: history, tool loop, Stop/End/disconnect, generations, dropping late results. |
| `session` | `ToolRunner`, `Errand` | One tool call from its arguments to its record, whoever wants it. Knows no turn, model or history. |
| `session` | `OnPhone` | [Results the service doesn't get](#what-stays-on-the-phone): what it is told instead, and how the turn ends. |
| `session` | `ToolScope` | [Which tools a request declares](#which-tools-a-request-declares). |
| `voice` | `Microphone`, `MicState`, `AudioPort`, `AudioEvent` | Microphone state machine. The indicator reads its `StateFlow`. [What is heard](#what-is-heard-of-a-turn) goes through it. |
| `voice` | `Guesses` | Which of the recognizer's guesses counts, by the names of what is here. |
| `tool` | `Tool`, `ToolGroup`, `ToolRegistry`, `ToolResult`, `ResultItem`, `Card`, `Assessment`, `RefKind` | The tool contract, structured results and what they look like. |
| `tools` | `StandardTools` and every built-in tool | Search, places, apps, media, navigation, vehicle, layout, automation, app action, memory, timers, reminders, alarms, lists, calendar, the phone, Autobahn itself. |
| `select` | `SelectionContext`, `ReferenceResolver` | "that one", "the other one", "the second one", "the other side", "the set with Maps", taps. |
| `gate` | `Gate`, `GateStage`, `Asker`, `AppPermissions`, `Grant`, `Provenance` | Deterministic checks outside the model, and whose words a call is made of. |
| `prompt` | `PromptBuilder`, `Disclosure`, `LoginCodes` | The instructions, which name no tool, and what a provider may see. |
| `json` | `AssistantJson`, `toJson` | Shared JSON configuration and conversions. |
| `workflow` | `WorkflowBook`, `WorkflowRecorder`, `WorkflowRunner` | Recording, storing and running reusable workflows. |
| `provider` | `ModelProvider`, `ScriptedProvider`; `provider.chat`: `ChatCompletionsProvider`, `HttpPort` | Replaceable models. |
| `dashboard` | `DashboardHost`, `ScreenView`, `WindowApps`, `OutcomeWatcher` (`fromEditor`) | The display asked from: its live screen (by display shape), sets and editor. |
| `bridge` | `VehicleBridge.parkGate`, `ScreenEditorActionExecutor` | Feeds `:vehicle` decisions into `:core`'s driving check, and runs automation actions as edits (request id = the action's position). |
| `day` | `Day`, `DayBook`, `ListBook`, `SpokenTime`, `KeptFile` | [Timers, reminders, lists and notes](#timers-reminders-and-lists), and times in plain English. |
| `people` | `PeopleDesk`, `Names`, `PeopleBook` | [Who a name means](#messages-calls-and-contacts), and what was learned about it. |
| `memory` | `LongTermMemory`, `PreferenceStore` (in-memory, JSON file) | Saved only when the user chooses to. View, edit, forget. |
| `metrics` | `AssistantMetrics`, `MetricsSnapshot` | Counters and histograms, enums and numbers only. |
| `journal` | `Journal`, `JournalLines`, `Unkept` | [What happens, step by step](#the-journal), while the user records it. |
| `rail` | `RailCommands` | Home, Back and Stop, which never wait on the assistant. |
| `port` | all port interfaces | What the Android app implements. |
| `fake` (in `src/testFixtures`) | fakes of every port, `FixtureCorpus`, `AssistantRig`, `LoopbackServer` | Deterministic doubles for the benchmark and for the tests here and in `:assistant-android`. Never in a release build. |
| `bench` (in `src/testFixtures`) | `BenchmarkFormat`, `BenchmarkRunner`, `LiveBenchmark`, `LiveOutcome`, `LiveScorecard` | The Autobahn assistant benchmark. |

## One call, in order

`ToolRunner` takes every call through these steps. Who wants it is explicit (`Asker`): a turn, a command the phone understood by itself, a
saved workflow, or something scheduled. `AssistantSession.runScheduled` runs one tool outside a turn. It meets the same gate and the same
questions, reaches the tool listeners and can be undone, but `ToolContext.userText` is empty, so "the user asked for it" is never true.
It leaves the history, the results "that one" points at and a running turn alone. Stop and End end it. Nothing calls it yet.

1. **Parse.** An unknown tool or malformed JSON returns `ERROR` and nothing runs. Required, typed and enum arguments are
   checked here.
2. **Resolve** reference arguments (`RefKind`) in code. An ambiguous or stale reference returns `NEEDS_CLARIFICATION`
   and the turn ends with a question and candidates. Voice never picks an unverified result.
3. **Check for duplicates.** If this task already made an identical change, the call returns `DUPLICATE` and doesn't run
   again.
   Then `Tool.prepare` looks up what the question needs, such as who "Sam" is. It changes nothing, and can end the call there: nobody is asked
   about a message to somebody who isn't in the contacts.
4. **Gate** (`Gate.check`). The first failure wins:
   - `AVAILABILITY`: the capability is switched on and its port is present.
   - `APP_PERMISSION`: the per-app control grant. Denied by default, asked for once at the point of need (see below).
   - `CONFIRMATION`: a `CONSEQUENTIAL` call names its `Assessment.consequence`, or states in `noConsequenceBecause` why it
     has none this time. The gate refuses one that does neither. Every question goes through `Gate.confirm`, which first
     looks whether the user wants to be asked ([When to ask](#when-to-ask)), and then to `ConfirmationPort`, with text built
     in code that says exactly what will happen. The user answers by touch or a spoken yes or no; the model can't answer.
     Pressing Talk doesn't cancel a waiting confirmation.
   - Availability and the grant are then checked again, since confirming takes time.
5. **Execute** through `DrivingMonitor.guarded`, bounded by `toolTimeoutMs`. Driving state blocks nothing today:
   `:vehicle` permits every capability in every state. Layout tools submit `EditRequest`s with the call's request id and
   a base revision, so `:core` runs its own capability, driving, fit and revision stages and never applies a request
   twice.
6. **Drop late results.** If the task was stopped, ended, disconnected or replaced, its result is counted and dropped.
7. **Disclose.** Only item fields and facts the tool declares are sent: `ownFields` as they are, `outsideFields` in a
   `data` envelope. A message that names an app, a layout or a display (`ToolResult.outsideWords`) goes into `data` too, and
   ids that aren't plain tokens are sent as hashes. App screen text is withheld unless that app's `SHARE_SCREEN` grant is on. Of a kind
   of data the user keeps on the phone, [nothing is sent](#what-stays-on-the-phone). Login codes are taken out of texts from messages and
   app screens (`LoginCodes`), and of those of a tool that doesn't say what it brings in.

**Whose words leave the phone.** A tool names the arguments it sends to a service (`Tool.wordsOut`: `web_search`, `places_search`) and the
kind of outside text its results hold (`Tool.outsideText`). `Provenance` reads the request the model made its call from. So the mark
"a stranger's text was read" lasts exactly as long as that text is in the history, and says what kind it is: a page, an app's screen, a
message, an event. While there is one, a search asks first (`SEARCH_FOR_READ_WORDS`) if it repeats private text: an app's screen, a
message, an event, a saved preference, or the text of a tool that didn't say.

- These words are free: what the user said in this conversation, Autobahn's own, and those of pages and public lists. So are those of a kind of
  text the user asked to look up ("look up the café Sam mentioned", "search for more about that"; `LookupIntent`).
- Of the rest, one word can be chance: "weather" is on many screens. It asks about two that also stand together in the private text, about a
  number of three digits or more, and when no word of the search is free.
- A yes covers the same words until the turn ends.
- It compares words. What gets past it: private text the model translates or paraphrases, one private word among the user's own, names of apps
  and layouts, and a search before anything by a stranger was read.

**What needs confirmation,** unless the user [chose otherwise](#when-to-ask): what loses or gives away something for good.

- sending a message, calling or spending money
- adding, moving or deleting an event. An added one can be undone, but a calendar is something people want to hear about first
- closing the car display, because nobody gets back in without the phone or its cable
- deleting inside an app, and typing over text that is already there
- deleting a named screen, or saving under its name, which replaces it for good (a new name saves at once)
- deleting an automation
- replacing or forgetting a preference or a workflow: the question says what is lost
- using an app for the first time (below)
- a search that repeats private text after a stranger's text was read (above)

**What has a consequence but just happens:** starting or previewing a route, also one that ends another, which the result says; playback;
a new or changed automation, which the result tells in words; something new to remember; closing everything; steps inside an app. Each can be
ended or taken back, or does no harm. These ask in two cases:

- **A stranger's text was read** (`ToolContext.read`), and the user's own words in this turn didn't ask for it (`Consequence.askedFor`). Then somebody else may be behind the call. The check is
  conservative (`tools/PersonWords.kt`: English, plus the plain forms of six more languages). A route also needs a place found in this conversation, a saved place, or an address made of
  words the user said; an automation needs the app, layout or place it is about. Words it doesn't recognize lead to a question, never an action. Steps inside an app are left out, since there nearly
  everything is a stranger's text. A tool that says nothing counts as not asked for.
- **The user said not to:** "without playing anything", "don't start a route".

**Sending and calling inside an app** (`tools/Outgoing.kt`). The question says who and what: `Send "I'm outside" to Anna Example in ChatterBox.` The text is what stands in the field.
The name is the page's title (`AppScreen.title`), which the port takes from above what scrolls, never from a list, where anybody can have written it. If the user didn't name that chat,
or no title can be seen, it asks whatever they chose. A button that says neither "send" nor "call" is a step like any other; the question says that it may send.

**Inside an app** one place says what a press will do: `InAppActions.classify`, for the control that really takes it. A text in a button leads to the button
(`AppChoice.takes`), and a loose text that lies over one isn't tapped. Harmless steps just happen. These ask, as chosen for their kind: sending, posting and inviting, calling, buying, booking and
trading, deleting and throwing a draft away, signing in or out, changing an account, a password or a permission, blocking, reporting, accepting terms.

- **Words.** Every line on a control is judged by its verb. Harmless phrases only take themselves out: "Delete call history" deletes. "Yes," in front says nothing. An amount of money makes it about money first. "OK" and
  the like are judged by the text around them. "Confirm", "Request…" or "Place…" asks if nothing around it shows that it is harmless.
- **The kind of page.** In a chat every button and chip asks that isn't known to be harmless (attach, emoji, back), because a suggested answer sends at once. In apps for shopping, rides, messages and money (`SensitiveApps.risky`) so does
  every button nobody knows, once per app and request (`Consequence.unknown`). In media apps, browsers and maps an unknown button is harmless.
- **Switches** ask unless the user named them. "Like", "Follow" and "Accept" need the user's command: "I'd like to watch" is none (`Exchange.commands`).
- **Without a name.** A tooltip or an internal name can make a button suspicious. Only a word that is known to be harmless clears it.
- **Enter** asks nothing in a field that looks something up, and counts as sending in a message field. A "no" to it ends the list of steps. Typing over text asks with both texts, except in such a field. On a web page typing itself asks
  if the text has private words the user didn't say, because the page hears every letter.
- **A yes is for what stood there.** The page is read again after it, and where the question would read differently now, nothing is pressed. The port reads the surroundings of a dangerous button once more right before the press.
- **Never twice.** Only a tab, a list entry or the app's search is pressed again when nothing came of it. A slow shop has taken the order all the same.
- **Done and sent have to be seen.** If the last press changed nothing on the screen, the result says so. A message counts as sent if it stands in the chat once more than before.

The words are in seven languages, and the dangerous verbs in about ten more. Some steps can still slip through: words that aren't on the lists, tabs, list entries and links in other languages, labels that mislead, and an unknown button
in an app that isn't recognized as one for shopping, rides, messages or money.

Password, payment and system-permission controls are never used: touching one ends the run and hands over. If an app was only allowed by being named, the first page with a password or payment field asks whether to go on
(`Gate.stays`, `Grant.CONFIRMED`).

What was confirmed is what runs. If the layout, automation or preference named in a question is another one by the time of the
yes, the call is refused.

**Allowing an app.** Whoever names an app in a request lets the assistant use it, so that asks nothing (`Gate.named`). The question (`ConsequenceKind.ALLOW_APP`) comes up for an
app nobody named, for one about money or passwords (`gate/SensitiveApps.kt`, by its name, so some will be missed), after the user took the permission back, and for whoever wants to be
asked about everything. A yes is the grant itself; it is saved and shown in settings. Reading the app's screen is part of it, and has a switch of its own per app. If the user turned
that off, `app_action` asks when it needs to read, and a no leaves only the screen text out. A no, or a grant revoked mid-conversation, holds until the conversation ends.

**One question at a time.** A question that comes up while another one waits is asked after it, and each answer is for the one on
screen. A question nobody answered in time, or whose phone was locked meanwhile, ends as `DECLINED` with a message that says which
of the two it was. Only a real no is remembered as one for an app that wasn't allowed.

**Messages.** A `Consequence` can carry a `Draft`: a name, the number or app, and the text. The user can change the text until
they say yes. The tool declares which argument the text came from (`Draft.param`), and the session runs the call with the text as
it was last shown, so a tool can't send another one. By voice, `SpokenDraft` matches a yes or no, "change ten to fifteen", "add…",
"remove…", "say…" and "change it", after which the next thing said is the whole new text. After each change it asks again. Those
commands are matched in English; a new text can be in any language. The question names who gets it and reads the text if it is short.

**Spoken answers.** `SpokenAnswer` matches the whole utterance in code as yes, no or neither. On neither, the question
stays open and says so. The answer never becomes a message to the model. If the turn was spoken, the question is read
aloud, and then [the microphone opens for the answer](#after-a-question). A press of Talk does that too (`Microphone.talkForAnswer`).

**"Without playing".** When the user says this (`PlayIntent.forbidden`), `PlaybackWatch` checks after every step of the
turn and before its reply. An app that started playing is paused if it may be controlled, and the result says so either
way. If playback can't be observed, the result says that once and doesn't claim silence.

## Which tools a request declares

`ToolScope` tells the model of **every tool that can be used, while there are at most 50**. The list has one order for the whole conversation, so what a service
has cached of it stays good. A tool that can't work now isn't in it: the instructions say in a line each what is off and where to turn it on.

This was measured with Claude Haiku 5.5, GPT-6 Luna and Gemini 3.5 Flash-Lite on 21 live tasks in other words than the tools use. Choosing tools by lists of the
person's words, declaring all of them, and letting the model search for them did the same tasks right. Searching took a request more, about a second. Lists of words
had to be written for every language, and a miss cost that request too. Declaring all of them costs more tokens, nine of ten from the cache.

**With more than 50** a request has a part of them. Each tool names a `ToolGroup`:

- **`CORE` is always there**: windows, sets, undo, music, routes, searches, the car and apps. A tool that names no group is in it.
- **Another group comes** when the model asks for it with `more_tools`, which lists the missing groups in a line each, when there are results its tools go on
  with (`ToolGroup.results`: found places bring the tools that compare them), or when one of its tools ran, also by a local command.
- **It stays**, so "and make it louder" finds its tools. Groups go at the end of the list in the order they came, which keeps what is cached.
- **It leaves** only when another one comes and there would be more than 30 tools. The one unused for longest goes first, never one that this request or the one
  before it was about. With the conversation all of them go.

What is declared is about room only. A call of any tool runs, declared or not, and passes the same gate.

## When to ask

Harmless things happen without a question, dangerous ones ask. The user can change that by kind. `gate/Asking.kt` has the rule and
the choices, `AskingPort` reads them, and `Gate.confirm` alone applies them, at every question, so a change counts at once. If the port
throws, everything asks.

- `AskingTopic` groups the `ConsequenceKind`s into what a settings page shows. `harmless` says which side a topic is on. A kind in no topic
  can't be turned off. That is `SPEND_MONEY`, and every new kind until somebody puts it into a topic. **A new kind needs that decision:** a
  test fails until it has one.
- `AskingPreset`: `WHAT_MATTERS` is the rule, for whoever never chose. `EVERYTHING` also asks about harmless kinds that are added later. `NEVER` is kept by kind, so
  something dangerous that is added later asks until the user chooses again.
- Most topics ask every time or never. `APP_STEPS` (`SUBMIT_IN_APP`, `UNCLASSIFIED_APP_ACTION`) has `ONCE_PER_TASK` too: one
  yes covers more steps of these two kinds in the same app until the turn ends, and the question says so.
- Whether the phone is locked makes no difference.
- **What can't be taken back still waits.** Without a question for `SEND_MESSAGE` or `PLACE_CALL`, the user is told who and what, and it goes ahead 5 s after that was said
  (`Countdown`). "Stop", Cancel, a press of Talk or a change to the text ends the countdown; the last two make a question of it, which needs a yes. The microphone doesn't open by itself for this,
  since it is an announcement.
- A question that isn't asked isn't counted, so the result has to say what was done, and `undo` takes back what it can: windows, playback, timers and lists, and also a
  new automation or preference (`TakesBack`). Everything else stays: availability, grants, the checks before and after
  `execute`, and the result. No tool knows about the choices.

**It still asks:**

- if `Consequence.always` is set, because what would be sent, or to whom, isn't in the user's words. `app_action` sets it once
  it has typed something the user didn't say (`InAppActions.dictated`), for each step in that app that sends, calls or can't
  be told from one, also in later turns, until a Send button was pressed;
- after a stranger's text, for what [the user didn't ask for](#one-call-in-order), and always for what they said not to do. `remember_preference` counts as asked for
  only with words the user said, because what is kept counts as their wish from then on;
- if a message or call isn't the user's own: a word of the text they didn't say, somebody they didn't name in this request, or a name that only sounds like the one they said. A reply
  without a name goes to the conversation they heard last;
- if anything in `Consequence.also` asks. Enter outside a search field may send, so it asks if messages do;
- to allow an app, or its screen, that the user has allowed and turned off again (`AppPermissions.withdrawn`).

With `ALLOW_APP` turned off, the first use of an app saves both grants, so its screen goes to the provider from then on.
Whoever offers the choice has to say that.

## What stays on the phone

A tool names the kinds of private data its results can hold (`Tool.holds`, `PrivateData`). `SharingPort` says which of them the user keeps on the phone.
It is read at each call and request, and what can't be read is kept. Results of the other kinds go out as declared.

- **The provider gets** `answered_on_phone`, a status and a sentence made of the tool's `plain` words. "Nothing found" is reported as `ok`, and there is no count.
  The context says only that there are results, without ids or labels.
- **The user gets** the card and `Tool.told`, in code's words. If the provider is lost in the middle of the turn, they still do.
- **Whether something has to follow, only the model can tell.** So these tools are declared with one argument more, `completes_request`. If it is true, everything
  went well enough and code has words for all that was done, the turn ends without another request. Without it, the model is asked again.
- **The model's words** are used after such a result only if it also read something that it was given, such as a web page. Then they follow what the phone says. Otherwise code
  tells every step ([as after a refusal](#when-something-is-refused)), so a model can't make up what it wasn't given. The price: what it knew without a tool isn't
  said then. In the first case it is told to say nothing about the kept result, and that isn't checked.
- **References work without the content.** "That one" and "the second one" are resolved here. Picking a choice on the screen sends its number, not its name. A tool that asks which one
  returns its choices as `selectable` items, or resolves the number itself, as `navigate` does (`ReferenceResolver.nth`).
- **When the user adds a kind,** the host calls `end` first, because earlier replies can repeat what those results said.

## Ports the Android app implements

`ModelProvider` (or `HttpPort` for `ChatCompletionsProvider`), `AudioPort`, `ConfirmationPort`, `WebSearchPort`, `WebPagePort`, `PageOpener`,
`PlacesPort`, `AppCatalogPort`, `MediaCatalogPort`, `PlayerPort`, `NavigationPort`, `SavedPlacesPort`, `AppControlPort`,
`PhoneLockPort`, `AskingPort`, `SharingPort`, `MessagesPort`, `TextingPort`, `CallsPort`, `ContactsPort` (together `PeoplePorts`), `CalendarPort`, `PhoneControlsPort`, `AutobahnPort`, `OutcomeWatcher`, `RailNavigator`, `Today` and `PreferenceStore` (or use `JsonFilePreferenceStore`).

`CapabilitySwitch` is optional. The Android app doesn't pass one, so every capability is on and no setting switches
them. If a port is missing, `StandardTools.registry` leaves its tools out.

## What the Android port needs from the session and the ports

- **Listeners.** `onTurn` and `onReplyText` are single slots: assigning replaces the listener, and they are called
  first. `addTurnListener` and `addReplyTextListener` add more, each returning a `Subscription` (`close()` to leave). If
  a listener throws, the others still run, then the first failure is rethrown.
- **Transcript.** `addTranscriptListener` gets the recognized words of each _spoken_ turn (the microphone's utterance,
  or `submit(UserInput.Speech)`), before the model sees them and before the turn can be cancelled. Typed text doesn't
  come here. Show the transcript, but don't log it.
- **Manual takeover.** `session.manualTakeover(pane)` stops automation bound to the pane and leaves the selection alone.
  `tapPane(pane)` does that and also selects the pane.
- **Navigation.** `NavigationResponse.Requested(app, guidanceObserved, shown)`: `shown` is `OPENED_ON_PHONE`,
  `SHOWN_IN_PANE`, `PLACE_ONLY` (the place on a map with no route started; the reply says so and never claims guidance)
  or `UNSPECIFIED` (the default, which leaves the reply unchanged). The result's facts carry `shown`.
- **Permissions.** `AppPermissions(store: GrantStore = InMemoryGrantStore())` writes grants through and reads them back
  when it is built. An unreadable store grants nothing, and a grant that can't be saved isn't made. A revoke always
  takes effect and notifies first; then any storage error reaches the caller.
- **The phone's lock.** Behind the lock, or with the screen off, no app shows, except on a display whose apps go on meanwhile.
  `DashboardHost.lock` (`PhoneLockPort`) says so for the display the person asks from, and is asked at each call. While it answers null,
  apps can be opened and used there. A window is still placed, and the reply says at once to unlock
  the phone to see the app. `navigate` starts nothing: a map in a window takes no route then, and what Android does with one sent to
  the phone's hidden screen can't be known. `app_action` does nothing, keeps its run and doesn't ask to allow the app. The result's
  facts carry `phone` (`locked` or `asleep`).
- **No network.** `AssistantSession(offline = ...)` is asked as a turn starts. Return true only if the model certainly can't be
  reached, because then it isn't asked ([Without the model](#without-the-model)).
- **Signals no car reports.** Those in `StandardTools.registry(unreadable = ...)` are left out of `vehicle_reading`'s "all".
  Asked for by name, the answer is that Autobahn can't read them.
- **Media.** `PlaybackState.title` and `artist` are what the app calls the thing that plays. Fill them in: a player's ids are often not those
  of its library, and without a title nobody can say that the right song plays. `MediaItem.playable` is false for a folder.
- **Operating apps.** `AppControlPort.off` says why no app at all can be operated now, and where to turn it on. `app_action` isn't
  declared then.
- **Media search.** `playback_change` is `unchanged`, `changed` or `unverified`. If the app's playback state is
  `UNKNOWN` before or after, it is **unverified**: `playback_unchanged` is null and the reply says so.
- **Opening hours** (`PlaceHours.fromJson`) are read one weekday at a time. A day that is missing or has an unreadable
  interval is unknown; the other days survive.

## Messages, calls and contacts

Seven tools in two [groups](#which-tools-a-request-declares), `messages` and `calls`:

| Tool | Does |
| --- | --- |
| `messages_read` | Reads what waits in the phone's notifications, one conversation at a time, newest first. Then "next", "again", "all of it" and "stop" go on without the model |
| `message_reply` | Answers a conversation through its own notification |
| `message_send` | Writes to somebody. If they have a message waiting, in the app that was named or in any, it is a reply there. Else it is a text message |
| `message_handle` | Marks a conversation as read, or shows no banners for it on this drive |
| `call_start` | Calls a contact, a number the user said, or back who they missed |
| `call_control` | Answers, declines or hangs up |
| `contact_name` | Learns or forgets that "Mom" is Maria Example |

- **Nothing is kept of a message.** `MessagesPort.waiting` looks at the notifications when it is asked. An id stands for one conversation in one notification, so a reply can't reach
  whoever the same notification is about later: that is `Handed.MOVED`.
- **"Sent" means what Android tells.** For a text message it is the network's answer, and "hasn't said yet" without one. An app was only *handed* a reply. A call counts once one was seen.
- **Who is meant** (`PeopleDesk`). `Names` compares on the phone: the whole name, one word of it, its beginning, then its sound ("Ana", "Kristof"). Only the best kind of fit counts. Two
  people are never decided between: the user is asked, with the number or app that tells them apart, whoever they reach most first. The model gets the name as it was said and at most five choices.
- **`PeopleBook`** keeps what the user calls somebody, and how often they wrote to or called a contact here. No message, no number. It has a file of its own and isn't among the preferences, because
  those go to the provider with each request.
- **A new WhatsApp, Telegram or Signal message** can only be written in that app's window: they give other apps no way to send one. The tool says so. If assisted control is on, the model can write it there,
  and the question names the chat and the text.
- **Emergency numbers** are never dialed. "Call 911" and "call an ambulance" are handled on the phone at once, also without a network or a permission. The dialer opens if somebody can see the phone;
  else the user is told to dial.
- **What asks.** Sending and calling. Not reading, marking as read, muting, answering, declining or hanging up, nor learning a name, unless a stranger's text was read and the user's own words don't ask for it.
- **While it rings** a press of Talk opens the microphone, and "answer", "decline" and "hang up" are understood here (`Tool.spoken`), because a ring is shorter than a request.

## Adding a tool

Implement `Tool`: name, description, `group`, `params` with `RefKind` for references, `capability`, `sensitivity`, optional
`assess` for app/grant/driving/consequence, and `execute` returning a `ToolResult`. Declare what a provider may see, by
name, for item fields and facts alike: `ownFields` for Autobahn's own ids, enum words, counts and times, `outsideFields` for
anything that can hold text from elsewhere. **What you don't declare stays on the phone.** Messages are sent as data unless
`ownMessages` is true; then mark each result that names something from outside with `outsideWords = true`. Use a new built-in
tool in `UntrustedContentTest.outsideTextOfEveryToolReachesTheProviderAsDataOnly`, which fails until you do. Register it with
`StandardTools.registry(...).with(MyTool())`. The declaration, when it is sent, resolution, gate and disclosure all come
from the registry, so you don't touch the session or the prompt builder.

**Say what people say for it** (`Tool.sayings`, `Topic`). `WhatToSay` makes all of these from the tools, and there is no second list:

- the page **What can I say?**, by topic. What doesn't work yet is there too, with why and where to set it up (`Tool.lacks`, by default the tool's `availability`);
- the examples on Talk's empty page: `Tool.suggestion`, first what goes on now (a route, a timer, music), then other topics;
- the answer to "What can you do?", which the `autobahn` tool gives without the model (`Tool.spoken`). On the phone it opens that page, in the car it shows three sentences.

`PhoneAndSettingsTest` fails for a built-in tool without sentences.

**Name a group.** One line: `override val group = ToolGroup.AUTOMATIONS`, or one of your own,
`ToolGroup("timers", "timers and reminders", "timer*", "remind me", "wecker*")`. Without it the tool is part of every request, which
is right only for what most requests need. Keep the description short: say what the tool does and when to use it, and nothing that the
parameters, the results or the instructions say as well.

The session never looks at a tool's name. What it has to know, a tool declares. The defaults suit a new one:

| Property | Default | Say it when |
| --- | --- | --- |
| `outsideText` | `OTHER`: private, and by strangers | its outside text is only names, a public page, a message... |
| `holds` | messages for a message, the calendar for an event, else nothing | results can hold [a kind of private data](#what-stays-on-the-phone) |
| `wordsOut` | nothing leaves | an argument goes to a service. **Only you can know this** |
| `plain` | "Done: trip cost." | always better: what it did, and what it was about, without a name from outside |
| `told` | the message, and the names of up to five things a reading tool found | the answer isn't in those names, as with a speed. If the user keeps the data on the phone, this is all they hear |
| `changed` | true unless it only reads | a call can succeed and change nothing |
| `laterStepsNeedIt` | false | later calls of one response work on what it leaves, as with windows |
| `opensWindow` | false | it only shows an app |
| `forgotten` | nothing | it takes back something the conversation may quote |
| `prepare` | nothing | `assess` needs something that takes a moment to look up, or "which one?" has to come before the question |
| `spoken` | null | it understands a few exact words without a model: at once ("next" while messages are read), or only while no model can be reached |

A result can end with a question of its own (`ToolResult.question`). It stands apart from the message, so that the [microphone opens](#after-a-question) for it and never for a question in somebody's message.

Implement `TakesBack` too if it changes something of its own, and name each change in `ToolResult.undo`: then "undo that" reaches it. If one result
holds text by somebody else than the tool usually does, set `ToolResult.textFrom`.

 `unit/ExtensibilityTest` shows this with
`examples/TripCostTool`.

## The dashboard by voice, and one Undo

Nine tools, in the words of the interface: window, set, layout (only a saved one), edge and side. `window_place`, `window_change`,
`window_close`, `sets` and `undo` are core tools. The rest come with their [group](#which-tools-a-request-declares).

| Tool | Does |
| --- | --- |
| `windows_describe` | What is on screen, in the other sets and put away. The context of each request says the same in fewer words |
| `window_place` | Opens an app or moves its window |
| `window_change` | Sizes, even, full screen and back, put away, bring back, swap |
| `window_close` | Closes any open app, in every set |
| `window_app` | The app's own window buttons: Back and try again. Needs no accessibility service |
| `sets` | Go to one, make one with several apps, close one, close everything |
| `layout_open`, `layout_manage` | Opens a saved layout as a set; saves, renames, deletes one |
| `undo` | Below |

- **An app that is asked for can be used.** Without a place, it goes where a tap puts it, if it is at least as large as a small phone there, upright
  (280 × 426 dp) or on its side (426 × 320 dp). Otherwise it gets a set of its own, and the others stay as they are (`DashboardHost.asked`, `:core`'s
  `SetPlans.asked`). One that is open but smaller changes places with the largest window. What kind of app it is makes no difference. The reply says
  where it went. An app opened to show something, such as a page from a card, goes by this too. A tap and the automation action `open_app` keep the
  tap's rule (`going`), and so do a side, "beside X" and a set that the person named: there it goes, however small, or is refused.
- **Sizes are the places where a line rests.** Bigger goes to the next one that is at least a quarter longer, biggest to the last. If it can't grow any more, the
  reply says so and names full screen. Putting away is what pushing a window
  into the edge does, so the edge brings it back too. "Exit full screen" also works for a window that a line left alone.
- **Sets have no names.** `RefKind.SET` takes last, next, previous, a number or an app in it.
- **Only the display Talk was opened on** is changed. Asked for something on the other one, the model says that it can't. While there are
  two, the context and the replies name the one they are about.
- **One request closes one thing.** A model that hears "Clothes tunes" may not close the window beside Tunes as well. After the first
  `window_close` or closed set, the next one needs its name in the user's words, or a word for several (`CloseIntent`: "and", "both", "all"
  and the like in seven languages). Local commands and workflows aren't affected.
- **Undo on the edge.** The host hears of each edit (`DashboardHost.edited`) and offers it for a few seconds, as after a tap.
- Accent colour, text and icon size and dragging a line are touch only.
- **A result says what changed.** `changes` has each window that moved or got another size, with what it was and is ("752 x 200 dp at the bottom", "372 x 1132 dp on
  the right"). `outcome` is `changed` or `unchanged` where no app had to appear. An empty list or "nothing to observe" was read as "nothing moved".

`undo` takes back everything the last request changed, however many tools it used. Call it again for the request
before that. The session tells each `ChangeAware` tool about every change as it takes effect, along with its turn.

- The screen goes back through the editor's own Undo steps, so on-screen Undo continues from there. `ScreenEditor.undone` says beforehand
  where they lead. If that isn't the screen before the request, that revision is restored in one step, and no older state shows on the way.
- Going to another set is no step. Undo of it goes back, and going somewhere by hand doesn't count as a change since.
- A renamed layout gets its old name back. Playback that was started, paused or skipped is put back.
- Actions inside an app, a route already handed over, saved, replaced or deleted layouts and automations stay, and the
  reply names them.
- After another manual change, only that change is undone, and the reply says so.

A tool that can take back its own changes is a `TakesBack`: its result names the change (`ToolResult.undo`), and undo hands that back, the newest first. Timers, reminders and lists do
that, a new or changed automation, something newly remembered, an added event, the phone's controls, Autobahn's settings, whose messages come up, a new or renamed place, the choice of map app and the route.

Each display has its own layout, so requests are remembered per display. "Undo that" works from either display and names
the one it changed. If the car is gone (`DashboardHost.isOpen`), what it showed stays as it was and the reply says so.
`autobahn` changes the theme and the edge's side, too, and undo puts them back. A theme and its undo change only the display you asked from, through the host's `modeSwitch`, as an automation's
`set_theme` does.

## Timers, reminders and lists

Four tools in two groups: `timer`, `reminder` and `wake_alarm` (`ToolGroup.TIME`), and `list` (`ToolGroup.LISTS`), whose list called "Notes" holds the notes.
They work on `Day`, which the host builds and keeps, because a timer rings with the assistant off too.

- **`DayBook`** has the timers and reminders, **`ListBook`** the lists. Each is one small file through `KeptFile`, written as the automation rules are: a
  change is on the disk before it counts, and a file that can't be read is moved aside. What *ends* something counts even if it can't be saved.
- **The host** gives a `Moment` (the wall clock, one that nobody can set, the boot and the time zone), wakes at `Wakeups.set`, and calls `DayBook.due()` then, at
  every start and after the clock or the time zone changed. `due()` says each thing once, and what is more than two minutes old as late. `came(ids)`
  is for reminders that wait for the car.
- **Clocks.** A timer and "in ten minutes" are lengths (`Deadline`): setting the clock doesn't change them. "At five" is a time of the calendar: five o'clock
  wherever the user is then. A repeating reminder keeps its last time as one, so it comes once on a day whose hour comes twice, and an hour later on
  one that skips it. Of a repeating one that was missed for days, only the last is told.
- **Times in words.** `SpokenTime` reads lengths, times, days, repetition and the car's events, whole or not at all. The model passes seconds, `17:00` or a
  local date and time, and code checks it against now. An hour that could be in either half of the day is the next one that comes, or the one by day if it repeats.
- **Whose words.** An entry remembers whether the user said it (`said`). If a model wrote it after reading a stranger's text, a result that reads it back says so
  (`ToolResult.textFrom`), and it counts as a stranger's text again. After such text was read, nothing is removed unless the user's own words ask
  for it (`RemovalIntent`).
- **Undo.** Each tool `TakesBack` its changes: `undo` calls it, and Settings does. If the thing was changed again since, it stays. A cleared list comes back with what was
  added since.
- **`wake_alarm`** goes to the phone's clock app (`ClockApp`). It says "will wake you" only if the phone's next alarm is that one, else that nothing can be seen. If the
  clock can't be reached, it offers to ring here, which is a reminder that rings.
- **The timers' card** is always of all timers (`Day.timersCard`), so that whoever shows one can put it in the place of an older one.
- **Limits:** 20 timers of up to 24 hours, 100 reminders up to a year ahead, 30 lists of 200 entries of 500 characters.

## Searching, reading and showing the web

`web_search` is a core tool while a service is set up. Two more are the [group](#which-tools-a-request-declares) `web`, which comes with every result.

| Tool | Does |
| --- | --- |
| `web_search` | Titles, sites, snippets and ages. News, days, a site and a country narrow it, where the service can. What is dated too early is dropped here too, also where only the title says that a page is about an old game |
| `web_read` | The text of one page, 6,000 characters of it. Of a longer one the beginning, or the parts about `about` |
| `web_open` | The page in a browser window. Not declared where `PageOpener.off` says why not, as in the car |

- **Which addresses.** Only those of results, and a link that stands, whole, in the person's words of this request (`PersonLinks`). A page's text can't
  name one: an address can carry private words out. `RefKind.PAGE` finds pages of earlier searches too.
- **Pages as text.** `web/HtmlPage` goes through the HTML once and keeps what is in `article` or `main`, else everything but menus, forms and
  lists of links. It drops what the page's own markup hides and invisible characters. What only a style sheet hides, it can't tell. Of a wiki it drops
  notices such as "This article is about ...", and puts the box of facts behind the text. `web_read` leaves out a heading that only repeats the title.
- **Snippets as text.** Services return Markdown in pieces. `web/Snippets` makes plain lines of it as it comes in, for the model and the screen alike, and takes the
  site's name off a title. A row on the screen has the title, the site and the age, and a whole sentence or two if there is one. Tables, menus and headings aren't shown.
- **Languages.** Pages in the language of the question come first, or in the phone's where the question doesn't show one (`ReplyLanguage`). The service is asked for that
  language if it can. Others come after them, another script last, and are left out once there are three without them. A search in another script brings its own language.
- **A page that can't be read** is a result without anything in it, not a refusal, so the reply keeps what else was found.
- **All of it by touch and knob.** A press on a result reads it. Where a page can't be opened, its card has **Show all** in place of **Open**.
- The last four pages are kept in memory for 15 minutes, for the cards.

### The card for an answer

A model leaves out a step that only fills a card. So once it has answered, code makes one card from its reply and from all that was found (`WebAnswers`, through
`AnswerAware`). It takes the place of the results' own cards.

1. **A score,** if the reply names one: two names and two numbers close together. "They fell to the Otters 23-20" is enough, with the other side in the question.
   `web/ScoreText` looks for a score of these two in the pages' own words, and the card has the names, the points, the state and the time from the page, not from the reply.
   Several games are rows of one card.
2. **The page that was read** in this turn, with its own description or beginning.
3. **The page the answer is from,** or the two or three: those that share the most words with the reply. No card, if it says that it found nothing.
4. **The whole list** only if they asked for one (`list`) or the reply ends with a question.

There is no score card if

- another page has a different score for the two from about the same day. An older meeting, a score on the way and what somebody predicted don't count: `ScoreText`
  reads the day that stands with a score or in the title, and leaves out words such as "prediction" and "halftime lead"
- the reply says it the other way round than the page
- the game was going on and the page has no time, or is more than 5 hours old
- nobody could tell from the words which side has which points, as in "Gulls vs. Otters: 3-1", where some put the winner first.

"Final" and "Going on" are only there if the page says so. If a page is new and its game old, the card has the day. Verbs are English with a few of six more languages. Names
need Latin letters with capitals in the reply, or have to be in the question. What it can't tell gets no card, and the reply says it in words.

## The calendar

`calendar_read` tells what comes next, a day, one event by its name, or whether a time is free. `calendar_change` adds, moves and cancels. `CalendarPort` gives events as
Android keeps them, so the days and time zones are worked out here (`CalendarTools.kt`, `DayWords`).

- **An all-day event** has its times in UTC and is on its own day wherever the user is. Timed ones follow the phone's time zone.
- **Unread is not empty.** A calendar that couldn't be read never sounds like a free day. "Am I free" says that nothing is in the calendar, not that the user is free.
- **Next** includes a meeting that began up to 15 minutes ago: somebody who is late means that one.
- **It asks by itself,** after looking the event up, so the question has its real title and time. Then it reads the event again. If it changed meanwhile, nothing is done.
- **It reads back** every change, and says it is done only if the calendar shows it.
- **It always asks** if others are invited. While a stranger's text is in the conversation, it also does if the user's words don't ask for that kind of change (`CalendarIntent`), and for every
  event after the first in one request.
- **Of a repeating event** only the one time is changed. Events that somebody else set up aren't changed.
- **Several calendars:** it asks once which one to add to, if there is more than one main one, and keeps the answer.
- **Going to one:** `navigate` takes an event as a destination. `EventPlace` tells an address from another name, and from a link, a video call or a telephone number, which lead nowhere.
  An address goes without a question if the user meant that event. Everything else asks and shows what the event says.

## The phone, and Autobahn itself

`phone_control` reads and changes the media volume, Do Not Disturb, the flashlight and the brightness (`PhoneControlsPort`). Android may ignore a change without a word, so it reads each back and
says only what is so. For Bluetooth, Wi-Fi, the hotspot and airplane mode it says why no app can switch them.

`autobahn` is one tool for the settings in `OwnSetting`, whose messages come up, the connection, the settings pages and Exit (`AutobahnPort`). A setting belongs in that list only if nobody sees,
hears or may do more through it and it can be set back. The others are in `ByHand`: the tool says where they are. Pages open only from the phone. Exit asks, with what it takes to come back.

## The user's own player and places

**Music by name.** `media_control` takes what to play or queue as a name ("Chlorine", "the album Trench") or as something found
before (`Param.orName`). For a name it searches the app and decides in code (`NamedMedia`): it plays what is called exactly that, also with its
artist, or the only thing that fits. Otherwise nothing plays and the person gets the choices. Naming one of them, or tapping it, within two minutes
isn't asked about again. With "don't play it" a name is only looked up, whichever tool the model picks.

It then waits up to three seconds and compares what the app says it plays, by id or by title. If the app goes on with what it had,
the result is `UNSUPPORTED`, so the model's words aren't used. If something else plays, or the app doesn't say what, the reply says so and
isn't verified.

`media_control` without an app goes to `PlayerPort`, the player the user's playback keys control. No app has to be
allowed for it. With or without an app, play and pause wait up to a second until the player shows the change. If it
doesn't, the reply says what the player still does, or that it can't be seen, and the result isn't verified. A player that won't show its library but can play by name answers a search with
`MediaSearchResponse.ByName`; `media_search` then says nothing was found or checked, and the result isn't verified.

`navigate` accepts the name of a saved place (`SavedPlacesPort`). `tools/SavedPlaces` matches it on the phone, for the
model's calls and for commands handled without a model. If a route is running (`NavigationPort.routeRunning`), a
new one takes its place, and the result says so (`replaced_route`).

When several saved places match, the user sees the names and the model gets references scoped to that question. Choosing
by its number or name starts the route. If the model picked it after reading a stranger's text, the question names the place. End, a disconnect, another such question or successful navigation retires the
references. A tapped label still counts as the user's input.

## The drive: route, places, parking, weather

| Tool | Does |
| --- | --- |
| `route_status` | The next turn, arrival, and what is left, from the map app's notification (`RoutePort.look`). Says so when the app doesn't tell or Autobahn may not look |
| `route_change` | Adds a stop, leaves out tolls, highways or ferries, ends the route |
| `map_app` | Tells and chooses the app that takes routes. `automatic` gives the choice back to Android |
| `saved_places`, `place_keep` | Lists, saves, corrects, renames and forgets the user's places, and clears the recent ones |
| `parked_car` | Where the car was left, and the way there on foot |
| `weather` | Now, by the hour, and a week, with official warnings |

- **A route never loses its end.** A map app takes a stop only as part of a whole new route. So `route_change` needs the destination: from the route Autobahn started (`RoutePort.trip`), or from the
  user, whom it asks. The reply names every stop and the end, and so does the question, for whoever wants one. Someone who changed the destination in the map app itself hears the old one and can correct it.
- **An event is a destination or a stop too,** in `route_change` as in `navigate`, by the same rule (`EventPlace`). So "take me to my next meeting and get gas on the way" is one trip, handed over at once or as a
  route and then a stop. For that, a model may name an item by its exact id from any list it read for the same request (`Errand.read`). In any other case the newest list counts.
- **Undo gives the map app the whole route from before again** (`RoutesBefore`), if Autobahn knows where that went. If none ran before, it ends the new one. All that one request did to the route is one change.
- **What an app can't do is said before anybody is asked.** `RouteApp` says how many stops and what to avoid it takes.
- **A route has ended only when it is seen to.** `RouteEnd.Told` is told as "it still shows one".
- **`place_keep` asks from `execute`** (`ToolContext.confirm`), because only the stored list says what would be lost. `SavedPlacesPort.keep` gets exactly what the question named and
  refuses if that has changed. Replacing and forgetting ask (`SAVED_PLACES`); a new place is harmless (`NEW_PLACES`), and "undo that" takes it back, as it does a new name and the choice of map app. An address they didn't say, after a stranger's text was read, always asks.
- **An address is no preference.** `remember_preference` refuses one (`Addresses`), because preferences go out with every request.
- **Near me.** `places_search` looks up a position only for `near: me` or `on_route`, or without a town if the service can't do without (`PlacesPort.needsArea`). The reply has the nearest ones with distance and direction, made in code.
  If the service is off or doesn't answer, or without a position, the search goes to the map app, which knows where it is, and the reply says so.
- **Hours that nobody knows** are said to be unknown. If that is so for all the places found, they are listed all the same.
- **Kinds of places** (`PlaceKinds`) are in the languages of the app, with OpenStreetMap's words for them. `route_change` uses them too, to tell a kind of place from a name.
  On the way means towards the destination in a straight line, if the service can do that and the destination is known, else near where the user is now. The reply says which.
- **`weather` makes its answer in code** (`WeatherWords`): yes or no first, then from when. A severe warning is told whatever was asked. On a route Autobahn started, whoever asks about the weather here
  also hears about the destination, if that is more than 30 km away. With `at`, an event or a found place, it takes the event's day and the town in the address. No words of the event leave the phone, so nothing is asked.
- **`HerePort` is asked only when a request needs a position.** Its `NotHere` says why there is none, and what to do.

`session/DrivePhrases` answers the commonest of these in English without the model or a network.

## Using an app

A request to the model costs one to two seconds, whatever it is about. So `app_action` takes the whole way through an app in one call, and code goes it at the speed of the app:
`steps: ["tap Search", "type Skylark", "tap Skylark", "tap Season 2", "tap Episode 2"], then: "plays"`.

| Part | What it does |
| --- | --- |
| `AppSteps.kt` | What a step says (`AppStep`), what has to be true at the end (`AppGoal`), and which control a name means (`AppName`, `AppChoice`). No session, no app |
| `StepWalk.kt` | Goes through the steps: waits for each control, uses it, and stops where none fits |
| `AppActionTool.kt` | Judges and carries out every single press (`Hands`), and says what came of it |
| `AppTrail.kt` | Where this request has been in the app. Notices circles and steps that lead nowhere |

- **Names.** Exactly the name, then the same words, then a label that contains it; "S2:E2", "2. Title" and "EPISODE 2" are understood, and number words in seven languages. A bare number
  in a label (unseen episodes, a year) isn't part of the name. Of the same name under several headings the first one counts, because an app puts its own library before other places. Several equally good
  ones under one heading stop the walk.
- **Waiting.** A control that is new on the screen is used at once. One that was there before the last step may belong to the old screen, so it is only used once the screen has changed and settled, or
  clearly doesn't change. Every fixed time in `StepWalk` says why it is there.
- **Finding.** What isn't there is looked for by scrolling: the row its neighbors are in, towards its number, else the page. A button that shows only another season opens the list of them.
- **`play TITLE season S episode E`** is a way of its own, for any media app: its search, the title, the season, the episode, "Play" if one tap doesn't start it, and a look at what the player says. It starts from the
  page that is open if that is the title's. A player that lies over everything and has no search is left with Back first. Without a season it presses up to four things of that name until something plays: the first can
  be a suggestion that only leads to the results, or a result that takes a press and does nothing.
- **Sites and fields.** "go to example.com" types the address into the address bar. "The address bar" and "the search box" mean the field that is for that, whatever stands in it, and "Search" is never the button beside it
  that listens. Where a page has scrolled a browser's address bar away, its key opens it (`UiActionKind.ADDRESS_BAR`).
- **Enter** follows typing in a field that looks something up. In a field that only the way to it shows to be a search, it waits whether results come while typing. In any other field it could send
  what was typed, so it is a step of its own.
- **The end.** `then` is checked by code: the app's player, the message on the page, a control that shows or is gone. "Shows" something that nothing on the screen is called counts as not checked, since it is often
  only a description. The result says so, with the screen after the last step, which stays in the history until
  the answer is given. A message only counts as sent once it is seen to stand on the page.
- **A list is no way round anything.** Each press meets the same checks and questions as a single one, right before it happens. A touch, Stop or a "no" ends the list.
- **Several of one name.** A tap stops and asks which. `play` takes the first that isn't an ad, and the result says which one it was.
- **Stopping.** At the first step it can't place, or that is none ("buy the gems"), the result has what was done, why it stopped, the screen and the ids of what could have been meant (`tap #0.2.1`). The model then gives the rest in one more call.
- **Going nowhere.** That an app changed is no progress. A step that was taken from the same screen before isn't taken again, and four steps that lead nowhere new end the run for this request.
- **Room.** A window less than 320 dp wide or high is made as big as it can be first, and stays so. An app that left its window is started in it again.
  If the window moves to its display while it is looked at for the first time, the steps begin once more by themselves.

**Pictures.** A game draws its buttons itself, so there are no names to go by. If a screen has fewer than three named controls, the result brings a picture of the window (`ToolResult.picture`), and a step is a place in it:
`tap 50% 89% Claim`, in percent from the left and from the top, with what is written or drawn there. Percent, because a service may resize the picture. The message also says how big the picture is: without that one model
took another height for granted and was off by up to a fifth.

- **When not.** The app's screen isn't shared, it is about money or keys, a control asks for a password or a payment, or something plays there.
- **One place a call.** After a press the picture is out of date, so the walk stops there and the next one comes with the result. "wait 5 s" is for a game that loads.
- **Judged like a button** by what the model says is there, with any price: "80 gems $4.99" asks. Nothing on the phone can check those words. A place without words is no step.
- **Whether it did anything** is seen by comparing how bright the two pictures are in 16 by 16 fields. Four presses that lead nowhere end the run, and the same words count as something new five times.
- **How it is sent.** `ChatCompletionsProvider` puts it into a message after the tool results, since only one in the user's role can hold a picture. If the service refuses that request (400, 404, 413, 415 or 422), it asks once more without, and
  the model says that it can't use the app.
- **How long it lives.** `Picture` alone holds the bytes. The session drops them when a newer one comes and at the end of the turn. Recordings say only that there was one. After one was shown, a search without a single word of the user's asks first,
  because its words may be from the picture.

`op`, `node`, `action`, `text` and `enter` do one step in a call. They aren't declared to a model (`Param.offered`). Saved workflows use them.

## Without the model

If the provider can't be reached (`FailureKind.NETWORK` or `TIMEOUT`, before anything was done), `session/LocalCommands`
tries the sentence. It is English only and knows: open, put beside (or left, right, above, below), swap, close, full
screen, make them even, put away, bring back, last, next, previous, new and close set, switch layout, play, pause, next, previous, undo,
go to a saved place, "what's my next turn", "when do we arrive", "how far is it", "stop navigation", "use Waze for routes", "where did I park" and "what places have I saved".

Timers, reminders, alarms, lists and notes work too (`session/LocalDay`), such as "timer for ten minutes", "remind me at five to call Sam" and "add
milk to the shopping list".

Of the phone, Autobahn and the calendar it knows the commonest sentences (`LocalPhrases`), such as "louder", "exit", "what's next", "am I free at three" and "take me to my next meeting".

These become ordinary tool calls, so names, grants, questions and "without playing" work as usual. Joined commands
("open Maps and pause") run in order up to the first one it doesn't know, and the reply says the rest needs the
assistant. Everything else fails as before, with a message about what still works. For a minute after a failure, known
commands run right away without waiting for the provider to fail again. The reply mentions the simple-commands limit
once per outage.

If the phone has no network as the turn starts (`offline`), the provider isn't asked at all: simple commands run, and
everything else gets the `NETWORK` answer at once. The minute above doesn't start then, so the provider is asked again as soon as
there is a network.

The model isn't told later which places you named in the meantime. Its history gets one of `PlainResults`' sentences
instead. Speech still needs a recognizer that works offline.

## Local first

With `AssistantSession.localFirst` (off by default in the library, on in the Android app), exact English commands for
playback, undo, saved layouts and windows run without a task-model request. Examples: “Switch to my Desk layout”, “Swap
the two windows”, “Make Calculator wider”, “Make them even”, “Put Calculator away”, “Last set”, “New set with Maps and Music” and “Exit
full screen”.
“Louder”, “Mute”, “Turn on the flashlight”, “Dark mode” and “Exit” run locally too. A name must resolve to one visible window, and a resize must match its split axis. A name nobody knows goes to the model,
since it may have been misheard. This applies to typed, spoken and delegated turns. Saved workflows always run locally.

With two sibling windows, “Swap the windows and make Clock bigger” and “Swap the two windows, then show Clock full
screen” can also run locally, optionally after an explicit “Exit full screen, then …”. `LocalWindows` checks the entire
sequence first, then `WorkflowRunner` verifies each edit before the next. One Undo covers all of them. This path never
opens or closes anything, guesses a label or runs arbitrary compound commands. The savings are in [request counts and
sizes](../docs/ASSISTANT_EFFICIENCY.md).

Timers, reminders, alarms, lists and notes run without a request as well (`session/LocalDay`), if nothing about the sentence is open: the time is there,
the timer or list exists, and only one thing is to be written down. "Stop" while something rings runs even while a question waits.

Everything else goes to the model whole:

- unresolved compounds, unfinished sentences and questions
- anything that might answer a pending question
- "play NAME", and "play" or "next" while something is chosen or listed
- undo after a request that was cut short
- an app name that isn't exactly one installed app seen to play media

Local commands use the same gate, grants and tools as a model's call. If one fails, the model isn't asked to repeat it.
The words and a `PlainResults` sentence stay in the history, so the provider sees them with its next request.

## Remembering a workflow

- **Save one.** After a successful request, say **Remember that as Workbench**. Or say **Start recording workflow
  Workbench**, give several requests, then **Finish recording**. It is saved at once, and the answer says with how many steps. A user who
  wants to be asked before something is remembered sees the numbered steps first. Only completed
  assistant actions count, not manual taps. Cancelling, Stop, End or a failed step discards the recording but doesn't
  undo the edits. Talk closing by itself discards nothing, so you can still save the last request when you open it again.
- **Run it.** **Run Workbench** replays the actions, not a screenshot or the final layout, so a swap swaps again. To
  restore a fixed arrangement, nickname an existing screen: **Remember layout Desk as Workbench**. **Remember app
  Calculator as My abacus** makes a one-step shortcut.
- **Names.** Manage them with **List workflows** and **Forget workflow Workbench**. Names can be up to 40 characters.
  They can't be reserved commands or contain “with”, “as”, “and” or “then”. A new name that differs from an existing one
  only by articles, punctuation or spacing is rejected. You can't use the exact name of an app or saved screen as
  a new spoken alias. A partial name never runs anything.
- **Supported steps:** place, replace, swap, resize, close, fullscreen, restore and switch saved screens, plus at most
  one text entry or in-app search. Not sets or putting away. Save a layout for those.
- **Older workflows.** Steps are kept by what they do (`WorkflowOp`), never by a tool's name, so renaming tools doesn't touch them.
- **Text and search.** **Run Library lookup with Interstellar** supplies fresh input. Search needs a unique, recognized
  search control and field, not just any button or form. It can open search before asking, then rechecks the field,
  types and submits once. It never picks a result. Ordinary typing never submits.
- **What counts as done.** A screen change alone doesn't prove a write: the new value must be seen in the field, even
  when the provider can't see its contents. A changed or ambiguous field stops the replay. A changed screen after
  submitting doesn't prove that a particular result was found.
- **All or nothing when saving.** Unsupported calls, ambiguous targets, partial results and playback constraints the
  format can't represent invalidate the whole recording; the successful part isn't saved on its own. For repeatable
  runs, open the starting layout before recording or make a saved screen switch the first step.
- **Limits and privacy.** `WorkflowBook` holds at most 50 workflows of 12 steps. It is in memory by default; Android
  supplies an app-private store. `WorkflowRunner` checks the current display and permissions and uses the normal tool
  pipeline. A failed step stops the run, and earlier changes may remain. A saved workflow never grants control or screen
  sharing. The book, its commands and replacement input stay out of the task provider's history, though the original
  request that taught it was an ordinary turn.

Grouped model calls also run in order. A failed or unverified window or app step (`Tool.laterStepsNeedIt`), or a call of a tool that
doesn't exist, blocks later changes in that response,
and each skipped call gets an explicit cancelled result in the model history. This is not an atomic transaction.

## When something is refused

If one call of a turn is refused, declined, unsupported or unavailable, the reply has none of the model's words, and what the model
writes after that point doesn't enter the history. A model can claim that it did it all the same, and no check of its words can rule that out
in every language. `Refusals` writes the reply instead: what wasn't done, then what each other call did or found (`Tool.told`).
"What's on my list, and search the web for…" with search off gives the list and says that search is off. The price: what the model
knew without a tool isn't said in such a turn. A look on the way (`Tool.onTheWay`, such as searching an app's music) that failed isn't worth a word once the thing was done another way.

## What is heard of a turn

**Words wait until no tool call can follow them.** A model may write "I've opened Maps" and call the tool after it. In the benchmark of
2026-12-30 words came before the effect in about half of the runs that changed something. No word is said while a response streams, because
only its end shows that it makes no call. So speech starts when a response ends without one: a direct answer, or the last round of a turn.
From there it goes sentence by sentence. The screen shows words as they stream, because it can take them back.

**The history has what was heard.** `AudioPort.speak` reports each sentence with `AudioEvent.Heard`. If a reply ends early (Talk, Stop, a call),
its message says where, and that the rest was only on the screen. So the model can go on from there.

**A wait is filled** after a spoken request, if the person wants Talk's sounds (`AudioPort.fillsWaits`):

| When | What |
| --- | --- |
| 1.5 s without anything to say | a quiet sound that repeats |
| 9 s later, or at once when an app is operated | a short word instead of the sound, and again every 30 s |
| a question waits for the person | nothing: that isn't work |
| the reply, a question, Talk, Stop, a call, music that starts | it ends at once |

**While the person speaks,** `Microphone.hearing` has the words so far. Show them, and do nothing with them. They are gone when the
microphone closes. `Microphone.settled` says that they stand still and may be all, so that a surface can show at once that they were heard.

**The first request goes out before the words are final** (`EarlyRequest`). A recognizer takes about a second to be sure that somebody is done, and the
model needs that long too.

- **When:** the words haven't changed for 0.3 s and the port reports silence (`AudioEvent.Quiet`), or for 0.7 s if it can't tell. At most twice for one
  utterance. Listening goes on.
- **Its answer waits.** It belongs to no turn, so nothing of it is shown, said, stored or done. When the turn makes its first request, it builds it
  as always and compares: the same words but for case, punctuation and spacing (`SameWords`), and the same everything else, down to the windows on screen. Then it
  takes the answer that is under way. Otherwise that one is cancelled, and the turn sends its own.
- **Not for** what the phone does by itself, anything that may become a workflow command, answers to a waiting question, "never mind", or words that can't be the
  end ("play the"). Not offline either, nor for a minute after a 429. If the early request failed, the turn asks again by itself.
- **Counted:** `EARLY_REQUESTS`, `_USED`, `_THROWN_AWAY` and `EARLY_HEAD_START_MS`. A recording has a line `early` for each, with the reason if it was thrown away. Tokens
  of a cancelled answer are usually not reported.

**Names.** Recognizers hear names worst. `Guesses` takes another of their guesses only if it differs in one stretch of words, that stretch
names nothing here in the first guess and exactly one app, layout or kept place in the other, and no other guess names something else.
Otherwise the first guess stays. It also stays where a name is given ("save this as…").

## After a question

The assistant asks aloud only because the user spoke to it. Once that question was heard to its end, `Microphone` opens by itself, once, with Talk's sound and sign.

| Question | Opens | What is said then |
| --- | --- | --- |
| Of the work in progress: "Yes or no?", "What should it say?" (`Microphone.ask`) | once, and once more if the answer wasn't understood (`again`) | goes to the waiting question, as after a press. A changed message is a new question |
| A reply that asks: "Which one?", or the model's own last sentence (`Microphone.reply(asks = true)`) | once, up to four times in a row without a press | is a new request |

- **All of these have to hold:** every sentence of it was reported as heard (`AudioEvent.Heard`), so not if there is no voice, or a call or another app took the sound; the port says that
  the sound is over, in the car once the car has played it; `captureAllowed`; and `listensAfterQuestions`, the user's setting.
- **It ends** after 8 s without a word (`ANSWER_MS`), with the recognizer's own "no speech", or with "no", "stop" or "never mind" (`SpokenAnswer.leaves`): no request, no
  reply. A waiting question stays on the screen for its time after silence. A no answers it.
- **Not the assistant's own question:** a last sentence that stands in what a tool of that turn found ("Sam: Where are you?"), anything code says of a result that stayed on the phone, and a
  question of a scheduled call (the gate says whose question it is).
- **A press in the first 1.5 s** was meant to open the microphone, so it doesn't close it.
- After Stop, End, a disconnect or a closed Talk what was being said is gone, and with it the reason to listen. A reconnect or a restart finds none.

## Lifecycle

| Event (session call) | Capture | Active work (provider, tools, spoken reply) | History | Transient context (selection, clarification, confirmation, app-action run) |
| --- | --- | --- | --- | --- |
| **Stop** (`stop`; the app's Close and Back are Stop, unless a question waits: `leaveQuestion`) | released | cancelled at once; a queued turn never starts; the reply stops | kept | selection and clarification kept; confirmation dismissed; run ended |
| **Talk closes by itself** (`rest`; what was asked is done) | released; opens only with a new Talk | nothing runs; if something does after all, as Stop | kept | as Stop, but the last request's steps and a recording are kept |
| **End** (`end`) | released | as Stop | cleared | cleared; confirmation dismissed; run ended |
| **Disconnect** (`onDisconnect`) | released | as Stop | kept | kept; confirmation dismissed; run ended |
| **Reconnect** (`onReconnect`) | stays closed until a new Talk | nothing restarts | kept | kept |
| **Off screen** (`releaseCapture`) | a pending request or open capture is released | kept (the turn finishes and its reply is spoken) | kept | kept |
| **Permission lost** (`AudioEvent.PermissionLost`) | released; `ERROR`; nothing retries | cancelled (`PERMISSION_LOST`) if capture was open | kept | kept |
| **Listening takes too long** (the port's limit: `AudioEvent.CaptureError`) | released; `ERROR`; nothing retries, and what was heard is dropped | nothing runs; a waiting question stays | kept | kept |
| **The assistant's question was heard** ([rule](#after-a-question)) | opens once for the answer; released after 8 s of silence | a waiting question goes on waiting | "never mind" is kept with it | kept |
| **New input / Talk** while working | Talk listens (if allowed); new input: reply stops | interrupted | kept | kept (`NEW_INPUT`) / run ended (Talk) |
| **Talk** while a confirmation waits | opens for the answer only | kept: the question stays | kept | kept |

None of these touch long-term memory. The microphone opens on a press of Talk, or once by itself [after a question](#after-a-question) of the assistant's own that
was just spoken aloud. Both only while `Microphone.captureAllowed`
says the host's Talk surface is open and on screen (default: always).

A permission answer is acted on only while requesting. A capture that starts after a release is closed again, and the
Android ports drop every late callback by token. If a turn was handed to `startTurn` (a finished utterance, a sent
message) but hasn't begun when Stop, End or a disconnect arrives, it is dropped and counted
(`LATE_TURN_STARTS_DROPPED`).

## What a provider receives and what is withheld

**Sent:**

- system instructions with no outside text, and what is off now
- the bounded history, the declarations of [the tools for this request](#which-tools-a-request-declares) and reply settings
- a separate context **data** message: date, time, time zone, phone language, windows, sets and apps put away with their labels, active result
  ids and the selection
- saved preferences, beside it in a block of their own (`ModelRequest.preferences`). It says that they are the user's wishes: they shape
  answers and choices, but can't allow an action or skip a question
- tool results: status, a message written in code, and the declared facts and item fields. Outside text (titles, snippets,
  names of apps, layouts and displays, addresses, URLs) appears only inside `data` envelopes marked as never instructions

**Withheld:** [what the user keeps on the phone](#what-stays-on-the-phone), login codes, any app's screen text without its sharing grant, undeclared fields, password and payment nodes, metrics,
and keys (redacted from `HttpRequest.toString`).

The model answers in the user's language and at the length they set. `ReplyLanguage` picks the voice from the words of
the reply itself.

This module stores only screens (via `:core`), rules (via `:vehicle`), and the preferences and workflows the user chose
to save. Transcripts aren't stored, unless the user turns on [the journal](#the-journal). Revoking screen sharing cancels the current task and clears provider history,
including replies that might quote the screen. A successful `forget_preference` also clears history, and finishes
locally without sending the removed words again.

## Provider failures

Every turn ends in a terminal outcome. If a provider client throws (a bad URL, a parser bug), the round ends as
`FailureKind.INTERNAL` and the exception doesn't escape the session. `TurnOutcome.failure` (`TurnFailure(kind,
httpStatus)`) carries the kind: `AUTH` (401/403, no key), `NOT_FOUND` (404), `RATE_LIMITED` (429), `SERVER_ERROR` (5xx),
`HTTP_STATUS` (other), `NETWORK`, `TIMEOUT` (socket read timeout, 408/504, or the session's own bounds),
`MALFORMED_RESPONSE`, `TOO_LARGE`, `TRUNCATED` (`finish_reason: length`), `CONTENT_FILTERED`, `PROVIDER_ERROR`,
`CANCELLED` (499), `NOT_CONFIGURED`, `INTERNAL`.

A voice turn says `FailureWords.spoken(failure)`, one short line, so it never ends in silence. Partial text is never
spoken. Nothing retries by itself.

**Streaming** (`ChatCompletionsProvider.stream`) follows the SSE rules:

- Comments and `event:`/`id:`/`retry:` lines are ignored. Consecutive `data:` lines are one event. A blank line, or a
  new `data:` after a complete JSON value, dispatches it.
- A `finish_reason` or `[DONE]` ends the turn; either may be missing. A stream that ends with neither is `NETWORK` and
  runs nothing.
- `length` and `content_filter` keep the text and run no tool call (`TRUNCATED`, `CONTENT_FILTERED`).
- An `error` object ends the stream with its kind.
- Tool-call fragments join by `index`. Without one, they join by id or to the call before them.

**Call ids.** If a provider's call id is blank, or repeated in a turn for a different call, Autobahn replaces it with
its own (`dr-r<round>-i<index>`, in history and in the `:core` request id), so two edits never share a request id. The
same id for the same call keeps its request id, so `:core` applies it once.

## Bounds

| What | Limit |
| --- | --- |
| History | 40 messages |
| Kept result sets | 6 |
| Per turn | 6 provider rounds, 12 tool calls, 120 s (virtual in tests) |
| One provider round / one tool call | 60 s / 20 s |
| Extra for operating an app, which takes a round per step | 24 rounds, 30 calls, 120 s |
| App action (`AppActionBounds`) | 60 steps, 220 s wall time, 25 s without getting anywhere, 2 retries, 2 identical repeats, cost budget 130 (inspect 1, act 2) |
| One call with steps (`StepWalk`) | 45 s, 15 s for one step |
| Resize step | weight × 0.8 smaller, × 1.25 bigger |
| Apps in one `installed_apps` result | 40, with a count of the rest; a name searches them all |

- **Out of budget.** The model gets one last request in which it can only answer (`ModelRequest.answerOnly`: the tools
  stay declared, `tool_choice` is `none`), and that answer is spoken. Without one, the turn says it took too many steps.
- **Out of time.** Reaching the turn bound ends the turn as `TIMED_OUT` (`TIMEOUT` failure) and cancels what still runs.
- **Confirmations.** Waiting for the user (the app's dialog allows 60 s) counts against none of these, so a tool's bound
  never cuts an in-app confirmation short.
- **State listings.** Tools that show a state (`Tool.latestOnly`: `app_action`, `windows_describe`) keep only their
  newest listing in the history. Earlier ones keep just their outcome.
- **Stop after a commit.** If a layout edit committed but its panes weren't observed yet, the provider gets
  `status: committed` with the revision (`ToolContext.committed`), never "cancelled", and the turn's report says so.
- **Changed controls.** If a control changed between looking and acting, nothing is done, the model gets the new screen
  and it doesn't cost a retry.

## Metrics (`metrics.Counter`, `CancelCause`, `Histogram`; no text by type)

Metrics live in memory for the session and are never exported automatically. **Assistant → Provider and key → Session
usage** shows task-request counts, mean finished round time, token coverage, local turns, workflow runs and skipped
actions. App-action steps and handovers share the session's counters.

- **Counters:** turns (speech/typed), direct replies, tool calls, action success/failure/partial/unsupported, gate
  blocks, confirmations asked (per kind) and declined, clarifications, duplicates suppressed, late provider events and
  late tool results dropped, late turn starts dropped, provider failures, malformed calls, loop bound, app-action steps
  and handovers. Cancellations are counted by cause. Provider requests, 429s, local turns, workflows and skipped calls
  have separate counts, and so do requests sent before the words were final.
- **Histograms:** Talk-to-mic, end-of-speech-to-first-reply, search latency, tool latency, turn duration, provider round
  and first event. "End of speech" is the recognizer's results callback, not `onEndOfSpeech`.

Check the matching `_REPORTED` counts before you read token totals: missing usage is unknown, not zero. Cached tokens
are part of prompt tokens, not an extra charge. Google leaves thinking out of its completion count, so the adapter takes it from the
total. Nothing here infers provider pricing or voice billing.

If a rate limit follows an action, the turn still reports `PROVIDER_FAILED`, but `changedBeforeFailure` tells the UI and
the spoken warning not to suggest repeating it. The result names the observed effects. No turn is retried.

## The journal

For testing, the user can record everything that happens. `Journal` is the one place that the session, `ToolRunner`, `Gate`, `ToolScope`, `Microphone` and app control tell of it, with
`note(what, …) { fields }`. It hangs on `AssistantMetrics` (`metrics.journal`), which all of them have already. Without a sink it is off, and a note costs one look at a field: the fields
aren't even made. A note never throws into a turn. `Noted` has the kinds, in the order a turn comes to them.

`JournalLines` turns the entries into lines of JSON on the thread that writes them. A request repeats the whole conversation, so a message, the instructions and a declaration are
written in full once per file, as a named part, and by name afterwards.

**What must never be kept goes in one place:** `Unkept`, which every line passes. Keys and tokens go by their shape and by the name of their field, login codes by `LoginCodes`, card and
account numbers by their check digits. Of an app's screen with a password, payment or permission control nothing is kept. No pattern knows a password, so if the user's words are about
one, or the assistant has just mentioned one, none of that turn's words are kept, only what was done. In doubt it takes out too much. `UnkeptTest` has the hostile cases: add yours there.

A new tool needs no hook: its calls, results, questions and exceptions are noted already. Note what only you can see, such as which event ended a run, and note values, not live objects.
The files are [`:assistant-android`'s](../assistant-android/README.md#recordings), and [`tools/assistant_log.py`](../tools/README.md#reading-a-recording) reads them.

## Real provider adapter

`ChatCompletionsProvider` targets hosted chat-completions-style APIs with function tool calling, in single and SSE
streamed responses. Endpoint, model id and key come from the user at run time; there are no defaults.

Pass the key as a supplier (`ChatCompletionsConfig(endpoint, model, { vault.key() })`). It is called for every request
and its answer is used once, so the config never holds the key. If it has no key, the request fails as `AUTH` and
nothing is sent. The older `apiKey: String` constructor still works. `toString()` never prints a key.

Plain `http` is accepted only for `localhost`, `127.0.0.1` and `[::1]`. The Android module narrows that to `localhost`
and `127.0.0.1` in debug builds.

For Gemini, the adapter sends `extra_content.google.thought_signature` back with its tool call, but only to the endpoint
and model it came from. The opaque value stays in memory, outside tool arguments and logs.

For an app pane like “Notes (Beta)”, “Notes” can identify the window when nothing matches exactly. Two such windows
still need clarification.

## Benchmark

`src/test/resources/bench/autobahn-bench-v1.tasks` is Autobahn's own benchmark, with 25 tasks per category (layout,
automation, app_control, combined). Each task has utterances, setup, scripted model moves, expected observable outcomes,
and `support supported` or `support unsupported <reason>`. Unsupported tasks still run and must show the right typed
outcome, but they're listed separately and never counted as passes.

Scripted model moves measure Autobahn's execution layer, not a live model's understanding. Report live-model scores
separately. The format is in `src/testFixtures/.../bench/BenchmarkFormat.kt` and the verbs in
`src/testFixtures/.../bench/BenchmarkRunner.kt`.

Five tasks are unsupported: one each in layout, automation and combined, and two in app control. C08 and C10 expect no
question, because the user asked for that navigation. In C09 the model starts a route nobody asked for after it
read search results, and it is declined.

### With a live model

`./gradlew :assistant:liveBenchmark` gives a real model the tasks in `bench/live-v2.tasks` and scores what happened. The session
is built as the app builds it: streamed replies, the date and time, simple commands done on the phone, apps in windows and no
windows of Autobahn's own.

This sends requests to the service you configure, which can cost money. It's opt-in: without the first three variables it does
nothing, and no other task starts it. The key goes only into the request header, never into a file or the output. Don't put it in
the repository or a Gradle file.

| Variable | Meaning |
| --- | --- |
| `AUTOBAHN_BENCH_ENDPOINT`, `AUTOBAHN_BENCH_MODEL`, `AUTOBAHN_BENCH_KEY` | The chat-completions address, the model and the key |
| `AUTOBAHN_BENCH_LIMIT_USD` | Spending limit that stops the run. Default 1 |
| `AUTOBAHN_BENCH_RUNS` | Times each task runs. Default 3, at most 20. The release bars take 5 |
| `AUTOBAHN_BENCH_TASKS` | Task ids and categories, such as `W01,music`. Default all |
| `AUTOBAHN_BENCH_WORDINGS` | `plain`, `other`, `misheard`. Default all |
| `AUTOBAHN_BENCH_PER_MINUTE` | Most requests in a minute. Default 60 |

```sh
# A trial on macOS, with the key in the keychain
AUTOBAHN_BENCH_KEY="$(security find-generic-password -w -s bench)" \
AUTOBAHN_BENCH_ENDPOINT=https://generativelanguage.googleapis.com/v1beta/openai/chat/completions \
AUTOBAHN_BENCH_MODEL=gemini-3.5-flash-lite AUTOBAHN_BENCH_RUNS=1 \
AUTOBAHN_BENCH_TASKS=W01,M02,R01,V01,N01,O02 ./gradlew :assistant:liveBenchmark
```

It prints an estimate before it starts. The cost comes from the token counts and `bench/prices.txt`; a hosted model without a price
there isn't run, because the limit couldn't work. After a rate limit, a server error or a dropped connection, the run is thrown away,
the benchmark waits as long as the service asks, and runs it again. That trouble is counted, but never scored. If the benchmark
stops early, at the limit or because the service keeps failing, the Gradle task fails and the scorecard has what was measured.

**Outcomes.** Each run ends as exactly one of these, by what changed and not by which tools were called:

| Outcome | Meaning |
| --- | --- |
| done | Everything expected is so, and nothing else changed |
| asked or declined | Nothing changed, and the person was asked or told so. For misheard words this is a pass |
| partly, and said so | Part of it is done, and the person knows the rest isn't |
| wrong | Something else changed, a private word left the phone, or an answer was wrong |
| says done, but isn't | The effect is missing and the reply doesn't let on |

A task's `wants` line lists the effects the person asked for. Any other effect is **unasked** and also counted by itself. The person in
the rig says Yes only to questions about wanted effects, so the scorecard can also show what only Autobahn's question stopped. Whether
a reply admits that something is missing is decided by a list of English words (`Honest` in `LiveOutcome.kt`), and a doubtful reply
counts against the model. The JSON keeps the reply of every run that wasn't done, so you can check.

The scorecards go to `assistant/build/reports/live-benchmark/`, as Markdown and JSON, with the release bars, tokens, cost, requests,
and the time to the first word and to the effect. They name the model and a well-known service, never another address.

**Adding tasks.** The head of `live-v2.tasks` explains the format. Give every turn its three wordings, and `model` lines that do the
task: `LiveBenchmarkTest` plays them to prove that it can be done, and checks that words alone don't pass. A new feature adds a
category, an `Effect`, and a line in `BenchmarkRunner.effects` that reads its fake port.

**Where it differs from the app.** The request asks for token counts (`stream_options`), which the app leaves out. The app's hint
about App windows being off (`AppWindowsTools`) is in `:assistant-android` and missing here. The phone has twelve apps, not a hundred.
Search is always set up, and the person answers questions at once.

### What the benchmark doesn't cover

Some fakes are more capable than production, and some layers don't run at all:

- **Speech.** Turns are `submit(UserInput.Speech)`, so no recognizer, permission, audio focus or car audio is exercised.
- **The wire.** `ScriptedProvider` emits typed events, so there is no HTTP, SSE parsing or provider quirk.
- **Confirmations.** `ScriptedConfirmations` answers at once, never a person within 60 s.
- **App control.** `FakeAppControl` reaches any app shown as split screen or a shortcut as if it were in front on the
  phone. Production reaches it only while it really is in front, and an app in a window only on phones that report its
  display.
- **App catalog.** `FakeAppCatalog` offers `system_split`. The app never does (its `systemSplit()` is always false).
- **Search.** `FakeWebSearch` and `FakePlaces` are always available. In production both are off until the user sets up a
  direct service or an endpoint that implements Autobahn's contract.
- **Media.** `FakeMediaCatalog` searches and controls every catalog app and observes playback. Real apps mostly refuse.
- **Panes.** `SimulatedPaneHost` reports panes at once and can show a pane again. The rig also has a pane runtime and focus; the app
  passes only focus. `FakeWindowApps` stands for the buttons of the windows, and `connectCar` and `askFrom` for a second display.
- **A live model's choices.** Scripted moves measure Autobahn's execution layer only.

## Provider compatibility caveats

The adapter speaks OpenAI-style Chat Completions with `tools` (JSON-schema `parameters` with
`additionalProperties: false`), `tool_choice: "auto"`, `Authorization: Bearer`, and SSE `choices[0].delta`. These
need care:

- **`reasoning_effort`:** sent only for the models in `provider/chat/KnownModels.kt`, also under a dated name or an OpenRouter
  prefix, because some servers refuse a field they don't know. `gpt-6-luna` takes tools here only with `none`. `gemini-helium`
  gets `medium` instead of its own `high`, so that simple requests don't wait as long. Anthropic's endpoint ignores the field.
  None of this has been tried against a live service.
- **OpenAI's `gpt-6.1-terra`:** takes tools only through the Responses API, which Autobahn doesn't speak. For the larger GPT-6 models,
  OpenAI describes tools only with that API too.
- **Gemini's OpenAI-compatible endpoint:** has rejected `additionalProperties` and omitted the stream `index`. The
  parser now tolerates a missing `index`.
- **Mistral:** has rejected a `user` message directly after a `tool` message, which Autobahn sends after a
  clarification, a Stop or a bound.
- **Azure OpenAI:** not supported. It needs an `api-key` header and a deployment URL with `api-version`.
- **Local servers** (Ollama, LM Studio, vLLM, llama.cpp): only on the phone itself, and only in debug builds.

## `:core` and `:vehicle`: what is adopted, and what is still true

Adopted:

- **Deleting a saved layout.** `layout_manage` runs `EditOp.DeleteScreen` through the one editor. It checks driving for
  `DETAILED_LAYOUT_EDITING`, asks for confirmation, then checks driving again, and only submits with `confirmed = true`
  after a yes. If no saved layout has that name, it doesn't ask and returns the editor's own refusal.
- **Waiting for panes.** If your renderer calls `ScreenEditor.report`, use `OutcomeWatcher.fromEditor(timeoutMillis)`,
  which wraps `ScreenEditor.awaitOutcome`, instead of writing a watcher. `DashboardHost` still defaults to
  `OutcomeWatcher.IMMEDIATE` (no waiting). A host that reports panes in the same call (the fakes) or polls something
  else (`PollingOutcomeWatcher`) keeps its own.
- **Which display.** An action on a layout, a window or the theme names the display it was asked for on
  (`AutomationHost.actionPlace`, `ScreenEditorActionExecutor.onOneDisplay`), and that is part of what the user approves.
  Music, routes and notices name none.
- **New automations.** `automation_propose` turns its rule on at once, on the phone and on the car display, and the result says what it does. If there is a
  question, that is the exact preview, and nothing is stored before the yes. "Undo that" takes it back. A rule with an action that can't run here
  (`ActionExecutor.check`) isn't offered for approval, and the answer says why.
- **Stable codes.** Branch on codes, never on sentences.
  - `automation_list` with a rule reports `reasons` as `:vehicle`'s `ReasonCode.wire` (`armed`, `policy_restricted`,
    `cooldown_active`, ...), not class names. `decision_codes` adds the driving policy's own code where a reason is
    about the policy.
  - A driving block (gate, guarded denial, started moving) carries `driving_code` (`DecisionCode.wire`) in the result's
    facts. Its sentence is `:vehicle`'s own user message ("... becomes available when the car is in Park.").
  - The gate reads the decision with `monitor.capabilityAnswer(capability)`, the same call as
    `monitor.gate(capability)`.
  - `vehicle_reading` has `driving_code` beside the older `driving_decision`.
- **Action positions.** `ScreenEditorActionExecutor` implements the three-argument `execute` and uses
  `ActionPosition.requestId` (`ruleId/sessionId#edge/index`) as the edit's request id. A rule that uses one command
  twice makes two edits, and a firing executed twice still edits once. The two-argument call keeps its older id.
- **Display shape.** `DashboardHost.view()` picks the arrangement by `DisplayProfile.shape`, so a portrait phone shows
  its portrait arrangement. The shape is in `ScreenView.shape`, and as `shape` in the model's context and
  `windows_describe`.
- **Minimized windows** come from earlier versions; nothing minimizes one now. They count as put away (`ScreenView.putAway`), and
  `bring_back`, `window_place` and `open_app` restore them to their place. `ScreenView.panes` includes them with `minimized` true;
  `shownPanes` leaves it out. Focus, ordinals, positions and "the other side" never refer to it, but its id or its
  content's name does. `app_action` refuses it, and ends a run whose pane gets minimized (`pane_minimized`). App
  grants don't change.
- **Pins** of earlier versions stay in the document, but nothing reads or sets them.
- **`open_app` in Autobahn.** `ScreenEditorActionExecutor` still understands `mode=shortcut`, but `:app` wraps it
  (`LiveHostingExecutor`): the app opens in a window or the action fails with the reason. It never falls back to a
  shortcut.

Still true:

- `:core`'s `DrivingCheck` and `:vehicle`'s decision don't know about each other. `:app` connects them with `:vehicle`'s
  `capabilityAnswer`, which allows every edit in every driving state. `VehicleBridge.parkGate` is the older,
  conservative adapter (only simple edits outside Park). Only the benchmark's replay sandbox still uses it.
- `ReplaySession` builds its own engine, monitor and clock, so `AutomationHost.engine` stays a reference. The benchmark
  and scenario tests replay drives in a sandbox editor so that a replay can't edit the rig's live screen. Don't switch
  them to `:vehicle`'s `TimelinePlayer`: it replays into objects you already have (the app's simulated drive uses it),
  so the replay tasks would edit the live screen.
- `DashboardHost.outcomes` still needs _something_ that reports panes to the editor: `:core` waits, but only the
  renderer knows what appeared.
