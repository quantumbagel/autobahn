<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# ![Autobahn](docs/autobahn-wordmark.svg)

Autobahn puts your own Android apps side by side on a phone or tablet. You can keep your map beside your music,
drag the line between them to resize them and use an optional voice assistant to control them.

We're in pre-alpha. [Our goal](ROADMAP.md) is to bring that same dashboard to your car while your phone stays
locked in your pocket. We've tried it in [one parked car](docs/TESTED.md#in-a-real-car). If you try it in yours, please
[tell us how it went](https://github.com/quantumbagel/autobahn/issues/new/choose).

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

Tap the grid on your phone dashboard. The car button takes you back to the companion, and the sliders open Settings. If you usually use this device as a dashboard, turn on **Settings → Display → Start in dashboard**.
You can still choose a different Android home app.

To update, install the newer APK over the old one. Your sets, settings and key stay. With Shizuku running and
permission granted, App windows starts again automatically. If you use a computer, run the command below again.
Autobahn doesn't look for updates itself. To hear about them, open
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
because Shizuku has to be paired with your phone. Once you allow Autobahn, App windows starts automatically
when you open Autobahn or connect a car. After a restart of the phone, start Shizuku first. You don't have to pair it again.

**With a computer,** tap **Use a computer instead** in Autobahn to see how to turn on USB debugging. Connect the
phone, allow the computer, and run this there. You can also share the command from that page:

```sh
adb shell 'CLASSPATH=$(pm path dev.quantumbagel.autobahn | cut -d: -f2) app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain'
```

Once it says `connected`, you can unplug the cable. Run it again after every restart and update. In the Windows
Command Prompt, use the command that Autobahn shows you instead.

## First things to try

- Open two apps. They share the screen, and that's your first set. Swipe along the edge to change sets.
  When you come back, your windows are where you left them.
- Tap the grid to add another app, or drag it to choose where it goes. If a tap would crowd out a window,
  the app opens in a set of its own.
- Drag an app between two previews or past the last one to start a set there. You can also tap **New set**,
  choose the **+** between previews, then pick an app.
- For a closer look, hold an app over a set and close the set view with your other hand.
  Keep dragging in the enlarged preview. Let go to place the app or press Back to cancel.
- Drag a divider to resize the windows. Tap it to arrange them, then drag a window beside another or onto
  its middle to swap. Tap the divider again to finish.
- To put a window away, push the divider all the way across it. The app leaves the set and stays under
  **Apps → Open**. Tap a row there to return to the app. Tap **+** beside it to add it to this set.
- To put away your only window, tap its icon beside the preview and choose **Remove from this set**.
  To close it, use **Close** there or tap **×** on a larger preview. If the app belongs to several
  sets, you’ll see how many before closing it.
- Drag a set into **Apps** to remove the group. Its apps stay under **Open**. Dragging the only remaining
  window there closes it. You can undo either drop.
- In **Settings → Apps → Pause when hidden**, choose which kinds of apps should pause when you switch sets.
  Only games pause by default. To make an exception, choose an app and open **When hidden**.
  You can also pin that app at the front of the grid.
- Choose **Left**, **Right** or **Bottom** in Settings → Display. While a car is connected, you can choose its
  button position separately.
- Pull the player or the next turn out of the edge to open its app. Hold the turn to read it in larger
  text. If several players are available, hold the player to choose which one the buttons control.
- Tap or pull the clock for notifications.
  You can hear or answer a message there, or open the conversation when the app provides a link.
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

**What can I say?** in Talk has the rest. Settings → Setup shows what each optional feature needs.

Your AI provider gets your words as text and whatever the request needs, such as the message you asked about. You can
keep [each kind of private data](docs/PRIVACY_AND_SECURITY.md#your-ai-provider) on the phone. In Settings → Apps,
you choose separately whether the assistant may use an app and whether your provider may see its screen.
If the assistant can only see a picture of a button, it leaves the tap to you.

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
- [What we're working toward](ROADMAP.md) and [what's changed](CHANGELOG.md)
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
