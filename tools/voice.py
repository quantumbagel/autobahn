#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Say a list of requests to the debug build through a simulated car, with a synthetic voice, and record what came of each.

The model's key stays on this computer: a forwarder on 127.0.0.1 adds it, and the device only learns a word made for this run.
"""

import argparse
import base64
import hmac
import http.client
import json
import os
import re
import secrets
import signal
import subprocess
import sys
import threading
import time
from collections import deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

import headunit

PACKAGE = headunit.PACKAGE
CHAT = "/v1/chat/completions"
SEARCH = "/search"
PORT = 18473
MOST_ANSWERS = 6
# In all less than the app waits for a first word.
PATIENCE = 32
# Seconds between tries. Refused ones count towards the requests a minute as well.
SPACING = 3
# Seconds a connection to the service is kept for the next request.
IDLE = 50


class Pace:
    """At most [most] requests in any 60 seconds. Others share the service."""

    def __init__(self, most, clock=time.monotonic, sleep=time.sleep):
        self.most, self.clock, self.sleep = most, clock, sleep
        self.sent = deque()
        self.lock = threading.Lock()

    def wait(self):
        with self.lock:
            now = began = self.clock()
            while self.sent and now - self.sent[0] >= 60:
                self.sent.popleft()
            if len(self.sent) >= self.most:
                self.sleep(60 - (now - self.sent.popleft()))
                now = self.clock()
            self.sent.append(now)
            return now - began


class Forwarder(ThreadingHTTPServer):
    """Passes chat requests for one model to one address. Everything else, and everyone without the word, is refused."""

    daemon_threads = True

    def __init__(self, port, base, key, model, word, pace, results=()):
        super().__init__(("127.0.0.1", port), Handler)
        self.base, self.key, self.model, self.word = urlsplit(base), key, model, word
        self.pace, self.results, self.patience = pace, list(results), PATIENCE
        self.spacing = SPACING
        # Numbers only: never what was asked or answered.
        self.log = []
        self.idle, self.idle_lock = [], threading.Lock()

    def take(self):
        """A connection to the service, and whether it was used before. A new one costs every request about 0.2 s."""
        with self.idle_lock:
            while self.idle:
                link, since = self.idle.pop()
                if time.monotonic() - since < IDLE:
                    return link, True
                link.close()
        return self.connect(), False

    def give_back(self, link):
        with self.idle_lock:
            self.idle.append((link, time.monotonic()))

    def connect(self):
        kind = (
            http.client.HTTPSConnection
            if self.base.scheme == "https"
            else http.client.HTTPConnection
        )
        return kind(self.base.netloc, timeout=60)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def refuse(self, status):
        self.send_response(status)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def answer(self, body):
        data = json.dumps(body).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        s = self.server
        given = self.headers.get("Authorization", "").encode()
        if not hmac.compare_digest(given, b"Bearer " + s.word.encode()):
            return self.refuse(401)
        size = int(self.headers.get("Content-Length") or 0)
        if not 0 < size <= 2_000_000:
            return self.refuse(413)
        body = self.rfile.read(size)
        if self.path == SEARCH:
            s.log.append({"at": time.time(), "search": True})
            # As SearXNG answers.
            names = {"snippet": "content", "published": "publishedDate"}
            return self.answer({"results": [{names.get(k, k): v for k, v in r.items()} for r in s.results]})
        if self.path != CHAT:
            return self.refuse(404)
        try:
            if json.loads(body).get("model") != s.model:
                return self.refuse(403)
        except (ValueError, AttributeError):
            return self.refuse(400)
        self.forward(body)

    def forward(self, body):
        s = self.server
        entry = {"at": time.time(), "bytes": len(body), "waited": 0.0, "refused": 0}
        s.log.append(entry)
        while True:
            entry["waited"] += s.pace.wait()
            began = time.monotonic()
            link, used = s.take()
            whole = False
            try:
                try:
                    link.request(
                        "POST",
                        s.base.path.rstrip("/") + CHAT,
                        body,
                        {
                            "Authorization": "Bearer " + s.key,
                            "Content-Type": "application/json",
                        },
                    )
                    reply = link.getresponse()
                except ConnectionError:
                    # The service closed it while it was idle, before it took the request.
                    if used:
                        continue
                    raise
                if reply.status in (429, 503, 529) and entry["waited"] < s.patience:
                    entry["refused"] += 1
                    pause = reply.getheader("Retry-After") or ""
                    # Evenly, and not much later than the service says: others are waiting too, and get in first.
                    pause = max(int(pause) if pause.isdigit() else 0, s.spacing)
                    entry["waited"] += pause
                    time.sleep(pause)
                    continue
                self.send_response(reply.status)
                self.send_header(
                    "Content-Type", reply.getheader("Content-Type", "application/json")
                )
                self.send_header("Connection", "close")
                self.end_headers()
                tail = b""
                while piece := reply.read1(65536):
                    entry.setdefault("first", time.monotonic() - began)
                    tail = (tail + piece)[-4000:]
                    self.wfile.write(piece)
                    self.wfile.flush()
                whole = reply.isclosed() and not reply.will_close
                entry["status"], entry["took"] = reply.status, time.monotonic() - began
                for name in ("prompt_tokens", "completion_tokens"):
                    if found := re.findall(rb'"%s":\s*(\d+)' % name.encode(), tail):
                        entry[name] = int(found[-1])
                self.close_connection = True
                return
            except (OSError, http.client.HTTPException) as e:
                # Its name only. The app says what a lost connection means.
                entry["problem"] = type(e).__name__
                self.close_connection = True
                return
            finally:
                s.give_back(link) if whole else link.close()


class Tablet:
    def __init__(self, serial):
        self.serial, self.session = serial, secrets.token_hex(16)

    def adb(self, *args, timeout=30, binary=False):
        out = subprocess.run(
            ["adb", "-s", self.serial, *args], capture_output=True, timeout=timeout
        )
        return out.stdout if binary else out.stdout.decode(errors="replace")

    def send(self, op, value="none", **more):
        extras = [x for k, v in more.items() for x in ("--es", k, v)]
        return headunit.parse_reply(
            self.adb(
                *("shell", "am", "broadcast", "--receiver-foreground"),
                *("-n", PACKAGE + "/.developer.DeskReceiver"),
                *("--es", "session", self.session, "--es", "op", op),
                *("--es", "value", value, *extras),
            )
        )

    def set_up(self, **values):
        """The assistant's settings. They go through standard input into the app's own folder, so keys are on no command line."""
        subprocess.run(
            ["adb", "-s", self.serial, "shell", "run-as", PACKAGE, "sh", "-c", "'cat > files/setup.json'"],
            input=json.dumps(values).encode(),
            check=True,
            capture_output=True,
            timeout=20,
        )
        self.send("setup")

    def connect(self, profile):
        self.send("start", profile)
        end = time.monotonic() + 25
        while time.monotonic() < end:
            if status := self.send("pulse", "park"):
                return status[0]
            time.sleep(0.4)
        raise RuntimeError("No car display after 25 seconds.")

    def say(self, sentence, phone=False):
        words = "b64" + base64.b64encode(sentence.encode()).decode()
        self.send("say-phone" if phone else "say", words)
        end = time.monotonic() + 340
        while time.monotonic() < end:
            time.sleep(1)
            out = self.adb(
                *("shell", "am", "broadcast", "--receiver-foreground"),
                *("-n", PACKAGE + "/.developer.DeskReceiver"),
                *("--es", "session", self.session, "--es", "op", "heard"),
            )
            if "desk:stopped" in out:
                return json.loads(self.private("turn.json"))
            headunit.parse_reply(out)
        raise RuntimeError("The turn didn't end.")

    def apps(self):
        """Which app is in front on each display, and which players play. No titles."""
        tops = self.adb("shell", "dumpsys", "activity", "activities")
        media = self.adb("shell", "dumpsys", "media_session")
        found = {"displays": {}, "players": {}}
        display = player = None
        for line in tops.splitlines():
            if m := re.match(r"Display #(\d+)", line):
                display = m[1]
            elif m := re.search(r"topResumedActivity=.* u0 (\S+)", line):
                found["displays"][display] = m[1]
        for line in media.splitlines():
            if m := re.search(r"^\s+package=(\S+)", line):
                player = m[1]
            elif m := re.search(r"state=PlaybackState \{state=(\w+)", line):
                found["players"][player] = m[1]
        return found

    def private(self, name):
        return self.adb(
            "exec-out", "run-as", PACKAGE, "cat", "cache/voice-check/" + name
        )


def summary(turn, requests):
    """The numbers and names of one turn, in milliseconds after the last word. Nothing that was said or shown."""
    events = turn.get("events", [])

    def first(what, **more):
        return next(
            (
                e["ms"]
                for e in events
                if e["what"] == what
                and e["ms"] >= 0
                and all(e.get(k) == v for k, v in more.items())
            ),
            None,
        )

    changes = [e["ms"] for e in events if e["what"] == "tool" and e.get("changed")]
    ends = [e for e in events if e["what"] == "turn"]
    return {
        "heard": first("heard") or first("mic", state="THINKING"),
        "tone": first("tone"),
        "sound": first("sound"),
        "effect": changes[-1] if changes else None,
        "end": events[-1]["ms"] if events else None,
        "status": ends[-1]["status"] if ends else None,
        "tools": [
            f"{e['name']}:{e['status']}" + ("" if e["verified"] else "?")
            for e in events
            if e["what"] == "tool"
        ],
        "asks": [e["kind"] for e in events if e["what"] == "asks"],
        "problems": [e["name"] for e in events if e["what"] in ("problem", "notice")],
        "requests": len(requests),
        "service_ms": round(1000 * sum(r.get("took", 0) for r in requests)),
        "held_ms": round(1000 * sum(r.get("waited", 0) for r in requests)),
    }


def refused(turn):
    """The service refused, which says nothing about the assistant."""
    ends = [e for e in turn.get("events", []) if e["what"] == "turn"]
    return bool(ends) and ends[-1].get("failure") == "RATE_LIMITED"


def picture(tablet, display, path):
    """The display as it is drawn now. A simulated car's is a virtual one, which only a mirror can show."""
    if display is None:
        path.write_bytes(tablet.adb("exec-out", "screencap", "-p", binary=True))
        return
    movie = path.with_suffix(".mkv")
    args = headunit.mirror_args(tablet.serial, display, 1080, True)
    args = [a for a in args if not a.startswith("--window")]
    subprocess.run(
        [*args, "--no-window", "--time-limit=2", f"--record={movie}"],
        capture_output=True,
        timeout=30,
    )
    subprocess.run(
        ["ffmpeg", "-y", "-sseof", "-0.5", "-i", movie, "-update", "1", path],
        capture_output=True,
        timeout=30,
    )
    movie.unlink(missing_ok=True)


