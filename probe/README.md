<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:probe` — a separate app for device tests

The probe gives [`:labs`](../labs/README.md), [`:windows`](../windows/README.md) and [`:app`](../app/README.md) a
known target outside their own process. Tests can check which window received a tap or survived a resize without
sending input to someone's real apps. The probe builds its own APK and isn't part of Autobahn's release APK.

## Where to look

The [main manifest](src/main/AndroidManifest.xml) defines the activity variants and access rules. In the
[probe package](src/main/kotlin/dev/quantumbagel/autobahn/probe/):

- `EmbeddableActivity` opts into embedding and handles size changes. `PlainActivity` doesn't opt in and can be
  recreated on resize. Both use `ProbeActivityBase` and `ProbePanel`, so tests can compare the same UI.
- `ProbeStateStore` records observations and `ProbeStateProvider` exposes them. `EmbedService` supplies a cooperating
  view host. The provider and embed service require the signature-level `CONTROL` permission.
- `ProbeMediaService` deliberately accepts any media browser as a control case. `NotificationFixture.kt` supplies
  test notifications; the [debug manifest](src/debug/AndroidManifest.xml) declares the notification permission and
  private thread activity. Labels and fixture text live in [res/values](src/main/res/values/).

## Build

Run `./gradlew :probe:assembleDebug` from the repository root. The APK is `probe/build/outputs/apk/debug/probe-debug.apk`.
For device tests, follow the relevant suite in [tools/check.sh](../tools/check.sh). Install the probe before clients
that need `CONTROL` and build them with the same signing key.
