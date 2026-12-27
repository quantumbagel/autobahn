# SPDX-License-Identifier: GPL-3.0-or-later
import unittest
from queue import Queue
from threading import Event
from types import SimpleNamespace
from unittest.mock import patch

import headunit

LISTING = """List of devices attached
emulator-5554 device product:sdk_phone64_arm64
tablet device usb:1234 model:TestTablet
other unauthorized usb:4567
"""
READY = 'Broadcast completed: result=0, data="desk:ready:27:1744:720:88:180:13:park"'


class LauncherTest(unittest.TestCase):
    def test_selects_only_one_authorized_usb_device(self):
        self.assertEqual(headunit.select_device(LISTING, None), "tablet")
        self.assertEqual(
            headunit.select_device(LISTING, "emulator-5554"), "emulator-5554"
        )
        with self.assertRaises(RuntimeError):
            headunit.select_device(LISTING, "other")
        with self.assertRaises(RuntimeError):
            headunit.select_device(LISTING + "second device usb:7777\n", None)

    def test_private_display_crop_and_read_only_option(self):
        screen, decision, stats = headunit.parse_reply(READY)
        self.assertEqual(decision, "park")
        self.assertIn("13 frames sent", stats)
        args = headunit.mirror_args("tablet", screen, 1080, True)
        self.assertIn("--display-id=27", args)
        self.assertIn("--crop=1744:720:88:180", args)
        self.assertIn("--no-control", args)
        self.assertIn("--no-audio", args)
        self.assertIn("--no-clipboard-autosync", args)

    def test_receiver_rate_uses_recent_pictures_not_the_encoder_target(self):
        _, _, stats = headunit.parse_reply(READY.replace(":park", ":park:60:113:21"))
        self.assertIn("56.5 fps", stats)
        self.assertIn("p95 21 ms", stats)
        _, _, idle = headunit.parse_reply(READY.replace(":park", ":park:30:2:-1"))
        self.assertIn("sparse frames", idle)

    def test_never_falls_back_to_the_default_display(self):
        for reply in [
            READY.replace(":27:", ":0:"),
            "Broadcast completed: result=0",
            'data="desk:error:usb-active"',
        ]:
            with self.assertRaises(RuntimeError):
                headunit.parse_reply(reply)

    @patch("headunit.subprocess.Popen")
    @patch("headunit.adb")
    def test_window_close_stops_only_this_session(self, adb, popen):
        adb.side_effect = [
            LISTING,
            "",
            'data="desk:starting"',
            READY,
            'data="desk:stopped"',
        ]
        popen.return_value.poll.return_value = 0
        popen.return_value.returncode = 0
        options = SimpleNamespace(
            serial=None,
            install=False,
            profile="wide",
            fps=60,
            view_only=False,
            seconds=None,
        )
        commands = Queue()
        commands.put(("pulse", "park"))
        headunit.run_session(options, 1080, commands, Queue(), Event())
        broadcasts = [
            call.args for call in adb.call_args_list if "broadcast" in call.args
        ]
        self.assertEqual(
            [args[args.index("op") + 1] for args in broadcasts],
            ["start", "pulse", "stop"],
        )
        self.assertEqual(
            len({args[args.index("session") + 1] for args in broadcasts}), 1
        )
        self.assertEqual(broadcasts[0][broadcasts[0].index("fps") + 1], "60")
        popen.assert_called_once()


if __name__ == "__main__":
    unittest.main()
