<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Apps in the simulated car behind a PIN: emulator, 2026-12-30

**Emulator (Android 17, API 37, userdebug), simulated car, not hardware.** Autobahn's debug build with companion 1.8.0, the probe, Clock and
Files, and the wide simulated head unit in the same process. A real PIN (`locksettings set-pin`), entered on the lock screen to unlock and
removed afterwards. "Dark" is the phone's screen off after its power key. Touches went through the simulated car's link, since `adb`'s own are
dropped while the phone sleeps. Stills of the car's picture came from the compositor and aren't kept here.

The commands are in [commands.txt](commands.txt). Each `count` is the number of taps the probe says it got. One `pid` and `restored false` mean that it was never started again.

| File | What it shows |
| --- | --- |
| [1-goes-on.txt](1-goes-on.txt) | The switch on. The probe took 2 taps with the phone open, 3 dark and 1 at the lock screen, in one process. No still taken around the power key showed more black than before (16 in 2.3 s). The two windows had their new display 0.3 s apart. When the session ended while dark, both displays and touchscreens were gone within 0.05 s, and the phone was still asleep and locked |
| [2-must-not-work.txt](2-must-not-work.txt) | A screen of Settings opened from the probe: its window went behind the lock. Lockdown while dark: every app stopped, the probe was paused, a tap didn't count. The companion started again behind the lock, as with a receiver nobody unlocked the phone for: `UNLOCK_FIRST` until the PIN was entered once, then it went on. The keyboard belonged to the window's display, though no keys were seen in the still |
| [3-switch-off.txt](3-switch-off.txt) | The switch turned off in Settings while the car was connected: ended at once, both windows on ordinary displays within 0.3 s. Then, dark, the probe was paused and a tap didn't count |
| [4-with-the-switch-off.txt](4-with-the-switch-off.txt) | The same as the first file with the switch off, for comparison: every app stops with the phone's screen. Its section 12 failed to press the switch, which is why it was off |

Also seen that day, with builds a few changes older: Clock's stopwatch, started by a tap in the car while dark, ran on; Files was opened from the
car while dark; `uiautomator`, an accessibility client, read both apps' windows while dark and locked, as the assistant does; the phone's
own screen showed nothing or its lock screen in every still.

**Two findings on the way.** `ALWAYS_UNLOCKED` with `OWN_DISPLAY_GROUP` works only while the phone's screen is on: Android 17 puts such a
display in the phone's own power group all the same, turns it off with the phone and lays a black layer over it. And a surface must not be tested
with a producer of one's own: that froze Android for 63 s.

**Not shown:** a retail build, another Android version, a real car, fingerprints or Smart Lock, a lock from afar, hours of driving, heat, drags and
several fingers while dark, the assistant and a route in use.
