<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# ![Autobahn](docs/autobahn-wordmark.svg)

Autobahn is a solution to the lack of usability of Apple CarPlay and Android Auto. It runs on your Android phone or tablet, lets you
split the screen between your apps and control them with your voice, and works seamlessly with or without your car supporting either.

The project is currently in a pre-alpha state (see the [roadmap](ROADMAP.md) for planned features), and nobody has tried it in a real car
yet. If you do, we would appreciate your [feedback or suggestions](https://github.com/quantumbagel/autobahn/issues/new/choose)!

## What you need

You need a phone or tablet with Android 13 or later. You also need [Shizuku](https://shizuku.rikka.app) on it, or a
computer with `adb`, to start the helper that lets Autobahn show other apps.

That's enough to try it. If you want the assistant, you'll need a key from an AI provider. For a car, you'll need a
certificate that the car accepts. Autobahn comes with neither.

## Install it

1. Get the APK from [Releases](https://github.com/quantumbagel/autobahn/releases) and open it on your phone. Android
   asks whether your browser may install apps. If you'd rather use a computer, run
   `adb install -r autobahn-<version>.apk`.
2. Open Autobahn and turn on [App windows](#app-windows). You can't skip that.
3. Choose **Open on this phone** to use your apps here, or **Set up a car** to connect a display. You don't need an
   account.

To get back to the companion from your phone dashboard, tap the grid and choose **Autobahn**. Settings is in the
top right. If you usually use this device as a dashboard, turn on **Settings → Display → Start in dashboard**.
You can still choose a different Android home app.

To update, install the newer APK over the old one. Your sets, settings and key stay, but you have to start App windows
again. Autobahn doesn't look for updates itself. To hear about them, open
[our page on GitHub](https://github.com/quantumbagel/autobahn), tap **Watch**, then **Custom**, and tick **Releases**.

If you want to be sure that an APK is ours, run `apksigner verify --print-certs autobahn-<version>.apk`. It should show
this SHA-256 digest:

```text
f387687967c35fd91ab5ff2632710dd96851234525c1eae9acf3caa61cb65f7f
```

Android may block a setting such as notification access because the APK didn't come from a store. Try the setting
once, then open Android's App info for Autobahn, tap the three dots at the top and choose **Allow restricted
settings**.

### App windows

Android doesn't let an ordinary app put other apps in its own windows. Autobahn's helper can, because it runs with the
privileges of the `adb shell` user. That takes a lot of trust, so please read [what it may do and how to stop
it](docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off) first.

**With Shizuku,** just follow the page in Autobahn. It takes you through three steps: get
[Shizuku](https://shizuku.rikka.app), start it, and allow Autobahn. The first start takes a few minutes and needs Wi-Fi,
because Shizuku has to be paired with your phone. If Shizuku is running, Autobahn starts the helper again by itself when
you open it after an update. After a restart of the phone, start Shizuku first. You don't have to pair it again.

**With a computer,** tap **Use a computer instead** in Autobahn to see how to turn on USB debugging. Connect the
phone, allow the computer, and run this there. You can also share the command from that page:

```sh
adb shell 'CLASSPATH=$(pm path dev.quantumbagel.autobahn | cut -d: -f2) app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain'
```

Once it says `connected`, you can unplug the cable. Run it again after every restart and update. In the Windows
Command Prompt, use the command that Autobahn shows you instead.

## First things to try

- Tap the grid at the end of the edge, the narrow strip beside your windows, and choose an app. Do it again, and the
  second app opens beside the first.
- Drag the line between two windows to resize them. Tap it to rearrange them: take a window and drop it on a side of
  another one.
- Drop a window on the edge to put it away. It stays in its set, and pulling the line at the edge gets it back.
- Apps that stand together are a set, and Autobahn remembers it. Swipe along the edge to go to another one, or tap the
  grid and then **New set** to start one. There, the cross on a window takes its app out of the set.
- If something on the edge has a short line beside it, such as a message or the next turn, you can pull it out as a
  window.
- Under Settings → Automations, have your music open whenever you park.

Some apps ask for a permission first. You can't answer that inside a window, so tap **Open full screen**, answer there
and come back.

## The assistant

It's off until you set it up. In Settings → Assistant, choose Claude, OpenAI, Gemini, OpenRouter or your own server,
and paste a key from there. The page shows you how to get one and what it costs. In [our
tests](docs/TESTED.md#ai-services), Claude Sonnet made the fewest mistakes, for about 1 cent a request.

Then press **Talk** and say what you want. Pull Talk out of the edge if you'd rather type.

- "Put Music next to Maps."
- "Play some jazz."
- "Take me home."
- "Read my messages."
- "Remind me at five to call Sam."
- "Will it rain tonight?"

**What can I say?** in Talk has the rest. Settings → Setup lists the permissions that are still missing. Do that
before you drive.

Your AI provider gets your words as text and whatever the request needs, such as the message you asked about. You can
keep [each kind of private data](docs/PRIVACY_AND_SECURITY.md#your-ai-provider) on the phone. The assistant asks
before it sends, calls, buys or deletes something. Inside other apps it goes by the words on a button, and it doesn't
ask yet about buttons it doesn't know.

## In a car

Your car checks a certificate before it lets a phone use its screen. Autobahn doesn't include one. Under Settings →
Car, you can import one that you have permission to use, or create one on the phone. Production cars will probably
refuse a certificate that isn't theirs, so yours may not let Autobahn in.

After a drive, the companion shows the car's saved windows with their app icons. Tap the car name to change it or
choose a photo. To switch from the car display to the phone dashboard, confirm that you want to disconnect.

While you're parked, plug in the phone. If Android asks, choose Autobahn and tick **Always**. Wireless works from the
same page and never starts by itself. [An hour with a car](docs/DEVICE_CHECKS.md#an-hour-with-a-car) takes you through
the things worth trying.

Autobahn doesn't block apps, video or typing while you drive. You're responsible for using it safely and legally.

## Where to go next

- [Status](STATUS.md): what works, what's broken and what nobody has tried
- [Roadmap](ROADMAP.md) and [changelog](CHANGELOG.md)
- [Privacy and security](docs/PRIVACY_AND_SECURITY.md): what leaves your phone, and who gets it
- [Which apps work in a window](docs/COMPATIBILITY.md)
- [Report a security problem](SECURITY.md)
- [Contributing](CONTRIBUTING.md), [how the code fits together](docs/ARCHITECTURE.md), and [why it's built this
  way](DECISIONS.md)

## Build it

### Prerequisites

You need JDK 17 or newer, and the Android SDK with platform 37 (`android-37.0`) and build-tools `37.0.0`. Point
`ANDROID_HOME`, or `sdk.dir` in `local.properties`, to the SDK. The scripts in `tools/` use Python 3.

```sh
./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
tools/check.sh                   # all tests, lint and builds; no device needed
```

### Developer tools

A debug build has a simulated car under Settings → About → Developer tools. To see its display on your computer, you
need `adb`, `scrcpy` and Python with Tk:

```sh
python3 tools/headunit.py --install   # the first time and after a build; then turn App windows on again
python3 tools/headunit.py             # after that
```

See the [tool guide](tools/README.md) for more.

## License

Autobahn is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License
as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
It comes without any warranty; see [LICENSE](LICENSE).

The Gradle wrapper stays under Apache-2.0; other dependencies are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
The app shows all licenses under Settings → About → Licenses.

The car-link protocol code was written for Autobahn. Its IDs and field numbers come from `f1xpl/aasdk`,
`opencardev/aasdk`, `opencardev/openauto`, `gartnera/headunit` and Google's Desktop Head Unit enum tables. See
[link/PROVENANCE.md](link/PROVENANCE.md) for details and what isn't cleared yet, and
[car/PROVENANCE.md](car/PROVENANCE.md) for the wireless service UUID.
