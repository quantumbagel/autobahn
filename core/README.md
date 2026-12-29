<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:core` — screen layout, panes and edits

Pure Kotlin/JVM, with no Android imports. The renderer, the car link and the assistant use it to decide _what_ is on
screen and _whether_ a change may happen. Run its tests with `./gradlew --offline :core:test`.

[What has been tested](../docs/TESTED.md) is tracked in one place.

## Package map (`dev.quantumbagel.autobahn.core`)

Follow an edit from `edit/` to `geometry/` and `store/` in [the main package](src/main/kotlin/dev/quantumbagel/autobahn/core/).
[Local tests](src/test/kotlin/dev/quantumbagel/autobahn/core/) cover layout compatibility, editing and persistence.
The permissive gates in [src/testFixtures/](src/testFixtures/) are for tests only.

| Package | Main types | Role |
| --- | --- | --- |
| `screen` | `ScreenDocument`, `ScreenLayout`, `LayoutNode`, `Pane`, `PaneId`, `PaneContent`, `HostingMode`, `RailConfig`, `ThemeRef`, `ScreenCodec`, `ScreenRules` | The versioned, typed, JSON document (schema 1). Panes have ids independent of position. |
| `geometry` | `DisplayProfile`, `DisplayProfiles`, `LayoutSolver`, `SolvedLayout`, `HitTarget`, `FitValidator`, `PaneMinimums` | Document + display → rects in dp and px, hit-testing, fit problems in words. |
| `compat` | `CompatProfiles`, `CompatProfile` (the built-in table is code: `CompatProfiles.builtIn()` reads nothing) | Per-app quirks as data, applied only by the solver: surface insets and density (`SurfaceQuirks.adjust`) and a preferred width beside companions (`LayoutSolver.pairedWeights`, which the add-pane edit writes into the weights of every row the new pane lands in, wherever the app sits in it). |
| `tile` | `TileRegistry`, `TileDefinition`, `CounterTile`, `CounterState` | Autobahn's own tiles: size, Park-only flag, default config, tap handler. |
| `pane` | `PaneRuntime`, `PaneState`, `Generation`, `ContentIdentity`, `InputPermit` | Per-pane runtime state machine. |
| `edit` | `ScreenEditor` (with `snapshots`/`liveDocument`/`savedDocument`), `EditRequest`, `EditOp`, `EditResult`, `EditOutcome`, `CapabilityCheck`, `DrivingCheck`, `ParkGate` | The one edit path. |
| `store` | `ScreenStore`, `InMemoryScreenStore`, `FileScreenStore`, `StoreRules` | Saved revisions, named screens, atomic file writes, corruption recovery. |
| `importer` | `InstalledApps` | Which apps are installed on this device, asked through one interface the app answers. `readAtMost`: a bounded stream read for Android 10. |
| `headless` | `HeadlessDashboard`, `TapResult` | Pixel tap → rail item or pane; runs tile tap handlers. Same path as the renderer and car link. |

## Headless dashboard: which constructor hit-tests what

`HeadlessDashboard` re-reads its document on every call, so it follows edits. The constructor decides which document it reads:

| Constructor | Hit-tests |
| --- | --- |
| `HeadlessDashboard(editor, registry, profile)` | the editor's **live** screen: saved **plus temporary, mid-edit changes** (what is on screen) |
| `HeadlessDashboard(store, registry, profile)` | the store's **saved** head only; temporary changes never reach a store, so it cannot see them |
| `HeadlessDashboard({ document }, registry, profile)` | whatever the lambda returns (a presented copy, a test document) |

If your renderer or car link reacts to what's on screen right now, use the editor form.

## The edit pipeline (`edit.ScreenEditor.submit`)

Every change from touch, voice, automation or import is an `EditRequest(requestId, source, baseRevision, op,
temporary)`. The stages run in this order, and the first failure returns `EditResult.Rejected(stage, reason, problems)`.

1. **REQUEST** — plan the op on the live document. This fails for an unknown pane or name, or when there's nothing to undo.
   If the base revision is stale, the failure is reported as **REVISION** instead, since the caller was looking at another
   screen.
2. **CAPABILITY** — everything the edit adds (panes and rail shortcuts) must pass `CapabilityCheck`, and tiles must be
   registered. Without a check of its own, an editor uses `CapabilityCheck.OWN_CONTENT_ONLY`, which refuses all app
   content. `:app` passes its own check. Edits that bring back a whole layout (`EditOp.keepsMissingApps`: `SwitchTo`,
   `Undo`, `RestoreRevision`, and an import's `ReplaceScreen`) keep the windows and pins of apps that can't run here now.
   The host shows why and offers a way on.
3. **DRIVING** — `DrivingCheck` gets the `EditKind` (SIMPLE / DETAILED), new app packages and new Park-only tiles.
   The default gate, `ParkGate`, allows everything when Park is verified or off-trip. Otherwise it allows only SIMPLE edits
   that add no app, widget or distracting tile. `UNKNOWN` drive state counts as moving.

   `DrivingCheck` has no default and no allow-all implementation in `src/main`. The tests' `DrivingCheck.UNRESTRICTED` and
   `CapabilityCheck.ANY` live in `:core`'s test fixtures (`src/testFixtures`). `NoAllowAllGateInMainTest` reads every
   module's `src/main` and fails if it finds an allow-all gate, or a default that is one. `:app` passes `:vehicle`'s answer
   instead of `ParkGate`, and that allows every edit in every driving state
   ([driving policy](../DECISIONS.md#driving-state)).
4. **FIT** — run `ScreenRules` + `FitValidator` on every display in `fitProfiles`: the display this layout is for. A host
   can ask `liveProblems(displays)` about any other display, but the answer never refuses an edit. Only problems the live
   screen doesn't already have cause a rejection, so you can repair a screen that stopped fitting a smaller car step by step.
5. **REVISION** — `baseRevision` must equal the live revision. Edits are never merged.
6. **EXECUTION** — one `StoreTransaction` (or, for `temporary`, the in-memory live screen).
7. **Observed outcome** — the panes in `Committed.affectedPanes` must appear. The host calls
   `report(requestId, pane, observation)` (from `PaneRuntime.observation`), and `outcome()` becomes `AllAppeared` or
   `PaneFailed(failures, [Retry, Restore])`. Unreported panes fail after 15 s (`expireOutcomes`). `retry()` waits for a
   pane again; `restoreRequest()` builds the Restore request.

   **You don't need to poll.** `suspend awaitOutcome(requestId, timeoutMillis = 15 s)` returns `AllAppeared`, or
   `PaneFailed` with each pane and why. It expires a never-reported pane at the editor's deadline. That deadline comes from
   the injected `Clock`, while the wait uses the caller's coroutine time, so `runTest` virtual time works. A shorter
   `timeoutMillis` returns `Pending` and fails nothing. `outcomeUpdates(requestId)` gives you the same as a `Flow`: the
   current outcome, then changes, ending after the first non-`Pending` one.

   If a later edit replaces or closes a pane, or discarding unsaved changes removes it, the editor stops waiting for that
   pane and ignores late reports about it. Call these where you call the editor's other members.

Submit a completed request id again and the editor returns the recorded result without executing it twice. It remembers
ids for a limited window. While the editor lives, that's the last 256 ids (committed or rejected). Across a restart, it's
committed ids whose revision is still in the retained history (50). **Rejected** ids and temporary changes are _not_ kept
across a restart. A rejected request did nothing, so replaying it is safe: it's judged again against the current screen and
car. An id older than both windows counts as a new request.

**Revision numbers of unsaved changes.** Temporary changes get revision numbers like any other content, but are lost with
the process. The editor reserves numbers in the store before using them (`ScreenStore.reserveRevisions`, in blocks of 64),
so a restart never reuses the number of a lost screen. A request prepared against that screen is rejected as stale instead
of being applied to unrelated content. The cost is a gap in the numbers after such a restart. `screens.json` stores the
reservation as the optional `revisionFloor` (older files read as 0).

**Save / temporary / Undo / Reset / named screens.** `temporary = true` changes only the live screen; `Save` writes it.
`Undo` discards unsaved changes if there are any. Otherwise it writes a new revision with the head's undo target.
Consecutive Undos walk back up to **20** steps. Undoing an Undo steps further back, it isn't Redo; use
`RestoreRevision(previousRevision)` to reverse one. `Reset` writes the default screen. `SaveAs(name)` stores the live
layout and saves; `SwitchTo(name)` (case-insensitive) opens it as a set. Named screens hold layouts; rail and theme
are device preferences.

**Renaming and deleting saved screens** goes through the same pipeline: all stages, request-id idempotency and the
revision check. Both are `DETAILED` edits, and both stores support them (`StoreTransaction.renamed` / `deleted`, one
atomic write).

- `RenameScreen(from, to)`: names compare case-insensitively. Rejected at `REQUEST` when `from` is unknown, `to` is not a
  valid name, or another saved screen already has `to` ("There's already a layout called Work. Choose another
  name."). A case-only change is allowed. The active screen follows its new name.
- `DeleteScreen(name)` **can't be undone**, so it's flagged `consequential` (`EditOp.consequential`,
  `EditRequest.consequential`) and **requires `EditRequest.confirmed = true`**. Without it, the edit is rejected at
  `REQUEST` with "Deleting X can't be undone. Confirm to delete it." Read `request.consequential`, show a confirmation, then
  submit with `confirmed = true`. **Deleting the active screen** leaves the live layout as it is and clears
  `activeScreen`. The layout no longer has a saved name, and you can save it again under any name.
- `PutNamedScreen(name, layout, replace)` saves `layout` (every arrangement) under `name` **without changing the live
  screen**. Profile imports use it for saved screens. The layout passes the same document rules and `FIT` check as a live
  edit, the driving check as a detailed edit, and the saved-screen limit. An existing name is refused unless you set
  `replace`. Replacing loses the old layout, so it's `consequential` and needs `confirmed`.
  `ScreenEditor.namedScreenLayouts` lists the saved screens with their layouts.
- All three write a new saved revision that is **not an undo step**: Undo walks back through layout edits, never through
  names. None of them saves unsaved changes, which stay unsaved and follow the name. If Undo or Restore brings back an
  older revision whose `activeScreen` names a screen that no longer exists, that name is cleared.

## Room for a new window (`edit.WindowRoom`)

`AddPane` puts the window where you asked if it fits. Otherwise it uses any place that fits in each arrangement, checked
against all `fitProfiles` that show that arrangement at once. The neighbors shrink, but never below their minimum. If
displays of different shapes share an arrangement and no single place fits them all, each shape gets its own arrangement.
The reference displays are tried along with the real ones, and dropped if they're what stands in the way.

An empty window gets room for any content (an app's 280 × 200 dp) where possible, so choosing what it shows doesn't fail
next. `ReplaceContent` moves the sizes the same way when the new content is larger. If you ask for a window beside a
specific one, it's never put elsewhere.

If there's truly no room, the edit is refused at `FIT` with the display and the window to close: "No room for another window
on Acme Roadster. Close Clock first."

## A current layout per display (`edit.DisplayScreens`)

`DisplayScreens` holds one editor for the phone and one per connected car, so connecting and disconnecting a car leaves the
phone's layout as it was.

- **Per display:** the sets (below), the saved layout it came from, the rail with its pins, full screen, unsaved changes,
  history and Undo.
- **Shared, in the phone's store:** the saved layouts and the theme. If you edit the theme on a car, the edit runs on the
  phone's editor. The car's next Undo takes it back, unless the phone changed since. A car can keep its own day or night
  (`open(mode = …)`) until you choose again on the phone.
- **Names:** renaming or deleting a layout on one display applies to all of them, including cars that aren't connected. It
  also works when the edit went straight to a display's `ScreenEditor` (the assistant, an automation).
- **Files:** the phone keeps `screens.json`, unchanged. Each car has its own `FileScreenStore` under `cars/<digest>/`.
  A build without this feature opens the phone's screen and all saved layouts as before and leaves the cars' files alone.
  Go back to a newer build and every car still has its layout. There's no migration step: a car without a file starts with
  the layout the host names for it, or with the phone's.

`:app`'s `HomeController` owns the one instance. It opens a car's screen when the car's picture appears and closes it when
the session ends.

## Following the screen (`ScreenEditor.snapshots`, `liveDocument`, `savedDocument`)

If your host renders the screen (the phone's dashboard, the car presentation), don't republish after every edit. Collect
the editor's flows instead. They're `StateFlow`s, so they always have a current value.

- `snapshots: StateFlow<ScreenSnapshot>` gives you `ScreenSnapshot(live, saved, hasUnsavedChanges)`. Both documents are
  replaced in one step, so you never see a new saved screen next to an old live one. Use this when you need both.
- `liveDocument: StateFlow<ScreenDocument>` is what's on screen (`live`). It emits when that changes. `savedDocument` does
  the same for `saved` (what survives a restart). Both are updated in the same step as `snapshots`, after it.

Every **accepted** edit is published once, whoever made it, after it's fully applied and the request is being tracked for
its observed outcome:

- A committed edit moves live and saved to the new revision.
- A `temporary` edit changes live only, with a new revision number.
- `Save` moves saved to the revision the live screen already had. `liveDocument` does _not_ re-emit; `snapshots` does, as
  `hasUnsavedChanges` flips.
- `Undo` of unsaved changes returns live to the saved revision.
- `Undo` of a saved step, `RestoreRevision`, `SwitchTo`, `Reset`, `RenameScreen` and `DeleteScreen` are published too,
  with or without unsaved changes pending.

Rejected requests, replayed request ids and pane `report`s publish nothing. There's one exception: if a save loses a race
with another writer of the same store, it's rejected at `REVISION`, but the editor re-reads the store and publishes the
saved screen it now shows once.

## Connecting the driving check to `:vehicle` (adapter)

`:core` defines `DrivingCheck`/`ParkGate`, and `:vehicle` owns the driving policy. Neither depends on the other, so write the
adapter in a module that sees both. `:vehicle` answers in one call: `monitor.capabilityAnswer(capability)` says whether it's
allowed right now, with a stable `code` and a plain sentence. The adapter is three lines (see `vehicle/README.md` for which
capability to choose):

```kotlin
fun drivingCheck(monitor: () -> DrivingMonitor) = DrivingCheck { q ->
    val capability = if (q.kind == EditKind.DETAILED) Capability.DETAILED_LAYOUT_EDITING else Capability.GLANCEABLE_TILES
    monitor().capabilityAnswer(capability).let { if (it.allowed) DrivingVerdict.Allowed else DrivingVerdict.Restricted(it.message) }
}
```

This example isn't compiled in `:core`, which can't see `:vehicle`. `ParkGate { DriveState }` is still the conservative
default that also looks at new apps and distracting tiles.

## Sets (`screen.AppSets`, `arrange.Arranger`)

A document holds several sets of windows. `ScreenDocument.layout` is the one on screen and `sets` the others, in order, with which was there
before and which apps rest in none. A document from before there were sets has one.

- **An app is one app.** It has the same `PaneId` in every set (`paneIdFor`), and a set only remembers where it stands. `AddPane` for an app
  that is in another set goes to that set, unless it is asked for beside something here. `ClosePane` and `CloseApp` close it everywhere.
- **Edits:** `Arrange` puts the windows of a set where a tree says, `VisitSet`, `NewSet`, `CloseSet`, `MoveSet`, `CloseApp`. Going to a set
  is no step for Undo.
- **`Arranger`** is the one place that knows how windows stand: where a new one goes, where a line can rest and who leaves, what a drop
  comes to and in which words. It is pure, for one display (`ArrangeRooms`), and knows nothing of documents.
- **`forDisplay`** gives another display the sets that have room there.

## Display shapes, the portrait arrangement and the rail default

Width alone (`DisplayProfile.sizeClass`, unchanged) can't tell the 800 × 480 dp car from a portrait phone. The **shape**
(`DisplayProfile.shape`) can: `PORTRAIT` (taller than wide), else `WIDE` (≥ 960 dp) or `COMPACT_LANDSCAPE`.

- **Arrangement.** `ScreenLayout` has an optional `portrait` arrangement next to `wide` and `compact`.
  `arrangementFor(shape)`: portrait → `portrait ?: compact ?: wide`; compact landscape → `compact ?: wide`; wide → `wide`.
  Set or remove one with `EditOp.SetShapeArrangement(shape, root)`. If there's no portrait arrangement, editing on a phone
  changes the shared compact one, as before. Adding and closing windows keeps every arrangement complete.
- **Rail.** Set `RailConfig.autoDock` (default false) to put the rail at
  `DockPosition.defaultFor(shape, driverOnRight)`. On landscape that's the driver's side: the left, or the right when the
  car sets `DisplayProfile.driverOnRight`. **On portrait it's the bottom.** With `autoDock` off, the rail is at `dock` on
  every display. `SetDockPosition` makes that explicit choice; `UseDefaultDock` goes back to automatic.
  `DefaultScreens.builtIn` starts automatic.
- **Rail slots.** Status (`RailLayout.clockDp`) is the first slot, and Back and Home are the last two. They never move.
  Shortcuts are centered between them. A short rail shows fewer shortcuts, but the document keeps them all;
  `FitValidator` reports `RAIL_CROWDED` when more than one is left out. Status belongs to the host and hit-tests as
  `RailBackground`. `Talk` stays in `RailConfig.items` as a command without a slot: the host opens it with a Home hold or a
  hardware key.
- **Window area.** The rail is 96 dp (side) or 76 dp (bar) on every display. While a shown pane runs an app (any
  `HostingMode` but `SHORTCUT`), `contentDp` starts 112 or 88 dp from the edge, the area hosted apps were measured in. The
  strip between hit-tests as `RailBackground`. A minimized app doesn't count.
- **One resolution.** Only `LayoutSolver` resolves the arrangement and rail edge from a profile. Hit-testing,
  `FitValidator` (which judges rail crowding on the edge the solver drew) and edit planning (a divider drag, pairing, move,
  swap) all read the solver, so a drag planned for a portrait phone uses the portrait geometry's dp.

**Migration.** Nothing is rewritten and the schema version stays the same; both fields are optional. A stored document
without them loads with `portrait = null` and `autoDock = false`, which is what it always meant: the same arrangement on
every display (wide and compact-landscape profiles don't change) and the rail at its stored `dock` everywhere,
**including portrait**. A stored `START` looks the same as a deliberate choice, so it's treated as one. To give such a
document the portrait default, set `autoDock` (`UseDefaultDock`). Older builds ignore the two fields.

## Pane states (`pane.PaneRuntime`)

`REQUESTED → ATTACHED → VISIBLE (real frame) → INTERACTIVE (frame + verified identity)`, plus `SUSPENDED` (memory),
`FAILED` (error, wrong content, or 3 self-closes in 5 min) and `CLOSED`. Every `request()` starts a new `Generation`.
Callbacks for any other generation, or after suspend/fail/close, are ignored and counted (`ignoredCallbacks`).

Input needs an `InputPermit.Granted`, issued only while INTERACTIVE. At most one pane has keyboard focus, and it must be
interactive. Memory pressure suspends panes hidden by full screen first, then the least recently interactive, but never the
focused or full-screen pane. A shortcut or mirror has its own `ContentIdentity`, so it can't pass as a running app.

## Limits and where they live

| Limit | Value | Defined in |
| --- | --- | --- |
| Panes per screen, by display | 4; on a large display as many apps as fit, up to 8 | `DisplayProfile.maxWindows` |
| Large display | no side under 600 dp, one of 960 dp or more | `DisplayProfile.isLarge` |
| Panes in any document / depth | 8 / 3 | `ScreenLimits.MAX_PANES`, `MAX_DEPTH` |
| Same app package | once per screen | `ScreenRules` |
| Rail shortcuts (pinned apps) | 4 saved, a short rail shows fewer; large display up to 8 | `RailLayout.pinLimit` |
| Named screens / name length | 16 / 32 chars | `ScreenLimits` |
| App pane (running, split, mirror) | 280 × 200 dp | `PaneMinimums.APP` |
| Shortcut / widget / empty pane | 120 × 120, 180 × 120, 96 × 96 dp | `PaneMinimums` |
| Tile minimums | per tile × text scale | `TileDefinition.minSize` |
| Rail item | ≥ 64 dp (slot 80 dp); rail 96 dp side, 76 dp bar; gap 8 dp | `PaneMinimums.TOUCH_TARGET_DP`, `LayoutSolver` |
| Room beside a running app | 112 dp side, 88 dp bar | `LayoutSolver.HOSTED_SIDE_DP`, `HOSTED_BAR_DP` |
| Wide size class | ≥ 960 dp wide | `DisplayProfile.WIDE_MIN_WIDTH_DP` |
| Undo depth / retained revisions | 20 / 50 | `StoreRules.UNDO_DEPTH`, `HISTORY_LIMIT` |
| Outcome timeout | 15 s | `ScreenEditor.OUTCOME_TIMEOUT_MILLIS` |
| Text / icon scale | 1.0–1.5 / 0.75–1.5 | `ScreenLimits` |

## Storage

`FileScreenStore.open(dir, clock, default)` keeps one `screens.json` (format 1) with the retained history and named
screens. A commit writes `screens.json.tmp`, forces it to disk, copies the old file to `screens.json.bak` and renames
atomically. If the main file can't be read, it's moved to `screens.json.corrupt-<millis>` (never deleted) and the backup, or
the default, is used. `loadReport` tells you when that happened. Temporary changes are never stored.

**More than the first limits.** Builds before 2026-12-24 refuse a whole file if it has more than four windows or pins. So a
larger layout is written in a form they accept, with the first four windows on screen and the full layout beside it in
`whole`. Extra pins go in `moreShortcuts` and extra minimized windows in `alsoMinimized` (`StoredForms.kt`). An older build
opens the four and, **once it saves, keeps only those**. A file within the old limits is written as before.

## Default screens

`DefaultScreens.builtIn(available = BuiltInTiles.BUILT)` uses only tiles that are built (clock, counter, vehicle) and listed
in `available`, so pass the ids your host really renders. With none, you get one empty pane. It has an arrangement per
display shape that fits all four reference displays, and an automatic rail (bottom on portrait). Pass it as the editor's
`defaults` so Reset matches a fresh install.

`DefaultScreens.standard()` still works and is still the editor's default, but it includes the media tile, which isn't in
`BUILT`. Use it only if your host renders that tile.

## Adding a tile

1. Implement `TileDefinition` (id, title, `minSize`, `distracting`, `defaultConfig`, optional `onTap`).
2. Register it: `TileRegistry.builtIn().with(MyTile())` where the app builds its registry.

That's all: the solver, `FitValidator`, the driving check, the edit pipeline and `HeadlessDashboard` read the registry.

If your tile has several controls (play/pause/next, a list of places), use the tap's position and the pane's size in
`onTap` to tell them apart. `TileTap.widthDp`/`heightDp` give the size on the display the tap came from.
`HeadlessDashboard` always fills them in; they default to 0 if you build a `TileTap` yourself. Phone, car and tests hit the
same handler.

## Data files

JSON can't carry comments, so each JSON resource has a REUSE-style `<file>.license` sidecar with the SPDX identifier.
