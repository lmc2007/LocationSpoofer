import copy
import unittest

from check_probe import check_location, check_steps


class ProbeChecksTest(unittest.TestCase):
    def steps(self):
        events = []
        for i in range(8):
            for sensor, value in [(19, 100 + i), (18, 1)]:
                events.append({"kind": "sensor", "type": sensor,
                               "timestampNs": 1_000_000_000 + i * 500_000_000,
                               "values": [value]})
        return {"events": events}

    def test_paired_cadence_passes(self):
        self.assertEqual([], check_steps(self.steps(), 120))

    def test_first_detector_must_increment_an_observed_counter_baseline(self):
        report = self.steps()
        report['events'].insert(0, {'kind': 'sensor', 'type': 19,
            'timestampNs': 500_000_000, 'values': [100]})
        self.assertIn('First paired detector did not increment the observed counter baseline',
                      check_steps(report, 120))
        report['events'][0]['values'] = [99]
        self.assertEqual([], check_steps(report, 120))

    def test_dropped_counter_and_wrong_cadence_fail(self):
        report = self.steps()
        report["events"].pop(4)
        self.assertTrue(check_steps(report, 120))
        self.assertTrue(check_steps(self.steps(), 165))

    def test_nonfinite_and_missing_step_values_fail_without_crashing(self):
        for invalid in [[], [None], [float("nan")], [float("inf")]]:
            report = copy.deepcopy(self.steps())
            report["events"][0]["values"] = invalid
            self.assertTrue(check_steps(report, 120))

    def test_missing_or_nonfinite_timestamp_fails_without_crashing(self):
        for invalid in [None, float("nan"), float("inf")]:
            report = copy.deepcopy(self.steps())
            report["events"][0]["timestampNs"] = invalid
            self.assertTrue(check_steps(report, 120))

    def test_stationary_location_requires_every_requested_path(self):
        value = {"kind": "current", "latitude": 37.0, "longitude": -122.0,
                 "hasAltitude": True, "altitude": 123.5, "hasMslAltitude": False}
        self.assertEqual([], check_location({"events": [value]}, 37, -122, 123.5, ["current"]))
        self.assertTrue(check_location({"events": [value]}, 37, -122, 123.5, ["continuous"]))
        value["hasMslAltitude"] = True
        self.assertTrue(check_location({"events": [value]}, 37, -122, 123.5, ["current"]))


if __name__ == "__main__":
    unittest.main()
