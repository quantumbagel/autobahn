<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:core`: what's on screen

Core knows which windows are open, where each one goes, and whether a change may happen. It draws nothing. The phone,
the car display and the assistant all ask it, so they always agree. It's plain Kotlin without any Android, so you can
test all of it on your computer.

## Start here

In [the main package](src/main/kotlin/dev/quantumbagel/autobahn/core/):

- `edit/ScreenEditor.kt` is the one way to change a screen. Read its class comment first.
- `screen/ScreenDocument.kt` is what gets changed: a versioned JSON document with the windows, the sets and the edge.
- `geometry/LayoutSolver.kt` turns that document and a display into rectangles, and says what's under a finger.
- `arrange/Arranger.kt` knows how windows stand together and where the line between them can rest. `SetPlans.kt` turns
  its answers into edits.
- `store/FileScreenStore.kt` keeps it all on disk. For a preview, `FileCarScreenStores.peek` reads the saved layout
  or its backup and leaves repairs to the next real open.

## How an edit goes through

Someone drags a line, says "put Music next to Maps", or an automation fires. Each becomes an `EditRequest` with an id
of its own, its source, one operation and the revision it was made for. `ScreenEditor.submit` then asks, in this
order:

1. Can the operation be planned on the screen as it is now?
2. Can this phone show what it adds? That's `CapabilityCheck`. The default refuses every app, and `:app` passes the
   real one.
3. Does it fit on the display?
4. Is the revision still the current one? We never merge edits.

If all four say yes, it's saved in one step and `liveDocument` has the new screen. Otherwise you get
`EditResult.Rejected` with the stage and a reason in words.

Saved doesn't mean it worked. The app still has to appear, so whoever draws the windows calls `report`, and
`awaitOutcome` tells you whether they all came up. A window that nobody reports counts as failed after 15 seconds.

## Sets and displays

A set consists of the windows in its layout. An app has one `PaneId` across sets. Touch, voice,
notification links and the edge use `SetPlans.going`. An app already open elsewhere can join the
current set. If it won't fit, it opens in its own set without evicting a neighbour.

`EditOp.NewSet.before` names the set just after the chosen gap. A drop can move a window out of its
old set and create the new one in a single edit. One Undo restores both the groups and their order.
If the user expands a set during a drag, `EditOp.Arrange.visit` makes it current as part of the drop.
The preview needs no edit of its own.

Pushing a window away and `EditOp.TakeOut` remove the same membership. The app stays open, listed
in `SetShelf.resting` if no other set uses it. `CloseApp` removes the app everywhere on that display.
Removing the last window takes you to the previous set, its nearest neighbour or an empty dashboard.
The empty dashboard has its own ID, even when apps remain under Open. The file reader repairs
older layouts that gave it the ID of a resting app.

Up to 12 apps can stay open outside sets. The editor checks that limit after the entire move,
so putting one app back can free room for another. If removing a set would push out a resting
app, the edit is refused and the original set stays intact. A placement from full screen must
also preserve the windows behind it.

`SetShelf.splits` remembers recent arrangements for the same group of apps, including each orientation.
It has no say in which apps are open. The file reader moves older hidden windows to Open and restores
a split if an older version had covered it with one app. Ordinary splits keep all their visible members.

The phone and each car have an editor, a history and an Undo of their own (`DisplayScreens`), so plugging in a car
leaves the phone as it was. A new car can start with the windows in sight, provided they fit. A full-screen
window goes alone. Hidden sets and resting apps stay on the phone. Only the theme is shared. A document can hold a different arrangement for upright, small
and wide displays. Leave choosing between them to `LayoutSolver`, or drawing and touch will disagree.

## Test it

```sh
./gradlew :core:test
```

`ArrangerTest` and `SetsTest` are the ones to read for window behavior. `NoAllowAllGateInMainTest` reads every
module's `src/main` and fails if somebody lets all apps through "for testing".

## Things to know before you change it

- The editor isn't thread-safe. Call it from one thread. You can collect its flows from anywhere.
- Every edit needs a new request id. Send an old one again and you get the old answer, and nothing happens.
- Don't redraw by hand after an edit. Collect `liveDocument`, which has every accepted edit once, whoever made it.
- The fit check only refuses problems that are new. That's on purpose: a screen that no longer fits a smaller car can
  be repaired step by step.
- Undoing an Undo goes one step further back. To reverse one, use `RestoreRevision` with the result's
  `previousRevision`.
- A window only takes input once it has drawn a real frame and we know it's the right app. `PaneRuntime` counts
  attempts as generations and ignores callbacks from an older one.
- A saved file that can't be read is moved aside and never deleted. One from a newer version of Autobahn is refused.
- JSON can't hold comments, so each JSON resource needs a `<file>.license` next to it.

The limits are in `ScreenLimits`, `StoreRules` and `PaneMinimums`.
