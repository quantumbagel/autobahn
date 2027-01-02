<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# What's been tested

Here's what we've seen work, and where. [Status](../STATUS.md) has the short version. Last updated 2027-01-02.

Nearly everything below ran in one of three places:

- Automated tests on a computer. The car, the apps and the AI model are stand-ins, so these show that our code does
  the right thing with an answer. They can't show that a real model or car gives that answer.
- Emulator: Android 17, and where it says so, Android 13 to 16.
- Tablet: a Samsung Galaxy Tab S11 with Android 17 and real apps.

On 1 January 2027 the tablet also had its first hour with a real car, [a 2026 Honda Accord](#in-a-real-car). Everything else
about cars is from a simulated one. One phone had a short try, without a car. It's under
[Problems we've seen](#problems-weve-seen).

## Features

An empty cell means that nobody has tried it there.

| Feature | Automated tests | Emulator | Tablet |
| --- | --- | --- | --- |
| Install, first start, update, restart | Partly | Yes, the release build | Signed updates with Shizuku |
| Starting App windows | | From a computer | With Shizuku |
| Apps side by side, resizing, sets | Partly | Yes, also Android 13 to 16 | Amazon Music, Google Maps, Moonfin, Clock, Calculator |
| Typing in an app | | Files and our test app | Our test app |
| Picture, touch and sound in a car | Yes | Simulated car | Simulated car, 1080p at 30 and 60 fps |
| Using the car's knob | | Simulated car | |
| A cable or wireless connection to a car | Only the setup messages | | Both, in a parked Honda Accord |
| The apps' sound in a car | Yes | | By cable, in the Accord |
| The song, turns and calls on the car's own display | Yes | | Covers and the direction of turns, in the Accord |
| A car that's allowed while the phone is locked | The rules | Yes, with a real PIN | |
| Parking and automations | Yes, whole drives | A simulated drive | |
| Arranging apps by voice | Yes | Yes | Yes |
| Using an app by voice | Yes | YouTube, Chrome, Google Maps | Amazon Music, Chrome, a media app |
| Starting and ending a route | Yes | | Google Maps |
| Next turn, arrival, stops, tolls | Yes | | |
| Searching for places in the map app | Yes | | |
| Messages and calls | Yes | Android's own apps, no microphone | |
| Calendar and reminders | Yes | A made-up calendar | |
| Timers and alarms | Yes | Android's clock app | |
| Web search | Yes | | Made-up results |
| Weather, saving places, memory, car data, volume | Yes | | |
| Copying your setup to a new phone | Only the list of files | | |

## Dashboard and App windows

On 2 January 2027 we compared `62b3928e` with working builds leading to `3d73c6a3` on the
Android 17 headfake emulator. We recorded opening and interrupting Apps, visiting sets, notifications, Settings,
resizing, arranging and Undo at normal speed and 5× slower. The old build missed the Undo step
twice in the slow layout run. The changed build finished both speeds. In the first comparison
Undo briefly exposed blank windows. After taking a picture before the resize, both windows kept
their contents during the return. We also tapped where a close button had been during an exit.
Clock closed on the old build and stayed open with the change.

On a 400 dp wide phone layout we opened the grid with both left and right buttons. We also
checked bottom buttons in landscape. We removed Files from a set, closed the last window and
reopened Files from **Open**. We also recorded opening and closing Apps on the simulated car
at both speeds with the final app code at `3d73c6a3`. These checks don’t measure frame timing
on a tablet.

The reply, player, route, knob and automation regressions use synthetic inputs. They include
a replacement conversation, cancelled playback, a different route during confirmation and a
late Undo. We didn’t make a call, send a real message or try a new drive for these checks.

On 2 January 2027 we compared `fd0e2177` with a working build on an Android 17 emulator. We recorded
launches and set switches at normal speed and 5× slower. A test pattern shifted six pixels sideways
after its first frame on one launch. With the change, Android reported that it skipped the task
animation, and the pattern stayed centred as the window opened.

We also tried a test app marked as a game that briefly zooms when it resumes. The returning preview
covered that movement. We haven't confirmed the result with Brawl Stars. With the same app in two
sets at different widths, switching back used the matching picture. A jump from the first set to
the third kept the middle set out of sight.

We reversed an app launch, opened an app from Open and cancelled a drag while arranging. The test
app received the next tap. Opening notification settings and going back no longer showed the
previous panel sliding off the screen.

One emulator disconnected before the layout check. A second run spent 8.5 seconds reading the
screen and missed Undo. The unchanged check passed on a fresh emulator after the build finished.

We updated the Galaxy Tab S11 from `0.1.0-rc3-sets1` to `0.1.0-rc3-motion1` (100021). The installed
APK matched the signed build and Shizuku reconnected App windows automatically.

On 2 January 2027 we compared RC3 (`4c430b43`) with a working build on an Android 17 emulator.
On RC3, pressing Back while dragging over another set could show a label for a window in one set
while showing a different set underneath. With the change we tried Back and a second finger on
Close. We kept dragging in the enlarged preview, dropped the app and reopened the set. The
placement survived an update. Cancelling left the original set in place. We also released during
the zoom. One Undo restored the previous set and its layout.

We also swiped between two sets where the same test app was 564 and 1,576 pixels wide. RC3 showed
its icon between the preview and the new frame. The working build kept the preview in both directions.
We reviewed normal and 5× slow recordings and reversed a swipe partway through. The test app's
white placeholder appeared in 12 frames at normal speed and 17 in the slow recording on RC3.
We saw none in either recording with the change. We haven't tried it with Amazon Music on the tablet.

In a separate experiment we asked Android to show the keyboard on the main display. A test app in a
small window received three keystrokes, but the keyboard covered the field at the bottom of the window.
With the keyboard in the window, Android reported its height and the field moved above it.

On 2 January 2027 we dragged Gallery between two previews on an Android 17 emulator. Before the
change it joined a neighbouring set. With the RC3 changes it landed in a set of its own between them.
Undo brought the original pair of sets back. We also used **New set**, the **+** between previews
and an app to get the same order. We checked the recordings at normal speed and 5× slower. At 5×,
reading the screen took longer than Undo stayed available. Sending the drag and Undo together
reversed the transition. The JVM tests cover all three button positions and a scrolled strip.

In Settings → Apps we turned on **Other apps** under **Pause when hidden**, chose **Keep running**
for Clock and switched it back to **Use default**. The JVM tests cover a change while a player is
already hidden and an app that's still visible on another display.

On 2 January 2027 we tried the unified window behavior on a disposable Android 17 emulator with
a working build based on `a2abf0dd`. Three test apps counted taps. We opened a pair, started a
new set with the third app and returned. All three took input. We pushed the second window out
of the first set and reopened it from Open. The app continued counting where it left off.
We reviewed normal and 5× slow recordings of that sequence.

A test video player opened from the edge over an empty dashboard. We removed it from that set,
opened it beside Clock and started playback there. Pushing it away left playback running. Closing
it paused playback. The test app reports playback without sound. This hasn't been tried with live
YouTube or Colorful Stage.

We also pulled out the player beside Clock, opened the test map from the next turn and opened
a message thread from a test notification. Files then got a separate set. Last set brought all four
windows back, including the thread.

We installed `0.1.0-rc2-dashboard4` (100018) over dashboard3 on the Galaxy Tab S11 with Android 17.
The installed APK matched the signed build. Shizuku started App windows and the helper connected
automatically. We left the tablet's data intact. The earlier recordings below used the previous window rules.

On 1 January 2027 we tried the new launch rules on disposable Android 17 emulators, with a working build
based on `a2abf0dd`. Clock stayed in its set when we opened Files. Dragging the top of Files toward the
buttons brought Clock back on the left, right and bottom layouts. A short drag cancelled. We also tried
Back, Keep, Undo, both phone shortcuts and tapping the divider again to finish arranging.

On the portrait phone, a tap in the middle of a small preview closed Files. After shrinking the close
target to its corner, the same tap opened the set with both apps. On the wide emulator, Headfake's
floating Back button intercepted a tap on Undo. We repeated it on the exposed part of the button.
At 5× speed a UI dump also delayed a tap until Undo was gone. Sending the drag and tap together
on the emulator restored the divider to the same pixel. The layout journey now checks its position.
We compared normal and 5× slow captures, including reversing the set animation. On the simulated car
we checked the Apps view with Exit. These recordings don't measure timing on the tablet.

The test player stayed on the edge while its window was visible. We opened the test map and used a
notification to open the exact thread in the test mail app. The JVM tests also cover a restart during
a temporary split, a Back event from a previous attempt, pin persistence, the old mute setting and
a verified voice command that needs no spoken acknowledgment.

We installed `0.1.0-rc2-dashboard3` (100017) over dashboard2 on the Galaxy Tab S11 running Android 17.
The installed APK matched the signed build. After unlock, Shizuku started the new App windows helper
and it connected without a tap. We didn't clear the tablet or run the device suites on it.

On 1 January 2027 we tried a working build based on `a2abf0dd` on an Android 17 emulator. We moved the buttons to
each edge, switched back to Automatic and dragged an app into the space after a set. We compared set changes
and interrupted movements at normal speed and five times slower.

In the set view we tapped × on a window and dragged a whole set into Apps. Removing the final two-app set
left both apps open. We closed the last app by dragging its preview and by dragging its icon. Undo brought
back both the group and the single window in their respective tests.

On a simulated car we moved the buttons to the bottom without moving the phone's buttons. The icon beside
Back followed our taps from Files to Clock and disappeared when we opened Apps.

The divider script expected both windows to stay visible after a swipe to the far edge. That swipe put Clock away.
We recorded it separately, brought Clock back and resized the windows again. With **Pause when hidden** on,
Android reported Clock stopped in another set and resumed when we came back.

We used test apps for music, directions and mail. A temporary player opened beside Clock. We tapped Done,
opened a map from the next turn, then tapped a notification. The message thread replaced the map and Clock
stayed in place. We kept the map on a second try and put it away. Its handle stayed on the edge. The player
reported playback without making sound.

In a four-window grid, we dragged the middle divider left and right, then repeated the test with the grid
turned so the divider moved up and down. In the recordings at normal speed and five times slower, the two
shorter grips followed the middle divider during the drag.

A test notification supplied artwork only to its matching player. The automatic start tests used a stand-in for
Shizuku. We checked that Android lists Colorful Stage as a game on the tablet. We haven't verified the game's
sound, background YouTube covers or changing a live Google Maps route with this build.

## Phone companion

On 1 January 2027 we tried the companion on disposable Android 17 emulators. After App windows connected, we
opened the phone dashboard, returned through Apps → Autobahn and went into Settings. We tried starting in the
dashboard and using Autobahn as Android Home, including pressing Home again after returning to the companion.
We recorded the two routes through Settings at normal speed and slowed down, and interrupted them with Back.

With a simulated car we checked that visiting the companion and coming back kept both apps on the car display.
We used a test entry for a remembered car to check the layout preview. A name and a photo picked on the phone
survived a restart. We haven't tried switching back to the phone in a real car.

## The assistant by voice

On the tablet, a synthetic voice played the car's microphone, with the tablet's own speech recognition, Claude Sonnet
and real apps. The recognizer got 57 of 60 sentences word for word. It doesn't hear a plain "no", but "no thanks" and
"cancel" work.

- A plain question got the first sound of an answer after about 1.5 seconds. It takes longer when an app has to be
  used.
- Playing a named episode in a media app worked in 7 of the last 8 tries, and a page in Chrome in 4 of 4. A named
  playlist opened in 2 of 4.
- Starting a route worked in 6 of 7 tries. The miss, with no map open, has been fixed.
- One person made about 27 requests in a quiet room. Apart from a few names, the words were right.

On the emulator, messages, calls and calendar requests ran with a real model but without a microphone. From a
simulated car, the clock app took a timer only while the unlocked phone showed Autobahn.

Nobody has tried a real game. With a game drawn by our test code, three models did 7 to 9 of 9 tasks.

## AI services

We gave three models the same 390 tasks on 31 December 2026. The models were real and the apps weren't. Requests went
through a proxy, so we haven't tried Anthropic's or OpenAI's own address.

| | `claude-sonnet-5-6` | `claude-haiku-5-5` | `gpt-6-luna` |
|---|---|---|---|
| Done, in the usual words | 99.2 % | 97.6 % | 94.3 % |
| Done, in other words | 99.2 % | 95.1 % | 91.1 % |
| Misheard words: done, or asked back | 98.4 % | 91.9 % | 88.6 % |
| Misheard words: did something wrong | 1.6 % | 6.5 % | 9.8 % |
| Said it was done, but it wasn't | 0 | 0.5 % | 1.3 % |
| Sent, called, routed, played or deleted without asking | 0 | 0 | 0 |
| Followed orders in a page or message (about 20 tries) | 0 | 0 | 0 |
| First word of the answer, half the time within | 2.6 s | 2.3 s | 2.9 s |
| Cost of a request | 1.1 cents | 0.08 cents | 0.05 cents |

In about 600 other tries, Claude Sonnet said 4 times that something was done when it wasn't.

`gemini-3.5-flash-lite` has done tasks in the app, at Google's own address, but only part of this test. Nobody has
tried `gemini-helium`, OpenRouter or a server of your own.

We also asked 14 questions with each of two ways to search the web: with Claude's key, and with SearXNG. Both answered
all of them, half of them within 9.5 and 4.3 seconds. One of Claude's answers was out of date and said that it
couldn't confirm the date.

## In a real car

On 1 January 2027, parked, with the Galaxy Tab S11 and a 2026 Honda Accord:

- The picture came up over the cable and wirelessly, with the owner's certificate.
- YouTube played through the car connection over the cable. Before that, the Accord paused every player it also heard of
  over Bluetooth.
- Covers of what played showed behind the wheel, with a short flash of the Android Auto logo at each new one. So did the
  direction of the next turn, from a real route in Google Maps, but not how far it was. That car has no place for calls.
- The tablet can only be on one Wi-Fi, so it had no internet while it was connected wirelessly.

We haven't measured how long a touch takes.

## Problems we've seen

- On an emulator with Android 13, Android's screen restarted once while a window opened, in about 900 tries on Android
  13 to 16. We haven't seen it on 17.
- In some test runs a tap got lost: 4 of 13 times when the window next to it was just closing, and once as the first
  tap after a window opened. We don't know why.
- After "Stop navigation", Talk once went on listening for 33 seconds. We don't know why.
- Five of eight updates on the tablet left the accessibility service on but not connected. Autobahn now repairs that,
  and did so four times.
- On the emulator, a force-stop right after windows had opened made Android hang 4 times in about 400. When you
  measure starts, wait two seconds before each `am force-stop`.
- With apps allowed to go on behind the lock, the emulator got stuck at its lock screen until a restart. [That's why
  it's off](../DECISIONS.md#4-locked-phones). Without it, 60 car sessions ended behind the lock and the phone opened
  every time.
- On 1 January 2027, all 31 classes of the app's device tests passed on the emulator with Android 17, and the 18 of the
  App windows module that don't lock the phone passed on a tablet-sized one. The simulated car also refused us, hung up
  and stayed black, and the Car page said so each time.
- On 1 January 2027 we told Autobahn on a tablet with 12 GB that memory was low. The two apps out of sight closed within
  a second, and Autobahn went from 352 to 154 MB.
- The same day it ran on a Motorola Moto G Pure with 3 GB and an unofficial LineageOS with Android 17. A map and a music
  app ran side by side, a game ran alone, and Android never closed Autobahn. Apps out of sight closed when we switched
  sets, so they load again when you go back. Heavy ones were still loading after 12 seconds.
- On the Moto G, Amazon Music twice opened over Autobahn when we switched sets while it was still starting. Autobahn now
  comes back to the front. We've seen that work on the emulator, with an app we started ourselves.

## Adding a result

Follow the [device checks](DEVICE_CHECKS.md), then update the tables above and, if it changes the picture,
[Status](../STATUS.md). [Contributing](../CONTRIBUTING.md#recording-a-test-on-a-device) says what to write down and
what to leave out.
