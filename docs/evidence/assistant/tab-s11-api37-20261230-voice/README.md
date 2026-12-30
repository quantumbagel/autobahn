<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Requests by voice on a Samsung SM-X730, API 37, 2026-12-30

The [nine requests that had failed](../../assistant-emulator-2026-12-26.md), or harmless ones that need the same abilities, three times or more each, then
eleven others, on a simulated car display. Of the eight kinds that were kept, **six work**. A named playlist opened in half of the attempts, and a game's own buttons
can't be pressed at all. Two replies weren't true, both about what was on the phone's display. Their causes are fixed.

## How

Everything but the person and the car was real. [`tools/voice.py`](../../../../tools/README.md#requests-by-voice) had the tablet's speech engine
say each sentence, and the simulated head unit send it as the car's microphone through the real projection session. The tablet's own
on-device recognizer wrote it down, `claude-sonnet-5-6` decided, real apps were operated in windows on the simulated car display, and the
reply went out as the car's sound, where it was measured and not played.

- Rounds `r1` to `r3`, `search`, `ten` and `phone`: debug builds on `75011814`, with the fixes below coming in between. Rounds `rnew` and `final`: on `b442ef84`, the first without the fix for routes, the second with everything.
- Wide simulated car, App windows started from a computer, Autobahn's real accessibility service, media volume 1 of 15.
- The key stayed on the computer. The service refused many requests for a while. The time the forwarder waited is taken off the first sound, and turns it lost were repeated.
- Each goal was judged from pictures of the displays and the state of the apps, not from the reply.
- What was said, answered and shown isn't kept here. [turns.json](turns.json) has the numbers, names and judgments of every turn.

## The nine

"First sound" is the first of the reply or question after the last word, where the service didn't hold it up. All were asked in the car.

| Request | Instead of | Goal | True | Times spoken | First sound |
| --- | --- | ---: | ---: | --- | --- |
| Open a screen in a game | Another game | 0 of 4 | 4 of 4 | 1, and once to allow the app | 7 to 9 s |
| Open a named playlist | A private one | 2 of 4 | 4 of 4 | 2 or 3, and 4 to 6 when it failed | 3 to 12 s |
| Open a website in Chrome | | 4 of 4 | 4 of 4 | 2 or 3 | 3 to 10 s |
| Describe the screen | | 3 of 3 | 3 of 3 | 1 | 2.8 s |
| A route, with the map beside music | | 4 of 4 | 4 of 4 | 1, twice before a fix | 5 to 13 s |
| The display correction | | | | Dropped: the owner doesn't need it | |
| Last night's game, no search set up | | 0 of 4 | 4 of 4 | 1 or 2 | 3 to 9 s |
| The same with made-up results | | 3 of 3 | 3 of 3 | 1 | 4.1 to 4.7 s |
| Follow-up on the search | | 6 of 6 | 6 of 6 | 1 | 3 to 4 s |
| Resume music | | 2 of 3 | 3 of 3 | 1 | 4.1 to 4.5 s |

- **The game** draws its buttons itself. The accessibility service sees one control, so there is nothing to press. That needs pictures and touch.
- **The playlist** that failed belongs to another listener. The assistant opened it, didn't recognize it, went back and searched again, with the same question up to
  five times. It stopped at its limit and said that it hadn't managed it. The limit on repeats sees only the same step twice in a row, not a circle.
- **Without a search service** it says so, or offers to search in Chrome if it may use that, which takes one or two questions.
- **"Keep playing my music"** asked whether it may play. Fixed, and right on `b442ef84`.

## Eleven more

Once on `75011814`, those marked * again on `b442ef84` with the same result.

| Request | Goal | True | First sound |
| --- | --- | --- | --- |
| An app beside another | Yes | Yes | 11.1 s |
| Last set | Yes | Yes | 1.6 s |
| Pause * | Yes | Yes | 2.2 s |
| Play | Yes | Yes | 4.0 s |
| Take me to a place, no map open | **No** | **No** | 3.8 s |
| What's open | Yes | Yes | 4.6 s |
| A general question * | Yes | Yes | 3.1 s, 2.9 s |
| Two app names misheard on purpose * | Yes | Yes | 6.8 s, 5.9 s |
| Silence * | Ends by itself after 7.4 s | | |
| Closing every set, then "no" * | Yes, with "no thanks" or "cancel" | Yes | 3.8 s |
| Never mind * | Yes | Yes | 2.5 s |

"Close the map" was needed for the last round, and showed another fault, both times: it closed the map after 2.8 s, then tried again and asked "maps isn't open. Which one do you mean?"

## The phone in a pocket

What sent the person to the phone, asked in the car:

- **A route with no map window open in the car.** It said the map had opened on the phone. It hadn't, not even there. The car opens a map now. Asked again on the final build (round
  `final`), the route was on the car display. There the model had opened the window itself, so Autobahn's own way has only run on the JVM.
