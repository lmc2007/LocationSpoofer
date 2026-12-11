"""Capture one independent Android client probe. CAPTURED is not a spoofing assertion."""
import argparse
import json
from pathlib import Path
import subprocess
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--package", choices=["com.vincenthzr.locationprobe", "com.vincenthzr.locationprobe.control"],
                        default="com.vincenthzr.locationprobe")
    parser.add_argument("--mode", choices=["location", "sensors", "ble", "wifi", "cell", "inventory", "combined", "gnss", "geocode"], required=True)
    parser.add_argument("--seconds", type=int, default=12)
    parser.add_argument("--arg", action="append", default=[], metavar="KEY=VALUE")
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if not 1 <= args.seconds <= 3600:
        parser.error("seconds must be between 1 and 3600")
    extra = []
    for value in args.arg:
        key, separator, text = value.partition("=")
        if not separator or not key.isidentifier():
            parser.error("--arg requires KEY=VALUE")
        extra += ["-e", key, text]
    adb = [args.adb, "-s", args.serial]
    capture_id = str(uuid.uuid4())
    options = ["--no-hidden-api-checks"] if args.mode == "inventory" else []
    command = adb + ["shell", "am", "instrument", "-w", *options, "-e", "mode", args.mode,
                     "-e", "seconds", str(args.seconds), *extra, "-e", "captureId", capture_id,
                     args.package + "/com.vincenthzr.locationspoofer.probe.ProbeInstrumentation"]
    args.output.parent.mkdir(parents=True, exist_ok=True)
    try:
        result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                timeout=args.seconds + 60)
    except subprocess.TimeoutExpired as error:
        args.output.with_suffix(".log").write_bytes(error.stdout or b"")
        subprocess.run(adb + ["shell", "am", "force-stop", args.package], check=True, timeout=20)
        raise RuntimeError("Probe timed out; its process was stopped. No PASS was recorded.") from error
    args.output.with_suffix(".log").write_bytes(result.stdout)
    text = result.stdout.decode("utf-8", errors="replace")
    lines = text.splitlines()
    if (result.returncode or "INSTRUMENTATION_CODE: -1" not in lines
            or "INSTRUMENTATION_RESULT: result=CAPTURED" not in lines
            or "INSTRUMENTATION_RESULT: captureId=" + capture_id not in lines):
        raise RuntimeError("Instrumentation did not complete successfully; see .log")
    raw = subprocess.check_output(adb + ["exec-out", "run-as", args.package, "cat", "files/probe-report.json"], timeout=30)
    report = json.loads(raw)
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    if (report.get("result") != "CAPTURED" or report.get("package") != args.package
            or report.get("mode") != args.mode or report.get("captureId") != capture_id):
        raise RuntimeError("Probe returned an error or a mismatching report")
    counts = {}
    for event in report["events"]:
        kind = event["kind"]
        counts[kind] = counts.get(kind, 0) + 1
    print(json.dumps({"result": "CAPTURED", "counts": counts, "report": str(args.output)}))


if __name__ == "__main__":
    main()
