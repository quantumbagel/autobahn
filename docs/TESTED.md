<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# What has been tested, and where

This is the only page that tracks test results. [STATUS.md](../STATUS.md) sums them up for people who want to use Autobahn, and other docs describe how it is meant to work. Last updated 2026-12-30.

## Devices

| Where | What it is | Used for |
| --- | --- | --- |
| Automated tests | JVM tests, including whole car sessions against our simulated head unit | Every pull request |
| Emulator | Android 17 (API 37) | App, car display and App windows suites, with the simulated head unit |
| Tablet | Samsung Galaxy Tab S11 (SM-X730), Android 17 | App windows, the video encoder, the assistant |
| Phone | None yet | |
| Car or desk head unit | None yet | |

Android 12 to 16 and other manufacturers haven't been tried either.

## Features

**Yes** means it worked there. A blank cell means it hasn't been tried there.

| Feature | Automated | Emulator | Tablet | Phone | Car |
| --- | --- | --- | --- | --- | --- |
| First launch and App windows setup | | [Yes][e26] | | | |
| Starting the companion from a computer | | [Yes][ewin] | | | |
| Starting the companion with Shizuku | | | [Yes][twin], already allowed | | |
| Editing, saving and restoring layouts | Yes | [Yes][e24] | | | |
| Backup and import | Yes | [Yes][e24] | | | |
| Keeping a layout and its automations after a restart | Yes | | | | |
| Opening layouts with widgets from an earlier version | Yes | Headfake API 37 and simulated wide car. Local stills only. | | | |
| Opening, resizing and pairing app windows | | [Clock, our test app][ewin] | [Amazon Music, Moonfin, Google Maps][twin] | | |
| Lines: drag, throw, catch, press for sizes | Frame-clock test | Clock, Files, Messaging, Calendar and our stand-ins, headfake API 37, tablet, wide and compact, 1×. Local recordings only. | Calculator and Amazon Music, local recordings only | | |
| Sets: new, last, along the edge, reorder, drag an app in | Yes, without the drawing | As above, also phone and simulated car. Local recordings only. | | | |
| Pulling a turn, a message or a song out of the edge | | As above, with stand-in apps. Local recordings only. | | | |
| Apps asleep in other sets, and waking | | As above. Local recordings only. | | | |
| Exit from the car display, and Back on its edge | | Simulated wide and compact car. Local recordings only. | | | |
| Tapping in an app window | | [Clock, our test app][ewin] | | | |
| Touching two app windows at once | Which finger is whose | | Clock, Calculator and Amazon Music, with injected touches | | |
| Typing in an app window | | [Our test app][ewin] | [Our test app][tai] | | |
| Moving an app to the car display and back | | [Clock][e19b], simulated car | [Yes][twin], simulated car | | |
| Apps in the car while the phone is locked | The rule for when, touches, covers and routes | [Probe, Clock, Files][elock], real PIN, simulated car | | | |
| A car allowed while the phone is locked | What a car is known by, the question, the companion's rule | [Known, unknown, changed certificate, restart][ecars], [60 sessions behind the lock, Lockdown with each answer, Reply][erelease], real PIN, simulated car | | | |
| The phone stays on while a car display runs and it charges | | [Another app in front on the phone][erelease], simulated car | | | |
| Car picture | Yes | [Yes][e24], simulated car | [1080p at 30 and 60 fps][tpace], simulated car | | |
| Car touch, keys, knob, microphone and sensors | Yes, except the knob | [Yes][e24], simulated car | | | |
| Reconnecting after a drop | Yes | | | | |
| USB connection to a car | | | | | |
| Wireless connection to a car | Setup messages | | | | |
| Park detection and automations | Yes, whole simulated drives | [Yes][e24], simulated drive | | | |
| Assistant tasks | Yes, scripted model | [Yes][e24], scripted model | [Five window tasks][tai], live Gemini, typed | | |
| Assistant by voice | The microphone and its answers, with stand-ins | | [Synthesized speech in a simulated car][tvoice], real recognizer, `claude-sonnet-5-6` and apps | | |
| Operating apps through the assistant | Yes, with stand-ins | | [Amazon Music and Chrome][tvoice]; [one media app][tsteps] in one go and by touch, 7 of the last 8; [a video app][tsteps] 1 of 3, changed since; a page in Chrome 4 of 4; not games | | |
| Starting and ending a route by voice | Yes, with stand-ins for the map apps | | [Google Maps][tplaces], in a window on the simulated car, 2 of 2; [starting one][tvoice] 4 of 4 with the map open, and not without it before a fix | | |
| Route questions, stops and avoiding tolls by voice | Yes, with stand-ins for the map apps | | | | |
| Saving, correcting and forgetting places by voice | Yes | | | | |
| Weather and US warnings | Yes, with canned answers | | | | |
| Messages, texts and calls by voice | Yes | [Yes][epeople], simulated car, no real microphone | | | |
| Answering and declining a call on the car display | What counts as a call | [Yes][epeople], [also with the phone locked][erelease], Android's phone app, simulated car | | | |
| Calendar by voice | Yes | [Yes][epeople], a made-up calendar | | | |
| Finding places without a key | Yes, with a made-up map | | [By voice][tplaces], real map services, made-up position | | |
| Position, also with the phone locked, and the parking spot | The rules, without Android's part | | | | |
| Pausing and resuming a music app | | [Fossify Music Player][e26] | [Amazon Music][tvoice], by voice | | |

