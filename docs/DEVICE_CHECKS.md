<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Checks to run on real devices

What automated tests can't show. Start with one of the two walks. They go through everything that nobody has seen yet, in one order. The rest of the page has more for each topic.

**Walks:** [an hour with a tablet](#an-hour-with-a-tablet) · [an hour with a car](#an-hour-with-a-car)

**More, by topic:** [Phone](#phone) · [Car over USB](#car-over-usb) · [Car over wireless](#car-over-wireless) · [Gear reports](#gear-reports) · [Home and app windows](#home-and-app-windows) ·
[Automations](#automations) · [Assistant and voice](#assistant-and-voice) · [Android without App windows](#android-without-app-windows)

**Write down** for each step: worked, didn't, or looked wrong, and what you saw. Once at the top: the build, the Android version and the device. Never credentials, names, numbers or what a message said. Put the
results in [TESTED.md](TESTED.md). Nobody has done either walk yet, so the minutes are a plan and not measured.

## An hour with a tablet

**Before you start** (not in the hour)

- A tablet with Android 13 or later, a debug build, and [App windows](../README.md#app-windows-required) turned on. On a tablet with your own things on it, export a backup first (Settings → Backup & restore).
- A key from an AI provider with a spending limit. Requests cost money.
- A video app, a media app with a series, a browser, and a game that draws its own buttons. The assistant really operates them, so choose requests that can't send, buy or delete anything.
- For steps 1 and 2 the assistant must not be set up yet. If it is, remove its key under Settings → Assistant → Provider and key and turn it off, or skip to step 3.

### 1. Setting up the assistant (10 minutes)

1. Press Talk on the edge. It is there before anything is set up, and says so. Press **Set it up**.
2. No provider is chosen. Choose each of the five once: does one line say what it costs and what happens to your data, and does step 2 say how to get a key there? Could somebody follow it who has never heard of a key?
3. Set up yours. After the test comes **Ask your first question**: Talk opens with a few examples and doesn't listen.
4. Press an example. Then **Start over**: are the examples back, and do they fit what is on the screen?
5. Press **What can I say?**. Is it too long? Press a dimmed sentence: the page for it opens. Go back and press another one: Home opens, Talk is out, the words are in the text field, and nothing listens.
6. Say "What can you do?". The page opens. Is the answer still spoken to its end?

### 2. The settings (10 minutes)

1. Settings → Assistant → **Privacy** → **Record what happens**: turn it on for the rest of the hour. The main page says so.
2. **Ready for the car.** What's missing comes first. On the card for music, your route and messages, uncheck messages, allow the rest and come back: only music and the route are on. What is allowed is one line at the end.
3. **Apps.** Turn on **Use apps for you** while Android doesn't allow it yet: a row leads to Ready for the car. Settings → Setup says that not everything is allowed yet, and leads there too.
4. **When to ask.** Open **Choose one by one**. Is each label on one line? Turn off **Using a new app**: a second line appears, and nothing jumps under your finger. Turn it on again.
5. By voice: "open media access", "open private data", "open record what happens". Each opens the page that has it now, the last one at its place on it.
6. Set the largest letters in Android and look at the setup, these four pages and Talk once more. Is anything cut off?

### 3. Speaking to it (10 minutes)

The tablet's own microphone and a person's voice have only been tried in two short sittings, in a quiet room, with builds from earlier the same day.

1. Ask ten things as you would, three of them with a pause of a second in the middle. Is anything cut off, or said or done before you are through? Does "Got it, still listening" flicker while you speak?
2. Say a long sentence and watch Talk: your words appear, slanted. Does that disturb?
3. "Close everything". Answer the question with "no", then ask again and say "yes", then "undo that". Did it hear a lone "no"?
4. Ask for something that takes a while. A soft note repeats while you wait and stops as the answer starts.
5. Press Talk and say nothing. It closes after about 8 seconds.

### 4. Apps and games (15 minutes)

1. Ask for an episode of a series: "open … and play season 2, episode 2". The first time right after an install counts most.
2. The video app, three times: "play … on …". It worked once in three tries before it was changed. Does it take the right video, and never press the microphone?
3. In the browser, scroll down until the address bar is gone and ask for another site.
4. The game: ask for one of its pages by name. Does the tap land on the button? Again with the game on the simulated car display. It must ask before anything that costs money.
5. With two apps on the screen, ask for a third. Does it get a window that can be used?
6. Put the media app in a set of its own, go to another set, end the app in Android's App info, and ask for something in it. Does it start again?
7. "Which music apps do I have?", "Which games do I have?" Is anything missing or wrong there? Only real apps show whether they say what they are.
8. "Play some jazz" with nothing playing: in the app that played last, without a question. Again with that app closed, and after a restart of the phone.
9. Close the map and the music, then "Put Music next to Maps", then "undo that".

### 5. Timers and reminders (5 minutes)

1. "Set a timer for one minute." When it rings, press **2 more minutes** in its window. The card in Talk counts down again. Press **Stop** there: the card says so.
2. "Remind me in one minute to stretch." With Autobahn open it shows once, in its own window, and no notification lies over it. Press **In 10 minutes** there: the card has the new time.
3. A timer for two minutes, then the screen off. Does it ring on time, with a voice that says which one?

### 6. Looking things up (5 minutes)

1. Ask something, then "read me that page", best one from Wikipedia. It begins with the text, without its title again and without notices. **Show all** has the rest.
2. Ask for the result of a game last night. Is the card right, and does it name its site? No line such as "2 web results." stands below.
3. "Will it rain today?" and "find a gas station near me". Android asks for your position once. Compare with another app.

### 7. The simulated car (5 minutes)

Settings → Health → Developer tools → **Simulated head unit**, **Connect compact**, and once **Connect without touch**, which has a knob.

1. Open Talk on the car display. The examples fit whole and nothing scrolls. With the knob, no press lands on something you can't see, and what is lit can be read.
2. Ask for something that needs a yes. The card is only as big as the question, and the answers are in sight, also with the largest letters. Is there still enough of the app behind it to drive by?
3. Open an app that isn't installed any more, and a message whose app can't show in a window. Each says why, in letters you can read from the driver's seat.
4. Let a timer ring there. Its panel stands beside Talk and doesn't cover its buttons.

**At the end:** `python3 tools/assistant_log.py pull` and `show` list every request and why it went as it did. Then turn the recording off, delete it, and put back your layouts, settings and permissions.

## An hour with a car

**Before you start,** at home

- An Android phone or tablet with a debug build and App windows on, and everything under **Ready for the car** allowed. For step 6 a phone with a SIM and a second phone of your own.
- A certificate and key the car accepts. **Without them step 1 ends with L05 or L06.** That is a result too: note the code and stop.
- Somebody to come along. **Stay parked, except in step 5. There the passenger does everything and writes it down.**
- Turn on **Record what happens**, and make a saved layout with a map and music.

### 1. Plugging in (10 minutes)

1. Open Settings → Car display and note what its checks say. Plug in. Which app opens, and what do you have to press? Choose Autobahn, **Always**.
2. Is there a picture? If not, note the code and go to [Car over USB](#car-over-usb).
3. The phone asks whether this car may be used while the phone is locked. Did you find that question? Say yes.

### 2. Picture, touch and keys (5 minutes)

1. The car's row in the list of cars → **Picture and touch** → **Check the four corners**. Is the white frame whole?
2. Tap in an app, drag a line between two windows, go to another set. Then the same with the car's knob and keys, if it has them. Did you miss Back or Last set?
3. Can you read everything from the driver's seat, by day and at night?

### 3. Talk in the car (10 minutes)

1. Press Talk on the display, then the voice key on the wheel. Say "what time is it". Does it hear you through the car's microphone, and does the answer come from the car's speakers?
2. "What can I say?" It answers in two sentences and shows three examples. Press one: the answer is spoken.
3. Say "take me to", wait a second, and add a place. It is one request.
4. "Close everything", and answer "no" when you hear the sound. Then "exit": is the way back that it names right?
5. Turn on the radio, then music on the phone. Both get quieter while it speaks, and come back.
6. "Louder". Is it louder in the car?

### 4. The phone in a pocket (10 minutes)

1. Lock the phone and turn its screen off. Ask three things. Nothing may appear on the phone.
2. Unplug, wait, plug in with the phone still locked. Does the car work at once?
3. Choose **Lockdown** in the phone's power menu (Android's lock screen settings have a switch that shows it). The car display closes within a second or so and stays closed until you unlock.
4. Open something that can't be shown in the car. It says why, and the phone stays dark.

### 5. A drive (15 minutes, the passenger)

1. Before you go: "remind me to look at the tires when I park", and "open music whenever I park".
2. "Take me to …". The map opens on the car display. "How long until we arrive?", "what's my next turn?", "avoid tolls", "find coffee on the way", "add a stop there".
3. At speed, ask five things, one with a pause. Note what was cut off or misheard.
4. "How much fuel is left?" Compare with the dashboard.
5. Stop at a light. Neither the reminder nor the automation may come yet.
6. "Stop navigation."

### 6. Messages and calls (5 minutes, parked)

1. From the second phone, send a message. "Read my messages". "Reply that I'm ten minutes late", change the text by voice, say yes. Did exactly that text arrive?
2. Call the phone. Press Talk while it rings and say "answer", then "hang up". Did it hear you? What does the ringing call look like on the display?
3. "Call …" the second phone. Whose speakers and microphone does the call use?

### 7. Parking (5 minutes)

1. Park. The reminder comes once, and Music opens once.
2. Set a timer for one minute, with the phone locked. It is heard in the car and not on the phone.
3. Pull out the cable. On the phone ask "why did the car disconnect?" and, from some steps away, "where did I park?"

**At the end:** pull and delete the recording as above. If the car showed a picture, a [log of its gear reports](#gear-reports) helps most.

## Phone

**Talk on a phone** hasn't been looked at since it changed. Hold the phone on its side: with an answer there, the text field is a button beside the microphone. Press it: the keyboard opens and what you type can be seen. Look at the
buttons around the microphone in the largest letters. Then call the phone with Talk open, and look at the panel of the ringing call.

1. Debug build, bench wide, compact and real-shaped: picture stats, counter taps, Back/Home/Talk (real-shaped: Talk
   opens once per press with no release), 10 connect/stop cycles, resource counters back at 0.
2. Instrumented suite on the phone, twice: `-e headUnit bench` and `-e headUnit real`. Record which encoder was chosen
   (`OutputMarks.encoder`, hardware?) and its refusals, that `streamVerified` is true (Baseline SPS at the frame size),
   and the timing JSON. An L09 "This phone couldn't make the picture" here is a finding about the phone's encoder.
3. Secure PIN lock and power key during a bench session: `displayPaused`, frames, taps; then screen on.
   Then with the simulated car allowed while your phone is locked, in a build that lets apps go on there (`apps = flowOf(true)` in `AppContainer.carWhileLocked`; 0.1.0 doesn't), and Clock's
   stopwatch and a map in the car's windows:
   - Screen off, then on at the lock screen: both go on, and take a tap, a drag and two fingers. How long do they stand still, and is
     anything black? Does the phone show only its lock screen, stay dark while you touch the car, and get warm?
   - Unlock once with a fingerprint only, lock, wait past the screen timeout. Repeat with Smart Lock on.
   - In a text field: does the keyboard open in the window, never on the phone?
   - Lockdown from the power menu; five wrong PINs; **Find my device**, lock. Each: does it end within about a second?
   - Unplug while locked and dark, plug in again without unlocking: everything works at once. With **Unlock your phone each time you
     connect** on, and with a car that isn't known, the car display shows only "Unlock your phone", and Talk's key does nothing.
     (`DeskReceiver` starts behind the lock with `--ez locked true`, and as another car with `--ez other true`.)
   - Restart the phone: nothing before the first unlock, then as before.
   - The car on its cable, another app in front on the phone, nobody touching it for longer than its lock timeout: does its screen stay on, and do the apps in the car go on? Does the phone charge from this car at
     all? Then turn the screen off by hand: they stop. How warm does the phone get in an hour?
   - Lockdown in a car that is allowed, one that isn't and one not answered for: does each close as a whole within about a second? Unplug, plug in, stop the
     companion: does it stay closed until the phone is unlocked?
   - Turn the screen on, wait 15 s on the lock screen, then unlock: do the car's windows show their apps again at once? Before 2026-12-30 they kept saying "Unlock your phone" until the screen went off
     and on: Android left Autobahn out of the word that the phone is unlocked (`USER_PRESENT`, from SystemUI). Look for Autobahn under it in `adb shell dumpsys activity broadcasts history`.
   - Lockdown, unlock, screen off at once: do the windows in the car stay alive, or go black?
   - After an hour of this, and after a long drive: does a swipe on the phone's lock screen still open the PIN screen, with one clock? On the emulator an earlier build got
     [stuck there](evidence/windows/emulator-api37-20261230-known-cars/README.md#the-lock-screen-that-no-swipe-opened) until a restart. With no car connected and no window open,
     `adb shell dumpsys activity service com.android.systemui/.SystemUIService | grep 'PerDisplayRepository(displayId='` must name display 0 only. Any other number was left
     behind, and the next lock may get stuck. A maker's own SystemUI may not print this.
   - An app that asks for a permission, one that opens Settings, one with a lock of its own.
   - `adb shell dumpsys SurfaceFlinger --display-id` and `adb shell dumpsys input` afterwards: no display and no "Autobahn window" is left.
4. Kill the process mid-session: notification gone, microphone not reopened, next attach starts cleanly.
5. Notifications: the prompt appears only on the Car screen page (turn on, or Connect via USB); deny it: the page
   says notifications are off and offers to turn them on, "Connect via USB" still starts the service, **Stop car
   display** works.
6. Car screen page with stock Android Auto installed and no cable: the page says to plug in, and "Connection help" names
   Android Auto and how to clear its default. "Connect via USB" in there ends as "No car found". With Android Auto set as
   default for a desk unit, "Connection help" and the L01 after a look say the same.
7. With a desk USB head unit: chooser text, Always, L01 (declined), L02 (denied; and unanswered for a minute: "No one
   answered the USB prompt"), L03 (silent). After an L02, "Connect via USB" asks again without a replug. After **Stop
   car display** with the cable still in, the page says to unplug first, and "Connect via USB" under "Connection help"
   ends as "Plug in again". Detach during the permission prompt (no L02, nothing left registered), 10 replugs.

## Car over USB

[The hour with a car](#an-hour-with-a-car) comes first. This is for when the connection fails, and for a proper series of measurements. These are the points where a USB connection is most likely to fail, in order.

1. **Which app Android hands the car to.** On a stock phone Google's Android Auto declares the same accessory; if it is
   the default ("Always") Autobahn never gets the car (L01; the pre-flight names it before the drive).
2. **Starting the service from the attach activity** while the phone is locked or asleep (Android 12+, OEM rules): a
   refusal shows as an L01 "Android didn't let Autobahn start" instead of a crash.
3. **USB permission** (normally granted by choosing Autobahn in the chooser): L02, or "No one answered" after a minute.
4. **The car starting the protocol** on the opened accessory (projection enabled in the car): L03.
5. **The certificate.** None set up: L06. One the car doesn't accept: L05.
6. After the handshake (not reachable without 5): the car may show its own screen first ("Connected. Waiting for your
   car to switch back.", no deadline); the phone's hardware encoder must give a Baseline stream at 1920x1080 that the
   car decodes (L09 when the phone's stream is refused before sending; L10 when the car never acknowledges); touch, keys
   (Talk as a press only is handled), microphone (acknowledged under the car's session number) and reply audio.

Steps:

1. Stock settings, Android Auto installed: open the Car screen page first and record the pre-flight (Connection details,
   Checks); plug in; record which app opens, every prompt, the code shown.
2. Choose Autobahn (Always): record the explanation code and marks; without a certificate the car accepts, expect L06 or L05.
3. With a certificate the car accepts: does a picture appear, after the car's own screen if it starts there? Car page, the
   car's row, **Picture and touch**, **Check the four corners**: is the white frame whole, and what does the check say? A
   car without a touchscreen shows only the frame. Then taps in an app; Back; Home (press Apps if the car has no
   Home key); is Back on the edge needed, and is Last set missed ([open question](../DECISIONS.md#14-back-in-the-car)); Talk (a press with no release must act once; a second press two seconds later acts
   again).
4. Reply audio and microphone, including Talk during a reply; Stop releases both.
5. Stop from notification and app; unplug during startup and during the USB prompt; 10 replugs.
6. PIN-locked phone in a pocket, screen off, during projection, with the car [allowed while locked](#phone) and not. The first connection:
   does everybody find the question on the phone? Then start drives with the phone locked: does the car work at once, every time? If it asks again,
   something it is known by changes. Which one? Compare two drives, before and after an update of the car, over a cable and over wireless.
   With a second car of the same kind: is its certificate the same, and is it asked about as a new car?
7. Reboot, unlock, plug in.
8. Ten reconnects per phone, car and transport, one of them after a reboot.
9. Timing, once the steps above pass: 30 cold (fresh process) and 30 warm sessions per configuration. Measure from the
   version request to the later of the first acknowledged picture and input bound, then check a counter tap. The targets
   for p95 are under 3 s cold and 1.5 s warm. Report failures apart from the median and p95. `ATTACH` is when the app saw
   the cable, not when it was plugged in, and an acknowledgement proves neither a decoded picture nor a working touch.

For every run record the build, Android version, phone and car model, receiver firmware, prompts, transport, stage or
code, and times. Leave out identifiers, credentials, audio and screenshots. Without a certificate the car accepts, stop at the
first blocker: L06 when none is set up, L05 when the car rejects it. Repeat with a second phone family and a second car.

## Car over wireless

Turn on App windows first. Stay in Park with the phone unlocked and USB unplugged.

1. Turn on Bluetooth and Wi-Fi, stop any other projection and enable wireless Android Auto on the car if available.
   In **Settings → Car display**, turn the car display on and import a certificate the car accepts under **Certificate**. Tap
   **Connect wirelessly** (**Other wireless options**, then **Another car**, once a car has worked before) and grant the
   requested permissions: precise location up to Android 12L, nearby devices from Android 13.
2. If the car is already paired, select it directly first. If it only offers audio, compare a fresh pairing. This loses
   the saved pairing, so do it only if that is acceptable: forget it on both sides, put the car in Add phone mode and
   tap **Pair a new car** in Autobahn. Confirm the matching codes in Bluetooth settings, check what the car offers
   and return within two minutes. The temporary SDP record is a [compatibility experiment](../car/PROVENANCE.md), not a change
   to the tablet's Bluetooth device class or hands-free profile. The picker reports Android's cached view of the
   **car**, not the reverse. Select the car even if it is under **Other paired devices**, and approve its Wi-Fi if
   prompted.
3. In **Connection details**, note the last stage or error code, not device names, addresses or credentials.
   If the dashboard appears, try a counter tap and Back.
4. Tap **Stop car display**. Check that projection ends and stays off until you select the car again. Retry with
   **Connect to** and the car's name. Also stop during setup, where the button says **Cancel connection**. Stop before
   plugging in for the USB check.
5. Under **Other wireless options**, forget the car: it asks first, and **Connect to** is gone afterwards. Remove the
   certificate and check that connecting, pairing and forgetting are still offered, and that the page asks for a
   certificate.

Then run each of these once, still parked:

- **Refusals and Stop.** Cancel the picker, deny each permission, decline the Wi-Fi. Stop during Bluetooth, the offer,
  the approval, TCP and streaming, from the app and from the notification, and once with notifications denied. After each,
  the phone's own network returns and no prompt, notification, audio or microphone is left after 100 s.
- **Losses.** Drop Bluetooth before and after the phone joins the car's Wi-Fi: only the first may end the attempt. Drop
  Wi-Fi while streaming: at most three reconnects, then "Connection lost", with the microphone closed throughout.
- **Changing over.** Plug in a cable during setup and during streaming: wireless goes on until **Switch to USB** is
  tapped. While USB is connected or asking for permission, no wireless session may start.

The check fails if two sessions ever hold the connection, anything starts late, a resource is left behind, or wireless
starts without a user action.

## Gear reports

Park the car, connect, and log with timestamps taken at receipt. Replace the values with synthetic data in anything you commit.
Record:

1. Which sensors the head unit offers and accepts, especially **speed** and **driving status**. The movement rule needs one.
2. Every gear message, including **none at connect**.
3. Every other sensor message (speed, restriction flag, anything else) and its interval, plus the interval of the link's own
   traffic.
4. A shift to Drive and back to Park: exactly when each gear message arrives, whether it **repeats**, and for how long.
5. What arrives while parked for ten minutes, in particular whether **speed or driving status keeps arriving, and at what
   interval**. That decides whether the 10 s movement-data limit keeps its Park.
6. What `monitor.recheck().gear` says at each step.

This confirms or refutes `on_change` and gives us a fixture to replay. It also shows whether the car's other traffic is
frequent enough for the learner, the 2 s liveness window and the movement-data limit.

## Home and app windows

Use a parked, unlocked test device with a layout you can throw away. Install the debug app and the probe, and start the
companion. Don't use real accounts or messages. Record sizes in dp, display numbers, generations and counters, not
screenshots or text.

1. **Sizes.** Try about 360 × 640, 800 × 360 and 1024 × 600 dp with the edge on every side, with a turn, a song and a message on it, and
   large text. The six places must never overlap or move, and every app and set must be in reach.
2. **Going back and forth leaves the sets alone.** Note the revision and Undo. Go between two sets with Last set, along the edge and in Apps.
   Check that Undo hasn't changed, and that an app that is in both has one display.
3. **Sleep.** Count probe taps, go through two other sets and come back. The task and counter should be the same, and the window should show
   the probe's last picture until it draws. Type one character into each of two apps. Cover the probe with its own app info, then tap Back
   to app. Close the probe in Apps and check that its task goes once Undo is gone.
4. **Session cleanup.** Pause Home, lock, change user, disconnect and restart the process, one at a time. No old history or action
   should come back. Then lock the device or turn off notification access during a touch, a switch and a pending
   notification. Nothing should open late.
5. **A real notification** (Android 12+). Allow notifications for the probe. In Autobahn, turn on **Show notifications in Autobahn**;
   in Android's Notification access settings, allow **Autobahn notifications**. In the probe, tap **Post test message in 8
   seconds**, return to Home, and open the notification within 60 s. The marker must say **Thread 42** and the display
   number of the intended window, or 0 for the phone. Repeat with the probe already on screen, in another set and
   closed. Then dismiss, repost, mute, turn off access and lock while it starts. Put the permissions and layout back
   when you're done.
6. **Endurance.** Do 100 rounds of open, resize, swap, close and restore at each size, then leave it connected for hours.
   Every tenth round and at rest, record memory, threads, open files, frame gaps, heat and failures. The acceptance
   scenarios are in [STATUS.md](../STATUS.md#acceptance-tests).
7. **Nothing opens on the phone from the car display,** wide and compact, by touch and with the knob. Try an app that forbids being shown, one that asks for a permission first, one that
   isn't installed, and a notification whose app can't show in a window. Each says why and has something to press, Back works, the notification is still in the list, and the phone's
   screen stays as it was. Look at the message that can't be opened: nobody has. Then answer a call: does the calling app come up on the phone?

## Automations

Use rules you can throw away.

1. Turn on a rule that runs when you park. Drive, stop at a light, lose the signal, park and stay parked. It should run once.
2. End the app just before and just after a rule runs, reboot during a cooldown, fill the storage, take away a permission and
   unplug while connecting. No rule may run twice or open something in the wrong window, and the Automations page should say
   what happened.
3. Ask for one by voice that does three things, on the phone and in the car. It is on at once and the answer says what it does. Change its time by voice, then say "undo that": the old time is back.
   Import one from a backup: that one waits for your approval.
4. Make one for one time. It runs, then says Paused. End the app while it runs: it must not run again.

## Assistant and voice

Use a debug build unless a step says otherwise, and a provider you have set up yourself, with a spending limit.

### Speech and sound

**Without a car, a key or anybody speaking.** The device's speech engine makes a sentence, and its recognizers get that the
way they get a car's microphone. Nothing is played or recorded. Use an Android 13+ device with English speech recognition and an English voice, unlocked.
Build `:assistant-android:assembleDebugAndroidTest`, then:

```sh
adb install -r -t assistant-android/build/outputs/apk/androidTest/debug/assistant-android-debug-androidTest.apk
adb shell am instrument -w -r -e carSpeech true -e class dev.quantumbagel.autobahn.assistant.android.audio.CarSpeechDeviceTest dev.quantumbagel.autobahn.assistant.android.test/androidx.test.runner.AndroidJUnitRunner
```

Expect `OK (5 tests)`; the one for `service` may be skipped. Add `-e words "No."` to `#aOneWordAnswerIsHeard` to see whether this recognizer hears a lone "no" ([the tablet's
doesn't](evidence/assistant/tab-s11-api37-20261230-voice/README.md)). For each, keep `outcome`, `right`, `wordMs`, `quietMs`, `closedMs` (about 1500, and 7000 for `silence`), `stretchMs` and `answerMs`. `PERMISSION` for `service` says nothing
about the app: this test package has no microphone permission, on purpose.

Then the whole chain, still without a car or anyone speaking: [requests by voice](../tools/README.md#requests-by-voice). It operates the real apps on the device.

**In a car,** on Android 13 or later:

1. **Its microphone.** Press Talk and say nothing: "Didn't hear anything." after about 8 seconds. Dictate a reply to a message: it uses the same path. Repeat at 100 km/h, spoken by a passenger.
   - The phone's microphone must not be used: `adb shell dumpsys audio` lists no `MIC` source for Autobahn during the Talk, and the last access in `adb shell cmd appops get dev.quantumbagel.autobahn RECORD_AUDIO`
     doesn't change.
   - Repeat with the on-device recognizer off (Android's settings, system, languages, on-device recognition), to see whether the installed service honours `EXTRA_AUDIO_SOURCE`. If it records from the phone, note that
     for each recognizer.
   - On Android 12, Talk in the car says "Your car's microphone needs Android 13 or later." In a car without a microphone it says "Couldn't use your car's microphone."
2. **Its speakers.** The voice is the one chosen in Settings. A reply over 4000 characters (ask for a long story) plays to the end, without a gap or a click between two sentences. While it speaks,
   `adb shell run-as dev.quantumbagel.autobahn ls cache/assistant-tts` lists at most one `reply-*.wav`; after it, none.
3. **While somebody calls** or music plays: Talk stops for a call, and the last word of a reply isn't cut off by the radio coming back.
4. **Without the microphone permission,** never asked before: Talk in the car says once where to allow it, and nothing appears on the phone.

**On the phone and in a car:**

5. **After a question.** Answer when you hear the sound. Does it hear the end of its own question? Then talk to somebody else (it asks once more and stops), press Talk just as it opens, and have a phone call come in while it asks.
6. **While it works.** After 1.5 s a soft note repeats every 2 s. In an app it says "This takes a moment." once, then nothing for 30 s. Stop silences it at once. The music gets quieter once, not with every note. With **Talk sounds** off there is none.
7. **"Go on".** Press Talk in the second sentence of a long reply, then say "go on". It continues where it was cut off.
8. **Names and languages.** Ask for an app with an unusual name five times, once with it already open. Choose another language under **Language you speak** and ask in it.
9. **No language model on the phone** (Android 12+): the first Talk still hears you, and then says that the installed service recognizes speech.
10. **Background phone microphone.** With the phone locked and Talk pressed on a simulated car: does recognition hear anything, or fail with a permission error?
11. **False starts.** Get agreement from everyone whose voice will be picked up. Cover quiet, road noise, a change in noise, pauses inside names and a passenger talking. Record false starts and cut-off words.
12. **Said unasked.** Settings, Developer, **Say something unasked**, **However late**. Within 5 seconds, one try each: do nothing, start music, press Talk and speak, have a message read, call the phone. It must never
    talk into Talk or the call. Press Talk while it speaks: it stops for good.

### Messages and calls

This has only run [on an emulator](evidence/assistant/emulator-api37-20261230-people/README.md), without a microphone. Use a phone with a SIM, your own second phone and contacts made up for this, never anybody else's. Allow the rows on **Ready for the car**. For a copy installed from a file, note what Android
shows for text messages before and after **Allow restricted settings**. Then on the phone and in a car, with the phone open and with it locked in a pocket:

1. Have messages from two apps waiting, **then** start Autobahn: they are listed without a banner. "Read my messages", "next", "all of it", "stop". Do pictures and voice messages have a word? Which apps offer a reply, and which don't?
2. Reply, change the text by voice, say yes. Again, while a new message comes in during the question, and after the notification was swiped away.
3. "Text … that I'm outside": one part, three parts, airplane mode, two SIMs. The words have to match what happened. The message has to stand in the messages app.
4. "Call …" with the phone open, asleep and locked: does `placeCall` start it, and does it use the car's hands-free? Then "hang up", by voice and by the card.
5. While it rings, press Talk or the wheel's voice key and say "answer", then "decline" on another try. If the microphone hears nothing, note what Talk shows. Also with a WhatsApp or Signal call, and during a call for "hang up".
6. "Call back who I missed", for a contact and for an unknown number: is the right one named?
7. "Call 911" **with airplane mode on and no intent to press the button:** the dialer opens with the number and nothing is dialed. Locked, or from the car, it only says so.
8. In "When to ask", turn off the question for messages and calls: it says who and what, waits five seconds, and Cancel, the knob, and Talk with "stop" each end it.
9. In a chat inside WhatsApp, Signal and Telegram, on a phone and on a tablet that shows list and chat side by side: "write … here and send it". The question has to name that chat and the whole text.

### Screens and settings

1. **Ready for the car,** with a copy installed from a file and no permission given: a card each for Talk, contacts, calls, text messages, the calendar, using apps, the weather and places, and Do Not Disturb, and one for music,
   your route and messages. Refuse the microphone twice: the card says that Android doesn't ask again, and App info opens. For music: the list opens, Autobahn is grey, come back, allow restricted settings in App info, try again.
2. **Privacy.** The service's name is right, also for a server of your own. With a Google address the note about the free tier is there, and in the setup too. Turn **Places and route** off and ask for a café: the card shows, the
   answer is read out, and "take me to the second one" goes there.
3. **Every card on the phone,** and each assistant page on a phone on its side.
4. **A device that used Gemini Live** before it was removed: Settings, Assistant says once that the voice service is gone and its key was deleted, and
   `adb shell run-as dev.quantumbagel.autobahn ls no_backup/assistant` lists no `vault-gemini_live_key.bin`.

### Inside apps

1. **A touch of yours stops it.** Start a run on an app opened full screen and touch it. Repeat with the app in a window. A browser writes into its own address bar as it starts: that must not stop the run.
2. **Apps made for televisions,** whose buttons offer no click: a tap lands in the middle of what was named, also after the window was resized.
3. **The accessibility service.** Install the same build over itself a few times with Autobahn in front (`adb install -r`). `adb shell dumpsys accessibility` may show the
   service under "Binding services" at first. With App windows on it should be under "Bound services" a few seconds later, and other services on the list must stay as they were. With App windows off, Ready for the car says to turn it off and on again.
4. **Saved workflows.** Run the offline S27 method [here](../assistant-android/README.md#saved-workflows) with the real service. On a short display and with large text, the recording controls and the whole confirmation must be in reach
   of touch and knob. Stop during a pending edit: the dashboard and the saved names are as before.
5. **"Which apps do I have?"** gives the same list as Home's app picker, minus Autobahn.

### Route, places, weather and parking

1. **Map apps.** With Show the next turn on, try Google Maps, then Waze, OsmAnd and Organic Maps. Write down each app's notification in words of your own: its three lines and its buttons' labels, also in another language.
   - "What's my next turn?", "When do we arrive?" and "How far is it?" match the map.
   - "Add a stop at" and a place you found: the reply names the stop and the destination, and Google Maps guides to the stop first, without a press.
   - Start a route by hand in the map app, then ask for a stop. It must ask where the route ends, and the route must go on meanwhile.
   - "Stop navigation" ends it within 4 seconds, or Autobahn says that it couldn't.
   - "Take me to my next meeting and get gas on the way", with a route running and without one. Then "undo that": the route from before is back, or the new one ends.
   - "Use Waze for routes", start one, uninstall Waze, start another one.
   - With the places service off and a route running, "find a gas station": does the map app keep guiding?
2. **Your position,** on Android 14 and later, once with approximate and once with precise location.
   - Fresh install, no permission: on the phone Android asks in place. In the car it is said once, and nothing appears on the phone.
   - Allow it, plug in with the phone unlocked, lock it, ask for the weather. Then plug in with the phone locked from the start. `adb shell dumpsys activity services dev.quantumbagel.autobahn` shows the
     service's types: `location` must be among them in the first case. Write down the second. The car session must start in both.
   - Turn location off in Android, and take the permission away during a session: the session goes on.
   - Set up wireless on Android 13 or later: Android asks for nearby devices and never for location.
3. **Places** without a service of your own: a gas station, a pharmacy that is open, coffee on the way, a shop by its name, a restaurant by its cuisine, in a town and in the country. Compare with the map app. Then in another language, and
   without a network. "Which one closes later?" uses the list without another search, and unknown hours don't win.
4. **Weather** for here, a town, home and a trip of more than 30 km. Compare with another source, and press the source line on the phone's card. Look for a place with an official warning and ask there.
5. **Parking.** Allow precise location and turn on **Remember where I parked**. Drive, stop at a light, park, unplug: the time and distance are right, and **Show the way** opens a walking route. Park in a garage without reception.
   Unplug while moving: it says that it doesn't know. Do it with a car that doesn't report Park.

### The web

Set up search on Settings, Assistant, Search, once with a Claude or OpenRouter key and once with Tavily: one button, and a real result.

1. A team's last result, a game that is on now, one next week, and the news about your town. Compare each card with the site it names: the score, "Final" or "Going on", the time. No card is right where the page isn't clear. A wrong one is a bug.
2. "Sum up the second one", "read it to me", and a link you say yourself. Try a newspaper, a page that needs scripts and one behind a paywall.
3. **Open** on a card on the phone, with the browser already in a window, in another set and not open at all. Does the page come up in that window, in the same browser task, and does it stay? Try Chrome and one other browser.
4. In the car: all of 1 and 2 by voice, then by touch and by the knob alone. A press on a result reads it, and **Show all** has the whole text. There is no **Open**.

### Calendar

Nothing here has been tried on a device. Use a test account with two calendars, a weekly event, an all-day event, a declined invitation, one with a guest and one somebody else set up.

1. Compare "what do I have this week" with the calendar app. The declined one is missing, and the all-day event is on its own day. Change the phone's time zone and compare again.
2. Add an event, move it, undo another one. Check each in the calendar app, and on the web after it has synced.
3. Move and delete one time of the weekly event. Only that one may change, also after it has synced.
4. "Take me to my next meeting" with an address, with "Room 4" and with a video link, in the car with the phone locked.
5. Take the permission away. In the car it says where to allow it, once, and nothing appears on the phone.

### Timers, reminders and lists

1. **Screen off, Autobahn swept away.** A timer for two minutes rings within a second or two with the phone's alarm tone, a voice says
   which one, and the notification has Stop and 2 more minutes. Leave it: it stops after two minutes and leaves a notification. On
   Android 17 look in `adb logcat` for `AudioHardening`: no line may name Autobahn.
2. **After an hour asleep** (`adb shell dumpsys deviceidle force-idle`), and with the phone on silent.
3. **Restart the phone** with a timer and a timed reminder waiting. Unlock it once. What passed meanwhile is told as late, the rest comes on
   time. Then change the time zone and the clock: a timer keeps its length, "at five" stays at five.
4. **In the car** the panel answers to touch and to the knob, and the first turn of the knob only lights a button. Pressing Talk ends the ringing. "Stop", "done" and "later" work by voice.
5. **During a call and with music:** nothing rings into the call, and it comes right after. Music goes quieter and comes back.
6. **"Wake me at seven"** with Google's, Samsung's and another clock app: is the alarm there, and does the reply say that it is? With an earlier
   alarm set, it should say that it can't see.
7. **Notifications refused:** the first timer asks on the phone. After a no, the reply says it once and Settings, Timers and lists offers it.
8. **An alarm tone from a removed file or card,** and no offline voice installed: the other of the two is still heard.

### The phone and Autobahn

1. **Volume,** on Android 16 and 17, on the phone, in a car with music over Bluetooth, and with the phone locked: "volume to half", "mute", "unmute". Does the car follow the phone's volume or keep its own? What is said must match what is
   heard. With the phone muted, Autobahn's voice in the car is as loud as before.
2. **Do Not Disturb** on and off, also when the phone's own switch or a schedule turned it on. The flashlight, with the phone locked. "Brighter" on the phone, then move Android's own slider: that one must win.
3. **"Only calls for this drive",** then have a message, an alarm and a call come in. Disconnect: messages come up again.
4. **"Exit"** on a cable and without one. Does its last word come through?

### Provider, cost and recordings

1. **With your own key:** streaming on and off, a wrong key (the sentence for it is shown and said), a model without tool support, Stop during a streamed reply, airplane mode during a turn, **Test tool calling**.
2. **Cleartext only to loopback.** In a debug build, `http://127.0.0.1:<port>/v1/chat/completions` served on the phone (or with `adb reverse tcp:<port> tcp:<port>`) passes the test, and `http://10.0.2.2/...` is refused.
   A release build refuses any `http://` address with "This version of Autobahn refuses plain http addresses."
3. **Cost and time:** see [what to measure](ASSISTANT_EFFICIENCY.md#what-to-measure-live).
4. **Record what happens** for ten minutes, with an app it operates. Touch that app while it works. Then `python3 tools/assistant_log.py pull` and `show`: every turn is there, a touch says which event it was, and nothing Autobahn did
   itself counts as one. Say a made-up password and open a page to pay on: neither is in the file. Share a recording with a mail app, delete them, and look with `run-as` that both folders are gone. Kill the app in the
   middle of a turn: the file ends there and can be read.

## Android without App windows

This covers what Android allows without App windows. Repeat on at least two stock retail phone families (for example one Pixel-class and one other-OEM skin) and on Android 10, 13,
15 and 16 or later where available, with the real targets installed: a clock, Google Maps or Organic Maps, Amazon Music, Moonfin
(`org.moonfin.androidtv`).

Highest value first:

1. `E2/own-display-presence` and `E2/clock/*`: does the "first window is refused" result hold on retail builds, and on Android 10 to 12?
2. `E2c-scvh/direct-default-display`: a real finger on a real touchscreen over the cooperating pane; then keyboard in the pane.
3. `E3/amazon-music`, `E3/moonfin`: does the real app accept our `MediaBrowser`, and does `search` return results with playback left alone?
4. `E4/*` for each installed target on phone and tablet: does the system split, and how does the device vendor treat `FLAG_ACTIVITY_LAUNCH_ADJACENT`?
5. `E5`: Android's widget approval dialog and what the bound widget does when tapped.
6. Lock-screen behaviour of everything (not tested even on the emulator), voice operation, process-death restoration.

**How.** `:labs` is not part of the app. Its test package holds `LabsRunnerActivity`, which runs the suite as a normal app but
has no launcher icon, so starting it takes `adb`:

1. Build and install `:probe` and the `:labs` test APK ([Reproducing](COMPATIBILITY.md#reproducing)), both from the same checkout: the probe's
   control permission is `signature` level, so they need the same key. Install the real target apps from their store.
2. Unlock the phone and run
   `adb shell am start -n dev.quantumbagel.autobahn.labs.test/dev.quantumbagel.autobahn.labs.LabsRunnerActivity`. Leave it alone
   for about two minutes, and tap the large blue counter panel once when it fills the screen.
3. Pull `labs-ordinary.json` from that package's external files directory (`files/labs/`). Keep it with the Android version,
   build fingerprint and device model.
