<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Design

How Autobahn looks, behaves and words things, and what to follow when you add a screen or a sentence. For exact values, read
the code: `app/.../theme/AutobahnTheme.kt`, `ThemeResolver.kt` and `ui/Common.kt`.

[What has been tested](TESTED.md) is tracked in one place.

## The idea: ink, paper, one signal

Autobahn is a desktop for a car screen. It should look like part of the car.

- **The rail is ink.** It's a dark strip with light icons, the same in the day and night themes. Its layout stays put so you
  can learn it by hand.
- **Windows are paper** (day) or **graphite** (night): flat panels that fill their cell, separated by 8 dp of field. No
  borders, shadows or cards inside cards. Running apps and our own tiles get the same frame.
- **One signal colour** (the accent) marks what's live or chosen: an open microphone, the selected row, the main button, a
  divider you can drag. Text is never the accent. Warnings are amber.
- **Three tones** (field, surface, raised) separate the layers. No gradients, glass, glows or badges. Icons are plain
  outlines, never on a coloured blob.

## Where things belong

The two ends of the rail are landmarks: **Status shows what's happening now, Home shows what you can do next.** Put a new
feature in one of the places below. Don't give it a slot of its own.

| Place | Holds | Never holds |
| --- | --- | --- |
| Dashboard | Windows, their dividers, a hosted window's handle | Setup notes, a toolbar on every window |
| Status → Control Center | The connection and Stop, overrides for now, microphone, notifications | Credentials, pairing, settings pages |
| Home → Apps | Apps, Talk, Overview, and Settings on this device | Layout management, notifications, developer tools |
| Apps → Overview | Layouts, open windows, recent apps, the way into Edit layout | Installing apps, provider setup |
| Edit layout | One selected window's actions, Undo, Tools, Done | A second way to save |
| Settings, on the phone | Defaults, permissions, integrations, backup, health | A copy of editing or of the connection's state |

- **No action is gesture-only.** Every drag or hold has a button, a menu entry or a key that does the same.
- **One step at a time.** Back undoes one level. Home closes what's on top, and that same tap never opens Apps. Control Center
  and Apps replace each other. A tap that closes a panel doesn't reach what's under it.
- **Each display has its own open panels and Back history.** Both displays share one assistant.

## Tokens

