import pathlib
import runpy
import subprocess
import sys
import unittest
from unittest.mock import patch


class DeviceCheckRunnerTest(unittest.TestCase):
    def run_script(self, name, args, result):
        with patch.object(sys, "argv", [name, *args]), patch(
            "subprocess.run", return_value=result
        ) as invoke:
            runpy.run_path(str(pathlib.Path(__file__).parent / name), run_name="__main__")
        return invoke.call_args.args[0]

    def test_default_matches_debug_application_id(self):
        for script in ("test_framework_config.py", "test_environment_refresh.py"):
            with self.subTest(script=script):
                command = self.run_script(script, [], subprocess.CompletedProcess([], 0, "result=PASS\n", ""))
                self.assertEqual(
                    "com.vincenthzr.locationspoofer.dev.test/"
                    "com.vincenthzr.locationspoofer.SystemFilesInstrumentation", command[-1]
                )

    def test_explicit_test_package_and_device(self):
        command = self.run_script("test_environment_refresh.py", [
            "--test-package", "com.vincenthzr.locationspoofer.coloros17.test",
            "--serial", "test-device",
        ], subprocess.CompletedProcess([], 0, "result=PASS\n", ""))
        self.assertEqual(["adb", "-s", "test-device", "shell", "am", "instrument"], command[:6])
        self.assertIn("environment-refresh", command)
        self.assertTrue(command[-1].startswith("com.vincenthzr.locationspoofer.coloros17.test/"))

    def test_successful_adb_exit_without_test_pass_is_failure(self):
        with self.assertRaises(SystemExit):
            self.run_script("test_framework_config.py", [], subprocess.CompletedProcess([], 0, "INSTRUMENTATION_FAILED\n", ""))


if __name__ == "__main__":
    unittest.main()
