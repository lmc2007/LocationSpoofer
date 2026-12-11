"""Assert consumer-visible probe behavior. Never infer PASS from CAPTURED alone."""
import argparse
import json
import math
import statistics
from pathlib import Path


def check_location(report, latitude, longitude, altitude, required):
    errors = []
    events = report.get("events", [])
    for kind in required:
        values = [e for e in events if e.get("kind") == kind and "latitude" in e]
        if not values:
            errors.append(f"No non-null {kind} location")
        for value in values:
            if not (math.isclose(value["latitude"], latitude, abs_tol=0.00001)
                    and math.isclose(value["longitude"], longitude, abs_tol=0.00001)):
                errors.append(f"{kind} coordinates differ from the configured position")
                break
            if altitude is not None and (not value.get("hasAltitude") or
                                        not math.isclose(value["altitude"], altitude, abs_tol=0.05)):
                errors.append(f"{kind} altitude differs from the configured altitude")
                break
            if altitude is not None and value.get("hasMslAltitude"):
                errors.append(f"{kind} retained an unrelated real MSL altitude")
                break
    return errors


def check_steps(report, cadence):
    errors = []
    samples = [e for e in report.get("events", []) if e.get("kind") == "sensor"]
    counter = [e for e in samples if e["type"] == 19]
    detector = [e for e in samples if e["type"] == 18]
    if len(counter) < 4 or len(detector) < 4:
        return ["Too few counter/detector events to verify cadence and pairing"]
    def finite(value):
        return isinstance(value, (float, int)) and not isinstance(value, bool) and math.isfinite(value)

    for event in counter + detector:
        values = event.get("values")
        if not isinstance(values, list) or not values or not finite(values[0]):
            errors.append("Missing or nonfinite step value")
        timestamp = event.get("timestampNs")
        if not finite(timestamp) or timestamp <= 0:
            errors.append("Missing or invalid step timestamp")
    if errors:
        return sorted(set(errors))
    for kind, stream in [("counter", counter), ("detector", detector)]:
        timestamps = [e["timestampNs"] for e in stream]
        if any(b <= a for a, b in zip(timestamps, timestamps[1:])):
            errors.append(f"{kind} timestamps are not strictly increasing")
    counter_by_time = {e["timestampNs"]: e for e in counter}
    if any(e["timestampNs"] not in counter_by_time for e in detector):
        errors.append("A step detector event has no counter event at the same timestamp")
    if any(e["values"][0] != 1 for e in detector):
        errors.append("A detector event does not represent one step")
    paired = [counter_by_time[e["timestampNs"]]["values"][0] for e in detector if e["timestampNs"] in counter_by_time]
    first_timestamp = detector[0]["timestampNs"]
    earlier = [e for e in counter if e["timestampNs"] < first_timestamp]
    first_counter = counter_by_time.get(first_timestamp)
    if earlier and first_counter is not None:
        baseline = max(earlier, key=lambda e: e["timestampNs"])["values"][0]
        if first_counter["values"][0] != baseline + 1:
            errors.append("First paired detector did not increment the observed counter baseline")
    if any(b != a + 1 for a, b in zip(paired, paired[1:])):
        errors.append("Counter did not increment by one per paired detector event")
    periods = [(b["timestampNs"] - a["timestampNs"]) / 1e9 for a, b in zip(detector, detector[1:])]
    if periods and min(periods) > 0:
        measured = 60 / statistics.median(periods)
        if abs(measured - cadence) > 2:
            errors.append(f"Median cadence {measured:.2f} differs from requested {cadence}")
        mean_cadence = 60 * (len(detector) - 1) / ((detector[-1]["timestampNs"] - detector[0]["timestampNs"]) / 1e9)
        if abs(mean_cadence - cadence) > 2:
            errors.append(f"Overall cadence {mean_cadence:.2f} differs from requested {cadence}")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    modes = parser.add_subparsers(dest="check", required=True)
    location = modes.add_parser("location")
    location.add_argument("--latitude", type=float, required=True)
    location.add_argument("--longitude", type=float, required=True)
    location.add_argument("--altitude", type=float)
    location.add_argument("--required", nargs="+", default=["last:gps", "current", "continuous"])
    steps = modes.add_parser("steps")
    steps.add_argument("--cadence", type=float, required=True)
    args = parser.parse_args()
    report = json.loads(args.report.read_text(encoding="utf-8"))
    errors = []
    if report.get("result") != "CAPTURED":
        errors.append("Capture itself failed")
    if args.check == "location":
        if report.get("mode") != "location":
            errors.append("Not a location capture")
        errors += check_location(report, args.latitude, args.longitude, args.altitude, args.required)
        stopped = [e for e in report.get("events", []) if e.get("kind") == "after-stop"]
        if len(stopped) != 1 or stopped[0].get("additionalEvents") != 0:
            errors.append("Missing clean post-stop observation")
    else:
        if report.get("mode") != "sensors":
            errors.append("Not a sensor capture")
        errors += check_steps(report, args.cadence)
    result = {"result": "FAIL" if errors else "PASS", "check": args.check, "errors": errors}
    print(json.dumps(result, indent=2))
    raise SystemExit(bool(errors))


if __name__ == "__main__":
    main()
