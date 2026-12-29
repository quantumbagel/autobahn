# SPDX-License-Identifier: GPL-3.0-or-later
import unittest
from unittest.mock import Mock

import ui


class RecorderTest(unittest.TestCase):
    def test_no_unscoped_or_physical_adb(self):
        self.assertEqual(ui.adb("emulator-5554"), ["adb", "-s", "emulator-5554"])
        for serial in (
            "",
            "tablet",
            "emulator-",
            "emulator-5554 -d",
            "emulator-5554\n",
        ):
            with self.subTest(serial=serial), self.assertRaises(ValueError):
                ui.adb(serial)

    def test_target_is_exact_across_text_description_and_id(self):
        tile = (0, 10, 50, 80)
        button = (60, 10, 90, 80)
        nodes = [
            (("Settings",), tile),
            (("Autobahn settings", "settings_button"), button),
        ]
        self.assertEqual(ui.find(nodes, "Settings"), tile)
        self.assertEqual(ui.find(nodes, "Autobahn settings"), button)
        self.assertEqual(ui.find(nodes, "settings_button"), button)
        self.assertIsNone(ui.find(nodes, "settings"))

    def test_virtual_window_confirms_launch_but_cannot_supply_phone_tap(self):
        j = ui.Journey(ui.adb("emulator-5554"), ui.ROOT, {})
        phone = f'<display id="0"><node package="{ui.PACKAGE}" text="Home" bounds="[10,20][40,60]"/></display>'
        pane = '<display id="2"><node package="clock" text="Home" bounds="[0,0][10,10]"/></display>'
        j.shell = Mock(
            side_effect=[
                f"<displays>{phone}</displays>",
                f"<displays>{pane}{phone}</displays>",
            ]
        )
        self.assertEqual(j.wait("Home", hosted="clock"), "Home")
        self.assertEqual(j.shell.call_count, 2)
        self.assertEqual(j.point("Home"), (25, 40))

    def test_irregular_pts_stay_paired_with_decoded_frames(self):
        frames = [
            {"best_effort_timestamp_time": t}
            for t in ("4.200000", "4.213111", "4.680000")
        ]
        self.assertEqual(ui.timestamps(frames), [0, 13.111, 480])
        with self.assertRaises(ValueError):
            ui.timestamps(frames[::-1])


if __name__ == "__main__":
    unittest.main()
