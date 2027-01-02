#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Record local Autobahn journeys on a disposable Android emulator."""

import argparse
import hashlib
import html
import json
import math
import os
import re
import secrets
import shlex
import socket
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
from contextlib import contextmanager
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / ".scratch" / "ui"
PACKAGE = "dev.quantumbagel.autobahn"
DISPLAYS = {
    "phone": (720, 1560, 320),
    "compact": (1200, 720, 240),
    "tablet": (1280, 800, 160),
    "wide": (1744, 720, 240),
}
# Two windows have a line between them, which is there on Home only. New set is there in the set view only.
HOME = "Arrange windows"
SETS = "New set"
OPEN_PHONE = "Open on this phone"
# The list of settings: no other page has this row.
SETTINGS = "Setup"
HOSTED = {"Clock": "com.android.deskclock", "Files": "com.android.documentsui"}


def adb(serial):
    if not re.fullmatch(r"emulator-[0-9]{4}", serial):
        raise ValueError(f"Refusing non-emulator serial: {serial!r}")
    return ["adb", "-s", serial]


def output(command, **kwargs):
    return subprocess.check_output(command, timeout=60, **kwargs)


@contextmanager
def emulator(args, folder):
    command = adb(args.serial if args.serial is not None else f"emulator-{args.port}")
    process = None
    if not args.serial:
        # Never attach implicitly to a running instance, or stop one by serial.
        for port in (args.port, args.port + 1):
            with socket.socket() as sock:
                # A previous read-only run can leave its transport in TIME_WAIT.
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                sock.bind(("127.0.0.1", port))
        log_path = folder / f"boot-{args.port}.log"
        with log_path.open("a") as log:
            process = subprocess.Popen(
                [
                    "emulator",
                    "-avd",
                    args.avd,
                    "-port",
                    str(args.port),
                    "-read-only",
                    "-no-snapshot",
                    "-no-window",
                    *(["-gpu", "host"] if "divider" in getattr(args, "journeys", ()) else []),
                    "-no-boot-anim",
                    "-no-audio",
                ],
                stdout=log,
                stderr=subprocess.STDOUT,
            )
    try:
        for _ in range(120):
            if process and process.poll() is not None:
                raise RuntimeError(f"Emulator exited; see {log_path}")
            ready = subprocess.run(
                command
                + [
                    "shell",
                    (
                        "getprop sys.boot_completed | grep -x 1 && pm path android && "
                        "wm size && cmd activity get-started-user-state 0"
                    ),
                ],
                capture_output=True,
                check=False,
                text=True,
                timeout=8,
            )
            if not ready.returncode and ready.stdout.strip().endswith(
                "RUNNING_UNLOCKED"
            ):
                break
            time.sleep(1)
        else:
            raise RuntimeError("Emulator not booted and unlocked")
        yield command
    finally:
        if process and process.poll() is None:
            process.terminate()
            process.wait(timeout=30)


def find(nodes, label):
    for labels, bounds in nodes:
        if label and label in labels:
            return bounds
    return None


def center(box):
    left, top, right, bottom = box
    return (left + right) // 2, (top + bottom) // 2


def timestamps(frames):
    pts = [float(frame["best_effort_timestamp_time"]) for frame in frames]
    if not pts or not all(map(math.isfinite, pts)) or pts != sorted(pts):
        raise ValueError("Missing or unordered frame timestamps")
    return [round((p - pts[0]) * 1000, 3) for p in pts]


# Small bitmap digits keep timestamp labels working even without ffmpeg drawtext.
DIGITS = [
    "75557",
    "26227",
    "71747",
    "71717",
    "55711",
    "74717",
    "74757",
    "71111",
    "75757",
    "75717",
]


