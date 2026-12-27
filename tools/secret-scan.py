#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Fail if files contain credentials, key material, or real-looking positions.

Usage:
  secret-scan.py --staged        scan the content staged in git's index
  secret-scan.py --all           scan tracked and non-ignored untracked files
  secret-scan.py PATH [PATH...]  scan the given files
  secret-scan.py --self-test     prove every rule fires and clean text passes

Findings are printed as `path:line: rule`; the matched text is never printed.
Path-level findings (credential-like file names) use line 0.

A line can be waived with the comment `secret-scan: allow` on the same line;
waived findings are listed and counted but do not fail the scan. Certificate
blocks are also permitted in the files named in tools/secret-scan-allowlist.txt.

Position rule: two decimal numbers within latitude/longitude range, each with
four or more fractional digits, separated by a comma, semicolon or slash; or a
lat/lon key assignment pair on one line. Positions split across lines are not
detected.
"""

import argparse
import contextlib
import io
import os
import re
import subprocess
import sys
import tempfile

WAIVER = "secret-scan: allow"
ALLOWLIST_PATH = "tools/secret-scan-allowlist.txt"

CREDENTIAL_SUFFIXES = (
    ".jks",
    ".keystore",
    ".p12",
    ".pfx",
    ".pem",
    ".key",
    ".der",
    ".crt",
    ".cer",
    ".pk8",
    ".p8",
    ".bks",
)

LINE_RULES = (
    ("pem-private-key", re.compile(r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY( BLOCK)?-----")),
    ("google-api-key", re.compile(r"AIza[0-9A-Za-z_\-]{35}")),
    ("anthropic-api-key", re.compile(r"(?<![A-Za-z0-9_\-])sk-ant-[A-Za-z0-9_\-]{20,}")),
    (
        "openai-api-key",
        re.compile(
            r"(?<![A-Za-z0-9_\-])sk-(?!ant-)(?:proj-|svcacct-|admin-)?[A-Za-z0-9_\-]{32,}"
        ),
    ),
    (
        "aws-access-key",
        re.compile(r"(?<![A-Z0-9])(?:AKIA|ASIA)[0-9A-Z]{16}(?![A-Z0-9])"),
    ),
    (
        "github-token",
        re.compile(
            r"(?<![A-Za-z0-9_])(?:gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{22,})"
        ),
    ),
)

# Split so that this file does not contain the marker it searches for.
CERT_RX = re.compile("-----BEGIN " + "CERTIFICATE-----")

NUM = r"[-+]?\d{1,3}\.\d{4,}"
PAIR_RX = re.compile(r"(?<![\w.])(" + NUM + r")\s*[,;/]\s*(" + NUM + r")(?!\d)")
LAT_KV_RX = re.compile(
    r"(?<![A-Za-z])lat(?:itude)?(?![A-Za-z])\W{0,4}" + NUM, re.IGNORECASE
)
LON_KV_RX = re.compile(
    r"(?<![A-Za-z])(?:lon|lng|long|longitude)(?![A-Za-z])\W{0,4}" + NUM, re.IGNORECASE
)


def position_pair(line):
    for m in PAIR_RX.finditer(line):
        if abs(float(m.group(1))) <= 90 and abs(float(m.group(2))) <= 180:
            return True
    return bool(LAT_KV_RX.search(line) and LON_KV_RX.search(line))


def path_rule(path):
    name = os.path.basename(path).lower()
    if name.endswith(CREDENTIAL_SUFFIXES) or name == ".env" or name.startswith(".env."):
        return "credential-file"
    return None


def scan_text(text, cert_allowed):
    """Return (line_number, rule, waived) for each finding in text."""
    found = []
    for number, line in enumerate(text.splitlines(), 1):
        rules = [name for name, rx in LINE_RULES if rx.search(line)]
        if not cert_allowed and CERT_RX.search(line):
            rules.append("certificate-block")
        if position_pair(line):
            rules.append("lat-lon-pair")
        waived = WAIVER in line
        found.extend((number, rule, waived) for rule in rules)
    return found


def is_binary(data):
    return b"\0" in data[:8192]


def scan_blob(path, data, allowlist):
    """Return (path, line, rule, waived) findings for one file's bytes."""
    findings = []
    rule = path_rule(path)
    if rule:
        findings.append((path, 0, rule, False))
    if is_binary(data):
        return findings
    text = data.decode("utf-8", errors="replace")
    for number, rule, waived in scan_text(text, path in allowlist):
        findings.append((path, number, rule, waived))
    return findings