def keep_connected(tablet, over):
    """The simulated car leaves when it hears nothing for some seconds, also while a picture is taken."""
    while not over.wait(3):
        try:
            tablet.send("pulse", "park")
        except (RuntimeError, subprocess.TimeoutExpired):
            pass


def run(args, forwarder, tablet, out):
    screen = tablet.connect(args.profile)
    over = threading.Event()
    pulse = threading.Thread(target=keep_connected, args=(tablet, over), daemon=True)
    pulse.start()
    try:
        say_all(args, forwarder, tablet, out, screen)
    finally:
        over.set()
        pulse.join()


def say_all(args, forwarder, tablet, out, screen):
    address = f"http://127.0.0.1:{forwarder.server_port}"
    tablet.set_up(
        endpoint=address + CHAT,
        model=forwarder.model,
        word=forwarder.word,
        search=address + SEARCH if args.search else "",
        **({"record": "on"} if args.record else {}),
    )
    time.sleep(1.5)
    tasks = [json.loads(line) for line in args.tasks.read_text().splitlines() if line]
    for task in tasks:
        if args.only and task["id"] not in args.only:
            continue
        if task.get("fresh"):
            tablet.send("fresh")
        for command in task.get("shell", []):
            tablet.adb("shell", command)
        sentence, answers = task["say"], list(task.get("answers", []))
        tries = 0
        for n in range(1 + MOST_ANSWERS + 3):
            before = len(forwarder.log)
            turn = tablet.say(sentence, task.get("phone", False))
            result = {
                "id": task["id"],
                "said": sentence,
                "summary": summary(turn, forwarder.log[before:]),
                "apps": tablet.apps(),
                **turn,
            }
            name = f"{task['id']}-{int(time.time())}"
            (out / f"{name}.json").write_text(json.dumps(result, indent=1))
            if args.pictures:
                if not turn.get("waiting"):
                    tablet.send("close")
                    time.sleep(0.7)
                shots = [
                    threading.Thread(
                        target=picture, args=(tablet, display, out / f"{name}-{where}.png")
                    )
                    for display, where in ((screen, "car"), (None, "phone"))
                ]
                for shot in shots:
                    shot.start()
                for shot in shots:
                    shot.join()
            print(task["id"], n, json.dumps(result["summary"]), flush=True)
            if refused(turn) and tries < 3:
                # Said again, later.
                tries += 1
                time.sleep(30)
                continue
            if not turn.get("waiting"):
                break
            # Only what the task expects gets its answer. Any other question is refused, with a word that is always heard.
            kinds, to = result["summary"]["asks"], task.get("to", [])
            expected = bool(kinds) and (kinds[-1] in to or "*" in to)
            sentence = answers.pop(0) if answers and expected else "Cancel."
        time.sleep(args.pause)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "tasks",
        type=Path,
        help='one JSON object a line: {"id", "say", "phone"?, "answers"?, "to"?, "fresh"?, "shell"?}. '
        '"answers" are said in turn to questions of the kinds in "to", "*" for any, and "Cancel." to all others',
    )
    parser.add_argument(
        "out",
        type=Path,
        help="for what was said, shown and measured; keep it out of Git",
    )
    parser.add_argument("--serial", default=os.getenv("ANDROID_SERIAL"))
    parser.add_argument(
        "--profile", choices=("wide", "compact", "real"), default="wide"
    )
    parser.add_argument("--model", required=True)
    parser.add_argument("--only", nargs="*")
    parser.add_argument("--per-minute", type=int, default=19)
    parser.add_argument(
        "--pause", type=float, default=1, help="seconds between two tasks"
    )
    parser.add_argument(
        "--search", type=Path, help="a JSON list of results a pretend search returns"
    )
    parser.add_argument("--pictures", action="store_true")
    parser.add_argument(
        "--record",
        action="store_true",
        help="turn on Record what happens; read it with tools/assistant_log.py",
    )
    args = parser.parse_args()
    base, key = os.getenv("VOICE_BASE_URL"), os.getenv("VOICE_KEY")
    if not base or not key:
        parser.error(
            "Set VOICE_BASE_URL and VOICE_KEY in the environment. Neither is stored or sent to the device."
        )
    serial = headunit.select_device(headunit.adb("devices", "-l"), args.serial)
    args.out.mkdir(parents=True, exist_ok=True)
    results = json.loads(args.search.read_text()) if args.search else []
    word = secrets.token_urlsafe(24)
    forwarder = Forwarder(
        PORT, base, key, args.model, word, Pace(args.per_minute), results
    )
    threading.Thread(target=forwarder.serve_forever, daemon=True).start()
    # Stopped from outside, it still takes the word off the device.
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    tablet = Tablet(serial)
    tablet.adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
    try:
        run(args, forwarder, tablet, args.out)
    finally:
        for op in ("stop", "forget"):
            try:
                tablet.send(op)
            except (RuntimeError, subprocess.TimeoutExpired) as e:
                print(f"{op}: {e}", file=sys.stderr)
        tablet.adb("reverse", "--remove", f"tcp:{PORT}")
        forwarder.shutdown()


if __name__ == "__main__":
    main()
