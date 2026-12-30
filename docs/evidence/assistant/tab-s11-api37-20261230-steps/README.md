<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# An episode by voice in a media app, step by step and in one go, on a Samsung SM-X730, API 37, 2026-12-30

"Open that app, search for that series and then open season 2 episode 2", asked by voice on a simulated car display, five times a round. The app is made for televisions: its buttons
have names and offer no click. It was stopped before each request. With the whole way given in one call and the faults of the first rounds fixed, **the episode played in four of five requests, each time after 5.5
to 7.2 s and with two requests to the model**. The fifth failed: the app hadn't come up in its window yet, and the assistant gave a wrong reason.

| Build | Plays the right episode | Seconds from the last word until it plays | Requests to the model |
| --- | ---: | --- | --- |
| `37590898`, a request for every press (measured by another tester) | 2 of 5 | 21 | 12 |
| Round 1: a list of steps, first version | 2 of 5 | 40, 57 | 4 to 8 |
| Round 2: with the fixes for round 1 | 5 of 5 | 6.3, 6.9, 7.4, 30.4, 36.1 | 2, 2, 2, 8, 11 |
| Round 3: with the fixes for round 2, on `e4ebbc73` | 4 of 5 | 5.5, 5.8, 7.2, 7.2 | 2 each |

## How

As in the [earlier rounds](../tab-s11-api37-20261230-voice/README.md#how): a synthetic sentence through the simulated car's microphone, the tablet's own recognizer, `claude-sonnet-5-6`, the real
app in a window. "Plays" is what the app's media session says, read four times a second, and it has to name the season and the episode. The last word is where the simulated car's sentence ended. Requests are counted from the
calls plus the answer. What was said and shown isn't kept here.

## What went wrong, and what was done

- **Round 1.** The page showed one season, on a button that opens the list of them, and the way led past it. The list is opened now, and a row of episodes is scrolled towards the number.
- **Round 1.** After it was stopped, the app was sometimes gone from its window, and the assistant only said so. It is started again now.
- **Round 2, both slow ones.** After typing, the "Search" tab of the app's own bar was taken for the button that sends off a search.
- **Round 2, one of them.** The app didn't take the first touch right after it had started. A press that nothing at all comes of is done once more now, unless it could count twice.
- **Round 3, the first request after the build was installed.** The app wasn't to be seen in its window after five seconds, which is as long as the assistant waits. It then said that this device doesn't
  let it see apps in windows, which isn't true. Why the app took so long wasn't found out. Since then the assistant waits up to 12 s, and says that the app hasn't come up yet. That hasn't been tried on the tablet.
- **Round 3, one that played.** The goal was written as "that episode plays", which code didn't understand as a goal about playing. So the answer came 6 s after the episode had begun. Code understands it now, which hasn't been tried on the tablet either.

Since `6f539006` the first request can go out while the recognizer still makes sure that somebody is done. In round 3 its answer was used twice. Both times it had the whole way in one call, and those were the two fastest. In the
other three it was thrown away, because something on the screen had changed meanwhile.

## Not shown by this

One app, one request and one tablet. Nobody spoke, and no car was there. Other apps with the same method, a slow network, and an app that draws buttons without names haven't been measured.
