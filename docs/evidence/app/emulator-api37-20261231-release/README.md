<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# The release build, from installing to uninstalling: emulator, 2026-12-31

**Emulator (Android 17, API 37, arm64, userdebug), no Google services, no account, airplane mode all the time. Not hardware, and no car.** The first time that anybody installed
and used release builds: 0.1.0 (1000) of `0bbac094`, over it 0.1.1 (1001) of `5c6911d9`, and over that one with the fixes below, all signed with a throwaway key. Commands in
[commands.txt](commands.txt), the log around each step in [log.txt](log.txt). Stills were looked at and aren't kept, because they show other apps.

## Results

| What | Result |
| --- | --- |
| `tools/release.py`, with a key | Built, signed and checked both versions. `SHA256SUMS` fits |
| Clean install with `adb` | App windows setup first, then one question, then Home. Clock and Files side by side after three more taps, without a network and an account |
| Starting the companion | The command on the page and the one in the README both connected in under a second |
| Update over it | The companion ended itself within a second and setup came back. After the command the same sets were there |
| What was made before it | Layout, sets, list, place, theme, units, automation, preference, provider with its key, allowed app, accessibility and notification access: all there after the update and after a restart. After the update the files were the same byte for byte |
| A stored setting that the newer version doesn't know | No harm |
| A reminder from before the update | Rang at 00:35:00, screen off, with its notification |
| One from before the restart | Rang at 00:46:00, screen off. Autobahn hadn't been opened since |
| Helper ended, or **Turn off** | Setup comes back, the layout is unchanged. After Turn off nothing started it again |
| Uninstall while the companion runs | No process, file, alarm, display, accessibility or notification entry left. Installed again, it starts as new |
| The APK opened in the Files app | Android warns, asks and installs. It blocks access to notifications until **Allow restricted settings**. Autobahn's Setup page says so and leads there |
| About, Licenses, two texts | Readable |
| Log | No crash and no ANR of Autobahn. Android's own Calendar crashed 16 times on test events from other runs. Autobahn said "Opening Calendar again" |

## What was in the way, and is fixed

- **After an update or a restart, setup only said "Install Shizuku",** also to people who had used a computer. Now it says that this is why App windows stopped, and has the computer's steps open.
- **An app that asks for a permission later was a dead end.** Its window said "System screens can't be used here", with Back only. Now it has **Open on phone** as well, as an app that asks at its start had already.
- **Without a network, the test of the assistant's key said "Couldn't find that address."** Now it asks whether the phone is online.
- **The README** had no way to install an APK, no command to copy on the computer (the page's is on the phone, 190 characters long), and didn't say how to type to the assistant.

## Not shown

A phone, a car, Shizuku, opening the saved layout, a download in a browser, an update with the installer on the phone, another Android version, a real key. The assistant's part of it went without its AI service. Nobody heard the reminders.

Seen and left: with Talk open over the Apps page, Back closes the page first and Talk second.
