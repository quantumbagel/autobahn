# SPDX-License-Identifier: GPL-3.0-or-later
"""Print one line per experiment (and per child) from lab result JSON files.

Usage: python3 summarize.py labs-instrumented.json [labs-ordinary.json ...]

It only reads the files; nothing is edited. The JSON files are exactly what the device wrote.
"""

import json
import sys


def walk(result, depth=0):
    exc = result.get("exceptionClass") or ""
    msg = (result.get("exceptionMessage") or "").replace("\n", " ")
    line = f"{'  ' * depth}{result['experimentId']:<58} {result['outcome']:<20}"
    if exc:
        line += f" {exc.rsplit('.', 1)[-1]}: {msg[:110]}"
    print(line)
    for child in result.get("children", []):
        walk(child, depth + 1)


def main(paths):
    for path in paths:
        with open(path, encoding="utf-8") as handle:
            run = json.load(handle)
        print(f"== {path}")
        print(
            f"   runContext={run['runContext']} Android {run['androidRelease']} (API {run['sdkInt']}) "
            f"type={run['buildType']} tags={run['buildTags']} model={run['model']} "
            f"hardware={run['hardware']} looksLikeEmulator={run['looksLikeEmulator']}"
        )
        for result in run["results"]:
            walk(result)
        print()


if __name__ == "__main__":
    main(sys.argv[1:])
