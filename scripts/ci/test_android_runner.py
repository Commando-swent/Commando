"""Regression checks for bounded Android execution and diagnostic cleanup."""
# AI assistance: OpenAI Codex.
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


class AndroidRunnerTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        (self.root / "bin").mkdir()
        self.runner = self.root / "runner.sh"
        shutil.copyfile(Path(__file__).with_name("run-android-emulator-tests.sh"), self.runner)
        self.tool("timeout", """
args = sys.argv[1:]
while args[0].startswith("--"):
    args.pop(0)
args.pop(0)  # duration; the CI runner supplies GNU timeout
if args[0] == "npx" and os.environ.get("SIMULATE_TIMEOUT"):
    sys.exit(124)
sys.exit(subprocess.call(args))
""")
        self.tool("npx", """
Path("firebase-args.json").write_text(json.dumps(sys.argv[1:]))
Path("firestore-debug.log").write_text("test emulator diagnostics")
sys.exit(int(os.environ.get("TEST_EXIT", "0")))
""")
        self.tool("adb", """
args = sys.argv[1:]
if args[0] in ("shell", "exec-out") and os.environ.get("DIAGNOSTIC_FAILURE"):
    sys.exit(19)
if args[0] == "logcat":
    print("I TestRunner: started: sampleTest(SampleClass)", flush=True)
if args[0] == "pull":
    if os.environ.get("PULL_FAILURE"):
        sys.exit(23)
    target = Path(args[-1])
    target.mkdir(parents=True, exist_ok=True)
    (target / "refund-test.png").write_bytes(b"test screenshot")
""")

    def tool(self, name, body):
        tool = self.root / "bin" / name
        tool.write_text(f"#!{sys.executable}\nimport json, os, subprocess, sys\nfrom pathlib import Path\n" + body)
        tool.chmod(0o755)

    def run_runner(self, **overrides):
        return subprocess.run(
            ["bash", str(self.runner)], cwd=self.root,
            env={**os.environ, "PATH": f"{self.root / 'bin'}:{os.environ['PATH']}", **overrides},
            text=True, capture_output=True, timeout=15, check=False,
        )

    def test_success_preserves_screenshots_and_required_emulator_arguments(self):
        result = self.run_runner()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.root / "app/build/outputs/device-screenshots/refund-test.png").exists())
        args = json.loads((self.root / "firebase-args.json").read_text())
        self.assertIn("demo-commando", args)
        self.assertIn("auth,firestore", args)
        command = args[-1]
        self.assertIn("connectedCheck", command)
        self.assertIn("firebaseEmulatorHost=10.0.2.2", command)
        self.assertIn("timeout_msec=180000", command)
        self.assertNotIn("notClass", command)

    def test_failed_tests_remain_failed_and_collect_device_and_firebase_logs(self):
        result = self.run_runner(TEST_EXIT="7")
        self.assertEqual(result.returncode, 7, result.stderr)
        diagnostics = self.root / "app/build/reports/ci-android"
        for name in ("logcat.txt", "activity.txt", "processes.txt", "screen.png", "firestore-debug.log"):
            self.assertTrue((diagnostics / name).exists(), name)

    def test_command_timeout_is_not_converted_into_success(self):
        result = self.run_runner(SIMULATE_TIMEOUT="1")
        self.assertEqual(result.returncode, 124, result.stderr)
        self.assertTrue((self.root / "app/build/reports/ci-android/activity.txt").exists())

    def test_unresponsive_diagnostics_do_not_replace_the_test_failure(self):
        result = self.run_runner(TEST_EXIT="7", DIAGNOSTIC_FAILURE="1", PULL_FAILURE="1")
        self.assertEqual(result.returncode, 7, result.stderr)

    def test_missing_screenshots_still_fail_a_successful_run(self):
        result = self.run_runner(PULL_FAILURE="1")
        self.assertEqual(result.returncode, 23, result.stderr)


if __name__ == "__main__":
    unittest.main()
