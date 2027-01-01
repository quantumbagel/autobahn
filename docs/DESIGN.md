<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Design

Read this before you add a screen or a sentence. It has the idea, the parts to build from and the rules that aren't
obvious from the code. Exact values are in `AutobahnTheme.kt` and `ThemeResolver.kt`, and the parts are in `ui/Common.kt`,
`ui/Controls.kt`, `ui/RoadLine.kt` and `settings/SettingsRows.kt`.

## The idea

Autobahn should feel like part of the car. The apps fill the display and stand still. What we add is one narrow edge
with six places that never move, and a line between windows.

Everything of ours stays quiet: white paper on a grey field, no shadows, title bars or gradients. Settings look like
Home, with groups of rows where Home has windows. Amber is for warnings and red only for what deletes.

There's one green, the one in the logo. Each screen has at most one button in it: the next thing to do. Small marks and
the knob's ring use a darker green by day, because the bright one can't be read on white.

## The phone companion

Show the saved car, its connection and the next action. The preview uses the apps' icons in their actual places.
A photo can take its place. The connection text is enough on its own. Keep **Open on this phone** easy to reach,
and keep Stop in view during a connection. The dashboard's app grid already has an Autobahn icon for getting back.

## The road line

The road line is our own sign. Dashes are what's still ahead, and green is what's done. Use it only where things are
joined or follow each other:

- your phone and your car, on the Car page and at the top of Settings. If a connection fails, what worked stays green and
  a cross stands where it stopped, until the next try
- the steps of a setup, and how much of Setup is done
- what starts an automation, and what it does. When one runs, the line turns green once the result is really there
- the words Talk has heard so far
- your phone and the person on a call: dashes while it rings, and whole once you've answered. We can't see when
  somebody picks up a call you placed, so that line stays dashed
- the place for the next app, in the picture of a set that has only one

It moves when something has really happened, and never to pass the time. Don't use it as decoration. A short solid piece
marks the tab you're on and the apps that are open.

| Where | What belongs there | What doesn't |
| --- | --- | --- |
| Windows | Apps | Hints or buttons of ours |
| The edge | Time, next turn, what's playing, last set, Talk, Apps | A seventh place |
| Behind the time | Notifications, trouble with the connection, Exit | Settings |
| Behind Apps | Every set and every app | Notifications |
| A panel at the top | A call, or a question that can't wait | Everything that can |
| A line at the foot | What an automation just did, for eight seconds | What you did yourself |
| Settings, on the phone | Defaults, permissions, the report | A page for one row, or a row that repeats another |

## Rules that hold everywhere

- Every drag or hold has a button, a press on a line or a key that does the same.
- A cross takes something away from where you see it. Only under Apps → Open does it close the app.
- Back goes one step at a time, and what's on top goes first.
- A page or message belongs on the display where you asked for it.
- In the car the phone is away. Nothing there opens something on the phone, waits for it or shows a settings page. If
  something is missing, say once where to allow it later.
- Nothing is typed into Autobahn in the car, because Android's keyboard can't open there.
- Driving doesn't restrict anything. Never show "parked" when we don't know.
- Don't say what can already be seen. If the map is open, the turn isn't on the edge.

## Sizes, type and colors

| What | Value |
| --- | --- |
| Spacing | 4, 8, 12, 16, 24 or 32 dp (`Dash.space1` to `space8`) |
| Corners | Windows 16 dp, rows and buttons 14 dp, sheets 20 dp |
| Touch targets | At least 56 dp on phone pages (`Dash.TARGET`), 76 dp on the dashboard and in the car (`Dash.CAR_TARGET`) |
| Width of a page | 640 dp at most |

Use the styles in `DashTypography`. In the car and on the dashboard, text is at least 16 sp, and what you read at a
glance at least 22. The edge is the exception. **Text size** in Settings comes on top of Android's, up to 200 %
together. When text gets larger, let it wrap or move it under its icon, and don't cut it off.

Take colors from the `Palette` (day, night and high contrast). Text needs a contrast of 4.5:1 and the outline of a
control 3:1. Text is never in the accent color.

Icons are our own, drawn on a 24 dp grid with 2 dp round strokes. Don't use emoji. An icon without words needs a
description.

## Parts

Build a page from these, and it will fit in:

- `Page` or `PlainPage` for the frame, `SectionTitle` and `Body` for text. An empty list says that it's empty.
- `ListRow` for lists. The whole row can be pressed.
- `SettingsGroup` with `SettingRow`, `SwitchRow`, `ChoiceRow` or `FoldRow` for settings. Put an explanation in small
  text under the group.
- `PrimaryButton` for the one main thing on a screen, `SecondaryButton` for everything else, `IconAction` for an icon
  alone.
