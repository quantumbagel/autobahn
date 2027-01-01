<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:car`: getting Autobahn onto the car's screen

This module connects to the car over USB or Wi-Fi, turns Autobahn's own views into video, and brings touches, keys,
sound and the microphone back. [`:link`](../link/README.md) speaks the protocol. What to show on the screen comes from
`:app`.

It does need a certificate and key that your car accepts. Autobahn doesn't come with one. It can make one, but we know
of no production car that takes it. Nobody has tried Autobahn in a real car yet, so numbers in the code that are about
cars are often guesses. [TESTED.md](../docs/TESTED.md) has what was tried.

## Start here

In [the main package](src/main/kotlin/dev/quantumbagel/autobahn/car/):

- `CarProjection.kt` is what `:app` sees. It calls `CarProjection.install(...)` once when it starts, and then follows
  `state`, the sensors and the sound.
- `service/CarProjectionService.kt` is the foreground service that keeps a session alive.
  `service/CarProjectionHost.kt` puts one session together and takes it apart again in the right order.
- `output/` makes the picture: `CarScreen` holds the views, `VideoPump` moves frames from the encoder to the car.
- `input/` has touch and keys, `audio/` both directions of sound, `usb/` and `wireless/` the two ways to connect.
- `identity/IdentityVault.kt` keeps the user's certificate and key, encrypted with a key that can't leave the phone.
  It opens while the phone is locked too, because plugging in has to work then.

## Startup sequence and timeline marks

Android starts `AccessoryAttachActivity` when you plug in. It finishes at once and starts the service, which asks for
USB permission, opens the vault and the cable, and hands them to `CarSession` in `:link`. When the car is ready for a
picture, we build the encoder, a private display and the presentation on it. The car confirms the first frame, and you
can touch.

Each step leaves a mark with its time, from `ATTACH` to `FIRST_WORKING_TAP`. If a connection is slow or gets stuck,
look at the last mark first. With the simulated car you see them in Developer tools.

Wireless starts when the user picks a paired car, never by itself. The phone gets the car's Wi-Fi over Bluetooth,
joins it just for this connection, and from there it's the same `CarSession`. Only one session runs at a time.

## Waiting for the car's screen (video focus)

A car can keep its own screen in front, or take it back for the reverse camera. We then stop drawing and ignore
touches, but keep the session, for as long as it takes. Keys still work, so Talk does too. When the car gives the
screen back, the codec configuration goes out first and then a full picture.

Until the car has switched to us for the first time, we don't even build an encoder.

## When something fails

The worst we could do is leave a frozen picture on a session that looks fine. So if an encoder stops, `VideoPump`
replaces it once, and ends the session if the new one fails soon after. A crash in our own drawing works the same way.
An error while handling a touch or key loses just that one.

When the phone gets hot, `LoadGovernor` makes the picture cheaper step by step, and takes its time going back.
`BitrateControl` sends less when the car is slow to confirm.

Every try is kept in `history/`, the last 50 of them, and one that showed no picture counts as failed, whoever ended it.
`ConnectionStep.kt` says at which step it broke: the cable, the car's hello, the certificate or the picture. The phone
draws its line from that, and the report has the details of each failed try.

If a working connection drops, we try again up to three times, without opening the microphone. We don't when the user
pressed Stop, the cable came out, the car said goodbye or it refused the certificate.

## Lifetime

| What happens | What the session does |
| --- | --- |
| The phone locks or its screen goes off | It goes on, and holds a wake lock. Some phones may stop app displays then |
| Autobahn is swiped away | The foreground service goes on |
| The process dies | Nothing restarts by itself. Plug in again |
| The phone restarts | Nothing happens before the first unlock |
| Stop, unplugging or a failure | Everything is released, in order |

## Test it

```sh
./gradlew :car:testDebugUnitTest
```

Without a car you have two more ways. A debug build has a whole simulated car inside it, under **Settings → About →
Developer tools**. And the device tests run against the same simulator, once for each kind of head unit:

```sh
./gradlew :car:assembleDebugAndroidTest
adb install -r -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
adb shell am instrument -w -r -e headUnit real \
    dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner
```

Leave out `-e headUnit real` for the simpler one. USB itself can't be tried on an emulator. Read the header of
[tools/check.sh](../tools/check.sh) before you run them on your own phone.

## Things that cost us hours

- A car's Talk key may send only the press and never the release. So keys act on the press, and `KeyRouter` sorts out
  repeats. Don't wait for a release anywhere.
- Android's `FileInputStream` takes an empty USB packet for the end of the stream. That's why `AccessoryStreams` reads
  for itself.
- Android may hand a second session the unread bytes of the first one. So we don't open the same accessory twice. The
  user has to plug in again, and we tell them.
- If another app, such as Android Auto, is the default for the car, Android never tells us about the car at all, nor which
  app it gave it to. The report can only list the ones that could have taken it.
  `CarProjection.preflight` looks for that. We can't change the default ourselves.
- The car only takes H.264 Baseline. Some encoders ignore what you asked for, so `StreamCheck` reads what they really
  make before anything goes out.
- The encoder only gets a frame when something is drawn, so `CarScreen` redraws a still picture now and then.
- A car's touchscreen can cover the picture or the whole frame, and the car doesn't say which. The user can correct
  it, and the app remembers that per car.
- Sensor and liveness flows have no replay, because an old reading would look like a new one. Subscribe once, when the
  app starts. Times are `SystemClock.elapsedRealtime()`.
- A reply isn't over when its last packet is out, since the car plays it later. We wait for that.
- Any app can start the attach activity with any extras. `AttachCheck` trusts only what Android's `UsbManager`
  confirms.
- `carKey()` and `carMarks` identify somebody's car. Don't log them. The same goes for new fields in a
  `ConnectionRecord`: the report shows a field only if you add a line for it.

Where the Bluetooth service number comes from is in [PROVENANCE.md](PROVENANCE.md).
