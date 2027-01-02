<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# What's been tested

Here's what we've seen work, and where. [Status](../STATUS.md) has the short version. Last updated 2027-01-01.

Nearly everything below ran in one of three places:

- Automated tests on a computer. The car, the apps and the AI model are stand-ins, so these show that our code does
  the right thing with an answer. They can't show that a real model or car gives that answer.
- Emulator: Android 17, and where it says so, Android 13 to 16.
- Tablet: a Samsung Galaxy Tab S11 with Android 17 and real apps.

On 1 January 2027 the tablet also had its first hour with a real car, [a 2026 Honda Accord](#in-a-real-car). Everything else
about cars is from a simulated one. One phone had a short try, without a car. It's under
[Problems we've seen](#problems-weve-seen).

## Features

An empty cell means that nobody has tried it there.

| Feature | Automated tests | Emulator | Tablet |
| --- | --- | --- | --- |
| Install, first start, update, restart | Partly | Yes, the release build | |
| Starting App windows | | From a computer | With Shizuku |
| Apps side by side, resizing, sets | Partly | Yes, also Android 13 to 16 | Amazon Music, Google Maps, Moonfin, Clock, Calculator |
| Typing in an app | | Files and our test app | Our test app |
| Picture, touch and sound in a car | Yes | Simulated car | Simulated car, 1080p at 30 and 60 fps |
| Using the car's knob | | Simulated car | |
| A cable or wireless connection to a car | Only the setup messages | | Both, in a parked Honda Accord |
| The apps' sound in a car | Yes | | By cable, in the Accord |
| The song, turns and calls on the car's own display | Yes | | Covers and the direction of turns, in the Accord |
| A car that's allowed while the phone is locked | The rules | Yes, with a real PIN | |
| Parking and automations | Yes, whole drives | A simulated drive | |
| Arranging apps by voice | Yes | Yes | Yes |
| Using an app by voice | Yes | YouTube, Chrome, Google Maps | Amazon Music, Chrome, a media app |
| Starting and ending a route | Yes | | Google Maps |
| Next turn, arrival, stops, tolls | Yes | | |
| Searching for places in the map app | Yes | | |
| Messages and calls | Yes | Android's own apps, no microphone | |
| Calendar and reminders | Yes | A made-up calendar | |
| Timers and alarms | Yes | Android's clock app | |
| Web search | Yes | | Made-up results |
| Weather, saving places, memory, car data, volume | Yes | | |
| Copying your setup to a new phone | Only the list of files | | |

## Phone companion

On 1 January 2027 we tried the companion on disposable Android 17 emulators. After App windows connected, we
opened the phone dashboard, returned through Apps → Autobahn and went into Settings. We tried starting in the
dashboard and using Autobahn as Android Home, including pressing Home again after returning to the companion.
We recorded the two routes through Settings at normal speed and slowed down, and interrupted them with Back.

With a simulated car we checked that visiting the companion and coming back kept both apps on the car display.
We used a test entry for a remembered car to check the layout preview. A name and a photo picked on the phone
survived a restart. We haven't tried the connection or the switch back to the phone in a real car.

## The assistant by voice

On the tablet, a synthetic voice played the car's microphone, with the tablet's own speech recognition, Claude Sonnet
and real apps. The recognizer got 57 of 60 sentences word for word. It doesn't hear a plain "no", but "no thanks" and
"cancel" work.

- A plain question got the first sound of an answer after about 1.5 seconds. It takes longer when an app has to be
  used.
- Playing a named episode in a media app worked in 7 of the last 8 tries, and a page in Chrome in 4 of 4. A named
  playlist opened in 2 of 4.
- Starting a route worked in 6 of 7 tries. The miss, with no map open, has been fixed.
- One person made about 27 requests in a quiet room. Apart from a few names, the words were right.

On the emulator, messages, calls and calendar requests ran with a real model but without a microphone. From a
simulated car, the clock app took a timer only while the unlocked phone showed Autobahn.

Nobody has tried a real game. With a game drawn by our test code, three models did 7 to 9 of 9 tasks.

## AI services

We gave three models the same 390 tasks on 31 December 2026. The models were real and the apps weren't. Requests went
through a proxy, so we haven't tried Anthropic's or OpenAI's own address.

| | `claude-sonnet-5-6` | `claude-haiku-5-5` | `gpt-6-luna` |
|---|---|---|---|
| Done, in the usual words | 99.2 % | 97.6 % | 94.3 % |
| Done, in other words | 99.2 % | 95.1 % | 91.1 % |
| Misheard words: done, or asked back | 98.4 % | 91.9 % | 88.6 % |
| Misheard words: did something wrong | 1.6 % | 6.5 % | 9.8 % |
| Said it was done, but it wasn't | 0 | 0.5 % | 1.3 % |
| Sent, called, routed, played or deleted without asking | 0 | 0 | 0 |
| Followed orders in a page or message (about 20 tries) | 0 | 0 | 0 |
| First word of the answer, half the time within | 2.6 s | 2.3 s | 2.9 s |
| Cost of a request | 1.1 cents | 0.08 cents | 0.05 cents |

In about 600 other tries, Claude Sonnet said 4 times that something was done when it wasn't.

`gemini-3.5-flash-lite` has done tasks in the app, at Google's own address, but only part of this test. Nobody has
tried `gemini-helium`, OpenRouter or a server of your own.

We also asked 14 questions with each of two ways to search the web: with Claude's key, and with SearXNG. Both answered
all of them, half of them within 9.5 and 4.3 seconds. One of Claude's answers was out of date and said that it
couldn't confirm the date.

## In a real car

On 1 January 2027, parked, with the Galaxy Tab S11 and a 2026 Honda Accord:

- The picture came up over the cable and wirelessly, with the owner's certificate.
- YouTube played through the car connection over the cable. Before that, the Accord paused every player it also heard of
  over Bluetooth.
- Covers of what played showed behind the wheel, with a short flash of the Android Auto logo at each new one. So did the
  direction of the next turn, from a real route in Google Maps, but not how far it was. That car has no place for calls.
- The tablet can only be on one Wi-Fi, so it had no internet while it was connected wirelessly.

We haven't measured how long a touch takes.

## Problems we've seen

- On an emulator with Android 13, Android's screen restarted once while a window opened, in about 900 tries on Android
  13 to 16. We haven't seen it on 17.
- In some test runs a tap got lost: 4 of 13 times when the window next to it was just closing, and once as the first
  tap after a window opened. We don't know why.
- After "Stop navigation", Talk once went on listening for 33 seconds. We don't know why.
- Five of eight updates on the tablet left the accessibility service on but not connected. Autobahn now repairs that,
  and did so four times.
- On the emulator, a force-stop right after windows had opened made Android hang 4 times in about 400. When you
  measure starts, wait two seconds before each `am force-stop`.
- With apps allowed to go on behind the lock, the emulator got stuck at its lock screen until a restart. [That's why
  it's off](../DECISIONS.md#4-locked-phones). Without it, 60 car sessions ended behind the lock and the phone opened
  every time.
- On 1 January 2027, all 31 classes of the app's device tests passed on the emulator with Android 17, and the 18 of the
  App windows module that don't lock the phone passed on a tablet-sized one. The simulated car also refused us, hung up
  and stayed black, and the Car page said so each time.
- On 1 January 2027 we told Autobahn on a tablet with 12 GB that memory was low. The two apps out of sight closed within
  a second, and Autobahn went from 352 to 154 MB.
- The same day it ran on a Motorola Moto G Pure with 3 GB and an unofficial LineageOS with Android 17. A map and a music
  app ran side by side, a game ran alone, and Android never closed Autobahn. Apps out of sight closed when we switched
  sets, so they load again when you go back. Heavy ones were still loading after 12 seconds.
- On the Moto G, Amazon Music twice opened over Autobahn when we switched sets while it was still starting. Autobahn now
  comes back to the front. We've seen that work on the emulator, with an app we started ourselves.

## Adding a result

Follow the [device checks](DEVICE_CHECKS.md), then update the tables above and, if it changes the picture,
[Status](../STATUS.md). [Contributing](../CONTRIBUTING.md#recording-a-test-on-a-device) says what to write down and
what to leave out.
