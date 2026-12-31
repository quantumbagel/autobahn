#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""tools/release.py without building or signing anything: what it reads, decides and refuses."""

import os
import struct
import tempfile
import unittest

import release

MANIFEST = """N: android=http://schemas.android.com/apk/res/android (line=2)
  E: manifest (line=2)
    A: http://schemas.android.com/apk/res/android:versionCode(0x0101021b)=2000
    A: http://schemas.android.com/apk/res/android:versionName(0x0101021c)="0.2.0" (Raw: "0.2.0")
    A: package="dev.quantumbagel.autobahn" (Raw: "dev.quantumbagel.autobahn")
      E: queries (line=5)
          E: provider (line=6)
            A: http://schemas.android.com/apk/res/android:authorities(0x01010018)="someone.else" (Raw: "someone.else")
      E: application (line=9)
        A: http://schemas.android.com/apk/res/android:name(0x01010003)="dev.quantumbagel.autobahn.App" (Raw: "dev.quantumbagel.autobahn.App")
          E: activity (line=10)
            A: http://schemas.android.com/apk/res/android:name(0x01010003)="a.Main" (Raw: "a.Main")
            A: http://schemas.android.com/apk/res/android:exported(0x01010010)=true
              E: intent-filter (line=11)
                  E: action (line=12)
                    A: http://schemas.android.com/apk/res/android:name(0x01010003)="android.intent.action.MAIN" (Raw: "android.intent.action.MAIN")
          E: service (line=13)
            A: http://schemas.android.com/apk/res/android:name(0x01010003)="a.Listener" (Raw: "a.Listener")
            A: http://schemas.android.com/apk/res/android:permission(0x01010006)="android.permission.BIND" (Raw: "android.permission.BIND")
            A: http://schemas.android.com/apk/res/android:exported(0x01010010)=true
          E: service (line=17)
            A: http://schemas.android.com/apk/res/android:name(0x01010003)="a.Private" (Raw: "a.Private")
            A: http://schemas.android.com/apk/res/android:exported(0x01010010)=false
"""


def dex(*names):
    """A DEX file with nothing in it but the definitions of these classes."""
    header, strings, n = 0x70, b"", len(names)
    data_at = header + 4 * n + 4 * n + 32 * n
    offsets = []
    for name in names:
        offsets.append(data_at + len(strings))
        strings += bytes([len(name)]) + name.encode() + b"\0"
    out = bytearray(header)
    out[:8] = b"dex\n035\0"
    struct.pack_into("<II", out, 0x38, n, header)
    struct.pack_into("<II", out, 0x40, n, header + 4 * n)
    struct.pack_into("<II", out, 0x60, n, header + 8 * n)
    out += b"".join(struct.pack("<I", o) for o in offsets)
    out += b"".join(struct.pack("<I", i) for i in range(n))
    out += b"".join(struct.pack("<I", i) + bytes(28) for i in range(n))
    return bytes(out + strings)


