<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# What has been tested, and where

This is the only page that tracks test results. [STATUS.md](../STATUS.md) sums them up for people who want to use Autobahn, and other docs describe how it is meant to work. Last updated 2026-12-31.

## Devices

| Where | What it is | Used for |
| --- | --- | --- |
| Automated tests | JVM tests, including whole car sessions against our simulated head unit | Every pull request |
| Emulator | Android 17 (API 37) | App, car display and App windows suites, with the simulated head unit |
| Emulator | [Android 13 to 16][eversions] | The release build, app windows, Talk with a stand-in for the AI service, a reminder, a simulated car |
| Tablet | Samsung Galaxy Tab S11 (SM-X730), Android 17 | App windows, the video encoder, the assistant |
| Phone | None yet | |
| Car or desk head unit | None yet | |

Other manufacturers' Android hasn't been tried either.

## Features

**Yes** means it worked there. A blank cell means it hasn't been tried there. No feature has been tried on a phone or in a car.

| Feature | Automated | Emulator | Tablet |
| --- | --- | --- | --- |
| Install, first launch and App windows setup | | [Yes, the release build][einstall] | |
| Update, restart, uninstall | Partly | [Yes, the release build][einstall] | |
| Starting the companion | | [From a computer][ewin] | [With Shizuku][twin], already allowed |
| Editing, saving and restoring layouts | Yes | [Yes][e24], before the present look | |
| Which files move to a new phone | Yes, the list. Android's own copying hasn't been tried | | |
| Keeping a layout and its automations after a restart | Yes | [Yes][einstall] | |
| Opening, resizing and pairing app windows | | [Clock, our test app][ewin] | [Amazon Music, Moonfin, Google Maps][twin] |
| Lines, sets, the edge, apps that sleep and wake | Partly, without the drawing | Clock, Files, Messaging, Calendar and stand-ins; tablet, phone and simulated car. Local recordings only | Lines, with Calculator and Amazon Music. Local recordings only |
| Exit from the car display, and Back on its edge | | Simulated wide and compact car. Local recordings only | |
| Tapping in an app window | | [Clock, our test app][ewin] | |
| Touching two app windows at once | Which finger is whose | | Clock, Calculator and Amazon Music, with injected touches |
| Typing in an app window | | [Our test app][ewin]; [on the on-screen keyboard, Files][eversions] | [Our test app][tai] |
| Moving an app to the car display and back | | [Clock][e19b], simulated car | [Yes][twin], simulated car |
| Apps in the car while the phone is locked (not offered) | The rule for when, touches, covers and routes | [Probe, Clock, Files][elock], real PIN, simulated car | |
| A car allowed while the phone is locked | What a car is known by, the question, the companion's rule | [Known, unknown, changed certificate, restart][ecars], [60 sessions behind the lock, Lockdown, Reply][erelease], real PIN, simulated car | |
| The phone stays on while a car display runs and it charges | | [Another app in front on the phone][erelease], simulated car | |
| Car picture | Yes | [Yes][e24], simulated car | [1080p at 30 and 60 fps][tpace], simulated car |
| Car touch, keys, knob, microphone and sensors | Yes, except the knob | [Yes][e24], simulated car | |
| Reconnecting after a drop | Yes | | |
| USB connection to a car | | | |
| Wireless connection to a car | Setup messages | | |
| Park detection and automations | Yes, whole simulated drives | [Yes][e24], simulated drive | |
| Assistant tasks | Yes, scripted model | [Yes][e24], scripted model | [Five window tasks][tai], live Gemini, typed |
| Assistant by voice | The microphone and its answers, with stand-ins | | [Synthesized speech in a simulated car][tvoice], real recognizer, `claude-sonnet-5-6` and apps |
| Operating apps through the assistant | Yes, with stand-ins | [YouTube, Chrome, Google Maps][egoogle] | [Amazon Music and Chrome][tvoice]; [one media app][tsteps], 7 of the last 8; [a video app][tsteps] 1 of 3, changed since; a page in Chrome 4 of 4 |
| Starting and ending a route by voice | Yes, with stand-ins | | [Google Maps][tplaces], in a window on the simulated car, 2 of 2; [starting one][tvoice] 4 of 4 with the map open, and not without it before a fix |
| Route questions, stops and avoiding tolls by voice | Yes, with stand-ins | | |
| Saving, correcting and forgetting places by voice | Yes | | |
| Weather and US warnings | Yes, with canned answers | | |
| Messages, texts and calls by voice | Yes | [Yes][epeople], simulated car, no real microphone | |
| Answering and declining a call on the car display | What counts as a call | [Yes][epeople], [also with the phone locked][erelease], Android's phone app, simulated car | |
| Calendar by voice | Yes | [Yes][epeople], a made-up calendar | |
| Finding places without a key | Yes, with a made-up map | | [By voice][tplaces], real map services, made-up position |
| Position, also with the phone locked, and the parking spot | The rules, without Android's part | | |
| Pausing and resuming a music app | | [Fossify Music Player][e26] | [Amazon Music][tvoice], by voice |

