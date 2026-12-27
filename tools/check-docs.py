#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Check local inline and reference links in the repository's Markdown, without network access."""

import re
import subprocess
import sys
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
LINK = re.compile(r"(?:\]\(|^\s*\[[^]]+\]:\s+)([^\s)]+)")


def headings(text):
    anchors = set()
    for title in re.findall(r"^#+\s+(.+)$", text, re.MULTILINE):
        slug = re.sub(r"[^\w -]", "", title.lower()).replace(" ", "-")
        anchor, suffix = slug, 0
        while anchor in anchors:
            suffix += 1
            anchor = f"{slug}-{suffix}"
        anchors.add(anchor)
    return anchors


def main():
    names = (
        subprocess.check_output(
            [
                "git",
                "ls-files",
                "-z",
                "--cached",
                "--others",
                "--exclude-standard",
                "--",
                "*.md",
            ],
            cwd=ROOT,
        )
        .decode()
        .split("\0")
    )
    docs = {}
    for name in names:
        path = ROOT / name
        if path.is_file() and not path.is_symlink():
            docs[path] = path.read_text(encoding="utf-8")
    anchors = {path: headings(text) for path, text in docs.items()}
    failures = 0
    for path, text in docs.items():
        fenced = False
        for number, line in enumerate(text.splitlines(), 1):
            if line.lstrip().startswith("```"):
                fenced = not fenced
            if fenced:
                continue
            for raw in LINK.findall(line):
                url = urlsplit(raw)
                if url.scheme or url.netloc:
                    continue
                target = (
                    (path.parent / unquote(url.path)).resolve() if url.path else path
                )
                if (
                    ROOT not in target.parents and target != ROOT
                ) or not target.exists():
                    reason = "missing target"
                elif (
                    url.fragment
                    and target in docs
                    and unquote(url.fragment) not in anchors[target]
                ):
                    reason = "missing heading"
                else:
                    continue
                print(f"{path.relative_to(ROOT)}:{number}: {reason}: {raw}")
                failures += 1
    print(f"check-docs: {len(docs)} documents, {failures} broken links")
    return int(bool(failures))


if __name__ == "__main__":
    sys.exit(main())
