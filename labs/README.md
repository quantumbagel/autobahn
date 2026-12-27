<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:labs` — window-hosting experiments

This Android library asks which ways of showing another app work under ordinary Android permissions. It talks to
[`:probe`](../probe/README.md) across a process boundary, not through a Gradle dependency. Neither module ships in
Autobahn. For the actual App windows implementation, see [`:windows`](../windows/README.md).

## Where to look

- [src/main/AndroidManifest.xml](src/main/AndroidManifest.xml) declares the activities, package queries and permission
  needed to talk to the probe.
- [The labs package](src/main/kotlin/dev/quantumbagel/autobahn/labs/) contains `ExperimentSuite.kt` and `Model.kt`
  for running experiments and recording observations. `Targets.kt` and `ProbeClient.kt` identify and query test apps.
  `DisplayHarness.kt` and `ScvhRig.kt` support the virtual display and `SurfaceControlViewHost` experiments.
- [LabsRunnerActivity](src/main/kotlin/dev/quantumbagel/autobahn/labs/LabsRunnerActivity.kt) runs without instrumentation
  and writes `labs-ordinary.json`.
- [WindowFeasibilityTest](src/androidTest/kotlin/dev/quantumbagel/autobahn/labs/WindowFeasibilityTest.kt) checks the
  environment and records `labs-instrumented.json`. A passing test means the experiment produced an observation, not
  that Android allowed the operation. Instrumentation can give the process privileges an ordinary launch lacks.

## Build and interpret a run

From the repository root, `./gradlew :probe:assembleDebug :labs:assembleDebugAndroidTest` builds both APKs without
installing them. For a device run, follow the `:labs` section in [tools/check.sh](../tools/check.sh). Install the probe
first and sign both APKs with the same debug key. Leave `allowLabsThirdParty` off on personal devices: enabling it lets
the instrumented suite launch or browse real apps.

See [Compatibility](../docs/COMPATIBILITY.md) for the implications and [window evidence](../docs/evidence/windows/README.md)
for the recorded runs and JSON summary tool.
