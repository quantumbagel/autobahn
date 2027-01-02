<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Making a release

`tools/release.py` builds the APK of a commit, signs it and checks it. It leaves the APK, its checksum, a list of
commits and a `mapping.txt.gz` in `build/release/<version>/`. It doesn't tag, push or upload anything; you do that
yourself at the end.

## Once: the key

Make the release key yourself, with the `keytool` command under "Sign your app" in Android's documentation, and keep
it outside the repository. Android only installs an update that has the same key as the app it replaces. If you lose
the key, nobody can update. Keep two copies of the keystore in different places, and the password somewhere else.

Tell the script where the key is, either in the environment or in `keystore.properties` in the root of the repository.
The environment wins.

| Environment | `keystore.properties` | What it is |
| --- | --- | --- |
| `AUTOBAHN_KEYSTORE` | `storeFile` | Path of the keystore |
| `AUTOBAHN_KEYSTORE_PASSWORD` | `storePassword` | Its password |
| `AUTOBAHN_KEY_ALIAS` | `keyAlias` | Name of the key in it |
| `AUTOBAHN_KEY_PASSWORD` | `keyPassword` | Password of the key, if it has its own |

The file has one `name=value` per line. Git ignores it. Make it readable only for you with
`chmod 600 keystore.properties`. The script never prints the passwords or puts them on a command line.

[SECURITY.md](../SECURITY.md) sends people to GitHub's private reports, so **Private vulnerability reporting** has to
be on in the repository's settings.

## Each release

1. In [CHANGELOG.md](../CHANGELOG.md), rename **Unreleased** to the version and date, and add a new, empty
   **Unreleased** above it. Merge that.
2. Check out that commit on `main`, with nothing uncommitted, and run `tools/check.sh`.
3. Run `tools/release.py 0.2.0`. Compare the list of commits in `build/release/0.2.0/CHANGELOG.md` with your section
   of the changelog, then replace its contents with that section.
4. Install the APK on a phone over the previous version and try what changed. Start App windows again, and see that
   the sets, automations and settings are still there. For the first release, follow [the
   README](../README.md#install-it) on a phone that never had Autobahn.
5. Tag the commit with the command that the script printed, then publish:

   ```sh
   git push origin v0.2.0
   cd build/release/0.2.0
   gh release create v0.2.0 autobahn-0.2.0.apk SHA256SUMS mapping.txt.gz --verify-tag --prerelease --title "Autobahn 0.2.0" --notes-file CHANGELOG.md
   ```

   From 1.0.0 on, leave out `--prerelease`. People can check their download with `shasum -a 256 -c SHA256SUMS`.

[CONTRIBUTING.md](../CONTRIBUTING.md#versions) says which number comes next. The version code follows from it
(1.2.3-rc1 is 10200301, 1.2.3 is 10200399). The script won't build a version again that has a tag or is already in
`build/release/`.

For 0.1.0-rc3 we used `--version-code 100019` so it could update the tablet build numbered 100018.
For any further 0.1.0 candidates, use a code above the last build and below 100099, the code for 0.1.0.

## Reading a crash report

A release is shrunk by R8, which also moves code from one method into another. Names stay as they are, so a report
tells you roughly where something broke. For the exact line you need the `mapping.txt.gz` of that version, and
`retrace` from Android's command-line tools. Always publish that file with the release, because a second build doesn't
make the same one.

```sh
gunzip -k build/release/0.2.0/mapping.txt.gz
sed -E -e 's/^ +at (.+):([0-9]+)$/    at dev.quantumbagel.autobahn.\1(X:\2)/' -e 's/dev\.quantumbagel\.autobahn\.((androidx|android|kotlinx?|rikka|moe)\.)/\1/' report.txt |
  retrace build/release/0.2.0/mapping.txt
```

The `sed` turns the short lines of a report into ones that `retrace` understands. You don't need it for a stack trace
from `adb logcat`.

If something is found by its name while the app runs, R8 needs a rule for it in
[app/proguard-rules.pro](../app/proguard-rules.pro) or [windows/consumer-rules.pro](../windows/consumer-rules.pro).
You won't notice a missing rule in a debug build, so try the release build.

## What the script checks

It stops if the APK is debuggable or has the wrong ID or version, if it contains developer tools, the simulated car or
the probe, or if it has a key or certificate file in it. Every exported component has to be in
`tools/release-exported.txt`, and every library needs [its license](../THIRD_PARTY_NOTICES.md#in-the-app). It also
refuses Android's debug key. At the end it prints the SHA-256 of the signing certificate, which should be the same as
last time.

`tools/release.py --verify <apk>` runs the checks on an APK you already have. Do it right after the build, because it
needs the lists that Gradle left behind.