def load_allowlist(root):
    allowed = set()
    try:
        with open(os.path.join(root, ALLOWLIST_PATH), encoding="utf-8") as handle:
            for raw in handle:
                entry = raw.strip()
                if entry and not entry.startswith("#"):
                    allowed.add(entry.replace(os.sep, "/"))
    except FileNotFoundError:
        pass
    return allowed


def git(root, *args):
    result = subprocess.run(["git", *args], cwd=root, capture_output=True)
    if result.returncode != 0:
        raise RuntimeError("git " + " ".join(args) + " failed")
    return result.stdout


def repo_root():
    here = os.path.dirname(os.path.abspath(__file__))
    result = subprocess.run(
        ["git", "rev-parse", "--show-toplevel"],
        cwd=here,
        capture_output=True,
        text=True,
    )
    if result.returncode == 0:
        return result.stdout.strip()
    return os.path.dirname(here)


def split_z(output):
    return [
        p.decode("utf-8", errors="surrogateescape") for p in output.split(b"\0") if p
    ]


def report(findings, scanned):
    failures = [f for f in findings if not f[3]]
    waived = [f for f in findings if f[3]]
    for path, line, rule, _ in waived:
        print(f"{path}:{line}: {rule} (waived)")
    for path, line, rule, _ in failures:
        print(f"{path}:{line}: {rule}")
    if failures:
        print(
            f"secret-scan: FAILED: {len(failures)} finding(s), {len(waived)} waived, {scanned} file(s) scanned"
        )
        return 1
    print(
        f"secret-scan: ok: 0 findings, {len(waived)} waived, {scanned} file(s) scanned"
    )
    return 0


def scan_staged(root):
    allowlist = load_allowlist(root)
    names = split_z(
        git(root, "diff", "--cached", "--name-only", "--diff-filter=ACMR", "-z")
    )
    findings = []
    for name in names:
        findings.extend(scan_blob(name, git(root, "show", ":" + name), allowlist))
    return findings, len(names)


def scan_worktree(root):
    allowlist = load_allowlist(root)
    names = split_z(git(root, "ls-files", "--cached", "--others", "--exclude-standard", "-z"))
    findings = []
    scanned = 0
    for name in names:
        full = os.path.join(root, name)
        if os.path.islink(full) or not os.path.isfile(full):
            continue  # Deleted files, submodules or links outside this checkout.
        with open(full, "rb") as handle:
            findings.extend(scan_blob(name, handle.read(), allowlist))
        scanned += 1
    return findings, scanned


def scan_paths(root, paths):
    allowlist = load_allowlist(root)
    findings = []
    for given in paths:
        rel = os.path.relpath(os.path.abspath(given), root).replace(os.sep, "/")
        with open(given, "rb") as handle:
            findings.extend(scan_blob(rel, handle.read(), allowlist))
    return findings, len(paths)


