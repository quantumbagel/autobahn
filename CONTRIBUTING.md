<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Contributing

Autobahn is GPL-3.0-or-later. By contributing you agree your work may be distributed under those terms. Start with the
[README](README.md) (prerequisites, status) and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) (who owns what).

## Build and check

```sh
./gradlew :app:assembleDebug          # debug APK
./gradlew :core:test                  # one module; the JVM modules are :core :vehicle :link :headunit-sim :assistant
./gradlew :car:testDebugUnitTest      # Android unit tests also run on the JVM (:app, :assistant-android, :windows likewise)
tools/check.sh                        # everything, then the secret scan
tools/check.sh --offline              # same, from the local Gradle cache
```

Run the smallest relevant check while you work, and `tools/check.sh` before you commit anything that crosses modules. It
runs:

- all JVM tests, and the Android unit tests of `:app :car :assistant-android :windows`
- lint for every Android module; unused `:app` resources fail debug lint
- debug assembly of `:app` and `:probe`, and release assembly of `:app`, `:car`, `:assistant-android` and `:windows`
- the API level check on both `:app` APKs, and `tools/release.py --verify` on the unsigned release APK
- the tooling tests, the local documentation links, and `tools/secret-scan.py --all` over tracked and non-ignored
  untracked files

Don't weaken it to get green: no skipped tasks, lint baselines or suppressions, and no `--continue` hiding a failure.

