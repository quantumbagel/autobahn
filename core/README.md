<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:core`: screen layout, windows and edits

Pure Kotlin/JVM, with no Android imports. The renderer, the car link and the assistant use it to decide _what_ is on screen and _whether_ a
change may happen. Run its tests with `./gradlew --offline :core:test`. [What has been tested](../docs/TESTED.md) is tracked in one place.

## Packages

Follow an edit from `edit/` to `geometry/` and `store/` in [the main package](src/main/kotlin/dev/quantumbagel/autobahn/core/).
[src/testFixtures/](src/testFixtures/) has the permissive gates and `TestTiles`, windows for tests that need no app.

| Package | What it does |
| --- | --- |
| `screen` | `ScreenDocument`: the versioned JSON document (schema 1). `ScreenRules` checks it, `ScreenCodec` reads and writes it. Panes have ids independent of their place. |
| `geometry` | `LayoutSolver` turns a document and a `DisplayProfile` into rectangles in dp and px, and answers what is under a pixel. `FitValidator` says in words what doesn't fit. |
| `arrange` | `Arranger`: how windows stand together, where a line can rest, where a new one goes. `SetPlans` turns that into edits. |
| `edit` | `ScreenEditor`, the one edit path. `DisplayScreens` has one per display. `WindowRoom` makes room for a new window. |
| `store` | `FileScreenStore`: saved revisions and layouts, atomic writes, recovery. |
| `compat` | `CompatProfiles`: quirks per app as data, applied only by the solver. |
| `pane` | `PaneRuntime`: the state of each window at run time. |
| `tile` | Windows Autobahn draws itself. The app has one, the notice of a safe start. |
| `importer` | Which apps are installed, asked through an interface the app answers, and a bounded stream read for Android 10. |
| `headless` | `HeadlessDashboard`: a pixel tap to a rail item or a window, on the same path as the renderer and the car link. |

## The edit pipeline (`edit.ScreenEditor.submit`)

Every change from touch, voice, automation or import is an `EditRequest(requestId, source, baseRevision, op)`. The stages run in this order,
and the first failure returns `EditResult.Rejected(stage, reason, problems)`.

1. **REQUEST**: plan the op on the live document. Fails for an unknown window or name, or when there's nothing to undo. If the base revision
   is stale, the failure is **REVISION** instead, since the caller was looking at another screen.
2. **CAPABILITY**: every window the edit adds must pass `CapabilityCheck`, and tiles must be registered. The default,
   `OWN_CONTENT_ONLY`, refuses all apps; `:app` passes its own check. Edits that bring back a whole layout (`EditOp.keepsMissingApps`) keep the
   windows of apps that can't run here now, and the host shows why.
3. **DRIVING**: `DrivingCheck` gets the `EditKind` and new app packages. It has no default and no allow-all implementation in `src/main`;
   `NoAllowAllGateInMainTest` reads every module and fails if it finds one. `:app` passes `:vehicle`'s answer, which allows every edit in every
   driving state ([driving policy](../DECISIONS.md#driving-state)). `ParkGate` is a stricter one that asks for verified Park.
4. **FIT**: `ScreenRules` and `FitValidator` on every display in `fitProfiles`. Only problems the live screen doesn't already have
   reject the edit, so a screen that stopped fitting a smaller car can be repaired step by step.
5. **REVISION**: `baseRevision` must equal the live revision. Edits are never merged.
6. **EXECUTION**: one store transaction.
7. **Observed outcome**: the windows in `Committed.affectedPanes` must appear. The host calls `report(requestId, pane, observation)`, and
   `awaitOutcome(requestId)` returns `AllAppeared` or `PaneFailed` with each window and why. One nobody reports fails after 15 s. `retry()` waits
   for a window again. A later edit that replaces or closes one ends the wait for it.

**A completed request id never runs twice.** The editor remembers the last 256 ids, and across a restart those whose revision is still in the
history (50). A rejected request did nothing, so after a restart it is judged again.

**Undo** writes a new revision with the head's undo target, up to **20** steps back. Undoing an Undo steps further back, it isn't Redo; use
`RestoreRevision(previousRevision)` to reverse one. Going to another set, and renaming, deleting or adding a saved layout, are no steps.

**Saved layouts** hold windows; rail and theme belong to the display and the phone. Names compare case-insensitively. `DeleteScreen`, and
`PutNamedScreen` with `replace`, **can't be undone**: they are `consequential` and refused without `EditRequest.confirmed`. Deleting the one on
screen leaves the windows as they are.

**Following the screen.** Don't republish after an edit: collect `liveDocument`, a `StateFlow` that has every accepted edit once, whoever made
it, after it is applied. Use the editor from one thread.

## Room for a new window (`edit.WindowRoom`)

`AddPane` puts the window where you asked if it fits. Otherwise it uses any place that fits on all displays that show the arrangement. The
neighbors shrink, but never below their minimum. If displays of different shapes share an arrangement and no place fits them all, each shape gets
its own. An empty window gets room for any content where possible. A window asked for beside a specific one is never put elsewhere. If there's
truly no room, the edit is refused with the display and the window to close.

## A layout per display (`edit.DisplayScreens`)

One editor for the phone and one per connected car, so connecting and disconnecting a car leaves the phone's layout as it was.

- **Per display:** the sets, the saved layout it came from, the rail's edge, full screen, history and Undo.
- **Shared, in the phone's store:** the saved layouts and the theme. A theme edit on a car runs on the phone's editor, and the car's next Undo
  takes it back unless the phone changed since. A car can keep its own day or night until someone chooses again on the phone.
- **Names:** renaming or deleting a layout applies to all displays, including cars that aren't connected.
- **Files:** the phone has `screens.json`, and each car its own store under `cars/<digest>/`.

## Sets (`screen.AppSets`, `arrange.Arranger`)

A document holds several sets of windows. `ScreenDocument.layout` is the one on screen and `sets` has the others, which was there before, and the
apps that rest in none.

- **An app is one app.** It has the same `PaneId` in every set (`paneIdFor`), and a set only remembers where it stands. `AddPane` for an app that
  is in another set goes to that set, unless it is asked for beside something here. `ClosePane` and `CloseApp` close it everywhere.
- **`SetPlans`** turns a document into what `Arranger` works on, and a tap on an app into an edit. Home, the assistant and automations use it,
  with one `SetMemory` per display for what the document doesn't keep.
- **`Arranger`** is the one place that knows how windows stand. It is pure, for one display, and knows nothing of documents.
- **`forDisplay`** gives another display the sets that have room there.

## Display shapes and the rail

`DisplayProfile.shape` is `PORTRAIT` (taller than wide), else `WIDE` (960 dp or more) or `COMPACT_LANDSCAPE`. Only `LayoutSolver` resolves the
arrangement and the rail's edge from it, so drawing, hit-testing, fit and planning agree.

- **Arrangement:** portrait shows `portrait ?: compact ?: wide`, compact landscape `compact ?: wide`. An edit changes the one that is shown.
- **Rail:** with `RailConfig.autoDock` it is on the driver's side on landscape and at the bottom on portrait, else at `dock` on every display.
- **Rail slots:** status is the first, Back and Home the last two. Status belongs to the host and hit-tests as `RailBackground`.

## States of a window (`pane.PaneRuntime`)

`REQUESTED → ATTACHED → VISIBLE` (a real frame) `→ INTERACTIVE` (a frame and the verified app), plus `FAILED` (an error, the wrong app, or three
times closed by itself in 5 minutes) and `CLOSED`. Every `request()` starts a new `Generation`, and callbacks for any other are ignored and
counted. Input needs an `InputPermit.Granted`, issued only while interactive. At most one window has keyboard focus.

## Limits

| Limit | Value | Defined in |
| --- | --- | --- |
| Windows per layout | 4; on a large display as many apps as fit, up to 8 | `DisplayProfile.maxWindows` |
| Large display | no side under 600 dp, one of 960 dp or more | `DisplayProfile.isLarge` |
| Depth of splits / sets / resting apps | 3 / 16 / 12 | `ScreenLimits` |
| Same app package | once per set | `ScreenRules` |
| Saved layouts / name length | 16 / 32 characters | `ScreenLimits` |
| App window | at least 280 × 200 dp | `PaneMinimums.APP` |
| Rail | 112 dp at a side, 72 dp along the top or bottom; targets 64 to 80 dp | `LayoutSolver`, `PaneMinimums.TOUCH_TARGET_DP` |
| Undo steps / kept revisions | 20 / 50 | `StoreRules` |
| Wait for a window | 15 s | `ScreenEditor.OUTCOME_TIMEOUT_MILLIS` |
| Text / icon scale | 1.0 to 1.5 / 0.75 to 1.5 | `ScreenLimits` |

## Storage

`FileScreenStore.open(dir, clock, default)` keeps one `screens.json` (format 1) with the history and the saved layouts. A commit writes
`screens.json.tmp`, forces it to disk, copies the old file to `screens.json.bak` and renames atomically. If the main file can't be read, it's moved to
`screens.json.corrupt-<millis>`, never deleted, and the backup or the default is used; `loadReport` says so. Unknown fields are ignored, and a file
from a newer schema is refused. Development builds until 30 December 2026 kept a layout of more than four windows in `whole`; that is still read.

`DefaultScreens.empty()`, one empty window and an automatic rail, is what a new installation and Reset show.

JSON can't carry comments, so each JSON resource has a REUSE-style `<file>.license` beside it.
