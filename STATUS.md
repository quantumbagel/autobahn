<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Status

Autobahn is pre-alpha. We've tried it on a Samsung Galaxy Tab S11 with Android 17, including an hour in
a parked Honda Accord. We've also tried it briefly on a phone and on emulators with Android 13 to 17.
[What's been tested](docs/TESTED.md) has the details and numbers.

## What works

On the tablet, with real apps:

- Amazon Music, Google Maps and Moonfin open side by side, and you can resize them.
- The assistant understood a synthetic voice, and one person in a quiet room. It opened and arranged apps, paused and
  resumed music, started and ended a route, and played an episode in a media app.
- The picture for a simulated car ran at 1080p with 60 frames a second.
- Installing a signed update over an earlier build kept Shizuku access and App windows started again.

Only on an emulator so far:

- Installing, updating and restarting the release build. Everything was still there afterwards.
- Messages, calls and the calendar by voice, with Android's own apps and made-up people.
- Timers and alarms, handed to Android's clock app, and reminders in the calendar.
- Automations during a simulated drive.
- Using a car you've allowed while the phone is locked.

## What nobody has tried

- More than one real car. A parked 2026 Honda Accord [showed the picture and played music](docs/TESTED.md#in-a-real-car). We
  don't know which other cars accept which certificate, whether their signals tell us when you park, or how well their
  microphones and speakers work with the assistant.
- A range of phones, and what an hour's drive does to their battery and temperature.
- Talking to it over road noise or music, or while the phone rings.
- The weather, saving places, what the assistant remembers and its questions about your car, outside of automated
  tests.
- Opening a search for places in your map app, and asking a map app for stops or the next turn.
- Messengers such as WhatsApp, and a calendar account that syncs.
- Most apps. [Compatibility](docs/COMPATIBILITY.md) lists the few we've seen in a window.
- Screen readers, and copying your setup to a new phone.

If you try one of these, please [tell us](https://github.com/quantumbagel/autobahn/issues/new/choose), also when it
just worked.

## Known problems

- Production cars will probably refuse a certificate that isn't theirs, such as one made on the phone. We don't have
  one we could ship.
- After a restart, start Shizuku again. If you use a computer for App windows, rerun the command after
  each restart and update.
- Apps in the car stop when the phone locks. Autobahn keeps the screen on while the car shows it, so this happens when
  you turn the screen off yourself. We have a way around it, but on an emulator it sometimes left the phone [stuck
  behind its lock screen](DECISIONS.md#4-locked-phones), so it's switched off.
- Inside other apps, the assistant asks before it presses a button that says it sends, calls, buys or deletes, or
  changes an account. Labels can be misleading. If there's only a picture, you make the tap.
- Now and then the assistant says it saved something and didn't. With Claude Sonnet that happened 4 times in about 600
  tries. Ask "What places have I saved?" if it matters.
- The assistant can't call emergency numbers, because Android doesn't let it. Dial them yourself.
- It may not hear a plain "no". Say "no thanks" or "cancel".
- A timer or alarm usually can't be set from the car, because Android only lets us reach the clock app while Autobahn
  is open on the unlocked phone.
- Opening a window can make Android's whole screen restart. We saw it once in about 900 tries, on Android 13. App
  windows then has to be started again.
- After an update, Android may show Autobahn's accessibility service as on without connecting it. App windows repairs
  that. Without it, turn the service off and on.
- A tap can get lost just as the window next to it closes.
- Without a network, only simple commands in English work.

App stores may not accept an app that needs accessibility access and a helper started with developer tools, so for now
you get Autobahn from GitHub.