- `SheetFrame` for a question over the dashboard. It's as tall as its content and never covers the edge.
- `EdgePage` for something that comes out of the edge. It's a card as large as its content, beside the place that opened
  it, and it scrolls once it gets too tall.
- `ui/TalkCards.kt` in `:assistant-android` for what a tool shows in Talk.

`LocalDashSurface` tells you whether you're drawing for the phone or the car, and the parts choose their size by it.

## Windows and sets

A line between two windows rests at a few places: narrow, even or wide. Push it further, and the window goes into the
edge. While you drag, the apps keep their size. They get the new one once the line rests, so an app is resized once.
One gesture is one step of Undo.

A press on a line doesn't open a page. The windows stay where they are, a little dimmed, and each shows its app's icon
with a cross beside it. Take a window anywhere and drop it on a side of another one, on its middle to swap, or on the
edge to put it away. The others make room as you go, so you see what you'll get. Another press on a line moves it to its
next size. A press beside the handles or Back ends it. With the knob, press a handle, turn through the places, and press
again.

Two things look alike and aren't:

- **Put away** means into the edge. The app stays in its set: its icon there is faint, a sliver looks out at the side,
  and it comes back to the place and size it had. The last window can't go.
- **Taken out** means out of the set, by the cross on its window in the set view or by dragging its icon away. The app
  rests under Apps → Open, and a set goes with its last app.

A set holds up to four windows, more on a large display. Sets save themselves. Phone and car have their own, and an
app runs on one display at a time. The apps of the last set keep running out of sight, as does whatever guides or
plays. The others sleep and wake behind their last picture. When memory is short, and always on a phone with 3 GB, only
the apps in sight and what guides or plays keep running (`panes/KeptApps.kt`).

The rules for all this are in `arrange/Arranger` in `:core`. Take limits from there.

## Talk

Talk is as big as what it says, and you can see your apps around it. It has no title and no button that repeats the
one on the edge. It gets wider before it scrolls. The answers to a question stay right under it and never scroll away.

On the edge, three dots mean that it's working. A speech bubble with a question mark means that it waits for your
answer.

Show what people can say, and don't explain it. In the car, show only as many examples as fit.

## The knob and the keyboard

You have to be able to reach everything in the car without touching it. A ring marks where you are, and it hides when
you touch the screen. A page takes the focus when it opens and gives it back when it closes. Each button is one stop,
so use `touchPress` and `keyboardPress` on the same element. Long text needs a stop every few lines so it scrolls.

If something opens by itself, a key that was already on its way mustn't answer it. The first press only shows the
ring. The line about an automation doesn't take the focus at all. The knob gets to its button right after the edge, and
the line stays longer while you use the knob.

## Motion

Motion shows where something came from, and you never have to wait for it. What you move with your hand uses the
spring in `render/Glide`: it keeps your speed, doesn't overshoot, and you can catch it at any time. Nothing loops or
decorates.

Give everything its final size and place in the first frame, and move only the drawing. An app's picture is a separate
Android surface behind the window, so crop it together with the window (`AppPaneController.crop`). Exit, a lost
connection, and content that may no longer be shown disappear at once. If Android's animations are off, nothing moves.

## Setup

Until App windows runs, its page fills the phone: three stops on the road line, with one button for the next one, and
only what's left after a restart. A stop turns green once it's really done. If the helper doesn't start, the reason and
**Report a problem** are right there.

After that, Settings → Setup has one row for each thing that's missing and would be used. It says what it's for in two
lines at most, with the button beside it, and it disappears when it's done. Ask for a permission in one place only.
Nobody needs a car to finish, and the assistant counts once it has worked.

Something that's off isn't a problem. Use amber only for something that the person turned on and Android is holding
back.

## When something fails

Say what happened and the one thing to do next, once, in the place where it happened. A window whose app can't run
says why in one line.

A failure never blocks input or the edge. The others carry on. If Autobahn closes twice in a row while starting, it
opens in **Safe start** without app windows, the assistant and automations, until the person chooses **Start
normally** or updates.

Technical details go into **Report a problem** and nowhere else.

## Words

Write the way you'd say it to somebody in the car. One sentence if you can, and eight words or fewer on the car
display. Use sentence case and contractions, and leave out semicolons and em dashes. Say what matters to the reader
first: "Needs Android 13 or later."

Don't say "Autobahn" unless the sentence is about the app. Keep words from the code out of the app:

| Say | Don't say |
| --- | --- |
| window | pane |
| set | workspace, desktop |
| car display | head unit, car picture |
| certificate | projection identity |
| connection | link, session |
| helper | companion |
| assistant | provider or model, except where you set it up |

Be exact where it's about privacy, money, permissions or safety. Say it where the person decides, and keep the details
one tap away.
