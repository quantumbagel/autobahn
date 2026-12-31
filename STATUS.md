<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Status

What works, how we know, and what nobody has seen yet. Last updated 2026-12-31.

**In short:** Autobahn has run on one tablet and on an emulator, both with a simulated car. **We have no record of it on a phone or in a car. One person has spoken to it**, on the tablet, about 27 requests in two short sittings. Everything below comes from
[what has been tested](docs/TESTED.md), which has the numbers and links to the runs.

[What the assistant does](#what-the-assistant-does) · [Everything else](#everything-else) · [Release blockers](#release-blockers) · [Known defects](#known-defects-and-gaps) · [Acceptance tests](#acceptance-tests)

## How to read the tables

- **Automated:** tests on a computer. The AI model, the apps, the microphone and the car are stand-ins, so they show that Autobahn does the right thing with an answer, not that a real model gives it.
- **Emulator:** Android 17 on a computer, with a simulated car. Where it says so, Android 13 to 16 too.
- **Tablet:** a Samsung Galaxy Tab S11 with Android 17, real apps, a real AI model (mostly `claude-sonnet-5-6`), a simulated car and a **synthetic voice**.

## What the assistant does

| You can say | Automated | Tried for real | Not seen yet |
| --- | --- | --- | --- |
| **Apps and windows.** "Open Maps", "Put Music next to Maps", "Go to the last set" | Yes | Tablet, by voice, once or twice each: an app beside another, the last set, what's open. Closing everything asked first, and a "no thanks" was heard | Closing everything with a yes. Saved layouts by voice |
| **Inside an app.** "Open a series and play season 2, episode 2" | Yes | Tablet: one media app, 7 of the last 8, after 5.5 to 7.2 s. A page in Chrome, 4 of 4. A named playlist, 2 of 4. [Emulator](docs/evidence/assistant/emulator-api37-20261230-google/README.md), YouTube and Chrome: a named video mostly after 5 to 10 s, "the second one", a search, a page | Other apps. An app that ended in a set that isn't on the screen |
| **Games** and apps that draw their own buttons | Yes | Only with a drawn game on a computer: three live models did 7 to 9 of 9 | Any real game. Whether taps land where the picture shows them |
| **Music.** "Play some jazz", "Next song", "What's playing?" | Yes | Tablet: pause and play with Amazon Music. Resuming it, 2 of 3 | Playing a song by its name in a real app. Other players |
| **Places.** "Find a gas station near me" | Yes | Tablet, by voice: all 8 searches found the right kind of place. Opening hours were rare. The position was made up | A real position. Driving |
| **Routes.** "Take me home", "How long until we arrive?", "Avoid tolls" | Yes | Tablet, Google Maps: starting one worked 6 of 7 times. The miss, with no map open in the car, was fixed since. "Stop navigation" ended it, 2 of 2 | Next turn and arrival, stops, tolls, other map apps |
| **Messages and calls.** "Read my messages", "Text Sam that I'm outside", "Call Sam" | Yes | [Emulator](docs/evidence/assistant/emulator-api37-20261230-people/README.md), with Android's own phone app and a real model, once or twice each: reading, replying, texting, calling, answering, declining, hanging up, calling back. Also with the phone locked. The words were handed over, not heard | A real phone and its messages app. Whether a microphone hears "answer" while it rings. WhatsApp and the like |
| **Timers, reminders, lists.** "Set a timer for ten minutes" | Yes | Emulator: the pages, the cards and the panel of a ringing timer were looked at. Two reminders rang to the second with the screen off, [one after an update, one after a restart](docs/evidence/app/emulator-api37-20261231-release/README.md) | On a phone or in a car. Nobody has heard one |
| **Calendar.** "What's next today?", "Am I free at three?", "Who's coming to my next meeting?" | Yes | Emulator, with a made-up calendar and a real model, once or twice each: what's next, free or not, adding, moving, deleting, the way to an event's address. Notes and guests only on a computer, with two real models | A real account that syncs, invitations, their notes and guests, repeating events, several calendars |
| **Weather.** "Will it rain tonight?" | Yes, with canned answers | **Nothing** | Real forecasts and warnings in the app |
| **News, games, pages.** "Who won the game last night?", "Read me the second one" | Yes | A computer, with real sites and real models, searching with Claude, SearXNG and Tavily. Tablet: made-up results only | The cards with real results on a screen. Search at Anthropic's own address, and with OpenRouter |
| **Your car.** "How much fuel is left?" | Yes, with a simulated car | **Nothing** | All of it |
| **The phone and Autobahn.** "Louder", "Use dark mode", "Why did the car disconnect?" | Yes | **Nothing** | All of it |
| **Automations.** "Open Music whenever I park" | Yes, whole simulated drives | Emulator: a simulated drive | Real driving. Asking for one with a real model in the app |
| **Memory.** "Remember that I like jazz" | Yes | **Nothing** | All of it |

**Hearing and speaking**

- On the tablet, its own recognizer got 57 of 60 synthetic sentences word for word. The first sound of an answer to a plain question came about 1.5 s after the last word, later when an app had to be used.
- That recognizer doesn't hear a lone "no". "No thanks" and "cancel" work.
- One person, with the tablet's own microphone: about 27 requests in a quiet room. The words were right but for a few names.
- Never tried: road noise, a phone's microphone, a car's microphone and speakers.

**Its screens.** The settings, the setup, Talk and the cards were looked at on the emulator, also in large letters, on a phone on its side and on a simulated car. **Nobody has seen them on a phone or in a car**
([what is missing](docs/TESTED.md)).

**AI models.** The setup suggests `claude-sonnet-5-6` first for Claude, because it made the fewest mistakes ([numbers](docs/TESTED.md)). Tried with real requests: `claude-sonnet-5-6`, `claude-haiku-5-5` and `gpt-6-luna` (through a proxy, not at their makers' own address) and `gemini-3.5-flash-lite`. Not tried: `gemini-helium`, OpenRouter, a server of your own.

## Everything else

| What | Automated | Emulator | Tablet | Not seen yet |
| --- | --- | --- | --- | --- |
| Install, first start, App windows setup | | [Yes, the release build](docs/evidence/app/emulator-api37-20261231-release/README.md), from a computer | With Shizuku, already allowed | A phone |
| Update and restart: everything is still there | Partly | [Yes, the release build](docs/evidence/app/emulator-api37-20261231-release/README.md) | | A phone |
| Apps in windows, sets, lines | Partly | Yes | Amazon Music, Moonfin, Google Maps, Clock, Calculator | Many other apps ([list](docs/COMPATIBILITY.md)) |
| Layouts | Yes | Yes, before the present look | | |
| Moving to a new phone | The list of files | | | Android copying them |
| Car picture, touch, sound, knob | Yes, except the knob | Simulated car | Simulated car, 1080p at 30 and 60 fps | **A real car**, over a cable or wireless |
| A car that is allowed while the phone is locked | The rules | Yes, real PIN, on 17 | | A phone. Android 13 to 16. [Apps stop there](#known-defects-and-gaps) |
| Park detection | Yes | Simulated drive | | A real car's signals |

Android 13 to 16 have run on emulators only: installing, two apps side by side, touch and typing, sets, a restart, Talk with a stand-in, a reminder, a simulated car ([record](docs/evidence/app/emulator-api31-36-20261231/README.md)).

## Release blockers

0.1.0 is a beta. Before it goes out, 2 and 5 have to be done. The others stay open in it, and the people who install it are told.

1. **Projection identity:** a production car needs a certificate and key it accepts, and we don't have a pair we can ship.
   The self-signed certificate the app can make only suits receivers that accept it, and none has been tried.
2. **Hardware:** no phone or car has been tested, and none of the [acceptance tests](#acceptance-tests) has passed.
   [Device checks](docs/DEVICE_CHECKS.md) has an hour with a tablet and an hour with a car to begin with.
3. **Questions inside apps:** in the beta the assistant presses buttons it doesn't know without asking. It asks about those that say they send, call, buy, delete or change an account.
   The careful mode is built but [turned off](DECISIONS.md#assistant), and has to come back for the release.
4. **App stores:** we don't know whether they'd accept accessibility control or a companion started through developer
   tools. Autobahn can't be used without the companion because an ordinary app can't have third-party windows
   ([why](docs/COMPATIBILITY.md)).
5. **Security contact:** reports go [privately to GitHub](SECURITY.md). That can only be switched on once the repository is public.
6. **Free services:** [ask](assistant-android/README.md#ports-supplied-by-the-app-and-the-rest) Open-Meteo, OpenFreeMap, Nominatim and Private.coffee before many people use the weather and the places without a key.

## Known defects and gaps

- **The assistant sometimes says that it saved or set something, and it didn't.** With Claude Sonnet that was 4 of about 600 tries on a computer: once a home address, three times a setting. If it matters, ask what is saved, such as
  "What places have I saved?", "What's on my shopping list?" or "Which map app do you use?" If it isn't there, say it again.
- **Apps in the car stop when the phone locks.** Letting them go on got the phone [stuck behind its lock screen](docs/evidence/windows/emulator-api37-20261230-lock-release/README.md#with-the-switch-on-the-lock-screen-got-stuck), so it isn't offered. While the car shows Autobahn it doesn't lock itself, with a cable or without. It does when its screen is turned off by hand.
- **The accessibility service** can be on but not connected after an update of Autobahn. With App windows on, Autobahn repairs it by itself. Otherwise it says to turn it off and on.
- **Android's screen can restart when a window opens,** through a fault in its compositor that app windows can meet. Seen once, on 13, in about 900 openings on emulators with 13 to 16, and not known from 17 ([record](docs/evidence/app/emulator-api31-36-20261231/README.md#open-androids-compositor)). App windows then have to be started again.
- `CredentialVault` seals keys without associated data, so someone with write access to the app's private files could swap
  them. Fixing it needs a format change and a migration.
- `D_TwoPaneTest`: a tap just as the neighboring window closed was lost in 4 of 13 runs. Cause unknown.
- `S12`: the first tap was not forwarded in 1 of 8 runs. `R_EnduranceTest` (wide) once counted 15 of 30 taps, then passed
  twice alone. Neither is explained.
- After the first "Stop navigation" on the tablet, Talk went on listening for 33 s, once. Cause unknown.
- Opening a saved layout with the network off hasn't been tested. What was on the screen came back after a restart without one.

## Acceptance tests

A release has to pass these on real devices. Use fixtures for repeatability, report live results separately, and never
hardcode the examples. On an emulator the release build did what the first two ask for without a car ([record](docs/evidence/app/emulator-api37-20261231-release/README.md)).

| Scenario | Must happen |
| --- | --- |
| Clean install | App windows setup comes first and cannot be skipped. Once the companion is connected, Home opens offline with no account. The same APK connects over USB with a certificate the car accepts and no hidden setup, and survives ten reconnects per device pair, one after a reboot and turning App windows on again |
| App windows lost | End the companion, turn it off, update and reboot, locally and with a car display. Setup returns on the phone, the car display says to finish there, Stop works, nothing starts the companion in the background or after Turn off, the setup page starts it again once Shizuku is ready, and the layout is unchanged once it is back |
| Real windows | Parked: Clock beside Amazon Music; switch focus, resize, swap, return Home. Both apps are real, keep their state and get the right keyboard input |
| Combined task | "Put Clock next to Amazon Music and search for Twenty One Pilots without playing anything." Placement and results are right; playback stays paused |
| Conversation | "Why do leaves turn red?" "Find two botanical gardens in Columbus, Ohio, open Saturday." "Which closes later?" "Put that one beside my trip." Sources, date, selection and placement are right; repeat with a tap changing the selection |
| Personalization | "Make the trip smaller. Save this as Weekend." The same by touch; survives an offline reboot, another display size, Undo and a missing app |
| Automation | "Open Moonfin whenever I park." It is on at once, the answer says what it does, and "undo that" takes it back. Across Drive, a stop at a light, a sensor gap, Park and repeated Park, it fires once |
| Recovery | Interrupt the assistant, revoke a permission, kill a provider, unplug during startup, deliver a late result. No stuck microphone, wrong window, repeated action or dead edge |
| Endurance | 100 rounds of open, resize, swap, close and restore, compact and wide. Track leaks, memory, frame pacing and failures |
