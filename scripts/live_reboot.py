#!/usr/bin/env python3
"""Restarts the emulator for real and proves that Shizuku comes back while nobody opens LocalAdb.

Runs after live_adb.py, which leaves a verified shell and a running Shizuku behind. The last part
takes ADB port 5555 away from the app, as on a phone after a restart: then only Wireless debugging
can bring Shizuku back, and only once Wi-Fi is there.
"""
import re
import time

import ui_tour as ui
from live_adb_tools import PKG, fail, labels, server, server_pid, shows, until

PREFS = f"/data/data/{PKG}/shared_prefs/localadb_options.xml"


def shell(*command, check=False):
    return ui.adb("shell", *command, check=check).strip()


def wait_for_boot(before):
    end = time.time() + 240
    while time.time() < end:
        boot = shell("cat", "/proc/sys/kernel/random/boot_id")
        if boot and boot != before and shell("getprop", "sys.boot_completed") == "1":
            return
        time.sleep(2)
    raise SystemExit("::error::Restart test: the emulator did not come back")


def restart():
    before = shell("cat", "/proc/sys/kernel/random/boot_id")
    ui.adb("reboot", check=False)
    wait_for_boot(before)
    shell("wm", "dismiss-keyguard")
    return time.time()


def not_opened():
    if f"{PKG}/.MainActivity" in shell("dumpsys", "activity", "activities"):
        fail("LocalAdb's screen was opened, so this proves nothing")


def back_after_restart(what, seconds, since):
    until(what, server, seconds)
    not_opened()
    print(f"  after {time.time() - since:.0f} s, with LocalAdb never opened", flush=True)


def open_start_page():
    ui.adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
    ui.tap(ui.wait_for("Settings"))
    ui.tap(ui.wait_for("Start on boot"))
    time.sleep(2)


def switch():
    found = [n for n in ui.nodes() if n.get("checkable") == "true"]
    if len(found) != 1:
        fail(f"expected one switch on the Start on boot page, found {len(found)}")
    return found[0]


def on_home(button):
    """Presses a button of the Shizuku card, expanding it only if necessary."""
    ui.adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
    ui.tap(ui.wait_for("Home"))
    until("Home shows a verified ADB", shows("Authorized ADB shell"), 60)
    expand = ui.wait_for("Expand Shizuku server", 5)
    if expand is not None:
        ui.tap(expand)
    for _ in range(5):
        found = ui.find(button)
        if found is not None and found.get("text") == button:
            ui.tap(found)
            return
        ui.scroll()
    fail(f"the {button} button was not found on Home")


def drop_wireless_debugging(seconds):
    """Android switches it off again while Wi-Fi settles; here that lasts longer than usual."""
    end = time.time() + seconds
    while time.time() < end:
        shell("for i in $(seq 40); do settings put global adb_wifi_enabled 0; sleep 0.2; done")


def close_app():
    shell("input", "keyevent", "KEYCODE_HOME")
    time.sleep(2)
    # Ends the process as Android does with one it no longer needs; force-stop would block restarts.
    shell("am", "kill", PKG)


def run_check():
    """Lets a quarter of an hour pass on the emulator's clock, then has Android run the check."""
    shell("settings", "put", "global", "auto_time", "0")
    later = int(shell("date", "+%s", check=True)) + 16 * 60
    shell("su", "0", "date", f"@{later}", check=True)
    held = shell("dumpsys", "jobscheduler")
    jobs = set(re.findall(rf"JOB (?:(\S+):|#)u\d+a\d+/(\d+): .*{re.escape(PKG)}/\S*SystemJobService", held))
    if not jobs:
        print("\n".join(line for line in held.splitlines() if "JOB " in line or PKG in line)[:6000])
        fail("Android holds no background check for LocalAdb")
    for namespace, job in jobs:
        where = ["-n", namespace] if namespace else []
        print("  ran job", job, shell("cmd", "jobscheduler", "run", "-f", *where, PKG, job), flush=True)


def become(command, uid):
    """Switches the emulator's shell user. ADB restarts for it and may refuse a request meanwhile."""
    end = time.time() + 60
    while time.time() < end:
        ui.adb(command, check=False)
        time.sleep(3)
        if shell("id", "-u") == uid:
            return
    fail(f"adb {command} did not take effect")


def part(title):
    print(f"== {title}", flush=True)


part("Quit, then restart with the switch on")
open_start_page()
until("the page says it is ready", shows("Ready for the next restart"), 30)
if switch().get("checked") != "true":
    fail("Start on boot is not on by default")
