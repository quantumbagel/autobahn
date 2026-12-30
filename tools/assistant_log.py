#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Fetch and read what the debug build's assistant recorded: Settings, Assistant, Record what happens.

Recordings hold what somebody said and saw. They stay in a folder that only you can open and that Git ignores.
"""

import argparse
import io
import json
import os
import re
import subprocess
import sys
import tarfile
from collections import Counter
from datetime import datetime
from pathlib import Path

import headunit
import voice

PACKAGE = headunit.PACKAGE
# JournalFiles.FOLDER, in Android's folder for what is never backed up.
REMOTE = "no_backup/assistant-journal"
LOCAL = Path(__file__).resolve().parents[1] / ".scratch/assistant-log"
FORMAT = 1
SLOW_MS = 2000
NAME = re.compile(r"[\w.-]+\.jsonl")


# ---- files


def keep(folder):
    folder.mkdir(parents=True, exist_ok=True)
    folder.chmod(0o700)
    return folder


def unpack(data, folder):
    """The recordings in a tar from the device, and the pictures beside them. A name can't lead out of [folder]."""
    count = 0
    with tarfile.open(fileobj=io.BytesIO(data)) as tar:
        for entry in tar:
            parts = entry.name.removeprefix("./").split("/")
            plain = all(re.fullmatch(r"\w[\w.-]*", p) for p in parts)
            # A recording lies in the folder itself, a picture in one beside it.
            depth = 1 if NAME.fullmatch(parts[-1]) else 2
            if not entry.isfile() or not plain or len(parts) != depth:
                continue
            target = folder.joinpath(*parts)
            keep(target.parent)
            with os.fdopen(os.open(target, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "wb") as out:
                out.write(tar.extractfile(entry).read())
            count += depth == 1
    return count


def as_app(serial, command):
    """[command] in the app's own folder. Only a debuggable build lets anybody in."""
    # As one string: with several, some versions of adb quote each of them once more.
    done = subprocess.run(["adb", "-s", serial, "exec-out", f"run-as {PACKAGE} sh -c '{command}'"], capture_output=True, timeout=120)
    if done.returncode or done.stdout.startswith(b"run-as:"):
        raise RuntimeError((done.stderr or done.stdout).decode(errors="replace").strip() or "The device didn't answer. Is it a debug build?")
    return done.stdout


def pull(serial, folder):
    data = as_app(serial, f"[ -d {REMOTE} ] && cd {REMOTE} && tar -cf - . || true")
    return unpack(data, keep(folder)) if data else 0


def read(path):
    """The entries of a recording. If Autobahn ended all of a sudden, the last line may be cut."""
    entries, broken = [], 0
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        try:
            entries.append(json.loads(line))
        except ValueError:
            broken += 1
    if entries and entries[0].get("format", FORMAT) > FORMAT:
        print("This recording is from a newer build. Some of it may be read wrongly.", file=sys.stderr)
    return entries, broken


def conversations(folder):
    """The files of each conversation in order, oldest first. A long one has several."""
    found = {}
    for path in sorted(folder.glob("*.jsonl")):
        key = re.sub(r"^\d{8}-\d{6}-|(\.\d+)?\.jsonl$", "", path.name)
        found.setdefault(key, []).append(path)
    return found


# ---- a timeline


def short(text, most=160):
    text = " ".join(str(text).split())
    return text if len(text) <= most else text[: most - 1] + "…"


def quoted(text, most=160):
    return f"“{short(text, most)}”"


def args_of(args):
    if not isinstance(args, dict):
        return short(args)
    return ", ".join(f"{k}={short(v, 60)}" for k, v in args.items())


def words_on(screen):
    return [n["label"] for n in screen.get("nodes", []) if n.get("label")]


class Timeline:
    """One line for every step, with what matters of it. It also counts, for the summary at the end."""

    def __init__(self, full=False):
        self.full, self.lines = full, []
        self.started = self.before = None
        self.screen, self.run = {}, []
        self.turns, self.failures, self.repeats, self.empty = Counter(), [], [], []
        self.missing, self.off, self.tokens = {}, {}, Counter()
        self.busy = False
        self.early = Counter()

    def add(self, entry):
        what = entry.get("what")
        up = entry.get("up", 0)
        if self.started is None:
            self.started, self.before = up, up
        gap = up - self.before
        show = getattr(self, f"on_{what}", None)
        # A kind that is newer than this tool still shows.
        told = show(entry) if show else f"{what}: {args_of(self.rest(entry))}"
        if what == "you":
            self.lines.append("")
        if told and self.busy and gap > SLOW_MS:
            self.lines.append(f"{'':>9}  ⏳ {gap / 1000:.1f} s")
        if told:
            for i, line in enumerate(told if isinstance(told, list) else [told]):
                self.lines.append(f"{(up - self.started) / 1000:>8.2f}s  {line}" if i == 0 else f"{'':>9}  {line}")
            self.before = up
        if self.full:
            rest = self.rest(entry)
            if rest:
                detail = json.dumps(rest, ensure_ascii=False, indent=2)
                self.lines += [f"{'':>13}{line}" for line in detail.splitlines()]
        self.busy = {"you": True, "turn": False}.get(what, self.busy)

    @staticmethod
    def rest(entry):
        return {k: v for k, v in entry.items() if k not in ("at", "up", "what", "conversation", "turn", "request", "call")}

    def on_start(self, e):
        s = e.get("settings", {})
        self.missing = {k: v for k, v in e.get("access", {}).items() if v != "ready"}
        if e.get("provider_key") is False:
            self.missing["key of the AI service"] = "none"
        self.setup(s)
        return [
            f"Autobahn {e.get('version')} ({short(e.get('commit') or 'commit unknown', 12)}), Android {e.get('android')}, {e.get('device')}, on {e.get('display')}",
            f"model {s.get('model')} at {s.get('service')}, effort {s.get('effort')}, web search {s.get('web_search')}, places {s.get('places_search')}",
            f"apps allowed: {args_of(s.get('apps', {})) or 'none'}",
            f"not set up: {args_of(self.missing) or 'nothing'}",
        ]

    def setup(self, s):
        for name in ("web_search", "places_search"):
            if s.get(name) == "off":
                self.missing[name.replace("_", " ")] = "off"
            else:
                self.missing.pop(name.replace("_", " "), None)
        for name in ("assisted_control", "media_access"):
            if s.get(name) is False:
                self.missing[name.replace("_", " ")] = "off"
            else:
                self.missing.pop(name.replace("_", " "), None)

    def on_settings(self, e):
        self.setup(e)
        return "settings changed"

    def on_pressed(self, e):
        more = "" if e.get("approved") is None else " yes" if e["approved"] else " no"
        return f"pressed: {e.get('control')}{more}" + (f" (on {e['display']})" if e.get("display") else "")

    def on_mic(self, e):
        if e.get("problem"):
            self.failures.append(f"microphone: {e['problem']}")
            return f"🎤 {e['problem']} ({e.get('way')})"
        shown = {"listening": f"🎤 open ({e.get('way')})" + (", for the answer" if e.get("by_question") else ""), "error": "🎤 failed", "muted_by_policy": "🎤 muted"}
        return shown.get(e.get("state"))

    def on_heard(self, e):
        said = quoted(e["words"]) if e.get("words") else "nothing" if not e.get("broken_off") else "broken off after " + quoted((e.get("partials") or [{}])[-1].get("words", ""))
        others = f", or {', '.join(quoted(o, 60) for o in e['others'][:3])}" if e.get("others") else ""
        return f"👂 {said}{others} ({e.get('mode')}, {e.get('took_ms', 0) / 1000:.1f} s)"

    def on_early(self, e):
        self.early[bool(e.get("used"))] += 1
        if e.get("used"):
            return f"⚡ the model had been asked {e.get('ahead_ms', 0) / 1000:.1f} s before the words were final"
        final = f", it was {quoted(e['final'], 80)}" if e.get("final") else ""
        return f"⚡ asked early and thrown away ({(e.get('why') or '').replace('_', ' ')}): {quoted(e.get('words', ''), 80)}{final}"

    def on_you(self, e):
        self.run = []
        notes = [n for n, on in (("the answer to a question", e.get("answers_question")), ("after one that was cut short", e.get("after_cut_short")), (f"button for {e.get('pressed')}", e.get("pressed"))) if on]
        return f"── turn {e.get('turn')}: {quoted(e.get('text', ''), 400)}" + (f" ({', '.join(notes)})" if notes else "")

    def on_taken(self, e):
        if e.get("by") == "known_way": return f"by a way that is known, without the model: {e.get('app')} {e.get('steps')}"
        return f"handled by the {e.get('by')}, without the model" + (" (out of reach)" if e.get("model") else "")

    def on_tools(self, e):
        return f"tools added: {', '.join(e.get('groups', []))} (by {e.get('why')})"

    def on_request(self, e):
        new = e.get("new_parts", {})
        rules = new.get(e.get("instructions"))
        if isinstance(rules, str):
            self.off = dict(re.findall(r"\n- ([^:\n]+): ([^\n]+)", rules.split("Off now", 1)[1])) if "Off now" in rules else {}
        line = f"→ model #{e.get('request')}: {len(e.get('messages', []))} messages, {len(e.get('tools', []))} tools"
        return line + (", answers only" if e.get("answer_only") else "")

    def on_answer(self, e):
        for name in ("prompt_tokens", "completion_tokens", "cached_tokens"):
            self.tokens[name] += e.get(name) or 0
        self.tokens["requests"] += 1
        time = f"{e.get('took_ms', 0) / 1000:.1f} s" + (f", first {e['first_ms'] / 1000:.1f} s" if e.get("first_ms") is not None else "")
        size = f", {e['prompt_tokens']}→{e.get('completion_tokens')} tokens" if e.get("prompt_tokens") else ""
        if e.get("status") == "failed":
            why = f"{e.get('failure')} {e.get('http_status') or ''} {e.get('detail') or ''}"
            self.failures.append(f"turn {e.get('turn')}: the model failed, {short(why)}")
            return f"← FAILED: {short(why)} ({time})"
        if e.get("status") == "cancelled":
            return f"← cut short by {e.get('cause')} ({time})"
        calls = [f"{c['tool']}({args_of(c.get('args'))})" for c in e.get("calls", [])]
        said = [quoted(e["text"], 400)] if e.get("text") else []
        return f"← {'; '.join(said + calls) or 'NOTHING, neither words nor calls'} ({time}{size})"

    def on_call(self, e):
        # The model's own calls stand in its answer already.
        return None if e.get("by") == "turn" else f"  {e.get('tool')}({args_of(e.get('args'))}) by {e.get('by')}"

    def on_gate(self, e):
        return None if e.get("status") == "pass" else f"  ⛔ {e.get('stage')}: {short(e.get('reason'))}"

    def on_asks(self, e):
        goes = f" (goes by itself after {e['goes_after_seconds']} s)" if e.get("goes_after_seconds") else ""
        return f"  ❓ {e.get('kind')}: {quoted(e.get('question', ''), 400)}{goes}" + (f" text: {quoted(e['draft'], 400)}" if e.get("draft") else "")

    def on_answered(self, e):
        return f"  ❗ {e.get('end') or 'no answer'}, by {e.get('how')}" + (f" ({e.get('kind')})" if e.get("how") in ("never_asked", "earlier_yes") else "")

    def on_screen(self, e):
        s = e.get("screen", {})
        if s.get("not_kept"):
            self.screen = {}
            return f"  👁 {s.get('package')}: not kept, {s['not_kept']}"
        now, before = words_on(s), words_on(self.screen) if self.screen.get("package") == s.get("package") else None
        nodes = s.get("nodes", [])
        unnamed = len(nodes) - len(now)
        line = f"  👁 {s.get('package')}" + (f" “{s['title']}”" if s.get("title") else "") + f": {len(nodes)} control{'' if len(nodes) == 1 else 's'}" + (f", {unnamed} WITHOUT A NAME" if unnamed else "")
        look = s.get("look")
        again = self.run.count(look)
        if self.screen.get("look") == look:
            line += ", UNCHANGED"
        elif again:
            line += f", SEEN {again} TIME{'S' if again > 1 else ''} BEFORE"
            self.repeats.append(f"turn {e.get('turn')}: back to a screen of {s.get('package')} it had seen {again}×")
        self.run.append(look)
        self.screen = s
        if before is None:
            return [line, f"     shows {short(' | '.join(now), 300)}"] if now else line
        gone, new = [w for w in before if w not in now], [w for w in now if w not in before]
        return [line] + [f"     {sign} {short(' | '.join(words), 300)}" for sign, words in (("−", gone), ("+", new)) if words]

    def on_touch(self, e):
        since = f", {e['since_own_ms'] / 1000:.1f} s after Autobahn's own step" if e.get("since_own_ms") is not None else ""
        counts = "TAKES OVER" if e.get("counts") else "ignored"
        return f"  ☝ {e.get('signal')} seen by {e.get('by')} in {e.get('package') or e.get('window')}: {counts} ({(e.get('why') or 'a touch').replace('_', ' ')}{since})"

    def on_run_ended(self, e):
        return f"  ■ stopped working in {e.get('package')}: {e.get('why')}, {e.get('worked')} of {e.get('steps')} steps worked"

    def on_result(self, e):
        r = e.get("result", {})
        status = e.get("status")
        if status not in ("ok", "empty"):
            self.failures.append(f"turn {e.get('turn')}: {e.get('tool')} {status}, {short(r.get('message') or e.get('message') or '')}")
        unshared = r.get("facts", {}).get("screen_shared") is False
        found = f", {len(r['items'])} items" if r.get("items") else ""
        return f"  = {e.get('tool')}: {status}{found} {quoted(r.get('message') or e.get('message') or '', 300)} ({e.get('took_ms', 0) / 1000:.1f} s)" + (" — THE MODEL DOESN'T GET THE WORDS ON THE SCREEN" if unshared else "")

    def on_desk(self, e):
        def windows(d):
            shown = " | ".join(w.get("label", "?") for w in d.get("windows", [])) or "nothing"
            return shown + (f" of {len(d['sets'])} sets" if d.get("sets") else "")

        before, after = (windows(e.get(k) or {}) for k in ("before", "after"))
        return f"  ▦ {before} → {after}" if before != after else None

    def on_speaks(self, e):
        return f"🔊 {quoted(e.get('text', ''), 400)}" + {"reply": "", "only_shown": " (only shown, not said)"}.get(e.get("how"), f" ({e.get('how')})")

    def on_said(self, e):
        return f"   heard: {quoted(e.get('text', ''))}"

    def on_cut(self, e):
        # A question ends as soon as somebody answers it.
        return None if e.get("how") == "question" else f"   cut off ({e.get('why', '').replace('_', ' ')}): {e.get('heard')} of {e.get('of')} characters were heard"

    def on_turn(self, e):
        status = e.get("status")
        self.turns[status] += 1
        reply = e.get("said") or e.get("reply") or e.get("clarification")
        why = " ".join(str(x) for x in (e.get("cause") and f"by {e['cause']}", e.get("failure"), e.get("http_status")) if x)
        during = f" while {', '.join(e['during'])} ran" if e.get("during") else ""
        count = f"{e.get('requests')} requests, {e.get('calls')} calls, {e.get('steps_in_apps')} in apps, {e.get('took_ms', 0) / 1000:.1f} s"
        line = f"── {status.upper()}{' ' + why if why else ''}{during} ({count})"
        if not reply:
            self.empty.append(f"turn {e.get('turn')}: {status}{' ' + why if why else ''}{during}, after {e.get('calls')} calls")
            line += " — NOTHING WAS SAID OR SHOWN"
        self.run = []
        return line

    def on_by_itself(self, e):
        more = {k: v for k, v in self.rest(e).items() if k not in ("kind", "text", "took_ms")}
        return f"⏰ {e.get('kind')}: {quoted(e['text']) + ' ' if e.get('text') else ''}({args_of(more)})"

    def on_odd(self, e):
        return f"  ⚠ {e.get('counter')}" + (f": {e['bound']}" if e.get("bound") else "")

    def on_error(self, e):
        first = str(e.get("stack", "")).splitlines()[:1]
        told = f"{e['lost']} entries weren't written" if e.get("lost") else short(" ".join(first), 300)
        self.failures.append(f"error in {e.get('where')}: {told}")
        return f"💥 {e.get('where')}: {told}"

    def on_forgotten(self, e):
        return "conversation ended"

    def summary(self):
        def part(title, found):
            return [f"{title}: none"] if not found else [f"{title}:"] + [f"  {n}× {x}" if n > 1 else f"  {x}" for x, n in Counter(found).items()]

        t = self.tokens
        used = f"{t['requests']} requests, {t['prompt_tokens']} tokens sent ({100 * t['cached_tokens'] // max(1, t['prompt_tokens'])} % cached), {t['completion_tokens']} written"
        missing = [f"{k}: {v}" for k, v in self.missing.items()] + [f"{k}: {v}" for k, v in self.off.items() if k not in self.missing]
        ends = ", ".join(f"{n} {s}" for s, n in self.turns.most_common()) or "none"
        return [
            *("", "SUMMARY", f"turns: {ends}", used),
            *([f"asked early: {self.early[True]} used, {self.early[False]} thrown away"] if self.early else []),
            *part("failures", self.failures),
            *part("repeated steps", self.repeats),
            *part("empty replies", self.empty),
            *part("not set up", missing),
        ]


def show(paths, full=False):
    timeline, broken, first = Timeline(full), 0, None
    for i, path in enumerate(paths):
        entries, cut = read(path)
        broken += cut
        for entry in entries:
            first = first or entry.get("at")
            # Every part of a long conversation begins with the same facts.
            if i == 0 or entry.get("what") != "start":
                timeline.add(entry)
    began = datetime.fromtimestamp((first or 0) / 1000).strftime("%Y-%m-%d %H:%M:%S")
    lines = [f"{paths[0].name}, {began}", *timeline.lines, *timeline.summary()]
    if broken:
        lines.append(f"{broken} lines can't be read. Autobahn may have ended all of a sudden.")
    return "\n".join(lines)


# ---- commands


def choose(folder, name):
    if name and (path := Path(name)).is_file():
        return [path]
    found = conversations(folder)
    if not found:
        raise RuntimeError(f"No recordings in {folder}. Fetch them first: python3 tools/assistant_log.py pull")
    if name is None:
        return list(found.values())[-1]
    match = [paths for key, paths in found.items() if name in key or any(name in p.name for p in paths)]
    if len(match) != 1:
        raise RuntimeError(f"{len(match)} recordings match “{name}”. See: python3 tools/assistant_log.py list")
    return match[0]


def listing(folder):
    lines = []
    for paths in conversations(folder).values():
        entries = [e for p in paths for e in read(p)[0]]
        turns = [e for e in entries if e.get("what") == "turn"]
        first = next((e.get("text", "") for e in entries if e.get("what") == "you"), "")
        size = sum(p.stat().st_size for p in paths) / 1024
        lines.append(f"{paths[0].name}  {len(turns):>3} turns  {size:>7.0f} KB  {quoted(first, 60)}")
    return "\n".join(lines) or "No recordings."


def delete(folder):
    gone = 0
    for path in folder.glob("*.jsonl"):
        pictures = path.with_suffix("")
        if pictures.is_dir():
            for picture in pictures.iterdir():
                picture.unlink()
            pictures.rmdir()
        path.unlink()
        gone += 1
    return gone


def device(serial):
    return headunit.select_device(headunit.adb("devices", "-l"), serial)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--folder", type=Path, default=LOCAL, help="where the recordings are on this computer")
    parser.add_argument("--serial", default=os.getenv("ANDROID_SERIAL"))
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("record", help="turn the recording on the device on or off").add_argument("state", choices=("on", "off"))
    commands.add_parser("pull", help="copy the device's recordings to this computer")
    commands.add_parser("list", help="the recordings on this computer")
    one = commands.add_parser("show", help="a recording as a timeline, the newest without a name")
    one.add_argument("name", nargs="?", help="a file, or a part of its name")
    one.add_argument("--full", action="store_true", help="everything that was written down")
    commands.add_parser("delete", help="delete them on this computer").add_argument("--device", action="store_true", help="delete them on the device instead")
    args = parser.parse_args()
    if args.command == "record":
        voice.Tablet(device(args.serial)).set_up(record=args.state)
        print(f"Recording is {args.state}.")
    elif args.command == "pull":
        print(f"{pull(device(args.serial), args.folder)} files in {args.folder}")
    elif args.command == "list":
        print(listing(args.folder))
    elif args.command == "show":
        print(show(choose(args.folder, args.name), args.full))
    elif args.device:
        as_app(device(args.serial), f"rm -rf {REMOTE}")
        print("Deleted on the device.")
    else:
        print(f"{delete(args.folder)} files deleted in {args.folder}")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, subprocess.SubprocessError) as e:
        sys.exit(f"assistant_log: {e}")
    except BrokenPipeError:
        pass
