#!/usr/bin/env python3
"""Regression coverage for the redesigned dashboard's nested disclosure."""
import unittest
from unittest.mock import patch
import live_adb_tools as tools


class DashboardDisclosureTest(unittest.TestCase):
    def test_closed_card_and_details_are_opened_once(self):
        with patch.object(tools, "find_on_home", side_effect=[
            ("Expand Shizuku server", "card"),
            ("Advanced details", "details"),
            ("Launch supervisor not yet observed", "status"),
        ]), patch.object(tools.ui, "tap") as tap:
            tools.open_shizuku_details()
            self.assertEqual([call.args[0] for call in tap.call_args_list], ["card", "details"])

    def test_open_details_are_not_closed(self):
        with patch.object(tools, "find_on_home", side_effect=[
            ("Hide advanced details", "open"),
            ("Rust launch supervisor verified", "status"),
        ]), patch.object(tools.ui, "tap") as tap:
            tools.open_shizuku_details()
            tap.assert_not_called()

    def test_scrolls_to_real_visible_control(self):
        with patch.object(tools.ui, "find", side_effect=[None, "node"]), \
             patch.object(tools.ui, "scroll") as scroll:
            self.assertEqual(tools.find_on_home("Advanced details"), ("Advanced details", "node"))
            scroll.assert_called_once_with(up=True)

    def test_unverified_or_missing_server_cannot_pass(self):
        for running, visible, expected in [(True, False, False), (False, True, False), (True, True, True)]:
            with patch.object(tools, "server", return_value=running), \
                 patch.object(tools, "shows", return_value=lambda: visible):
                self.assertEqual(tools.supervisor_verified(), expected)


if __name__ == "__main__":
    unittest.main()
