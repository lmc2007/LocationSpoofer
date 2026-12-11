"""Verify live collection refresh on an ADB device using an isolated in-memory database.

Install a debug APK and its matching androidTest APK first.
Set ANDROID_SERIAL when multiple devices are connected.
"""
import argparse
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--test-package", default="com.vincenthzr.locationspoofer.dev.test")
parser.add_argument("--serial", help="ADB device serial; otherwise uses ANDROID_SERIAL/default device")
args = parser.parse_args()
adb = ["adb"] + (["-s", args.serial] if args.serial else [])

result = subprocess.run(
    adb + ["shell", "am", "instrument", "-w", "-e", "check", "environment-refresh",
     args.test_package + "/com.vincenthzr.locationspoofer.SystemFilesInstrumentation"],
    text=True, capture_output=True,
)
print(result.stdout, end="")
if result.stderr:
    print(result.stderr, end="")
if result.returncode or "result=PASS" not in result.stdout:
    raise SystemExit("Environment refresh check failed; see instrumentation output above")
