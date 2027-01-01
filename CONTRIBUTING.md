<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Contributing

Thanks for helping! You can do that without writing code: [try Autobahn in your
car](docs/DEVICE_CHECKS.md#an-hour-with-a-car) and tell us how it went.

If you do want to write code, set up the [build](README.md#build-it) and read [how the modules fit
together](docs/ARCHITECTURE.md). For anything bigger than a fix, open an issue first so we can talk about it. Autobahn
is GPL-3.0-or-later, and by contributing you agree that your work may be distributed under those terms.

## Build and check

```sh
./gradlew :core:test                  # one plain Kotlin module: :core :vehicle :link :headunit-sim :assistant
./gradlew :app:testDebugUnitTest      # one Android module, without a device: :app :car :assistant-android :windows
tools/check.sh                        # everything
```

Run the tests of the module you're changing while you work, and `tools/check.sh` before you commit something that
touches several. It runs all the unit tests, lint and builds, then checks the release APK, the documentation links and
that no secret slipped in. GitHub runs the same script on every pull request.

If a check fails, please fix the cause. Don't skip a task, add a lint baseline or suppress a warning to get past it.
Two checks can surprise you:

- `tools/api-level-check.py` reads the compiled app and complains about Android calls that are newer than our minimum
  version. Lint can't see those in the plain Kotlin modules. Only add a call to `tools/api-level-allowlist.txt` if the
  code really checks `SDK_INT` first.
- `tools/release.py --verify` fails if the app exports a component that isn't in `tools/release-exported.txt`. If you
  add one, explain it in [Privacy and security](docs/PRIVACY_AND_SECURITY.md#what-other-apps-can-reach).

### Tests on a device

These aren't part of `tools/check.sh`, and some of them clear Autobahn's data. The top of
[tools/check.sh](tools/check.sh) has the commands, the order and what to watch out for, so read it first. Use
`am instrument` as shown there and not `connectedDebugAndroidTest`, which deletes the results.

## Code

- `:core`, `:vehicle`, `:link`, `:assistant` and `:headunit-sim` don't know Android. Keep it that way, so their tests
  run anywhere. If two modules have to meet, write a small adapter in the one that sees both.
- Every change to windows goes through `ScreenEditor.submit` in `:core`, whether it came from a finger, a voice or an
  automation.
- We prefer a few tests that run the whole product over many that check one class.
  [ProductTest](app/src/testDebug/kotlin/dev/quantumbagel/autobahn/ProductTest.kt) is a good place to start. Write a
  narrow test for security, hostile input or files that somebody could lose.
- Tests use made-up data and a clock they control. Never put real accounts, keys or positions in one.
- Code that exists for tests belongs in `src/test`, `src/debug` or `src/androidTest`. Nothing in `src/main` may skip a
  permission, a question or a check.
- If you change what a module does, update its README in the same commit. If you remove something, take its strings
  and images with it.

Text that people read should sound like you'd say it to a friend. [AGENTS.md](AGENTS.md#write-like-a-person) has a few
rules for that, and [Design](docs/DESIGN.md#words) has the words we use in the app.

## Where things are written down

- [DECISIONS.md](DECISIONS.md) has what we decided and why, and the open questions. Code comments cite the numbers of
  those questions, so keep them.
- [docs/TESTED.md](docs/TESTED.md) has what has been tested and where. [STATUS.md](STATUS.md) sums that up for people
  who want to use Autobahn. Don't make it sound better than it is.
- [CHANGELOG.md](CHANGELOG.md) gets a line under **Unreleased** if people who install Autobahn will notice your
  change.

Run `python3 tools/check-docs.py` after you've changed links. Logs and drafts go into `.scratch/`, which Git ignores.

## License headers

Every source file of ours starts with `SPDX-License-Identifier: GPL-3.0-or-later` in a comment. In shell and Python
scripts it comes after the shebang, in XML after the declaration, and in Markdown on the first line as
`<!-- SPDX-License-Identifier: GPL-3.0-or-later -->`. A file that can't hold comments, such as JSON, gets a
`<file>.license` next to it with the identifier and a line about what the file is.

Don't add the header to other people's files, and don't relicense them.

## Using other projects

Don't copy or transliterate code from any other implementation of the car protocol, including AARE and the projects
named in [link/PROVENANCE.md](link/PROVENANCE.md). If you take a number, a behavior or a test case from somewhere,
write down in the module's `PROVENANCE.md` what it is, where it's from and what you aren't sure about.

A new library, font or image needs a license you can name. Add it to [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
in the same commit, and to `app/src/main/assets/licenses/` if it ends up in the app. If you aren't sure about the
license, ask first.

## Recording a test on a device

Write down the device, the Android version, the commit, what you did and what happened, and put the result into
[docs/TESTED.md](docs/TESTED.md). Say "simulated car" when it wasn't a real one. If you keep raw output, don't edit it
afterwards. Leave out names, keys, serial numbers, addresses and screenshots of other people's apps.

## Commits and pull requests

- Work on a short-lived branch and open a pull request. `main` should always build. We squash a pull request into one
  commit, so write its title like a commit message.
- Keep commits small, with one plain line such as "Add ..." or "Fix ...". No trailers, co-author lines or tool names.
- Stage files by name and look at `git diff --cached` before you commit, so nothing unrelated comes along. Then run
  `python3 tools/secret-scan.py --staged`.
- Never commit keys, tokens, certificates, real positions, conversations, personal notifications, or pictures and
  recordings of other companies' apps.
- Don't rewrite commits that have been pushed, and leave changes alone that aren't yours.

## Versions

Versions are `MAJOR.MINOR.PATCH`. Until 1.0.0, a new minor version (0.1.0 to 0.2.0) brings features or changes how
your setup behaves, and a patch (0.1.0 to 0.1.1) only fixes things. From 1.0.0 on, a new major version means that you
have to do something after the update, such as setting up again.

A release candidate such as 0.1.0-rc1 becomes that version if nobody finds a reason against it. Builds that you make
yourself are called `dev`. [docs/RELEASE.md](docs/RELEASE.md) has the steps for a release.