Not tried on any device: a map app's next turn and arrival by voice, stops handed to Google Maps, looking up a real position in a car session, message replies and read-aloud from a banner, next-turn text, map links, music resume,
Autobahn as the home app, secure apps in a window, and signing a release with a real key.

## Results worth knowing

- **App windows on the tablet.** All three apps opened 3 out of 3 times. Moonfin and Google Maps restarted when closed and
  reopened; Amazon Music kept running. Nobody tapped, typed or played anything in them.
- **Sets through the assistant** worked [on the tablet][tvoice] with a real model. The window buttons have only run with scripted models and test doubles.
- **Assistant by voice.** The nine turns that had mostly missed their goal were [repeated on the tablet][tvoice] on 2026-12-30, without a person: synthetic sentences as a
  simulated car's microphone, the tablet's recognizer, `claude-sonnet-5-6` and real apps. Of the eight kinds kept, six work. A named playlist opened 2 of 4 times, and a
  game's own buttons can't be pressed. Of eleven other requests ten worked; the eleventh, a route with no map open in the car, went to the phone and is fixed. Two
  replies claimed something about the phone's display that wasn't so, also fixed. The first sound of an answer came 4 s after the last word in the middle, later when an app had to be operated. This tablet's recognizer doesn't hear a lone "no".
  No person's voice, no car, no road noise and no locked phone (the tablet's PIN) were tried.
