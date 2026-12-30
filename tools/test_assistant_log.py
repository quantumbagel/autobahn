# SPDX-License-Identifier: GPL-3.0-or-later
import contextlib
import io
import stat
import tarfile
import tempfile
import unittest
from pathlib import Path

import assistant_log as log

RECORDING = Path(__file__).parent / "testdata/assistant-log.jsonl"


def tar(*files):
    data = io.BytesIO()
    with tarfile.open(fileobj=data, mode="w") as out:
        for name, text, kind in files:
            entry = tarfile.TarInfo(name)
            entry.size, entry.type, entry.linkname = len(text), kind, "/etc/passwd"
            out.addfile(entry, io.BytesIO(text))
    return data.getvalue()


class TimelineTest(unittest.TestCase):
    def setUp(self):
        self.text = log.show([RECORDING])
        self.turns = self.text.split("── turn ")
        self.summary = self.text.split("SUMMARY")[1]

    def test_it_asked_before_it_sent_and_the_screen_shows_what_came_of_it(self):
        sent = self.turns[1]
        steps = ["❓ send_message: “Send \"test\" in ChatterBox.", "❗ approved, by screen", "− test | Send", "+ Delivered"]
        self.assertEqual(steps, sorted(steps, key=sent.index))
        self.assertIn("cut off (stopped): 35 of 85 characters were heard", sent)

    def test_why_a_reply_was_empty_and_that_it_went_in_circles(self):
        self.assertIn("SEEN 2 TIMES BEFORE", self.turns[2])
        self.assertIn("STOPPED by stop", self.turns[2])
        self.assertIn("NOTHING WAS SAID OR SHOWN", self.turns[2])
        self.assertIn("⏳ 8.0 s", self.turns[2])
        self.assertIn("turn 2: stopped by stop, after 5 calls", self.summary)
        self.assertIn("back to a screen of com.example.podcatch", self.summary)

    def test_which_touch_it_was_and_what_the_model_could_not_see(self):
        self.assertIn("clicked seen by accessibility", self.turns[3])
        self.assertIn("manual_takeover", self.turns[3])
        self.assertIn("not kept, a screen with a payment field", self.turns[4])
        self.assertIn("THE MODEL DOESN'T GET THE WORDS ON THE SCREEN", self.turns[6])
        self.assertIn("handled by the phone", self.turns[7])
        self.assertNotIn("swordfish", RECORDING.read_text())

    def test_the_summary_says_what_failed_and_what_was_not_set_up(self):
        for line in ("1 stopped", "1 provider_failed", "script_exhausted", "searching the web: No web search service is set up", "apps: switch"):
            self.assertIn(line, self.summary)

    def test_requests_sent_before_the_words_were_final_are_told_and_counted(self):
        timeline = log.Timeline()
        told = [timeline.on_early({"used": True, "ahead_ms": 900}), timeline.on_early({"used": False, "why": "went_on", "words": "play the first"})]
        self.assertIn("0.9 s before", told[0])
        self.assertIn("thrown away (went on)", told[1])
        self.assertIn("asked early: 1 used, 1 thrown away", timeline.summary())

    def test_everything_is_there_when_asked_for(self):
        self.assertIn('"look"', log.show([RECORDING], full=True))
        self.assertNotIn('"look"', self.text)

    def test_a_cut_last_line_and_an_unknown_kind_are_no_problem(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "20261230-120000-a-c1.jsonl"
            path.write_text(RECORDING.read_text() + '{"at":1,"up":1,"what":"newer","x":3}\n{"at":17986', encoding="utf-8")
            shown = log.show([path])
        self.assertIn("newer: x=3", shown)
        self.assertIn("1 lines can't be read", shown)


class FolderTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.outside = Path(folder.name)
        self.folder = self.outside / "log"

    def test_only_recordings_and_their_pictures_come_in_and_only_their_owner_reads_them(self):
        one = "20261230-120000-a-c1"
        data = tar(
            (f"./{one}.jsonl", b"{}\n", tarfile.REGTYPE), (f"./{one}/1.png", b"x", tarfile.REGTYPE),
            ("../out.jsonl", b"x", tarfile.REGTYPE), ("/tmp/out.jsonl", b"x", tarfile.REGTYPE), ("a/b/c.jsonl", b"x", tarfile.REGTYPE),
            ("link.jsonl", b"", tarfile.SYMTYPE),
        )
        self.assertEqual(log.unpack(data, log.keep(self.folder)), 1)
        self.assertEqual(sorted(str(p.relative_to(self.outside)) for p in self.outside.rglob("*") if p.is_file()), [f"log/{one}.jsonl", f"log/{one}/1.png"])
        self.assertEqual(stat.S_IMODE(self.folder.stat().st_mode), 0o700)
        self.assertEqual(stat.S_IMODE((self.folder / f"{one}.jsonl").stat().st_mode), 0o600)
        self.assertEqual(log.delete(self.folder), 1)
        self.assertEqual(list(self.folder.iterdir()), [])

    def test_the_parts_of_a_long_conversation_are_one(self):
        self.assertEqual(log.choose(self.folder, str(RECORDING)), [RECORDING])
        self.folder.mkdir()
        for name in ("20261230-120000-a-c1.jsonl", "20261230-130000-a-c1.2.jsonl", "20261230-140000-a-c2.jsonl"):
            (self.folder / name).write_text(RECORDING.read_text())
        self.assertEqual([len(p) for p in log.conversations(self.folder).values()], [2, 1])
        self.assertEqual(log.listing(self.folder).count("turns"), 2)
        self.assertEqual(log.choose(self.folder, None)[0].name, "20261230-140000-a-c2.jsonl")
        self.assertEqual(len(log.choose(self.folder, "a-c1")), 2)
        with self.assertRaises(RuntimeError):
            log.choose(self.folder, "a-c")
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(log.show(log.choose(self.folder, "a-c1")).count("Example Tablet"), 1)


if __name__ == "__main__":
    unittest.main()
