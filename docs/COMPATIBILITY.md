<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Which apps work in a window?

We expect that most do, but we've only looked at a few. Autobahn gives each app a display of its own, so an app
doesn't need to know about us.

| App | Where we tried it | Opens in a window | Takes taps | Takes text |
| --- | --- | --- | --- | --- |
| Amazon Music | Tablet | Yes | Yes | |
| Google Maps | Tablet | Yes | | |
| Moonfin (Android TV) | Tablet | Yes | | |
| Samsung Clock and Calculator | Tablet | Yes | Yes | |
| Chrome | Tablet | Yes | Yes | Yes |
| YouTube | Emulator | Yes | Yes | Yes |
| Android's Clock | Emulator, Android 13 to 17 | Yes | Yes | |
| Android's Files | Emulator, Android 13 to 16 | Yes | Yes | Yes |

An empty cell means that we haven't tried it. Most of the taps and text came from the assistant or from a test, and
not from a finger.

We've resized all of them except Chrome and YouTube, and put most of them beside another app. If you close Amazon
Music's window and open it again, the app is still running. Moonfin and Google Maps started again. All three moved to
a simulated car and back without a restart.

## Apps that won't work, or only partly

- Apps that protect their screen, as many banking apps do, should stay black in a window. Autobahn then says "This app
  can't be shown in a window" and offers **Open full screen**. If a player protects only its video, the video stays black
  and Autobahn doesn't notice. We haven't tried either.
- Android's own system screens, such as Settings, permission questions and the installer. [The helper refuses
  them](PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off). If an app opens one, you can
  only go back.
- Apps that ask for a permission first. Tap **Open full screen**, answer there and come back.
- Any app while the phone is locked. It stops and comes back when you unlock.
- Apps with their own controls, such as many games, can't be used with a car's knob.

Have you tried another app? [Tell us](https://github.com/quantumbagel/autobahn/issues/new/choose), and we'll add it.

## Why it needs a helper

Android stops an ordinary app from doing nearly everything this takes. We tried it on Android 17, before App windows
existed:

| What we need | What Android asks for | What happened without it |
| --- | --- | --- |
| Open another app on a display we made | `INTERNAL_SYSTEM_WINDOW`, or an app that allows being embedded | `SecurityException`, even for our own first activity |
| Pass touches and keys to it | `INJECT_EVENTS` | `SecurityException` |
| A trusted display | `ADD_TRUSTED_DISPLAY` | `SecurityException` |
| Choose the size of its window | `MANAGE_ACTIVITY_TASKS` | No error, and Android chose another size |
| Open the keyboard in it | `INTERNAL_SYSTEM_WINDOW` and `MANAGE_ACTIVITY_TASKS` | The field had the focus and no keyboard came |
| See what other apps play | `MEDIA_CONTENT_CONTROL`, or notification access | `SecurityException` |

Ordinary apps can't get these permissions, and a car certificate doesn't help. The adb shell user has what we need,
and that's why the helper runs as that user.

Android's own split screen, widgets, and a mirror of the phone's screen are possible without it. None of them gives
you an app that you can size and touch on a car display.

### Input into a hosted app

Your own touches go through the helper. The assistant uses Android's accessibility service to read an app and press
its buttons, and only if you've turned that on. App stores restrict what such a service may do by itself.

### Playing and searching music

Whether you can search a music app by voice is up to that app. It has to accept Autobahn in its media service and
support searching. Some players also ignore Android's pause command and only react to media keys, so Autobahn sends
those.
