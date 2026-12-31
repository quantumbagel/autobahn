<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Design

How Autobahn looks, behaves and words things, and what to follow when you add a screen or a sentence. For exact values, read
the code: `app/.../theme/AutobahnTheme.kt`, `ThemeResolver.kt` and `ui/Common.kt`.

[What has been tested](TESTED.md) is tracked in one place.

## The idea: apps, and an edge that says little

Autobahn is a desktop for a car screen. It should look like part of the car.

- **The apps are the interface.** They fill the display and stand still. Autobahn itself is one narrow **edge** with six places that
  never move, and a line between windows.
- **The edge is quiet.** It has the tone of the field behind the windows, icons, and words only for what no icon can say: the time, the
  street, the song, who is on the line. The only filled things on it are an open microphone and Undo.
- **Windows** are flat panels on the field, 8 dp apart, with round corners. No borders, shadows, title bars or handles.
- **One signal colour** (the accent) marks what's chosen in settings and where the knob is. Text is never the accent. Warnings are amber.
- **Three tones** (field, surface, raised) separate the layers. No gradients, glass, glows or badges. Icons are plain outlines. Only an app
  of our own stands on a square, as other apps' icons do.

## Where things belong

| Place | Holds | Never holds |
| --- | --- | --- |
| Windows | Apps, ours among them | Setup notes, buttons of the shell |
| The edge | Time and new notifications, next turn, what plays, last set, Talk, Apps | A seventh place |
| The time → notifications | Notifications, what is wrong with the connection, Exit | Settings, switches |
| Apps → sets and apps | Every set and every app | Notifications, developer tools |
| A panel along the top | What comes by itself: a call, a question about the route, a timer or reminder that is due, with both answers | Anything that can wait |
| Settings, on the phone | Defaults, timers, reminders and lists, saved layouts, permissions, integrations, backup, health | A copy of what the windows show |

- **No action is gesture-only.** Every drag or hold has a button, a press on a line or a key that does the same.
- **One step at a time.** Back undoes one level. A tap that closes a page doesn't reach what's under it.
- **Each display has its own sets, open pages and Back history.** Both displays share one assistant.

## Tokens

