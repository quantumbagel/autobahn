#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Open the debug dashboard's car display and drive its in-memory head unit from a Mac."""

import argparse
import os
import re
import secrets
import shutil
import subprocess
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from queue import Empty, Queue
from threading import Event, Thread

PACKAGE = "dev.quantumbagel.autobahn"
ERRORS = {
    "usb-active": "A USB car is connected. The simulator cannot take over.",
    "bench-active": "Another simulator is active. Stop it in Developer tools first.",
    "drive-active": "Stop the simulated drive in Developer tools first.",
    "real-automations": "Turn off “Run approved automations for real” in Developer tools first.",
    "session-ended": "The simulator ended on the tablet.",
    "locked": "Unlock the tablet before starting the simulator.",
}


def adb(*args):
    result = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=8)
    if result.returncode:
        raise RuntimeError(
            result.stderr.strip()
            or "ADB failed. Check USB debugging and the connected device."
        )
    return result.stdout


def select_device(listing, requested):
    devices = [line.split() for line in listing.splitlines() if len(line.split()) >= 2]
    online = [fields for fields in devices if fields[1] == "device"]
    if requested:
        if not any(row[0] == requested for row in online):
            raise RuntimeError("Requested device is not online. Check adb devices -l.")
        return requested
    wired = [
        row[0] for row in online if any(field.startswith("usb:") for field in row[2:])
    ]
    if len(wired) != 1:
        raise RuntimeError(
            "Connect one authorized USB device or select one with --serial from adb devices -l."
        )
    return wired[0]


@dataclass(frozen=True)
class Display:
    number: int
    width: int
    height: int
    x: int
    y: int


def parse_reply(output):
    match = re.search(r'data="desk:([^"\n]+)"', output)
    if not match:
        raise RuntimeError(
            "No response from Autobahn. Install the latest debug APK and unlock the device."
        )
    reply = match[1]
    if reply.startswith("error:"):
        raise RuntimeError(ERRORS.get(reply[6:], "Simulator: " + reply[6:]))
    if reply in ("starting", "stopped"):
        return None
    fields = reply.split(":")
    if (
        len(fields) not in (8, 11)
        or fields[0] != "ready"
        or fields[7] not in ("unknown", "park", "drive")
    ):
        raise RuntimeError("Unexpected simulator response.")
    screen = Display(*map(int, fields[1:6]))
    if (
        min(screen.number, screen.width, screen.height) <= 0
        or min(screen.x, screen.y) < 0
    ):
        raise RuntimeError("Invalid car display. Refusing to mirror the tablet.")
    stats = f"{int(fields[6])} frames sent · update APK for pacing stats"
    if len(fields) == 11:
        rate, count, p95 = map(int, fields[8:])
        gap = f"p95 {p95} ms" if p95 >= 0 else "sparse frames"
        stats = f"Encoder {rate} · receiver {count / 2:.1f} fps (2 s) · {gap}"
    return screen, fields[7], stats


def mirror_args(serial, screen, max_width, view_only):
    args = [
        "scrcpy",
        "-s",
        serial,
        f"--display-id={screen.number}",
        f"--crop={screen.width}:{screen.height}:{screen.x}:{screen.y}",
        "--no-audio",
        "--no-clipboard-autosync",
        "--no-power-on",
        "--window-title=Autobahn · Simulated car",
        "--window-x=40",
        "--window-y=200",
        f"--window-width={min(max_width, screen.width)}",
    ]
    if view_only:
        args.append("--no-control")
    else:
        args.extend(["--keyboard=disabled", "--mouse=sdk", "--mouse-bind=----"])
    return args


