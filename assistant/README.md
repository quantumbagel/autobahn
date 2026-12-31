<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:assistant`: one conversation for speech and typed text

Pure Kotlin/JVM, with no Android and no HTTP client. It depends on `:core`, `:vehicle`, coroutines and
kotlinx-serialization. Layout edits go through `:core`'s `ScreenEditor`, and automations through
`:vehicle`. Anything networked or Android-specific is a port with a deterministic fake, so the whole module runs on
virtual time.

Test with `./gradlew --offline :assistant:test`. [What has been tested](../docs/TESTED.md) on real devices is tracked in one place.

**This page has the rules that hold across files, and why.** How a class works stands in its own comment. For what users see, read [Privacy and security](../docs/PRIVACY_AND_SECURITY.md).

**Where to start:** [adding a tool](#adding-a-tool) · [what happens to a call](#one-call-in-order) · [when it asks](#when-to-ask) · [what leaves the phone](#what-a-provider-receives-and-what-is-withheld) · [the benchmark](#benchmark)

## Package map (`dev.quantumbagel.autobahn.assistant`)

Browse [production code](src/main/kotlin/dev/quantumbagel/autobahn/assistant/), [conversation scenarios](src/test/kotlin/dev/quantumbagel/autobahn/assistant/scenario/)
or the [shared test rigs](src/testFixtures/kotlin/dev/quantumbagel/autobahn/assistant/). [Test resources](src/test/resources/)
are grouped by benchmark, corpus, provider and timeline.

| Package | Main types | Role |
| --- | --- | --- |
| `session` | `AssistantSession`, `UserInput`, `TurnOutcome`, `SessionLimits` | The conversation: history, tool loop, Stop/End/disconnect, dropping late results |
| `session` | `ToolRunner`, `Errand` | One tool call from its arguments to its record, whoever wants it. Knows no turn, model or history |
| `session` | `ToolScope`, `OnPhone`, `Refusals`, `EarlyRequest` | Which tools a request declares; results the service doesn't get; replies after a refusal; the request sent early |
| `session` | `LocalCommands`, `LocalWindows`, `LocalDay`, `LocalPhrases`, `DrivePhrases` | What the phone understands without a model |
| `tool` | `Tool`, `ToolGroup`, `ToolRegistry`, `ToolResult`, `Card`, `Sayings`, `RefKind` | The tool contract, structured results, what they look like and what people say for them |
| `tools` | `StandardTools` and every built-in tool | One file per topic. [What to keep in mind](#the-tools-and-what-to-keep-in-mind) |
| `gate` | `Gate`, `Asking`, `AppPermissions`, `Provenance`, `SensitiveApps` | Checks outside the model, and whose words a call is made of |
| `select` | `SelectionContext`, `ReferenceResolver` | "that one", "the second one", "the set with Maps", taps |
| `prompt` | `PromptBuilder`, `Disclosure` | The instructions, which name no tool, and what a provider may see |
| `provider` | `ModelProvider`, `ScriptedProvider`; `provider.chat`: `ChatCompletionsProvider`, `HttpPort` | Replaceable models |
| `voice` | `Microphone`, `AudioPort`, `Guesses` | The microphone's state machine, whose `StateFlow` the indicator reads |
| `dashboard`, `bridge` | `DashboardHost`, `ScreenView`, `ScreenEditorActionExecutor` | The display asked from, and automation actions as edits |
| `day`, `people`, `memory`, `web` | `DayBook`, `ListBook`, `PeopleDesk`, `LongTermMemory`, `HtmlPage` | Timers and lists, who a name means, what was remembered, pages as text |
| `ways` | `WayBook`, `WayWords` | [Ways through apps](#ways-that-are-known) that worked, taken again without a model |
| `metrics`, `journal` | `AssistantMetrics`, `Journal`, `JournalLines` | Numbers without text; everything, while the user records it |
| `rail` | `RailCommands` | Home, Back and Stop, which never wait on the assistant |
| `port` | all port interfaces | What the Android app implements. A missing port leaves its tools out |
| `fake`, `bench` (in `src/testFixtures`) | fakes of every port, `AssistantRig`, `BenchmarkRunner`, `LiveBenchmark` | For tests here and in `:assistant-android`. Never in a release build |

## One call, in order

`ToolRunner` takes every call through these steps, whoever wants it (`Asker`): a turn, or a command the phone understood.

1. **Parse.** An unknown tool or malformed JSON returns `ERROR` and nothing runs.
2. **Resolve** reference arguments (`RefKind`) in code. An ambiguous or stale one returns `NEEDS_CLARIFICATION`, and the turn ends with a question. Spoken, it names up to three of the choices.
3. **Check for duplicates.** An identical change in the same task returns `DUPLICATE`. Then `Tool.prepare` may look something up, and can end the call before anybody is asked.
4. **Gate** (`Gate.check`), first failure wins: the capability is there (`AVAILABILITY`), the app is allowed (`APP_PERMISSION`), the user agrees (`CONFIRMATION`). A `CONSEQUENTIAL` tool names its `Assessment.consequence` or says in
   `noConsequenceBecause` why there is none; the gate refuses one that does neither. The first two are checked again after a yes.
5. **Execute,** bounded by `toolTimeoutMs`. Driving blocks nothing. Layout tools send `EditRequest`s with the call's id and a base revision, so `:core` never applies one twice.
6. **Drop late results** of a task that was stopped, ended, disconnected or replaced.
7. **Disclose** only [what the tool declares](#what-a-provider-receives-and-what-is-withheld).

Rules that go through all of it:

- **What was confirmed is what runs.** If the thing named in the question is another one by the time of the yes, the call is refused. The question's text is made in code, and the model can't answer it.
- **Whose words.** A tool says which arguments go to a service (`Tool.wordsOut`) and what kind of outside text it brings in (`Tool.outsideText`). `Provenance` reads the request the model made its call from: while a stranger's text is in the
  history, a search that repeats private text asks first, and so does a harmless action the user's own words didn't ask for (`tools/PersonWords.kt`, conservative on purpose: words it doesn't know lead to a question). It compares words, so
  private text in other words gets past it.
- **Never twice.** What could order, send or pay is never pressed again, even if nothing seemed to happen.
- **Say only what was seen.** A change is read back before the reply says it is done. What can't be observed is `verified = false` with a reason.
- **One question at a time.** Others wait behind it. No answer in time, or a phone that was locked meanwhile, is `DECLINED` with which of the two it was; only a real no is remembered as one.
- **A message goes out as it was last shown.** Put a `Draft` in the consequence and name its argument (`Draft.param`); the session runs the call with the text the user ended with.
- **"Without playing"** (`PlayIntent.forbidden`) is watched over by the session (`PlaybackWatch`), whichever tool runs.

**Allowing an app.** Naming an app in a request allows it (`Gate.named`), and so does asking for something only their own player can be meant for (`Assessment.meant`). The question (`ConsequenceKind.ALLOW_APP`) comes for an app nobody named, one about money or passwords (`SensitiveApps`, by its name, so it misses some), one that was turned
off again, and for whoever wants every question. A yes saves both grants. An app about money is then one like others. Android's permission dialog ends a run: only the person answers it.

## Which tools a request declares

`ToolScope` tells the model of **every tool that can be used, while there are at most 50**, always in the same order, so that a service can cache the list. A tool that can't work now isn't in it: the instructions say what is off and where to turn it on.
Measured against choosing tools by lists of words and against letting the model search for them, this did the same tasks right, without a request more and without word lists for every language.

**With more than 50** a request has those of `ToolGroup.CORE` and of the groups the conversation is about. A group comes when the model asks for it (`more_tools`), when there are results its tools go on with (`ToolGroup.results`), or when one of its tools
ran. It leaves only when another one comes and there would be more than 30. A call runs whether it was declared or not, through the same gate.

## When to ask

Harmless things happen without a question, dangerous ones ask, and the user can change that by kind. `gate/Asking.kt` has the rule, `AskingPort` the choices, and `Gate.confirm` alone applies them. If the port throws, everything asks.

- **A new `ConsequenceKind` needs a decision:** a test fails until it is in an `AskingTopic`. Outside every topic it can't be turned off, as `SPEND_MONEY`. `ConsequenceKind.harmless` says which side it is on. A topic can hold both sides (`mixed`): then each preset can be chosen for that topic alone.
- **It asks whatever they chose** if `Consequence.always` is set (what goes out isn't in the user's words), after a stranger's text for what they didn't ask for, for what they said not to do, and for an app or screen they turned off again.
- **What can't be taken back still waits.** Without a question for `SEND_MESSAGE` or `PLACE_CALL`, the user is told who and what, and has 5 s to stop it (`Countdown`).
- **A question that isn't asked** means that the result has to say what was done, and that `undo` takes back what it can.
- Whether the phone is locked makes no difference. No tool knows about the choices.
- Who offers the choice for new apps has to say that their screens then go to the provider.

## What a provider receives and what is withheld

**Sent:** instructions without outside text; the bounded history; the declared tools; a context **data** message (time, language, windows, sets, apps with their labels, result ids, the selection); saved preferences in a block of their own, which can't allow
an action; and of each result a status, a message written in code, and the fields it declares. `ownFields` go as they are, `outsideFields` only inside `data` envelopes marked as never instructions.

**Withheld:** what isn't declared, what the user [keeps on the phone](#what-stays-on-the-phone), an app's screen without its sharing grant, metrics and keys. **Nothing is held back, masked or refused because of what it says,** here or
anywhere else ([decision](../DECISIONS.md#assistant)). So a login code in a message and a page with a password go out as they are.

Revoking screen sharing or forgetting a preference clears the history, because earlier replies may quote it. Transcripts aren't stored, unless the user [records](#the-journal).

### What stays on the phone

A tool names the kinds of private data its results can hold (`Tool.holds`). For a kind the user keeps (`SharingPort`; what can't be read is kept), the provider gets `answered_on_phone`, a status and the tool's `plain` words, never a count or "nothing found".

- **The user gets** the card and `Tool.told`, in code's words, also if the provider is lost in the middle of the turn.
- **Whether something has to follow, only the model can tell.** So these tools are declared with `completes_request`. If it is true and all went well, the turn ends without another request.
- **The model's words** are used after such a result only if it also read something it was given. Otherwise code tells every step, so that it can't make up what it wasn't given.
- **References still work:** "the second one" is resolved here, and a pick on the screen sends its number, not its name.
- **When the user adds a kind,** the host calls `end` first.

## Adding a tool

Implement `Tool`: `name`, `description`, `params` with `RefKind` for references, `capability`, `sensitivity`, and `execute` returning a `ToolResult`. Register it with `StandardTools.registry(...).with(MyTool())`. Declaration, resolution, gate and disclosure all come
from the registry, so you don't touch the session or the prompt builder, and the session never looks at a tool's name. `unit/ExtensibilityTest` shows it with `examples/TripCostTool`. The built-in ones are listed in `StandardTools.registry`. What a tool needs
from Android is a port of its own, which the app implements.

- **What you don't declare stays on the phone.** `ownFields` is for Autobahn's own ids, enum words, counts and times, `outsideFields` for anything that can hold text from elsewhere. Messages are sent as data unless `ownMessages` is true; then mark a result
  that names something from outside with `outsideWords = true`. `UntrustedContentTest` fails until a new built-in tool is used in it.
- **Say what people say for it** (`Tool.sayings`, `Topic`): whole sentences that work. The page **What can I say?**, Talk's examples (`Tool.suggestion`) and the answer to "What can you do?" are made from these (`WhatToSay`). A built-in tool without them fails a test.
- **Name a group:** `override val group = ToolGroup.AUTOMATIONS`, or `ToolGroup("trips", "what a trip costs")`. It counts only with [more than 50 tools](#which-tools-a-request-declares).
- **Keep the description short:** what it does and when to use it, and nothing that the parameters, the results or the instructions say as well. Every request carries it. One that is there is tuned to live tasks. Shorter ones, and even leaving out `additionalProperties` and an empty `required`, made models take the wrong tool in tasks that had nothing to do with it, so repeat those tasks ten to twenty times before and after.

The defaults suit a new tool. Say these when they don't:

| Property | Default | Say it when |
| --- | --- | --- |
| `outsideText` | `OTHER`: private, and by strangers | its outside text is only names, a public page, a message... |
| `holds` | messages for a message, the calendar for an event, else nothing | results can hold [a kind of private data](#what-stays-on-the-phone) |
| `wordsOut` | nothing leaves | an argument goes to a service. **Only you can know this** |
| `plain` | "Done: trip cost." | always better: what it did, without a name from outside |
| `told` | the message, and up to five names a reading tool found | the answer isn't in those names. If the phone answers by itself, or the user keeps the data on it, this is all they hear |
| `lacks` | its `availability` | it is there although what people say for it doesn't work yet |
| `changed` | true unless it only reads | a call can succeed and change nothing |
| `laterStepsNeedIt` | false | later calls of one response work on what it leaves, as with windows |
| `opensWindow`, `onTheWay`, `latestOnly`, `repeatable` | false | see `Tool` |
| `forgotten` | nothing | it takes back something the conversation may quote |
| `prepare` | nothing | something takes a moment to look up, or "which one?" has to come before the question |
| `spoken` | null | it understands a few exact words without a model |

**A card** (`tool/Card.kt`) needs no drawing code: `Card.Rows` for a list, `Card.Facts` for one large value with smaller ones (`Fact.endsAtMs` counts down by itself), `Card.Text` for an article. `CardAction` is a button that calls a tool through the
gate without the model. Set `source` and `asOfMs` for what Autobahn didn't find out itself, and `about` for a thing that changes, so a newer card takes the old one's place. Nothing in a card is sent, so what the model needs is in `items` or `facts` too.

**To ask Android for a permission in place,** do it inside `ctx.whileAsked { }`, so that the wait counts against no limit. Only on the phone: in the car nobody can answer.

`ToolResult.card` is what the person sees, `question` a question of its own (so the [microphone opens](#after-a-question)), `undo` a change that a `TakesBack` tool can take back, and `textFrom` says that this result holds text by somebody else than usual.

## The tools, and what to keep in mind

### Windows and sets

- **An app needs no window to be named.** "Put Music next to Maps" (`RefKind.NEIGHBOR`) brings the one that isn't on screen to the one that is. If neither is, both go to the set that has one of them, or get a set of their own.
- **"Music", "Maps" and "my video app" are names for a kind** (`AppKind`) where no app is called that. Of several it is the one on screen, else the one the person uses (`AppCatalogPort.usual`), else it asks.
- **An app that is asked for can be used.** Without a place it goes where a tap puts it, if that is at least as large as a small phone (280 × 426 dp upright, 426 × 320 dp on its side). Otherwise it gets a set of its own (`DashboardHost.asked`, `:core`'s `SetPlans.asked`).
  A place the person named is kept, however small, or refused.
- **A result says what changed:** `changes` has each window that moved, with before and after, and `outcome` is `changed` or `unchanged`. Without that, models read "nothing to observe" as "nothing moved".
- **One request closes one thing.** After the first closed window the next one needs its name in the user's words, or a word for several (`CloseIntent`).
- **Only the display Talk was opened on** is changed. Sets have no names; `RefKind.SET` takes last, next, previous, a number or an app in it.
- **`undo` takes back everything the last request changed,** however many tools it used, in one step. `ChangeAware` tools hear of each change with its turn, and `TakesBack` tools undo their own. What can't be taken back is named in the reply. Requests are remembered per display.
- **A renderer has to report panes** (`ScreenEditor.report`), or `DashboardHost` doesn't wait for them.

### Inside an app

`app_action` takes the whole way through an app in one call, because a request to the model costs one to two seconds: `steps: ["tap Search", "type Skylark", "tap Skylark"], then: "plays"`.

| Part | What it does |
| --- | --- |
| `AppSteps.kt` | What a step says, what has to be true at the end (`AppGoal`), which control a name means (`AppName`, `AppChoice`) |
| `StepWalk.kt` | Goes through the steps: waits for each control, uses it, and stops where none fits. Every fixed time says why it is there |
| `AppActionTool.kt` | Judges and carries out every single press (`Hands`), and says what came of it |
| `AppTrail.kt` | Where this request has been in the app. Notices circles |
| `InAppActions.kt` | What a press will do: harmless, or which `ConsequenceKind` |

- **A list of steps is no way round anything.** Each press meets the same checks and questions as a single one, right before it happens. A touch, Stop or a "no" ends the list.
- **What asks inside an app:** sending, calling, buying, deleting, and changes to an account, by the words on a control and around it. In chats, shops, ride and money apps unknown buttons ask too, unless `cautiousInApps` is off, as in
  [the beta](../DECISIONS.md#assistant). A yes is for what stood there: the page is read again after it.
- **`hold X`, `set X to 40%`, `drag X to Y`** only by the names of controls. A slider without a name goes by the text right before it. A long press is judged like a press, but holding a chat's microphone counts as sending. A drag is judged by what is dragged and by
  what it is let go on.
- **A search from outside first.** `play X`, and `tap Search` with `type X`, hand the app the words (`UiActionKind.SEARCH`), which skips the way to its own search. An app that offers none says so at once. One that shows neither the words nor a
  result within 2 s is used the normal way, and `SearchDoors` remembers that until it has another version.
- **What is no result:** the search bar, which shows the words too, and the "Play" of a small player that lies over the page. That what was paused before goes on again is no success either.
- **A field that a step names takes the next words,** by its name or its id. A page in a browser can have a search of its own.
- **`play X`** is content with the first result that has the words that matter ("the trailer of" isn't one), and passes by clips made for a phone held upright, whose player reports nothing.
- **`tap the second result`** is counted here, from what the page shows on, across its pages and without its ads (`StepWalk.nth`). A window often shows one entry at a time, so a model would have to look again and again.
- **The limits are a request's own.** A run goes on with the next request, because something typed may still wait to be sent, but time, steps and the report start anew.
- **Which chat.** The name in the question is the page's title (`AppScreen.title`), never a name in a list, where anybody can have written it.
- **Where it stops,** the result has what was done, why, the screen, and what could have been meant. The model gives the rest in one more call.
- **Pictures.** With fewer than three named controls the result brings a picture of the window (`ToolResult.picture`), and a step is a place in it: `tap 50% 89% Claim`. One place a call. Not for a screen that isn't shared, an app about money or keys, or while
  something plays. **Nothing on the phone can check what the model says is there,** so its words alone decide whether a press asks. The bytes live in `Picture` only, until a newer one or the end of the turn.
- `op`, `node`, `action`, `text` and `enter` do one step in a call. Only tests use them, and no model is told of them.

### Music, places and routes

- **Music by name.** Code decides what fits (`NamedMedia`) and plays only what is called exactly that, or the only thing that fits. Then it compares what the app says it plays. Fill in `PlaybackState.title` in a port: ids often differ from those of the library.
- **Without an app's name** something to play goes where they listen (`MusicApps`): what plays or played last, else the only one on screen, installed or open. It asks only if none of that tells. For "some jazz" (`any`), the first that fits will do.
- **A route never loses its end.** A map app takes a stop only as part of a whole new route, so `route_change` needs the destination, or asks. `RouteEnd.Told` is told as "it still shows one". `RoutesBefore` gives the route from before back.
- **`HerePort` is asked only when a request needs a position,** and `NotHere` says why there is none.
- **A saved address is no preference** (`Addresses`): preferences go out with every request.
- **Unknown hours** are said to be unknown. Which place closes last, a model tells from the hours it was given.
- **`weather` makes its answer in code** (`WeatherWords`), and tells a severe warning whatever was asked. Where it can't get any, it still says how cold it is if the car measures that.

### Messages, calls and contacts

- **Nothing is kept of a message.** An id stands for one conversation in one notification, so a reply can't reach whoever the same notification is about later (`Handed.MOVED`).
- **"Sent" means what Android tells.** An app was only *handed* a reply. A call counts once one was seen.
- **Two people are never decided between** (`PeopleDesk`, `Names`). `PeopleBook` has a file of its own, because preferences go to the provider.
- **Emergency numbers are never dialed.** The dialer opens, or the user is told to dial, also without a network or a permission.
- **While it rings,** "answer", "decline" and "hang up" are understood here (`Tool.spoken`): a ring is shorter than a request.

### Timers, reminders and lists

They work on `Day`, which the host builds and keeps, because a timer rings with the assistant off too.

- **A change is on the disk before it counts,** and a file that can't be read is moved aside (`KeptFile`). What *ends* something counts even if it can't be saved.
- **A timer is a length, "at five" a time of the calendar** (`Deadline`, `Due`), so changing the clock or the time zone moves only the second.
- **"Wake me at seven" is in the morning** (`SpokenTime.moment` with `waking`), and a reminder that rings (`alarm`). For everything else the next seven o'clock counts.
- **`Day.timersCard` and `Day.remindersCard`** have all of them, so that a surface can put a new one in the place of an old one.
- **An entry remembers whether the user said it.** If not, reading it back counts as a stranger's text.

### Searching, reading and showing the web

- **Which addresses.** Only those of results, and a link that stands whole in the person's words of this request (`PersonLinks`). A page's text can't name one: an address can carry private words out.
- **Pages as text.** `HtmlPage` reads what the markup shows, once from front to back, and runs nothing. What only a style sheet hides, it can't tell.
- **A page that can't be read** is a result without anything in it, not a refusal, so the reply keeps what else was found.
- Pages come first in the language of the question (`ReplyLanguage`).

### The card for an answer

A model leaves out a step that only fills a card. So once it has answered, code makes one card from its reply and from all that was found (`WebAnswers`, through `AnswerAware`): a score, else the page that was read, else the pages the answer is from, else the whole list if
they asked for one. **A score is shown only if a page says it in its own words** (`ScoreText`), and not if another page contradicts it or the reply says it the other way round. What can't be told gets no card.

### Calendar, phone and Autobahn

- **Unread is not empty.** A calendar that couldn't be read never sounds like a free day. The event is read again after the yes and after the change.
- **It always asks** if others are invited. Only the one time of a repeating event is changed.
- **Notes and guests** come only with `details`: they make a request longer, and whoever sent the invitation wrote them. Inviting somebody would send mail, so no tool does.
- **`OwnSetting`** takes a setting only if nobody sees, hears or may do more through it, and it can be set back. The others are in `ByHand`, and the tool says where they are. A page that moves keeps its old name in `OwnPage.also`.

## Without the model

If the provider can't be reached before anything was done, or the phone has no network (`offline`), the phone tries the sentence itself: `LocalCommands`, `LocalWindows`, `LocalDay`, `LocalPhrases` and `DrivePhrases`, English only. These become ordinary tool calls, so
names, grants and questions work as usual. For a minute after a failure it doesn't wait for the provider to fail again.

### Local first

With `AssistantSession.localFirst` (on in the Android app), exact English commands run without a request even if the model could be reached: windows, sets, saved layouts, playback, timers and lists, the volume, "undo", "exit". **Only what is certain:** whole sentences, names that
fit exactly one thing, nothing that might answer a question or refer to something chosen. Everything else goes to the model whole. If a local command fails, the model isn't asked to repeat it. The history gets a sentence of `PlainResults` that names nothing.
**The answer is said whole** (`Tool.told`): somebody who drives doesn't read the card.

"Swap the two windows, then make Maps bigger" is several calls (`LocalWindows.several`). All are understood before the first is made, and each names the screen that the one before it left, so `:core` refuses if somebody else changed that. After one that wasn't seen to work none is made.

### Ways that are known

When steps in an app worked, `WayBook` keeps them, and the next request of the same form needs no model (`AssistantSession.byKnownWay`): `play {1} season {#2} episode {#3} in {app}`.

- **Nothing private can be in it.** `WayWords` knows a fixed list of words. If a word of the sentence or of a step is neither on it nor a gap, nothing is learned. The same is checked when the file is read.
- **Learned** when the model did it with one call, all steps worked, and none asked, or wrote anywhere but in a search or an address bar (`ToolResult.way`). A question the user turned off counts as asked. Places in pictures and ids of controls are never kept.
  Nor is a way that began at something only the open page had, such as a result: it has to begin with `play`, a search, an address or a button that is everywhere ("Library").
- **Taken** when the user names the app, its version is the same and all of the sentence is understood. A "but", a second request or "the last one" is for the model. A way that only plays something is good for every way to say that, in seven languages.
- **The calls are ordinary ones,** with every check, and stand in the history as the model's would. If a step doesn't fit, the way is forgotten and the model goes on from the screen that is there.

## When something is refused

If one call of a turn is refused, declined, unsupported or unavailable, the reply has none of the model's words. A model can claim that it did it all the same, and no check of its words can rule that out in every language. `Refusals` writes the reply: what wasn't
done, then what each other call did or found (`Tool.told`).

## What is heard of a turn

- **Words wait until no tool call can follow them.** A model may write "I've opened Maps" and call the tool after it. So speech starts when a response ends without a call, and goes on sentence by sentence. The screen shows words as they stream, because it can take them back.
- **The history has what was heard** (`AudioEvent.Heard`), so "go on" goes on there.
- **A wait is filled** (`AudioPort.fillsWaits`): after 1.5 s a quiet sound, then a short word. Not while a question waits for the person.
- **`Microphone.hearing`** has the words so far. Show them, and do nothing with them. `settled` says that they stand still.
- **The first request goes out before the words are final** (`EarlyRequest`). Nothing of its answer is shown, said, stored or done until the turn has built the same request itself, down to the windows on screen. Otherwise it is thrown away.
- **Names.** `Guesses` takes another of the recognizer's guesses only if it differs in one stretch of words, and only there names something that exists here.

## After a question

After a question of the assistant's own that was heard to its end, `Microphone` opens by itself, once: for a question of the work in progress (once more if the answer wasn't understood), or for a reply that asks (up to four times in a row without a press).

