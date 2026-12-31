#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Build, sign, check and describe one release of :app. The steps around it are in docs/RELEASE.md.

Usage:
  tools/release.py VERSION [--version-code N] [--since REF] [--offline]
  tools/release.py --verify APK [--mapping FILE]

VERSION is MAJOR.MINOR.PATCH, or MAJOR.MINOR.PATCH-rcN for a release candidate. The version code follows from it (1.2.3-rc1 is 10200301,
1.2.3 is 10200399) unless --version-code says another.
The result is build/release/VERSION/ with the signed APK, SHA256SUMS, CHANGELOG.md (one line per commit since the
last vX.Y.Z or vX.Y.Z-rcN tag, or since REF) and mapping.txt.gz, which leads from the lines in a crash report back to the source. Nothing is written there unless every check passed, and a version that is already there
is not built again. The script makes no tag, pushes nothing and uploads nothing.

The key is never made, guessed or stored here. Say where it is in the environment:
  AUTOBAHN_KEYSTORE           path of the keystore
  AUTOBAHN_KEYSTORE_PASSWORD  its password
  AUTOBAHN_KEY_ALIAS          the key in it
  AUTOBAHN_KEY_PASSWORD       the key's password (the keystore's when left out)
or in keystore.properties in the root of the repository, which git ignores:
  storeFile=...  storePassword=...  keyAlias=...  keyPassword=...
What the environment says goes first. Passwords go to apksigner through its environment, never on a command line and
never to Gradle, and are not printed.

--verify checks an APK that exists, signed or not (tools/check.sh does it with the unsigned one):
  - no class of the developer tools, the car bench, the simulated head unit or the probe, nor code of one that R8 put
    into another class (its mapping.txt says so; --mapping, or the one of the last :app:assembleRelease)
  - not debuggable, not test-only, Autobahn's own application id
  - exactly the exported components of tools/release-exported.txt, each with the permission that guards it
  - the license of every library of the release build, and the text of each (app/src/main/assets/licenses/index.txt)
  - no keystore, key or certificate file inside
  - signed by one key that is not Android's debug key (an unsigned APK is said to be unsigned)