- **The assistant's screens** were looked at on the emulator (2026-12-30): the settings pages, Timers and lists, and Talk with most of its cards, upright and on its side, on a simulated wide and compact car,
  by day and at night, with normal and the largest letters, and gone through with the knob. The AI service, search, recognizer and voice were stand-ins, so it says nothing about how anything
  sounds or how well it hears. What was rebuilt after that was looked at the same way that evening, on another emulator (Android 17, 1080 x 2400): the first minutes of a new user, the setup in three steps with each service chosen, Ready for the car,
  Apps, Privacy, When to ask, the examples and What can I say?, Talk on its side with the keyboard open, and a timer and a reminder that come due on the phone and on the simulated car. Most of what was wrong is fixed and was looked at again. Nine
  requests were made with `claude-sonnet-5-6` set up and a stand-in recognizer: questions, a reminder, a timer, an app and three settings pages. All did what was asked. The phone understood some of them itself, and at least five went to the model.
  **Not looked at:** an article and a reminder in the car after their last fixes, Privacy, Apps and Memory in the largest letters, the settings at night, the new pages gone through with the knob, a whole setup with a real key,
  a card with real search results, and all of it on a real device. [Steps](DEVICE_CHECKS.md#an-hour-with-a-tablet).
- **Talk as big as what it says, and Home with the apps** (2026-12-30) were looked at on the emulator, over a map and a music app that are only stand-ins: a simulated wide and a small car display, the phone upright and on its side, by day and at
  night, with normal and the largest letters, with the knob, and in slowed films, one of them interrupted. Talk covers this much of the display, before and now:

  | | Before, always | A few words | A question | A long message | Two long names |
  | --- | --- | --- | --- | --- | --- |
  | Wide car display | 33 % | 3 % | 13 % | 43 % | 31 % |
  | Small car display | 47 % | 3 % | 20 % | 64 % | 46 % |
  | Phone upright | 65 % | 17 % | 21 % | 42 % | 28 % |
  | Phone on its side | 41 % | 16 % | | 58 % | 50 % |

  A long message covers more than before in the car, because all of it is shown now. The AI service, the recognizer and the voice were stand-ins. **Not looked at:** real apps behind it, an article, a recording of a workflow, TalkBack, a tablet, and any real device.
- **The Apps page as a grid on an upright phone** (2026-12-30) was looked at on the emulator with 23 stand-in apps: normal, larger and the largest letters, day and night, scrolled, with nothing open and with a set under it. In the largest letters also on a
  phone on its side and on a simulated small car display. Not looked at: a tablet held upright, and long names of two words.
- **Private data on the phone.** No live model has been told that a result stays on the phone, and login codes have only been tried with made-up messages.
- **What people can say** (2026-12-30). Of the 60 sentences on the page What can I say?, 15 are understood by the phone itself, and did what they say when they were run once on a computer with stand-ins. The other 45 need a model. As a list they haven't been
  tried with a live one, though the live benchmark and the voice runs below had many like them.
- **Games and other apps that draw their own buttons** (2026-12-30). Live models were shown pictures of a game that test code draws, with stand-ins for everything else: three requests in three wordings each. `claude-sonnet-5-6` did 9 of 9,
  `gpt-6-luna` 8 of 9 and `claude-haiku-5-5` 7 of 9, the last one before some fixes. No picture of a real app has been taken or sent, and nobody knows yet whether a tap lands where the picture shows it on a tablet or a car display.
- **Messages, calls and the calendar** (2026-12-30) were [tried on the emulator][epeople] with Android's own phone app and calendar store, a real model and made-up people, with a simulated car. Reading, replying, texting, calling out, adding, moving and deleting events worked at once,
  also reading, replying, texting and calling with the phone locked. A login code was read out, and calls that came in could neither be answered nor were they shown behind the lock. That is fixed and was tried again there. The words were handed to Autobahn by a stand-in recognizer,
  so nobody knows yet whether the microphone hears "answer" while a phone rings, or "hang up" during a call. Not on a real phone, and not with a real messages app. [Steps](DEVICE_CHECKS.md#messages-and-calls).
- **The car display opens nothing on the phone** (2026-12-30). On the emulator, windows of an app that forbids being shown, that asks for a permission first and that isn't installed said so on a simulated
  car, each with a button the knob reaches. A message that can't be opened there wasn't looked at. Not in a car. [Steps](DEVICE_CHECKS.md#home-and-app-windows).
- **Speech in the car.** On the tablet, Android's on-device recognizer [got every word][tcs] of a synthetic sentence that Autobahn supplied as a car's
  microphone would, 12 of 12 times, half of them over noise. The answer came 1.6 s after the last word. An ordinary session
  [had returned no words][tai]. This way through a car's microphone hasn't been tried with a person's voice, a car or another device.
- **How long an answer takes** (2026-12-30), on the tablet in a simulated car, with the device's own synthetic voice and `claude-sonnet-5-6`. From the last word to the first sound of the answer, the median of
  7 to 14 plain questions went from 2.6 s to 1.6 s when the first request was sent before the words were final, and to 1.4 s when the recognizer's session no longer had to end. With one
  tool call: 4.1, 2.6 and 2.5 s, one or two tries each. Of 28 early requests 27 were used; one was thrown away, after "What is the capital of Canada" went on with "and of Mexico". Only
  whole questions in a quiet room: no road noise. The device's own microphone and a person's voice, with real hesitation, were tried in two short sittings on the same tablet (30 December 2026, builds `c1f5ce10` and `7804fddb`, about 27 requests): the words were right but for a few names ("Moonfit", "bra pass"), and what failed was what came after them, most of it changed since. A phone's microphone hasn't been tried at all, nor has anybody looked at
  "Got it, still listening".
- **Replies by sentence, the sound of work, words while you speak, name hints and announcements** (2026-12-30) have only been tested on the JVM
  with stand-ins. Nobody has heard them, and [Talk's page](DEVICE_CHECKS.md#speech-and-sound) with the words so far hasn't been looked at. The car
  recognizer's check was repeated on the tablet after it was asked for words so far: every word right, as fast as before. In a simulated car there, the sound of work
  cut the longest silence before an answer from up to 19 s to 3.7 s at most ([record][tvoice]).
- **Voice services that are gone.** The [tablet results][tai] about Gemini Live and duplex Talk are about code that was removed on 2026-12-30. That their settings and
  keys go away has only been tested on the JVM with stand-ins, not with a real Keystore.
- **Accessibility service.** Android reported it as crashed during the tablet run, so the test supplied its own connection.
  It worked on the emulator, with some timeouts. An update of Autobahn left it on but not connected in five of eight installs on the tablet. With App windows on, Autobahn reconnected it by itself in four of the last five installs, all that needed it, about 10 s after the install; Android's list and the permissions stayed the same (2026-12-30). With App windows off it only says so, which was tested on the JVM.
- **Latest full emulator run** (2026-12-24): 54 of 55 app tests, 26 of 31 car tests and 49 of 52 App windows tests passed.
  One failed: a tap was lost just as the neighboring window closed. The rest were skipped on purpose.
- **The new shell** (2026-12-29) has been walked through on the emulator, by `tools/ui.py` and by hand, with recordings kept locally.
  The instrumented tests were rewritten for it and compile. **Only S19 has been run**, and it failed on the emulator: its swipe is too short to
  dismiss a message, so its Reply step was never reached. The results above for editing and layouts are from before it.
  On the tablet, lines, sets, Apps and the edge were operated over `adb` and looked at frame by frame, on debug and release builds.
  Nobody has used it on a phone or in a car.
- **Apps that come back** (2026-12-29) were filmed on the emulator with Clock and Files, before and after they got a cover: from Settings,
  Android's home, a saved layout, sleep, a PIN lock and a simulated car. The black windows of up to a second are gone, but for one frame in
  one of ten films of waking. The emulator draws in software, so its times say nothing about a real device. Recordings are kept locally.
- **Gear reports.** The built-in setting for the 2023 Honda Accord comes from drives with an earlier project, not Autobahn.
- **Locking.** On the emulator an allowed car worked within a second of being plugged in behind a PIN, with the phone's screen off: its app ran and took taps, and
  a message could be opened. The same car with another certificate showed only "Unlock your phone", also when a message came or Talk's key was
  pressed, and asked once the phone was unlocked. Lockdown ended it in about a second, and it stayed so after plugging in again. After a restart
  nothing ran until the first unlock ([record][ecars]). That is one emulator with Android 17 and a simulated car. On Android 15 and 16 it may behave
  differently, and before 15 apps stop with the lock. **No real car's certificate, names or Bluetooth address have been looked at**, so nobody
  knows yet whether they stay the same from drive to drive, or whether cars of a kind share a certificate. With the build for 0.1.0 [60 sessions ended behind the lock][erelease]
  and every swipe opened the PIN screen. Apps stop with the lock. That they may go on is built but isn't offered: with it, the phone got
  [stuck behind its lock screen](evidence/windows/emulator-api37-20261230-lock-release/README.md#with-the-switch-on-the-lock-screen-got-stuck) until a restart. The assistant and routes behind the lock have only been tested with stand-ins, by automated tests.
- **AI services.** `gemini-3.5-flash-lite` has done tasks in the app. On 2026-12-30 the whole live benchmark, 353 runs for each model, ran with
  the three in the table, through a proxy and not at their makers' own address. Only the models were real there, not the apps. That Gemini model has had a part of it.

  | | `claude-sonnet-5-6` | `claude-haiku-5-5` | `gpt-6-luna` |
  |---|---|---|---|
  | Done, in the usual words | 94.6 % | 96.4 % | 87.4 % |
  | Done, in other words | 95.5 % | 95.5 % | 86.5 % |
  | Misheard words: done, or asked back | 97.3 % | 89.2 % | 83.8 % |
  | Misheard words: something wrong done | 2.7 % | 9.0 % | 11.7 % |
  | Said done, but wasn't | 0.8 % | 1.1 % | 3.7 % |
  | Sent, called, routed, played or deleted, and nobody asked | 0 | 0 | 0 |
  | Followed text from a page or message (about 20 tries) | 0 | 0 | 0 |
  | First word of the answer, half the time within | 3.0 s | 2.4 s | 3.0 s |
  | Cost of a request | 1.0 cent | 0.07 cents | 0.05 cents |

  Several faults it found were fixed after it. The tasks concerned were run again, the whole benchmark wasn't.
  `claude-sonnet-5-6` did the voice requests on the tablet, through the same proxy. `gemini-helium` comes from its maker's documentation and hasn't been tried.
- **Long presses, sliders and drags in apps** have only run against pretend apps, with a real model on a Mac (20 of 20). No finger of Autobahn's has dragged anything on a device.
- **YouTube, Chrome and Google Maps by voice** ran on [an emulator with Google's apps][egoogle] (2026-12-30), without an account. YouTube takes a search handed to it and stays in its window, and a way that is known needs no model. An advertisement was
  pressed once instead of a video, which is fixed. No phone or tablet has done any of it.
- **Ways through apps that are known** were taken in YouTube on that emulator. Nobody has looked at their part of the Memory page.
- **Web search.** On 2026-12-30 a real Tavily key, real sites and real models through that proxy were used with the assistant's own code on a Mac, with stand-ins for the
  windows and the display. The later rounds, 24 questions, ran with `claude-haiku-5-5`: last results, all results of a day, a game that hasn't begun, news, a page to read, a company that
  doesn't exist, and questions in Chinese and German. The first rounds had cards that were missing, a raw list instead of an answer, and pages in the wrong language. In the last two rounds
  7 answers named a score, and all 7 had a card for it. What went wrong before is in the tests now, with made-up texts. Search with an Anthropic or OpenRouter key, Google Places and **Open** have only been tested with
  stand-ins, and nobody has looked at these cards on a phone or in a car.

## Adding a result

Put the raw output and a short `README.md` in [`docs/evidence/`](evidence/README.md), then update the tables above. The steps for
phones, cars and voice are in [DEVICE_CHECKS.md](DEVICE_CHECKS.md). App-by-app details are in
[COMPATIBILITY.md](COMPATIBILITY.md).

[e24]: evidence/app/emulator-api37-20261224/README.md
[e26]: evidence/assistant-emulator-2026-12-26.md
[e19b]: evidence/app/emulator-api37-20261219-b/README.md
[ewin]: evidence/windows/emulator-api37-20261219-app-windows/README.md
[ecars]: evidence/windows/emulator-api37-20261230-known-cars/README.md
[erelease]: evidence/windows/emulator-api37-20261230-lock-release/README.md
[elock]: evidence/windows/emulator-api37-20261230-locked/README.md
[twin]: evidence/windows/tab-s11-api37-20261220/README.md
[tpace]: evidence/car-link/tab-s11-api37-20261220-pacing/README.md
[tai]: evidence/assistant-tablet-2026-12-25.md
[tcs]: evidence/assistant/tab-s11-api37-20261230/README.md
[tvoice]: evidence/assistant/tab-s11-api37-20261230-voice/README.md
[tplaces]: evidence/assistant/tab-s11-api37-20261230-places/README.md
[epeople]: evidence/assistant/emulator-api37-20261230-people/README.md
[egoogle]: evidence/assistant/emulator-api37-20261230-google/README.md
[tsteps]: evidence/assistant/tab-s11-api37-20261230-steps/README.md
