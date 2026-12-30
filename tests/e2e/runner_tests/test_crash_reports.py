# SPDX-License-Identifier: AGPL-3.0-or-later
"""A crashed worker JVM must be visible on a run whose tests all passed."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ".github/scripts/collect-crash-reports.sh"
REPORT = """#
# A fatal error has been detected by the Java Runtime Environment:
#
#  SIGSEGV (0xb) at pc=0x00007f00, pid=4242, tid=4243
#
# Problematic frame:
# C  [libstdc++.so.6+0xa5f1c]  __gxx_personality_v0+0x2c
#
Command Line: -Xmx1g com._1c.g5.v8.dt.internal.pm.process.Worker 5005
"""


@unittest.skipIf(os.name == "nt", "the script runs on the Linux runners")
class CrashReportTest(unittest.TestCase):
    def collect(self, reports, kernel_log=""):
        with tempfile.TemporaryDirectory() as temp:
            work, other, dest, output = (Path(temp, name) for name in ("work", "tmp", "dest", "output"))
            work.mkdir()
            other.mkdir()
            Path(temp, "kernel.log").write_text(kernel_log, encoding="utf-8")
            for folder, name, text in reports:
                Path(temp, folder, name).write_text(text, encoding="utf-8")
            done = subprocess.run(["bash", str(ROOT / SCRIPT), str(dest), str(Path(temp, "kernel.log")), str(work), str(other)], text=True,
                                  capture_output=True, env={**os.environ, "GITHUB_OUTPUT": str(output)})
            self.assertEqual(0, done.returncode, done.stderr)
            copied = sorted(path.name for path in dest.iterdir()) if dest.exists() else []
            return done.stdout, output.read_text(encoding="utf-8"), copied

    def test_every_report_is_copied_and_named_in_a_warning(self):
        out, output, copied = self.collect([("work", "hs_err_pid4242.log", REPORT), ("tmp", "hs_err_pid7.log", "")])
        self.assertIn("::warning title=JVM crash::hs_err_pid4242.log: SIGSEGV (0xb) at pc=0x00007f00, pid=4242, "
                      "tid=4243; C  [libstdc++.so.6+0xa5f1c]  __gxx_personality_v0+0x2c; "
                      "com._1c.g5.v8.dt.internal.pm.process.Worker", out)
        self.assertIn("::warning title=JVM crash::hs_err_pid7.log: unknown signal; unknown frame", out)
        self.assertEqual("count=2\n", output)
        self.assertEqual(["hs_err_pid4242.log", "hs_err_pid7.log"], copied)

    def test_a_run_without_a_crash_warns_about_nothing(self):
        out, output, copied = self.collect([("work", "other.log", REPORT)])
        self.assertNotIn("::warning", out)
        self.assertEqual("count=0\n", output)
        self.assertEqual([], copied)

    def test_a_process_that_aborted_without_a_report_is_named_from_the_kernel_log(self):
        line = "[ 4448.370151] java: java: potentially unexpected fatal signal 6."
        out, output, copied = self.collect([], line + "\n[ 4448.370161] CPU: 1 UID: 0 PID: 30301 Comm: java\n")
        self.assertIn("::warning title=Process crash::" + line, out)
        self.assertEqual("count=1\n", output)
        self.assertEqual(["kernel.log"], copied)

    def test_a_fatal_glib_error_without_a_report_is_named_from_the_kernel_log(self):
        line = "[ 2233.316018] java: DT Graphics: potentially unexpected fatal signal 5."
        out, output, copied = self.collect([], line + "\n")
        self.assertIn("::warning title=Process crash::" + line, out)
        self.assertEqual("count=1\n", output)
        self.assertEqual(["kernel.log"], copied)

    def test_a_thread_dump_or_a_stop_is_not_a_crash(self):
        for signal in (3, 9, 15):
            with self.subTest(signal=signal):
                out, output, _ = self.collect([], "[ 1.0] java: java: potentially unexpected fatal signal %d.\n" % signal)
                self.assertNotIn("::warning", out)
                self.assertEqual("count=0\n", output)

    def test_the_e2e_workflow_collects_the_reports_even_after_a_failed_step(self):
        workflow = (ROOT / ".github/workflows/e2e-tests.yml").read_text(encoding="utf-8")
        step = workflow.split("- name: Collect JVM crash reports", 1)[1].split("- name:", 1)[0]
        self.assertIn("if: always()", step)
        self.assertIn(SCRIPT, step)
        self.assertIn('"$RUNNER_TEMP/kernel.log" "$GITHUB_WORKSPACE" /tmp', step)

    def test_the_kernel_logs_fatal_signals_before_any_jvm_starts(self):
        workflow = (ROOT / ".github/workflows/e2e-tests.yml").read_text(encoding="utf-8")
        job = workflow.split("\n  build:\n", 1)[1].split("\n  report:\n", 1)[0].split("\n    steps:\n")[2]
        at = job.index("kernel.print-fatal-signals=1")
        self.assertLess(at, job.index('- name: "EDT setup 1/8'), "before EDT is set up, booted, or attached to over stdio")
        step = job[:at].rsplit("- name:", 1)[1] + job[at:].split("- name:", 1)[0]
        self.assertNotIn("if:", step, "on every shard")


if __name__ == "__main__":
    unittest.main()