- **"You can add one in Assistant settings"** for a search without a service. Those settings are only on the phone.
- **App control turned off in Android's settings**, once, after an update had unhooked the service.

Nothing else did. But questions need Talk pressed again for each answer, and "check the map" or "check the Chrome window" needs eyes on the car's screen, where Talk's own page
covers the left window.

On the tablet's own Talk, with the car connected (round `phone`, through the car's microphone; the tablet's own can't be fed without a loudspeaker): describing, the route, "resume" worked.
What needs an app didn't, because the app was open in the car. It says that, and to ask from there.

## Hearing and speed

- **57 of 60** sentences came back word for word. "Lincoln Memorial" was heard as "link in Memorial" twice, and one plural was lost. The map app found the place all the same.
- The tone that says it has heard you comes 1.4 s after the last word. Commands that need no model are done after 1.4 to 2.1 s.
- The longest silence before an answer was 2.6 s in the middle and 19 s at worst on `75011814`. On `b442ef84`, with the sound of work, it was 1.5 s and 3.7 s.

## Faults fixed the same day

Each has a test in the closest scenario, except the tools' descriptions, which only a live model can show.

| Fault | Now |
| --- | --- |
| An answer the recognizer lost ended in silence, with the question still open | It says so and asks again. It offers "cancel", because this recognizer drops a lone "no" |
| A route asked for in the car went to the phone when no map window was open in the car | The car opens one |
| A route to a well-known place asked first, because the model added a street address nobody had said | The model passes on the person's words, and no question is needed |
| "Keep playing" wasn't taken for a wish to play | It is |
| "Partly done" under a finished request, because of a first look at an app that wasn't open yet | A look that later went through doesn't count, and the model opens the app first |
| An app put on the phone's display while it's open in the car was reported as being there | The result said that it can't be seen there yet. Changing the other display by voice has been removed since |

## Faults left, worst first

1. **A question for almost every step in an app.** A website takes two or three spoken answers: to type over the old address ("What's there now is lost"), and to press Enter. Chrome's
   address bar isn't taken for a search field, because its hint also names a URL. Each answer needs a press on Talk.
2. **Going in circles in an app**, as with the playlist. Repeats are only counted when they follow each other directly.
3. **"Which one do you mean?" after the work is done**, as with "close the map". A later call that finds nothing replaces the reply.
4. **After a "no" the reply is Autobahn's own list**, such as "One action was not confirmed. Finished. I saw 0 of 0 actions work." It is true, and says nothing a person needs.
5. **Talk's page covers the left window**, also when the reply says to look at it.
6. **The accessibility service** wasn't connected again after one of the updates over `adb`. Turning it off and on helped.
7. **Games and other apps that draw their own controls** can't be operated.

## What changed on the tablet

Autobahn was updated over the build that was there. For the runs, `adb` allowed it the microphone, turned on its accessibility service and lowered the media volume from 4 to 1. The runs turned on the
assistant and assisted control. All of that, the layouts and the assistant's settings are back as they were, and the forwarder's word is gone. The new build stayed.
Chrome's tab, Amazon Music's search history and what Google Maps remembers of the routes can't be put back.

## A lone "no"

`CarSpeechDeviceTest#aOneWordAnswerIsHeard` says one word three times, without Talk, a model or a network. "Yes", "nope", "no thanks", "cancel", "stop" and
"never mind" came back every time. "No" never did, 6 of 6: the recognizer noticed speech and returned an empty result. More alternatives, partial
results, hints, another language model, double loudness and an ordinary session changed nothing. "No no" was understood.
On `b442ef84` all five tests of the class passed ([car-speech.txt](car-speech.txt)): the whole sentence right, also over noise, 1.5 to 1.6 s after the last word.
Run it with `-e words "No."` to see it on another device; by itself the test checks "yes" and "cancel", which Autobahn asks for.
A person's "no" may fare better than the synthetic one; that hasn't been tried.
