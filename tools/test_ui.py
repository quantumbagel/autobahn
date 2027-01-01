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

    def test_settings_are_pressed_once_the_icon_stands_still(self):
        j = ui.Journey(ui.adb("emulator-5554"), ui.ROOT, {})
        def screen(x):
            icon = f'<node package="{ui.PACKAGE}" text="Autobahn" bounds="[{x},142][{x + 100},242]"/>'
            return f'<displays><display id="0">{icon}</display></displays>'
        j.shell = Mock(side_effect=[screen(327), screen(231), screen(231)])
        j.step = Mock()
        j.open_settings()
        self.assertEqual(j.point("Autobahn"), (281, 192))
        j.step.assert_called_once_with("settings", "Autobahn", ui.SETTINGS)

    def test_companion_opens_dashboard_and_returns_from_settings(self):
        j = ui.Journey(ui.adb("emulator-5554"), ui.ROOT, {"scale": 1})
        phone = "Open on this phone"

        def screen(label, extra=""):
            node = f'<node package="{ui.PACKAGE}" text="{label}" bounds="[10,20][40,60]"/>'
            return f'<displays><display id="0">{node}</display>{extra}</displays>'

        files = f'<display id="2"><node package="{ui.HOSTED["Files"]}"/></display>'
        j.shell = Mock(
            side_effect=[
                "Success", "", screen(phone), screen(ui.HOME), screen("Autobahn"), screen("Autobahn"),
                screen(ui.HOME, files),
            ]
        )
        j.shot = Mock()
        j.step = Mock(return_value=ui.SETTINGS)
        ui.setup(j)
        self.assertEqual(j.step.call_args_list[0].args[1:3], (phone, "Clock"))
        j.step.reset_mock()
        ui.settings(j)
        taps = [step.args[1:3] for step in j.step.call_args_list]
        self.assertIn(("Autobahn", phone), taps)
        self.assertIn(("Settings", ui.SETTINGS), taps)
        self.assertIn(("KEY_BACK", phone), taps)
        self.assertEqual(taps[-1], (phone, ui.HOME))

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
