<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Working on Autobahn

This guide applies to the whole repository. Start with the [module index](docs/ARCHITECTURE.md#modules), then read the owning
module's README and the relevant sections of [CONTRIBUTING.md](CONTRIBUTING.md). Check [DECISIONS.md](DECISIONS.md)
before changing product behavior or module boundaries.

## Where to make a change

- Follow the [dependency graph](docs/ARCHITECTURE.md#modules-and-dependencies). Keep `:core`, `:vehicle`, `:link`,
  `:assistant` and `:headunit-sim` Android-free. Put adapters in the module that already sees both sides, usually `:app`.
- Route layout changes through `:core`'s `ScreenEditor.submit`. Phone and car share `DashboardSurface` and
  `LayoutSolver`. Don't add a second edit, rendering or hit-testing path.
- Use `:vehicle` for driving decisions and automation policy. Unknown is not Park. Driving restricts nothing a person asks
  for, so no edit, tool or page asks about it. App windows is the one way an app is shown.
- Preserve the App windows setup requirement, assistant opt-ins, permissions, confirmations, and the check of what this
  phone can show (`CapabilityCheck`). Keep test bypasses out of `src/main`.

## Keep tests lean and preserve existing coverage

- **Read before writing.** Find the scenario that exercises the behavior and run it unchanged first when possible.
  If it already catches the bug or covers the requested behavior, use it. No new test is needed for a refactor,
  a documentation edit or a change that existing tests already cover.
- **Don't overwrite tests to get green.** Treat failures as evidence. Check the intended behavior and fix the
  implementation first. Don't delete cases, relax assertions, regenerate expected output, skip tests or change fixtures
  to match a failure. If the requested behavior explicitly changes a contract, update only the affected expectations,
  preserve unrelated checks and explain why. If the contract is unclear, ask before changing the test.
- **Fill the smallest real gap.** Name the regression that would otherwise slip through. Prefer one assertion or case
  in the closest scenario over another file, mock layer or suite. For a bug, check that it fails before the fix and
  passes after it when practical. Don't repeat the same check at every layer or test private implementation details.
- Start with [ProductTest](app/src/testDebug/kotlin/dev/quantumbagel/autobahn/ProductTest.kt) for cross-module flows,
  [assistant scenarios](assistant/src/test/kotlin/dev/quantumbagel/autobahn/assistant/scenario/) for conversations and
  [ParkEdgeReplayTest](vehicle/src/test/kotlin/dev/quantumbagel/autobahn/vehicle/automation/ParkEdgeReplayTest.kt)
  for parking triggers. Reuse the existing rigs, synthetic fixtures and injected clocks. Reserve isolated unit tests
  for security boundaries, hostile input or data a user could lose.

## Write like a person

Everything people read here, from the README to a button's text, should sound like a friendly developer explaining their project
to someone who just found it.

- **Talk to the reader.** Say "you" and "we", use contractions, and start with what they can do or what they need. A little warmth
  is good. Hype isn't.
- **Keep it short.** One idea per sentence, everyday words, and no more than the reader needs right now. If a page explains
  everything, cut it. The code and the Git history remember the rest.
- **Avoid what makes text sound generated:** a bold lead-in on every bullet, a list where two sentences would do, groups of three for
  the rhythm, "not X, but Y", dramatic one-liners, stacked caveats, and words like "seamless", "robust" or "leverage".
- **Be honest without being gloomy.** Say once, plainly, what hasn't been tried. Don't repeat the warning on every page.
- **Read it aloud before you're done.** If you wouldn't say it to a friend, rewrite it.

## Verify the change

Run commands from the repository root. See [prerequisites](README.md#prerequisites) and the [tool guide](tools/README.md).

- Markdown: `python3 tools/check-docs.py`.
- JVM module: `./gradlew :core:test`. Android unit tests: `./gradlew :app:testDebugUnitTest`. Substitute the owning module.
- UI, navigation or motion: record the affected journey before and after with [`tools/ui.py`](tools/README.md) on an
  emulator, look at the frames at normal and slowed speed, and interrupt the movement. A passing build doesn't show that
  it looks right. Emulator timing says nothing about smoothness on a real device.
- Before committing cross-module changes: `tools/check.sh` (`--offline` with a populated cache). Don't weaken the checks.
- Device tests are separate and may replace app data. Get approval before running them and follow the order and
  precautions in [tools/check.sh](tools/check.sh). Report what ran, what failed and what remains unverified.

## Keep the repository safe

- Preserve unrelated work. Don't stage or commit unless asked. Follow the [commit rules](CONTRIBUTING.md#commits-and-pull-requests).
- Follow the [license header](CONTRIBUTING.md#license-headers) and [provenance rules](CONTRIBUTING.md#using-other-projects).
  Never commit secrets, personal data or captures of third-party apps. Put routine logs and drafts in `.scratch/`.
- Update the owning README when behavior changes. Record decisions in [DECISIONS.md](DECISIONS.md), test status in
  [docs/TESTED.md](docs/TESTED.md) and user-visible changes in [CHANGELOG.md](CHANGELOG.md). Don't rewrite raw evidence.
