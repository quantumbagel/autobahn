<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Messages, calls and the calendar on an emulator, API 37, 2026-12-30

The first time any of this met real Android. **Reading, answering, texting, calling out and the calendar worked at once, also with the phone locked. Calls that came in hardly did, and a login code was read out.** What failed was fixed
and tried again the same evening. One emulator, two sittings, mostly one or two tries each.

## How

- **Real:** Android 17 without Google's apps, its phone app, contacts, calendar, SMS service and lock screen with a PIN; the emulator's phone line (`adb emu gsm call`, `emu sms send`); the AI model (`claude-sonnet-5-6`, through a proxy).
- **Stand-ins:** the car (our simulator, wide); **the ears and the voice**: a recognizer that is told the words and never opens a microphone, and a voice that is silent and speaks faster than people do. The chat app, and in the second sitting a texts app
  that gets real SMS and sends real ones, because Android's own Messaging showed no notification for any text. A map app that only shows where it was sent.
- **Made up:** all people, with numbers of the 555-01xx range, and three events on a calendar that only exists there.
- **Builds:** `823a519d` before ([before.txt](before.txt)), `69d8db0e` with the fixes after ([after.txt](after.txt)). Both are what `tools/assistant_log.py show` made of the app's own recording. "[not kept]" is what the recording leaves out by itself.
- **Changed on the emulator:** permissions and notification access, a PIN that was taken away again, contacts, a calendar, sent texts, stand-in apps.

## What came of it

"After" is from the last word to the first words of the answer, with the model unless it says otherwise.

| Said or done | First sitting | With the fixes |
| --- | --- | --- |
| "Read my messages", "next" | Yes, the newest first. 2.1 to 3.0 s, "next" at once by the phone itself | Yes, also real texts |
| A message with a login code | Not in the model's words. **After "next" the phone read the code out and showed it on the car display** | "Your verification code is (only on your phone)", said and shown. The code was in none of the 38 requests of that sitting |
| "Reply that I'm ten minutes late", "change ten to twelve", "yes" | Yes, without a press: the microphone opened by itself for each answer | Yes. The changed text went out as a real SMS |
| "Text Mom I'll be there at eight" | Yes. "Sent" once Android said so | In airplane mode: "wasn't sent. There's no signal, or airplane mode is on" |
| "Text Sam ..." with two Sams | "Which Sam?", "the second one", then the question with the whole name | "Call Sam", "Sam Rivera": the same |
| "Call Mom", "Call Sam Rivera" | Yes, after a question. The question came 1.2 to 1.9 s after the words, the call 0.2 to 0.5 s after the yes | Yes |
| "Hang up" | By touch. **By voice Talk didn't open:** "Another app is using audio", and that notice moved the button out of sight | Both, 1.3 s |
| A call comes in, phone unlocked | **With "Show calls" off nothing showed who calls. With it on: "Can't be answered here"** | The name, Answer and Decline |
| The same, phone locked | **No card at all** | The same card |
| "Answer", "decline" by voice | **Talk didn't open** | Yes, by the phone itself, 0.3 to 0.5 s. Also with "Show calls" off |
| Answer and Decline by touch | Not offered | Yes, both, with the phone locked |
| "Call back who I missed" | **"I don't see a missed call"**, though there was one | Asks which of two |
| "What's next today", "Am I free at nine tonight" | Yes. 2.5 to 3.5 s | Yes |
| Adding, moving and deleting an event | Yes, each after a question that names it, and seen in the provider | Not repeated |
| "Take me to the dentist" (an address) | No map app there. It said so | The address reached the map in its window, without a question |
| "Take me to my coffee with Priya" ("Union Station, Washington, DC") | | Asks first, because that is no address. After the yes the map didn't open, see below |
| A permission is missing | Says which one and where to allow it. "Allow all, one by one" on Ready for the car helped at once | The page has "Who's calling" too |

The phone itself was tried for reading a message and for the question before a call, not for the rest. The calendar, a text, a reply and a call were also tried with the phone locked, all before the fixes.

## What was wrong

- **A login code** was only taken out for the model. What the phone says itself had it.
- **Android's own phone app** hardly says what its notifications are: a call that goes on has no kind, one that rings over the lock doesn't ask for the screen, a missed one has only its channel. Its buttons aren't marked as Answer and Decline.
- **Talk during a call** asked only what the car display shows of calls, not Android.
- **The speech engine:** it was installed after Autobahn had started, and Autobahn stayed silent. Now it connects again. Tried by installing the engine anew while Autobahn ran.
- **"Phone Calls" with a Play button** stood on the edge during calls: Android's own media session for the button of a headset.

## What it doesn't show

- **How anything sounds, or whether a microphone hears "answer" while a phone rings or "hang up" during a call.** Android may give other apps silence then. The stand-in doesn't notice.
- Phones by Samsung, Google and others. Their phone and messages apps post other notifications. Calls in WhatsApp and the like.
- A real car, its own phone buttons, and whose speakers a call uses.
- Repeating events, invitations, several calendars, two SIMs, long texts, pictures and voice messages.

Also seen, and not explained or not changed:

- After the PIN had been taken away over `adb` behind the lock screen, app windows in the car went on saying "Unlock your phone" for over a minute, though the phone was open. Locking and unlocking once helped.
- A second call 2 s after the first was declined: the phone app posted no notification at all, so no card.
- The emulator's line hung up by itself on ten-digit numbers, once after 0.1 s and once as the call was answered. Autobahn said "Calling Mom on her mobile" after it was over.
- "Which Sam?" is said without the names. They are only on the screen.
- A call that was answered on the card has its Hang up only in Talk.
- Android's own Calendar app crashes there as soon as it opens. The events in it then were put there by hand, not by Autobahn.
