# SPDX-License-Identifier: AGPL-3.0-or-later
"""A crashed worker JVM must be visible on a run whose tests all passed."""
import os
import re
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


def killed(signal, thread=30301, name="java"):
    """What the kernel logs of a process that a signal ended."""
    return ("[ 4448.370151] %s: %s: potentially unexpected fatal signal %d.\n"
            "[ 4448.370161] CPU: 1 UID: 0 PID: %d Comm: %s Not tainted 6.17.0\n") % (name, name, signal, thread, name)


@unittest.skipIf(os.name == "nt", "the script runs on the Linux runners")
class CrashReportTest(unittest.TestCase):
    def collect(self, reports, kernel_log=""):
        with tempfile.TemporaryDirectory() as temp:
            work, other, dest, output = (Path(temp, name) for name in ("work", "tmp", "dest", "output"))
            work.mkdir()
            other.mkdir()
            if kernel_log is not None:
                Path(temp, "kernel.log").write_text(kernel_log, encoding="utf-8")
            for folder, name, text in reports:
                Path(temp, folder, name).write_bytes(text if isinstance(text, bytes) else text.encode("utf-8"))
            done = subprocess.run(["bash", str(ROOT / SCRIPT), str(dest), str(Path(temp, "kernel.log")), str(work), str(other)], text=True,
                                  capture_output=True, env={**os.environ, "GITHUB_OUTPUT": str(output)})
            self.assertEqual(0, done.returncode, done.stderr)
            copied = {path.name: path.read_bytes() for path in sorted(dest.iterdir())} if dest.exists() else {}
            return done.stdout, output.read_text(encoding="utf-8"), copied

    def test_every_report_is_copied_and_named_in_a_warning(self):
        out, output, copied = self.collect([("work", "hs_err_pid4242.log", REPORT), ("tmp", "hs_err_pid7.log", "")])
        self.assertIn("::warning title=JVM crash::hs_err_pid4242.log: SIGSEGV (0xb) at pc=0x00007f00, pid=4242, "
                      "tid=4243; C  [libstdc++.so.6+0xa5f1c]  __gxx_personality_v0+0x2c; "
                      "com._1c.g5.v8.dt.internal.pm.process.Worker", out)
        self.assertIn("::warning title=JVM crash::hs_err_pid7.log: unknown signal; unknown frame", out)
        self.assertEqual("count=2\n", output)
        self.assertEqual({"hs_err_pid4242.log": REPORT.encode(), "hs_err_pid7.log": b""}, copied)

    def test_the_reports_are_counted_without_a_kernel_log_too(self):
        self.assertEqual("count=1\n", self.collect([("work", "hs_err_pid4242.log", REPORT)], None)[1])

    def test_a_run_without_a_crash_warns_about_nothing(self):
        out, output, copied = self.collect([("work", "other.log", REPORT)])
        self.assertNotIn("::warning", out)
        self.assertEqual("count=0\n", output)
        self.assertEqual({}, copied)

    def test_a_process_that_aborted_without_a_report_is_named_from_the_kernel_log(self):
        line = "[ 4448.370151] java: java: potentially unexpected fatal signal 6."
        log = line + "\n[ 4448.370161] CPU: 1 UID: 0 PID: 30301 Comm: java\n"
        out, output, copied = self.collect([], log)
        self.assertIn("::warning title=Process crash::" + line, out)
        self.assertEqual("count=1\n", output)
        self.assertEqual({"kernel.log": log.encode()}, copied)

    def test_a_fatal_glib_error_without_a_report_is_named_from_the_kernel_log(self):
        line = "[ 2233.316018] java: DT Graphics: potentially unexpected fatal signal 5."
        out, output, copied = self.collect([], line + "\n")
        self.assertIn("::warning title=Process crash::" + line, out)
        self.assertEqual("count=1\n", output)
        self.assertEqual(["kernel.log"], list(copied))

    def test_every_signal_that_ends_a_process_with_a_core_is_a_crash(self):
        for signal in (4, 5, 6, 7, 8, 11, 24, 25, 31):
            with self.subTest(signal=signal):
                out, output, _ = self.collect([], killed(signal))
                self.assertEqual(1, out.count("::warning title=Process crash::"))
                self.assertEqual("count=1\n", output)

    def test_every_process_in_the_kernel_log_counts(self):
        lines = [killed(6, 11), killed(11, 12, "bash"), killed(6, 13)]
        out, output, _ = self.collect([], "[ 1.0] booted\n" + "".join(lines))
        self.assertEqual([line.split("\n")[0] for line in lines], re.findall("(?m)^::warning title=Process crash::(.*)$", out))
        self.assertEqual("count=3\n", output)
        self.assertEqual("count=2\n", self.collect([], "".join(line.split("\n")[0] + "\n" for line in lines[:2]))[1], "nor does it take the lines between")

    def test_a_jvm_that_aborts_after_its_report_is_one_crash(self):
        for case, log, expected in (("the same thread", killed(6, 4243), 1), ("another process", killed(6, 5000), 2),
                                    ("another signal", killed(11, 4243), 2), ("both", killed(6, 5000) + killed(6, 4243), 2)):
            with self.subTest(case):
                out, output, _ = self.collect([("work", "hs_err_pid4242.log", REPORT)], log)
                self.assertEqual("count=%d\n" % expected, output, out)
                self.assertEqual(expected, out.count("::warning"))

    def test_a_report_without_a_signal_says_what_it_is(self):
        for text in ("Internal Error (sharedRuntime.cpp:1), pid=9, tid=10", "Out of Memory Error (os_linux.cpp:2927), pid=9, tid=10"):
            with self.subTest(text):
                out, _, _ = self.collect([("work", "hs_err_pid9.log", "#\n#  %s\n#\n" % text)])
                self.assertIn("::warning title=JVM crash::hs_err_pid9.log: %s; unknown frame\n" % text, out)

    def test_a_report_with_a_byte_that_is_no_text_is_read(self):
        out, _, _ = self.collect([("work", "hs_err_pid4242.log", b"\0\377\n" + REPORT.encode())])
        self.assertIn("hs_err_pid4242.log: SIGSEGV (0xb) at pc=0x00007f00, pid=4242, tid=4243; C  [libstdc++.so.6+0xa5f1c]", out)

    def test_two_reports_of_one_name_are_both_kept(self):
        other = "#  SIGBUS (0x7) at pc=0x1, pid=7, tid=8\n"
        _, output, copied = self.collect([("work", "hs_err_pid7.log", REPORT), ("tmp", "hs_err_pid7.log", other)])
        self.assertEqual("count=2\n", output)
        self.assertEqual({"hs_err_pid7.log": other.encode(), "hs_err_pid7.log.~1~": REPORT.encode()}, copied, "the later one takes the name")

    @unittest.skipIf(getattr(os, "geteuid", lambda: 0)() == 0, "root reads every file")
    def test_a_report_that_cannot_be_read_hides_no_other(self):
        with tempfile.TemporaryDirectory() as temp:
            for name in ("hs_err_pid1.log", "hs_err_pid2.log"):
                Path(temp, name).write_text(REPORT, encoding="utf-8")
            Path(temp, "hs_err_pid1.log").chmod(0)
            Path(temp, "kernel.log").touch()
            done = subprocess.run(["bash", str(ROOT / SCRIPT), temp + "/dest", temp + "/kernel.log", temp], text=True, capture_output=True,
                                  env={**os.environ, "GITHUB_OUTPUT": temp + "/output"})
            self.assertEqual((0, "count=2\n"), (done.returncode, Path(temp, "output").read_text()), done.stderr)
            self.assertIn("hs_err_pid1.log: unknown signal; unknown frame\n", done.stdout)
            self.assertIn("hs_err_pid2.log: SIGSEGV", done.stdout)

    @unittest.skipIf(getattr(os, "geteuid", lambda: 0)() == 0, "root reads every file")
    def test_a_report_that_cannot_be_read_is_named_and_does_not_fail_the_upload(self):
        with tempfile.TemporaryDirectory() as temp:
            Path(temp, "hs_err_pid1.log").write_text(REPORT, encoding="utf-8")
            Path(temp, "hs_err_pid1.log").chmod(0)
            Path(temp, "kernel.log").touch()
            done = subprocess.run(["bash", str(ROOT / SCRIPT), temp + "/dest", temp + "/kernel.log", temp], text=True, capture_output=True,
                                  env={**os.environ, "GITHUB_OUTPUT": temp + "/output"})
            self.assertEqual((0, "count=1\n", []), (done.returncode, Path(temp, "output").read_text(), os.listdir(temp + "/dest")), done.stderr)
            self.assertIn("::warning title=JVM crash::hs_err_pid1.log cannot be copied", done.stdout)
        self.assertIn("          if-no-files-found: warn", self.step("Upload JVM crash reports"), "an empty folder is no failure of the job")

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

    def step(self, name):
        workflow = (ROOT / ".github/workflows/e2e-tests.yml").read_text(encoding="utf-8").replace("\r\n", "\n")
        self.assertEqual(1, workflow.count("- name: %s\n" % name))
        return re.split(r"\n      - |\n  \w", workflow.split("- name: %s\n" % name, 1)[1], maxsplit=1)[0] + "\n"

    def run_step(self, name, sudo, folder):
        """The script of a step, run as written with a stand-in for sudo. folder stands for the runner's folders."""
        script = re.search(r"\n        run: (?:\|\n((?:          .*\n)+)|(.+)\n)", self.step(name))
        text = re.sub("(?m)^          ", "", script[1]) if script[1] else script[2] + "\n"
        for name in ("bin", "work", "tmp"):
            Path(folder, name).mkdir(exist_ok=True)
        Path(folder, "bin", "sudo").write_text("#!/bin/bash\n" + sudo, encoding="utf-8")
        Path(folder, "bin", "sudo").chmod(0o755)
        env = {**os.environ, "PATH": folder + "/bin:" + os.environ["PATH"], "RUNNER_TEMP": folder, "GITHUB_WORKSPACE": folder + "/work", "GITHUB_OUTPUT": folder + "/output"}
        return subprocess.run(["bash", "--noprofile", "--norc", "-eo", "pipefail", "-c", text.replace(" /tmp\n", " %s/tmp\n" % folder)], cwd=ROOT, env=env, text=True, capture_output=True)

    def test_the_step_reads_the_kernel_log_and_hands_both_kinds_of_crashes_to_the_upload(self):
        name = "Collect JVM crash reports"
        with tempfile.TemporaryDirectory() as temp:
            Path(temp, "work").mkdir()
            Path(temp, "work", "hs_err_pid4242.log").write_text(REPORT, encoding="utf-8")
            done = self.run_step(name, '[ "$*" = dmesg ] && printf "%s"' % killed(11).replace("\n", "\\n"), temp)
            self.assertEqual((0, ""), (done.returncode, done.stderr))
            self.assertEqual("count=2\n", Path(temp, "output").read_text())
            saved = {name: Path(temp, "jvm-crash-reports", name).read_text(encoding="utf-8") for name in sorted(os.listdir(temp + "/jvm-crash-reports"))}
            self.assertEqual({"hs_err_pid4242.log": REPORT, "kernel.log": killed(11)}, saved)
        self.assertIn("        id: crashes\n        if: always()\n", self.step(name))
        upload = self.step("Upload JVM crash reports")
        self.assertIn("        if: ${{ always() && steps.crashes.outputs.count != '' && steps.crashes.outputs.count != '0' }}\n", upload)
        self.assertIn("          path: ${{ runner.temp }}/jvm-crash-reports\n", upload)

    def test_a_kernel_log_that_cannot_be_read_is_a_warning_and_hides_no_report(self):
        with tempfile.TemporaryDirectory() as temp:
            Path(temp, "work").mkdir()
            Path(temp, "work", "hs_err_pid4242.log").write_text(REPORT, encoding="utf-8")
            done = self.run_step("Collect JVM crash reports", "exit 1", temp)
            self.assertEqual((0, "count=1\n"), (done.returncode, Path(temp, "output").read_text()), done.stderr)
            self.assertIn("::warning title=Process crash::the kernel log cannot be read", done.stdout)

    def test_the_kernel_is_told_to_log_fatal_signals(self):
        with tempfile.TemporaryDirectory() as temp:
            self.assertEqual(0, self.run_step("Log fatal signals", 'echo "$*" >> "$RUNNER_TEMP/asked"', temp).returncode)
            self.assertEqual("sysctl -w kernel.print-fatal-signals=1\n", Path(temp, "asked").read_text())

    def test_a_change_of_the_script_starts_every_run_of_the_job(self):
        for path in sorted((ROOT / ".github/workflows").glob("*.yml")):
            text = path.read_text(encoding="utf-8")
            if "uses: ./.github/workflows/e2e-tests.yml" in text and "\n    paths:" in text:
                with self.subTest(path.name):
                    self.assertIn('      - "%s"' % SCRIPT, text)

    def test_the_kernel_logs_fatal_signals_before_any_jvm_starts(self):
        workflow = (ROOT / ".github/workflows/e2e-tests.yml").read_text(encoding="utf-8")
        job = workflow.split("\n  build:\n", 1)[1].split("\n  report:\n", 1)[0].split("\n    steps:\n")[2]
        at = job.index("kernel.print-fatal-signals=1")
        self.assertLess(at, job.index('- name: "EDT setup 1/8'), "before EDT is set up, booted, or attached to over stdio")
        step = job[:at].rsplit("- name:", 1)[1] + job[at:].split("- name:", 1)[0]
        self.assertNotIn("if:", step, "on every shard")


if __name__ == "__main__":
    unittest.main()
