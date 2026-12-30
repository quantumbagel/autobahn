<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Speech for the car's microphone on a Samsung SM-X730, API 37, 2026-12-30

`CarSpeechDeviceTest` on the tablet's own recognizers, without a car. The tablet's speech engine speaks a sentence, with a second of quiet in the
middle, and Autobahn gets it as it would get a car's microphone. Nothing was recorded, played or sent, and Autobahn itself wasn't touched.

| Test | Runs | Every word right | Microphone closed after the last word | Answer after the last word |
| --- | ---: | ---: | ---: | ---: |
| Clean | 6 | 6 | 1.4 s | 1.6 s |
| Over even noise | 6 | 6 | 1.3 s | 1.6 s |
| Silence only | 2 | - | 7.7 s | 8.0 s, "nothing" |
| Installed service | 2 | - | - | Refused: this test package has no microphone permission, on purpose |

- [car-speech.txt](car-speech.txt) is the raw output of the last run of all four. The other runs gave the same results, and only their numbers were kept.
- The first run hung. The service refused before the pretend microphone had opened, and the test waited for its closing time. The test was at fault and is fixed.
- The sentence was a synthetic voice in English, and the noise was even. This says nothing about a person's voice, a moving car or another device.

The commands are in [DEVICE_CHECKS.md](../../../DEVICE_CHECKS.md#assistant-and-voice). They updated the test package and changed no setting or permission.
