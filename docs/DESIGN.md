<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Design

How Autobahn looks, behaves and words things, and what to follow when you add a screen or a sentence. For exact values, read
the code: `app/.../theme/AutobahnTheme.kt`, `ThemeResolver.kt` and `ui/Common.kt`.

## The idea: apps, and an edge that says little

Autobahn is a desktop for a car screen. It should look like part of the car.

- **The apps are the interface.** They fill the display and stand still. Autobahn itself is one narrow **edge** with six places that
  never move, and a line between windows.
- **The edge is quiet.** It has the tone of the field behind the windows, icons, and words only for what no icon can say: the time, the
  street, the song, who is on the line. The only filled things on it are an open microphone and Undo.
- **Windows** are flat panels on the field, 8 dp apart, with round corners. No borders, shadows, title bars or handles.
- **One signal colour** (the accent) marks what's chosen in settings and where the knob is. Text is never the accent. Warnings are amber.
- **Three tones** (field, surface, raised) separate the layers. No gradients, glass, glows or badges.

| Place | Holds | Never holds |
| --- | --- | --- |
| Windows | Apps, ours among them | Setup notes, buttons of the shell |
| The edge | Time and new notifications, next turn, what plays, last set, Talk, Apps | A seventh place |
| The time → notifications | Notifications, what is wrong with the connection, Exit | Settings, switches |
| Apps → sets and apps | Every set and every app | Notifications, developer tools |
| A panel along the top | What comes by itself: a call, a question about the route, a timer or reminder that is due, with both answers | Anything that can wait |
| Settings, on the phone | Defaults, timers, reminders and lists, saved layouts, permissions, integrations, the report | A copy of what the windows show, a page for one row, a row that repeats another |

- **No action is gesture-only.** Every drag or hold has a button, a press on a line or a key that does the same.
- **One step at a time.** Back undoes one level, and what lies on top goes first: Talk before the apps under it. Escape on a keyboard does the same, but never leaves Autobahn. A tap that closes a page doesn't reach what's under it.
- **Each display has its own sets, open pages and Back history.** Both displays share one assistant.

## Tokens

| Token | Value | Use |
| --- | --- | --- |
| Spacing | 4, 8, 12, 16, 24, 32 dp (`Dash.space1` to `8`) | Nothing in between |
| Corners | 16 dp windows and pages out of the edge, 14 dp rows and buttons, 20 dp sheets | No other radius |
| Touch target | 56 dp on phone and tablet pages (`Dash.TARGET`), 76 dp on the dashboard and in the car picture (`Dash.CAR_TARGET`) | Everything that can be pressed |
| A place on the edge | Up to 96 dp along it, its full thickness across | The six places |
| Reading column | 640 dp (`Dash.pageWidth`) | Pages centre their content at this width |
| Scrim | black at 55 % | Behind a sheet. Pages out of the edge have none |

Type is the system font on one scale (`DashTypography`): 56/44 light and 36 regular for numerals, 28/24/22 medium for titles, 18 and 16
regular for text, and 14 for captions on pages only. On the dashboard and in the car picture, nothing is smaller than 16 and the thing you
glance at is at least 22, except on the edge.

**Text size** (Settings, Display) multiplies Android's own font size, up to 200 % for both together. It applies to everything on Home and in
the car picture, and icons on the edge and among the apps grow with it, up to half as large again, as far as the words beside them keep their room. Settings pages follow Android's size alone. Above 130 %, a name goes under its icon or takes a second line. Don't drop or cut
off a label to make text larger.

Colours are a `Palette` (`ThemeResolver`): day, night and high contrast. The accent is one green, darker by day, that reaches 4.5:1 as text on windows, pages and raised rows. `control` (the
edge of a field or of a switch that is off) is 3:1 everywhere. Material components read the same palette.

Icons are our own drawings on a 24 dp grid with 2 dp round strokes (`res/drawable/ic_*.xml`). No emoji or text glyphs as icons. An icon without
words has a description, and a sheet or page says its title when it opens (`paneTitle`), but not Talk, because the opening microphone would pick it
up.

## Components (`ui/Common.kt`)