def sheet(path, frames, w, h, cols):
    width = cols * w
    height = math.ceil(len(frames) / cols) * (h + 24)
    rgb = bytearray(width * height * 3)
    for i, (ms, pixels) in enumerate(frames):
        x, y = i % cols * w, i // cols * (h + 24)
        for row in range(h):
            start = ((y + row) * width + x) * 3
            rgb[start : start + w * 3] = pixels[row * w * 3 : (row + 1) * w * 3]
        for j, digit in enumerate(str(round(ms))):
            for row, bits in enumerate(DIGITS[int(digit)]):
                for bit in range(3):
                    if int(bits) & (4 >> bit):
                        for dy in range(3):
                            line = y + h + 4 + row * 3 + dy
                            col = x + 6 + j * 12 + bit * 3
                            start = (line * width + col) * 3
                            rgb[start : start + 9] = b"\xff" * 9
    raw = ["ffmpeg", "-v", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s"]
    output([*raw, f"{width}x{height}", "-i", "-", path], input=rgb)


def extract(movie):
    folder = movie.with_suffix("")
    folder.mkdir()
    probe = [
        "ffprobe",
        "-v",
        "error",
        "-select_streams",
        "v:0",
        "-of",
        "json",
        "-show_entries",
    ]
    fields = "stream=width,height:frame=best_effort_timestamp_time"
    data = json.loads(output([*probe, fields, movie]))
    pts = timestamps(data["frames"])
    stream = data["streams"][0]
    ratio = stream["width"] / stream["height"]
    cols, w = (6, 212) if ratio < 1 else (3, 484)
    h = round(w / ratio)
    per_page = cols * (1550 // (h + 24))
    # Keep the demuxer time base: adjacent VFR pictures can round to the same encoder tick.
    video = ["-map", "0:v:0", "-fps_mode", "passthrough", "-enc_time_base", "demux"]
    full = [*video, "-q:v", "3", folder / "%04d.jpg"]
    small = [
        *video,
        "-vf",
        f"scale={w}:{h}",
        "-pix_fmt",
        "rgb24",
        "-f",
        "rawvideo",
        "-",
    ]
    pixels = output(["ffmpeg", "-v", "error", "-i", movie, *full, *small])
    size = w * h * 3
    if len(pixels) != len(pts) * size or len(list(folder.glob("*.jpg"))) != len(pts):
        raise RuntimeError(f"Frame/PTS mismatch: {movie}")
    pages, changed, frames = [], [], []
    previous = None
    for index, ms in enumerate(pts):
        frame = pixels[index * size : (index + 1) * size]
        sample = frame[::79]
        # Ignore codec shimmer. Compare to the last included frame so fades accumulate.
        if (
            previous is None
            or sum(abs(a - b) for a, b in zip(previous, sample)) > len(sample) * 0.35
        ):
            changed.append(index + 1)
            frames.append((ms, frame))
            previous = sample
        if len(frames) == per_page or (frames and index == len(pts) - 1):
            page = f"{folder.name}-{len(pages) + 1}.png"
            sheet(movie.parent / page, frames, w, h, cols)
            pages.append(page)
            frames = []
    (folder / "frames.json").write_text(json.dumps({"ms": pts, "on_sheets": changed}))
    return {
        "movie": movie.name,
        "frames": f"{folder.name}/frames.json",
        "sheets": pages,
        "frame_count": len(pts),
        "last_pts_ms": pts[-1],
    }


class Journey:
    def __init__(self, command, folder, info):
        self.command = command
        self.folder = folder
        self.info = info
        self.steps = []
        self.nodes = []
        self.companion_first = False

    def shell(self, command):
        return output(self.command + ["shell", command], text=True).strip()

    def wait(self, *labels, seconds=12, hosted=None):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            xml = self.shell(
                "rm -f /data/local/tmp/autobahn.xml && uiautomator dump --windows /data/local/tmp/autobahn.xml >/dev/null && cat /data/local/tmp/autobahn.xml"
            )
            if not xml.endswith("</displays>"):
                continue
            root = ET.fromstring(xml)
            # Focus can move to a hosted app. Never use its display-relative bounds on the phone.
            self.nodes = []
            for node in root.findall("./display[@id='0']//node"):
                if node.get("package") != PACKAGE:
                    continue
                names = tuple(
                    filter(
                        None,
                        (node.get(k) for k in ("text", "content-desc", "resource-id")),
                    )
                )
                box = tuple(map(int, re.findall(r"-?\d+", node.get("bounds"))))
                if names and box[2] > box[0] and box[3] > box[1]:
                    self.nodes.append((names, box))
            if (
                hosted
                and root.find(f"./display[@id!='0']//node[@package='{hosted}']") is None
            ):
                continue
            for label in labels:
                if find(self.nodes, label):
                    return label
        self.missing((labels, hosted) if hosted else labels)

    def missing(self, target):
        raise RuntimeError(
            f"{self.folder}: missing {target!r}; visible: {[n for n, _ in self.nodes]}"
        )

    def box(self, label):
        return find(self.nodes, label) or self.missing(label)

    def point(self, target):
        if not isinstance(target, str):
            return target
        box = self.box(target)
        x, y = center(box)
        # Headfake puts its floating Back button over the outside half of the left edge.
        if target == "Undo" and box[0] == 0:
            x = box[2] * 4 // 5
        return x, y

    def open_settings(self):
        """Wait for the shortcut to stand still. Older builds used Autobahn’s launcher icon."""
        deadline = time.monotonic() + 12
        last = None
        while (left := deadline - time.monotonic()) > 0:
            shortcut = self.wait("Car connection", "Autobahn", seconds=left)
            if self.box(shortcut) == last:
                if not self.companion_first:
                    return self.step("settings", "Autobahn", SETTINGS)
                self.step("companion", shortcut, OPEN_PHONE)
                return self.step("settings", "Settings", SETTINGS)
            last = self.box(shortcut)
        raise RuntimeError(f"{self.folder}: the Autobahn icon kept moving")

    def shot(self, name):
        path = self.folder / f"{name}.png"
        path.write_bytes(output(self.command + ["exec-out", "screencap", "-p"]))
        return path.name

    def step(
        self,
        name,
        target,
        expect,
        *,
        then=None,
        repeat=1,
        delay=0,
        hold=0,
        end=None,
        record=True,
        hosted=None,
    ):
        inputs = []
        for action in [target] * repeat + [then]:
            if action is None:
                continue
            if action == "KEY_BACK":
                inputs.append("input keyevent BACK")
            else:
                x, y = self.point(action)
                if hold:
                    x2, y2 = end or (x, y)
                    inputs.append(f"input swipe {x} {y} {x2} {y2} {hold}")
                else:
                    inputs.append(f"input tap {x} {y}")
        print(self.folder.name, name, inputs, flush=True)
        entry = {"step": name, "target": target, "inputs": inputs, "delay_ms": delay}
        self.steps.append(entry)
        if record:
            remote = f"/data/local/tmp/autobahn-{self.folder.name}.mp4"
            duration = math.ceil(
                1.35
                + ((len(inputs) - 1) * (delay + 60) + hold) / 1000
                + 0.26 * self.info["scale"]
                + (3 if hosted else 0)
            )
            recorder = subprocess.Popen(
                self.command
                + ["shell", "screenrecord", "--time-limit", str(duration), remote]
            )
            # Leave a lead-in for the encoder and a still comparison frame.
            time.sleep(0.4)
        start = time.monotonic()
        try:
            if len(inputs) > 1:
                # Same guest clock for each input, including actual shell overhead (10 ms resolution).
                batch = [f"cat /proc/uptime && {cmd}" for cmd in inputs]
                times = self.shell(f" && sleep {delay / 1000} && ".join(batch))
                stamps = [float(line.split()[0]) for line in times.splitlines()]
                entry["command_offsets_ms"] = [
                    round((t - stamps[0]) * 1000) for t in stamps
                ]
            else:
                self.shell(inputs[0])
            entry["input_ms"] = round((time.monotonic() - start) * 1000)
            entry["arrived"] = self.wait(
                *([expect] if isinstance(expect, str) else expect), hosted=hosted
            )
            entry["elapsed_ms"] = round((time.monotonic() - start) * 1000)
            entry["shot"] = self.shot(name)
        finally:
            if record:
                if recorder.wait(timeout=duration + 10):
                    raise RuntimeError(f"screenrecord failed: {name}")
                movie = self.folder / f"{name}.mp4"
                output(self.command + ["pull", remote, str(movie)])
                self.shell(f"rm {remote}")
                entry.update(extract(movie))
        return entry["arrived"]

    def run(self, name, journey):
        folder = self.folder
        self.folder = folder / name
        self.folder.mkdir(parents=True)
        self.steps = []
        try:
            journey(self)
        finally:
            taps = sum(" tap " in cmd for step in self.steps for cmd in step["inputs"])
            (self.folder / "summary.json").write_text(
                json.dumps(
                    dict(self.info, journey=name, taps=taps, steps=self.steps), indent=2
                )
                + "\n"
            )
            self.folder = folder


def setup(j):
    """A first run on this device, then Clock and Files beside each other."""
    if j.shell(f"pm clear {PACKAGE}") != "Success":
        raise RuntimeError("Could not reset Autobahn on emulator")
    j.shell(f"am start -W -n {PACKAGE}/.MainActivity")
    # After App windows connects, RC2 goes straight to the empty dashboard's app picker.
    j.companion_first = j.wait(OPEN_PHONE, "Clock", seconds=30) == OPEN_PHONE
    j.shot("start")
    if j.companion_first:
        j.step("open-phone", OPEN_PHONE, "Clock", record=False)
    for name, pkg in HOSTED.items():
        if name != "Clock":
            j.step("apps", "Apps", SETS, record=False)
        # The Apps button is visible throughout the zoom. Wait for the divider before looking for Keep.
        j.step("open-" + name, name, "Apps" if name == "Clock" else HOME, hosted=pkg, record=False)
        if find(j.nodes, "Put " + name + " away"):
            j.step("sets-" + name, "Apps", "Keep in set", record=False)
            j.step("keep-" + name, "Keep in set", SETS, record=False)
            j.step("kept-" + name, "Close", HOME, hosted=pkg, record=False)
        elif find(j.nodes, "Keep in set"):
            # Older builds offered Keep directly above the app.
            j.step("keep-" + name, "Keep in set", HOME, hosted=pkg, record=False)
    j.wait(HOME)


def apps(j):
    for name, action in (("close", "Close"), ("system", "KEY_BACK"), ("set", "Files and Clock, here now")):
        j.step("open-" + name, "Apps", SETS)
        if isinstance(action, str) and action.endswith("here now") and not find(j.nodes, action):
            action = "Clock and Files, here now"
        j.step(name, action, HOME)


def interrupt(j):
    # The two buttons share a place, so one point is Apps and Close in turn.
    point = j.point("Apps")
    scale = j.info["scale"]
    j.step("close-opening", point, HOME, then=point, delay=round(75 * scale))
    j.step("open", point, SETS)
    j.step("reopen", point, SETS, then=point, delay=35)
    j.step("mid-close", point, SETS, then=point, delay=round(65 * scale))
    j.step("reset", point, HOME)
    j.step("double", point, HOME, then=point, delay=60)
    j.step("burst", point, SETS, repeat=5, delay=75)
    j.step("finish", point, HOME)


def sets(j):
    j.step("apps", "Apps", SETS)
    j.step("new", SETS, "Pick an app")
    j.step("alone", "Files, open", "Last set", hosted=HOSTED["Files"])
    j.step("last", "Last set", HOME, hosted=HOSTED["Clock"])
    if j.info["display"] != "phone":
        # Along the edge, a little less than the display is high: to the next set, and back.
        x = j.point("Last set")[0]
        h = j.info["size"][1]
        for name, a, b, expect in (("next", 0.8, 0.25, "Undo"), ("previous", 0.25, 0.8, HOME)):
            j.step(name, (x, round(h * a)), HOME if expect == HOME else "Last set", hold=300, end=(x, round(h * b)))
    j.step("list", "Apps", SETS)
    j.step("open-apps", "Open", "Close Files")


def panels(j):
    def status():
        j.wait("Apps")
        return next((n for names, _ in j.nodes for n in names if n.endswith(", Notifications")), None) or j.missing("the time")

    j.step("center", status(), "Set up notifications")
    j.step("center-back", "KEY_BACK", HOME)
    j.step("again", status(), "Set up notifications")
    j.step("outside", "Outside the panel", HOME)


def settings(j):
    j.step("apps", "Apps", SETS)
    j.open_settings()
    j.step("display", "Display", "Theme")
    destination = OPEN_PHONE if j.companion_first else HOME
    if j.step("back", "KEY_BACK", [SETTINGS, destination]) == SETTINGS:
        j.step("back-again", "KEY_BACK", destination)
    if j.companion_first:
        j.step(
            "interrupt-settings", "Settings", OPEN_PHONE,
            then="KEY_BACK", delay=round(75 * j.info["scale"]),
        )
        j.step("open-phone", OPEN_PHONE, HOME, hosted=HOSTED["Clock"])
        j.wait(HOME, hosted=HOSTED["Files"])


def layout(j):
    x, y = j.point(HOME)
    w = j.info["size"][0]
    j.step("resize", HOME, HOME, hold=450, end=(x + (w - x) // 3, y))
    if j.point(HOME)[0] <= x:
        raise RuntimeError("The line did not move right")
    grip = j.point(HOME)
    j.step("arrange", HOME, "Done arranging")
    if find(j.nodes, "Next size"):
        j.step("size", "Next size", "Next size")
        grip = j.point("Next size")
        arranging = "Next size"
    else:
        arranging = "Done arranging"
        j.step("toggle", grip, HOME)
        j.step("again", HOME, arranging)
    # One window onto the lower part of the other, and back with Undo.
    j.step("under", "Move Files", "Undo", hold=450, end=(j.point("Move Clock")[0], round(j.info["size"][1] * 0.9)))
    j.step("undo", "Undo", arranging)
    j.step("done", "KEY_BACK", HOME)
    if j.point(HOME) != grip:
        raise RuntimeError("Undo didn't restore the divider. Check whether Undo expired before the tap.")


def car(j):
    # screenrecord only accepts physical display IDs. Mirror the private display like headunit.py,
    # but use its reply parser only: its USB selection and install paths aren't appropriate here.
    from headunit import parse_reply

    session = secrets.token_hex(16)

    def send(op, value="none"):
        return parse_reply(
            j.shell(
                f"am broadcast --receiver-foreground -n {PACKAGE}/.developer.DeskReceiver "
                f"--es session {session} --es op {op} --es value {value} --ei fps 30"
            )
        )

    try:
        send("start", "wide")
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            reply = send("pulse", "unknown")
            if reply:
                break
            time.sleep(0.25)
        else:
            raise RuntimeError("No simulated display")
        display = reply[0]
        if (display.width, display.height) != (1744, 720):
            raise RuntimeError(f"Unexpected car picture: {display}")
        # A fresh simulated car may ask whether it can show personal information while locked.
        if j.wait("Don't allow", "Apps") == "Don't allow":
            x, y = j.point("Don't allow")
            j.shell(f"input tap {x} {y}")
            j.wait("Apps")
        if (send("pulse", "unknown") or (None,))[0] != display:
            raise RuntimeError("Simulated display changed before capture")
        record_pair(j, display)
        if (send("pulse", "unknown") or (None,))[0] != display:
            raise RuntimeError("Simulated display changed")
    finally:
        send("stop")
    for entry in j.steps:
        entry.update(extract(j.folder / (entry["step"] + ".mp4")))
    if len(json.loads((j.folder / j.steps[0]["frames"]).read_text())["on_sheets"]) < 3:
        raise RuntimeError(
            "No car movement captured; inspect the car movie and where Apps is"
        )


def record_pair(j, display):
    serial = j.command[2]
    movie = j.folder / "car.mp4"
    remote = "/data/local/tmp/autobahn-phone.mp4"
    crop = f"{display.width}:{display.height}:{display.x}:{display.y}"
    args = [
        "scrcpy",
        "-s",
        serial,
        "--no-control",
        "--no-audio",
        "--no-playback",
        f"--display-id={display.number}",
        f"--crop={crop}",
        "--time-limit=7",
        f"--record={movie}",
    ]
    # Even scrcpy's discovery commands must use the selected emulator, never its default adb.
    with tempfile.TemporaryDirectory(dir=j.folder) as tmp:
        proxy = Path(tmp) / "scoped-adb"
        proxy.write_text(f"""#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
import os, sys
cmd = {adb(serial)!r}
args = sys.argv[1:]
if args[:2] == cmd[1:]:
    args = args[2:]
elif args not in (['start-server'], ['devices', '-l'], ['devices']):
    sys.exit('Refusing unscoped scrcpy command')
if 'kill-server' in args:
    sys.exit('Refusing server shutdown')
os.execvp('adb', cmd + args)
""")
        proxy.chmod(0o700)
        with subprocess.Popen(args, env={**os.environ, "ADB": str(proxy)}) as mirror:
            deadline = time.monotonic() + 6
            while not movie.exists():
                if mirror.poll() is not None or time.monotonic() > deadline:
                    mirror.terminate()
                    raise RuntimeError("Car recorder did not start")
                time.sleep(0.1)
            with subprocess.Popen(
                j.command + ["shell", "screenrecord", "--time-limit", "6", remote]
            ) as phone:
                # Private car windows aren't in uiautomator. Apps is the last place on the edge, at the left.
                tap = f"input -d {display.number} tap {display.x + 72} {display.y + display.height - 52}"
                time.sleep(0.65)
                start = time.monotonic()
                j.shell(tap)
                time.sleep(1.8)
                during = j.shot("phone-during")
                time.sleep(max(0, 2.5 - (time.monotonic() - start)))
                j.shell(tap)
                j.steps.extend(
                    [
                        {
                            "step": "car",
                            "inputs": [tap, tap],
                            "input_ms": round((time.monotonic() - start) * 1000),
                            "crop": crop,
                        },
                        {"step": "phone", "inputs": [], "shot": during},
                    ]
                )
                if phone.wait(timeout=10) or mirror.wait(timeout=10):
                    raise RuntimeError("Simultaneous car/phone capture failed")
    j.steps[1]["after"] = j.shot("phone-after")
    output(j.command + ["pull", remote, j.folder / "phone.mp4"])
    j.shell("rm " + remote)


def divider(j):
    if j.info["display"] != "wide":
        raise ValueError("The divider throws are calibrated for --display wide")
    apps = HOSTED
    seam = HOME

    def processes():
        pids = {name: j.shell("pidof " + pkg) for name, pkg in apps.items()}
        if not all(pids.values()):
            raise RuntimeError(pids)
        return pids

    initial = processes()
    scale = j.info["scale"]

    # Each swipe is a continuous DOWN, MOVE stream, UP. Batch on the guest to
    # catch the moving grip without a host round trip or an accessibility dump.
    def throw(name, strokes):
        x, y = j.point(seam)
        cmds = []
        for pause, start, end, ms in strokes:
            if pause:
                cmds.append(f"sleep {pause * scale / 1000}")
            cmds.append(f"input swipe {x + start} {y} {x + end} {y} {ms}")
        print(j.folder.name, name, cmds, flush=True)
        entry = dict(step=name, inputs=cmds, before=initial, start=x)
        j.steps.append(entry)
        remote = f"/data/local/tmp/divider-{name}.mp4"
        duration = math.ceil(
            2
            + sum(ms + pause * scale for pause, _, _, ms in strokes) / 1000
            + scale * 0.75
        )
        recorder = subprocess.Popen(
            j.command
            + [
                "shell",
                "screenrecord",
                "--bit-rate",
                "16000000",
                "--time-limit",
                str(duration),
                remote,
            ]
        )
        try:
            time.sleep(0.45)
            entry["uptime"] = j.shell(
                " && ".join("cat /proc/uptime && " + c for c in cmds)
            )
        finally:
            if recorder.wait(timeout=duration + 10):
                raise RuntimeError("screenrecord failed")
            movie = j.folder / (name + ".mp4")
            output(j.command + ["pull", remote, str(movie)])
            j.shell("rm " + remote)
            entry.update(extract(movie))
        for pkg in apps.values():
            j.wait(seam, hosted=pkg)
        entry.update(after=processes(), end=j.point(seam)[0], shot=j.shot(name))
        if entry["after"] != initial:
            raise RuntimeError("Hosted process changed")

    throw("slow", [(0, 0, 150, 1250)])
    throw("flick", [(0, 0, -136, 112)])
    throw("reverse", [(0, 0, 122, 118), (22, 163, -10, 165), (22, -48, 115, 155)])
    throw("rapid", [(0, 0, -94, 100), (22, -118, -16, 102), (22, 6, -115, 110)])
    throw("limit", [(0, 0, 1600 - j.point(seam)[0], 950)])
    # From the right stop, catch at half while the app is changing its real size.
    half = 956 - j.point(seam)[0]
    throw("resize", [(0, 0, half + 60, 480), (430, half, half + 150, 280)])


JOURNEYS = {
    f.__name__: f
    for f in (apps, interrupt, sets, panels, settings, layout, divider, car)
}


@contextmanager
def restore(shell):
    original = {}
    for key in ("size", "density"):
        match = re.search(r"Override .*: (\S+)", shell(f"wm {key}"))
        original[f"wm {key}"] = match[1] if match else "reset"
    original["cmd uimode night"] = shell("cmd uimode night").split()[-1]
    keys = (
        "system font_scale",
        "system screen_off_timeout",
        "global animator_duration_scale",
    )
    values = {k: shell("settings get " + k) for k in keys}
    try:
        yield
    finally:
        for k, value in reversed(values.items()):
            shell(
                "settings delete " + k
                if value == "null"
                else f"settings put {k} {value}"
            )
        for cmd, value in original.items():
            shell(f"{cmd} {value}")
        shell("rm -f /data/local/tmp/autobahn.xml")


def capture(args, folder):
    digest = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    folder.mkdir(parents=True, exist_ok=True)
    with emulator(args, folder) as command:
        shell = Journey(command, folder, {}).shell
        with restore(shell):
            shell(
                "settings put system screen_off_timeout 2147483647 && input keyevent WAKEUP && wm dismiss-keyguard"
            )
            output(command + ["install", "-r", str(args.apk.resolve())])
            path = shell("pm path " + PACKAGE).splitlines()[0].removeprefix("package:")
            shell(
                f"CLASSPATH={shlex.quote(path)} app_process / {PACKAGE}.windows.companion.CompanionMain"
            )
            shell(
                f"settings put system font_scale {args.font} && cmd uimode night {args.night}"
            )
            for display in args.display:
                w, h, dpi = DISPLAYS[display]
                shell(f"wm size {w}x{h} && wm density {dpi}")
                for scale in args.scale:
                    shell(f"settings put global animator_duration_scale {scale}")
                    info = {
                        "sha256": digest,
                        "display": display,
                        "size": [w, h],
                        "dpi": dpi,
                        "scale": scale,
                        "night": args.night,
                        "font": args.font,
                    }
                    j = Journey(command, folder / display / f"{scale:g}x", info)
                    for i, name in enumerate(args.journeys):
                        if not i or name in ("sets", "layout"):
                            j.run("setup-" + name, setup)
                        j.run(name, JOURNEYS[name])


def run_name(value):
    if not re.fullmatch(r"[A-Za-z0-9_-]+", value):
        raise argparse.ArgumentTypeError("Use a simple run name")
    return ROOT / value


def compare(runs):
    rows = {}
    for run in runs:
        summaries = sorted(run.glob("*/*/*/summary.json"))
        if not summaries:
            raise ValueError(f"No journeys in {run}")
        for path in summaries:
            info = json.loads(path.read_text())
            journey = path.parent.relative_to(run)
            for step in info["steps"]:
                key = f"{journey} / {step['step']}"
                base = path.parent.relative_to(ROOT)
                links = [
                    f'<a href="{base}/summary.json">{info["taps"]} journey taps</a>'
                ]
                if "movie" in step:
                    links.append(f'<a href="{base}/{step["movie"]}">movie</a>')
                images = [step["shot"]] if "shot" in step else []
                images.extend(step.get("sheets", []))
                rows.setdefault(key, {})[run] = " · ".join(links) + "".join(
                    f'<a href="{base}/{image}"><img loading="lazy" src="{base}/{image}"></a>'
                    for image in images
                )
    report = ROOT / ("-vs-".join(r.name for r in runs) + ".html")
    title = " vs ".join(r.name for r in runs)
    doc = [
        f"<!doctype html><meta charset=utf-8><title>{title}</title>",
        "<style>body{font:16px system-ui}section{display:flex;gap:1em}div{flex:1;min-width:0}",
        "img{display:block;width:100%;max-height:95vh;object-fit:contain;margin-top:1em}</style>",
        f"<h1>{title}</h1>Frame labels: ms from first video frame. Click to enlarge.",
    ]
    for key, cells in rows.items():
        doc.append(f"<h2>{html.escape(key)}</h2><section>")
        for run in runs:
            doc.append(f"<div>{run.name} · {cells.get(run, 'Not captured')}</div>")
        doc.append("</section>")
    report.write_text("\n".join(doc))
    print(report)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(required=True)
    run = commands.add_parser(
        "run", help="Installs the APK and clears Autobahn data on the emulator"
    )
    run.add_argument("folder", type=run_name)
    run.add_argument("apk", type=Path)
    run.add_argument("journeys", nargs="+", choices=JOURNEYS)
    run.add_argument("--display", choices=DISPLAYS, nargs="+", default=["wide"])
    run.add_argument("--scale", type=float, nargs="+", default=[1])
    run.add_argument("--night", choices=["yes", "no"], default="no")
    run.add_argument("--font", type=float, default=1.0)
    target = run.add_mutually_exclusive_group()
    target.add_argument("--avd", default="headfake")
    target.add_argument(
        "--serial", help="Attach to a disposable emulator instead of booting"
    )
    run.add_argument("--port", type=int, default=5582)
    view = commands.add_parser(
        "compare", help="Write a local HTML contact sheet report"
    )
    view.add_argument("runs", type=run_name, nargs="+")
    args = parser.parse_args()
    if hasattr(args, "runs"):
        return compare(args.runs)
    if "car" in args.journeys and max(args.scale) > 5:
        parser.error("Use at most 5x for the timed car recording")
    if "layout" in args.journeys and (
        args.journeys[-1] != "layout" or "phone" in args.display
    ):
        parser.error("Run layout last, on a landscape display")
    if not all(0 < s <= 10 for s in args.scale) or not 0 < args.font <= 3:
        parser.error("Use animation scales in (0,10] and font in (0,3]")
    capture(args, args.folder)


if __name__ == "__main__":
    main()
