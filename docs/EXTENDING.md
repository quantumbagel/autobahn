<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Extending Autobahn

How to add a tile, a signal, a theme or an assistant tool, and the tests that check you didn't have to edit the shell or the
assistant's session and prompt. There's no general plugin runtime: an extension is a small class or one registry entry.

## A feature in the app: one `AutobahnExtension`

Put your feature in its own package as one `AutobahnExtension`. It can hold `:core` tile definitions, an app renderer for
each, `:vehicle` signal descriptors and `:assistant` tools. Then add it to `Extensions.ALL`; that's the only registration.
`examples/tirepressure` is a working example.

`AppContainer` builds `tileRegistry`, `signalRegistry` and `tiles` through `Extensions.tiles`, `.signals` and `.renderers`,
and passes `Extensions.tools(...)` to the assistant host, which hands them to `AssistantDeps.extraTools`. Fit checks, the
driving check, hit-testing and the assistant's tool gate then apply to your extension as they do to built-ins.
`AssistantDeps` refuses an extra tool whose name collides with a built-in one, and `Extensions.renderers` refuses a tile
without its renderer.

`ExtensionWiringTest` (`:app`) covers this:

- `theAppListsTheExampleAndItsRegistrationAloneAddsTileRendererSignalAndTool`
- `theNewTileIsPlacedFitCheckedAndTappedByCoreAndItsSignalFlowsThroughVehicle`
- `anExtensionTileWithoutItsRendererIsRefusedSoNothingAppearsAsUnknown`
- `theShellTheSolverTheEditPipelineAndThePromptBuilderNeverNameTheExample`

The last one reads the source of the app's Home controller, intents, UI state, renderer, Home and car screens, container,
assistant host and renderer registry; `:core`'s solver, fit validator, headless dashboard and every file of its edit
pipeline; and `:assistant`'s prompt builder. It fails if any of them names the example.

The sections below cover each part at the library level.

