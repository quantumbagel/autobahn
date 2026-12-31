<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# YouTube, Chrome and Google Maps by voice, on an emulator with Google's apps, API 37, 2026-12-30

The first run with these apps by request and not by hand: YouTube 21.18, Chrome 149, Maps 26.34, on a simulated wide car display, without any account. **YouTube takes a search from the companion and stays in its window.**
The first build pressed wrong things on the way. With what was fixed, a video asked for by its title mostly plays after 5 to 8 s if YouTube is open already.

"First" is `7dbb0ee5`. "Fixed" are four builds of the same evening on top of later commits, each with what the one before had shown. Seconds count from the moment the words were known until it happened, not until the answer was spoken.

| Request | First | Fixed | Requests to the model, fixed |
| --- | --- | --- | --- |
| Play the trailer of Dune Part Two | 41 s, YouTube had just been started | 6.1 s, 7.1 s | 2 |
| Play the Big Buck Bunny trailer | 15 s, after the old video had gone on | 8.3 s, 5.6 s | 2 |
| Play Sintel | - | 5.8 s, 4.9 s by a known way; 9.9 s with the model | 0; 2 |
| Play the trailer of Inside Out 2 | - | 21 s (a known way failed first), 26 s (YouTube had just been started), 5.8 s | 2 |
| Play a video about the Golden Gate Bridge | - | **Wrong 5 of 6 times:** a Short, which reports no playback. Another video once, after 32 s | 3 to 6 |
| Search YouTube for ... | 12 s | 3.6 s; 1.1 s by a known way | 2; 0 |
| Open the second one, the third one | Failed after 63 s and 13 requests | 7.3 s, 7.7 s | 2 |
| Pause | 0.5 s | 0.1 to 0.2 s | 0 |
| Put YouTube next to Maps | - | 3.3 s | 2 |
| Open wikipedia.org in Chrome | Asked first, because Chrome wanted its terms accepted | The same, then 9 s | 3 |
| Scroll to the languages | - | 2.8 s | 2 |
| Search the web for tram museums in Chrome | Chrome's first page was in the way | Once 8 s; **once wrong,** into the page's own search | 2 |
| Take me to Golden Gate Park | Failed: the first start of Maps took longer than the 8 s Autobahn waits | 1.3 s until Maps had it. Maps then wanted an "OK" to its welcome, once | 2 |
| Avoid tolls | - | 1.4 s until Maps had it | 2 |
| How long until we arrive, Stop navigation | Not possible: **Show the next turn** was off, and the answer says where it is | The same | 0 |

## The second round, an hour later

On the release with those fixes, and four more builds. The bridge was asked for after another film each time, since otherwise the open video only goes on.

| Request | Result |
| --- | --- |
| Play a video about the Golden Gate Bridge | 6 of 7, a different video about it now and then, after 6.6 to 10.8 s. In the miss, two advertisements for things of that name were the only hits so far. 3 of 3 since that is fixed |
| Play the trailer of Inside Out 2, of Dune Part Two | The right one 7 of 8 times, after 5.3 to 21 s, at times only at the second go. **Once an advertisement played,** see below. With the last build 3 of 3, after 6.2 to 9.8 s |
| Tap the address bar and type tram museums, with Wikipedia open | In the address bar, 3.7 s |
| Open wikipedia.org in Chrome | 7.4 s; 1.5 s by a known way |
| Open the first result, on a page of web results | Failed after 52 s, then 7.6 s |
| Go back, in Chrome | 1.9 s |
| Put YouTube Music next to Maps | 5.0 s at the first try. The app's label is "YT Music" |

- **An advertisement's "Watch" was pressed.** YouTube shows a card about the topic before the videos, and pressing it starts nothing. The walk then looked for a "Play" on the page and took the one in an advertisement. What lies in an advertisement counts as
  one now, and the next result is tried instead.
- **A web page isn't counted through.** It never stood still, and its first entry is the menu. The model gets the page at once and says which one it means.

## What went wrong in the first round, and what was done

- **The search bar was taken for a result,** because it shows the words too, and so was the "Play" of the small player with the video before. Neither is one now, and the old video going on is no success.
- **"The second one"** can't be seen by a model when two advertisements fill the window. Code counts through the list now.
- **An error ended the request** when a list had fewer entries than a moment before: Android throws for a child that is gone. It counts as gone now.
- **A Short** is passed by. That took three goes: its long name was cut off before "play Short", its title stands in it once more, and the list that was scrolled past it changed at that moment.
- **"Tap the address bar, type ..."** goes into the address bar on a page that has a search of its own.

## What is not shown

- Real speech: this image's recognizer had no language pack at first, so a stand-in handed over the words.
- Speed on a phone. The emulator had 4 cores and 3 GB. After an install, three apps started at once, and the first request took 26 s.
- Playing anything in YouTube Music, which shows only "Sign in" and "Device files only" without an account.
- Nothing was signed in to, sent, bought or changed. A freshly installed YouTube asks for notifications before anything else. In the car that needs the phone; here the answer was given beforehand, as no.

What was on the screens isn't kept here.