def self_test():
    # Every trigger is assembled at run time so this file never contains one whole.
    triggers = {
        "pem-private-key": "-----BEGIN " + "RSA PRIVATE KEY-----",
        "pem-private-key (openssh)": "-----BEGIN " + "OPENSSH PRIVATE KEY-----",
        "google-api-key": "AI" + "za" + "x" * 35,
        "anthropic-api-key": "key = sk" + "-ant-" + "api03-" + "A1b2" * 10,
        "openai-api-key": "OPENAI=sk" + "-" + "A1b2" * 10,
        "aws-access-key": "id: AK" + "IA" + "A" * 16,
        "github-token (ghp)": "token gh" + "p_" + "a" * 36,
        "github-token (pat)": "github" + "_pat_" + "a" * 30,
        "certificate-block": "-----BEGIN " + "CERTIFICATE-----",
        "lat-lon-pair": "37." + "77490" + ", -122." + "41940",
        "lat-lon-pair (keys)": '{"lat": 37.' + "77490" + ', "lon": -122.' + "41940}",
    }
    clean = [
        "plain prose with no secrets in it",
        "version 1.2.3 and ratio 3.14159 alone",
        "rounded position 37.77, -122.42",
        "out of range 123.4567, 456.7890",
        "a task-management-for-everyone-and-more-than-thirty-two-chars slug",
        "sk-short",
        "latitude is mentioned but no numbers here",
    ]
    failures = []

    for label, text in triggers.items():
        expected = label.split(" ")[0]
        rules = {rule for _, rule, _ in scan_text(text, cert_allowed=False)}
        if expected not in rules:
            failures.append("rule did not fire: " + expected)
    for text in clean:
        if scan_text(text, cert_allowed=False):
            failures.append("clean text flagged: " + text[:20])

    if scan_text(triggers["certificate-block"], cert_allowed=True):
        failures.append("allowlisted certificate was flagged")

    waived = scan_text(triggers["lat-lon-pair"] + "  # " + WAIVER, cert_allowed=False)
    if not waived or not all(w for _, _, w in waived):
        failures.append("waiver did not mark the finding as waived")

    for name in (
        "keys/release.keystore",
        "a/b.PEM",
        "x.p12",
        "y.pfx",
        "k.jks",
        "t.key",
        "c.der",
        "c.crt",
        "c.cer",
        "c.pk8",
        "c.p8",
        "c.bks",
        ".env",
        ".env.local",
    ):
        if path_rule(name) != "credential-file":
            failures.append("credential path not flagged: " + name)
    for name in ("README.md", "environment.kt", "keys.md", "src/Main.kt"):
        if path_rule(name):
            failures.append("ordinary path flagged: " + name)

    if not is_binary(b"\0abc") or is_binary(b"abc"):
        failures.append("binary detection is wrong")
    if scan_blob("blob.bin", b"\0" + triggers["google-api-key"].encode(), set()):
        failures.append("binary content was scanned")

    # End to end: the report fails, exits 1, and never prints the secret.
    secret = triggers["google-api-key"]
    with tempfile.TemporaryDirectory() as tmp:
        sample = os.path.join(tmp, "sample.txt")
        with open(sample, "w", encoding="utf-8") as handle:
            handle.write("ok\nvalue = " + secret + "\n")
        buffer = io.StringIO()
        with contextlib.redirect_stdout(buffer):
            findings, scanned = scan_paths(tmp, [sample])
            code = report(findings, scanned)
        if code != 1:
            failures.append("report did not fail on a finding")
        if (
            secret in buffer.getvalue()
            or "sample.txt:2: google-api-key" not in buffer.getvalue()
        ):
            failures.append("report output is wrong")

    for failure in failures:
        print("self-test FAILED: " + failure)
    if failures:
        return 1
    print(
        f"secret-scan self-test: ok ({len(triggers)} rules fired, {len(clean)} clean samples passed)"
    )
    return 0


def main(argv):
    parser = argparse.ArgumentParser(
        description="Scan for credentials and real positions."
    )
    parser.add_argument(
        "--staged", action="store_true", help="scan files staged in git"
    )
    parser.add_argument("--all", action="store_true", help="scan tracked and non-ignored untracked files")
    parser.add_argument(
        "--self-test", action="store_true", help="run the built-in self-test"
    )
    parser.add_argument("paths", nargs="*", help="files to scan")
    args = parser.parse_args(argv)

    modes = [args.staged, args.all, args.self_test, bool(args.paths)]
    if sum(modes) != 1:
        parser.error(
            "choose exactly one of --staged, --all, --self-test, or file paths"
        )

    if args.self_test:
        return self_test()
    root = repo_root()
    try:
        if args.staged:
            findings, scanned = scan_staged(root)
        elif args.all:
            findings, scanned = scan_worktree(root)
        else:
            findings, scanned = scan_paths(root, args.paths)
    except (RuntimeError, OSError) as error:
        print(f"secret-scan: error: {error}", file=sys.stderr)
        return 2
    return report(findings, scanned)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