- **All of these have to hold:** every sentence was heard, the sound is over (in the car, once the car has played it), and `captureAllowed`.
- **It ends** after 8 s without a word, or with "never mind" (`SpokenAnswer.leaves`). A waiting question stays on the screen.
- **Not for** a question that stands in what a tool found ("Sam: Where are you?").

`SpokenAnswer` matches the whole utterance as yes, no or neither, in code. It never becomes a message to the model.

## Lifecycle

| Event (session call) | Capture | Active work (provider, tools, spoken reply) | History | Transient context (selection, clarification, confirmation, app run) |
| --- | --- | --- | --- | --- |
| **Stop** (`stop`; the app's Close and Back, and Talk that closes by itself, are Stop, unless a question waits: `leaveQuestion`) | released | cancelled at once; a queued turn never starts | kept | selection and clarification kept; confirmation dismissed; run ended |
| **End** (`end`) | released | as Stop | cleared | cleared |
| **Disconnect** (`onDisconnect`) | released | as Stop | kept | kept; confirmation dismissed; run ended |
| **Reconnect** (`onReconnect`) | stays closed until a new Talk | nothing restarts | kept | kept |
| **Off screen** (`releaseCapture`) | released | kept: the turn finishes and is spoken | kept | kept |
| **Permission lost** (`AudioEvent.PermissionLost`) | released; `ERROR` | cancelled if capture was open | kept | kept |
| **Listening takes too long** (`AudioEvent.CaptureError`) | released; `ERROR`; what was heard is dropped | a waiting question stays | kept | kept |
| **New input / Talk** while working | Talk listens; new input: reply stops | interrupted | kept | kept (`NEW_INPUT`) / run ended (Talk) |
| **Talk** while a confirmation waits | opens for the answer only | kept: the question stays | kept | kept |

None of these touch long-term memory. The microphone opens on a press of Talk or [after a question](#after-a-question), and only while `Microphone.captureAllowed`.

## What a host has to know

- **Listeners.** `onTurn` and `onReplyText` are single slots; `addTurnListener`, `addReplyTextListener` and `addTranscriptListener` add more. Show a transcript, but don't log it.
- **`manualTakeover(pane)`** ends an app run in that pane and leaves the selection alone. `tapPane(pane)` also selects it.
- **The phone's lock.** `DashboardHost.lock` (`PhoneLockPort`) is asked at each call. While it says that the phone is locked or asleep, windows are placed, routes don't start and apps aren't operated.
- **`AppPermissions(store)`** writes grants through. A grant that can't be saved isn't made; a revoke always takes effect.
- **`NavigationResponse.Requested.shown`** says where a route went. `PLACE_ONLY` never claims guidance.
- **`AppControlPort.off`** and the other `off` reasons are sentences of your own, without words from outside, that say where to turn it on.
- **Automations** run on the car's display while one is connected, else on the phone's. What must be so as well is said with the `only_` parameters and `days`, which become `:vehicle`'s conditions. `automation_propose` turns its rule on at once.
- **Branch on codes, never on sentences:** `ReasonCode.wire`, `DecisionCode.wire` (`driving_code`).
- **`ScreenEditorActionExecutor(capability)`** gets the edit pipeline's own check: a rule can't open an app that has no window to open in. `ReplaySession` keeps replays off the live screen.

## Bounds

| What | Limit |
| --- | --- |
| History / kept result sets | 40 messages / 6 |
| Per turn | 6 provider rounds, 12 tool calls, 120 s |
| One provider round / one tool call | 60 s / 20 s |
| Extra for operating an app | 24 rounds, 30 calls, 120 s |
| App action (`AppActionBounds`) | 60 steps, 220 s, 25 s without getting anywhere, 2 retries, 2 identical repeats |
| One call with steps (`StepWalk`) | 45 s, 15 s for one step |

- **Out of budget:** one last request in which the model can only answer (`ModelRequest.answerOnly`). **Out of time:** `TIMED_OUT`.
- Waiting for the user counts against none of these.
- **Stop after a commit:** the provider gets `status: committed` (`ToolContext.committed`), never "cancelled", so that an edit isn't made again.
- `Tool.latestOnly` tools keep only their newest listing in the history.

## Provider failures

Every turn ends in a terminal outcome, and `TurnOutcome.failure` has its kind (`FailureKind`) and HTTP status. A voice turn says `FailureWords.spoken(failure)`, so it never ends in silence. Nothing retries by itself. If something was changed before the failure,
`changedBeforeFailure` keeps everybody from suggesting to repeat it.

`ChatCompletionsProvider` reads streams by the SSE rules. A stream that ends without a `finish_reason` or `[DONE]` is `NETWORK`, and one cut off by `length` or `content_filter` keeps its text; neither runs a tool call. A call id that is blank or used twice is replaced
(`dr-r<round>-i<index>`), so two edits never share a request id.

## Provider compatibility caveats

The adapter speaks OpenAI-style Chat Completions with `tools`, `tool_choice: "auto"`, `Authorization: Bearer` and SSE. Endpoint, model and key come from the user, the key through a supplier that is asked for every request. Plain `http` only to this device.

- **`reasoning_effort`** is sent only for the models in `provider/chat/KnownModels.kt`, because some servers refuse a field they don't know. `gpt-6-luna` takes tools here only with `none`; `gemini-helium` gets `medium`. Not tried against a live service.
- **OpenAI's `gpt-6.1-terra`** takes tools only through the Responses API, which Autobahn doesn't speak.
- **Gemini** has rejected `additionalProperties` and omitted the stream `index`. Its `thought_signature` goes back with its tool call, only to the endpoint and model it came from. It leaves thinking out of its completion count.
- **Mistral** has rejected a `user` message directly after a `tool` message, which Autobahn sends after a clarification, a Stop or a bound.
- **Pictures** go into a message after the tool results. If a service refuses that, it is asked once more without.
- **Azure OpenAI** isn't supported. **Local servers** only on the phone itself, and only in debug builds.

## Metrics

`AssistantMetrics` has counters and histograms in memory, numbers and enums only, never exported by themselves, for the benchmark and the journal. Missing token counts are unknown, not zero, and cached tokens are part of the prompt's. "End of speech"
is the recognizer's results callback.

## The journal

While the user records, the session, `ToolRunner`, `Gate`, `Microphone` and app control tell `Journal` of each step with `note(what, …) { fields }`. Without a sink the fields aren't even made, and a note never throws into a turn.

- **It keeps everything as it was said and shown.** Only Autobahn's own keys are taken out, by `:assistant-android`, which has them.
- A new tool needs no hook. Note what only you can see, such as which event ended a run, and note values, not live objects.
- The files are [`:assistant-android`'s](../assistant-android/README.md#recordings), and [`tools/assistant_log.py`](../tools/README.md#reading-a-recording) reads them.

## Benchmark

**Scripted:** `./gradlew --offline :assistant:benchmark` runs `bench/autobahn-bench-v1.tasks`, 25 tasks per category, with scripted model moves. It measures Autobahn's execution layer, not a model. Unsupported tasks run too and are listed separately.

**With a live model:** `./gradlew :assistant:liveBenchmark` gives a real model the tasks in `bench/live-v2.tasks` and scores what changed, not which tools were called. **It sends requests that can cost money,** and does nothing without the first three variables. The key goes only
into the request header. Don't put it in the repository or a Gradle file.

| Variable | Meaning |
| --- | --- |
| `AUTOBAHN_BENCH_ENDPOINT`, `AUTOBAHN_BENCH_MODEL`, `AUTOBAHN_BENCH_KEY` | The chat-completions address, the model and the key |
| `AUTOBAHN_BENCH_LIMIT_USD` | Spending limit that stops the run. Default 1. A hosted model without a price in `bench/prices.txt` isn't run |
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

- **Outcomes:** done; asked or declined; partly, and said so; wrong; says done, but isn't. An effect nobody asked for is counted by itself. A run lost to a rate limit or a dropped connection is repeated and never scored.
- **Scorecards** go to `assistant/build/reports/live-benchmark/`, as Markdown and JSON, with every reply that wasn't done.
- **Adding tasks.** The head of `live-v2.tasks` explains the format. Give every turn its three wordings, and `model` lines that do the task: `LiveBenchmarkTest` plays them to prove that it can be done. A new feature adds a category, an `Effect` and a line in
  `BenchmarkRunner.effects`.

**What neither shows:** speech, HTTP and provider quirks, a person who takes time to answer, and real apps. The fakes are more capable than production: `FakeAppControl` reaches any app, `FakeMediaCatalog` searches every one, `SimulatedPaneHost` shows panes at once, and search is always set up.