- `ListRow`: icon, title, one line of detail and something at the end. The whole row is the target. Use it for every list; don't invent a card.
- `PrimaryButton`: one per screen or sheet. `SecondaryButton`: everything else. `IconAction`: icon only.
- Talk's cards (`ui/TalkCards.kt` in `:assistant-android`): rows, facts and texts, for every tool.
- `EdgePage`: what comes out of the edge over the windows beside it.
- A button on a raised row or panel has the surface's tone (`onCard`). In its own it can't be told from the row.
- `SheetFrame`: a question over the dashboard, as tall as its content. It never covers the edge.
- `Page`, `PlainPage`, `SectionTitle`, `Body`, `StatusRow`. An empty list says so in a `Body` line.
- **Settings pages** are made of the rows in `settings/SettingsRows.kt` and `SettingsParts.kt`, and the assistant's own of the same ones in `:assistant-android`. Rows that belong together are one
  group. A row with a button at its side is pressed anywhere. A button never has a row of its own if it can stand beside its field or among the rows. What needs a sentence more has it in small under the group.
- `LocalDashSurface` says whether you're drawing for the `PHONE` or the `CAR`. Components size themselves from it.

Design the car display for a glance: large targets, few words. It never shows a settings page, and nothing is typed into Autobahn there, because
Android's keyboard can't appear on it. Never show "parked" when the state is unknown. Driving restricts nothing
([policy](../DECISIONS.md#driving-state)).

## Windows and lines

A set holds up to four windows on a car or a phone and more on a large display. There is no edit mode.

- **A line between two windows** can be dragged, thrown, caught on its way and turned round. It rests at a few places: narrow, even, wide. Pushed
  past the narrow one, the window beside it goes into the edge, and the line at the edge brings it back. Nothing is closed by a line.
- **A press on a line** shows a drawing of every place it can rest, with words. That is also the knob's way.
- **While you drag** the apps keep their size and only their windows move. Each app gets its new size once, when the line rests, behind a picture of
  itself.
- **One gesture is one step for Undo**, and a cancelled one changes nothing. Resizing and going to another set offer no Undo, because doing it again
  the other way is as quick.
- **An app you ask for by name, or open to see something in it,** gets a window at least as large as a small phone, or a set of its own. A tap puts it
  beside the others, because then you see where it goes.
- The rules are in `:core` (`arrange/Arranger`). Take limits from there, never from numbers of the screen's own.

## The edge

The first three places only show when they have something to say.

| Place | Shows | A press | Pulled out |
| --- | --- | --- | --- |
| Time | The time, under it the app with something new | Notifications and Exit | The app with the message, as a window |
| Turn | Distance and street of a running route | Goes to the map, wherever it is | The map |
| Playing | The cover with play or pause, and the title. A call instead while there is one | Play or pause. To a call | The player |
| Last set | The apps of the set before this one | Goes there. Again comes back | |
| Talk | A microphone, or dots while it works or a question waits | Talk | What was said |
| Apps | A grid, or a cross while it is open | Sets and apps | |

- **A short line beside a place** means it can be pulled out into a window. Things without a line are plain buttons.
- **What can be seen isn't said twice.** A turn or a song isn't on the edge while its app is on screen.
- **Undo** takes the first empty one of the first three places, for five seconds, and for eight when the knob was used.
- **In the car, Last set is Back**, because a car's touchscreen has no other. This is [still to be tried in a car](../DECISIONS.md#14-back-in-the-car).
- **Swiping along the edge** goes from set to set.
- **Trouble with the connection** is a sign under the time. The words are with the notifications.
- The edge is on the driver's side, or at the foot of a tall display, until you choose left or right in Settings, Display.

The side edge is 96 dp wide and the one at the foot 76 dp. While an app runs in a window, the window area starts 112 dp (side) or 88 dp (foot) from the
display's edge, because the Amazon Music compatibility profile was measured in that area (`LayoutSolver`).

## The knob, the pad and a keyboard

You can reach everything on the car display without touching it. Turning moves, tilting moves in a direction, pressing presses.

- **A ring** marks the focus (`keyboardPress`, `focusRing`). Touching the screen hides it, so nothing stays lit under a finger.
- **Something always has the focus** once you use the knob. The first turn only shows where it is. A page takes the focus when it opens and gives it back
  when it goes.
- **Each button is one stop.** The finger's press and the knob's are one control (`touchPress` beside `keyboardPress`).
- **Holding the knob is holding a finger.** On an app it takes the app up: turn through the sets, press one to put it there, Back puts it back.
- **An app in a window** gets the knob when you press its window (a thick ring, and one line that says so). Back comes out. Apps that draw their own
  controls without Android's focus can't be operated this way.
- **Things that open by themselves** can't be answered by a key that is already on its way: the next one only lights a control.
- **Long text** has a stop every few lines, so that the knob scrolls through it.

On the phone, a keyboard uses the same ring.

## Notifications and Exit

The time opens a page out of the edge: the notifications, and at the bottom **Exit**, which ends the car display. Exit is there for as long as there is a
connection, also one that is only being made, and is never disabled. What is wrong gets one line above the notifications. There is no pop-up for it.

## Talk

Talk is **as big as what it says**, and the apps stay in sight around it. It stands beside its key at the edge.

- **No parts that say nothing**: no title, no row for an icon, no button that does what the key at the edge does. In the car there is no microphone on the card
  and no cross.
- **On the phone one row is at its foot**: a text field with the microphone in it.
- **It gets wider before it scrolls**: 384 dp, and up to 640 for a long text and in large letters. It is never higher than the windows, or than 70 % of an
  upright phone (90 % in large letters).
- **The answers to a question are right under it** and never scroll away. The words of a message come before how it is sent.
- **It grows calmly.** Its width follows the words that are heard in steps.

## Home with nothing open

The Apps page stays out for as long as nothing is open, with nothing to close and no **New set**. The first window takes its place. On an upright display it is an
ordinary grid that scrolls up and down. On a display on its side it is one run that goes sideways from the sets. On the phone one
line under the apps leads to what was never set up: the car, until there is a certificate or the line is put away, and then the assistant. Never two.

## App windows first, and setup

The [required setup](../DECISIONS.md#app-windows) fills the phone before Home: the live connection state and one button for the next Shizuku
step, with a line above it on the access it gives. Everything else waits behind **What is this?** and **Use a computer instead**. After an update or a restart of the phone, say that this is why
it stopped, and open the computer's steps if there's no Shizuku. Keep Stop accessible, and point anyone at the car display to the phone.

Then Home opens, without a question. That production cars will probably refuse a certificate made on the phone stands beside the button that makes it. In Settings, Setup has a
row for each thing that is still missing: its name, what it is for in two lines at the most, and a button at its side. A row goes once its thing is there. Below them is only App windows, whose page can end it.

- Apart from App windows, something that's just off isn't a problem. Use amber only for what you turned on and Android or a restart is holding back.
- What nothing would use yet has no row: those of the assistant come once it is on, the car's once there is a certificate.
- Ask once for notifications. The sentence in the row with the button names all that the yes covers, in plain words, wherever it is asked for.
- The assistant is one screen in three steps: the service, where to make its key, and one button that saves, tests and turns it on. Write it for somebody who has never
  heard of a key. The next step after that is a first question, not another setting.
- **Show what can be said, don't explain it.** In the car only as many sentences as fit without scrolling.
- **In the car the phone is away.** Nothing there may wait for it, and no button there opens anything on it. If something is missing, say it once, with where to allow it
  later. If something can wait, say "later".

## When something fails

Losing the App windows helper brings back its [setup page](#app-windows-first-and-setup). No other failure may block input or the edge. Background work carries on with its next
step, and Home says once that something failed.

After two failed starts in a row, Home opens in **Safe start**: a window that says what happened, that your saved layouts and settings are safe, and how to go back. It leaves
out app windows, the assistant and automations. It lasts until you choose Start normally or update Autobahn.

Settings → About → **Report a problem** is one text with the phone, the cars that were tried, the connections, recorded problems and why Autobahn closed before. The person reads it, writes what happened, changes what
they like and shares it. No page lists these things.

**A window whose app can't run** says why in one line. A layout keeps the window of an app that isn't installed, with Install and Close. An app that asks for a permission first, or
doesn't let itself be shown, is offered on the phone, with Try again. On the car display there is only Close, or Try again and Close. An app that asks later goes on behind the question,
under a bar with Back and, on the phone, Open on phone.

## Sets for the phone and for each car

The phone and every car have their own sets, edge position and Undo. Connecting and disconnecting changes nothing on the phone. Saved layouts, the theme and the
text size are the same everywhere. **Follow system** goes by the phone's day and night, and in a car by the car's.

- **A car opens as you left it.** A new car starts with those of the phone's sets that have room on its display.
- **Answer where you were asked.** A page or notice belongs to the display it was opened on.
- **The assistant changes the display Talk was opened on**, and no other. An automation runs on the car's display while one is connected, else on the phone's.
- **An app is live on one display at a time**, on the car's while there is one. The phone's window says where it is.
- **A layout must fit its own display,** and no other.

While a car display runs, Home on the phone becomes a page about the car (`CarCompanion`): how the connection is, Stop, Settings and the phone's own dashboard. The phone is away in the car, so nothing is arranged there. Stop
stays below the scrolling part. Never put Connect where Stop was.

**The Car page** has the connection first, then the certificate, one row per car and the recent connections. What only helps when something is wrong with a car is folded under **Troubleshooting** at the end of its row.

**Units** are one setting: Automatic from the phone's region, Metric, US or UK. Speeds are whole numbers and everything else has at most one decimal. A rule made in miles is read back
in miles.

## Sets and apps

A **set** is windows that stand together. Sets keep themselves: leaving one is all it takes to have it saved.

- **Apps** opens the set view: the sets in the order they have on the strip, and beside them all apps, those used last first.
- **A press on a set** goes there. A press on an app goes to it wherever it is, or opens it beside what is on screen. After **New set** it opens alone.
- **Hold an app and drag it** onto a set's picture: the place under the finger is where it goes, and words say what that does. Hold a set to move it.
- **An app is one app**, whichever sets it is in. Closing an app closes it in all sets. Closing a set closes no app.
- **Pictures of sets** are what their apps looked like last, in memory only. An app that protects its screen has none, and there are none where the phone's lock stops the apps. The
  phone's go 5 s after another app covers Autobahn, too, because from there it can't tell when the phone is locked.
- **What goes on out of sight:** the apps of the last set, what the edge brings back, and whatever guides or plays. The others sleep and wake behind their last picture.
- **A saved layout** is a set with a name. What you change after opening it leaves the saved one as it is.

## Motion

Motion shows where something came from. You never have to wait for it. Everything that a hand moves is on a critically damped spring (`render/Glide`, 180 to 420 ms): it keeps the speed
the hand gave it, never overshoots, and can be caught and turned round at any moment. Nothing loops or decorates.

- **What is under the finger is under the finger.** Let go, it goes where the throw would have taken it.
- **Everything has its final size and place from the first frame**, so controls work at once and an app is resized once. Only the drawing moves.
- **A late frame never makes anything jump.** What takes long to compose holds a movement up for that frame (`Glides`).
- **An app is never seen being resized.** A window shows the last picture of its app until the app itself is there.
- **A page that comes out of the edge** goes back into it.
- **Exit, a lost connection and content that may no longer be shown** take effect in the same frame, with no movement.
- A separate Android surface lies behind each app's window. Crop it with the window (`AppPaneController.crop`), or it shows through its neighbour's.
- Movement stops only when Android animations are off. Driving state doesn't change it.
- The budget is one frame: 16.7 ms at 60 Hz, 33.3 ms for a 30 fps car picture. We haven't measured whether real apps in windows keep to it while they move.

## Words

Write interface text the way you'd say it to someone in the car.

- Keep it short. Use one sentence where one will do. On the car picture, aim for eight words or fewer.
- Lead with what matters to the reader: "Needs Android 11 or later.", not "Android keeps this from version 11 on."
- Sentence case, contractions, active voice. No em dashes or semicolons, and few colons.
- Don't say "Autobahn" in the interface unless the sentence is about the app itself.
- No implementation words: pane, screen document, link, provisioning, companion, identity, capability, endpoint, session, head unit, gate. No status codes or exception text outside
  the report and the Details rows.
- An error says what happened and the one thing to do next. Say it once, in one place.
- Keep what matters for privacy, security, cost, permissions and safety. Put it where the decision is made, in plain words, with the detail one tap away.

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

For example, not "Nothing is listening while it is off: the microphone is not used and nothing is sent.", but "Your microphone is off." Internal names in code, tests, logs and developer pages can stay as
they are.

## To check with people, on a parked display

[Back in the car](../DECISIONS.md#14-back-in-the-car) and [predictive Back](../DECISIONS.md#15-predictive-back) are still open.

- Do people find the lines, and that things can be pulled out of the edge?
- Is Back in the car needed as often as it is in reach?
- Does everything work with TalkBack and with a keyboard alone?
- Do real apps keep running and stay sharp enough through a dragged line, a pull and a set going by?
- Frame times and touch targets, on the tablet and on a car.
