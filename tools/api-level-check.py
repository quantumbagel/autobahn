#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Fail if production code in an APK references a platform API newer than minSdk.

Why this exists: Android lint's NewApi only inspects Android modules. The plain Kotlin/JVM modules (:core :vehicle
:link :assistant :headunit-sim) are never checked, yet their classes ship in the APK and call whatever JDK API their
author's desktop JVM offered. This tool checks the compiled DEX instead, after D8 desugaring and backporting, so a
call D8 rewrote is no longer a platform reference and is not reported.

Usage:
  api-level-check.py [APK ...] [--mapping FILE] [--min-sdk N] [--allowlist FILE] [--include-libraries] [--show-refs REGEX]
  api-level-check.py --self-test

Defaults: APK = app/build/outputs/apk/debug/app-debug.apk and app/build/outputs/apk/release/app-release-unsigned.apk;
minSdk = the APK manifest's minSdkVersion (aapt2 dump badging), else 33.

What is read: every method, field and class reference to a platform package (java.* javax.* android.* dalvik.*
org.json.* org.xml.* org.w3c.* sun.* jdk.* ...) of every classes*.dex, with the referencing class and method, from
`dexdump -d` (including exception handlers' catch types); the superclass and interfaces of every class; and, for a
call through an APK class that extends a
platform class (MainActivity.getWindow()), the platform member it resolves to. Introduction levels come from the SDK's
api-versions.xml (since="36.1" is level 36, minor 1; members without since take the class's; inherited members are
found by walking extends/implements, taking the lowest level of any path).

Findings (one line each: LEVEL class#method -> member (since N, minSdk M) [apk, dex]):
  NEWER_API     the member or class was added after minSdk
  NOT_IN_SDK    the class or member is not in api-versions.xml (hidden, unsupported, or JDK only)
  DESKTOP_ONLY  a java.*/javax.*/sun.*/jdk.* class that Android does not have (java.awt, javax.swing, ProcessHandle...)
  REMOVED       api-versions.xml says the member or class was removed from the SDK
Call sites in third-party library namespaces (androidx.*, kotlin.*, ...) manage their own compatibility and are only
counted; --include-libraries lists them. A call site can be listed in tools/api-level-allowlist.txt, one entry per line:
  <calling class>#<calling method> -> <referenced member>  # reason (where the SDK_INT guard is)
`*` and `?` match in any part. The tool does not prove guards: add an entry only after reading the guard in the source.
An entry that matches nothing is an error, so the list cannot rot.

An APK that R8 shrank is read with its mapping.txt (the default one of the release build, or --mapping), which has to be the
one of that build: R8 moves code into other methods and puts calls to newer API into classes of its own
(...$$ExternalSyntheticApiModelOutline0). Every finding is said of the method in the source that the call comes from, so the
same allowlist holds for both APKs.

Not seen by a DEX scan: reflection (Class.forName, getMethod, ...), hidden API reached by string name, types that only
appear in method signatures, and runtime behavior. Exit status: 0 clean, 1 findings or stale allowlist entries, 2 the
tool could not run.
"""

import argparse
import collections
import io
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_APKS = (
    "app/build/outputs/apk/debug/app-debug.apk",
    "app/build/outputs/apk/release/app-release-unsigned.apk",
)
DEFAULT_MAPPING = os.path.join(ROOT, "app/build/outputs/mapping/release/mapping.txt")
DEFAULT_ALLOWLIST = os.path.join(ROOT, "tools", "api-level-allowlist.txt")
DEFAULT_MIN_SDK = 33

# A reference whose owner starts with one of these (and is not defined in the APK itself) is a platform reference.
PLATFORM_PREFIXES = (
    b"Ljava/",
    b"Ljavax/",
    b"Landroid/",
    b"Ldalvik/",
    b"Lorg/json/",
    b"Lorg/xml/",
    b"Lorg/w3c/",
    b"Lorg/xmlpull/",
    b"Lorg/apache/http/",
    b"Lorg/apache/harmony/",
    b"Lorg/ietf/",
    b"Lsun/",
    b"Ljdk/",
    b"Lcom/sun/",
    b"Lcom/android/",
    b"Llibcore/",
    b"Lorg/conscrypt/",
    b"Lorg/bouncycastle/",
    b"Lorg/openjsse/",
)
# Classes in these packages exist on a desktop JVM but not on Android: if absent from api-versions.xml, say so.
JDK_ONLY_PREFIXES = ("java/", "javax/", "sun/", "jdk/", "com/sun/")
# Present at runtime on ART as non-SDK interfaces, so not "desktop only", but still not in the SDK.
NON_SDK_PRESENT = ("sun/misc/Unsafe",)
# Call sites in these namespaces manage their own compatibility. Unknown namespaces are NOT here: they are reported.
LIBRARY_PREFIXES = (
    "androidx.",
    "android.support.",
    "kotlin.",
    "kotlinx.",
    "com.google.",
    "org.jetbrains.",
    "org.intellij.",
    "com.squareup.",
    "org.checkerframework.",
    "_COROUTINE.",
    "j$.",
    "dagger.",
    "org.slf4j.",
    "com.android.tools.r8.",  # D8's own desugaring support classes
    # The same classes in a debug APK from minSdk 33 on, where D8 leaves them their names. Android always uses its own.
    "java.lang.invoke.VarHandle",
    "java.lang.invoke.MethodHandles$Lookup",
)


LEVELS = ("NEWER_API", "NOT_IN_SDK", "DESKTOP_ONLY", "REMOVED")


class ToolError(Exception):
    """The tool could not run (exit status 2), as opposed to a finding."""


# --------------------------------------------------------------------------------------------------------------------
# API levels and api-versions.xml

ZERO = (0, 0)


def parse_level(text):
    """'29' -> (29, 0); '36.1' -> (36, 1); '37.0' -> (37, 0)."""
    major, _, minor = text.strip().partition(".")
    return (int(major), int(minor or 0))


def fmt_level(level):
    return str(level[0]) if level[1] == 0 else "%d.%d" % level


def _min_opt(a, b):
    if a is None:
        return b
    if b is None:
        return a
    return min(a, b)


class ClassInfo:
    __slots__ = ("since", "removed", "supers", "methods", "fields")

    def __init__(self, since, removed):
        self.since = since
        self.removed = removed
        self.supers = []  # (class name, since of the edge or None, removed of the edge or None)
        self.methods = {}  # "name(args)ret" -> (since or None, removed or None)
        self.fields = {}  # "name" -> (since or None, removed or None)


class Hit:
    """A member found by walking the hierarchy: level needed, level removed (or None), and the declaring class."""

    __slots__ = ("since", "removed", "declaring")

    def __init__(self, since, removed, declaring):
        self.since = since
        self.removed = removed
        self.declaring = declaring


class ApiDb:
    def __init__(self):
        self.classes = {}
        self._memo = {}

    @classmethod
    def load(cls, source):
        db = cls()
        current = None
        for event, el in ET.iterparse(source, events=("start", "end")):
            tag = el.tag
            if event == "start":
                if tag == "class":
                    removed = el.get("removed")
                    current = ClassInfo(
                        parse_level(el.get("since", "1")),
                        parse_level(removed) if removed else None,
                    )
                    db.classes[el.get("name")] = current
                elif current is None:
                    continue
                elif tag == "method" or tag == "field":
                    since = el.get("since")
                    removed = el.get("removed")
                    entry = (
                        parse_level(since) if since else None,
                        parse_level(removed) if removed else None,
                    )
                    (current.methods if tag == "method" else current.fields)[
                        el.get("name")
                    ] = entry
                elif tag == "extends" or tag == "implements":
                    since = el.get("since")
                    removed = el.get("removed")
                    current.supers.append(
                        (
                            el.get("name"),
                            parse_level(since) if since else None,
                            parse_level(removed) if removed else None,
                        )
                    )
            elif tag == "class":
                el.clear()
                current = None
        return db

    def find_member(self, owner, kind, key):
        """Lowest-level member reachable from `owner` ('m' method key "name(args)ret" or 'f' field name), or None."""
        memo_key = (owner, kind, key)
        if memo_key in self._memo:
            return self._memo[memo_key]
        info = self.classes.get(owner)
        result = None
        if info is not None:
            # A declaration marked removed (Bundle.getInt, removed at 21 when it moved up to BaseBundle) does not
            # make the member unavailable if another path still provides it; it only counts when nothing else does.
            cands = []  # (since, removed or None, declaring class)
            entry = (info.methods if kind == "m" else info.fields).get(key)
            if entry is not None:
                cands.append(
                    (
                        max(info.since, entry[0] or info.since),
                        _min_opt(info.removed, entry[1]),
                        owner,
                    )
                )
            if entry is None or entry[1] is not None:
                supers = list(info.supers)
                if owner != "java/lang/Object" and not any(
                    s == "java/lang/Object" for s, _, _ in supers
                ):
                    supers.append(("java/lang/Object", None, None))
                for parent, edge, edge_removed in supers:
                    if edge_removed is not None:
                        continue
                    hit = self.find_member(parent, kind, key)
                    if hit is not None:
                        cands.append(
                            (
                                max(hit.since, info.since, edge or ZERO),
                                _min_opt(hit.removed, info.removed),
                                hit.declaring,
                            )
                        )
            if cands:
                live = [c for c in cands if c[1] is None]
                best = min(live or cands)
                result = Hit(best[0], best[1], best[2])
        self._memo[memo_key] = result
        return result


def find_api_versions(explicit=None):
    if explicit:
        if not os.path.isfile(explicit):
            raise ToolError("api-versions.xml not found: %s" % explicit)
        return explicit
    sdk = sdk_roots()
    candidates = []
    for root in sdk:
        platforms = os.path.join(root, "platforms")
        if os.path.isdir(platforms):
            for name in sorted(os.listdir(platforms), key=_version_key, reverse=True):
                candidates.append(
                    os.path.join(platforms, name, "data", "api-versions.xml")
                )
        candidates.append(
            os.path.join(root, "platform-tools", "api", "api-versions.xml")
        )
    for path in candidates:
        if os.path.isfile(path):
            return path
    raise ToolError(
        "api-versions.xml not found under $ANDROID_HOME/platforms/*/data or platform-tools/api (looked in: %s)"
        % ", ".join(sdk or ["no SDK root: set ANDROID_HOME"])
    )


def sdk_roots():
    roots = []
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        value = os.environ.get(var)
        if value and os.path.isdir(value) and value not in roots:
            roots.append(value)
    for guess in ("~/Library/Android/sdk", "~/Android/Sdk"):
        path = os.path.expanduser(guess)
        if os.path.isdir(path) and path not in roots:
            roots.append(path)
    return roots


def _version_key(name):
    return [int(p) if p.isdigit() else 0 for p in re.split(r"[.\-]", name)]


def find_build_tool(name, explicit=None):
    if explicit:
        if not os.path.isfile(explicit):
            raise ToolError("%s not found: %s" % (name, explicit))
        return explicit
    for root in sdk_roots():
        tools = os.path.join(root, "build-tools")
        if os.path.isdir(tools):
            for version in sorted(os.listdir(tools), key=_version_key, reverse=True):
                path = os.path.join(tools, version, name)
                if os.path.isfile(path):
                    return path
    found = shutil.which(name)
    if found:
        return found
    return None


# --------------------------------------------------------------------------------------------------------------------
# dexdump text


def run_dexdump(dexdump, path, code):
    """Yield the output lines (bytes) of `dexdump [-d] path`. Raises ToolError if dexdump fails."""
    command = [dexdump] + (["-d"] if code else []) + [path]
    with tempfile.TemporaryFile() as err:
        proc = subprocess.Popen(
            command, stdout=subprocess.PIPE, stderr=err, bufsize=1 << 20
        )
        try:
            for line in proc.stdout:
                yield line
        finally:
            proc.stdout.close()
            status = proc.wait()
        if status != 0:
            err.seek(0)
            raise ToolError(
                "%s failed (%d) on %s: %s"
                % (dexdump, status, path, err.read().decode("utf-8", "replace")[:300])
            )


def _quoted(line):
    return line[line.index(b"'") + 1 : line.rindex(b"'")]


class Hierarchy:
    """What the APK defines: classes, their supers, and what each declares (to tell a call to an override from one
    that resolves to a platform class)."""

    def __init__(self):
        self.supers = {}  # b'Lx;' -> (b'Ly;', (b'Lz;', ...))
        self.dex_of = {}  # b'Lx;' -> dex file name
        # Synthetic classes D8 generated in a platform package (android.crypto.hpke.* stubs): not the app's own code, and a
        # reference to one must still be judged against the SDK, so they are kept out of `supers`.
        self.stubs = set()
        self.declared = {}  # b'Lx;' -> frozenset of b'm' + b'name:proto' / b'f' + b'name:type'
        self.dex_versions = set()
        self.inherits_platform = set()

    def finish(self):
        """Compute which APK classes have a platform class somewhere above them."""
        memo = {}

        def reaches_platform(desc, depth=0):
            if desc in memo:
                return memo[desc]
            memo[desc] = False  # cycle guard
            result = False
            info = self.supers.get(desc)
            if info is not None and depth < 64:
                for parent in (info[0],) + info[1]:
                    if parent is None:
                        continue
                    if parent in self.supers:
                        if reaches_platform(parent, depth + 1):
                            result = True
                            break
                    elif (
                        parent.startswith(PLATFORM_PREFIXES)
                        and parent != b"Ljava/lang/Object;"
                    ):
                        result = True
                        break
            memo[desc] = result
            return result

        self.inherits_platform = {d for d in self.supers if reaches_platform(d)}


def collect_hierarchy(lines, hier, dex=""):
    """Phase A over the plain `dexdump` output (no -d needed)."""
    cur = None
    section = None
    sup = None
    ifaces = []
    decl = set()
    name = None
    synthetic = False

    def flush():
        if cur is None:
            return
        if synthetic and cur.startswith(PLATFORM_PREFIXES):
            hier.stubs.add(cur)
            return
        hier.supers[cur] = (sup, tuple(ifaces))
        hier.declared[cur] = frozenset(decl)
        hier.dex_of[cur] = dex

    for line in lines:
        if line[0:1] != b" ":
            if line.startswith(b"Class #"):
                flush()
                cur = None
                section = None
                sup = None
                ifaces = []
                decl = set()
                synthetic = False
            elif line.startswith(b"Opened '"):
                marker = b"DEX version '"
                at = line.find(marker)
                if at >= 0:
                    hier.dex_versions.add(
                        line[at + len(marker) : line.rindex(b"'")].decode(
                            "ascii", "replace"
                        )
                    )
            continue
        if line[2:3] != b" ":
            if line.startswith(b"  Class descriptor"):
                cur = _quoted(line)
            elif line.startswith(b"  Access flags"):
                synthetic = b"SYNTHETIC" in line
            elif line.startswith(b"  Superclass"):
                sup = _quoted(line)
            elif line.startswith(b"  Interfaces"):
                section = "ifaces"
            elif line.startswith((b"  Static fields", b"  Instance fields")):
                section = "fields"
            elif line.startswith((b"  Direct methods", b"  Virtual methods")):
                section = "methods"
            continue
        if line[4:5] == b"#":
            if section == "ifaces" and b"'" in line:
                ifaces.append(_quoted(line))
        elif line.startswith(b"      name "):
            name = _quoted(line)
        elif line.startswith(b"      type ") and name is not None:
            if section == "methods":
                decl.add(b"m" + name + b":" + _quoted(line))
            elif section == "fields":
                decl.add(b"f" + name + b":" + _quoted(line))
            name = None
    flush()


# --------------------------------------------------------------------------------------------------------------------
# Classification of one reference

Res = collections.namedtuple(
    "Res", "level display since via note show"
)  # level None: fine at this minSdk


class Classifier:
    def __init__(self, db, hier, min_level, show_rx=None):
        self.db = db
        self.hier = hier
        self.min_level = min_level
        self.show_rx = show_rx
        self.memo = {"m": {}, "f": {}, "t": {}}

    def classify(self, kind, ref):
        """ref: bytes. For 'm'/'f' `Lowner;.name:proto-or-type`; for 't' a (possibly array) type descriptor."""
        memo = self.memo[kind]
        res = memo.get(ref)
        if res is None:
            res = memo[ref] = self._classify(kind, ref)
        return res

    def _classify(self, kind, ref):
        text = ref.decode("utf-8", "replace")
        owner_desc = text[: text.index(";") + 1]
        owner = owner_desc[1:-1]
        dotted = owner.replace("/", ".")
        if kind == "t":
            key = ""
            display = dotted
        else:
            name, _, proto = text[len(owner_desc) + 1 :].partition(":")
            key = name + proto if kind == "m" else name
            display = dotted + "." + key
        show = bool(self.show_rx and self.show_rx.search(display))
        if kind == "t":
            if owner_desc.encode("utf-8") in self.hier.supers:
                return Res(None, display, None, None, None, False)
            return self._platform(kind, owner, key, display, show)
        if owner_desc.encode("utf-8") in self.hier.supers:
            return self._app_owner(
                kind, ref, owner_desc.encode("utf-8"), name, proto, key, display, show
            )
        return self._platform(kind, owner, key, display, show)

    def _platform(self, kind, owner, key, display, show):
        db = self.db
        info = db.classes.get(owner)
        if info is None:
            if owner in NON_SDK_PRESENT:
                return Res(
                    "NOT_IN_SDK",
                    display,
                    None,
                    None,
                    "non-SDK class (present on ART, unsupported)",
                    show,
                )
            if owner.startswith(JDK_ONLY_PREFIXES):
                return Res(
                    "DESKTOP_ONLY",
                    display,
                    None,
                    None,
                    "class exists on a desktop JVM, not on Android",
                    show,
                )
            return Res(
                "NOT_IN_SDK",
                display,
                None,
                None,
                "class is not in api-versions.xml (hidden or unsupported)",
                show,
            )
        if kind == "t":
            since, removed, via = info.since, info.removed, None
        else:
            hit = db.find_member(owner, kind, key)
            if hit is None:
                return Res(
                    "NOT_IN_SDK",
                    display,
                    None,
                    None,
                    "member is not in api-versions.xml (hidden, unsupported or JDK only)",
                    show,
                )
            since, removed = max(hit.since, info.since), hit.removed
            via = hit.declaring.replace("/", ".") if hit.declaring != owner else None
        return self._by_level(since, removed, via, display, show)

    def _by_level(self, since, removed, via, display, show):
        if since > self.min_level:
            return Res("NEWER_API", display, since, via, None, show)
        if removed is not None:
            return Res(
                "REMOVED",
                display,
                since,
                via,
                "removed from the SDK at %s" % fmt_level(removed),
                show,
            )
        return Res(None, display, since, via, None, show)

    def _app_owner(self, kind, ref, owner_desc, name, proto, key, display, show):
        """A member referenced through an APK class: find what it resolves to above the APK classes."""
        member = (b"m" if kind == "m" else b"f") + ref[len(owner_desc) + 1 :]
        hit = self._walk(owner_desc, kind, member, key, 0)
        if hit is None or hit is _APP:
            return Res(None, display, None, None, None, False)
        declaring = hit.declaring.replace("/", ".")
        shown = bool(self.show_rx and self.show_rx.search(declaring + "." + key))
        return self._by_level(hit.since, hit.removed, declaring, display, shown)

    def _walk(self, desc, kind, member, key, depth):
        if desc in self.hier.supers:
            if member in self.hier.declared.get(desc, ()):
                return _APP
            if depth > 64:
                return None
            sup, ifaces = self.hier.supers[desc]
            best = None
            for parent in ((sup,) if sup else ()) + ifaces:
                got = self._walk(parent, kind, member, key, depth + 1)
                if got is _APP:
                    return _APP
                if got is not None and (best is None or got.since < best.since):
                    best = got
            return best
        if not desc.startswith(PLATFORM_PREFIXES):
            return None
        return self.db.find_member(desc[1:-1].decode("utf-8", "replace"), kind, key)


_APP = object()


# --------------------------------------------------------------------------------------------------------------------
# Phase B: references with their call sites


class DexScan:
    """Findings and counters of one dex file."""

    def __init__(self):
        self.sites = {}  # (caller class bytes, caller method bytes, kind, ref) -> Res
        self.places = {}  # the same key -> {line in the method, or None}; only with [lines]
        self.platform_sites = 0
        self.invoke_custom = 0
        self.method_handles = 0


def scan_code(lines, classifier, hier, scan, outlined=None, places=False):
    """Phase B over `dexdump -d` output: classify every method/field/type reference at its call site.

    [places]: also note the lines of each site, which an R8 mapping leads back from. [outlined]: what R8 moved into
    classes of its own, {(class, method:proto): {(kind, ref): Res}}; a call to one counts as what is in it."""
    inh = hier.inherits_platform
    platform = PLATFORM_PREFIXES
    classify = classifier.classify
    sites = scan.sites
    cur_class = b""
    cur_method = b""
    waiting = []  # (address, key) of this method, until its line table was read
    table = []  # (address, line)

    def found(key, res, address):
        sites[key] = res
        if places:
            waiting.append((address, key))

    def flush():
        for address, key in waiting:
            # Without a table R8 numbers the instructions themselves.
            line = address
            if table:
                before = [n for at, n in table if at <= address]
                line = before[-1] if before else table[0][1]
            scan.places.setdefault(key, set()).add(line)
        del waiting[:], table[:]

    for line in lines:
        if line[0:1] == b" ":
            if line.startswith(b"      name "):
                flush()
                cur_method = _quoted(line)
            elif places and line.startswith(b"        0x") and b" line=" in line:
                at, _, number = line.strip().partition(b" line=")
                table.append((int(at, 16), int(number)))
            elif line.startswith(b"  Class descriptor"):
                flush()
                cur_class = _quoted(line)
            elif line.startswith(b"          L") and b"; -> 0x" in line:
                # an exception handler's catch type, from the `catches` table
                ref = line[10 : line.index(b";") + 1]
                if ref.startswith(platform):
                    res = classify("t", ref)
                    scan.platform_sites += 1
                    if res.level is not None or res.show:
                        found((cur_class, cur_method, "t", ref), res, int(line[line.index(b"-> 0x") + 5 :], 16))
            continue
        at = line.rfind(b" // ")
        if at < 0:
            continue
        bar = line.find(b"|")
        if bar < 0 or line[bar + 5 : bar + 7] != b": ":
            continue
        tail = line[at + 4 :]
        if tail.startswith(b"method@"):
            kind = "m"
            if (
                b", proto@" in tail
            ):  # invoke-polymorphic: `{regs}, Lowner;.name:proto, (call-site proto)`
                head = line[bar + 7 : at]
                ref = head[head.find(b"}, ") + 3 : head.rfind(b", ")]
            else:
                head = line[bar + 7 : at]
                ref = head[head.rfind(b", ") + 2 :]
        elif tail.startswith(b"field@"):
            kind = "f"
            head = line[bar + 7 : at]
            ref = head[head.rfind(b", ") + 2 :]
        elif tail.startswith(b"type@"):
            kind = "t"
            head = line[bar + 7 : at]
            ref = head[head.rfind(b", ") + 2 :].lstrip(b"[")
        elif tail.startswith(b"call_site@"):
            scan.invoke_custom += 1
            continue
        elif tail.startswith(b"method_handle@"):
            scan.method_handles += 1
            continue
        else:
            continue
        if ref[0:1] != b"L":  # a primitive type, or an array owner (only clone())
            continue
        if not ref.startswith(platform):
            if kind == "t":
                continue
            owner = ref[: ref.find(b";") + 1]
            if outlined and kind == "m" and OUTLINE in owner:
                for (k, r), res in outlined.get((owner, ref[len(owner) + 1 :]), {}).items():
                    found((cur_class, cur_method, k, r), res, int(line[bar + 1 : bar + 5], 16))
                continue
            if owner not in inh:
                continue
        res = classify(kind, ref)
        scan.platform_sites += 1
        if res.level is not None or res.show:
            found((cur_class, cur_method, kind, ref), res, int(line[bar + 1 : bar + 5], 16))
    flush()


# --------------------------------------------------------------------------------------------------------------------
# What R8 did to an APK

OUTLINE = b"ExternalSyntheticApiModelOutline"
_MAPPED = re.compile(r"^    (?:(\d+):(\d+):)?\S+ (?:(\S+)\.)?([^\s.(]+)\(\S*\)(?::\d+)?(?::\d+)? -> (\S+)$")


def r8_marker(dex):
    """The mapping id of the R8 run that wrote this DEX, "" if it has none, or None when R8 was not there."""
    at = dex.find(b"~~R8{")
    if at < 0:
        return None
    found = re.search(rb'"pg-map-id":"([0-9a-f]+)"', dex[at : dex.index(b"}", at)])
    return found.group(1).decode() if found else ""


def scan_outlines(lines, classifier):
    """{(class, method:proto): {(kind, ref): Res}} of the classes R8 made for calls to newer API."""
    found = {}
    inside = False
    where = None
    block = []

    def flush():
        if where is not None and block:
            scan = DexScan()
            scan_code(block, classifier, Hierarchy(), scan)
            found[where] = {(k, r): res for (_c, _m, k, r), res in scan.sites.items()}

    cur = name = None
    for line in lines:
        if line.startswith(b"  Class descriptor"):
            flush()
            where, block = None, []
            cur = _quoted(line)
            inside = OUTLINE in cur
        elif inside:
            if line.startswith(b"      name "):
                flush()
                name, where, block = _quoted(line), None, []
            elif line.startswith(b"      type ") and name is not None:
                where, name = (cur, name + b":" + _quoted(line)), None
            elif where is not None:
                block.append(line)
    flush()
    return found


class Mapping:
    """The parts of an R8 mapping.txt that say where the code of [classes] (names as in the APK) came from."""

    def __init__(self, lines, classes):
        self.id = None
        self.names = {}  # name in the APK -> name in the source
        self.methods = {}  # (class, method) in the APK -> [(first line, last line, source class, source method)]
        original = residual = None
        for line in lines:
            if line[:1] == "#":
                if line.startswith("# pg_map_id: "):
                    self.id = line.split()[-1]
            elif line[:1] != " ":
                original, _, residual = line.rstrip()[:-1].partition(" -> ")
                if residual in classes:
                    self.names[residual] = original
                else:
                    residual = None
            elif residual is not None:
                m = _MAPPED.match(line.rstrip())
                if m:
                    first, last, owner, method, to = m.groups()
                    lines_of = (int(first), int(last)) if first else (0, 1 << 30)
                    self.methods.setdefault((residual, to), []).append(lines_of + (owner or original, method))

    def source(self, caller, method, line):
        """The (class, method) of the source that has the code at [line]: the innermost one, if R8 inlined it."""
        for first, last, owner, name in self.methods.get((caller, method), ()):
            if first <= line <= last:
                return owner, name
        return self.names.get(caller, caller), method


class Finding:
    __slots__ = (
        "level",
        "caller",
        "method",
        "member",
        "since",
        "via",
        "note",
        "apk",
        "dex",
        "library",
    )

    def __init__(self, res, caller, method, apk, dex, library):
        self.level = res.level
        self.caller = caller
        self.method = method
        self.member = res.display
        self.since = res.since
        self.via = res.via
        self.note = res.note
        self.apk = apk
        self.dex = dex
        self.library = library

    def line(self, min_level, level=None):
        parts = []
        if self.since is not None:
            parts.append("since %s" % fmt_level(self.since))
        parts.append("minSdk %s" % fmt_level(min_level))
        if self.via:
            parts.append("via %s" % self.via)
        if self.note:
            parts.append(self.note)
        return "%s %s#%s -> %s (%s) [%s, %s]" % (
            level or self.level,
            self.caller,
            self.method,
            self.member,
            ", ".join(parts),
            self.apk,
            self.dex,
        )


def dotted(desc):
    return desc[1:-1].decode("utf-8", "replace").replace("/", ".")


def is_library(caller, prefixes):
    return caller.startswith(prefixes)


# --------------------------------------------------------------------------------------------------------------------
# Allowlist


class AllowEntry:
    def __init__(self, number, caller, method, member, reason):
        self.number = number
        self.text = "%s#%s -> %s" % (caller, method, member)
        self.reason = reason
        self.parts = tuple(_glob(p) for p in (caller, method, member))
        self.used = 0

    def matches(self, caller, method, member):
        c, m, r = self.parts
        return bool(c.fullmatch(caller) and m.fullmatch(method) and r.fullmatch(member))


def _glob(pattern):
    return re.compile(
        "".join(
            ".*" if ch == "*" else "." if ch == "?" else re.escape(ch) for ch in pattern
        ),
        re.S,
    )


ENTRY_RE = re.compile(
    r"^(?P<cls>\S+?)#(?P<meth>\S+)\s+->\s+(?P<mem>\S+)\s+#\s*(?P<reason>\S.*)$"
)


def parse_allowlist(text, name="allowlist"):
    entries = []
    errors = []
    for number, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        m = ENTRY_RE.match(line)
        if not m:
            errors.append(
                "%s:%d: malformed entry (want `<class>#<method> -> <member>  # reason`): %s"
                % (name, number, line)
            )
            continue
        entries.append(
            AllowEntry(
                number,
                m.group("cls"),
                m.group("meth"),
                m.group("mem"),
                m.group("reason"),
            )
        )
    return entries, errors


# --------------------------------------------------------------------------------------------------------------------
# APK handling


def natural_dex_key(name):
    m = re.fullmatch(r"classes(\d*)\.dex", os.path.basename(name))
    return int(m.group(1) or 1) if m else 0


def read_min_sdk(apk, aapt2):
    """(minSdk, targetSdk-or-None, source). Falls back to 33 when the manifest cannot be read."""
    if aapt2:
        proc = subprocess.run(
            [aapt2, "dump", "badging", apk], capture_output=True, text=True
        )
        if proc.returncode == 0:
            return parse_badging(proc.stdout)
    return DEFAULT_MIN_SDK, None, "default (aapt2 unavailable or failed)"


def parse_badging(text):
    min_sdk = re.search(r"^minSdkVersion:'(\d+)'", text, re.M)
    target = re.search(r"^targetSdkVersion:'(\d+)'", text, re.M)
    sdk = re.search(r"^sdkVersion:'(\d+)'", text, re.M)
    chosen = min_sdk or sdk
    if chosen:
        return (
            int(chosen.group(1)),
            int(target.group(1)) if target else None,
            "manifest",
        )
    return (
        DEFAULT_MIN_SDK,
        int(target.group(1)) if target else None,
        "default (no minSdkVersion in manifest)",
    )


class ApkResult:
    def __init__(self, apk):
        self.apk = apk
        self.name = os.path.basename(apk)
        self.min_level = (DEFAULT_MIN_SDK, 0)
        self.min_source = ""
        self.target_sdk = None
        self.findings = []
        self.libraries = []
        self.allowlisted = []
        self.shown = []
        self.dex_names = []
        self.dex_versions = set()
        self.classes = 0
        self.platform_sites = 0
        self.distinct_refs = 0
        self.invoke_custom = 0
        self.method_handles = 0
        self.seconds = 0.0


def analyze_apk(
    apk, db, dexdump, aapt2, min_sdk, allowlist, library_prefixes, show_rx, verbose, mapping=None
):
    started = time.time()
    result = ApkResult(apk)
    sdk, result.target_sdk, result.min_source = read_min_sdk(apk, aapt2)
    if min_sdk is not None:
        sdk, result.min_source = min_sdk, "--min-sdk"
    result.min_level = (sdk, 0)
    with tempfile.TemporaryDirectory(prefix="api-level-check-") as tmp:
        try:
            with zipfile.ZipFile(apk) as z:
                names = sorted(
                    (n for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n)),
                    key=natural_dex_key,
                )
                if not names:
                    raise ToolError("%s contains no classes*.dex" % apk)
                for n in names:
                    z.extract(n, tmp)
        except zipfile.BadZipFile as e:
            raise ToolError("%s is not a zip/APK: %s" % (apk, e))
        result.dex_names = names
        hier = Hierarchy()
        for n in names:
            collect_hierarchy(
                run_dexdump(dexdump, os.path.join(tmp, n), False), hier, n
            )
        hier.finish()
        # Every DEX file names the run that wrote it, and a mapping of another run would lead to the wrong method.
        runs = set()
        for n in names:
            with open(os.path.join(tmp, n), "rb") as f:
                runs.add(r8_marker(f.read()))
        runs.discard(None)
        shrunk = bool(runs)
        if shrunk and not (mapping and os.path.isfile(mapping)):
            raise ToolError("%s was shrunk by R8: pass its mapping.txt with --mapping" % apk)
        result.classes = len(hier.supers)
        result.dex_versions = hier.dex_versions
        classifier = Classifier(db, hier, result.min_level, show_rx)
        raw = []  # (caller, method, Res, dex name)
        placed = []  # the same, with the caller's line, for an APK that R8 shrank
        outlined = {}
        if shrunk:
            for n in names:
                outlined.update(scan_outlines(run_dexdump(dexdump, os.path.join(tmp, n), True), classifier))
        for n in names:
            scan = DexScan()
            scan_code(
                run_dexdump(dexdump, os.path.join(tmp, n), True), classifier, hier, scan, outlined, shrunk
            )
            result.platform_sites += scan.platform_sites
            result.invoke_custom += scan.invoke_custom
            result.method_handles += scan.method_handles
            for key, res in scan.sites.items():
                caller, method = dotted(key[0]), key[1].decode("utf-8", "replace")
                if not shrunk:
                    raw.append((caller, method, res, n))
                elif OUTLINE not in key[0]:
                    placed += [(caller, method, line, res, n) for line in scan.places[key]]
            if verbose:
                print(
                    "  %s %s: %d platform call sites, %d reportable"
                    % (result.name, n, scan.platform_sites, len(scan.sites)),
                    file=sys.stderr,
                )
        # Superclass and interfaces of every class are references too.
        for desc, (sup, ifaces) in hier.supers.items():
            for parent in ((sup,) if sup else ()) + ifaces:
                if parent in hier.supers or not parent.startswith(PLATFORM_PREFIXES):
                    continue
                res = classifier.classify("t", parent)
                if res.level is not None or res.show:
                    raw.append((dotted(desc), "<class>", res, hier.dex_of.get(desc, "?")))
        if shrunk:
            with open(mapping, encoding="utf-8") as f:
                source = Mapping(f, {p[0] for p in placed} | {r[0] for r in raw})
            if runs != {source.id}:
                raise ToolError("%s is not the mapping of %s: build both again" % (mapping, apk))
            raw = [(source.names.get(c, c), m, res, n) for c, m, res, n in raw]
            raw += [source.source(c, m, line) + (res, n) for c, m, line, res, n in placed]
        result.distinct_refs = sum(len(m) for m in classifier.memo.values())
    seen = set()
    for caller, method, res, dex in raw:
        key = (caller, method, res.display)
        if key in seen:
            continue
        seen.add(key)
        # A platform method that R8 wrote out where it was called is R8's code, as D8's support classes are.
        library = is_library(caller, library_prefixes) or (shrunk and is_library(caller, ("java.", "javax.")))
        finding = Finding(res, caller, method, result.name, dex, library)
        if res.level is None:
            result.shown.append(finding)
        elif finding.library:
            result.libraries.append(finding)
        else:
            entry = next(
                (e for e in allowlist if e.matches(caller, method, res.display)), None
            )
            if entry is not None:
                entry.used += 1
                result.allowlisted.append((finding, entry))
            else:
                result.findings.append(finding)
    order = lambda f: (
        LEVELS.index(f.level) if f.level in LEVELS else 99,
        f.caller,
        f.method,
        f.member,
    )
    result.findings.sort(key=order)
    result.libraries.sort(key=order)
    result.shown.sort(key=lambda f: (f.member, f.caller, f.method))
    result.seconds = time.time() - started
    return result


# --------------------------------------------------------------------------------------------------------------------
# Command line


def report(results, allowlist, args, out):
    failed = False
    for r in results:
        print(
            "== %s: minSdk %s (%s), targetSdk %s, %d dex file(s) [%s], %d classes, %d platform call sites (%d distinct refs), %.1fs"
            % (
                r.name,
                fmt_level(r.min_level),
                r.min_source,
                r.target_sdk if r.target_sdk is not None else "?",
                len(r.dex_names),
                ", ".join(sorted(r.dex_versions)) or "?",
                r.classes,
                r.platform_sites,
                r.distinct_refs,
                r.seconds,
            ),
            file=out,
        )
        for f in r.findings:
            print(f.line(r.min_level), file=out)
        if args.include_libraries:
            for f in r.libraries:
                print(f.line(r.min_level, "LIB-" + f.level), file=out)
        if args.verbose:
            for f, entry in r.allowlisted:
                print(
                    "ALLOWED %s  # %s" % (f.line(r.min_level, f.level), entry.reason),
                    file=out,
                )
        for f in r.shown:
            print(
                "REF %s#%s -> %s (since %s) [%s]"
                % (
                    f.caller,
                    f.method,
                    f.member,
                    fmt_level(f.since) if f.since else "?",
                    f.apk,
                ),
                file=out,
            )
        if r.invoke_custom or r.method_handles:
            print(
                "note: %d invoke-custom and %d const-method-handle instructions remain in the DEX (D8 did not desugar them)"
                % (r.invoke_custom, r.method_handles),
                file=out,
            )
        libs = collections.Counter(f.level for f in r.libraries)
        counts = collections.Counter(f.level for f in r.findings)
        print(
            "   findings: %d%s; allowlisted: %d; third-party library call sites (counted only%s): %d%s"
            % (
                len(r.findings),
                "".join(", %d %s" % (n, k) for k, n in sorted(counts.items())),
                len(r.allowlisted),
                ", listed"
                if args.include_libraries
                else ", use --include-libraries to list",
                len(r.libraries),
                "".join(" (%d %s)" % (n, k) for k, n in sorted(libs.items())),
            ),
            file=out,
        )
        failed = failed or bool(r.findings)
    stale = [e for e in allowlist if e.used == 0]
    for e in stale:
        print(
            "STALE allowlist entry matches nothing (line %d): %s  # %s"
            % (e.number, e.text, e.reason),
            file=out,
        )
    total = sum(len(r.findings) for r in results)
    print(
        "api-level-check: %d finding(s) in %d APK(s), %d stale allowlist entr%s -> %s"
        % (
            total,
            len(results),
            len(stale),
            "y" if len(stale) == 1 else "ies",
            "FAIL" if failed or stale else "ok",
        ),
        file=out,
    )
    return 1 if failed or stale else 0


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Fail if an APK's DEX references a platform API newer than minSdk."
    )
    parser.add_argument(
        "apks",
        nargs="*",
        help="APKs to check (default: the debug and release APKs of :app)",
    )
    parser.add_argument(
        "--mapping",
        default=DEFAULT_MAPPING,
        help="R8's mapping.txt of an APK it shrank (default: the one of :app's release build)",
    )
    parser.add_argument(
        "--min-sdk",
        type=int,
        help="minSdk (default: from the APK manifest, else %d)" % DEFAULT_MIN_SDK,
    )
    parser.add_argument(
        "--allowlist",
        default=DEFAULT_ALLOWLIST,
        help="allowlist file (default: tools/api-level-allowlist.txt)",
    )
    parser.add_argument(
        "--api-versions",
        help="path to api-versions.xml (default: newest platform under $ANDROID_HOME)",
    )
    parser.add_argument(
        "--dexdump",
        help="path to dexdump (default: newest build-tools under $ANDROID_HOME)",
    )
    parser.add_argument(
        "--aapt2",
        help="path to aapt2 (default: newest build-tools under $ANDROID_HOME)",
    )
    parser.add_argument(
        "--include-libraries",
        action="store_true",
        help="list third-party library call sites too",
    )
    parser.add_argument(
        "--library-prefix",
        action="append",
        default=[],
        metavar="PREFIX",
        help="treat this class-name prefix (e.g. com.example.) as a library; repeatable",
    )
    parser.add_argument(
        "--show-refs",
        metavar="REGEX",
        help="also print every platform reference whose member matches (any level), for audits",
    )
    parser.add_argument(
        "--verbose",
        action="store_true",
        help="progress, and the allowlisted call sites",
    )
    parser.add_argument(
        "--self-test", action="store_true", help="run the built-in tests and exit"
    )
    args = parser.parse_args(argv)
    if args.self_test:
        return self_test()
    try:
        apks = args.apks or [os.path.join(ROOT, p) for p in DEFAULT_APKS]
        for apk in apks:
            if not os.path.isfile(apk):
                raise ToolError(
                    "APK not found: %s (assemble it first, or pass the path)" % apk
                )
        dexdump = find_build_tool("dexdump", args.dexdump)
        if not dexdump:
            raise ToolError(
                "dexdump not found under $ANDROID_HOME/build-tools or on PATH"
            )
        aapt2 = find_build_tool("aapt2", args.aapt2)
        allowlist = []
        if os.path.isfile(args.allowlist):
            with open(args.allowlist, encoding="utf-8") as f:
                allowlist, errors = parse_allowlist(
                    f.read(), os.path.relpath(args.allowlist)
                )
            if errors:
                raise ToolError("\n".join(errors))
        elif args.allowlist != DEFAULT_ALLOWLIST:
            raise ToolError("allowlist not found: %s" % args.allowlist)
        started = time.time()
        api_path = find_api_versions(args.api_versions)
        db = ApiDb.load(api_path)
        if args.verbose:
            print(
                "api-versions: %s (%d classes, %.1fs)"
                % (api_path, len(db.classes), time.time() - started),
                file=sys.stderr,
            )
        show_rx = re.compile(args.show_refs) if args.show_refs else None
        prefixes = LIBRARY_PREFIXES + tuple(args.library_prefix)
        results = [
            analyze_apk(
                os.path.abspath(a),
                db,
                dexdump,
                aapt2,
                args.min_sdk,
                allowlist,
                prefixes,
                show_rx,
                args.verbose,
                args.mapping,
            )
            for a in apks
        ]
    except ToolError as e:
        print("api-level-check: error: %s" % e, file=sys.stderr)
        return 2
    return report(results, allowlist, args, sys.stdout)


# --------------------------------------------------------------------------------------------------------------------
# Self-test: synthetic api-versions.xml and dexdump text, no build and no SDK needed

SYNTH_API = b"""<?xml version="1.0" encoding="utf-8"?>
<api version="4">
  <class name="java/lang/Object" since="1">
    <method name="&lt;init>()V"/>
    <method name="toString()Ljava/lang/String;"/>
  </class>
  <class name="java/lang/String" since="1">
    <extends name="java/lang/Object"/>
    <method name="isBlank()Z" since="33"/>
    <method name="length()I"/>
  </class>
  <class name="java/nio/file/Files" since="26">
    <extends name="java/lang/Object"/>
    <method name="readString(Ljava/nio/file/Path;)Ljava/lang/String;" since="36.1"/>
    <method name="exists(Ljava/nio/file/Path;[Ljava/nio/file/LinkOption;)Z"/>
  </class>
  <class name="android/app/Activity" since="1">
    <extends name="java/lang/Object"/>
    <method name="getWindow()Landroid/view/Window;"/>
    <method name="setTurnScreenOn(Z)V" since="27"/>
    <method name="getSplashScreen()Landroid/window/SplashScreen;" since="31"/>
  </class>
  <class name="android/os/Parent" since="1">
    <extends name="java/lang/Object"/>
    <method name="grow()V" since="31"/>
    <method name="old()V"/>
    <field name="LEVEL" since="30"/>
  </class>
  <class name="android/os/Child" since="1">
    <extends name="android/os/Parent"/>
  </class>
  <class name="android/os/Iface" since="1">
    <method name="both()V" since="35"/>
  </class>
  <class name="android/os/Impl" since="1">
    <extends name="java/lang/Object"/>
    <implements name="android/os/Iface"/>
    <method name="both()V"/>
  </class>
  <class name="android/os/Fresh" since="34">
    <extends name="java/lang/Object"/>
    <method name="x()V"/>
  </class>
  <class name="android/os/Gone" since="1" removed="30">
    <extends name="java/lang/Object"/>
  </class>
  <class name="android/os/Mixed" since="1">
    <extends name="java/lang/Object"/>
    <method name="shaky()V" removed="31"/>
  </class>
  <class name="android/util/Log" since="1">
    <extends name="java/lang/Object"/>
    <method name="i(Ljava/lang/String;)I"/>
  </class>
  <class name="java/lang/invoke/MethodHandle" since="26">
    <extends name="java/lang/Object"/>
    <method name="invoke([Ljava/lang/Object;)Ljava/lang/Object;"/>
  </class>
</api>
"""

SYNTH_PLAIN = b"""Processing 'x.dex'...
Opened 'x.dex', DEX version '039'
Class #0            -
  Class descriptor  : 'Ldev/app/Main;'
  Access flags      : 0x0011 (PUBLIC FINAL)
  Superclass        : 'Landroidx/activity/Base;'
  Interfaces        -
  Static fields     -
  Instance fields   -
  Direct methods    -
    #0              : (in Ldev/app/Main;)
      name          : '<init>'
      type          : '()V'
      access        : 0x10001 (PUBLIC CONSTRUCTOR)
  Virtual methods   -
    #0              : (in Ldev/app/Main;)
      name          : 'overridden'
      type          : '()V'
Class #1            -
  Class descriptor  : 'Landroidx/activity/Base;'
  Superclass        : 'Landroid/app/Activity;'
  Interfaces        -
    #0              : 'Landroid/os/Iface;'
  Static fields     -
  Instance fields   -
  Direct methods    -
  Virtual methods   -
Class #2            -
  Class descriptor  : 'Ldev/app/Plain;'
  Superclass        : 'Ljava/lang/Object;'
  Interfaces        -
  Static fields     -
    #0              : (in Ldev/app/Plain;)
      name          : 'VALUE'
      type          : 'Ljava/lang/String;'
      value         : "text // method@0001"
  Instance fields   -
  Direct methods    -
  Virtual methods   -
"""

SYNTH_CODE = b"""Processing 'x.dex'...
Class #0            -
  Class descriptor  : 'Ldev/app/Main;'
  Superclass        : 'Landroidx/activity/Base;'
  Virtual methods   -
    #0              : (in Ldev/app/Main;)
      name          : 'run'
      type          : '()V'
      code          -
      insns size    : 40 16-bit code units
1a0000: 7110 0100 0500                         |0020: invoke-static {v5}, Ljava/nio/file/Files;.readString:(Ljava/nio/file/Path;)Ljava/lang/String; // method@0001
1a0006: 6e10 0200 0500                         |0023: invoke-virtual {v5}, Ljava/lang/String;.isBlank:()Z // method@0002
1a000c: 6e10 0200 0500                         |0026: invoke-virtual {v5}, Ljava/lang/String;.length:()I // method@0003
1a0012: 6e10 0200 0300                         |0029: invoke-virtual {v3}, Ldev/app/Main;.getSplashScreen:()Landroid/window/SplashScreen; // method@0004
1a0018: 6e10 0200 0300                         |002c: invoke-virtual {v3}, Ldev/app/Main;.getWindow:()Landroid/view/Window; // method@0005
1a001e: 6e10 0200 0300                         |002f: invoke-virtual {v3}, Ldev/app/Main;.overridden:()V // method@0006
1a0024: 6e10 0200 0300                         |0032: invoke-virtual {v3}, Landroid/os/Child;.grow:()V // method@0007
1a002a: 6e10 0200 0300                         |0035: invoke-virtual {v3}, Landroid/os/Child;.old:()V // method@0008
1a0030: 6e10 0200 0300                         |0038: invoke-virtual {v3}, Landroid/os/Impl;.both:()V // method@0009
1a0036: 6e10 0200 0300                         |003b: invoke-virtual {v3}, Landroid/os/Iface;.both:()V // method@000a
1a003c: 5430 0300                              |003e: iget v0, v3, Landroid/os/Child;.LEVEL:I // field@0001
1a0040: 2200 0400                              |0040: new-instance v0, Landroid/os/Fresh; // type@0001
1a0044: 1f00 0400                              |0042: check-cast v0, [Landroid/os/Fresh; // type@0002
1a0048: 1c00 0500                              |0044: const-class v0, Ljava/awt/Color; // type@0003
1a004c: 6e10 0200 0300                         |0046: invoke-virtual {v3}, Ljava/lang/ProcessHandle;.pid:()J // method@000b
1a0050: 6e10 0200 0300                         |0048: invoke-virtual {v3}, Ljava/lang/String;.describeConstable:()Ljava/util/Optional; // method@000c
1a0054: 2200 0400                              |004a: new-instance v0, Landroid/os/Gone; // type@0004
1a0058: 6e10 0200 0300                         |004c: invoke-virtual {v3}, Landroid/os/Mixed;.shaky:()V // method@000d
1a005c: 6e10 0200 0300                         |004e: invoke-virtual {v3}, Lcom/android/internal/Hidden;.go:()V // method@000e
1a0060: 6e10 0200 0300                         |0050: invoke-virtual {v3}, Lsun/misc/Unsafe;.getInt:(J)I // method@000f
1a0064: 6e10 0200 0300                         |0052: invoke-virtual {v3}, [Ljava/lang/Object;.clone:()Ljava/lang/Object; // method@0010
1a0068: fa20 0100 0200 0300                    |0054: invoke-polymorphic {v0, v1}, Ljava/lang/invoke/MethodHandle;.invoke:([Ljava/lang/Object;)Ljava/lang/Object;, (I)V // method@0011, proto@0001
1a006c: 1a00 0100                              |0058: const-string v0, "see Ljava/awt/Color; // method@0001" // string@0001
1a0070: 7110 0100 0500                         |005a: invoke-static {v5}, Landroid/util/Log;.i:(Ljava/lang/String;)I // method@0012
      catches       : 1
        0x0000 - 0x005a
          Ljava/lang/IllegalCallerException; -> 0x005b
          <any> -> 0x005c
Class #1            -
  Class descriptor  : 'Landroidx/core/Lib;'
  Superclass        : 'Ljava/lang/Object;'
  Virtual methods   -
    #0              : (in Landroidx/core/Lib;)
      name          : 'help'
      type          : '()V'
      code          -
1a0100: 7110 0100 0500                         |0000: invoke-static {v5}, Ljava/nio/file/Files;.readString:(Ljava/nio/file/Path;)Ljava/lang/String; // method@0001
Class #2            -
  Class descriptor  : 'Ldev/app/Guarded;'
  Superclass        : 'Ljava/lang/Object;'
  Direct methods    -
    #0              : (in Ldev/app/Guarded;)
      name          : 'read'
      type          : '()V'
      code          -
1a0200: 7110 0100 0500                         |0000: invoke-static {v5}, Ljava/nio/file/Files;.readString:(Ljava/nio/file/Path;)Ljava/lang/String; // method@0001
"""


# What R8 makes of two source methods: Merged.run has Guarded.read inside, and calls something newer through an outline.
SYNTH_SHRUNK = b"""Processing 'x.dex'...
Class #0            -
  Class descriptor  : 'Ldev/app/Merged;'
  Superclass        : 'Ljava/lang/Object;'
  Direct methods    -
    #0              : (in Ldev/app/Merged;)
      name          : 'run'
      type          : '()V'
      code          -
1a0200: 7110 0100 0500                         |0000: invoke-static {v5}, Ljava/nio/file/Files;.readString:(Ljava/nio/file/Path;)Ljava/lang/String; // method@0001
1a0206: 7110 0200 0500                         |0003: invoke-static {v5}, Ldev/app/A$$ExternalSyntheticApiModelOutline0;.m:(Ljava/lang/String;)Z // method@0002
      catches       : (none)
      positions     :
        0x0000 line=1
        0x0003 line=7
      locals        :
Class #1            -
  Class descriptor  : 'Ldev/app/A$$ExternalSyntheticApiModelOutline0;'
  Superclass        : 'Ljava/lang/Object;'
  Direct methods    -
    #0              : (in Ldev/app/A$$ExternalSyntheticApiModelOutline0;)
      name          : 'm'
      type          : '(Ljava/lang/String;)Z'
      code          -
1a0300: 6e10 0200 0500                         |0000: invoke-virtual {v5}, Ljava/lang/String;.isBlank:()Z // method@0003
"""

SYNTH_MAPPING = """# compiler: R8
# pg_map_id: 0abc
dev.app.Other -> dev.app.Other:
    1:9:void not():1:1 -> run
dev.app.Main -> dev.app.Merged:
# {"id":"sourceFile","fileName":"Main.kt"}
    java.lang.String value -> value
    1:4:java.lang.String dev.app.Guarded.read(java.nio.file.Path):10:10 -> run
    1:4:void start():20 -> run
    5:9:boolean start$lambda$0(java.lang.String):31:31 -> run
"""


def self_test():
    failures = []

    def check(name, got, want):
        if got != want:
            failures.append("%s: got %r, want %r" % (name, got, want))

    # levels
    check("level 36.1", parse_level("36.1"), (36, 1))
    check("level 37.0", parse_level("37.0"), (37, 0))
    check("level order", parse_level("36.1") > parse_level("29"), True)
    check(
        "level fmt",
        (fmt_level((36, 1)), fmt_level((37, 0)), fmt_level((29, 0))),
        ("36.1", "37", "29"),
    )

    # minSdk from badging
    badging = "package: name='x'\nsdkVersion:'28'\nminSdkVersion:'29'\ntargetSdkVersion:'37'\n"
    check("badging", parse_badging(badging), (29, 37, "manifest"))
    check("badging fallback", parse_badging("package: name='x'\n")[0], DEFAULT_MIN_SDK)

    # api database
    db = ApiDb.load(io.BytesIO(SYNTH_API))
    check("db classes", len(db.classes), 13)
    hit = db.find_member(
        "java/nio/file/Files", "m", "readString(Ljava/nio/file/Path;)Ljava/lang/String;"
    )
    check("member since 36.1", hit and hit.since, (36, 1))
    hit = db.find_member(
        "java/nio/file/Files",
        "m",
        "exists(Ljava/nio/file/Path;[Ljava/nio/file/LinkOption;)Z",
    )
    check("member inherits class since", hit and hit.since, (26, 0))
    hit = db.find_member("android/os/Child", "m", "grow()V")
    check(
        "inherited from superclass",
        (hit.since, hit.declaring) if hit else None,
        ((31, 0), "android/os/Parent"),
    )
    hit = db.find_member("android/os/Child", "f", "LEVEL")
    check("inherited field", hit and hit.since, (30, 0))
    hit = db.find_member("android/os/Impl", "m", "both()V")
    check("class member wins over newer interface member", hit and hit.since, (1, 0))
    hit = db.find_member("android/os/Iface", "m", "toString()Ljava/lang/String;")
    check("interface sees Object members", hit and hit.since, (1, 0))
    check("absent member", db.find_member("android/os/Parent", "m", "nope()V"), None)

    # allowlist
    entries, errors = parse_allowlist(
        "# comment\n\n"
        "dev.app.Guarded#read -> java.nio.file.Files.readString(Ljava/nio/file/Path;)Ljava/lang/String;  # SDK_INT >= 37 at Guarded.kt:10\n"
        "dev.app.Gone#* -> *  # never matches\n"
        "broken line\n"
        "dev.app.A#b -> c.d.E.f()V\n"
    )
    check("allowlist entries", len(entries), 2)
    check("allowlist errors", len(errors), 2)
    check(
        "allowlist match",
        entries[0].matches(
            "dev.app.Guarded",
            "read",
            "java.nio.file.Files.readString(Ljava/nio/file/Path;)Ljava/lang/String;",
        ),
        True,
    )
    check(
        "allowlist wildcard",
        entries[1].matches("dev.app.Gone", "any", "x.Y.z([I)V"),
        True,
    )
    check(
        "allowlist is exact otherwise",
        entries[0].matches(
            "dev.app.Guarded",
            "write",
            "java.nio.file.Files.readString(Ljava/nio/file/Path;)Ljava/lang/String;",
        ),
        False,
    )

    # phase A: hierarchy
    hier = Hierarchy()
    collect_hierarchy(SYNTH_PLAIN.splitlines(True), hier)
    hier.finish()
    check("dex version", hier.dex_versions, {"039"})
    check(
        "defined classes",
        sorted(hier.supers),
        [b"Landroidx/activity/Base;", b"Ldev/app/Main;", b"Ldev/app/Plain;"],
    )
    check(
        "interfaces",
        hier.supers[b"Landroidx/activity/Base;"],
        (b"Landroid/app/Activity;", (b"Landroid/os/Iface;",)),
    )
    check(
        "declared methods",
        hier.declared[b"Ldev/app/Main;"],
        frozenset({b"m<init>:()V", b"moverridden:()V"}),
    )
    check(
        "declared fields",
        hier.declared[b"Ldev/app/Plain;"],
        frozenset({b"fVALUE:Ljava/lang/String;"}),
    )
    check(
        "inherits platform",
        hier.inherits_platform,
        {b"Landroidx/activity/Base;", b"Ldev/app/Main;"},
    )

    # phase B: classification at call sites (minSdk 29)
    # Landroidx/activity/Base is in the synthetic hierarchy; the code dump reuses Main/Base.
    classifier = Classifier(db, hier, (29, 0), re.compile(r"String\.length"))
    scan = DexScan()
    scan_code(SYNTH_CODE.splitlines(True), classifier, hier, scan)
    got = {
        (dotted(c), m.decode(), res.display): (
            res.level,
            res.since and fmt_level(res.since),
            res.via,
        )
        for (c, m, _k, _r), res in scan.sites.items()
    }
    main = "dev.app.Main"
    want = {
        (
            main,
            "run",
            "java.nio.file.Files.readString(Ljava/nio/file/Path;)Ljava/lang/String;",
        ): ("NEWER_API", "36.1", None),
        (main, "run", "java.lang.String.isBlank()Z"): ("NEWER_API", "33", None),
        (main, "run", "java.lang.String.length()I"): (
            None,
            "1",
            None,
        ),  # shown only because --show-refs matched
        (main, "run", "dev.app.Main.getSplashScreen()Landroid/window/SplashScreen;"): (
            "NEWER_API",
            "31",
            "android.app.Activity",
        ),
        (main, "run", "android.os.Child.grow()V"): (
            "NEWER_API",
            "31",
            "android.os.Parent",
        ),
        (main, "run", "android.os.Child.LEVEL"): (
            "NEWER_API",
            "30",
            "android.os.Parent",
        ),
        (main, "run", "android.os.Fresh"): ("NEWER_API", "34", None),
        (main, "run", "java.awt.Color"): ("DESKTOP_ONLY", None, None),
        (main, "run", "java.lang.IllegalCallerException"): (
            "DESKTOP_ONLY",
            None,
            None,
        ),  # a catch handler's type
        (main, "run", "java.lang.ProcessHandle.pid()J"): ("DESKTOP_ONLY", None, None),
        (main, "run", "java.lang.String.describeConstable()Ljava/util/Optional;"): (
            "NOT_IN_SDK",
            None,
            None,
        ),
        (main, "run", "android.os.Gone"): ("REMOVED", "1", None),
        (main, "run", "android.os.Mixed.shaky()V"): ("REMOVED", "1", None),
        (main, "run", "com.android.internal.Hidden.go()V"): ("NOT_IN_SDK", None, None),
        (main, "run", "sun.misc.Unsafe.getInt(J)I"): ("NOT_IN_SDK", None, None),
        (
            "androidx.core.Lib",
            "help",
            "java.nio.file.Files.readString(Ljava/nio/file/Path;)Ljava/lang/String;",
        ): ("NEWER_API", "36.1", None),
        (
            "dev.app.Guarded",
            "read",
            "java.nio.file.Files.readString(Ljava/nio/file/Path;)Ljava/lang/String;",
        ): ("NEWER_API", "36.1", None),
    }
    # Guarded and Lib are not in the synthetic hierarchy, which does not matter for platform owners.
    # android.os.Impl.both() and Iface.both(): the class member is old; the interface's is new (Iface owner reports 35).
    want[(main, "run", "android.os.Iface.both()V")] = ("NEWER_API", "35", None)
    for key in sorted(set(got) | set(want)):
        check("site %s" % (key,), got.get(key), want.get(key))
    for absent in (
        "dev.app.Main.overridden()V",
        "android.os.Child.old()V",
        "android.os.Impl.both()V",
        "dev.app.Main.getWindow()Landroid/view/Window;",
        "android.util.Log.i(Ljava/lang/String;)I",
        "java.lang.invoke.MethodHandle.invoke([Ljava/lang/Object;)Ljava/lang/Object;",
    ):
        check("no finding for %s" % absent, any(k[2] == absent for k in got), False)
    check(
        "string constants are not instructions",
        any(
            "Color" in k[2] and k[1] == "run" and k[2] != "java.awt.Color" for k in got
        ),
        False,
    )

    # superclass and interface references, and library classification
    res = classifier.classify("t", b"Landroid/os/Fresh;")
    check("class ref", (res.level, fmt_level(res.since)), ("NEWER_API", "34"))
    check(
        "library",
        (
            is_library("androidx.core.Lib", LIBRARY_PREFIXES),
            is_library("dev.app.Main", LIBRARY_PREFIXES),
            is_library("kotlinx.coroutines.X", LIBRARY_PREFIXES),
            is_library("java.lang.invoke.VarHandle", LIBRARY_PREFIXES),
            is_library("java.lang.invoke.Other", LIBRARY_PREFIXES),
        ),
        (True, False, True, True, False),
    )
    check(
        "dex order",
        sorted(["classes10.dex", "classes2.dex", "classes.dex"], key=natural_dex_key),
        ["classes.dex", "classes2.dex", "classes10.dex"],
    )

    # an APK that R8 shrank: every call is said of the method in the source
    shrunk = SYNTH_SHRUNK.splitlines(True)
    outlined = scan_outlines(shrunk, classifier)
    scan = DexScan()
    scan_code(shrunk, classifier, Hierarchy(), scan, outlined, True)
    source = Mapping(SYNTH_MAPPING.splitlines(True), {"dev.app.Merged"})
    check("mapping id", source.id, "0abc")
    check(
        "calls lead back through inlining and an outline",
        {
            source.source(dotted(c), m.decode(), line) + (scan.sites[c, m, k, r].display,)
            for (c, m, k, r), places in scan.places.items()
            for line in places
            if OUTLINE not in c
        },
        {
            ("dev.app.Guarded", "read", "java.nio.file.Files.readString(Ljava/nio/file/Path;)Ljava/lang/String;"),
            ("dev.app.Main", "start$lambda$0", "java.lang.String.isBlank()Z"),
        },
    )
    check("a line that isn't mapped", source.source("dev.app.Merged", "run", 99), ("dev.app.Main", "run"))
    check("R8's mark", r8_marker(b'..~~R8{"min-api":29,"pg-map-id":"0abc","r8-mode":"full"}..'), "0abc")
    check("D8 leaves another", r8_marker(b'..~~D8{"min-api":29}..'), None)

    if failures:
        print("api-level-check self-test: FAILED", file=sys.stderr)
        for f in failures:
            print("  " + f, file=sys.stderr)
        return 1
    print("api-level-check self-test: ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
