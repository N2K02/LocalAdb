#!/usr/bin/env python3
"""Regression: a Compose virtual label must not be mistaken for its action."""
import unittest
import xml.etree.ElementTree as ET
from live_permission import consent_switch, PKG

LABEL = "Shizuku access for fixture"


def nodes(xml):
    return list(ET.fromstring(xml).iter("node"))


class ConsentSwitchTest(unittest.TestCase):
    def test_virtual_label_resolves_checked_ancestor(self):
        tree = nodes(f'<node package="{PKG}" checkable="true" checked="true" enabled="true">'
                     f'<node package="{PKG}" content-desc="{LABEL}" checkable="false" checked="false"/>'
                     '</node>')
        self.assertIs(consent_switch(tree, LABEL), tree[0])
        self.assertEqual(consent_switch(tree, LABEL).get("checked"), "true")

    def test_real_toggle_without_virtual_child(self):
        tree = nodes(f'<node package="{PKG}" content-desc="{LABEL}" checkable="true" checked="false"/>')
        self.assertIs(consent_switch(tree, LABEL), tree[0])

    def test_no_adjacent_or_foreign_control(self):
        tree = nodes(f'<node package="{PKG}">'
                     f'<node package="{PKG}" content-desc="{LABEL}" checkable="false"/>'
                     f'<node package="{PKG}" checkable="true"/>'
                     '</node>')
        self.assertIsNone(consent_switch(tree, LABEL))
        foreign = nodes(f'<node package="other" checkable="true">'
                        f'<node package="{PKG}" content-desc="{LABEL}"/></node>')
        self.assertIsNone(consent_switch(foreign, LABEL))

    def test_ambiguous_label_is_rejected(self):
        tree = nodes(f'<root><node package="{PKG}" content-desc="{LABEL}" checkable="true"/>'
                     f'<node package="{PKG}" content-desc="{LABEL}" checkable="true"/></root>')
        self.assertIsNone(consent_switch(tree, LABEL))


if __name__ == "__main__":
    unittest.main()
