#!/usr/bin/env python3
"""Unit tests for next-version.py. Run: python3 scripts/test_next_version.py"""

import importlib.util
import pathlib
import unittest

_spec = importlib.util.spec_from_file_location(
    "next_version", pathlib.Path(__file__).with_name("next-version.py")
)
_module = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_module)
beta_version = _module.beta_version
next_snapshot = _module.next_snapshot
release_version = _module.release_version


class ReleaseVersionTest(unittest.TestCase):
    def test_no_tag_ships_pom_base(self):
        self.assertEqual("1.0.0", release_version("", "1.0.0-SNAPSHOT", "patch"))
        self.assertEqual("1.0.0", release_version("", "1.0.0-SNAPSHOT", "major"))

    def test_bumps_move_the_tag(self):
        self.assertEqual("1.0.1", release_version("1.0.0", "1.0.1-SNAPSHOT", "patch"))
        self.assertEqual("1.1.0", release_version("1.0.0", "1.0.1-SNAPSHOT", "minor"))
        self.assertEqual("2.0.0", release_version("1.4.2", "1.4.3-SNAPSHOT", "major"))

    def test_unknown_bump_dies(self):
        with self.assertRaises(SystemExit):
            release_version("1.0.0", "1.0.1-SNAPSHOT", "huge")


class BetaVersionTest(unittest.TestCase):
    def test_first_beta_for_each_bump(self):
        self.assertEqual("1.1.0-beta.1", beta_version("1.0.0", "minor", 0))
        self.assertEqual("1.0.1-beta.1", beta_version("1.0.0", "patch", 0))
        self.assertEqual("2.0.0-beta.1", beta_version("1.4.2", "major", 0))

    def test_counter_increments(self):
        self.assertEqual("1.1.0-beta.2", beta_version("1.0.0", "minor", 1))
        self.assertEqual("1.1.0-beta.10", beta_version("1.0.0", "minor", 9))

    def test_no_stable_tag_bases_on_zero(self):
        self.assertEqual("0.1.0-beta.1", beta_version("", "minor", 0))
        self.assertEqual("0.0.1-beta.1", beta_version("", "patch", 0))
        self.assertEqual("1.0.0-beta.1", beta_version("", "major", 0))

    def test_bad_inputs_die(self):
        with self.assertRaises(SystemExit):
            beta_version("1.0.0", "huge", 0)
        with self.assertRaises(SystemExit):
            beta_version("1.0.0", "minor", -1)


class NextSnapshotTest(unittest.TestCase):
    def test_snapshot_after_release(self):
        self.assertEqual("1.1.1-SNAPSHOT", next_snapshot("1.1.0"))
        self.assertEqual("1.0.2-SNAPSHOT", next_snapshot("1.0.1"))


if __name__ == "__main__":
    unittest.main()