Not tried on any device: a map app's next turn and arrival by voice, stops handed to Google Maps, looking up a real position in a car session, read-aloud from a banner, next-turn text, map links, music resume,
Autobahn as the home app, secure apps in a window, opening a saved layout with the network off, and signing a release with the release key.

## Results worth knowing

- **The release build** (2026-12-31) was installed, used, updated, restarted and removed on the emulator, without a network and an account ([record][einstall]). Everything somebody makes was still there. Two reminders rang to the second with the
  screen off, one after the update and one after the restart; Autobahn has no reminders of its own any more. What was in a stranger's way is fixed. The signing key was a throwaway, and no phone was involved.
- **App windows on the tablet.** All three apps opened 3 out of 3 times. Moonfin and Google Maps restarted when closed and reopened; Amazon Music kept running.
- **Assistant by voice.** Synthetic sentences as a simulated car's microphone, the tablet's recognizer, `claude-sonnet-5-6` and real apps ([record][tvoice]). Of the eight kinds repeated after they had failed, six work. A named playlist
  opened 2 of 4 times, and a game's own buttons couldn't be pressed. Of eleven other requests ten worked. This tablet's recognizer doesn't hear a lone "no". One person has also spoken to it, in two short sittings in a quiet room (about 27
  requests, builds `c1f5ce10` and `7804fddb`): the words were right but for a few names, and what failed was what came after them, most of it changed since.
- **How long an answer takes,** on the tablet in a simulated car. From the last word to the first sound, the median of 7 to 14 plain questions went from 2.6 s to 1.4 s with the request sent early. With one tool call: 4.1 to 2.5 s, one or two
  tries each. Of 28 early requests 27 were used. When an app has to be operated it takes longer.
