<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:probe`: an app to test with

The probe is a small app of its own that the device tests open inside Autobahn. It writes down what happens to it:
which window got a tap, or whether it survived a resize. That way no test has to press buttons in your real apps. It
isn't part of Autobahn's APK.

In [its package](src/main/kotlin/dev/quantumbagel/autobahn/probe/), `EmbeddableActivity` handles size changes itself.
`PlainActivity` doesn't, so Android may recreate it. Otherwise they're the same, which lets a test compare the two.
`ProbeStateProvider` hands the tests what was seen, and `NotificationFixture.kt` posts notifications for them.

```sh
./gradlew :probe:assembleDebug    # probe/build/outputs/apk/debug/probe-debug.apk
```

Install the probe before the test APKs, and sign them all with the same key. The tests read its state with a
permission that Android only gives to apps with the same signature. The header of [tools/check.sh](../tools/check.sh)
has the whole order.
