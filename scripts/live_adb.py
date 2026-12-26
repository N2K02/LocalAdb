#!/usr/bin/env python3
"""Uses the emulator's own ADB listener on port 5555 to prove the parts that need a real shell:
the verified connection, the console, Shizuku, and an automation START while ADB is down."""
import re
import time

import ui_tour as ui

PKG = "dev.n2k02.localadb"
SERVER = "shizuku_server"


def labels():
    return [t for n in ui.nodes() if (t := n.get("text") or n.get("content-desc"))]


def fail(reason):
    print("  shows:", " | ".join(labels()))
    print(ui.adb("shell", "ps", "-A", "-o", "USER,PID,ARGS", check=False)[-2500:])
    print(ui.adb("logcat", "-d", "-v", "brief", "-t", "400", check=False)[-12000:])
    raise SystemExit(f"::error::Live ADB test: {reason}")


def until(what, check, seconds):
    end = time.time() + seconds
    while time.time() < end:
        dialog = [n for n in ui.nodes() if (n.get("text") or "").startswith("Allow USB debugging")]
        if dialog:
            ui.tap(ui.find("Allow"))
        if check():
            print("OK:", what, flush=True)
            return
        time.sleep(1.5)
    fail(what + " did not happen")


def shows(part):
    return lambda: any(part in t for t in labels())


def server():
    return SERVER in ui.adb("shell", "ps", "-A", "-o", "NAME", check=False) or \
        SERVER in ui.adb("shell", "ps", "-A", "-o", "ARGS", check=False)


def run(command):
    clear = ui.find("Clear command")
    if clear is not None:
        ui.tap(clear)
    field = ui.wait_for("ADB shell command")
    if field is None:
        fail("the command field was not found")
    ui.tap(field)
    ui.adb("shell", "input", "text", command.replace(" ", "%s"))
    time.sleep(1)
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
run("dumpsis battery")
until("a mistyped command gets a suggestion", shows("Did you mean"), 20)
until("Shizuku starts by itself after ADB is verified", server, 60)

ui.adb("shell", "input", "keyevent", "KEYCODE_BACK")
ui.tap(ui.wait_for("Home"))
expand = ui.wait_for("Expand Shizuku server", 5)
if expand is not None:
    ui.tap(expand)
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