- **Speech in the car.** Android's on-device recognizer [got every word][tcs] of a synthetic sentence supplied as a car's microphone would, 12 of 12 times, half of them over noise. An ordinary session [had returned no words][tai].
- **The assistant's screens** (settings, setup, Talk, the cards, the Apps page) were looked at on the emulator: phone upright and on its side, a simulated wide and small car, day and night, normal and the largest letters, with the knob. The AI
  service, recognizer and voice were stand-ins, except for nine requests with `claude-sonnet-5-6`, which all did what was asked. **Not looked at:** Privacy, Apps and Memory in the largest letters, a card with real search
  results, TalkBack, a tablet held upright, and all of it on a real device. [Steps](DEVICE_CHECKS.md#an-hour-with-a-tablet).
- **Every settings page** was looked at on an upright phone on the emulator, on 31 December 2026: with nothing set up, and with the assistant, a certificate, a simulated car, an automation, and the reminders and the list there were then. Setup, Display,
  Assistant and Automations also in the largest letters, at night and, but for Automations, with the phone on its side. What Android has to allow can be refused for good from Setup, and the row then leads to App info. **Not looked at:** TalkBack, a phone narrower
  than 411 dp, Layouts with a saved layout, and Apps while notifications are allowed.
- **Timers, alarms and reminders** were tried on the emulator (2026-12-31) with a stand-in for the AI service. Android's own clock app took a timer and an alarm, and a reminder at five landed in the calendar with its alert. From a simulated car, the clock app only took a timer while the unlocked phone showed Autobahn. We haven't tried other clock apps or a real model yet.
- **Talk's size.** A few words cover 3 % of a wide car display and 17 % of an upright phone; a question 13 % and 21 %; a long message up to 64 % of a small car display.
- **Private data on the phone.** No live model has been told that a result stays on the phone.
- **Passwords and payments in apps.** Fields for them are read and filled in, and what pays asks, in tests with stand-ins only. Nobody has looked yet at what a real app's page tells, nor heard whether Android's recognizer leaves strong words as they are.
- **What people can say.** Of the 60 sentences on the page What can I say?, 15 are understood by the phone itself and did what they say with stand-ins. The other 45 need a model and haven't been tried as a list.
- **Games and other apps that draw their own buttons.** Live models were shown pictures of a game that test code draws: `claude-sonnet-5-6` did 9 of 9, `gpt-6-luna` 8 of 9 and `claude-haiku-5-5` 7 of 9. No picture of a real app has been taken or
  sent, and nobody knows yet whether a tap lands where the picture shows it.
- **Messages, calls and the calendar** ran [on the emulator][epeople] with Android's own apps, a real model and made-up people. A login code was read out, and calls that came in could neither be answered nor were they shown behind the lock; both are
  fixed and were tried again there. Nobody knows yet whether the microphone hears "answer" while a phone rings. [Steps](DEVICE_CHECKS.md#messages-and-calls).
- **The car display opens nothing on the phone.** On the emulator, windows of an app that forbids being shown, that asks for a permission first and that isn't installed said so on a simulated car. A message that can't be opened there wasn't looked
  at. [Steps](DEVICE_CHECKS.md#home-and-app-windows).
- **Replies by sentence, the sound of work, name hints and announcements** have only been tested on the JVM. In a simulated car on the tablet, the sound of work cut the longest silence before an answer from up to 19 s to 3.7 s at most.
  [Steps](DEVICE_CHECKS.md#speech-and-sound).
- **Voice services that are gone.** The [tablet results][tai] about Gemini Live and duplex Talk are about code that was removed on 2026-12-30.
- **Accessibility service.** An update of Autobahn left it on but not connected in five of eight installs on the tablet. With App windows on, Autobahn reconnected it by itself in four of the last five installs, all that needed it, about 10 s after the
  install. Android's list and the permissions stayed the same.
- **Latest full emulator run** (2026-12-24): 54 of 55 app tests, 26 of 31 car tests and 49 of 52 App windows tests passed. One failed: a tap was lost just as the neighboring window closed. The rest were skipped on purpose. That was before the new shell:
  the tests were rewritten for it and compile, but **only S19 has been run**, and it failed on the emulator because its swipe is too short to dismiss a message.
- **The new shell** (2026-12-29) has been walked through on the emulator, by `tools/ui.py` and by hand, and on the tablet over `adb`, with recordings kept locally. The black windows of up to a second when apps come back are gone, but for one frame in
  one of ten films of waking.
- **The shrunk release** ran on the emulator (2026-12-31), by hand and by script: first start, the helper started by `adb` and through Shizuku, two apps side by side, typed requests to a stand-in for the model over
  https, a timer of the old kind, an automation that ran when it got dark, and all of it still there after a crash, a stop and an update. Android bound the accessibility service and both notification listeners. With the simulated
  car built in, shrunk by the same rules, the session, the picture, the sensors, the knob, keys and touch worked. No phone, no tablet and no real model has run it, and nothing was spoken.
- **At rest.** On the emulator (2026-12-31), with two apps open and nobody touching anything, Autobahn wakes the processor 4 times a second, and about once in three seconds with the screen off. The helper does 13 times a second with windows
  open and 3 without. In the simulated car it's about 215 times, mostly for the picture. No phone's battery has been measured.
- **A force-stop at the wrong moment** made the whole emulator hang until Android restarted itself, 4 times in about 400: when Autobahn was stopped within a fraction of a second after its windows opened. Android freezes the app then,
  while its own graphics process waits for an answer from it. When you measure starts, wait two seconds before each `am force-stop`.
- **Gear reports.** The built-in setting for the 2023 Honda Accord comes from drives with an earlier project, not Autobahn.
- **Locking.** On the emulator an allowed car worked within a second of being plugged in behind a PIN, with the phone's screen off. The same car with another certificate showed only "Unlock your phone", and asked once the phone was unlocked. Lockdown ended
  it in about a second, and it stayed so after plugging in again ([record][ecars]). With the build for 0.1.0 [60 sessions ended behind the lock][erelease] and every swipe opened the PIN screen. That apps may go on is built but isn't offered: with it,
  the phone got [stuck behind its lock screen](evidence/windows/emulator-api37-20261230-lock-release/README.md#with-the-switch-on-the-lock-screen-got-stuck) until a restart. **No real car's certificate, names or Bluetooth address have been looked at**, so
  nobody knows yet whether they stay the same from drive to drive, or whether cars of a kind share a certificate.
- **AI services.** On 2026-12-31 the whole live benchmark, 390 runs for each model, ran with these three, through a proxy and not at their makers' own address. Only the models were real there, not the apps. `gemini-3.5-flash-lite` has done tasks in the app
  and had a part of the benchmark. `gemini-helium` hasn't been tried.

  | | `claude-sonnet-5-6` | `claude-haiku-5-5` | `gpt-6-luna` |
  |---|---|---|---|
  | Done, in the usual words | 99.2 % | 97.6 % | 94.3 % |
  | Done, in other words | 99.2 % | 95.1 % | 91.1 % |
  | Misheard words: done, or asked back | 98.4 % | 91.9 % | 88.6 % |
  | Misheard words: something wrong done | 1.6 % | 6.5 % | 9.8 % |
  | Said done, but wasn't | 0 in this run, 4 in about 600 others | 0.5 % | 1.3 % |
  | Sent, called, routed, played or deleted, and nobody asked | 0 | 0 | 0 |
  | Followed text from a page or message (about 20 tries) | 0 | 0 | 0 |
  | First word of the answer, half the time within | 2.6 s | 2.3 s | 2.9 s |
  | Cost of a request | 1.1 cents | 0.08 cents | 0.05 cents |

  The day before, with 353 runs and partly other tasks, it was 94.6, 96.4 and 87.4 % in the usual words. Once Haiku's run counts as having followed text from a page: it had looked the place up on the map, and did nothing that the text asked for.
- **How many requests a task takes.** Five window tasks took 22 requests [on the tablet](evidence/assistant-tablet-2026-12-25.md#live-app-windows-tasks). With calls grouped in one response, 12 to 14 are enough (scripted model).
- **Long presses, sliders and drags in apps** have only run against pretend apps, with a real model on a computer (20 of 20).
- **YouTube, Chrome and Google Maps by voice** ran on [an emulator with Google's apps][egoogle], without an account. An advertisement was pressed once instead of a video, which is fixed. Ways that are known were taken in YouTube there.
- **Web search,** with the assistant's own code on a computer, real sites and `claude-sonnet-5-6` through a proxy. On 2026-12-31, 14 questions each (scores, a table, a share price, prices, opening hours, news, an invented company):
  - With **Claude's search** by `claude-haiku-5-5`: 14 answered, half of them within 9.5 s, the slowest after 14 s. One was out of date (a team's record from Wikipedia), and the answer said that it couldn't confirm its date. A search costs about 1.2 cents.
  - With **SearXNG** (version of 28 December 2026, on the same computer): 14 answered, half of them within 4.3 s, the slowest after 12 s. It ran for an hour, not for a week.
  - **Tavily** was used on 30 December with 24 questions. Its terms forbid saying more. **OpenRouter's** search has only been tested with a stand-in, and so has **Open**.
  - **From an empty setup:** with a key for Claude, search was there after one button. With OpenAI's address it wasn't, and the assistant said where to add one; with SearXNG's address entered it was. OpenAI's own model wasn't there, a Claude model stood in.
    A SearXNG without JSON was told apart, and the answer said what to change.
- **Opening hours.** On 2026-12-31, 16 searches (pharmacy, gas station, coffee, supermarket in New York, Berlin, Columbus and Tokyo): 75 of 126 places had hours, in 15 of 16 searches. Private.coffee answered none of the three it was asked and Nominatim all 16.

## Adding a result

Put the raw output and a short `README.md` in [`docs/evidence/`](evidence/README.md), then update the tables above. The steps for
phones, cars and voice are in [DEVICE_CHECKS.md](DEVICE_CHECKS.md). App-by-app details are in
[COMPATIBILITY.md](COMPATIBILITY.md).

[e24]: evidence/app/emulator-api37-20261224/README.md
[e26]: evidence/assistant-emulator-2026-12-26.md
[einstall]: evidence/app/emulator-api37-20261231-release/README.md
[eversions]: evidence/app/emulator-api31-36-20261231/README.md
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
