"""What the live ADB tests share: waiting, reading the screen, and finding the Shizuku server."""
import time

import ui_tour as ui

PKG = "dev.n2k02.localadb"
SERVER = "shizuku_server"


def labels():
    return [t for n in ui.nodes() if (t := n.get("text") or n.get("content-desc"))]


def fail(reason):
    print("  shows:", " | ".join(labels()))
    print(ui.adb("shell", "ps", "-A", "-o", "USER,PID,ARGS", check=False)[-2500:])
    print(ui.adb("logcat", "-d", "-v", "brief", "-t", "600", check=False)[-16000:])
    print(ui.adb("shell", "dumpsys", "jobscheduler", PKG, check=False)[:5000])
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


def server_pid():
    """The server's process id, or None."""
    for line in ui.adb("shell", "ps", "-A", "-o", "PID,NAME,ARGS", check=False).splitlines()[1:]:
        if SERVER in line:
            return line.split()[0]
    return None


def server():
    return server_pid() is not None
