"""Publish a probe-only configuration through the debug instrumentation's framework API.

The device helper saves the previous payload before the first publication. Use
stop to end a test, then restore to restore that saved payload. This script never
changes LSPosed scope, enables modules or writes framework databases.
"""
import argparse
import json
from pathlib import Path
import subprocess
import time

PACKAGE = "com.vincenthzr.locationspoofer.coloros17"
TARGETS = {"com.vincenthzr.locationprobe", "com.vincenthzr.locationprobe.control"}


def read_config(path, new_session=False):
    config = json.loads(path.read_text(encoding="utf-8"))
    if config.get("system_hook_global_mode", False):
        raise ValueError("Test publication must use probe targets, not all applications")
    targets = config.get("system_hook_packages")
    if not isinstance(targets, list) or not targets or any(p not in TARGETS for p in targets):
        raise ValueError("Test configuration must name only the independent probe packages")
    if new_session:
        config["start_timestamp"] = int(time.time() * 1000)
    payload = json.dumps(config, ensure_ascii=False, allow_nan=False).encode("utf-8")
    if len(payload) > 128 * 1024:
        raise ValueError("Test payload exceeds inline limit")
    return payload


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["status", "publish", "stop", "restore"])
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--config", type=Path)
    parser.add_argument("--new-session", action="store_true")
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--log", type=Path)
    args = parser.parse_args()
    if args.action == "publish" and args.config is None:
        parser.error("publish requires --config")
    if args.action != "publish" and (args.config or args.new_session):
        parser.error("--config and --new-session apply only to publish")
    payload = read_config(args.config, args.new_session) if args.config else None
    if args.dry_run:
        print(payload.decode() if payload else args.action)
        return
    adb = [args.adb, "-s", args.serial]
    if payload is not None:
        # All remote shell syntax is constant. JSON travels solely on standard input.
        subprocess.run(adb + ["shell", "run-as " + PACKAGE +
            " sh -c 'mkdir -p files && cat > files/probe-config.json'"],
            input=payload, check=True, timeout=30)
    result = subprocess.run(adb + ["shell", "am", "instrument", "-w",
        "-e", "check", "test-config", "-e", "action", args.action,
        PACKAGE + ".test/com.vincenthzr.locationspoofer.SystemFilesInstrumentation"],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=45)
    output = result.stdout.decode("utf-8", "replace")
    if args.log:
        args.log.parent.mkdir(parents=True, exist_ok=True)
        args.log.write_text(output, encoding="utf-8")
        if payload is not None:
            args.log.with_suffix(".payload.json").write_bytes(payload)
    print(output, end="")
    lines = output.splitlines()
    if (result.returncode or "INSTRUMENTATION_RESULT: result=PASS" not in lines
            or "INSTRUMENTATION_CODE: -1" not in lines):
        raise SystemExit("Configuration operation failed; read instrumentation output")


if __name__ == "__main__":
    main()
