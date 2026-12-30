<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Extending Autobahn

How to add a signal, a theme or an assistant tool, and the tests that check you didn't have to edit the shell or the
assistant's session and prompt. There's no general plugin runtime: an extension is a small class or one registry entry.

An extension can't add a window. Windows are apps ([decision](../DECISIONS.md#dashboard)), so write an Android app for that.

## A feature in the app: one `AutobahnExtension`

Put your feature in its own package as one `AutobahnExtension`. It can hold `:vehicle` signal descriptors and `:assistant`
tools. Then add it to `Extensions.ALL`; that's the only registration. The list is empty now.
[TirePressureExample](../app/src/test/kotlin/dev/quantumbagel/autobahn/examples/tirepressure/TirePressureExample.kt), a signal and
a tool that reads it, is a working example that lives with the tests.

`AppContainer` builds `signalRegistry` through `Extensions.signals` and passes `Extensions.tools(...)` to the assistant host,
which hands them to `AssistantDeps.extraTools`. The assistant's tool gate then applies to your extension as it does to
built-ins. `AssistantDeps` refuses an extra tool whose name collides with a built-in one.

`ExtensionWiringTest` (`:app`) covers this:

- `itsRegistrationAloneAddsSignalAndTool`
- `itsSignalFlowsThroughVehicle`
- `theShellTheSolverTheEditPipelineAndThePromptBuilderNeverNameTheExample`

The last one reads the source of the app's Home controller, intents, UI state, renderer, Home and car screens, container and
assistant host; `:core`'s solver, fit validator, headless dashboard and every file of its edit pipeline; and `:assistant`'s
prompt builder. It fails if any of them names the example.

The sections below cover each part at the library level.