| You add | Where it is registered | Test that nothing else changes |
| --- | --- | --- |
| A tile | `TileRegistry` (`:core`) and its renderer, both through `Extensions.ALL` | `core/.../tile/TileRegistryTest.kt`; in the app, `ExtensionWiringTest` |
| A signal | `SignalRegistry` (`:vehicle`), through `Extensions.ALL` in the app | `vehicle/.../automation/ExtensibilityTest.kt` |
| A theme | Not an extension point yet; [see below](#a-theme) | None; contrast tests cover every accent and appearance |
| An assistant tool | `ToolRegistry` (`:assistant`); in the app, `AssistantDeps.extraTools` | `assistant/.../unit/ExtensibilityTest.kt`, with `assistant/.../examples/TripCostTool.kt` |

## A tile

A tile is Autobahn's own content in a pane. A `TileDefinition` in `:core` sets its size and what a tap does.

1. Implement `TileDefinition` (`core/src/main/kotlin/dev/quantumbagel/autobahn/core/tile/TileRegistry.kt`): `id`
   (unique), `title`, `minSize` in dp, `distracting`, `defaultConfig` and optionally `onTap`. Use `SimpleTile` if
   it doesn't respond to taps.
2. Register it where the host builds its registry: `TileRegistry.builtIn().with(MyTile())`. In `:app`, put it in an
   `AutobahnExtension`'s `tiles` and list the extension in `Extensions.ALL`.
3. Give `:app` a `TileRenderer` for the id, from the same extension's `renderers`. Without one, the
   tile is refused when the container is built.

The solver, `FitValidator`, the driving check, the edit pipeline and `HeadlessDashboard` all read the registry, so they pick
up the tile unchanged.

If your tile has options, store the choice in its `config` and describe it in the renderer: return true from `configurable`,
and have `settings()` list each config key with its values in words. The picker then asks before placing the tile, and the
window's menu offers **Tile settings**, on both the phone and the car.

**Tests.** `TileRegistryTest` declares a `ParkingTimerTile` inside the test and registers it, with no other change:

- `aNewTileIsPlacedSizedAndTappedWithoutChangingAnythingElse` adds it through the edit path and taps it through
  `HeadlessDashboard`.
- `fitValidationUsesTheNewTilesMinimumSize` checks that a layout too small for it is rejected.
- `aNewDistractingTileIsParkOnly` checks that the driving check applies.
- `anUnknownTileIsRejectedAsUnsupported` and `tileIdsAreUnique` cover the failure cases.

In `:app`, `ExtensionWiringTest` registers the tire-pressure renderer through `Extensions.renderers` and checks that it's
ready. No test draws it through the dashboard; the third emulator run drew it on the bench
([evidence](evidence/app/emulator-api37-20261219-c/README.md), S9 t3).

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

To feed the signal, call `DrivingMonitor.onSample`. Whoever wires the provider decides whether that source is `trusted`. The
Vehicle tile can show any registered signal through its `reading` setting, which the picker and the window's menu offer
under the descriptor's own label. Replay fixtures use the
[timeline format](../vehicle/README.md#fixture-format-srctestresourcestimelinestimeline), with synthetic data only.

**Tests.** `ExtensibilityTest` in `:vehicle` adds `coolant_temp` without editing the store, policy, evaluator or engine:

- `theStoreAgesAndReportsTheNewSignal`: the store ages and reports it.
- `theStandardRegistryStillRejectsIt`: the standard registry doesn't know it.
- `expressionsCanReadItByNameWithUnits`: expressions read it with units and go unknown when it's stale.
- `rulesCanBeValidatedPreviewedAndFiredOnIt`: a rule using it validates, previews and fires in a replay.
- `theTimelineParserOnlyKnowsTheSignalWhenItIsRegistered`: the parser knows it only once it's registered.
- `theSafetyDecisionIsUnchangedByTheExtraSignal`: the Park decision doesn't change.

## A theme

**You can't add a theme without editing the app yet.** The document stores a `ThemeRef` (mode, accent, text and icon
scale). The rest is in `:app`'s `theme/ThemeResolver.kt`:

- **A new accent colour:** add an entry to `AccentChoice` (a hex string). `settings/SettingsScreen.kt` maps each accent to a
  label with an exhaustive `when`, so add a string and a branch there too.
  `ThemeResolverTest.everyAccentStandsOutAndCarriesReadableText` loops over `AccentChoice.entries` and every appearance, so
  it checks the new accent's contrast automatically.
- **A new appearance (a new palette):** add a `Palette` and an `Appearance`, handle them in `ThemeResolver.appearance` and
  `palette`, and offer it on the settings page. You also need a `ThemeMode` in `:core`'s `ScreenDocument.kt` with a stable
  `@SerialName`. That changes the stored document, so work out the migration first.
  `ThemeResolverTest.textHasAdequateContrastInEveryAppearance` loops over `Appearance.entries`, so it checks the new
  palette's text contrast.

Palettes could become registry entries like tiles and signals, but that hasn't been built.

## An assistant tool

A tool is one class. The provider's declaration, the prompt's tool list, argument and reference resolution, the gate and the
disclosure filter are all derived from its properties.

1. Implement `Tool` (`assistant/src/main/kotlin/dev/quantumbagel/autobahn/assistant/tool/Tool.kt`): `name`
   (`[a-z][a-z0-9_]*`, unique), `description`, `params` (use `RefKind` for arguments that refer to earlier results),
   `capability`, `sensitivity`, and `execute` returning a `ToolResult`. Optional: `assess` for the app, grant, driving
   and consequence of a call, `availability`, `disclosedFields`, `guidance`, `repeatable`.
2. Register it where the registry is built: `StandardTools.registry(...).with(MyTool())`. In the shipped app, return it
   from an `AutobahnExtension`'s `tools`; the container passes them to `AssistantDeps.extraTools`, and
   `:assistant-android` registers them with the built-ins only while the assistant is on. A name that collides with a
   built-in tool, or an invalid tool, is refused when the deps are built.

Consequential calls go through the gate's confirmation. Submit layout changes to `:core` as `EditRequest`s with the call's
request id, so `:core` runs its own checks and never applies a call twice. Treat outside text as untrusted data: put it in
the result's `data` fields, never in instructions.

**Tests.** `ExtensibilityTest` in `:assistant` registers `TripCostTool`, an example that lives only in the test sources,
without editing `AssistantSession` or `PromptBuilder`:

- `aNewToolReachesThePromptTheDeclarationsAndAConversation` runs a scripted conversation. It checks that the tool appears in
  the prompt and the provider's declarations, and returns a structured result.
- `thePromptIsAssembledFromTheRegistryAlone` checks that the prompt comes from the registry.
- `twoToolsCannotShareAName` checks uniqueness.

Run the library tests with `./gradlew :core:test :vehicle:test :assistant:test`.
