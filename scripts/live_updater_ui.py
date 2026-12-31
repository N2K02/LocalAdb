#!/usr/bin/env python3
"""Exercise actual shared updater screen and restore original channel on disposable emulator."""
import re
import time
import ui_tour as ui
from live_adb_tools import PKG, fail, shows, until


def tap(label):
    n = ui.wait_for(label)
    if n is None:
        fail("updater control not found: " + label)
    ui.tap(n)


def center(node):
    numbers = re.findall(r"-?\d+", node.get("bounds", ""))
    if len(numbers) != 4:
        return None
    x1, y1, x2, y2 = map(int, numbers)
    return (x1 + x2) // 2, (y1 + y2) // 2


def channel():
    nodes = ui.nodes()
    names = [n for n in nodes if "Experimental updates" in
             (n.get("text", "") + " " + n.get("content-desc", ""))]
    for name in names:
        if name.get("checkable") == "true" and center(name):
            return name
    if not names:
        return None
    y = center(names[0])
    candidates = [n for n in nodes if n.get("checkable") == "true" and
                  n.get("enabled") == "true" and center(n)]
    if y and candidates:
        candidate = min(candidates, key=lambda n: abs(center(n)[1] - y[1]))
        if abs(center(candidate)[1] - y[1]) < 100:
            return candidate
    return None


def checked():
    n = channel()
    return n is not None and n.get("checked") == "true"


tap("Settings")
tap("Updates")
until("real shared updater Installed section visible", shows("Installed"), 30)
declared = ui.adb("shell", "dumpsys", "package", PKG)
version = re.search(r"versionCode=(\d+)", declared)
if not version:
    fail("installed build code unavailable")
until("shared updater shows actual installed APK build", shows("(build " + version.group(1) + ")"), 30)
for _ in range(5):
    if channel() is not None:
        break
    ui.scroll()
initial_node = channel()
if initial_node is None or initial_node.get("checked") not in ("true", "false"):
    fail("experimental channel switch not rendered")
initial = initial_node.get("checked") == "true"
try:
    ui.tap(initial_node)
    until("shared updater channel can be changed", lambda: channel() is not None and checked() != initial, 25)
finally:
    current = channel()
    if current is None:
        fail("channel switch not available to restore")
    if checked() != initial:
        ui.tap(current)
        until("original shared updater channel restored", lambda: channel() is not None and checked() == initial, 25)
tap("Back")
tap("Home")
print("PASS: actual shared updater screen, installed build and channel restoration")