| You add | Where it is registered | Test that nothing else changes |
| --- | --- | --- |
| A signal | `SignalRegistry` (`:vehicle`), through `Extensions.ALL` in the app | `app/.../extensions/ExtensionWiringTest.kt` |
| A theme | Not an extension point yet; [see below](#a-theme) | None |
| An assistant tool | `ToolRegistry` (`:assistant`); in the app, `AssistantDeps.extraTools` | `assistant/.../unit/ExtensibilityTest.kt`, with `assistant/.../examples/TripCostTool.kt` |

## A signal

A signal is a read-only vehicle reading with a unit, a freshness window and an explicit unknown. Adding one takes a single
descriptor:

```kotlin
val registry = SignalRegistry.standard().with(
    SignalDescriptor(SignalId("coolant_temp"), "Coolant temperature", ValueKind.NUMBER, SignalUnit.CELSIUS, freshnessMs = 30_000),
)
```

Use that registry where the host builds its store. In `:app`, put the descriptor in an `AutobahnExtension`'s `signals`;
`AppContainer.signalRegistry` is `Extensions.signals(SignalRegistry.standard())`, and the device monitor, the assistant and
the Automations page all take it. The store, the expression language (`ExprNames.of(registry)`), triggers, rule validation
and the timeline parser read the registry too, so they pick up the signal. Safety-relevant signals can't have a freshness
window over 5 s.

To feed the signal, call `DrivingMonitor.onSample`. Whoever wires the provider decides whether that source is `trusted`.
Automations can use any registered signal, and their editor offers it under the descriptor's own label. Replay fixtures use the
[timeline format](../vehicle/README.md#fixture-format-srctestresourcestimelinestimeline), with synthetic data only.

**Tests.** `ExtensionWiringTest` in `:app` registers the example's signal and follows it through `:vehicle`.

## A theme

**You can't add a theme without editing the app yet.** The document stores a `ThemeRef` (mode, accent, text and icon
scale). The rest is in `:app`'s `theme/ThemeResolver.kt`:

- **A new accent colour:** add an entry to `AccentChoice` (a hex string). `settings/SettingsScreen.kt` maps each accent to a
  label with an exhaustive `when`, so add a string and a branch there too.
  `ThemeResolver` darkens or lightens it until it's readable in every appearance.
- **A new appearance (a new palette):** add a `Palette` and an `Appearance`, handle them in `ThemeResolver.appearance` and
  `palette`, and offer it on the settings page. You also need a `ThemeMode` in `:core`'s `ScreenDocument.kt` with a stable
  `@SerialName`. That changes the stored document, so work out the migration first.
  Check the palette's text contrast yourself (4.5:1).

Palettes could become registry entries like signals, but that hasn't been built.

## An assistant tool

A tool is one class. The provider's declaration, when it is sent, argument and reference resolution, the gate and the
disclosure filter are all derived from its properties.

1. Implement `Tool` (`assistant/src/main/kotlin/dev/quantumbagel/autobahn/assistant/tool/Tool.kt`): `name`
   (`[a-z][a-z0-9_]*`, unique), `description`, `group`, `params` (use `RefKind` for arguments that refer to earlier results),
   `capability`, `sensitivity`, and `execute` returning a `ToolResult`. Optional: `assess` for the app, grant, driving
   and consequence of a call, `availability`, `guidance`, `repeatable`, `named`, and the properties in
   [Adding a tool](../assistant/README.md#adding-a-tool). Set `wordsOut` if an argument goes to a service on the internet, and
   `outsideText` if you bring in text from outside. Set `holds` if results can hold a kind of private data (`PrivateData`): the user may keep it on the
   phone, and then hears only `told` and sees the card, while the model learns [nothing of it](../assistant/README.md#what-stays-on-the-phone).
   Declare the item fields and facts a provider may see: `ownFields` (Autobahn's own ids, enum words, counts, times) and
   `outsideFields` (anything that can hold text from elsewhere, sent as data). The rest isn't sent. Set `ownMessages` if your
   messages are only ever your own words.
   **`group` is one line**: `override val group = ToolGroup.AUTOMATIONS`, or a new one, `ToolGroup("timers", "timers and reminders")`. Tools with the same id are
   one group. It counts only when there are more than 50 tools: a tool without the line is then still part of every request, which is right for what most requests need
   ([how groups come and go](../assistant/README.md#which-tools-a-request-declares)).
   **Say what people say for it:** `override val sayings = Sayings(Topic.CAR, "How much fuel is left?")`, whole sentences that work, with a `Topic` of your own if
   none fits. They are on the page **What can I say?**. If the tool isn't available, they are dimmed there, and `Availability.Unavailable(reason, where = ...)` says which
   settings page a press opens. `suggestion()` can offer one sentence for Talk's empty page that fits the moment. It runs as soon as it's pressed, so nothing that is lost by it.
2. Register it where the registry is built: `StandardTools.registry(...).with(MyTool())`. In the shipped app, return it
   from an `AutobahnExtension`'s `tools`; the container passes them to `AssistantDeps.extraTools`, and
   `:assistant-android` registers them with the built-ins only while the assistant is on. A name that collides with a
   built-in tool, or an invalid tool, is refused when the deps are built.

If a tool has to ask Android for a permission in place, do it inside `ctx.whileAsked { }`, so that the wait counts against no limit. Only on the phone: in the car nobody can answer.

Consequential calls go through the gate's confirmation. A `CONSEQUENTIAL` tool's `assess` returns the `consequence` to ask
about, or says in `noConsequenceBecause` why this call has none; the gate refuses a call that does neither. Submit layout changes
to `:core` as `EditRequest`s with the call's request id, so `:core` runs its own checks and never applies a call twice. Treat
outside text as untrusted data: declare it in `outsideFields` or put it in `dataFacts`, never in instructions.

**Give the result a card** if there is something to look at (`ToolResult.card`, in `tool/Card.kt`). Choose a shape, and phone and
car draw it without knowing your tool:

| Shape | For | Example |
| --- | --- | --- |
| `Card.Rows` | search results, a shopping list (`done`), a day's events, the ways to reach a person (each with an `action`) | the built-in searches |
| `Card.Facts` | one large value with smaller ones: weather, an arrival, a car reading. Two large ones with labels are a score. `Fact.endsAtMs` is a timer that counts down by itself | `TimerTool` |
| `Card.Text` | an article or an answer: the headline is the `title` | |

The built-in `timer`, `reminder` and `list` use all of this. If your tool changes something of its own, implement `TakesBack`, so that "undo that" can
take it back.

Set `source` and `asOfMs` for what Autobahn didn't find out itself. Set `about` for a thing that changes, so a newer card replaces the
old one. A `CardAction` is a button that calls a tool of yours: Open, Stop, Call. It goes through the gate and skips the model. Nothing in a
card is sent to the provider, so whatever the model needs has to be in `items` or `facts` too. Without a card, `selectable` items are
shown as a plain list.

**If a model makes an answer of your results,** don't give it a tool that shows that answer: it won't use it. Implement `AnswerAware` instead. Once the model has
answered, it gets the question, the reply and all results of the turn, and returns the cards for them ([example](../assistant/README.md#the-card-for-an-answer)).

**To send a message,** put a `Draft` in the consequence and read the text from your argument, as `SendNoteTool` does. The user can
change it before they say yes, and your argument then has their text. Return it in a field from `outsideFields`, so the
model knows what was really sent. To ask which person was meant, return `NEEDS_CLARIFICATION` with a `Candidate.detail` for each,
such as the number.

**Tests.** `ExtensibilityTest` in `:assistant` registers `TripCostTool`, an example that lives only in the test sources,
without editing `AssistantSession` or `PromptBuilder`:

- `aNewToolReachesTheDeclarationsAndAConversation` runs a scripted conversation. It checks that the tool
  is in the provider's declarations, and that it returns a structured result.
- `aNewToolThatIsOffIsNotDeclaredAndTheModelIsToldWhy` checks that its reason reaches the model instead of its declaration.
- `aMessageGoesOutExactlyAsThePersonLastSawItHoweverTheyChangedIt` and `aButtonOnACardRunsItsToolWithoutTheModelWhichReadsOfItLater`
  use the examples in `examples/NoteTools.kt`.
- `twoToolsCannotShareAName` checks uniqueness.

Run the library tests with `./gradlew :core:test :vehicle:test :assistant:test`.