Exit status: 0 done, 1 a check failed, 2 the tool could not run.
"""

import argparse
import collections
import datetime
import gzip
import hashlib
import importlib.util
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APPLICATION_ID = "dev.quantumbagel.autobahn"
EXPORTED_LIST = os.path.join(ROOT, "tools", "release-exported.txt")
UNSIGNED = os.path.join(ROOT, "app/build/outputs/apk/release/app-release-unsigned.apk")
PROPERTIES = "keystore.properties"
LICENSES = "assets/licenses/"
# The Android Gradle Plugin writes what the release APK was built from here, with every :app:assembleRelease.
DEPENDENCIES = os.path.join(ROOT, "app/build/outputs/sdk-dependencies/release/sdkDependencies.txt")

MAPPING = os.path.join(ROOT, "app/build/outputs/mapping/release/mapping.txt")

# Packages that are only for development. test_release.py checks that every debug-only package is among them.
FORBIDDEN = tuple(
    "L" + APPLICATION_ID.replace(".", "/") + "/" + part + "/"
    for part in ("developer", "car/bench", "headunit", "link/testing", "probe", "vehicle/replay")
)
KEY_FILES = (".jks", ".keystore", ".p12", ".pfx", ".pem", ".key", ".pk8", ".p8", ".bks", ".der", ".crt", ".cer")


class ToolError(Exception):
    """The tool could not run (exit status 2), as opposed to a check that failed."""


def _sdk():
    """tools/api-level-check.py, which already knows how to find the Android SDK's tools."""
    path = os.path.join(ROOT, "tools", "api-level-check.py")
    # A cache file in tools/ would count as uncommitted at the next release.
    sys.dont_write_bytecode = True
    spec = importlib.util.spec_from_file_location("api_level_check", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def build_tool(name):
    path = _sdk().find_build_tool(name)
    if path is None:
        raise ToolError("%s not found: install the Android SDK build-tools or set ANDROID_HOME" % name)
    return path


def run(command, env=None, failure=None):
    done = subprocess.run(
        command, cwd=ROOT, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace"
    )
    if done.returncode != 0:
        # The command itself is not shown: only its name, in case an argument is private.
        raise ToolError("%s\n%s" % (failure or "%s failed" % os.path.basename(command[0]), done.stdout[-4000:]))
    return done.stdout


# --------------------------------------------------------------------------------------------------------------------
# Version

# The last number of a version code: a release comes after all its candidates.
FINAL = 99

Version = collections.namedtuple("Version", "major minor patch candidate")


def parse_version(text):
    match = re.fullmatch(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-rc([1-9]\d*))?", text)
    if not match:
        raise ToolError("a version is MAJOR.MINOR.PATCH or MAJOR.MINOR.PATCH-rcN, like 0.2.0 or 0.2.0-rc1: %s" % text)
    version = Version(*(int(part or FINAL) for part in match.groups()))
    if version.minor > 99 or version.patch > 999 or (match.group(4) and version.candidate >= FINAL):
        raise ToolError("minor goes up to 99, patch to 999 and rc to %d, or the version code would not grow: %s" % (FINAL - 1, text))
    return version


def version_code(version):
    """Grows whenever the version does. Android allows up to 2100000000."""
    return version.major * 10_000_000 + version.minor * 100_000 + version.patch * 100 + version.candidate


# --------------------------------------------------------------------------------------------------------------------
# The key

Signing = collections.namedtuple("Signing", "keystore keystore_password alias key_password")


def parse_properties(text):
    values = {}
    for line in text.splitlines():
        line = line.strip()
        if line and not line.startswith(("#", "!")) and "=" in line:
            key, _, value = line.partition("=")
            values[key.strip()] = value.strip()
    return values


def signing(environ, properties, root=ROOT):
    """Where the key is, from [environ] first and [properties] second. Names what is missing, never what is there."""
    names = (
        ("AUTOBAHN_KEYSTORE", "storeFile"),
        ("AUTOBAHN_KEYSTORE_PASSWORD", "storePassword"),
        ("AUTOBAHN_KEY_ALIAS", "keyAlias"),
        ("AUTOBAHN_KEY_PASSWORD", "keyPassword"),
    )
    values = [environ.get(env) or properties.get(prop) for env, prop in names]
    values[3] = values[3] or values[1]
    missing = ["%s (or %s in %s)" % (env, prop, PROPERTIES) for (env, prop), v in zip(names, values) if not v]
    if missing:
        raise ToolError("no signing key: set " + ", ".join(missing))
    keystore = os.path.join(root, os.path.expanduser(values[0]))
    if not os.path.isfile(keystore):
        raise ToolError("the keystore is not there: %s" % keystore)
    return Signing(keystore, *values[1:])


def ignored_by_git(path):
    return subprocess.run(["git", "check-ignore", "-q", path], cwd=ROOT).returncode == 0


def read_signing():
    path = os.path.join(ROOT, PROPERTIES)
    properties = {}
    if os.path.isfile(path):
        if not ignored_by_git(path):
            raise ToolError("%s holds passwords and git does not ignore it" % PROPERTIES)
        if os.stat(path).st_mode & 0o077:
            print("note: others on this computer can read %s (chmod 600)" % PROPERTIES)
        with open(path, encoding="utf-8") as f:
            properties = parse_properties(f.read())
    key = signing(os.environ, properties)
    inside = os.path.realpath(key.keystore).startswith(os.path.realpath(ROOT) + os.sep)
    if inside and not ignored_by_git(key.keystore):
        raise ToolError("the keystore is in the repository and git does not ignore it")
    return key


def sign(unsigned, signed, key):
    with tempfile.TemporaryDirectory() as work:
        aligned = os.path.join(work, "aligned.apk")
        run([build_tool("zipalign"), "-f", "-P", "16", "4", unsigned, aligned])
        env = dict(os.environ, AUTOBAHN_SIGN_STORE=key.keystore_password, AUTOBAHN_SIGN_KEY=key.key_password)
        run(
            [
                build_tool("apksigner"), "sign", "--ks", key.keystore, "--ks-key-alias", key.alias,
                "--ks-pass", "env:AUTOBAHN_SIGN_STORE", "--key-pass", "env:AUTOBAHN_SIGN_KEY",
                "--in", aligned, "--out", signed,
            ],
            env=env, failure="signing failed (is the alias or a password wrong?)",
        )


# --------------------------------------------------------------------------------------------------------------------
# Checks


def dex_classes(data):
    """The descriptors (Lpackage/Name;) of the classes a DEX file defines."""
    if data[:4] != b"dex\n":
        raise ToolError("not a DEX file")
    strings, types, classes = (struct.unpack_from("<II", data, at) for at in (0x38, 0x40, 0x60))
    for i in range(classes[0]):
        type_index = struct.unpack_from("<I", data, classes[1] + 32 * i)[0]
        string_index = struct.unpack_from("<I", data, types[1] + 4 * type_index)[0]
        at = struct.unpack_from("<I", data, strings[1] + 4 * string_index)[0]
        while data[at] & 0x80:  # the length, which the text's own end makes unnecessary
            at += 1
        at += 1
        yield data[at : data.index(b"\0", at)].decode("utf-8", "replace")


def forbidden_classes(classes):
    return sorted(c for c in classes if c.startswith(FORBIDDEN))


def forbidden_code(lines):
    """Where R8's mapping says that code of a development class went, as its lines: a class, or a method in another one."""
    inside = tuple(p[1:].replace("/", ".") for p in FORBIDDEN)
    found = []
    for line in lines:
        # "source name -> name in the APK:" for a class, "1:3:type source.Class.method(types):7 -> name" for a method of
        # another one. The types are names too, but no code.
        name = line.partition("(")[0].split(" ")[-1] if line.startswith(" ") else line
        if name.startswith(inside) and not line.rstrip().endswith("R8$$REMOVED$$CLASS$$0:"):
            found.append(line.strip())
    return found


Manifest = collections.namedtuple("Manifest", "package code name debuggable test_only exported")
_ELEMENT = re.compile(r"^( *)E: ([\w-]+)")
_ATTRIBUTE = re.compile(r"^ *A: (?:http://schemas\.android\.com/apk/res/android:)?(\w+)(?:\(0x[0-9a-f]+\))?=(.*)$")
_COMPONENTS = ("activity", "activity-alias", "service", "receiver", "provider")


def parse_manifest(tree):
    """What `aapt2 dump xmltree` says: exported components as {name: guarding permission or "-"}."""
    elements = []
    for line in tree.splitlines():
        element = _ELEMENT.match(line)
        if element:
            elements.append((element.group(2), {}))
            continue
        attribute = _ATTRIBUTE.match(line)
        if attribute and elements:
            value = attribute.group(2)
            quoted = re.match(r'"(.*?)"', value)
            elements[-1][1][attribute.group(1)] = quoted.group(1) if quoted else value.split(" ")[0]
    first = {}
    for tag, attributes in elements:
        first.setdefault(tag, attributes)
    if "manifest" not in first or "application" not in first:
        raise ToolError("the manifest could not be read")
    exported = {
        a.get("name", "?"): a.get("permission") or a.get("readPermission") or "-"
        for tag, a in elements if tag in _COMPONENTS and a.get("exported") == "true"
    }
    top, app = first["manifest"], first["application"]
    return Manifest(
        top.get("package"), top.get("versionCode"), top.get("versionName"),
        app.get("debuggable") == "true", app.get("testOnly") == "true", exported,
    )


def parse_exported(text):
    expected = {}
    for line in text.splitlines():
        line = line.partition("#")[0].split()
        if line:
            expected[line[0]] = line[1] if len(line) > 1 else "-"
    return expected


def manifest_problems(m, expected, version=None, code=None):
    problems = []
    if m.package != APPLICATION_ID:
        problems.append("the application id is %s" % m.package)
    if m.debuggable:
        problems.append("it is debuggable")
    if m.test_only:
        problems.append("it is test-only")
    if version is not None and (m.name, m.code) != (version, str(code)):
        problems.append("it says version %s (%s), not %s (%s)" % (m.name, m.code, version, code))
    for name in sorted(set(m.exported) | set(expected)):
        if name not in expected:
            problems.append("exported and not in release-exported.txt: %s, permission %s" % (name, m.exported[name]))
        elif name not in m.exported:
            problems.append("in release-exported.txt and not exported: %s" % name)
        elif m.exported[name] != expected[name]:
            problems.append("%s is guarded by %s, not %s" % (name, m.exported[name], expected[name]))
    return problems


def shipped_libraries(report):
    """group:name of every library with a file in it, from the plugin's report. One that is not from Maven has no name."""
    found = set()
    for library in re.split(r"^library \{", report, flags=re.M)[1:]:
        maven = re.search(r'groupId: "([^"]+)"\s+artifactId: "([^"]+)"', library)
        if maven is None or "digests {" in library:
            found.add(":".join(maven.groups()) if maven else "a file that is not from Maven")
    return found


def license_problems(files, shipped, gpl):
    """[files]: what the APK has under assets/licenses, as {name: bytes}. [gpl]: the repository's own LICENSE."""
    lines = files.get("index.txt", b"").decode("utf-8").splitlines()
    listed = {line[len("library "):] for line in lines if line.startswith("library ")}
    texts = {line[len("text "):] for line in lines if line.startswith("text ")}
    problems = ["no license in licenses/index.txt for %s" % name for name in sorted(shipped - listed)]
    problems += ["in licenses/index.txt and not in the APK: %s" % name for name in sorted(listed - shipped)]
    problems += ["a license text is missing: %s" % name for name in sorted(texts) if not files.get(name, b"").strip()]
    if files.get("GPL-3.0.txt") != gpl:
        problems.append("licenses/GPL-3.0.txt is not the repository's LICENSE")
    return problems


def certificate(output):
    """(the certificate's SHA-256, problems) from `apksigner verify --print-certs`."""
    digests = set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", output))
    problems = []
    if len(digests) != 1:
        problems.append("it has %d signing certificates" % len(digests))
    if re.search(r"certificate DN:.*CN=Android Debug", output):
        problems.append("it is signed with Android's debug key")
    return (min(digests) if digests else None), problems


def verify(apk, version=None, code=None, must_be_signed=False, mapping=MAPPING):
    """(what was found out, problems)"""
    if not os.path.isfile(apk):
        raise ToolError("no such APK: %s" % apk)
    facts, problems = [], []
    count = 0
    runs = set()
    with zipfile.ZipFile(apk) as z:
        for name in z.namelist():
            if re.fullmatch(r"classes\d*\.dex", name):
                data = z.read(name)
                runs.add(_sdk().r8_marker(data))
                classes = list(dex_classes(data))
                count += len(classes)
                found = forbidden_classes(classes)
                if found:
                    problems.append("%s has %d development classes, such as %s" % (name, len(found), found[0]))
            if name.lower().endswith(KEY_FILES):
                problems.append("it contains a key or certificate file: %s" % name)
        licenses = {n[len(LICENSES):]: z.read(n) for n in z.namelist() if n.startswith(LICENSES)}
    if count == 0:
        problems.append("it has no classes")
    facts.append("%d classes" % count)
    runs.discard(None)
    if runs:
        if not os.path.isfile(mapping):
            raise ToolError("R8 shrank this APK: say with --mapping where its mapping.txt is")
        with open(mapping, encoding="utf-8") as f:
            head = [next(f, "") for _ in range(20)]
            if runs != {line.split()[-1] for line in head if line.startswith("# pg_map_id: ")}:
                raise ToolError("%s is not of the build that made this APK" % mapping)
            found = forbidden_code(f)
        if found:
            problems.append("it has code of development classes in %d places, such as %s" % (len(found), found[0]))
        facts.append("shrunk by R8, with its mapping")

    if not os.path.isfile(DEPENDENCIES):
        raise ToolError("no list of what is in the APK: build it with ./gradlew :app:assembleRelease")
    with open(DEPENDENCIES, encoding="utf-8") as f, open(os.path.join(ROOT, "LICENSE"), "rb") as gpl:
        shipped = shipped_libraries(f.read())
        problems += license_problems(licenses, shipped, gpl.read())
    facts.append("%d libraries" % len(shipped))

    m = parse_manifest(run([build_tool("aapt2"), "dump", "xmltree", "--file", "AndroidManifest.xml", apk]))
    facts.append("version %s (%s), %d exported components" % (m.name, m.code, len(m.exported)))
    with open(EXPORTED_LIST, encoding="utf-8") as f:
        problems += manifest_problems(m, parse_exported(f.read()), version, code)

    checked = subprocess.run(
        [build_tool("apksigner"), "verify", "--print-certs", apk],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace",
    )
    if checked.returncode == 0:
        digest, signature = certificate(checked.stdout)
        problems += signature
        facts.append("signed, certificate SHA-256 %s" % digest)
    elif must_be_signed or "Missing META-INF/MANIFEST.MF" not in checked.stdout:
        problems.append("its signature does not verify: %s" % checked.stdout.strip()[:300])
    else:
        facts.append("not signed")
    return facts, problems


# --------------------------------------------------------------------------------------------------------------------
# What changed


def last_release(tags):
    """The newest vX.Y.Z or vX.Y.Z-rcN of [tags], or None."""
    versions = []
    for tag in tags:
        try:
            versions.append((parse_version(tag[1:]), tag))
        except ToolError:
            continue
    return max(versions)[1] if versions else None


def changelog(version, code, commit, date, since, subjects):
    lines = ["# Autobahn %s" % version, "", "%s, version code %d, commit %s." % (date, code, commit), ""]
    lines += ["Since %s:" % since if since else "The first release:", ""]
    lines += ["- %s" % s for s in subjects] or ["- Nothing changed."]
    return "\n".join(lines) + "\n"


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


# --------------------------------------------------------------------------------------------------------------------


def report(facts, problems):
    for fact in facts:
        print("  " + fact)
    for problem in problems:
        print("FAILED: " + problem)
    return 1 if problems else 0


def release(args):
    version = parse_version(args.version)
    code = args.version_code or version_code(version)
    if not 1 <= code <= 2_100_000_000:
        raise ToolError("a version code is from 1 to 2100000000")
    out = os.path.join(ROOT, "build", "release", args.version)
    if os.path.exists(out):
        raise ToolError("%s is there already: a version is built once" % os.path.relpath(out, ROOT))
    if run(["git", "status", "--porcelain"]).strip():
        raise ToolError("there are uncommitted changes: a release is built from a commit")
    commit = run(["git", "rev-parse", "HEAD"]).strip()
    last = last_release(run(["git", "tag", "--merged", "HEAD", "--list", "v*"]).split())
    if last and parse_version(last[1:]) >= version:
        raise ToolError("%s was released already: %s is not newer" % (last, args.version))
    since = args.since or last
    log = run(["git", "log", "--no-merges", "--format=%s"] + (["%s..HEAD" % since] if since else []))
    # Before the long part, so that a missing key or a wrong path is known at once.
    key = read_signing()

    print("building %s (%d) from %s" % (args.version, code, commit[:12]))
    if os.path.exists(UNSIGNED):
        os.remove(UNSIGNED)
    gradle = [os.path.join(ROOT, "gradlew"), ":app:assembleRelease"] + (["--offline"] if args.offline else [])
    run(gradle + ["-Pautobahn.versionName=" + args.version, "-Pautobahn.versionCode=%d" % code], failure="the build failed")

    os.makedirs(os.path.dirname(out), exist_ok=True)
    with tempfile.TemporaryDirectory(dir=os.path.dirname(out)) as work:
        name = "autobahn-%s.apk" % args.version
        apk = os.path.join(work, name)
        sign(UNSIGNED, apk, key)
        status = report(*verify(apk, args.version, code, must_be_signed=True))
        if status:
            print("nothing was written")
            return status
        finished = os.path.join(work, "finished")
        os.mkdir(finished)
        shutil.move(apk, finished)
        with open(MAPPING, "rb") as f, gzip.open(os.path.join(finished, "mapping.txt.gz"), "wb") as z:
            shutil.copyfileobj(f, z)
        with open(os.path.join(finished, "SHA256SUMS"), "w", encoding="utf-8") as f:
            f.write("%s  %s\n" % (sha256(os.path.join(finished, name)), name))
        date = datetime.date.today().isoformat()
        with open(os.path.join(finished, "CHANGELOG.md"), "w", encoding="utf-8") as f:
            f.write(changelog(args.version, code, commit, date, since, log.splitlines()))
        os.rename(finished, out)
    print("ready: %s" % os.path.relpath(out, ROOT))
    print("read CHANGELOG.md, install the APK on a phone, then: git tag v%s %s" % (args.version, commit[:12]))
    return 0


def main(argv):
    parser = argparse.ArgumentParser(description="Build, sign and check a release of Autobahn (docs/RELEASE.md).")
    parser.add_argument("version", nargs="?", help="MAJOR.MINOR.PATCH or MAJOR.MINOR.PATCH-rcN")
    parser.add_argument("--version-code", type=int, help="instead of the one that follows from the version")
    parser.add_argument("--since", help="the changelog starts after this commit or tag")
    parser.add_argument("--offline", action="store_true", help="build from the local Gradle cache")
    parser.add_argument("--verify", metavar="APK", help="only check this APK")
    parser.add_argument("--mapping", metavar="FILE", default=MAPPING, help="with --verify: R8's mapping.txt of that APK")
    args = parser.parse_args(argv)
    try:
        if args.verify:
            print(args.verify)
            return report(*verify(args.verify, mapping=args.mapping))
        if not args.version:
            parser.error("say which version, or --verify APK")
        return release(args)
    except ToolError as e:
        print("release: %s" % e, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
