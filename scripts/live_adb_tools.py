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
    print(ui.adb("logcat", "-d", "-v", "brief", "-t", "1500", check=False)[-40000:])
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


def find_on_home(*texts):
    """Find real visible Home controls, including content below the viewport.

    The compact dashboard may open at a retained scroll position. Search from
    the current viewport first, then up and down; never guess coordinates.
    """
    def visible():
        for text in texts:
            node = ui.find(text)
            if node is not None:
                return text, node
        return None, None

    found = visible()
    if found[1] is not None:
        return found
    for up, attempts in ((True, 5), (False, 8)):
        for _ in range(attempts):
            ui.scroll(up=up)
            found = visible()
            if found[1] is not None:
                return found
    return None, None


def open_shizuku_details():
    """Open both dashboard disclosure levels without toggling an open panel closed."""
    state, node = find_on_home("Advanced details", "Hide advanced details", "Expand Shizuku server")
    if state == "Expand Shizuku server":
        ui.tap(node)
        state, node = find_on_home("Advanced details", "Hide advanced details")
    if node is None:
        fail("Shizuku advanced details disclosure unavailable")
    if state == "Advanced details":
        ui.tap(node)
    # Put the supervisor row in view even on a smaller device. An unverified
    # row is only a scroll anchor: it is never accepted as proof of launch.
    _, anchor = find_on_home("Rust launch supervisor verified", "Launch supervisor not yet observed")
    if anchor is None:
        fail("Shizuku supervisor status row unavailable")


def supervisor_verified():
    return server() and shows("Rust launch supervisor verified")()
