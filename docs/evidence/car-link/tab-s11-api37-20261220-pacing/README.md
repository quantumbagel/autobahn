<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Tab S11 receiver pacing, 2026-12-20

**Verified on hardware:** Samsung SM-X730 (Android 17, API 37, retail), MediaTek `c2.mtk.avc.encoder` Baseline, 1920 × 1080. **Simulated:** synthetic moving bar, in-memory link and WIDE simulated receiver. The benchmark used no USB accessory transport, production identity, car, scrcpy, game or live provider. Results measure the time between pictures reaching the simulator, not display latency or input latency.

Build: `ebed90e` plus working-tree frame pacing and test changes. Fingerprint: `samsung/gts11wifixx/gts11wifi:17/CP2A.260605.016/X730XXS9CZK4_OXM9CZK4:user/release-keys`. Only the separate `:car` test APK was installed for the measurement. The device was unlocked manually; no settings or permissions changed.

## Matched comparison

The same APK ran four times in order: paced, unpaced, unpaced, paced. Each run tried both offered rates. The unpaced control disables only the sender pacer, not 60 fps negotiation. Each case discards startup and one second of warm-up, then samples five seconds. The interval series are in microseconds, with 1 ms resolution for receiver arrivals. Codec configs are excluded. Two runs per case are too few to predict a real car's behaviour.

| Encoder | Pacer | Receiver fps | p95 gap | Max gap | Gaps over 1.5 periods | Gaps under 0.5 periods |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 30 fps, 6 Mbit/s | off | 29.96 | 40 ms | 45 ms | 0/298 | 0/298 |
| 30 fps, 6 Mbit/s | on | 30.00 | 36 ms | 37 ms | 0/298 | 0/298 |
| 60 fps, 12 Mbit/s | off | 59.88 | 26 ms | 31 ms | 41/596 | 41/596 |
| 60 fps, 12 Mbit/s | on | 60.04 | 19 ms | 33 ms | 2/600 | 2/600 |

The 60 fps unpaced runs had 40 and 1 long gaps respectively; the paced runs had 2 and 0. The worst individual gap did not improve. Pacing can wait briefly on an early picture but cannot repair a late frame. An experimental virtual-display refresh override was discarded after it reduced throughput; it is not in the matched comparison.

## Reproduction

Use an unlocked test device; `-s SERIAL` is omitted below. Each invocation emits `framePacing` and `framePacingIntervalsUs` through the instrumentation runner. `samples.jsonl` holds those JSON values unmodified, in run order.

```sh
./gradlew --offline :car:assembleDebugAndroidTest
adb install -r -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
# Repeat with -e unpaced false, true, true, false, in that order.
adb shell am instrument -w -r -e framePacing true -e unpaced false -e class dev.quantumbagel.autobahn.car.FramePacingTest dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner
```

From this directory, pool the intervals without introducing a gap between runs:

```python
import collections, json, math
samples = collections.defaultdict(list)
for line in open('samples.jsonl'):
    row = json.loads(line)
    if 'encoderFps' in row:
        key = row['encoderFps'], row['paced']
    else:
        samples[key].extend(row['arrival'])
for (fps, paced), gaps in samples.items():
    print(fps, paced, round(len(gaps) * 1e6 / sum(gaps), 2),
          sorted(gaps)[math.ceil(.95 * len(gaps)) - 1] / 1000, max(gaps) / 1000,
          sum(t > 1_500_000 / fps for t in gaps), sum(t < 500_000 / fps for t in gaps), len(gaps))
```