ui.tap(ui.find("Quit"))
until("Quit stops Shizuku", lambda: not server(), 40)
from reliability_smoke import quiet
quiet(PKG, "ui-tour", "quit-current-boot")
if server():
    fail("Shizuku restarted after Quit in the same boot")
since = restart()
back_after_restart("Shizuku runs after a restart", 240, since)
open_start_page()
until("the page tells what came of the restart", shows("Since the last restart: Shizuku was back by"), 20)

part("The server ends without a restart")
close_app()
healthy = server_pid()
run_check()
time.sleep(20)
if server_pid() != healthy:
    fail("a background check replaced a healthy server")
print("OK: a background check leaves a healthy server alone")
shell("am", "kill", PKG)
shell("kill", healthy)
until("the server is gone", lambda: not server(), 20)
run_check()
until("the background check starts Shizuku again", server, 120)
if PKG in "".join(re.findall(r"topResumedActivity=.*", shell("dumpsys", "activity", "activities"))):
    fail("LocalAdb's screen was in front, so this proves nothing")

part("Shizuku stopped by hand, then a restart")
on_home("Stop")
until("Stop ends Shizuku", lambda: not server(), 40)
close_app()
restart()
time.sleep(60)
if server():
    fail("a restart started the Shizuku the user had stopped")
not_opened()
open_start_page()
# The real boot worker has a 150 s recovery budget; the old 20 s UI window
# could fail while that worker was still waiting for Wi-Fi/ADB. Keep the
# negative assertion active during the entire bounded wait.
from reliability_smoke import adb_only_report
try:
    until("a connected ADB is reported as ADB only",
          lambda: adb_only_report(labels(), server()), 240)
except (SystemExit, RuntimeError):
    print("  boot recovery log:", ui.adb("logcat", "-d", "-s", "LocalAdbRecovery", check=False)[-8000:])
    raise
if server():
    fail("Shizuku started while the user had deliberately stopped it")
if any("Shizuku was back" in text for text in labels()):
    fail("Shizuku is reported as back although it is stopped")
on_home("Restart")
until("Restart on Home runs Shizuku again", server, 60)

part("Restart with the switch off")
open_start_page()
ui.tap(switch())
until("the page says it is off", shows("Off. Shizuku stays stopped"), 10)
close_app()
restart()
time.sleep(75)
if server():
    fail("Shizuku started after a restart although Start on boot is off")
print("OK: with the switch off nothing starts")
open_start_page()
ui.tap(switch())
until("Shizuku runs once the app is open", server, 90)
until("the page is ready again", shows("Ready for the next restart"), 40)

part("Only Wireless debugging, and Wi-Fi comes late")
close_app()
become("root", "0")
shell("am", "force-stop", PKG)
options = re.sub(r'\s*<boolean name="tcp_5555"[^>]*/>', "", shell("cat", PREFS, check=True))
if "</map>" not in options:
    fail("the app's options could not be read")
options = options.replace("</map>", '<boolean name="tcp_5555" value="false" /></map>')
shell(f"cat > {PREFS} <<'X'\n{options}\nX", check=True)
become("unroot", "2000")
shell("settings", "put", "global", "adb_wifi_enabled", "1")
for _ in range(8):
    time.sleep(1)
    always = ui.find("Always allow")
    if always is not None:
        ui.tap(always)
        ui.tap(ui.find("Allow"))
        break
print("  Wireless debugging:", shell("settings", "get", "global", "adb_wifi_enabled"),
      "port:", shell("getprop", "service.adb.tls.port"), flush=True)
ui.adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
until("the app connects over Wireless debugging alone", shows("TLS"), 90)
until("Shizuku runs over Wireless debugging", server, 90)
close_app()
shell("svc", "wifi", "disable")
time.sleep(3)
restart()
time.sleep(60)
if server():
    fail("Shizuku started without Wi-Fi, so this proves nothing")
print("  without Wi-Fi: Wireless debugging is", shell("settings", "get", "global", "adb_wifi_enabled"))
shell("svc", "wifi", "enable")
back_after_restart("Shizuku runs once Wi-Fi arrives after the restart", 240, time.time())

part("Wireless debugging drops out for over a minute after a restart")
close_app()
since = restart()
drop_wireless_debugging(70)
if server():
    fail("Shizuku started while Wireless debugging was held off, so this proves nothing")
back_after_restart("Shizuku runs once Wireless debugging holds", 240, since)
print("PASS: restart test")