def run_session(args, width, commands, updates, closing):
    serial = select_device(adb("devices", "-l"), args.serial)
    if args.install:
        apk = (
            Path(__file__).resolve().parents[1]
            / "app/build/outputs/apk/debug/app-debug.apk"
        )
        if not apk.is_file():
            raise RuntimeError("Build the APK first: ./gradlew :app:assembleDebug")
        subprocess.run(
            ["adb", "-s", serial, "install", "-r", "-t", str(apk)],
            check=True,
            timeout=90,
        )
    session = secrets.token_hex(16)
    device = ("-s", serial, "shell")

    def send(operation, value="none"):
        return parse_reply(
            adb(
                *device,
                "am",
                "broadcast",
                "--receiver-foreground",
                "-n",
                PACKAGE + "/.developer.DeskReceiver",
                "--es",
                "session",
                session,
                "--es",
                "op",
                operation,
                "--es",
                "value",
                value,
                "--ei",
                "fps",
                str(args.fps),
            )
        )

    adb(*device, "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    player = None
    screen = None
    gear = "unknown"
    try:
        send("start", args.profile)
        deadline = time.monotonic() + 20
        while not closing.is_set():
            if player is not None and player.poll() is not None:
                if player.returncode:
                    raise RuntimeError(
                        "scrcpy exited with an error. See the terminal for details."
                    )
                return
            if time.monotonic() >= deadline:
                if player is None:
                    raise RuntimeError(
                        "No car display after 20 seconds. Check Developer tools on the tablet."
                    )
                return
            try:
                op, value = commands.get(timeout=0.7 if player else 0.25)
            except Empty:
                op, value = "pulse", gear
            if op == "pulse":
                gear = value
            status = send(op, value)
            if status is None:
                continue
            display, decision, stats = status
            if player is None:
                screen = display
                player = subprocess.Popen(
                    mirror_args(serial, display, width, args.view_only)
                )
                deadline = (
                    time.monotonic() + args.seconds if args.seconds else float("inf")
                )
            elif screen != display:
                raise RuntimeError(
                    "Car display changed. Restart the launcher to reconnect."
                )
            updates.put((decision, stats))
    finally:
        if player is not None and player.poll() is None:
            player.terminate()
            try:
                player.wait(timeout=3)
            except subprocess.TimeoutExpired:
                player.kill()
                player.wait()
        try:
            send("stop")
        except (RuntimeError, subprocess.TimeoutExpired) as exc:
            print(
                f"Stop: {exc} The tablet also expires abandoned sessions.",
                file=sys.stderr,
            )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--serial",
        default=os.getenv("ANDROID_SERIAL"),
        help="ADB device serial (default: sole USB device)",
    )
    parser.add_argument(
        "--profile",
        choices=("wide", "compact", "real"),
        default="wide",
        help="real simulates delayed video focus and has no Home key",
    )
    parser.add_argument(
        "--fps",
        type=int,
        choices=(30, 60),
        default=60,
        help="frame rate offered by the simulated receiver (default: 60); independent of scrcpy",
    )
    parser.add_argument(
        "--install",
        action="store_true",
        help="install the built debug APK first (restarts Autobahn and ends App windows)",
    )
    parser.add_argument(
        "--view-only", action="store_true", help="disable scrcpy mouse input"
    )
    parser.add_argument(
        "--seconds", type=int, help="close after this many seconds of mirroring"
    )
    args = parser.parse_args()
    if args.seconds is not None and args.seconds < 1:
        parser.error("--seconds must be positive")
    for tool in ("adb", "scrcpy"):
        if not shutil.which(tool):
            parser.error(f"{tool} not found on PATH")
    try:
        import tkinter as tk
        from tkinter import ttk
    except ImportError:
        parser.error("Tk is missing. Install python-tk for your Python version.")

    root = tk.Tk()
    root.title(f"Autobahn · {args.profile} simulator")
    root.resizable(False, False)
    root.geometry("+40+36")
    commands, updates, closing = Queue(), Queue(), Event()
    status = tk.StringVar(value="Connecting to the tablet…")
    box = ttk.Frame(root, padding=12)
    box.pack()
    speed = tk.IntVar(value=50)
    controls = []

    def button(col, title, action):
        item = ttk.Button(box, text=title, command=action, state="disabled")
        item.grid(row=0, column=col, padx=2)
        controls.append(item)

    button(0, "Park", lambda: commands.put(("pulse", "park")))
    button(1, "Drive", lambda: commands.put(("pulse", str(speed.get()))))
    tk.Scale(
        box,
        from_=0,
        to=160,
        resolution=5,
        variable=speed,
        orient="horizontal",
        length=180,
        label="Drive speed · km/h",
    ).grid(row=0, column=2, padx=10)
    for col, op in enumerate(("home", "back", "talk"), start=3):
        if op != "home" or args.profile != "real":
            button(col, op.title(), lambda op=op: commands.put((op, "none")))
    ttk.Button(box, text="Stop", command=closing.set).grid(row=0, column=6, padx=4)
    ttk.Label(box, textvariable=status).grid(
        row=1, column=0, columnspan=7, sticky="w", pady=(6, 0)
    )
    root.protocol("WM_DELETE_WINDOW", closing.set)
    width = min(
        root.winfo_screenwidth() - 80,
        int(
            (root.winfo_screenheight() - 280)
            * (5 / 3 if args.profile == "compact" else 1744 / 720)
        ),
    )
    errors = []

    def work():
        try:
            run_session(args, max(320, width), commands, updates, closing)
        except (RuntimeError, ValueError, OSError, subprocess.SubprocessError) as exc:
            errors.append(str(exc))

    worker = Thread(target=work)
    worker.start()

    def refresh():
        while not updates.empty():
            decision, stats = updates.get_nowait()
            hint = (
                "Select Park or Drive"
                if decision == "unknown"
                else "Set speed, then press Drive"
            )
            status.set(f"Simulated · {decision.title()} · {stats}    |    {hint}")
            for control in controls:
                control.configure(state="normal")
        if closing.is_set():
            status.set("Stopping…")
        if worker.is_alive():
            root.after(100, refresh)
        else:
            root.destroy()

    refresh()
    try:
        root.mainloop()
    finally:
        closing.set()
        worker.join()
    if errors:
        print(errors[0], file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
