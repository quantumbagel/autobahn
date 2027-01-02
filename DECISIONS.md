<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Why it's built this way

These are the choices that shape Autobahn, with the reason for each. If you want to change one, open an issue and tell
us what we missed. At the end are the [questions we haven't settled](#open-questions). Decisions about things that are
gone live in the Git history.

[Product](#product) · [App windows](#app-windows) · [Windows and sets](#windows-and-sets) · [Code](#code) ·
[Transport](#transport) · [Projection](#projection) · [Driving state](#driving-state) · [Automations](#automations) ·
[Assistant](#assistant) · [Privacy and releases](#privacy-and-releases) · [Open questions](#open-questions)

## Product

Phone, tablet and car get the same app, with the same windows and assistant. You don't need AI or a car to use it.

Anyone can build and test Autobahn without an account, private code or a car, because a simulated car comes with the
source. We don't copy other projects' protocol code, and we write down where each number comes from.

If a good app does it already, Autobahn hands it over. Timers and alarms go to your clock app, reminders to your
calendar, and searches for places to your map app. Then we don't build and maintain the same thing twice. Our own
search for places, for example, often had no opening hours. But we can't always tell what the other app did, so then
the assistant only says that it asked.

We keep the settings few, and each has one place. There's one theme and one text size for phone and car, and no second
switch for something that Android already asks about.

### The phone companion

Opening Autobahn to connect a car shouldn't start the apps you last used on your phone. After App windows is ready,
the app icon opens the companion by default. You can start in the dashboard instead, which is useful on a mounted
device. Choosing Autobahn as Android Home is a separate choice.

The phone and car keep the same app picker. Apps has a car button for the companion and a separate Settings button on the phone. Arrange windows
on the dashboard itself. The preview uses the saved layout and icons so it doesn't run apps or show their private
contents. A personal name or photo changes only how you recognise the car on this phone.

### The look

Autobahn looked like every other Android app, because it used Android's font and Google's ready-made buttons. Now it has a
font, buttons and a sign of its own. The font is Overpass, which comes from the lettering of road signs and reads well from
a distance. It's the one font we bundle, about 110 KB. The sign is the road line, and [Design](docs/DESIGN.md#the-road-line)
says where it belongs.

The assistant's and App windows' pages can't see `:app`, so they have small copies of the same parts. Change them together.

## App windows

You can't use Autobahn without App windows. We want real apps that keep running and take your input, and Android
doesn't let an ordinary app host those, so there's a helper, and Home waits until it's connected. A shortcut or a
picture of an app isn't the same.

You allow Autobahn in Shizuku or start the helper from a computer. With Shizuku running and permission already
granted, either display can start the helper when it shows setup. Asking for another tap there made it hard to
start a drive with the phone in a pocket. The helper never starts at boot or in the background, and doesn't use
root. Turn off stays off.

Android 13 is the minimum. The shell user can't make trusted displays on Android 12, so every app failed there. An app
that won't install is better than one that installs and can't do anything.

The helper doesn't simply trust Autobahn. It checks who calls and decides by itself what it opens. It grants no
permissions and runs no commands for anybody. It can reconnect a service you allowed after an update.
It can temporarily turn off Bluetooth media audio to avoid sending the same sound twice. [The
details](docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off).

## Windows and sets

Each window gets one entrance. A tap starts at the icon you pressed. A pull continues from your
finger. Android can animate an app again inside the window, so we ask it to skip that step on launch.
When a suspended app returns, a few frames may still be changing size. We keep its preview briefly,
with a time limit so a moving game or video can come back too.

The apps are the interface. Autobahn adds a narrow edge with six places and lines between windows. Every window is an
app, so there are no widgets or background pictures. That's calmer in a car and less code.

Sets save themselves. Apps that stand together are a set, and leaving it is enough to keep it. We had saved layouts
too, but that was a second idea for the same thing.

An app can be in several sets and runs once. When closing it would affect more than one set, we
show the choice between removing it here and closing it everywhere on this display. **Open** takes
you to an existing window. The **+** beside its row adds it to the current set.
A visit to another set keeps the time remaining to undo a close or removal.

Drag the whole preview into Apps to remove the set and leave its apps open. If there's just one window in
the only set, the same drag closes that app. The drop target names the action before you let go. Passing
another set along the way doesn't save a reorder, so one Undo puts everything back.

The gap between two previews belongs to neither set. Dropping an app there starts a set in that
spot. **New set** offers the same gaps so you can choose a position without dragging.

Closing the set view while you hold an app over a preview gives you more room to place it.
The set under your finger fills the screen. We save the destination and the placement together
when you let go, so cancelling leaves both sets alone.

Android's app category gives us a starting point. Only games pause by default. You can change the
rule for a whole category or make an exception for one app, even when Android didn't classify it.
Checking whether a video was playing when its window opened missed playback that started later.
Closing a player still asks it to pause. A general media key could stop the wrong player.

A split tells you what belongs to a set. Two identical splits used to behave differently depending on
how you opened the apps. Now a tap, a pull, a notification link and a voice request all open the same
kind of window. You can switch sets and return without losing one. If there's no room, a new app gets
a set of its own. An explicit request to put it in a particular full set leaves that set unchanged.

Push Music away and it's out of this set. Its playback and its window in another set can carry on.
We remember the sizes in case you put the same windows together again. Full screen is still reversible
because the split behind it hasn't changed.

With no windows, Apps is the dashboard. Pulling the player or a turn from the edge still works there.
Notifications and Talk are panels over the windows. Listening to a message or replying leaves the set alone.

Windows are arranged where they stand. We had a page with a drawing for every size, which covered a window and still
couldn't put one under another. Dragging a line sets the sizes, so there's no list of them either.

Every gesture has a button or a key that does the same, because a car may have only a knob.

Phone and car have their own sets and Undo. A car opens the way you left it, and connecting one changes nothing on the
phone. A new car can start with the visible windows if they fit. We never substitute a hidden set.
You can move the buttons on either display from the phone while the car is connected.

People learn where to reach for an app or a button. Pins come first, then the other apps in name order.
Undo has a space of its own. The player and next turn stay available even when their apps are on screen,
since the person may be browsing a playlist or searching the map.

If an app can't be shown, its window says why. We don't add a message somewhere else that repeats it.

One switch covers notifications. Android can grant music access separately, so we show that choice
when it's in use. Muting an app’s messages leaves calls and directions alone. We keep the exact
player or conversation with a pending action. When it disappears we stop, even if another looks similar.

## Code

Each feature has one owner, and the modules with the rules don't know Android, so their tests run anywhere. Every
change to windows goes through one path, and phone and car share one renderer. See [how the code fits
together](docs/ARCHITECTURE.md).

There's no plugin system. A new assistant tool is a class and a line that registers it. MCP servers are
[planned](ROADMAP.md) for everything that isn't ours.

Apart from App windows, Home waits for nothing. Your windows load without a network, an AI provider, notification
access or a certificate.

R8 shrinks the release but keeps the names. That took the app from 37 MB to 9. Shorter names would save another 0.7
MB, but then nobody could read a crash report.

## Transport

The car protocol is written in Kotlin, with Android's own TLS and a small protobuf reader. We had Rust code from an
earlier project, but it was never published, so nobody else could have built Autobahn. We'd only go native if that
code were public, licensed for us, pinned and reproducible, and did nothing but turn bytes into events.

## Projection

You have to bring the certificate that cars check. We won't extract, share or ship one that belongs to somebody else.
You can create your own for receivers that accept any.

The stored key works while the phone is locked, since a car session has to start with the phone in your pocket.
Somebody who can run code inside Autobahn could use the key, though not copy it out of Android's keystore.

Wireless never starts by itself. You choose the car and approve the network. If you plug in a cable while wireless is
running, Autobahn asks before it switches.

A car that asks for a newer protocol than we know gets the newest we do, and can say no itself. We used to refuse it
before it could.

A connection that showed no picture counts as failed, even if you stopped it or the car just hung up. A first try in a
car is hard to repeat, so the report has the details of each one.

Your apps' sound goes to the car with the picture, and App windows' helper catches it. An app of our own would have to ask
before every drive, and music apps can refuse it. Our Honda Accord pauses a player that it also hears of over Bluetooth,
so music leaves the car's Bluetooth meanwhile. Calls stay there.

Music goes on quietly while you talk to the assistant, and the answer is laid over it. That's what people know from other
cars, though the assistant may understand a little less.

A car with its own place for the song, the next turn or a call gets them. We only tell it what Autobahn's own picture
would show. Turns come from your map app's notification, so a turn we can't read has no arrow.

The picture starts when the car asks for it, and pauses while the car shows something else. There's no time limit for
that, because a car may show its camera or radio for as long as it likes.

The phone's screen stays on while a car shows Autobahn. Otherwise it would lock, and your apps in the car would stop.
The price is a phone that's unlocked for the whole drive. You can turn it off in Settings → Display.

## Driving state

Autobahn never blocks something because you're driving. That goes for apps, video, typing, settings and the assistant.
The driver is responsible for using it safely and legally. Don't add a check for it.

Unknown is not Park. Autobahn works out whether you're parked so that automations can use it. It needs fresh evidence
from the car, and a lost connection, an old report or zero speed isn't enough. Evidence against Park counts from any
source. [The full rule](vehicle/README.md#the-park-rule).

## Automations

Automations are simple on purpose: one trigger, a few conditions that all have to be true, and a few things to do.
Everybody can read back what one does. They run on the phone, without AI, at most once a minute.

Save approves what you just edited. A new automation starts enabled. Editing a paused automation
keeps it paused. A later edit or a replacement rule invalidates the old draft and its Undo.
Pausing a rule cancels work still waiting for a player or a map window.

If you ask the assistant for one, it's on right away too. You've just said what you want. It tells you what the
automation does, and "undo that" deletes it. If you didn't ask for it, or you chose to be asked, nothing is saved before
your yes.

When one has run, a line on that display says why and what it did. Undo is there for windows and for music that it
started. We can't take back a route or a pause, so those have none.

"Whenever I park" needs real driving first, then Park for a moment. A stop at a light or a gap in the signal doesn't
trigger it. If something it needs to know is unknown, the automation doesn't run.

Automations outlive versions. If yours has a part that this version doesn't know, we don't guess: it's listed by name,
doesn't run, and stays in the file for a version that knows it.

If Autobahn crashes in the middle of a run, it skips the rest. We'd rather miss an action than do it twice.

## Assistant

The assistant is off by default, and you choose the provider. We don't bundle a key, and we don't switch your provider
or model without asking.

The provider gets text and never sound. Android's speech recognition hears you and its speech engine answers. We had
three ways of listening, which meant three sets of bugs.

We assume that your phone is in your pocket while you're in the car. Nothing you press on the car display opens
something on the phone or waits for it. If a permission is missing, the assistant says so once, and you allow it later
in Settings → Setup.

The microphone opens when you press Talk, and once more for your answer if the assistant asked you something aloud. It
closes after 8 seconds of silence, and after four questions in a row it waits for a press, so a radio can't keep a
conversation going.

### When it asks

By default, the assistant asks before sending, calling, deleting, changing your calendar or taking
control of an app. **When to ask** also applies to direct requests, including starting or ending a route
and resuming an automation. A recognized payment button always needs approval. A picture alone can't
tell us what a tap will do, so you tap those buttons yourself.

A music request can use a player once. It doesn't grant permission to tap, type or share the app's screen.
Control and screen sharing are separate choices. Earlier versions could save both grants for an ordinary
request. We ask again after an upgrade because we don't know which of those grants you chose.

Someone else's words can't give orders. After reading a page or a message, the assistant asks before
doing things you didn't request or searching for private text. This check compares words and can miss
things. Even with questions off, automatic sends need the right person, the full message and a completed
spoken warning. A tap in the app ends the current attempt. An interrupted warning waits for a yes.

Anyone in the car can speak to Talk. A conversation belongs to the display where it started.
Opening Talk on another display clears the previous conversation and cancels any unanswered question.

What decides who may see or do something isn't changed by voice. Permissions, keys, private data and **When to ask**
can only be changed by hand on the phone.

### What the provider gets

Private data may go to the provider, and you decide which. An assistant that can't see your messages or calendar isn't
much use. Each kind has a switch. If you turn one off, the phone answers by itself, and the provider only learns that
it did.

We don't censor what goes there. A message goes out with the login code that's in it, and an app's screen with what's
on it. You choose the kinds of data, and we tell you that they go out as they are. We may add some protection later.

The provider never gets your coordinates. Autobahn looks up your position when you ask for the weather or save the
place you're at.

### What it says and does

Emergency numbers are yours to dial. Android doesn't let other apps call them. The assistant says so right away, and
opens the dialer if you can see it.

It checks before it says "done". If it can't see the result, it says so. After a refusal, our code says what happened,
because a model might claim something else.

The model plans the way through an app. Our code presses the buttons, and checks each one right before. It never
repeats a press that could order or send twice.

It remembers ways through an app that worked, so that the next time is quicker. Only words from a fixed list can be in
them, never yours.

Every tool is described in every request while there are at most 50. Providers cache that list, and choosing tools by
keywords did no better in our tests. Shorter descriptions made models worse at tasks they could do before.

The first request goes out before you're quite done. That saves about a second. If you go on talking, the early answer
is thrown away, but the provider has had those words.

Web searches use the key you already have, if it's from Anthropic or OpenRouter. They return the words of the pages,
so our code can check a score before it puts it on a card. OpenAI's search doesn't, and Google's terms don't fit.
SearXNG and Tavily are there for everyone else.

Weather comes from Open-Meteo and warnings from the US National Weather Service, because neither needs a key.
Elsewhere the assistant says that it has no official warnings and searches the web.

## Privacy and releases

There's no account, no ads, no analytics and no backup. You can make a set or an automation again in a minute. Android
may copy a few harmless files to a new phone, but never keys, permissions or approvals.

You send the problem report yourself. You read all of it first. It names your phone and car, because without them it
wouldn't help anybody.

We ship the numbers of the car protocol as they are. Some of them go back to tables taken out of Google's Desktop Head
Unit, whose terms forbid that. We copied no code, and other open projects publish the same numbers, but that clears
nothing, and no lawyer has looked at it. Without them there'd be no wireless connection. [Which ones, and the way
out](link/PROVENANCE.md#open-items).

A simulated car proves nothing about real ones. We always say where something was tested.

## Open questions

Here's what the code does today where we aren't sure yet. Comments in the code use these numbers, so they never
change. When you settle one, write down the answer and the reason.

### 1. Movement timeout

If a car reports Park once and then no speed or driving status for 10 seconds, we stop trusting it. You can change
that per car, from 3 seconds to 10 minutes. Longer risks believing an old Park, and shorter loses Park in cars that
say little. Is 10 seconds right?

### 2. Gear reports

The built-in setting for the 2023 Honda Accord comes from notes of an earlier project. Somebody has to [record a
drive](docs/DEVICE_CHECKS.md#gear-reports) to confirm it.

### 3. Phone settings

Settled: driving doesn't restrict the settings on the phone. See [Driving state](#driving-state).

### 4. Locked phones

Settled, with CarPlay as the model. The first time a car connects, the phone asks whether it may be used while the
phone is locked. With a yes, the assistant, messages and calls work there right away. With a no, you unlock the phone
once per connection. Until then the car shows nothing but "Unlock your phone", which is what protects a stolen phone
from a receiver that somebody brings along.

A car is recognized by its certificate, its name and its Bluetooth address, and all of them have to match. Lockdown, a
restart or a remote lock closes every car until you unlock the phone.

Your apps stop while the phone is locked. We've built a way to keep them running, but Android 17's lock screen
sometimes doesn't notice that a window's display is gone. On an emulator that happened for about 1 display in 480. It
can then put a second lock screen over the real one that no swipe opens, until you restart the phone. We won't risk
that. It could work if each window kept two displays and none went away during a drive.

### 5. Target policy

The helper refuses a list of system screens, such as Settings and permission dialogs. Should it allow only a short
list of apps instead?

### 6. Public displays

A window's display has to be public, or the keyboard won't open in it. Any app can then start something on it for a
moment before the helper removes it. We measured 131 ms on an emulator. Is there a better way?

### 7. Debug runs

Simulated drives don't run automations unless a developer turns that on. Should that stay the default?

### 8. Release approval

0.1.0 needs a phone and a car that it has worked with. Passing tests don't replace that.

### 9. Shizuku exposure

Another app that you've allowed in Shizuku could start our helper. It couldn't use it, because the helper only answers
Autobahn. Is that good enough?

### 10. Emulator coverage

Should we run Android 13 to 16 for every release, or only when App windows changes?

### 11. Launching other apps

Settled: opening an app doesn't require Park.

### 12. Slow receivers

We only keep Park while the car has sent something in the last 2 seconds. A slow one could jump between Park and
unknown. Is 2 seconds too strict?

### 13. Cooldowns and retention

An automation waits a minute before it runs again, also across a restart. For that we trust the phone's clock, so
setting the clock forward can shorten the wait. Should we count only the time the phone was on? We also have to decide
how long to keep the [record of past runs](vehicle/README.md) and files that couldn't be read.

### 14. Back in the car

Some apps have no Back button of their own. On the car we keep one in the place of Last set. The app icon shows
which window will get the press. A panel above it gets Back first, so we hide the app icon then. We still need
to see how easy that is to follow in a car.

### 15. Predictive Back

Should a page follow your finger while you swipe back? Today it closes when you let go.