| Token | Value | Use |
| --- | --- | --- |
| Spacing | 4, 8, 12, 16, 24, 32 dp (`Dash.space1` to `8`) | Nothing in between |
| Corners | 12 dp windows, 14 dp rows and buttons, 20 dp sheets | No other radius |
| Touch target | 56 dp on phone and tablet pages (`Dash.TARGET`) | Rows, buttons, icon buttons |
| Touch target | 76 dp on the dashboard and in the car picture (`Dash.CAR_TARGET`) | Window controls, car sheets, Talk |
| Rail item | 64 to 80 dp along the rail, its full thickness across | Status, pinned apps, Back, Home |
| Reading column | 640 dp (`Dash.pageWidth`) | Pages centre their content at this width |
| Scrim | black at 55 % | Behind a sheet; the rail is never dimmed |
| Motion | 140 to 260 ms, for something arriving or changing place | Never looping, never decorative. See [Motion](#motion) |

Type is the system font on one scale (`DashTypography`): 56/44 light and 36 regular for numerals, 28/24/22 medium for
titles, 18 and 16 regular for text, and 14 for captions on pages only. On the dashboard and in the car picture, nothing is
smaller than 16 and the thing you glance at is at least 22. The one exception is the rail's status mark, which fits its time
and unread count to the slot.

**Text size** (Settings, Appearance) multiplies Android's own font size, up to 200 % for both together (`TextScaling`). It
applies to everything on Home and in the car picture (windows, Apps, Control Center, Overview, Talk, the edit bar, notices)
and to the previews in settings. Settings pages follow Android's size alone. Above 130 %, a name goes under its icon or
takes a second line, and a name in a fixed square is as large as still fits whole. A tile's text grows only as far as its
window has room (`TextScaling.inWindow`). Don't drop or cut off a label to make text larger.

Colours are a `Palette` (`ThemeResolver`): `background` (the field), `surface`, `surfaceRaised`, `onSurface`,
`onSurfaceMuted`, `outline` (hairlines), `control` (the edge of a field or of a switch that is off), `rail`, `onRail`,
`accent`, `onAccent`, `warning`. Every accent is darkened or lightened until it reaches 4.5:1 as text on windows, pages and
raised rows, and 3:1 as a mark on the field and the rail. `control` is 3:1 everywhere. Material components read the same palette (`colorScheme`), with every container role mapped so that
no library default colour shows through.

**Spoken names.** A window says its name before its content, a sheet or full-screen view says its title when it opens
(`paneTitle`), and an icon without words has a description. Talk doesn't announce its title, because the microphone that's
opening would pick it up.

Icons are our own drawings on a 24 dp grid with 2 dp round strokes (`res/drawable/ic_*.xml`). Draw new ones in the same
style. Don't use emoji or text glyphs as icons.

## Components (`ui/Common.kt`)

- `ListRow`: icon, title, one line of detail and something at the end. The whole row is the target, and a selected row shows
  a check. Use it for every list; don't invent a card.
- `PrimaryButton`: one per screen or sheet. `SecondaryButton`: everything else.
- `IconAction`: icon only, with a content description and a full-size target.
- `SheetFrame`: a sheet over the dashboard. It opens from the Home end of the rail, is as tall as its content and never
  covers the rail. Overview and the tablet app grid fill the area beside the rail.
- `Page`, `PlainPage`, `SectionTitle`, `Body`, `StatusRow`. An empty list says so in a `Body` line.
- `LocalDashSurface` says whether you're drawing for the `PHONE` or the `CAR`. Components size themselves from it.

## Three situations

1. **Driving** (the car moves, or we can't tell). Follow the [driving policy](../DECISIONS.md#driving-state), and see the
   [launcher discrepancy](../DECISIONS.md#14-launcher) before you change search or placement. Design the car display for a
   glance: large targets, few words. Never show "parked" when the state is unknown.
2. **Parked** (verified Park, or no car). The same controls.
3. **Phone configuration.** Anything with credentials, long text or more than one level of navigation. The car picture
   never shows a settings page; it says "Open settings on your phone." You can say short words there (a destination, a
   layout's name) or type them on Autobahn's own keyboard (`CarKeyboard`), because Android's can't appear on the car
   display. Ten keys across are 70 dp wide on an 800 dp display with a side rail, with no gaps between them. That's the one
   car target below 76 dp.

Both surfaces share the dashboard renderer. They differ in target sizes, text size, where a sheet sits and which actions are
offered.

**A small window drops the least useful thing first.** The media tile keeps its playback buttons longest, then the title and
artist, then the cover and the progress. The breakpoints are in `tiles/AdaptiveLayout.kt`. This only applies to our own
tiles; an app in a window lays itself out.

## Arranging windows

The dashboard doesn't shrink when you start arranging it. The tools go in the middle of the rail and the windows stay where
they are.

- **Dividers** can be dragged without entering Edit layout. A drag holds lightly at a third, two fifths, half, three fifths
  and two thirds where the windows fit, and shows the shares as you go. Tap for steps of five points and an equal split;
  double-tap for the equal split. Arrow keys do the same, Shift moves one point, and Home and End go to the limits.
- **Windows** in Edit layout can be dragged onto each other to swap, or to an edge to dock. You see the result before you let
  go. If the layout wouldn't fit, or you're outside any target, letting go does nothing. For a swap without dragging, choose Swap and then the other window. Docking choices stay in the menu.
- **One gesture is one Undo.** An interrupted gesture changes nothing.
- Take the limits from the solver, never from numbers of the screen's own. That keeps Amazon Music's 480 / 478 dp case
  covered.

## The rail

Top to bottom on a side rail (left to right on a bar rail): status, your pinned apps, then Back and Home at the far end.
Status, Back and Home never move. Pinned apps are centred between status and Back.

- **Status** shows the time, the alerts bell and the unread count, even when a clock tile is visible. It opens Control
  Center. A large clock tile has a minute scale, with a longer mark at the current minute.
- **Back** is always there, and dims when there's nothing to go back to.
- **Home** returns to the dashboard from anywhere. On the dashboard it opens Apps. Its icon shows which of the two a tap
  does. With the assistant enabled, hold it for Talk; a line grows under the icon while you hold.
- **Spare slots** just before Back offer Overview. With the assistant enabled, Talk gets the first slot and Overview the
  second. These shortcuts don't move your pins, and they step aside while a panel is open or you're editing the dashboard.
- **Talk** is also in Apps when enabled, and the car's Talk key works independently of the shortcuts. While Talk is in use, a
  microphone sits beside the Home icon: filled with the accent while the microphone is open, outlined while the assistant
  works or speaks. The rail stays visible for as long as Talk is open, so you can always see an open microphone.
- **The Talk bar** opens at the Home end of the rail and grows from that corner. Tap the middle to expand the conversation.
  The down arrow minimizes it without stopping the task or discarding a draft. Close stops the task and the microphone.
  Confirmations show the full panel until resolved.
- **The accent mark** follows the outside edge of the rail. A short mark is an app in a window and a long mark is the active
  destination. A minimized app keeps the short mark without the accent. Setup and Appearance use the same mark and solved
  geometry in non-interactive previews.
- A rail too short for every pinned app shows fewer of them. The rest stay saved for a longer rail.
- **Edit tools** (Undo, Tools, Done) replace the pinned apps while you edit, so the windows keep their height. If three full
  touch targets don't fit there, an edit bar appears over the windows: along the top when the rail is at the bottom, along
  the bottom otherwise.
- **Full screen** can hide the rail behind an app. Tap or swipe the handle on its edge to bring it back for four seconds. It
  also comes back while Talk, a sheet, Control Center or Edit layout is open. "Hide the rail for full screen apps" (Settings, Dashboard) is the default for apps without a setting of their own.

Until you place the rail, it goes on the driver's side: the left, or the right in a car that says its driver sits there. On
a tall display it goes at the bottom. A choice in Overview or Settings overrides that everywhere. Left and right are the
display's own, also in right-to-left languages, for the rail, the windows, dividers and docking.

The side rail is 96 dp wide and the bar rail 76 dp, whatever the windows show. While an app runs in a window, the window area
starts 112 dp (side) or 88 dp (bar) from the edge, because the Amazon Music compatibility profile was measured in that area.
The strip in between belongs to the rail and does nothing. Our own tiles and app shortcuts use the full room (`LayoutSolver`).

## The knob, the pad and a keyboard

You can reach everything on the car display without touching it: windows and the tiles' own buttons, the rail, dividers, edit
mode, sheets, Overview, Control Center and Talk, in that order. Turning moves, tilting moves in a direction, pressing presses.

- **A two-tone ring** marks the focus (`RingIndication`, `focusRing`), on the rail and over any window. Touching the screen
  hides it, so nothing stays lit under a finger.
- **Something always has the focus** once you use the knob. The first key only shows where it is. A sheet takes the focus
  when it opens and gives it back to the control it was on, or to Home on the rail if there's nothing to go back to. When
  Talk asks something, a key already on its way can't answer: the next one only lights a control.
- **Hold the knob on a window to open its menu**: edit mode with that window chosen and everything you can do with it. On a
  pinned app or an app in the list, holding opens that app's options, as a long touch does.
- **An app in a window** gets the knob when you press its window (a thick accent ring, and one line that says so). Back comes
  out. Apps that draw their own controls without Android's focus can't be operated this way.
- **A window with one thing to do** takes the press itself. Pressing a stopped tile's window tries it again.
- **The media tile's bar** is held first: press it, turn or tilt to move, press to go there. Back lets go.
- **Things that open by themselves** (a call, a question about the route) take the focus as Talk's questions do: the next key
  only lights a control. The car keyboard is keys like any others, one step per key.
- Dimmed areas behind a panel are never in the order, because you couldn't see the focus there. Close and Back do the same.

On the phone, a keyboard uses the same ring and the same hold. Touch a hosted app to send the keyboard to it.

## Control Center

A panel at the status end of the rail, over the dimmed dashboard. It has the car connection with its Stop, Night and Banners,
which microphone is open, and notifications. The connection doesn't scroll, so Stop stays in place.

- **A warm phone** gets one line here while something is held back for it (`loadLine`): what runs slower or was closed. Don't
  use a banner or a notice for this. The connection history keeps each step.
- **Night and Banners are temporary.** They apply to both displays, live in memory only and never write the saved theme,
  banner settings or notification access. Night ends when the saved theme mode changes, and both end with the car session.
  High contrast is never overridden. Paused banners still arrive in the list.

## App windows first

The [required setup](../DECISIONS.md#app-windows) fills the phone before the first question or Home. Show the live connection
state, the Shizuku steps and a way to copy the command for this installation. Keep Stop accessible, and point anyone at the
car display to the phone. See [crash recovery](#when-something-fails).

## Setup

On first launch, choose where to use Autobahn, configure the car if needed, then choose a layout. The layout step
has links to optional setup and the assistant. One app opens Home; Custom starts with the same window in Edit layout.

In Settings, Setup lists items that need attention first, optional features next and completed steps behind a disclosure.
App windows has its own required page and stays reachable from Settings → Apps. Show the next step, not the whole guide.

- Apart from App windows, something that's just off isn't a problem. Use amber only for what you turned on and Android or a
  restart is holding back. That includes notifications when Autobahn should open with the power but isn't the home app.
- Group banners, messages, calls and the next turn under one Android access request. Show their separate choices and
  explain that turning on messages also enables banners.
- Android's restricted settings get a step of their own, for installs that didn't come from a store.
- The assistant is one screen: the service, where to make its key, the key, and one button that saves, tests and turns it on.
  Model and address are under Advanced.

## When something fails

Losing the App windows helper brings back its [setup page](#app-windows-first). No other failure may block input or the rail.
Background work carries on with its next step, and Home says once that something failed. A tile that closed Autobahn becomes a
window naming the failed tile with one tap to try it again. The other windows stay as they are.

After two failed starts in a row, Home opens in **Safe start**: a built-in layout with the clock and a window that says what
happened, that your saved layouts and settings are safe, and how to go back. It leaves out the wallpaper, app windows,
extensions, the assistant and automations, and doesn't wait for App windows. It lasts until you choose Start normally or
update Autobahn. Settings pages for the parts that are left out say so and don't open.

Settings → Health is where to look afterwards. It shows what's connected, what's held back for a warm phone or low
memory, recorded problems, and why Autobahn closed before, according to Android. You can read the whole report before you copy
or share it. Preview at car sizes is here too, and Developer tools in debug builds.

## Sharing a layout

Share is behind More on a saved layout, on the phone. Before you add a shared layout you see a preview of it on this display,
with a line for every app that isn't installed. A missing maps or music app is replaced by the one you have; any other keeps
its window. The layout is sized for the displays here and gets the next free name. It never replaces a saved layout or what's
on screen.

## Units

One setting (Settings, Dashboard & rail): Automatic from the phone's region, Metric, US or UK. It covers speed, distance and
temperature on tiles, in automations and in what the assistant says. Speeds are whole numbers and everything else has at most
one decimal, in the locale's own digits and separators. A rule made in miles is read back in miles.

## A window whose app can't run

A layout keeps the window of an app that isn't installed when you switch to it, undo to it, restore it from a backup or open
it for a car. The window says why in one line and offers Install and Choose another. On the car display, Install continues on
the phone and the window says so. The layout is also kept while App windows is off, but its [setup page](#app-windows-first)
stands in front of Home.

## A layout for the phone and one for each car

The phone and every car have their own current layout, pins, rail position and Undo. Connecting and disconnecting changes
nothing on the phone. Saved layouts and the look are shared, but a car keeps its own day or night until you choose on the
phone again.

- **A car opens as you left it**, including unsaved changes. A layout chosen for it (Car display) comes first, once per
  session. A new car starts with the phone's layout, or with the starting layout if that's too tight.
- **Answer where you were asked.** A sheet, edit mode or notice belongs to the display it was opened on. The companion page
  edits the car's layout and says so on the phone. Only one display can edit the car's layout at a time.
- **The assistant changes the display Talk was opened on** and names it when there are two: "Layout changed on your car
  display." An automation keeps the display it was asked for on. If it names none, it runs on the car display.
- **A hand-written automation** has a display choice on every step about a layout, a window or the theme, once a car has been
  used: Automatic (the car display while there is one, else the phone), Car display or Phone. Its day or night and its
  "previous layout" are that display's alone. Music, routes and notices have no display choice. A rule that runs as the car
  connects waits for the car's layout to open; one that runs as the car leaves is about the phone.
- **An app in both layouts runs once**, on the car display while there is one. The phone's window says where it is. When one
  window closes, the app goes on in the other. An app that only the car's layout has closes when the session is over.
- **The number of windows depends on room.** Phones and usual car displays get four windows and four pins; a tablet or a large
  car display gets up to eight of each. The minimum sizes are the same everywhere. You can minimize any window but the last
  one shown, and get it back from Overview, the window menu or Apps.
- **Rail position** is in Settings for the phone and in Overview for a car: on the car display, or on the phone while you
  arrange it.
- **A layout must fit its own display.** The phone's isn't refused because of a car. If it gets too small for a car that
  connected before (listed under Settings, Dashboard & rail) or for a car preset, Home says so once and still makes the
  change.

## Apps and Overview

- **Apps** has Overview, App options, Talk when enabled and, locally, Settings beside or above the grid, pinned apps first. These actions stay put
  while the grid scrolls, unless that would crowd out the apps. The local grid offers search from 16 apps when parked or off
  trip. An underline marks a running app. Apps with the same name also show a package hint.
- **App options** followed by a tap on an app opens the same menu as holding the app. Cancel returns to ordinary launching.
- **Placement** uses the live dashboard on a local tablet when the windows and toolbar fit. Drag an app sideways to place it,
  or drop it on the rail to pin it. Vertical movement scrolls. Tapping offers the same windows, and a temporary window when
  available. Compact and projected displays use the layout map.
- **Back** goes up one level on this display, including through Recent apps and window options. Close ends the entire flow.
  Returning to Apps restores search and scroll position.
- **Overview** holds the layouts, with the current one marked, the open windows, the layouts to start from and Edit layout. On
  the car display, Save is one tap and names the layout after its windows ("Maps and Music", then "Maps and Music 2"); Rename
  there opens the car keyboard. The phone fills in that name for you to accept or change. Once a layout is saved,
  **Start a new layout** reveals the starters.
- **Never lose changes to a saved layout silently.** When the screen no longer matches the saved layout, Overview, the
  companion page and Settings offer Update layout and Discard changes. Saving as new needs an unused name. Minimizing a
  window doesn't count as a change, and tapping the current layout only goes to it.
- **Switching away** says whose changes weren't saved, with Undo beside it. This also applies on the car, and when a car's own
  layout opens on connecting. Update has its own Undo, which brings back the old saved copy. On the car display the sentence
  goes after ten seconds. Its Undo stays until the next change, with a way to hide it.
- A layout's picture is the solver's rectangles for this display with an icon per window. It never shows what an app or tile
  is displaying.

## The phone while a car display runs

Home on the phone becomes a page about the car, titled "Car display" until the car gives its name. In code it's the companion
(`CarCompanion`). It opens once per car session, when the car's picture appears. Phone dashboard leaves it and Back returns. A
simulated car never opens it by itself.

- The preview is the solver's rectangles at the car's own size and shape. It never shows content or says which app is in a
  window.
- Switch layouts here, or edit on the phone at the car's exact size. Editing is declined if the car has gone or its size has
  changed.
- Stop stays below the scrolling part. When a session ends normally, return to the phone dashboard. On failure, keep
  the reason and next action visible. Never put Connect where Stop was.

## Motion

Motion shows where something came from. You never have to wait for it.

| What | Time |
| --- | --- |
| A grip or control lighting up | 80 ms |
| Apps, out of Home and back | about 130 and 120 ms, on springs |
| A task sheet, Control Center | 220 ms, from its end of the rail |
| A sheet in another's place, a full page | 160 ms, 200 ms |
| Talk, opening, growing, shrinking | 180, 220, 140 ms |
| Windows changing place, to full, back | 240, 260, 220 ms |
| A settings page, in and back | 220, 180 ms |

- Movement settles without overshoot (`0.2, 0, 0, 1`). If interrupted, it starts again from what's on screen. Apps also
  keeps its speed when it turns round, on a critically damped spring.
- Everything has its final size and place from the first frame, so controls work at once and an app is resized once.
- Stop, a lost connection and content that may no longer be shown take effect in the same frame, with no fade.
- A divider drag transforms the live app surfaces without copying pixels. Crop only toward an outside edge: a separate Android
  surface can otherwise show through its neighbour. Zoom is bounded, so extreme splits and interior cells can still stretch
  during preview. Each hosted display resizes on release, not during the drag.
- Drag a hosted window's handle to swap or dock it. Tap for controls, or double-tap to expand and restore. The control row is
  also available from Edit layout. Don't forward input through a moving surface.
- Switching layouts moves every window that both layouts have to its new place, and the others come up in theirs. Overview
  closes at once, so you see the layout you chose arrive.
- Closing a sheet, Talk or Control Center removes it at once, with no movement out. Apps is the one exception, being tried
  before anything else gets it.
- **Apps** comes out of the Home end of the rail as a whole, small at first, and goes back into it the same way with its
  scrim. Its contents travel with it in their own proportions, on a tablet too, and fade into its surface only when they're
  too small to read. It's opaque at any size, so nothing under it can be read through it. Only the drawing moves: the
  controls are in their final place from the first frame, and what you see is within 1 % of that after 100 ms.
- What goes back is a picture. Apps itself is closed from the first frame, and the next tap goes to what's really there.
  Opening it again on the way turns it round.
- Apps goes back to the dashboard, to an app that opens, or under Talk or Control Center. It waits for Control Center to
  start showing, so the dashboard is never bare between the two. Another sheet in its place removes it at once. The scrim
  never gets lighter between two that have one. The rule above for Stop, a lost connection and content that may no longer
  be shown applies to the picture too, as it does to a locked display and one that goes away.
- A touch during a window movement ends it and goes nowhere else.
- Sheets, Talk, windows, Control Center, banners and Settings stay still only when Android animations are off. Driving state
  doesn't change motion ([motion policy](../DECISIONS.md#driving-state)).
- The budget is one frame: 16.7 ms at 60 Hz, 33.3 ms for a 30 fps car picture. We haven't measured whether real apps in windows
  keep to it while they move.

## Words

Write interface text the way you'd say it to someone in the car.

- Keep it short. Use one sentence where one will do. On the car picture, aim for eight words or fewer.
- Lead with what matters to the reader: "Needs Android 11 or later.", not "Android keeps this from version 11 on."
- Sentence case, contractions, active voice. No em dashes or semicolons, and few colons.
- Don't say "Autobahn" in the interface unless the sentence is about the app itself.
- No implementation words: pane, screen document, link, provisioning, companion, identity, capability, endpoint, session, head
  unit, gate. No status codes or exception text outside Health and the Details rows.
- An error says what happened and the one thing to do next. Say it once, in one place.
- Keep what matters for privacy, security, cost, permissions and safety. Put it where the decision is made, in plain words,
  with the detail one tap away.

### Vocabulary

| Say | Not |
| --- | --- |
| window | pane |
| layout | screen, screen document, arrangement |
| app | application |
| car display | car picture, car screen (as a place to draw) |
| certificate | projection identity |
| connection | link |
| setup | provisioning |
| App windows | (keep the name) the feature that runs apps in windows |
| helper | companion (only where the App windows process must be named) |
| assistant | provider, model (except on the assistant's own setup page) |
| phone | handset. Say "this device" on the first-launch choice, and "phone" on a tablet only where the code can't tell |

### Examples

| Before | After |
| --- | --- |
| This car did not say what it is. | Unknown vehicle |
| Forget what was learned | Reset detection |
| Tap the pane to swap with | Choose another window |
| Nothing is listening while it is off: the microphone is not used and nothing is sent. | Your microphone is off. |
| Connected, and nothing is wrong: the car is showing its own screen… | Connected. Waiting for your car to switch back. |
| This build has not been tried on a real car or head unit… | Experimental. Not yet verified in real vehicles. |

Internal names in code, tests, logs and developer pages can stay as they are.

## Design checks

[Launcher behavior](../DECISIONS.md#14-launcher) and [predictive Back](../DECISIONS.md#15-predictive-back) are still open.

**To check with people, on a parked display**

- Do people find the divider grips and window handles, and can they reach them from the driver's seat?
- Does arranging work with TalkBack and with a keyboard alone?
- Do real apps keep running and stay sharp enough through a divider drag, a swap and full screen? `S28_SpatialWindowTest`
  covers dragging and handles with test windows and has no recorded run.
- Frame times and the 100 ms touch target, on the tablet and on a car.
