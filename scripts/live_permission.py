"""Harmless disposable emulator client: real existing permission prompts and UI readback."""
from pathlib import Path
import ui_tour as ui
from live_adb_tools import PKG, fail, shows, until

FIXTURE = "dev.n2k02.localadb.permissionsmoke"
LABEL = "LocalADB permission fixture"


def tap(label, seconds=30):
    node = ui.wait_for(label, seconds)
    if node is None:
        fail("cannot find " + label)
    ui.tap(node)


def fixture_ready():
    ui.adb("shell", "am", "force-stop", FIXTURE)
    ui.adb("shell", "am", "start", "-W", "-n", FIXTURE + "/.MainActivity")
    until("fixture receives real Shizuku Binder", shows("Fixture Binder ready"), 60)


def assert_fixture(granted):
    fixture_ready()
    expected = "Fixture permission granted" if granted else "Fixture permission not granted"
    until("fixture verifies " + expected, shows(expected), 30)


def prompt(response):
    tap("Request Shizuku access")
    until("existing protected permission dialog shown", shows("Allow Shizuku API access?"), 30)
    until("permission dialog identifies current fixture", shows(FIXTURE), 15)
    until("permission prompt discloses expiry and retry", shows("valid for five minutes"), 15)
    tap(response)
    callback = "Fixture permission callback allowed" if response == "Allow" else "Fixture permission callback denied"
    until("fixture receives fresh upstream result callback", shows(callback), 30)
    expected = "Fixture permission granted" if response == "Allow" else "Fixture permission not granted"
    until("fixture reflects explicit " + response, shows(expected), 30)


def consent_switch(nodes, label):
    """Resolve Compose's synthetic label child to its real toggleable ancestor.

    Compose deliberately emits content-description-only virtual children for
    merged semantics. They are not the action node and have no checked state.
    A unique, app-owned, checkable ancestor in the same snapshot must own the
    label; no coordinate guess, adjacent control or stale snapshot is accepted.
    """
    parents = {child: parent for parent in nodes for child in parent}
    matches = set()
    for leaf in nodes:
        if leaf.get("content-desc") != label or leaf.get("package") != PKG:
            continue
        candidate = leaf
        while candidate is not None and candidate.get("package") == PKG:
            if candidate.get("checkable") == "true":
                matches.add(candidate)
                break
            candidate = parents.get(candidate)
    return next(iter(matches)) if len(matches) == 1 else None


def change_manager_grant(allow):
    ui.adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
    tap("Apps")
    # Search is the ordinary existing Apps entrypoint, not an automation grant API.
    if ui.wait_for(LABEL, 20) is None:
        box = ui.wait_for("Search apps or package name", 15)
        if box is not None:
            ui.tap(box)
            if not ui.type_text(FIXTURE):
                fail("cannot search for the fixture")
            ui.adb("shell", "input", "keyevent", "KEYCODE_BACK")
    until("manager app list sees real fixture", shows(LABEL), 60)
    target = ui.find("Shizuku access for " + FIXTURE)
    if target is None:
        tap(LABEL)
    node = ui.wait_for("Shizuku access for " + FIXTURE, 25)
    if node is None or node.get("enabled") != "true":
        fail("verified fixture's consent switch is not editable")
    # Re-fetch the actual toggle semantics after real server readback arrives;
    # never use a stale outer node from before the scan finished. Require the
    # displayed state and actual accessibility state to agree.
    expected_before = "Not authorized" if allow else "Authorized by Shizuku"
    until("manager verifies pre-operation readback", shows(expected_before), 20)
    node = consent_switch(ui.nodes(), "Shizuku access for " + FIXTURE)
    if node is None or node.get("enabled") != "true":
        fail("actual app-owned checkable fixture switch disappeared after readback")
    observed = {k: node.get(k) for k in ("class", "enabled", "checkable", "checked")}
    print("Fixture accessible switch:", observed, flush=True)
    if node.get("checkable") != "true" or node.get("checked") != ("false" if allow else "true"):
        fail("fixture accessible toggle must match real server readback")
    ui.tap(node)
    until("manager displays explicit app identity confirmation",
          shows("Grant Shizuku API access?" if allow else "Revoke Shizuku API access?"), 25)
    until("manager confirmation identifies real fixture", shows("Package: " + FIXTURE), 15)
    tap("Grant" if allow else "Revoke")
    until("manager confirms exact upstream permission readback",
          shows("Local Shizuku server confirmed the change."), 35)


def exercise_permissions():
    apk = Path("permission-smoke/build/outputs/apk/debug/permission-smoke-debug.apk")
    if not apk.is_file():
        fail("permission fixture APK missing")
    try:
        ui.adb("install", "-r", str(apk))
        assert_fixture(False)
        prompt("Deny")
        prompt("Allow")
        assert_fixture(True)
        change_manager_grant(False)
        assert_fixture(False)
        change_manager_grant(True)
        assert_fixture(True)
        change_manager_grant(False)
        assert_fixture(False)
        print("PASS: real protected permission dialog and exact manual Grant/Revoke readback", flush=True)
    finally:
        ui.adb("uninstall", FIXTURE, check=False)
        ui.adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity", check=False)
        tap("Home")
