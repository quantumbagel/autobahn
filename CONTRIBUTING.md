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
- debug assembly of `:app`, `:probe` and `:labs`, and release assembly of `:app`, `:car`, `:assistant-android` and `:windows`
- the API level check on both `:app` APKs, and `tools/release.py --verify` on the unsigned release APK
- the tooling tests, the local documentation links, and `tools/secret-scan.py --all` over tracked and non-ignored
  untracked files

Don't weaken it to get green: no skipped tasks, lint baselines or suppressions, and no `--continue` hiding a failure.

**API levels.** Lint's `NewApi` never inspects the plain Kotlin/JVM modules, but their classes ship in the APK. So
`tools/api-level-check.py` reads the compiled DEX (after D8's desugaring) and fails on any platform API that is newer than
minSdk or absent from Android, unless `tools/api-level-allowlist.txt` lists it with its `SDK_INT` guard. Run it alone with
`python3 tools/api-level-check.py` (`--self-test` needs no build). Fix findings in the source. Only allowlist a call after
you've read the code and seen the guard.

**Release contents.** The release APK can't contain any developer, bench, simulator, probe or labs class, and must export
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

On a fresh emulator, dismiss Android's **Viewing full screen** tutorial when Home opens. It can cover Close in Control
Center and make the Talk test report `com.android.systemui` as the foreground app.

Don't run `adb shell am force-stop` during an instrumented test; it ends the run. Past runs and their commands are under
`docs/evidence/` (`car-link/`, `windows/`, `app/`). None changed a permission or setting through adb unless its README says
so.

## Code rules

- Keep logic testable on the JVM. `:core`, `:vehicle`, `:link` and `:assistant` can't see Android; keep it that way.
- Keep each feature in one module. Don’t bypass `:core`'s edit pipeline or
  `:vehicle`'s driving policy. Where two modules meet, write an adapter in the module that sees both.
- Tests use injected clocks, synthetic sessions and fixtures, never real time, accounts, keys or positions. Add the
  regression test before replacing working behavior.
- Follow the [driving policy](DECISIONS.md#driving-state) and [App windows requirement](DECISIONS.md#app-windows).
  Keep capability and layout checks, app permissions, opt-ins and confirmations in place. Don’t add an “allow all for
  testing” path to a `main` source set. Test-only code lives in `src/test`, `src/debug` or `src/androidTest`.
- When you change what a module does, update its README in the same commit. Don't claim more than the evidence shows.

## Repository hygiene

- Record project decisions **only in [DECISIONS.md](DECISIONS.md)**, with the reason, the date if known and what changed.
  Unsettled ones go under [open questions](DECISIONS.md#open-questions). Keep their numbers when you resolve them.
- Evidence, blockers and remaining checks go in [STATUS.md](STATUS.md). Module READMEs explain the implementation and link
  to decisions instead of repeating them. Run `python3 tools/check-docs.py` after changing links.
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
the same commit, and to the in-app notices if it ships in the APK. If you're unsure of the license, ask before adding it.

## Evidence vocabulary

Use these six terms exactly, in code comments, docs and commit messages:

| Word                           | Means                                                                                     |
| ------------------------------ | ----------------------------------------------------------------------------------------- |
| **verified on hardware**       | Observed on a real device, and a real car where the claim is about a car. Stock settings. |
| **verified on bench**          | Observed on physical bench hardware, for example a head unit on a desk.                   |
| **simulated**                  | Observed in JVM tests, on an emulator or against the simulated head unit. Say which.      |
| **implemented but unverified** | The code exists; it has not been observed doing the thing.                                |
| **blocked**                    | Needs a capability or permission an ordinary app cannot get. Name the capability.         |
| **deferred**                   | Not built or not tested yet, and not blocked.                                             |

Passing on a simulator doesn't prove car compatibility, and an emulator isn't hardware. Don't write "works" about anything
that isn't **verified on hardware**.

Put evidence under `docs/evidence/<topic>/<device>-<api>-<yyyymmdd>/`. Its `README.md` gives the device properties, the exact
commands, what each file is, the results with their evidence level, anywhere adb or a shell touched the device, and the
caveats. Keep raw output exactly as the device wrote it, and generate summaries with a script. Record which credentials were
present or absent, never their values.

## Branches and pull requests

- `main` should always build and pass `tools/check.sh`. Work on a short-lived branch and open a pull request.
- GitHub runs `tools/check.sh` on every pull request and on `main`. Merge once it passes.
- Pull requests are squashed into one commit, so write the title like a commit message.
- If people who install Autobahn will notice the change, add a line under **Unreleased** in [CHANGELOG.md](CHANGELOG.md).

## Versions

Versions are `MAJOR.MINOR.PATCH`, tagged `vMAJOR.MINOR.PATCH` on `main`. Until 1.0.0:

- **Minor** (0.1.0 to 0.2.0): new features, or anything that changes how existing setups behave.
- **Patch** (0.1.0 to 0.1.1): fixes only.

From 1.0.0, a major version means an update needs something from the user, such as setting up again or a backup that no longer
imports. Development builds call themselves `dev`. [docs/RELEASE.md](docs/RELEASE.md) has the release steps.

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
