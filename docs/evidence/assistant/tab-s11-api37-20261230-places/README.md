<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Finding places without a key, by voice on a Samsung SM-X730, API 37, 2026-12-30

Twelve requests in two rounds, on debug builds of this change. **All eight searches found the right kind of place.** Opening hours were there in two of the seven searches near the position. Otherwise their service was too busy or nobody had added
them, and the assistant said that it didn't have the hours.

## How

As in the [first requests by voice](../tab-s11-api37-20261230-voice/README.md#how): real speech engine, recognizer, model (`claude-sonnet-5-6`), Google Maps and map services, and a simulated wide car. The position was **made up**, downtown Columbus, Ohio, set with
Android's test providers for all three sources. So nothing here says how well a real position is found. Google Places wasn't set up.

| Said | Where | What came of it | Search took until |
| --- | --- | --- | --- |
| "Find a gas station near me", twice | Car | The nearest three, 0.4 to 1.1 mi, with directions | 3.9 s after the last word, then 1.6 s with the tiles still in memory |
| "Take me to the first one", twice | Car | Google Maps got the route, in its window | |
| "Find coffee on the way" | Car | Three cafés within 900 ft, one with its hours. It says that it can't check the detour | 3.0 s |
| "Stop navigation", twice | Car | The route ended, seen in Google Maps's notification | |
| "Find a pharmacy that's open", twice | Car | The nearest three, without hours both times. The model then looked for hours on the web, and said where they came from | 2.9 and 2.8 s |
| "Where is the nearest Target?" | Car | Two stores, 2.8 and 2.9 mi | 3.8 s |
| "Is there a Mexican restaurant near me?" | Tablet | Three, with hours | 3.4 s |
| "Find a gas station in Dayton Ohio" | Tablet | Five in Dayton, without distances, as nobody asked for them | 4.2 s |

- **Hours come and go.** Ten small requests to the hours' service over 25 minutes, from a computer: five were answered, each within 0.9 s, and five refused as "too busy".
- After the first "Stop navigation" Talk went on listening for 33 s and then showed "That took too long". It didn't happen in the second round, nor on the branch without this change. The cause isn't known.
- The list on the tablet had the credit "© OpenMapTiles, © OpenStreetMap contributors". Hours such as "11:00-02:00+1" in the first round are written as "11:00 AM to 2:00 AM" since; nobody has looked at that on a screen.
