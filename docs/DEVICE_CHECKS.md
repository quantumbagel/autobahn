<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Try it on a real device

Our tests run with a simulated car and mostly on an emulator. So if you have a tablet, a phone or a car to try this
with, you'll find out things that we can't. Start with one of the two hours below. The rest is for when you want to
look closer, or when something fails.

Write down whether each step worked and what you saw, with your Autobahn and Android versions and the device. Leave
out names, numbers, keys and what messages said. Then [send us a
report](https://github.com/quantumbagel/autobahn/issues/new/choose) or add it to [what's been tested](TESTED.md).
Nobody has done either of them yet, so an hour is a guess.

[An hour with a car](#an-hour-with-a-car) · [An hour with a tablet](#an-hour-with-a-tablet) · [Phone](#phone) · [Car
over USB](#car-over-usb) · [Car over wireless](#car-over-wireless) · [Gear reports](#gear-reports) · [Assistant and
voice](#assistant-and-voice) · [Before a release](#before-a-release)

## An hour with a car

**At home,** turn on App windows, allow what Settings → Setup lists, and put a map next to your music. Add a
certificate under Settings → Car. If your car doesn't accept it, you won't get past step 1, and that's worth a report
too. In Settings → Assistant → Privacy, turn on **Record what happens**, so you can look up later what went wrong.

Bring somebody along. **Stay parked, except for the drive. During the drive, the passenger does everything and writes
it down.**

### 1. Plug in

1. Connect the cable. If Android asks which app to open, choose Autobahn and tick **Always**.
2. Do you get a picture? If you don't, open Settings → Car. The line there stops at the step that failed, and says what to
   do. [Car over USB](#car-over-usb) has more.

   **After each try that fails, tap Report a problem and share it, before you try the next thing.** Write down what the
   car's screen showed. That's the one thing your phone can't see.
3. Your phone asks whether this car may be used while the phone is locked. Did you notice the question? Say yes.

### 2. Look and touch

1. In Settings → Car, open your car and tap **Check the four corners**. Is the whole white frame visible?
2. Tap something in an app, drag the line between the windows and go to another set. If your car has a knob, do the
   same with that.
3. Can you read everything from the driver's seat?

### 3. Talk

1. Press Talk on the display, then the voice button on the steering wheel. Ask for the time. Does it hear you through
   the car's microphone, and does the answer come from the car's speakers?
2. Say "Take me to", wait a second, and say a place. Does it wait for you?
3. Say "Close everything". When it asks, say "no thanks".
4. Play the radio, then music from the phone. Does each get quieter while the assistant speaks, and come back
   afterwards?

### 4. Put the phone away

1. Lock the phone and ask for three things. Nothing should light up on the phone. Your apps in the car stop, and the
   assistant goes on.
2. Unplug, wait a moment and plug in again with the phone still locked. The car should work right away.
3. Choose **Lockdown** in the phone's power menu. The car display should close within about a second and stay closed
   until you unlock the phone.

### 5. Drive

Before you leave, say "Open Music whenever I park".

1. Say "Take me to" and a place. The map should open on the car display. Ask when you'll arrive and what your next
   turn is, and say "Avoid tolls".
2. Ask for five things at speed. What was cut off or misheard?
3. Ask how much fuel is left and compare it with the dashboard.
4. Stop at a light. Your music shouldn't open yet.
5. Say "Stop navigation".

### 6. Park again

1. Your music should open, once.
2. Have a friend send you a message. Say "Read my messages", then "Reply that I'm ten minutes late". Did they get
   exactly that?
3. Have them call. Press Talk while it rings and say "answer", later "hang up". Which speakers and microphone does the
   call use?
4. Pull out the cable and ask on the phone: "Why did the car disconnect?"

Afterwards, Settings → About → **Report a problem** has what we need to know about the connection. Look through your
recording, share it only if you want to, and tap **Delete recordings**.

## An hour with a tablet

Use a tablet without your own things on it, because there's no backup. You need an AI key with a spending limit, a
browser, a music app, a video app and a game. The assistant really uses these apps, so don't ask for anything that
sends, buys or deletes.

1. Set up the assistant. Press Talk before it's set up, then **Set it up**. Could somebody who has never heard of an
   API key follow the page? When it works, try the examples and **What can I say?**
2. Go through the settings. Settings → Setup should lose a row each time you allow something. Under Assistant, open
   **When to ask** and **Privacy**. Then do it again with Android's largest text. Is anything cut off?
3. Talk to it. Ask ten things the way you'd normally say them, with a pause in some. Say a long sentence. Press Talk
   and say nothing; it should close after about 8 seconds.
4. Let it use apps. Ask for an episode of a series, a video, a website, and a button in the game. Does it press the
   right thing? It has to ask before it pays.
5. Arrange windows. With two apps open, ask for a third. Say "Put Music next to Maps", then "Undo that".
6. Set a timer and a reminder. The timer should be in your clock app and the reminder in your calendar. The answer
   shouldn't claim more than that.
7. Look things up. Ask for a game's result and compare the card with the page it names. Ask for the weather and
   compare it with another app. "Find a gas station near me" should open a search in your map app.
8. Try the simulated car. In a debug build, go to Settings → About → Developer tools → Simulated head unit, tap
   **Connect compact** and then **Connect without touch**. Can you reach and read everything?

## Phone

- Hold the phone on its side, open Talk and type something. Can you see what you type?
- In Settings → Car without a cable, **Connection help** should name Android Auto if that would take the car.
  **Connect via USB** there should end with "No car found".
- Turn off Autobahn's notifications. You should still be able to end a session with **Stop car display**.
- With a car connected, don't touch the phone for longer than its usual lock time. Its screen should stay on. How warm
  does it get in an hour, and how much battery does it use without a cable?
- Turn the phone's screen off. The apps in the car should stop, and come back when you unlock.
- Connect with a car that you didn't allow. It should show "Unlock your phone" and nothing else.
- Restart the phone with the car connected. Nothing should work there before the first unlock.
- After a long drive, lock the phone and swipe up. If the PIN screen doesn't come, note it and restart the phone. To
  look for the cause, disconnect the car and close all windows first. This should only name display 0:

  ```sh
  adb shell dumpsys activity service com.android.systemui/.SystemUIService | grep 'PerDisplayRepository(displayId='
  ```

## Car over USB

Connecting can fail at a few points. They come in this order, and **Recent connections** in Settings → Car has the code of each try.
[All codes](../link/README.md#diagnosis-codes).

| What you see | What to try |
| --- | --- |
| L01, or another app opens | Android gave the car to another app, often Android Auto. **Connection help** tells you which. Clear its defaults in Android's settings, then plug in again |
| L02 | Nobody tapped **Allow** in Android's USB question within a minute. Plug in again |
| L03 | The car never started. Turn on phone projection in the car's settings and try another USB port, since some only charge |
| L06 | There's no usable certificate on the phone |
| L05 | The car doesn't accept your certificate. If Settings → Car says it has expired, you need a newer one. Otherwise there's nothing else to try with it |
| **Your car hung up** (L13 or L15) | The report says how far it came. Unplug, wait a few seconds and try once more. If it stops at the same step again, send us both |
| **Connected, but no picture yet** | Open Android Auto on the car's screen, and wait a minute. If it stays black, tap **Stop car display** and share the report |
| L09 or L10 | The connection works, but the picture doesn't. Please send us the report |

If it works, these tell us the most:

- Plug in ten times. Once, do it after restarting the phone, and once with the phone locked. If the car asks again
  whether it's allowed, something that we recognize it by has changed.
- Unplug while it's connecting, and while Android asks for permission. The next try should work.
- Tap **Stop car display** in the app and in the notification.
- For startup times, do 30 connections with a fresh process and 30 without. We aim for 3 and 1.5 seconds from the
  car's first message to a picture that you can touch, in 95 of 100 cases.

## Car over wireless

Stay parked, with App windows on, the phone unlocked and no cable.

1. Turn on Bluetooth and Wi-Fi, and wireless Android Auto in the car if it has a setting for that.
2. In Settings → Car, tap **Connect wirelessly**, allow nearby devices and choose your car. It may be under **Other
   paired devices**. Approve the car's Wi-Fi if Android asks.
3. If the car only offers audio, forget it on both sides, put the car into its mode for adding a phone, and tap **Pair
   a new car** under **Other wireless options**. You have two minutes. This deletes your old pairing.
4. If it still fails, note the last entry under **Recent connections**.
5. If it works, tap **Stop car display**. It should stay off until you connect again. Then try **Connect to** with
   your car's name.

Then try to break it: refuse a permission, cancel halfway, turn Bluetooth or Wi-Fi off, and plug in the cable while
it's running. Autobahn should offer **Switch to USB** and not switch by itself. Afterwards the phone should be back on
its own Wi-Fi, with no microphone or notification left over. Wireless must never start without you.

## Gear reports

This tells us how your car reports Park, and it helps everybody with the same car. You need a debug build and somebody
who can read logs. Record with the time of arrival:

1. which sensors the car offers, above all speed and driving status;
2. every gear message, and whether there's one right after connecting;
3. what still arrives, and how often, during ten minutes in Park;
4. a shift to Drive and back. Does the car repeat its gear or send it only once?
5. what `monitor.recheck().gear` says at each step.

Replace real values with made-up ones before you commit anything.

## Assistant and voice

### Sound in a car

- The phone's own microphone must stay off. While you talk, `adb shell dumpsys audio` shouldn't list a `MIC` source
  for Autobahn.
- Without a microphone permission, the assistant says once where to allow it. Nothing should appear on the phone.
- Ask for a long story. Are there gaps or clicks between sentences? Interrupt it with Talk, then say "go on".
- When it asks you something, does it hear the end of its own question? Ignore it once and talk to somebody else. It
  should give up by itself.
- Try an app with an unusual name, and another language under **Language you speak**.

To test only the speech recognizer, without a car or anybody speaking, run this on an unlocked device with English
speech recognition and an English voice. You should see `OK (5 tests)`:

```sh
./gradlew :assistant-android:assembleDebugAndroidTest
adb install -r -t assistant-android/build/outputs/apk/androidTest/debug/assistant-android-debug-androidTest.apk
adb shell am instrument -w -r -e carSpeech true -e class dev.quantumbagel.autobahn.assistant.android.audio.CarSpeechDeviceTest dev.quantumbagel.autobahn.assistant.android.test/androidx.test.runner.AndroidJUnitRunner
```

[tools/voice.py](../tools/README.md) speaks whole requests to a debug build in the same way.

### Messages and calls

Use a second phone of your own. Try it with the phone unlocked, and with it locked in your pocket.

- Which messengers let you reply? Is the text exactly what you said? What happens if another message comes in while
  you're being asked?
- Send a long text message, one in airplane mode, and one on a phone with two SIMs. Does the answer match what
  happened?
- Answer, decline and hang up by voice, with a normal call and one from a messenger.
- Turn off the question for messages under **When to ask**. You should still get five seconds to cancel.
- Say "Call 911" in airplane mode. The dialer may open with the number, but nothing may be dialed.

### Apps, routes and the calendar

- Touch an app while the assistant is using it. It should stop right away.
- Try stops, tolls, arrival times and "Stop navigation" in Google Maps, Waze, OsmAnd and Organic Maps. Start a route
  by hand and then ask for a stop. It should ask you where the route ends.
- Ask for the weather with approximate and with precise location, and with the phone locked. Look for a place with an
  official warning.
- Use a test calendar that syncs, with a weekly event and an invitation. Move one date of the weekly event. Only that
  one may change, on the web too.
- Set a timer from the car. It usually can't be done there, and the assistant should say why.

### What leaves the phone

- Turn off **Places and route** under Privacy and ask for a saved place. The phone should answer by itself.
- Enter a wrong key. The assistant should tell you that it wasn't accepted.
- Record for ten minutes. Your AI key must not be in the recording. After **Delete recordings**, nothing should be
  left.

## Before a release

A stable release has to do all of this on real devices:

1. Clean install. App windows comes first and can't be skipped. The companion then opens without a network or
   account. Try **Open on this phone**, return through the car button in Apps and try **Start in dashboard** on a fresh
   launch. The same APK connects to a car and survives ten reconnects, one of them after a restart.
2. Lost helper. After a turn-off, an update and a restart, the phone shows the setup again and the car says to finish
   there. The helper never starts in the background. Your windows are unchanged afterwards.
3. Real apps. Two apps run side by side. They keep their state while you resize, swap and leave them, and your typing
   ends up in the right one.
4. A task in two parts. "Put Clock next to Amazon Music and search for Twenty One Pilots without playing anything."
   Both happen, and nothing plays.
5. A conversation. A question, a web search and a follow-up such as "the second one" give the right sources and the
   right choice.
6. Making it yours. Resize a window by voice and by touch. It survives a restart, another display, Undo and an app
   that has been uninstalled.
7. An automation. "Open Moonfin whenever I park" runs once per drive. A light or a gap in the signal doesn't trigger
   it. A line says what it did, and its Undo works by touch and with the knob.
8. Interruptions. Stop the assistant, take away a permission, lose the network or unplug at a bad moment. No
   microphone stays on, and nothing happens twice or in the wrong window.
9. Endurance. Open, resize, swap, close and restore 100 times, on a small and a wide display, without leaks or stuck
   windows.
