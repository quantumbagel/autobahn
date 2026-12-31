<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Making a release

`tools/release.py` builds the release APK of a commit, signs it, checks what's in it, and writes the APK, its checksum, the
list of changes and the way back from a [crash report](#reading-a-crash-report) to `build/release/<version>/`. It doesn't tag, push or upload anything.

The script has built, signed and checked two versions with a throwaway key, which were installed one over the other
[on an emulator](TESTED.md#results-worth-knowing) (2026-12-31). It hasn't run with the release key yet, and no release APK has been on a phone.

The application ID is `dev.quantumbagel.autobahn`. Release automation uses `AUTOBAHN_*` and the
`autobahn.versionCode` and `autobahn.versionName` Gradle properties.

## Once: the key

Create the release key yourself and keep it outside this repository; "Sign your app" in Android's documentation has the
`keytool` command. Android only accepts an update signed with the same key as the installed app, so if you lose the key,
nobody can update. Keep two copies of the keystore in different places, and its password somewhere else.

Tell the script where the key is through environment variables or `keystore.properties`. Environment variables take precedence.

| Environment                  | `keystore.properties` | What                                             |
| ---------------------------- | --------------------- | ------------------------------------------------ |
| `AUTOBAHN_KEYSTORE`          | `storeFile`           | The keystore's path, best outside the repository |
| `AUTOBAHN_KEYSTORE_PASSWORD` | `storePassword`       | Its password                                     |
| `AUTOBAHN_KEY_ALIAS`         | `keyAlias`            | The name of the key in it                        |
| `AUTOBAHN_KEY_PASSWORD`      | `keyPassword`         | Key password. Defaults to the keystore password. |

`keystore.properties` goes in the repository root, one `name=value` per line. Git ignores it, and the script stops if that
ever changes. Make it readable only by you (`chmod 600 keystore.properties`). Passwords reach Android's `apksigner` through
its environment. They're never put on a command line, passed to Gradle or printed.

## Each release

1. In a pull request, rename **Unreleased** in [CHANGELOG.md](../CHANGELOG.md) to the version and date, and add a new, empty
   **Unreleased** above it. Merge it.
2. Check out that commit on `main`, with nothing uncommitted, and run `tools/check.sh`.
3. Run `tools/release.py 0.2.0` (add `--offline` to build from the local Gradle cache). It writes
   `build/release/0.2.0/CHANGELOG.md` with one line per commit since the last `vX.Y.Z` tag (`--since <commit>` starts it
   elsewhere). Check that nothing is missing from the version's section, then replace the file's contents with that section.
4. Install the APK over the previous release on a phone (Android 13 or later) and try what changed. The update ends the App
   windows companion, so **Start App windows again** should come first; turn it on again. Check that layouts, automations, reminders and the
   assistant's settings survived. For the first release, follow [the README](../README.md#install-it) on a phone that never had Autobahn, with the file opened on the phone.
5. Tag the commit with the command the script printed, push the tag and publish the files as a GitHub release. Leave out
   `--prerelease` from 1.0.0 on.

   ```sh
   git push origin v0.2.0
   cd build/release/0.2.0
   gh release create v0.2.0 autobahn-0.2.0.apk SHA256SUMS mapping.txt.gz --verify-tag --prerelease --title "Autobahn 0.2.0" --notes-file CHANGELOG.md
   ```

   People can check the download with `shasum -a 256 -c SHA256SUMS`. Keep `mapping.txt.gz` with the release: nothing else can read
   a crash report of that version, and a second build doesn't make the same one.

[CONTRIBUTING.md](../CONTRIBUTING.md#versions) says which number to raise. The version code is derived from it (1.2.3-rc1 is 10200301 and 1.2.3 is 10200399), so it grows with each version;
`--version-code` overrides it. The script won't rebuild a version that is tagged or already in `build/release/`. Any other
build is a development build and says dev (1).

## Reading a crash report

R8 shrinks the release: it drops what nothing uses and moves the rest around, also from one method into another. Names stay as they are, so a
report from Settings, About says roughly where something went wrong. `mapping.txt.gz` of that version says it exactly, to the line, with
`retrace` from Android's command-line tools:

```sh
gunzip -k build/release/0.2.0/mapping.txt.gz
sed -E -e 's/^ +at (.+):([0-9]+)$/    at dev.quantumbagel.autobahn.\1(X:\2)/' -e 's/dev\.quantumbagel\.autobahn\.((androidx|android|kotlinx?|rikka|moe)\.)/\1/' report.txt |
  retrace build/release/0.2.0/mapping.txt
```

The `sed` turns the report's short lines into the ones `retrace` knows. A line of a library can be ours: R8 merges small classes that look alike. A stack trace from `adb logcat` needs none. Of your own build it's
`app/build/outputs/mapping/release/mapping.txt`.

What R8 must leave alone is in [app/proguard-rules.pro](../app/proguard-rules.pro) and
[windows/consumer-rules.pro](../windows/consumer-rules.pro). Whatever is found by its name while the app runs, or whose class name means something, needs a rule there.
**A debug build doesn't show it when one is missing.** Try the release build.

## What is checked

The script checks the APK before publishing the release files. To check an existing APK, run `tools/release.py --verify <apk>`.

- It has no class from the developer tools, the car bench, the simulated head unit or `:probe`, and none of their code in another class. The second needs the `mapping.txt` of the
  same build (`--mapping`; by default the one of the last `:app:assembleRelease`).
- It isn't debuggable or test-only, and has Autobahn's application ID and the version you asked for.
- It exports exactly what's in `tools/release-exported.txt`, each component with the permission that guards it.
- It has the license of every library in it, and no license of one that is gone ([where they are](../THIRD_PARTY_NOTICES.md#in-the-app)). This reads the dependency list of the last
  `:app:assembleRelease`, so check an APK right after you build it.
- It has no keystore, key or certificate file in it.
- It's signed by one key, and not Android's debug key. The script prints the certificate's SHA-256; compare it with the last
  release's.
