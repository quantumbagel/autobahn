<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# The phone's lock and the car, before 0.1.0: emulator, 2026-12-30

**Emulator (Android 17, API 37, arm64, userdebug), simulated car, not hardware.** Autobahn's debug build of `ab58be92`, the fix below on `c964e133`. A real PIN, typed on the lock screen and
removed afterwards. Four windows in the car, and from the opened-behind-the-lock runs on a fifth app in another set. "The switch" is **Keep apps open in the car while your phone is
locked**, off by default. It was left out of 0.1.0 because of this run. Output in [runs.txt](runs.txt), scripts in [commands.txt](commands.txt). Stills of the car's picture were looked at and aren't kept.

It follows [the runs that found out why no swipe opened the lock screen](../emulator-api37-20261230-known-cars/README.md#the-lock-screen-that-no-swipe-opened), and does what was left out there.

## Results

| What | Result |
| --- | --- |
| Allowed car, switch off: 60 sessions that ended behind the lock | Every first swipe opened the PIN screen. 193 displays, none left behind |
| The same with the switch on | The same. 665 displays, none left behind |
| Lockdown, with a car that is allowed, isn't, or wasn't answered for | The whole car closed 0.5 to 0.8 s later. It stayed closed when plugged in again, and without the companion, until the PIN was entered |
| Windows opened behind the lock, switch on | None black in 12 tries. Ready for taps after 1.8 to 2.6 s, with the phone open after 0.7 to 1.6 s |
| A call comes in with the phone locked, **Show calls on the car display** on | The card with the number shows. Answer and Decline did what they say. During Lockdown the car shows nothing of a call. With that setting off it shows nothing either, as meant |

## A fault that everybody with a lock could meet, fixed

**The car's windows kept saying "Unlock your phone" after the phone was unlocked,** if that happened more than ten seconds after its screen came on. Autobahn looks at the lock for ten seconds after
each change of the screen, and after that waits for Android's word (`USER_PRESENT`). That word comes from SystemUI, and Autobahn's receiver wasn't exported, so Android left it out. Turning
the screen off and on helped. With the receiver exported Android lists Autobahn as `DELIVERED`, and the apps are back at once (`late.py`). Only Android may send the
broadcasts it listens to. The notifications listener had the same mistake.

## With the switch on the lock screen got stuck

SystemUI still remembers a display that is gone: 4 times in about 1,900, each time while a car was connected again and again with the phone open. With the switch off, never in about 370. **After 50 such
connections two were left behind, and at the next lock with a car the phone was stuck:** two clocks, a foreign lock screen (`KEYGUARD_DIALOG`) on the phone's own, and neither three swipes nor
turning the screen off and on opened the PIN screen. The PIN still worked with a keyboard's Enter key. Before that, 14 locks with one such display had gone well, and the 60 sessions above
left none behind. So it is rare, and clean runs say little about it.

The Emergency button is on the PIN screen, which couldn't be reached then. The emergency call by the power button and a fingerprint weren't tried. The car was disconnected when it got stuck, so that doesn't help either.

A second fault with the switch on is fixed: a window stayed at "Starting…" after connecting, in 3 of 32 connections. The companion started the app on the window's first display while it was replacing that one.
Now it waits until the app is there: 0 of 50. A tap right after an app got ready was still lost once in those 50.

## With the settings as they ship

"Car display" chosen in the setup, nothing chosen under **Keep screen on**, the phone charging, Android's home in front on it, 15 s until it would lock itself (`ship.py`, `ship3.py`):

- For 33 s the phone stayed on and open, and the map and music stand-ins went on in the car. With **Off** chosen it was dark and locked by then, and without a charger too (`stayon.py`).
- Its screen turned off by hand: locked, and the windows say "Unlock your phone". On again and unlocked with the PIN 12 s later: the apps were back at once.
- A message that came behind the lock in an allowed car had Reply, and it opened the page with the ready answers. Before, there was only Hear it. Pressing the message itself says "Unlock your phone to open this."
  Nothing was sent, and dictating wasn't tried: the emulator hadn't allowed the microphone.

## Not shown

A real phone, car or cable, another Android version, fingerprints, a phone that somebody else's app locks.
