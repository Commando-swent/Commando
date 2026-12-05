"""Tests for discovering moved emulator suites and validating their coverage reports."""

# AI assistance: OpenAI Codex.
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import sys
import tempfile
import unittest


CI_SCRIPTS = Path(__file__).resolve().parent


class CiChecksTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def write(self, path, content):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(content)
        return file

    def run_emulator_discovery(self):
        runner = self.write("scripts/ci/run-firebase-emulator-tests.sh", "")
        shutil.copyfile(CI_SCRIPTS / runner.name, runner)
        self.write("firebase.json", '{"firestore":{"rules":"firestore.rules"}}')
        self.write("firebase.firestore-open-test.json", "{}")
        self.write("firestore.rules", "")
        stub = self.write("bin/npx", '#!/bin/sh\nprintf "%s\\n" "$@"\n')
        stub.chmod(0o755)
        return subprocess.run(
            ["bash", str(runner)],
            env={**os.environ, "PATH": f"{stub.parent}:{os.environ['PATH']}"},
            capture_output=True, text=True, check=False,
        )

    def test_discovers_emulator_profiles_across_old_and_new_packages(self):
        for prefix, profile in (
            ("com.android.sample", "auth"),
            ("com.commando.app", "firestore.adapter"),
            ("com.commando.app", "firestore.security"),
        ):
            package = f"{prefix}.emulator.{profile}"
            self.write(f"app/src/test/java/{package.replace('.', '/')}/SuiteEmulatorTest.kt",
                       f"package {package}\n")

        result = self.run_emulator_discovery()
        self.assertEqual(result.returncode, 0, result.stderr)
        for profile in ("auth", "firestoreAdapter", "firestoreSecurity"):
            self.assertIn(f"--run-gradle-profile {profile}", result.stdout)

    def test_discovers_packages_with_crlf_and_optional_semicolon(self):
        fixture = self.write(
            "app/src/test/java/com/commando/app/emulator/auth/AuthEmulatorTest.kt", ""
        )
        for suffix in ("\r\n", ";\n", ";\r\n"):
            with self.subTest(suffix=suffix):
                fixture.write_bytes(
                    f"package com.commando.app.emulator.auth{suffix}".encode("ascii")
                )

                result = self.run_emulator_discovery()
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn("--run-gradle-profile auth", result.stdout)

    def test_rejects_a_package_that_does_not_match_its_path(self):
        self.write("app/src/test/java/com/commando/app/emulator/auth/AuthEmulatorTest.kt",
                   "package com.android.sample.emulator.auth\n")

        result = self.run_emulator_discovery()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("must declare package com.commando.app.emulator.auth", result.stderr)

    def test_missing_test_root_fails_discovery(self):
        result = self.run_emulator_discovery()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("app/src/test", result.stderr)

    def test_coverage_requires_covered_main_source_under_the_reported_package(self):
        sources = self.root / "src"
        report = self.write("report.xml", """<report name="app">
          <package name="com/commando/app">
            <class name="com/commando/app/MainActivity" sourcefilename="MainActivity.kt"/>
            <sourcefile name="MainActivity.kt"><counter type="LINE" missed="0" covered="1"/></sourcefile>
          </package>
        </report>""")
        command = [sys.executable, str(CI_SCRIPTS / "validate-jacoco-report.py"),
                   str(report), str(sources)]

        self.write("src/com/android/sample/MainActivity.kt", "package com.android.sample\n")
        unrelated = subprocess.run(command, capture_output=True, text=True, check=False)
        self.assertNotEqual(unrelated.returncode, 0)

        self.write("src/com/commando/app/MainActivity.kt", "package com.commando.app\n")
        covered = subprocess.run(command, capture_output=True, text=True, check=False)
        self.assertEqual(covered.returncode, 0, covered.stderr)

    def run_lcov_validation(self):
        return subprocess.run(
            [sys.executable, str(CI_SCRIPTS / "validate-lcov-report.py"), "lcov.info"],
            cwd=self.root, capture_output=True, text=True, check=False,
        )

    def test_lcov_accepts_repository_relative_production_sources(self):
        self.write("functions/src/handler.js", "exports.handler = () => 1;\n")
        self.write("functions/src/nested/other.js", "exports.other = () => 2;\n")
        self.write("lcov.info", """TN:
SF:functions/src/handler.js
BRDA:1,0,0,2
BRDA:1,0,1,0
BRDA:1,0,2,-
DA:1,2147483647
end_of_record
SF:functions/src/nested/other.js
DA:1,0
end_of_record
""")
        result = self.run_lcov_validation()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("2 Functions production source", result.stdout)

    def test_lcov_rejects_checksum_row_with_the_only_positive_hit(self):
        self.write("functions/src/handler.js", "exports.handler = () => 1;\nexports.other = 0;\n")
        self.write("lcov.info", """SF:functions/src/handler.js
DA:1,1,8ZtlTgFVnU6GKWAw+ZB3kA==
DA:2,0
end_of_record
""")
        result = self.run_lcov_validation()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Invalid LCOV line data: DA:1,1,", result.stderr)

    def test_lcov_keeps_resolved_sources_inside_the_checkout(self):
        self.write("checkout/functions/src/handler.js", "exports.handler = () => 1;\n")
        self.write("external/handler.js", "exports.handler = () => 1;\n")
        report = self.write("lcov.info", "SF:functions/src/handler.js\nDA:1,1\nend_of_record\n")
        link = self.root / "linked-checkout"
        external_source_root = self.root / "other-checkout/functions/src"
        external_source_root.parent.mkdir(parents=True)
        try:
            link.symlink_to(self.root / "checkout", target_is_directory=True)
            external_source_root.symlink_to(self.root / "external", target_is_directory=True)
        except OSError as error:
            if getattr(error, "winerror", None) != 1314:
                raise
            self.skipTest("Creating symlinks requires Windows developer mode or elevated privileges")

        validate = runpy.run_path(str(CI_SCRIPTS / "validate-lcov-report.py"))["validate_report"]
        self.assertEqual(validate(report, link), 1)
        with self.assertRaisesRegex(ValueError, "functions/src must resolve within the checkout"):
            validate(report, self.root / "other-checkout")

    def test_lcov_rejects_malformed_line_and_branch_data(self):
        self.write("functions/src/handler.js", "exports.handler = () => 1;\n")
        cases = {
            "line": (
                "DA:1", "DA:1,", "DA:1,1,", "DA:1,1,with space",
                "DA:1,1,checksum,extra", "DA:1,-1", "DA:1,+1", "DA:1, 1",
                "DA:1,1_000", "DA:1,2147483648", "DA:0,1", "DA:one,1",
            ),
            "branch": (
                "BRDA:1,0,0", "BRDA:1,0,0,", "BRDA:1,0,0,1,",
                "BRDA:1,0,0,-,extra", "BRDA:1,,0,1", "BRDA:1,0,,1",
                "BRDA:1,-1,0,1", "BRDA:1,0,x,1", "BRDA:1,0,0,-1",
                "BRDA:1,0,0,1.5", "BRDA:1,0,0,2147483648", "BRDA:2,0,0,1",
            ),
        }
        for kind, entries in cases.items():
            for entry in entries:
                with self.subTest(entry=entry):
                    self.write(
                        "lcov.info", f"SF:functions/src/handler.js\nDA:1,1\n{entry}\nend_of_record\n"
                    )
                    result = self.run_lcov_validation()
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(f"Invalid LCOV {kind} data", result.stderr)

    def test_lcov_rejects_branch_data_outside_a_source_record(self):
        self.write("functions/src/handler.js", "exports.handler = () => 1;\n")
        self.write(
            "lcov.info", "SF:functions/src/handler.js\nDA:1,1\nend_of_record\nBRDA:1,0,0,1\n"
        )
        result = self.run_lcov_validation()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Invalid LCOV branch data", result.stderr)

    def test_lcov_rejects_missing_or_unusable_reports(self):
        missing = self.run_lcov_validation()
        self.assertNotEqual(missing.returncode, 0)
        self.assertIn("Invalid Functions LCOV report", missing.stderr)

        self.write("functions/src/handler.js", "exports.handler = () => 1;\n")
        self.write("functions/test/handler.test.js", "// Test fixture\n")
        record = "SF:functions/src/handler.js\nDA:1,1\nend_of_record\n"
        cases = {
            "empty": ("", "must contain covered lines"),
            "uncovered": (record.replace("DA:1,1", "DA:1,0"), "must contain covered lines"),
            "branch hits only": (
                record.replace("DA:1,1", "BRDA:1,0,0,1\nDA:1,0"), "must contain covered lines"
            ),
            "truncated": (record.replace("end_of_record\n", ""), "missing end_of_record"),
            "missing source": (record.replace("handler.js", "missing.js"), "must resolve"),
            "package relative": (record.replace("functions/src", "src"), "must resolve"),
            "outside source root": (
                record + record.replace("src/handler.js", "src/../test/handler.test.js"),
                "must resolve",
            ),
            "stale line number": (record.replace("DA:1,1", "DA:2,1"), "Invalid LCOV line data"),
        }
        for case, (content, error) in cases.items():
            with self.subTest(case=case):
                self.write("lcov.info", content)
                result = self.run_lcov_validation()
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(error, result.stderr)


if __name__ == "__main__":
    unittest.main()
