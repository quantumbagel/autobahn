<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Cars allowed while the phone is locked: emulator, 2026-12-30

**Emulator (Android 17, API 37, userdebug), simulated car, not hardware.** Autobahn's debug build with companion 1.9.0, the probe and a small test app that
posts messages. A real PIN (`locksettings set-pin`), entered on the lock screen to unlock and removed afterwards. "Behind the lock" is a simulated car that was
plugged in while the phone was locked with its screen off. "Another certificate" is the same simulated car, with the same names, whose head unit has
a new certificate and key. Each `count` is the number of taps the probe says it got. Stills of the car's picture aren't kept here.

The commands are in [commands.txt](commands.txt).

| File | What it shows |
| --- | --- |
| [1-known.txt](1-known.txt) | A new car was asked about and allowed. Plugged in again behind the lock, its app ran and took taps. Lockdown ended it, and it stayed so after plugging in again, until the PIN was entered once |
| [2-unknown.txt](2-unknown.txt) | Another certificate, behind the lock: only "Unlock your phone". A message, Talk's key, Home's key and two taps changed no pixel of the car's picture, and the companion was asked for nothing. Unlocked, the phone asked. After "Don't allow" the apps stopped with the lock, and plugged in again the car waited for the unlock |
| [3-each-time.txt](3-each-time.txt) | "Unlock your phone each time you connect", turned on and off on the car's page |
| [4-restart.txt](4-restart.txt) | The phone restarted: before the first unlock Autobahn didn't run and nothing answered the car. After one unlock the known car worked behind the lock |

Also seen that day:

- The switch of the build before, on, moved to the car it had been used with, as allowed with an unlock at each connection. Nothing was asked again.
- With Android's Settings in front, the question came as a notification, which went once Autobahn was opened and asked.
- In an allowed car behind the lock, a new message was listed, and pressing it opened its conversation in a window there.
- In five sessions plugged in behind the lock, the companion let the apps go on 144 to 228 ms after the car display appeared. The recordings of the known car and the
  restart are from builds a few changes older, where it took up to a second.

**Two defects found on the way,** both older than this change and fixed:

- **SystemUI crashed** three times in about a hundred sessions that ended behind the lock. Displays of windows had lived for 6 to 20 ms. Since none is released right after it was
  made, nothing crashed.
- **Black windows.** When the phone went dark soon after Lockdown and an unlock, both windows in the car went black and took no taps until the phone woke, five times in
  five: Android had laid its black layer over the new displays. After the fix it didn't happen in seven tries, five of them on another path.

**Not explained:** one of about 130 sessions reported no picture for six seconds. Its log was lost with a restart. Since then the log says what a car may do and how far its picture is.
In 114 further sessions it didn't happen again.

## The lock screen that no swipe opened

After many sessions the phone's lock screen showed two clocks, and no swipe opened the PIN screen. Nor did pressing a notification, holding the lock symbol, pulling down the
shade, or turning the screen off and on. The PIN itself still worked, but only with a keyboard's Enter key. **Restarting the phone cured it.**

**Cause.** Android's SystemUI keeps a list of displays. It misses that one went away if another comes, goes or changes in the same few milliseconds, and never forgets it then. When
the phone locks it makes a lock screen for every display on its list. One for a display that is gone lands on the phone's own screen: on the stuck phone a full-screen window of the kind
`KEYGUARD_DIALOG` lay over the real lock screen and took every touch. Android logs `Display info not found in cache for display N` for SystemUI just before.

**How often.** `quick.sh` and the test program `Ghost.java` count what SystemUI never forgot. A stuck lock screen needs only one of them.

| What | Displays | Never forgotten |
| --- | --- | --- |
| Test program: a new display, the old one gone, the next one, without a pause | 330 | 32 |
| Test program: four gone at once | 476 | 40 |
| Test program: one at a time, 20, 50 or 100 ms apart | 524 | 0 |
| Autobahn before the fix, apps allowed while locked | 179 | 7 |
| The same build with the setting off, two and four windows | 200 | 0 |
| A first fix that kept displays apart but not their changes, four windows | 442 | 3 |
| **Now**, apps allowed while locked, four windows | 405 | 1 |
| **Now**, a car that isn't allowed, four windows | about 420 | 0 |

**Stuck or not.** Without the fix: stuck in the 18th round of `screen-rounds.sh`, two sessions each, and after 7 sessions that ended while the phone woke (`wake.sh`). With the first fix: at the
first lock after a display was left behind. Now, a car that isn't allowed, with four windows: 60 sessions that ended behind the lock and 11 that ended while the phone woke, none stuck.

**So apps go on behind the lock only with a switch that is off by default.** In the one case left, Autobahn had changed nothing for 0.15 s, but SystemUI was still busy with the windows
before. How long it is busy can't be seen from outside, and a phone may be slower. With the switch off no window changes its display.
[The check for a real phone](../../../DEVICE_CHECKS.md#phone) shows whether anything was left behind.

**Not run with the final build:** an allowed car, with that switch on or off, through the 60 sessions. Lockdown with a car that is allowed, isn't, or wasn't answered for (`lockdown.sh`): automated
tests cover the rules. Windows opened behind the lock (`behind.sh`). The machine with the emulator was overloaded by then.

**Not shown:** a real car or its certificate, a cable, wireless, a retail build, another Android version, fingerprints or Smart Lock, a lock from afar, the
assistant in use behind the lock.
