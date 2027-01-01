#!/usr/bin/env python3
"""Uses the emulator's own ADB listener on port 5555 to prove the parts that need a real shell:
the verified connection, the console, Shizuku, and an automation START while ADB is down."""
import re
import time

import ui_tour as ui
from live_permission import exercise_permissions
from live_adb_tools import (PKG, fail, find_on_home, labels, open_shizuku_details,
                            server, server_pid, shows, supervisor_verified, until)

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
# The ordinary command field exercises the minified native ranking path;
# no suggestion is executed automatically. A synthetic plain-text query
# must display the smart suggestions and a content-free native marker.
clear = ui.find("Clear command")
if clear is not None:
    ui.tap(clear)
field = ui.wait_for("ADB shell command")
if field is None:
    fail("the command field was not found")
ui.tap(field)
if not ui.type_text("battery level"):
    fail("could not type synthetic smart suggestion query")
until("ordinary command assistant displays smart suggestions", shows("Smart suggestion"), 20)
app_pid = ui.adb("shell", "pidof", PKG).strip()
if not app_pid.isdigit():
    fail("missing current app process for native command ranking proof")
until("native command ranking used by the actual UI",
      lambda: "Rust command ranking active" in ui.adb("shell", "logcat", "-d",
          "--pid", app_pid, "-s", "LocalAdbConsole:I"), 20)
print("OK: minified command assistant used bounded Rust ranking without execution", flush=True)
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
# Cold-start/UI-tour may already have started the server in a prior process.
# Require a genuine observed supervisor start in this process using the
# app's ordinary verified Restart, not an optimistic existing Binder label.
open_shizuku_details()
if not supervisor_verified():
    _, restart = find_on_home("Restart")
    if restart is None or restart.get("text") != "Restart" or restart.get("enabled") != "true":
        fail("ordinary Shizuku Restart control unavailable")
    ui.tap(restart)
    open_shizuku_details()
    until("verified native supervisor and Binder after real Restart",
          supervisor_verified, 120)
exercise_permissions()
open_shizuku_details()
# Proof from ordinary minified app UI after authorized service startup, not an
# isolated JNI load test. Stage 1 deliberately retains the real Next server.
for proof, label in (
    ("Rust lifecycle policy used inside the real LocalADB controller", "Rust lifecycle policy"),
    ("existing bundled server still used", "Server engine: bundled Shizuku-Next"),
    ("actual Rust shell supervisor verified a real launch", "Rust launch supervisor verified"),
):
    _, node = find_on_home(label)
    if node is None:
        fail(proof + " is not visible")
    until(proof, supervisor_verified if label == "Rust launch supervisor verified" else shows(label), 20)
root = "/data/local/tmp/dev.n2k02.localadb-shizuku"
exe = root + "/localadb-shizuku-supervisor"
pid = server_pid()
unsupported = ui.adb("shell", exe + " forbidden-argument", check=False).strip()
if unsupported != "localadb_supervisor:unsupported" or not pid or server_pid() != pid:
    fail("malformed supervisor invocation affected real server")
print("OK: malformed native supervisor invocation rejected, live server unchanged", flush=True)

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
# No server or external process is running here. Tamper only the dedicated
# emulator's own fixed shell payload, restore the exact original immediately.
original = root + "/libshizuku.so"
backup = root + "/.localadb-smoke-starter-backup"
ui.adb("shell", "test ! -e " + backup + " && mv " + original + " " + backup)
try:
    ui.adb("shell", "printf synthetic-invalid-starter > " + original + " && chmod 700 " + original)
    synthetic_generation = "1" * 32
    prepared = ui.adb("shell", exe + " --prepare " + synthetic_generation, check=False).strip()
    if prepared != "localadb_supervisor:prepared":
        fail("disposable supervisor generation could not be prepared")
    rejected = ui.adb("shell", exe + " --launch " + synthetic_generation, check=False).strip()
    if rejected != "localadb_supervisor:integrity" or server():
        fail("wrong exact payload was not rejected before starting the existing executor")
    print("OK: actual Rust supervisor rejected modified starter before launch", flush=True)
finally:
    ui.adb("shell", "rm -f " + original + " && mv " + backup + " " + original)
    cancelled = ui.adb("shell", exe + " --cancel " + ("1" * 32), check=False).strip()
    if cancelled != "localadb_supervisor:cancel_acknowledged_idle":
        fail("disposable malformed generation cancellation could not be acknowledged")
ui.adb("shell", "am", "force-stop", PKG)
broadcast("START", "0" * 64)
time.sleep(5)
if server():
    fail("a wrong token started Shizuku")
print("OK: a wrong token is ignored")
broadcast("START", token)
until("an automation START with the app closed and ADB down starts Shizuku", server, 90)
print("PASS: live ADB test")