| Token | Value | Use |
| --- | --- | --- |
| Spacing | 4, 8, 12, 16, 24, 32 dp (`Dash.space1` to `8`) | Nothing in between |
| Corners | 16 dp windows and pages out of the edge, 14 dp rows and buttons, 20 dp sheets | No other radius |
| Touch target | 56 dp on phone and tablet pages (`Dash.TARGET`) | Rows, buttons, icon buttons |
| Touch target | 76 dp on the dashboard and in the car picture (`Dash.CAR_TARGET`) | Window controls, car sheets, Talk |
| A place on the edge | Up to 96 dp along it, its full thickness across | The six places |
| Reading column | 640 dp (`Dash.pageWidth`) | Pages centre their content at this width |
| Scrim | black at 55 % | Behind a sheet. Pages out of the edge have none |
| Motion | Springs of 180 to 420 ms | Never looping, never decorative. See [Motion](#motion) |

Type is the system font on one scale (`DashTypography`): 56/44 light and 36 regular for numerals, 28/24/22 medium for
titles, 18 and 16 regular for text, and 14 for captions on pages only. On the dashboard and in the car picture, nothing is
smaller than 16 and the thing you glance at is at least 22. The exception is the edge, where a street or a song is as large as fits
its place without breaking a word.

**Text size** (Settings, Appearance) multiplies Android's own font size, up to 200 % for both together (`TextScaling`). It
applies to everything on Home and in the car picture (our own windows, sets and apps, notifications, Talk, notices)
and to the previews in settings. Settings pages follow Android's size alone. Above 130 %, a name goes under its icon or
takes a second line, and a name in a fixed square is as large as still fits whole. Don't drop or cut off a label to make text larger.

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
- Talk's cards (`ui/TalkCards.kt` in `:assistant-android`): rows, facts and texts, for every tool. A new result picks one of them.
- `EdgePage`: what comes out of the edge over the windows beside it. The notifications are a page as high as the windows. Talk is a card, only as big as what it says
  ([Talk](#talk)).
- A button on a raised row or panel has the surface's tone (`onCard`). In its own it can't be told from the row.
- `SheetFrame`: a question over the dashboard, as tall as its content. It never covers the edge.
- `Page`, `PlainPage`, `SectionTitle`, `Body`, `StatusRow`. An empty list says so in a `Body` line.
- `LocalDashSurface` says whether you're drawing for the `PHONE` or the `CAR`. Components size themselves from it.

## Three situations

1. **Driving** (the car moves, or we can't tell). Follow the [driving policy](../DECISIONS.md#driving-state). Design the car display for a
   glance: large targets, few words. Never show "parked" when the state is unknown.
2. **Parked** (verified Park, or no car). The same controls.
3. **Phone configuration.** Anything with credentials, long text or more than one level of navigation. The car picture
   never shows a settings page; it says "Turn it on later, on your phone." Nothing is typed into Autobahn there, because Android's
   keyboard can't appear on the car display. You say a reply or pick a short one.

Both surfaces share the dashboard renderer. They differ in target sizes, text size, where a sheet sits and which actions are
offered.

## Windows and lines

A set holds up to four windows on a car or a phone and more on a large display. There is no edit mode: windows are arranged where they are.

- **A line between two windows** can be dragged, thrown, caught on its way and turned round. It rests at a few places: narrow, even, wide.
  Pushed past the narrow one, the window beside it goes into the edge, and the line at the edge brings it back. Nothing is closed by a line.
- **A press on a line** shows a drawing of every place it can rest, with words. That is also the knob's way.
- **Two hands can use two apps**, or one an app and the other a line.
- **While you drag** the apps keep their size and only their windows move. Each app gets its new size once, when the line rests, behind a
  picture of itself that stays exactly where it was.
- **One gesture is one step for Undo**, and a cancelled one changes nothing. Resizing and going to another set offer no Undo, because doing
  it again the other way is as quick.
- **An app you ask for by name, or open to see something in it,** gets a window at least as large as a small phone, upright or on its side. Where there
  isn't that much room beside the others, it gets a set of its own. A tap still puts it beside them, because then you see where it goes.
- The rules are in `:core` (`arrange/Arranger`). The hand, the drawings, the knob, the assistant and the pictures of sets all use them. Take
  limits from there, never from numbers of the screen's own.

## The edge

Six places in two groups. The first three only show when they have something to say. None of them ever moves.

| Place | Shows | A press | Pulled out |
| --- | --- | --- | --- |
| Time | The time, under it the app with something new | Notifications and Exit | The app with the message, as a window |
| Turn | Distance and street of a running route | Goes to the map, wherever it is | The map |
| Playing | The cover with play or pause, and the title. A call instead while there is one | Play or pause. To a call | The player |
| Last set | The apps of the set before this one | Goes there. Again comes back | |
| Talk | A microphone, or dots while it works or a question waits | Talk | What was said |
| Apps | A grid, or a cross while it is open | Sets and apps | |

- **A short line beside a place** means it can be pulled out into a window: as far as the window will be wide it comes beside what is there,
  much further it has the display to itself. Things without a line are plain buttons.
- **What can be seen isn't said twice.** A turn or a song isn't on the edge while its app is on screen.
- **Undo** takes the first empty one of the first three places, for five seconds after something opened, closed or changed place, and for
  eight when the knob was used.
- **In the car, Last set is Back**, because a car's touchscreen has no other. On a phone or tablet Android's own Back reaches the app. This
  is [still to be tried in a car](../DECISIONS.md#14-back-in-the-car).
- **Swiping along the edge** goes from set to set.
- **Trouble with the connection** is a sign under the time. The words are with the notifications.
- The edge is on the driver's side, or at the foot of a tall display, until you choose otherwise in Settings, Dashboard.

The side edge is 96 dp wide and the one at the foot 76 dp. While an app runs in a window, the window area starts 112 dp (side) or 88 dp
(foot) from the display's edge, because the Amazon Music compatibility profile was measured in that area (`LayoutSolver`).

## The knob, the pad and a keyboard

You can reach everything on the car display without touching it. Turning moves, tilting moves in a direction, pressing presses.

- **A ring** marks the focus (`keyboardPress`, `focusRing`), round on round buttons. The tone under it stays faint, so the words can be read. Touching the screen hides it, so nothing stays lit under a finger.
- **Something always has the focus** once you use the knob. The first turn only shows where it is. A page takes the focus when it opens and
  gives it back when it goes. In the set view it starts on the set you are in, and what it lands on scrolls into sight.
- **Each button is one stop.** The finger's press and the knob's are one control (`touchPress` beside `keyboardPress`).
- **Holding the knob is holding a finger.** On an app it takes the app up: turn through the sets, press one to put it there, Back puts it
  back. On a set it moves the set one place on.
- **An app in a window** gets the knob when you press its window (a thick ring, and one line that says so). Back comes out. Apps that draw
  their own controls without Android's focus can't be operated this way.
- **Things that open by themselves** (a call, a question about the route or from Talk) can't be answered by a key that is already on its
  way: the next one only lights a control.
- **Long text** has a stop every few lines, so that the knob scrolls through it.

On the phone, a keyboard uses the same ring. Touch a hosted app to send the keyboard to it.

## Notifications and Exit

The time opens a page out of the edge, over the window beside it: the notifications, and at the bottom **Exit**, which ends the car display.

- **Exit** is there for as long as there is a connection, also one that is only being made, and is never disabled.
- **What is wrong** gets one line above the notifications: with the connection, or what is held back on a warm phone (`loadLine`). There is
  no pop-up for either, and none for a notification.
- Day or night, the connection and everything else are in Settings on the phone.
- A page can be pushed back into the edge. A press beside it closes it.

## Talk

Talk is **as big as what it says**, and the apps stay in sight around it. It stands beside its key at the edge. An answer of four words is one line high.

- **No parts that say nothing**: no title, no row for an icon, no button that does what the key at the edge does. In the car there is no microphone on the card and no
  cross: the key is lit while it listens, and a touch beside the card or Back closes it.
- **On the phone one row is at its foot**: a text field with the microphone in it. "Listening", the words as they are heard and how to answer a question stand in that field.
- **It gets wider before it scrolls**: 384 dp, and up to 640 for a long text and in large letters. It is never higher than the windows, or than 70 % of an upright phone (90 % in
  large letters).
- **The answers to a question are right under it** and never scroll away. The words of a message come before how it is sent.
- **Rows that don't fit** are cut, so it is plain that there are more.
- **It grows calmly.** Its width follows the words that are heard in steps, and it doesn't go back into the edge while it works on what was just said.

## Home with nothing open

The Apps page stays out for as long as nothing is open: the same apps, in the same order, with the same gestures, on the phone and in the car. There is nothing to close and no
**New set**, because the first app starts one. On a phone where the assistant was never set up, one line under the apps leads there. The first window takes its place.

On an upright display the Apps page is an ordinary grid that scrolls up and down: as many equal columns as fit, rows only as high as an icon and its name, from the top. On a
display on its side, as in a car, it is one run that goes sideways from the sets. Above 130 % text size there are fewer columns, and a name is as large as fits whole.

## App windows first

The [required setup](../DECISIONS.md#app-windows) fills the phone before the first question or Home. Show the live connection
state and one button for the next Shizuku step, with a line above it on the access it gives. Everything else waits behind
**What is this?** and **Use a computer instead**, which has the command for this installation. When the helper may start
without a tap, show only that it's starting. Keep Stop accessible, and point anyone at the
car display to the phone. See [crash recovery](#when-something-fails).

## Setup

On first launch, choose where to use Autobahn, and configure the car if you chose one. Then Home opens with
[the apps to open](#home-with-nothing-open). The car step's main action is importing a certificate. Skipping it is always possible, and secondary. What a certificate is waits
behind **What is this?**, but that production cars will probably refuse one made on the phone stands beside the button that makes it.

In Settings, Setup lists items that need attention first, optional features next and completed steps behind a disclosure.
App windows has its own required page and stays reachable from Settings → Apps. Show the next step, not the whole guide.

- Apart from App windows, something that's just off isn't a problem. Use amber only for what you turned on and Android or a
  restart is holding back. That includes notifications when Autobahn should open with the power but isn't the home app.
- Group notifications, messages, calls and the next turn under one Android access request. Show their separate choices and
  explain that turning on messages also turns on notifications.
- Android's restricted settings get a step of their own, for installs that didn't come from a store.
- The assistant is one screen in three steps: the service, where to make its key, the key, and one button that saves, tests and turns it on. Write it for somebody who has never
  heard of a key. Model and address are under Advanced. The next step after that is a first question, not another setting.
- **Show what can be said, don't explain it.** Talk's empty page has a few whole sentences that fit the moment. In the car only as many as fit without scrolling.
- **In the car the phone is away.** Nothing there may wait for it. What Android has to allow is offered beforehand on the phone, on **Ready for the car**: at the end of the
  assistant's setup and of the car step, and in Settings → Assistant. If something is missing in the car, say it once, with where to allow it later. Don't ask on the phone.
  No button on the car display opens anything on the phone. A window there that can't show its app has Close, unless it only waits for the phone to be unlocked. If something can wait, say "later".

## When something fails

Losing the App windows helper brings back its [setup page](#app-windows-first). No other failure may block input or the edge.
Background work carries on with its next step, and Home says once that something failed.

After two failed starts in a row, Home opens in **Safe start**: a window that says what
happened, that your saved layouts and settings are safe, and how to go back. It leaves out app windows,
extensions, the assistant and automations, and doesn't wait for App windows. It lasts until you choose Start normally or
update Autobahn. Settings pages for the parts that are left out say so and don't open.

Settings → Health is where to look afterwards. It shows what's connected, what's held back for a warm phone or low
memory, recorded problems, and why Autobahn closed before, according to Android. You can read the whole report before you copy
or share it. Preview at car sizes is here too, and Developer tools in debug builds.

## Sharing a layout

Share is on a saved layout (Settings, Dashboard, Layouts), on the phone. Before you add a shared layout you see a preview of it on this display,
with a line for every app that isn't installed. A missing maps or music app is replaced by the one you have; any other keeps
its window. The layout is sized for the displays here and gets the next free name. It never replaces a saved layout or what's
on screen.

## Units

One setting (Settings, Dashboard): Automatic from the phone's region, Metric, US or UK. It covers speed, distance and
temperature in our own windows, in automations and in what the assistant says. Speeds are whole numbers and everything else has at most
one decimal, in the locale's own digits and separators. A rule made in miles is read back in miles.

## A window whose app can't run

A layout keeps the window of an app that isn't installed when you switch to it, undo to it, restore it from a backup or open
it for a car. The window says why in one line and offers Install and Close, on the car display only Close. The layout is also kept while App windows is off, but its [setup page](#app-windows-first)
stands in front of Home.

Many apps ask for a permission before they show anything. Those questions can't be answered in a window, so after a moment the window says so
and offers to open the app on the phone. Try again then starts it here. In the car it says that this can be allowed later on the phone, with Try again and Close.
The same goes for an app that doesn't let itself be shown in a window.

A notification leaves the list once its app has it. One that couldn't be opened stays, and the car display says so.

## Sets for the phone and for each car

The phone and every car have their own sets, edge position and Undo. Connecting and disconnecting changes nothing on the phone. Saved layouts
and the look are shared, but a car keeps its own day or night until you choose on the phone again.

- **A car opens as you left it.** A layout chosen for it (Car display) comes first, once per session. A new car starts with those of the
  phone's sets that have room on its display, and with nothing if none has.
- **Answer where you were asked.** A page or notice belongs to the display it was opened on. A question from Talk can wait and be answered
  on the other display, but it is still about the one it was asked on.
- **The assistant changes the display Talk was opened on**, and no other. It says which when there are two: "Spotify is open beside Maps on
  your car display." An automation keeps the display it was asked for on. If it names none, it runs on the car display.
- **A hand-written automation** has a display choice on every step about a layout, a window or the theme, once a car has been used: Automatic
  (the car display while there is one, else the phone), Car display or Phone. Music, routes and notices have no display choice. A rule that
  runs as the car connects waits for the car's sets to open; one that runs as the car leaves is about the phone.
- **An app is live on one display at a time**, on the car's while there is one. The phone's window says where it is.
- **A layout must fit its own display.** The phone's isn't refused because of a car. If it gets too small for a car that connected before
  (listed under Settings, Dashboard) or for a car preset, Home says so once and still makes the change.

## Sets and apps

A **set** is windows that stand together. Sets keep themselves: leaving one is all it takes to have it saved.

- **Apps** opens the set view: the sets in the order they have on the strip, and beside them all apps, those used last first. They are one
  long run, so a swipe takes the sets out of sight. **Sets** and **Apps** at the top go back and forth. **Open** lists what is open, and
  where.
- **A press on a set** goes there. A press on an app goes to it wherever it is, or opens it beside what is on screen. After **New set** it
  opens alone, in a set of its own.
- **Hold an app and drag it** onto a set's picture: the place under the finger is where it goes, and words say what that does. On the icons
  beside a set it goes where there is room, on New set into a new one. Hold a set to move it.
- **An app is one app**, whichever sets it is in. A set only remembers where it stands. Closing an app closes it in all sets. Closing a set
  closes no app.
- **Pictures of sets** are what their apps looked like last. They're in memory only, an app that protects its screen has none, and there are
  none where the phone's lock stops the apps. The phone's go 5 s after another app covers Autobahn, too: from there it can't tell when the phone is
  locked. Windows show their app's icon then until the app is back.
- **What goes on out of sight:** the apps of the last set, what the edge brings back, and whatever guides or plays. The others sleep like any
  app in the background and wake behind their last picture.
- **A saved layout** is a set with a name (Settings, Dashboard, Layouts). It opens as a set, and what you change there leaves the saved one as
  it is.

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

Everything that a hand moves is on a critically damped spring (`render/Glide`): it keeps the speed the hand gave it, never overshoots, and
can be caught and turned round at any moment.

- **What is under the finger is under the finger.** A line, a set, a window pulled out of the edge and a page follow it without delay. Let
  go, they go where the throw would have taken them.
- **Everything has its final size and place from the first frame**, so controls work at once and an app is resized once. Only the drawing
  moves.
- **A late frame never makes anything jump.** What takes long to compose holds a movement up for that frame (`Glides`).
- **An app is never seen being resized.** It gets its new size behind a picture that stays where it was, also when it comes back from sleep.
  A window shows the last picture of its app until the app itself is there.
- **A page that comes out of the edge** goes back into it. A window that is put away goes into the edge, too.
- **Exit, a lost connection and content that may no longer be shown** take effect in the same frame, with no movement.
- A separate Android surface lies behind each app's window. Crop it with the window (`AppPaneController.crop`), or it shows through its
  neighbour's.
- Movement stops only when Android animations are off. Driving state doesn't change it ([motion policy](../DECISIONS.md#driving-state)).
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
| set | workspace, desktop, screen |
| layout (only a saved one) | screen, screen document, arrangement |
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

[Back in the car](../DECISIONS.md#14-back-in-the-car) and [predictive Back](../DECISIONS.md#15-predictive-back) are still open.

**To check with people, on a parked display**

- Do people find the lines, and that things can be pulled out of the edge?
- Is Back in the car needed as often as it is in reach?
- Does everything work with TalkBack and with a keyboard alone?
- Do real apps keep running and stay sharp enough through a dragged line, a pull and a set going by?
- Frame times and touch targets, on the tablet and on a car.
