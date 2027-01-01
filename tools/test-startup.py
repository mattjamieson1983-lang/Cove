"""Check cold launches on an unlocked test emulator with Cove already installed."""

import argparse
import re
import subprocess
import time
import uuid
from xml.etree import ElementTree


PACKAGE = "app.cove.gallery"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial", help="Test emulator serial from adb devices")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Choose an Android emulator. This test force-stops Cove.")

    def adb(*command):
        return subprocess.run(["adb", "-s", args.serial, *command], timeout=60,
                              capture_output=True, check=True, text=True).stdout.strip()

    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        parser.error("Could not confirm that the target is an Android emulator.")
    if not adb("shell", "pm", "path", PACKAGE).startswith("package:"):
        parser.error("Install Cove on the emulator first.")

    def events():
        lines = adb("logcat", "-b", "events", "-d", "-v", "epoch").splitlines()
        return {line for line in lines if PACKAGE in line and ("am_crash" in line or "am_anr" in line)}

    def wait_for_home():
        path = f"/data/local/tmp/cove-startup-{uuid.uuid4().hex}.xml"
        deadline = time.monotonic() + 120
        try:
            while time.monotonic() < deadline:
                try:
                    adb("shell", "uiautomator", "dump", path)
                    root = ElementTree.fromstring(adb("shell", "cat", path))
                except (ElementTree.ParseError, subprocess.CalledProcessError):
                    time.sleep(1)
                    continue
                if any(node.get("package") == PACKAGE and node.get("text") == "Download options"
                       for node in root.iter("node")):
                    return
                time.sleep(1)
            raise RuntimeError("Cove's home screen did not open within two minutes.")
        finally:
            adb("shell", "rm", "-f", path)

    baseline = events()
    processes = set()
    for attempt in range(1, 4):
        adb("shell", "am", "force-stop", PACKAGE)
        start = time.monotonic()
        adb("shell", "am", "start", "-n", f"{PACKAGE}/app.cove.MainActivity")
        wait_for_home()
        pid = adb("shell", "pidof", PACKAGE)
        if not pid.isdecimal() or pid in processes:
            raise RuntimeError("Expected a new Cove process.")
        processes.add(pid)
        time.sleep(3)
        if events() - baseline or adb("shell", "pidof", PACKAGE) != pid:
            raise RuntimeError("Cove crashed, stopped responding or restarted during startup.")
        print(f"Cold start {attempt} passed in {time.monotonic() - start:.1f}s including UI checks.", flush=True)


if __name__ == "__main__":
    main()
