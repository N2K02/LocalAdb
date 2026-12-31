#!/usr/bin/env python3
"""Uses the emulator's own ADB listener on port 5555 to prove the parts that need a real shell:
the verified connection, the console, Shizuku, and an automation START while ADB is down."""
import re
import time

import ui_tour as ui
from live_permission import exercise_permissions
from live_adb_tools import PKG, fail, labels, server, shows, until

def run(command):
    clear = ui.find("Clear command")
    if clear is not None:
        ui.tap(clear)
    field = ui.wait_for("ADB shell command")
    if field is None:
        fail("the command field was not found")
    ui.tap(field)
    if not ui.type_text(command):
        fail(f"could not type '{command}'")
    ui.tap(ui.wait_for("Execute command"))


def broadcast(action, token):
    ui.adb("shell", "am", "broadcast", "--include-stopped-packages", "-a",
           "moe.shizuku.privileged.api." + action, "-n", PKG + "/.ShizukuAutomationReceiver",
           "--es", "auth", token)


print("ADB port:", ui.adb("shell", "getprop", "service.adb.tcp.port").strip(),
      "secure:", ui.adb("shell", "getprop", "ro.adb.secure").strip())
ui.adb("shell", "am", "force-stop", PKG)
ui.adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
ui.tap(ui.wait_for("ADB"))
until("the console shows a verified shell", shows("UID 2000"), 60)
run("dumpsys battery")
until("the console runs a command", shows("level:"), 20)
# Synthetic bounded output larger than the JNI chunk threshold; verify interior/tail
# rather than a number already visible in the command field.
run("seq 987000 987999")
until("large synthetic shell frame remains intact",
      lambda: shows("987500")() and shows("987998")(), 30)
run("dumpsis battery")
until("a mistyped command gets a suggestion", shows("Did you mean"), 20)
until("Shizuku starts by itself after ADB is verified", server, 60)

ui.adb("shell", "input", "keyevent", "KEYCODE_BACK")
ui.tap(ui.wait_for("Home"))
exercise_permissions()
expand = ui.wait_for("Expand Shizuku server", 5)
if expand is not None:
    ui.tap(expand)
# Proof from ordinary minified app UI after authorized service startup, not an
# isolated JNI load test. Stage 1 deliberately retains the real Next server.
until("Rust lifecycle policy used inside the real LocalADB controller",
      shows("Rust lifecycle policy"), 20)
until("existing bundled server still used", shows("Server engine: bundled Shizuku-Next"), 20)
row = None
for _ in range(6):
    row = ui.find("Shizuku start / stop intents")
    if row is not None:
        break
    ui.scroll()
if row is None:
    fail("the automation switch was not found")


def top(node):
    return int(re.findall(r"\d+", node.get("bounds"))[1])


switches = [n for n in ui.nodes() if n.get("checkable") == "true"]
switch = min(switches, key=lambda n: abs(top(n) - top(row)), default=None)
if switch is None:
    fail("the automation switch has no state")
ui.tap(switch)
token = None
for _ in range(6):
    token = next((t for t in labels() if re.fullmatch(r"[0-9a-f]{64}", t)), None)
    if token:
        break
    ui.scroll()
if not token:
    fail("the automation token was not shown")

broadcast("STOP", token)
until("an automation STOP stops Shizuku", lambda: not server(), 40)
ui.adb("shell", "am", "force-stop", PKG)
broadcast("START", "0" * 64)
time.sleep(5)
if server():
    fail("a wrong token started Shizuku")
print("OK: a wrong token is ignored")
broadcast("START", token)
until("an automation START with the app closed and ADB down starts Shizuku", server, 90)
print("PASS: live ADB test")