**API levels.** Lint's `NewApi` never inspects the plain Kotlin/JVM modules, but their classes ship in the APK. So
`tools/api-level-check.py` reads the compiled DEX (after D8's desugaring) and fails on any platform API that is newer than
minSdk or absent from Android, unless `tools/api-level-allowlist.txt` lists it with its `SDK_INT` guard. Run it alone with
`python3 tools/api-level-check.py` (`--self-test` needs no build). Fix findings in the source. Only allowlist a call after
you've read the code and seen the guard.

**Release contents.** The release APK can't contain any developer, bench, simulator or probe class, and must export
exactly what is in `tools/release-exported.txt`. If you change that list, explain why in
[docs/PRIVACY_AND_SECURITY.md](docs/PRIVACY_AND_SECURITY.md). Signed releases are covered in
[docs/RELEASE.md](docs/RELEASE.md).

**Test counts.** To count tests for a status document, force them to rerun (`./gradlew --offline <the test tasks of
tools/check.sh> --rerun-tasks`) and count the `<testcase` entries in each module's `build/test-results/` XML.

### Instrumented tests

These need an emulator or a device, so `tools/check.sh` doesn't run them and their results are recorded separately. Its
header has the full commands and order for each module. In short: build the test APK, install it with `-t` (never `-g`), and
run `adb shell am instrument -w -r <package>.test/androidx.test.runner.AndroidJUnitRunner`. Don't use
`connectedDebugAndroidTest`: Gradle uninstalls the test package when it finishes, and the result files go with it.

Autobahn doesn't open Home without the companion, so start it before the `:windows` and `:app` suites, as the adb shell
user:

```sh
adb shell pm path dev.quantumbagel.autobahn.windows.test     # or dev.quantumbagel.autobahn for :app; drop "package:"
adb shell CLASSPATH=<that path> app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
```

It runs until the device restarts or that package is reinstalled. Stop it with the app's Turn off or
`adb shell pkill autobahn-appwin`. Some classes need it **not** running: `A_ModeOffTest` and `M_FirstPaneAfterConnectTest` in
`:windows`, `S1a_FirstLaunchBlockedTest` and `S5a_AppWindowsOffTest` in `:app`.

On a fresh emulator, dismiss Android's **Viewing full screen** tutorial when Home opens. It can make the Talk test report `com.android.systemui` as the foreground app.

Don't run `adb shell am force-stop` during an instrumented test; it ends the run. Past runs and their commands are under
`docs/evidence/` (`car-link/`, `windows/`, `app/`). None changed a permission or setting through adb unless its README says
so.

## Code rules

- Keep logic testable on the JVM. `:core`, `:vehicle`, `:link` and `:assistant` can't see Android; keep it that way.
- Keep each feature in one module. Don’t bypass `:core`'s edit pipeline or
  `:vehicle`'s driving policy. Where two modules meet, write an adapter in the module that sees both.
- Prefer a few tests that run the product end to end over many that check one class. `ProductTest` in `:app` is the place to
  start: the real Home, layouts on disk, assistant, automations and car link, with a simulated car. Write a narrow test only
  for security, hostile input, or files a user could lose.
- Tests use injected clocks, synthetic sessions and fixtures, never real time, accounts, keys or positions.
- Follow the [driving policy](DECISIONS.md#driving-state) and [App windows requirement](DECISIONS.md#app-windows).
  Keep the checks of what can be shown and what fits, app permissions, opt-ins and confirmations in place. Don’t add an
  “allow all for testing” path to a `main` source set. Test-only code lives in `src/test`, `src/debug` or `src/androidTest`.
- When you change what a module does, update its README in the same commit.

## Repository hygiene

- Record project decisions **only in [DECISIONS.md](DECISIONS.md)**, with the reason, the date if known and what changed.
  Unsettled ones go under [open questions](DECISIONS.md#open-questions). Keep their numbers when you resolve them.
- What has been tested, and where, goes **only in [docs/TESTED.md](docs/TESTED.md)**. [STATUS.md](STATUS.md) sums it up for people who want to use Autobahn: update it from there, and never make it better than it is. Module READMEs explain how the code works
  and link to decisions instead of repeating them. Run `python3 tools/check-docs.py` after changing links.
- When you remove superseded code, remove its unused resources too. Keep experiments and fixtures out of production source
  sets.
- Put routine logs and drafts in `.scratch/`. Keep evidence for distinct observations, regressions and reproducible
  benchmarks. Never edit raw output to match newer names or behavior; [docs/evidence](docs/evidence/README.md) describes the
  one exception.

## License headers

Every original source file carries `SPDX-License-Identifier: GPL-3.0-or-later` as its first comment:

- Kotlin, Java, Gradle `.kts`: `// SPDX-License-Identifier: GPL-3.0-or-later`
- Shell and Python (after the shebang): `# SPDX-License-Identifier: GPL-3.0-or-later`
- Markdown: `<!-- SPDX-License-Identifier: GPL-3.0-or-later -->` on the first line
- XML: the same HTML comment, after the XML declaration
- JSON and other formats that cannot hold comments: a sidecar `<file>.license` containing the identifier and a line
  saying what the file is (for fixtures, that they are synthetic)

Don't add a header to third-party material, and don't relicense it.

## Using other projects

Don't copy code from any third-party protocol implementation, including AARE and the public projects named in
[link/PROVENANCE.md](link/PROVENANCE.md), and don't transliterate it line by line. If you re-derive behavior, numbers or test
cases from a source, record it in the module's `PROVENANCE.md`: what you took, where from, what is Autobahn's own, and what
is still uncertain. If you're not sure of a source's license, say so there.

A new dependency, font or asset needs a license you can name. Add it to [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) in
the same commit, and to `app/src/main/assets/licenses/` if it ships in the APK (the release check fails without it). If you're unsure of the license, ask before adding it.

## Recording a test on a device

Put the raw output under `docs/evidence/<topic>/<device>-<api>-<yyyymmdd>/` with a short `README.md`: the device, the exact
commands, the results and anything adb changed on the device. Keep raw output as the device wrote it. Never record credentials
or device identifiers. Then update the tables in [docs/TESTED.md](docs/TESTED.md) and [STATUS.md](STATUS.md), and say "simulated car" when it wasn't a real
one.

## Branches and pull requests

- `main` should always build and pass `tools/check.sh`. Work on a short-lived branch and open a pull request.
- GitHub runs `tools/check.sh` on every pull request and on `main`. Merge once it passes.
- Pull requests are squashed into one commit, so write the title like a commit message.
- If people who install Autobahn will notice the change, add a line under **Unreleased** in [CHANGELOG.md](CHANGELOG.md).
  Until 0.1.0 is out, that section says what Autobahn does, on one page: correct it there, and don't tell what was different before.

## Versions

Versions are `MAJOR.MINOR.PATCH`, tagged `vMAJOR.MINOR.PATCH` on `main`. Until 1.0.0:

- **Minor** (0.1.0 to 0.2.0): new features, or anything that changes how existing setups behave.
- **Patch** (0.1.0 to 0.1.1): fixes only.

A release candidate, such as 0.1.0-rc1, is what would become that version if nobody finds a reason against it. It's published as a
pre-release, and updates to the finished version like any other.

From 1.0.0, a major version means an update needs something from the user, such as setting up again. Development
builds call themselves `dev`. [docs/RELEASE.md](docs/RELEASE.md) has the release steps.

## Commits

- Keep commits small: one logical step each, with the relevant tests passing.
- A plain imperative one-line message ("Add ...", "Document ...", "Fix ..."). No trailers, no co-author lines, no tool
  names.
- Stage explicit paths, never `git add -A` or `git add .`. Review `git diff --cached --stat` and the staged diff, and
  commit with the same pathspecs (`git commit -m "..." -- <paths>`), so unrelated working-tree changes stay untouched.
- Run `python3 tools/secret-scan.py --staged` before every commit.
- Never commit credentials, keys, tokens, certificates, real positions, transcripts, personal notifications or account
  information, or screenshots, frames or recordings of third-party apps. Examples use synthetic data. Simulated
  positions only.
- Don't amend or rewrite commits that have been pushed.
- Don't stash, revert or commit changes you didn't make. If they're in your way, ask whoever made them.
