"""Checks for score_trained.py: `python -m unittest tools/vibetracks/test_score_trained.py`."""

import json
import math
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import score_trained  # noqa: E402


def wave(steps, period=16, shift=0):
    """A stroke every [period] steps, as track levels 0-100."""
    return [int(round(50 + 50 * math.sin(2 * math.pi * (i - shift) / period))) for i in range(steps)]


def pressed(levels):
    """Track levels as a person would have pressed them out: 0-9."""
    return "".join(str(min(9, v * 9 // 100)) for v in levels)


class ScoreTrained(unittest.TestCase):

    def test_the_same_shape_scores_high(self):
        track = wave(400)
        row = score_trained.score_clip(track, pressed(track), 10, 0.6, 60)
        self.assertGreater(row["corr"], 0.95)
        self.assertEqual(row["lag_s"], 0.0)
        self.assertLess(row["mae"], 1.0)

    def test_a_late_hand_is_found_and_allowed_for(self):
        track = wave(400)
        late = pressed(wave(400, shift=4))  # the hand answers 200 ms after the picture
        row = score_trained.score_clip(track, late, 10, 0.6, 60)
        self.assertEqual(row["lag_s"], 0.2)
        self.assertGreater(row["corr"], 0.95)

    def test_buzzing_through_a_pause_shows_in_rest(self):
        hand = pressed(wave(200)) + "0" * 200
        rests = wave(200) + [0] * 200
        buzzes = wave(200) + [30] * 200
        good = score_trained.score_clip(rests, hand, 0, 0.6, 60)
        bad = score_trained.score_clip(buzzes, hand, 0, 0.6, 60)
        self.assertGreater(good["rest"], 0.95)
        self.assertLess(bad["rest"], 0.3)

    def test_only_pressed_out_steps_count(self):
        track = wave(400)
        hand = pressed(track[:100]) + "." * 300
        row = score_trained.score_clip(track, hand, 0, 0.6, 60)
        self.assertEqual(row["steps"], 100)
        self.assertIsNone(score_trained.score_clip(track, pressed(track[:20]) + "." * 380, 0, 0.6, 60))

    def test_reads_trainer_files_and_issue_bodies(self):
        with tempfile.TemporaryDirectory() as folder:
            trainer = os.path.join(folder, "trained.json")
            with open(trainer, "w") as f:
                json.dump({"clipa": {"creator": "x", "levels": "0123", "speeds": "hhhh"}}, f)
            issue = os.path.join(folder, "issue.md")
            with open(issue, "w") as f:
                f.write("### Tracks\n\n```trained clipb\n0055\n9900\n```\n\n```trained clipa\n9999\n```\n")
            whole = os.path.join(folder, "issue.json")
            with open(whole, "w") as f:
                json.dump({"number": 7, "body": "```trained clipc\n..12\n```"}, f)
            got = score_trained.read_trained([trainer, issue, whole])
        self.assertEqual(got, {"clipa": "9999", "clipb": "00559900", "clipc": "..12"})

    def test_two_track_files_are_compared(self):
        hand = pressed(wave(200)) + "0" * 200
        with tempfile.TemporaryDirectory() as folder:
            paths = []
            for name, tail in (("old.json", 30), ("new.json", 0)):
                path = os.path.join(folder, name)
                with open(path, "w") as f:
                    json.dump({"tracks": {"clip": {"levels": wave(200) + [tail] * 200}}}, f)
                paths.append(path)
            trained = os.path.join(folder, "trained.json")
            with open(trained, "w") as f:
                json.dump({"clip": {"levels": hand}}, f)
            self.assertEqual(score_trained.main(paths + ["--", trained]), 0)


if __name__ == "__main__":
    unittest.main()