class ReleaseTest(unittest.TestCase):
    def test_the_version_code_grows_with_the_version(self):
        names = ["0.1.0-rc1", "0.1.0-rc2", "0.1.0-rc10", "0.1.0", "0.1.1-rc1", "0.1.1", "0.1.9", "0.1.10", "0.2.0", "0.10.0", "1.0.0", "1.2.3", "10.0.0"]
        codes = [release.version_code(release.parse_version(n)) for n in names]
        self.assertEqual(codes, sorted(set(codes)))
        self.assertEqual(release.version_code(release.parse_version("1.2.3")), 10200399)
        self.assertGreater(codes[0], 1, "newer than every development build")
        for wrong in ("1", "1.2", "v1.2.3", "1.2.3-beta", "1.2.3rc1", "1.2.3-rc0", "1.2.3-rc99", "01.2.3", "1.100.0", "1.0.1000", ""):
            with self.assertRaises(release.ToolError):
                release.parse_version(wrong)

    def test_the_last_release_is_the_highest_version_not_the_last_word(self):
        self.assertEqual(release.last_release(["v0.9.0", "v0.10.0", "vacation", "v0.2.0"]), "v0.10.0")
        self.assertEqual(release.last_release(["v0.1.0-rc1", "v0.1.0-rc2"]), "v0.1.0-rc2")
        self.assertEqual(release.last_release(["v0.1.0", "v0.1.0-rc2"]), "v0.1.0")
        self.assertIsNone(release.last_release(["start"]))

    def test_the_environment_goes_before_the_file_and_what_is_missing_is_named_without_a_value(self):
        with tempfile.TemporaryDirectory() as root:
            open(os.path.join(root, "a.store"), "w").close()
            file = release.parse_properties("# mine\nstoreFile=a.store\nstorePassword = from=file\nkeyAlias=k\n")
            key = release.signing({"AUTOBAHN_KEY_ALIAS": "other"}, file, root)
            self.assertEqual(key, (os.path.join(root, "a.store"), "from=file", "other", "from=file"))
            with self.assertRaises(release.ToolError) as missing:
                release.signing({"AUTOBAHN_KEYSTORE_PASSWORD": "hush"}, {"storeFile": "a.store"}, root)
            self.assertIn("AUTOBAHN_KEY_ALIAS", str(missing.exception))
            self.assertNotIn("hush", str(missing.exception))
            with self.assertRaises(release.ToolError):
                release.signing({}, dict(file, storeFile="gone.store"), root)

    def test_the_file_with_the_passwords_is_ignored_by_git(self):
        self.assertTrue(release.ignored_by_git(os.path.join(release.ROOT, release.PROPERTIES)))
        self.assertTrue(release.ignored_by_git(os.path.join(release.ROOT, "build", "release")))

    def test_development_classes_are_found_in_a_dex(self):
        ours = "Ldev/quantumbagel/autobahn/"
        classes = list(release.dex_classes(dex(ours + "MainActivity;", ours + "car/bench/CarBench;", ours + "car/Bench;")))
        self.assertEqual(len(classes), 3)
        self.assertEqual(release.forbidden_classes(classes), [ours + "car/bench/CarBench;"])
        with self.assertRaises(release.ToolError):
            list(release.dex_classes(b"PK\x03\x04"))

    def test_development_code_is_found_where_r8_put_it(self):
        ours = "dev.quantumbagel.autobahn."
        clean = [
            ours + "MainActivity -> " + ours + "MainActivity:\n",
            ours + "developer.Panel -> R8$$REMOVED$$CLASS$$0:\n",
            "    1:2:void onCreate(" + ours + "developer.Panel):5:5 -> onCreate\n",
        ]
        self.assertEqual(release.forbidden_code(clean), [])
        inlined = "    3:4:void " + ours + "developer.Panel.open(int):9:9 -> onCreate\n"
        merged = ours + "car.bench.CarBench -> " + ours + "MainActivity$1:\n"
        self.assertEqual(release.forbidden_code(clean + [inlined, merged]), [inlined.strip(), merged.strip()])

    def test_every_package_that_only_debug_builds_have_is_a_development_package(self):
        def packages(*parts):
            top = os.path.join(release.ROOT, *parts, "kotlin")
            for folder, _, files in os.walk(top):
                if any(f.endswith((".kt", ".java")) for f in files):
                    yield "L" + os.path.relpath(folder, top).replace(os.sep, "/") + "/"

        only = set(packages("headunit-sim", "src", "main"))
        for module in ("app", "car", "assistant-android", "windows"):
            shipped = set(packages(module, "src", "main")) | set(packages(module, "src", "release"))
            only |= set(packages(module, "src", "debug")) - shipped
        self.assertGreaterEqual(len(only), 3)
        self.assertEqual([p for p in sorted(only) if not p.startswith(release.FORBIDDEN)], [])

    def test_the_manifest_is_held_to_the_list(self):
        m = release.parse_manifest(MANIFEST)
        self.assertEqual(m.exported, {"a.Main": "-", "a.Listener": "android.permission.BIND"})
        expected = release.parse_exported("# list\na.Main -  # the icon\na.Listener android.permission.BIND\n")
        self.assertEqual(release.manifest_problems(m, expected, "0.2.0", 2000), [])
        self.assertEqual(len(release.manifest_problems(m, expected, "0.2.1", 2001)), 1)
        self.assertEqual(len(release.manifest_problems(m, {"a.Main": "-"})), 1, "one more")
        self.assertEqual(len(release.manifest_problems(m, dict(expected, **{"a.Gone": "-"}))), 1, "one less")
        self.assertEqual(len(release.manifest_problems(m, dict(expected, **{"a.Listener": "-"}))), 1, "unguarded")
        open_to_all = m._replace(debuggable=True, test_only=True, package="x")
        self.assertEqual(len(release.manifest_problems(open_to_all, expected)), 3)

    def test_every_library_in_the_apk_has_its_license_there(self):
        report = """library {
  maven_library {
    groupId: "a"
    artifactId: "ships"
    version: "1"
  }
  digests {
    sha256: "x"
  }
}
library {
  maven_library {
    groupId: "a"
    artifactId: "only-names-others"
  }
}
"""
        shipped = release.shipped_libraries(report)
        self.assertEqual(shipped, {"a:ships"})
        self.assertEqual(len(release.shipped_libraries(report + "library {\n  digests {\n  }\n}\n")), 2, "a local file")
        files = {"index.txt": b"[A]\ntext A.txt\nlibrary a:ships\n", "A.txt": b"Free", "GPL-3.0.txt": b"GPL"}
        self.assertEqual(release.license_problems(files, shipped, b"GPL"), [])
        self.assertEqual(len(release.license_problems(files, shipped | {"b:new"}, b"GPL")), 1, "a new library")
        self.assertEqual(len(release.license_problems(files, set(), b"GPL")), 1, "one that is gone")
        self.assertEqual(len(release.license_problems(dict(files, **{"A.txt": b" "}), shipped, b"GPL")), 1, "no text")
        self.assertEqual(len(release.license_problems({}, shipped, b"GPL")), 2, "no licenses at all")

    def test_one_key_signs_it_and_not_the_debug_key(self):
        line = "Signer #1 certificate DN: %s\nSigner #1 certificate SHA-256 digest: %s\n"
        self.assertEqual(release.certificate(line % ("CN=Owner", "ab" * 32)), ("ab" * 32, []))
        self.assertEqual(len(release.certificate(line % ("C=US, O=Android, CN=Android Debug", "ab" * 32))[1]), 1)
        self.assertEqual(len(release.certificate(line % ("CN=A", "ab" * 32) + line % ("CN=B", "cd" * 32))[1]), 1)
        self.assertEqual(len(release.certificate("")[1]), 1)

    def test_the_changelog_says_what_since_when_and_from_which_commit(self):
        text = release.changelog("0.2.0", 2000, "abc", "2026-12-24", "v0.1.0", ["Add a thing", "Fix another"])
        self.assertIn("# Autobahn 0.2.0\n\n2026-12-24, version code 2000, commit abc.\n\nSince v0.1.0:\n\n- Add a thing\n", text)
        self.assertIn("The first release:", release.changelog("0.1.0", 1000, "abc", "2026-12-24", None, []))


if __name__ == "__main__":
    unittest.main()
