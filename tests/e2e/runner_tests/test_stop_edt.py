"""The Stop EDT steps end EDT itself and all it started, not only the xvfb-run script (issue #1679)."""

import contextlib
import importlib.util
import io
import itertools
import math
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import types
import unittest
from unittest import mock


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / ".github/scripts/edt_scope.py"
# What xvfb-run does: it starts a display, runs its command as a child and cleans up when the command ends. The stand-in
# also traps TERM, which would else end bash halfway through a clean-up it had begun: `cleaned` is
# to tell that the wrapper was not killed, whenever it was asked.
WRAPPER = """#!/bin/bash
cd "$(dirname "$0")"
sleep 300 &
echo $! >> pids
trap : TERM
trap "kill $!; : > cleaned" EXIT
./launcher
"""
# The same, with a display and a wrapper that tell whether they were signalled before the JVM had ended: EDT's JVM must
# end first. They tell the order and no more: a wrapper that is slow to end after the JVM is asked as well, and how long
# it has is RunTest's to say, over its clock. It waits for its command with `wait`: bash runs a trap only once the command
# in its foreground has ended, so a wrapper that is signalled and then killed while the JVM hangs would not tell. The
# display writes `display-ready` once its trap is set, and start() waits for it: a TERM that came before would end the
# display and tell nothing.
ORDERED_WRAPPER = """#!/bin/bash
cd "$(dirname "$0")"
bash -c 'trap "[ -e jvm-ended ] || touch display-early; exit 0" TERM; : > display-ready; while :; do sleep 0.1; done' &
echo $! >> pids
trap "[ -e jvm-ended ] || touch wrapper-early" TERM
trap "kill $!; : > cleaned" EXIT
./launcher &
wait $!
"""
LAUNCHER = """#!/bin/bash
./java 300 &
echo $! >> pids
[ -n "$(head -c 2 java | grep '#!')" ] || touch ready
wait
"""
# Each relay starts the next one, in a session of its own, and ends, but only when it is told to. None ends on TERM.
RELAY = """#!/bin/bash
trap '' TERM
cd "$(dirname "$0")"
n=$(($1 + 1))
echo $$ >> relays
while [ ! -e "go-$n" ]; do sleep 0.02; done
setsid "$0" $n &
"""
# The scope, with a relay told to hand on each time it is about to signal what it holds: the relay it holds ends first,
# and one it does not know of runs instead. Three times in each phase; `handed` tells in which.
HANDING_SCOPE = """
import importlib.util, os, signal, sys, time
spec = importlib.util.spec_from_file_location("edt_scope", sys.argv[1])
scope = importlib.util.module_from_spec(spec)
spec.loader.exec_module(scope)
home, signal_all, handed = os.path.dirname(sys.argv[2]), scope.signal_all, []

def relays():
    with open(home + "/relays") as pids:
        return [int(pid) for pid in pids.read().split()]

def hand_on(tree, pids, sig):
    if handed.count(sig) < 3:
        before, end = relays(), time.monotonic() + 20
        open("%s/go-%d" % (home, len(before)), "w").close()
        while relays() == before or before[-1] in scope.processes():
            if time.monotonic() > end:
                sys.exit("the relay did not hand on")
            time.sleep(0.01)
        handed.append(sig)
        with open(home + "/handed", "a") as told:
            told.write(signal.Signals(sig).name + "\\n")
    return signal_all(tree, pids, sig)

scope.signal_all = hand_on
sys.exit(scope.run(sys.argv[2], sys.argv[3:]))
"""


def alive(pid):
    try:
        return Path("/proc/%d/stat" % pid).read_text().rsplit(")", 1)[1].split()[0] != "Z"
    except (OSError, IndexError):
        return False


def session(pid):
    return int(Path("/proc/%d/stat" % pid).read_text().rsplit(")", 1)[1].split()[3])


def numbers(path):
    return [int(line) for line in path.read_text().split()] if path.exists() else []


@unittest.skipUnless(sys.platform == "linux", "the scope runs on the Linux runners")
class StopEdtTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        self.scope = self.folder / "scope"
        self.scope.mkdir()

    def start(self, java, wrapper=WRAPPER, scope=(str(SCRIPT), "run")):
        """`edt_scope.py run` over a stand-in for `xvfb-run ... eclipse ...`; the JVM is a program with that name."""
        for name, text in {"xvfb-run": wrapper, "launcher": LAUNCHER, "java": java}.items():
            (self.folder / name).write_bytes(text if isinstance(text, bytes) else text.encode("utf-8"))
            (self.folder / name).chmod(0o755)
        scope = subprocess.Popen([sys.executable, *scope, str(self.scope), str(self.folder / "xvfb-run")],
                                 env=dict(os.environ, PIDS_OF_THIS_TEST="1"))
        self.addCleanup(self.end, scope)
        return self.until(lambda: (self.folder / "ready").exists() and len(numbers(self.folder / "pids")) >= 2
                          and (wrapper is not ORDERED_WRAPPER or (self.folder / "display-ready").exists()),
                          "the stand-in did not start") or numbers(self.folder / "pids")

    def end(self, scope):
        """What a failed test left: the scope and all below it."""
        if scope.poll() is None:
            (self.scope / "stop").write_text("1")
            try:
                scope.wait(timeout=60)
            except subprocess.TimeoutExpired:
                scope.kill()
                scope.wait()

    def until(self, condition, message, seconds=20):
        end = time.monotonic() + seconds
        while not condition():
            self.assertLess(time.monotonic(), end, message)
            time.sleep(0.05)

    def stop(self, *args, seconds="20"):
        """The stop step's whole output, both streams. How long EDT may take is the stop step's to say, as in CI: twenty
        seconds, as long as the tests themselves wait for a real process, unless a test looks at the kill and gives less."""
        run = subprocess.run([sys.executable, str(SCRIPT), "stop", *args], env=dict(os.environ, EDT_STOP_SECONDS=seconds),
                             capture_output=True, text=True, timeout=90)
        self.assertEqual(0, run.returncode, run.stderr)
        return run.stdout + run.stderr

    def test_edt_and_the_display_end_and_the_wrapper_cleans_up(self):
        pids = self.start(Path(shutil.which("sleep")).read_bytes())
        out = self.stop(str(self.scope))
        self.assertEqual("[edt] stopping EDT\n[edt] stopped, nothing left running\n", out)
        self.assertEqual([], [p for p in pids if alive(p)])
        self.assertTrue((self.folder / "cleaned").exists(), "the wrapper was left to clean up")

    def test_the_jvm_ends_before_the_display_or_the_wrapper_is_signalled(self):
        pids = self.start("#!/bin/bash\ntrap 'sleep 0.5; : > jvm-ended; exit 0' TERM\ntouch ready\nwhile :; do sleep 0.1; done\n",
                          ORDERED_WRAPPER)
        out = self.stop(str(self.scope), seconds="20")
        self.assertEqual("[edt] stopping EDT\n[edt] stopped, nothing left running\n", out)
        self.assertTrue((self.folder / "jvm-ended").exists(), "the JVM was asked to stop")
        # The order, which no delay changes. That a wrapper which ends in its two seconds is not signalled at all is
        # test_a_wrapper_that_ends_in_the_time_to_clean_up_is_never_asked, over RunTest's clock.
        for name in ("display-early", "wrapper-early"):
            self.assertFalse((self.folder / name).exists(), "the display or the wrapper was signalled while the JVM still ran")
        self.assertTrue((self.folder / "cleaned").exists(), "the wrapper was left to clean up")
        self.assertEqual([], [p for p in pids if alive(p)])

    def test_an_edt_that_does_not_end_is_killed_and_named(self):
        pids = self.start("#!/bin/bash\ntrap '' TERM\ntouch ready\nwhile :; do sleep 0.2; done\n")
        out = self.stop(str(self.scope), seconds="1")
        self.assertRegex(out, r"::warning::EDT did not stop by itself within 1 seconds; killed: .*\bjava\[%d\]" % pids[1])
        self.assertTrue(out.endswith("[edt] stopped, nothing left running\n"), out)
        self.assertEqual([], [p for p in pids if alive(p)])

    def test_a_process_that_left_the_session_and_the_environment_is_stopped_too(self):
        # A helper with a session of its own and a fresh environment: nothing about it says that EDT started it.
        self.start("#!/bin/bash\nsetsid -f env -i /bin/sh -c 'echo $$ > helper; exec /bin/sleep 300'\n"
                   "touch ready\nwhile :; do sleep 0.1; done\n")
        helper = self.folder / "helper"
        self.until(lambda: numbers(helper) and Path("/proc/%d/comm" % numbers(helper)[0]).read_text().strip() == "sleep",
                   "the helper did not start")
        helper = numbers(helper)[0]
        self.assertNotEqual(session(numbers(self.folder / "pids")[1]), session(helper), "the helper left EDT's session")
        self.assertNotIn(b"PIDS_OF_THIS_TEST=", Path("/proc/%d/environ" % helper).read_bytes(), "and not the environment it was started in")
        out = self.stop(str(self.scope), seconds="1")
        self.assertTrue(out.endswith("[edt] stopped, nothing left running\n"), out)
        self.assertFalse(alive(helper), out)

    def test_a_chain_of_processes_each_started_as_the_last_one_ends_is_followed_to_the_end(self):
        relay = self.folder / "relay"
        relay.write_text(RELAY)
        relay.chmod(0o755)
        self.addCleanup(self.kill_relays)
        self.start("#!/bin/bash\ntrap '' TERM\n%s 0 &\ntouch ready\nwhile :; do sleep 0.1; done\n" % relay,
                   scope=("-c", HANDING_SCOPE, str(SCRIPT)))
        self.until(lambda: numbers(self.folder / "relays"), "the first relay did not start")
        out = self.stop(str(self.scope), seconds="1")
        relays, handed = numbers(self.folder / "relays"), (self.folder / "handed").read_text().split()
        self.assertEqual({"SIGTERM", "SIGKILL"}, set(handed), "the chain was handed on while EDT was asked and while it was killed")
        self.assertEqual(len(handed) + 1, len(relays))
        self.assertEqual([relays[-1]], [int(p) for p in re.findall(r"\brelay\[(\d+)\]", out) if int(p) in relays],
                         "the others had ended before they were signalled")
        self.assertTrue(out.endswith("[edt] stopped, nothing left running\n"), out)
        self.assertEqual([], [p for p in relays + numbers(self.folder / "pids") if alive(p)], out)

    def kill_relays(self):
        for pid in numbers(self.folder / "relays"):
            with contextlib.suppress(OSError):
                if os.fsencode(self.folder / "relay") in Path("/proc/%d/cmdline" % pid).read_bytes():
                    os.kill(pid, signal.SIGKILL)

    def test_what_outlives_the_jvm_is_asked_to_stop_too(self):
        self.start("#!/bin/bash\nsetsid -f /bin/bash -c 'trap \": > asked; exit 0\" TERM; echo $$ > helper; while :; do sleep 0.1; done'\n"
                   "trap ': > jvm-ended; exit 0' TERM\ntouch ready\nwhile :; do sleep 0.1; done\n", ORDERED_WRAPPER)
        helper = self.folder / "helper"
        self.until(lambda: numbers(helper), "the helper did not start")
        out = self.stop(str(self.scope), seconds="20")
        self.assertEqual("[edt] stopping EDT\n[edt] stopped, nothing left running\n", out, "nothing had to be killed")
        self.assertTrue((self.folder / "asked").exists(), "the helper got TERM")
        for name in ("display-early", "wrapper-early"):
            self.assertFalse((self.folder / name).exists(), "the display or the wrapper was signalled while the JVM still ran")
        self.assertFalse(alive(numbers(helper)[0]))

    def test_neither_the_display_nor_the_wrapper_of_a_jvm_that_hangs_is_asked(self):
        pids = self.start("#!/bin/bash\ntrap : TERM\ntouch ready\nwhile :; do sleep 0.1; done\n", ORDERED_WRAPPER)
        out = self.stop(str(self.scope), seconds="9")
        self.assertRegex(out, r"::warning::EDT did not stop by itself within 9 seconds; killed: .*\bjava\[%d\]" % pids[1])
        # This JVM never ends, so no delay decides what follows. That what it has started is asked before the kill is
        # test_what_a_hanging_jvm_started_is_asked_at_two_thirds, over RunTest's clock: here it would have to answer in time.
        # The markers tell a TERM and no more: that neither gets any signal before the wait is over is that test's too.
        for name in ("display-early", "wrapper-early"):
            self.assertFalse((self.folder / name).exists(), "neither the display nor the wrapper did while the JVM ran")

    def test_a_scope_that_is_asked_to_end_stops_edt_first(self):
        pids = self.start("#!/bin/bash\ntrap ': > jvm-ended; exit 0' TERM\ntouch ready\nwhile :; do sleep 0.1; done\n")
        os.kill(numbers(self.scope / "pid")[0], signal.SIGTERM)
        self.until((self.scope / "report").exists, "the scope did not stop EDT")
        self.assertEqual("[edt] stopped, nothing left running\n", (self.scope / "report").read_text())
        self.assertTrue((self.folder / "jvm-ended").exists(), "the JVM was asked to stop")
        self.assertEqual([], [p for p in pids if alive(p)])
        self.assertTrue((self.folder / "cleaned").exists(), "the wrapper was left to clean up")

    def test_a_scope_that_was_killed_is_a_warning(self):
        pids = self.start(Path(shutil.which("sleep")).read_bytes())
        # The wrapper writes `cleaned` after it has ended its display, and the folder is removed only after that.
        self.addCleanup(self.until, lambda: (self.folder / "cleaned").exists() and not any(alive(p) for p in pids),
                        "the test left something running")
        self.addCleanup(os.kill, pids[1], signal.SIGKILL)  # the wrapper then ends the rest
        os.kill(numbers(self.scope / "pid")[0], signal.SIGKILL)
        # No time is measured here: that the stop step does not wait for a scope that is gone is StopStepTest's, over its clock.
        self.assertEqual("[edt] stopping EDT\n::warning::the process that ran EDT is gone without a report; what EDT started may still run\n",
                         self.stop(str(self.scope)))

    def test_edt_does_not_ignore_the_signals_python_ignores(self):
        pids = self.start(Path(shutil.which("sleep")).read_bytes())
        ignored = int(re.search(r"SigIgn:\s+(\w+)", Path("/proc/%d/status" % pids[1]).read_text())[1], 16)
        self.assertEqual(0, ignored & (1 << (signal.SIGPIPE - 1) | 1 << (signal.SIGXFSZ - 1)))

    def test_an_edt_that_ends_within_the_wait_is_no_warning(self):
        self.start("#!/bin/bash\ntrap 'sleep 0.5; exit 0' TERM\ntouch ready\nwhile :; do sleep 0.1; done\n")
        self.assertEqual("[edt] stopping EDT\n[edt] stopped, nothing left running\n", self.stop(str(self.scope), seconds="20"))

    def test_a_process_outside_the_scope_is_never_signalled(self):
        foreign = subprocess.Popen(["sleep", "300"])
        self.addCleanup(foreign.wait)
        self.addCleanup(foreign.kill)
        pids = self.start("#!/bin/bash\ntrap '' TERM\ntouch ready\nwhile :; do sleep 0.2; done\n")
        self.stop(str(self.scope), seconds="1")
        self.assertTrue(alive(foreign.pid), "a process EDT did not start lives on, through the kill too")
        self.assertEqual([], [p for p in pids if alive(p)])

    def test_an_edt_that_was_never_started_or_has_exited_is_not_an_error(self):
        for args in ([""], [], [str(self.folder / "never")]):
            with self.subTest(args=args):
                self.assertEqual("[edt] nothing to stop: EDT was not started\n", self.stop(*args))
        scope = subprocess.run([sys.executable, str(SCRIPT), "run", str(self.scope), "true"], timeout=30)
        self.assertEqual(0, scope.returncode)
        self.assertEqual("[edt] nothing to stop: EDT has already exited\n", self.stop(str(self.scope)))
        scope = subprocess.run([sys.executable, str(SCRIPT), "run", str(self.scope), str(self.folder / "never")], timeout=30)
        self.assertEqual(127, scope.returncode)
        self.assertRegex(self.stop(str(self.scope)), r"^\[edt\] EDT could not be started: ")

    def test_a_scope_that_starts_after_the_stop_step_starts_nothing(self):
        # The launch step exports the scope's folder before the scope publishes its pid; the job may be cancelled between.
        self.assertEqual("[edt] nothing to stop: EDT was not started\n", self.stop(str(self.scope)))
        scope = subprocess.Popen([sys.executable, str(SCRIPT), "run", str(self.scope), "sleep", "300"])
        self.addCleanup(self.end, scope)
        self.assertEqual(0, scope.wait(timeout=30), "the scope started EDT after the stop step had run")
        self.assertEqual("[edt] nothing to stop: EDT was not started\n", (self.scope / "report").read_text())

    @unittest.skipIf(getattr(os, "geteuid", lambda: 0)() == 0, "root writes into a read-only folder")
    def test_a_stop_step_that_cannot_write_is_a_warning_and_no_failure(self):
        (self.scope / "pid").write_text("%d\n" % os.getpid())
        self.scope.chmod(0o555)
        self.addCleanup(self.scope.chmod, 0o755)
        out = self.stop(str(self.scope))
        self.assertRegex(out, r"^::warning::EDT could not be stopped: Permission denied; what EDT started may still run\n$")
        self.assertNotIn(str(self.scope), out, "no path of the runner in the job's log")

    def test_a_report_that_cannot_be_read_is_a_warning_and_no_failure(self):
        (self.scope / "pid").write_text("%d\n" % os.getpid())
        (self.scope / "report").mkdir()
        out = self.stop(str(self.scope))
        self.assertRegex(out, r"^::warning::EDT could not be stopped: Is a directory; what EDT started may still run\n$")
        self.assertNotIn(str(self.scope), out, "no path of the runner in the job's log")

    def test_a_wait_that_is_not_a_number_of_seconds_is_the_default(self):
        for seconds in ("", "soon", "-1", "nan", "inf"):
            with self.subTest(seconds=seconds):
                shutil.rmtree(self.scope)
                self.scope.mkdir()
                (self.folder / "ready").unlink(missing_ok=True)
                (self.folder / "pids").unlink(missing_ok=True)
                self.start(Path(shutil.which("sleep")).read_bytes())
                out = self.stop(str(self.scope), seconds=seconds)
                self.assertEqual("[edt] stopping EDT\n[edt] stopped, nothing left running\n", out)
                self.assertEqual("30\n", (self.scope / "stop").read_text(), "the request is left, with the default wait")
                ran = self.folder / ("ran" + seconds)
                ran.mkdir()
                scope = subprocess.run([sys.executable, str(SCRIPT), "run", str(ran), "true"],
                                       env=dict(os.environ, EDT_STOP_SECONDS=seconds), capture_output=True, text=True,
                                       timeout=30)
                self.assertEqual((0, ""), (scope.returncode, scope.stderr), "the scope reads the wait before it starts EDT")

    def test_the_launch_step_as_written_hands_its_scope_to_the_stop_step(self):
        """The launch lines of each workflow, run as written with stand-ins for xvfb-run and eclipse, then the stop step
        as written, in a fresh environment that holds only what the launch wrote to GITHUB_ENV."""
        for case, payload, expected in (
                ("a running EDT", 'sleep 300 &\necho $! >> "$PIDS"\ntouch "$PIDS.ready"\nwait\n',
                 "[edt] stopping EDT\n[edt] stopped, nothing left running\n"),
                ("an EDT that fails after it started", 'touch "$PIDS.ready"\nexit 13\n',
                 "[edt] nothing to stop: EDT has already exited\n"),
                ("no EDT to start", None, "[edt] nothing to stop: EDT has already exited\n")):
            for workflow in (".github/workflows/e2e-tests.yml", ".github/actions/setup-edt/action.yml"):
                with self.subTest(case, workflow=workflow):
                    launched, written, pids = self.launch(workflow, payload)
                    self.assertEqual(0, launched.returncode, launched.stderr)
                    self.assertEqual({"edt_scope", "edt_pid"}, set(written), written)
                    report = Path(written["edt_scope"]) / "report"
                    self.until(lambda: Path(str(pids) + ".ready").exists() or report.exists(), "the stand-in did not start")
                    if payload is None or "exit" in payload:
                        self.until(report.exists, "the scope did not end with EDT")
                    out = self.stop_step(workflow, {"PATH": os.environ["PATH"], "edt_scope": written["edt_scope"]})
                    self.assertEqual(expected, out)
                    self.assertEqual([], [p for p in numbers(pids) if alive(p)], out)
                    # The scope writes its report and ends after that, so the stop step may be back before it is gone.
                    self.until(lambda: not alive(int(written["edt_pid"])), "the scope did not end after its report")

    def test_an_edt_that_fails_before_it_answers_ends_the_wait_for_it_with_its_code(self):
        """The launch lines of each workflow and the wait for the server after them, run as written."""
        for case, payload in (("what it had started runs on", 'sleep 300 &\necho $! >> "$PIDS"\nexit 13\n'), ("it left nothing", "exit 13\n")):
            for workflow in (".github/workflows/e2e-tests.yml", ".github/actions/setup-edt/action.yml"):
                with self.subTest(case, workflow=workflow):
                    # The server never answers, so nothing ends the wait but seeing that EDT is gone: a wait that does not
                    # see it goes on to the end of its rounds, which this run does not wait for. No time is measured here:
                    # how soon the scope ends after EDT is RunTest's, over its clock, and that the wait ends in the round
                    # EDT is gone in is test_wait_edt.py's.
                    launched, written, pids = self.launch(workflow, payload, r'wait_for_edt "\$edt_pid" .*', curl="exit 1\n")
                    out = self.stop_step(workflow, {"PATH": os.environ["PATH"], "edt_scope": written["edt_scope"]})
                    self.assertIn("::error::MCP server on :8765 did not come up: EDT exited with code 13\n", launched.stdout)
                    self.assertEqual(1, launched.returncode, launched.stderr)
                    self.assertEqual("[edt] nothing to stop: EDT has already exited\n", out)
                    self.assertEqual([], [p for p in numbers(pids) + [int(written["edt_pid"])] if alive(p)], out)

    def launch(self, workflow, payload, last=r'echo "edt_pid=\$(?:!|edt_pid)" >> "\$GITHUB_ENV"', **tools):
        """Runs the launch step of a workflow up to its line `last`, with stand-ins for xvfb-run, for eclipse, which runs
        `payload`, and for `tools`: the run, what it wrote to GITHUB_ENV and the file with the pids of what it started."""
        run = Path(tempfile.mkdtemp(dir=self.folder))
        tools["xvfb-run"] = ('while [ "${1#-}" != "$1" ]; do [ "$1" = -s ] && shift; shift; done\n'
                             'sleep 300 &\necho $! >> "$PIDS"\ntrap "kill $!" EXIT\n"$@"\n')
        for path, text in {**{"bin/" + name: text for name, text in tools.items()}, "eclipse/eclipse": payload}.items():
            (run / path).parent.mkdir(exist_ok=True)
            if text is not None:
                (run / path).write_text("#!/bin/bash\n" + text)
                (run / path).chmod(0o755)
        env = dict(os.environ, PATH="%s:%s" % (run / "bin", os.environ["PATH"]), GITHUB_ENV=str(run / "github-env"),
                   RUNNER_TEMP=str(run), GITHUB_WORKSPACE=str(ROOT), ECLIPSE=str(run / "eclipse"),
                   WS=str(run / "ws"), LOG=str(run / "edt.log"), PIDS=str(run / "pids"), JACOCO_AGENT="agent.jar",
                   EDT_JAVA="25", MCP_PORT="8765", EDT_WAIT_POLL_SECONDS="0.5")
        launched = subprocess.run(["bash", "-e", "-c", self.launch_lines(workflow, last)], env=env, cwd=ROOT, capture_output=True, text=True, timeout=60)
        return launched, dict(line.split("=", 1) for line in (run / "github-env").read_text().split()), run / "pids"

    def launch_lines(self, workflow, last):
        """The lines of a launch step from the making of the scope's folder to the first one that is `last`, as bash runs them."""
        text = (ROOT / workflow).read_text(encoding="utf-8").splitlines()
        at = next(i for i, line in enumerate(text) if line.strip().startswith("edt_scope=$(mktemp"))
        end = next(i for i in range(at, len(text)) if re.fullmatch(last, text[i].strip()))
        return "\n".join(line.strip() for line in text[at:end + 1]).replace("${{ inputs.java-runtime }}", "25")

    def stop_step(self, workflow, env):
        """The Stop EDT step of the job that starts EDT this way, run as written."""
        caller = ".github/workflows/conformance.yml" if "setup-edt" in workflow else workflow
        text = (ROOT / caller).read_text(encoding="utf-8").replace("\r\n", "\n")
        command = re.search(r"- name: Stop EDT\n\s+if: always\(\)\n\s+run: (.+)\n", text)[1]
        run = subprocess.run(["bash", "-c", command], env=env, cwd=ROOT, capture_output=True, text=True, timeout=90)
        self.assertEqual(0, run.returncode, run.stderr)
        return run.stdout + run.stderr

    def test_every_workflow_that_starts_edt_stops_it_this_way(self):
        stop = '      - name: Stop EDT\n        if: always()\n        run: python3 .github/scripts/edt_scope.py stop "${edt_scope:-}"\n'
        action = (ROOT / ".github/actions/setup-edt/action.yml").read_text(encoding="utf-8")
        self.assertEqual(1, action.count('/.github/scripts/edt_scope.py" run "$edt_scope" xvfb-run '), "setup-edt starts EDT below the scope")
        for name, start, before in (("e2e-tests.yml", 'python3 .github/scripts/edt_scope.py run "$edt_scope" xvfb-run ',
                                     ("      - name: Run E2E tests\n", '      - name: "Coverage · dump JaCoCo exec from the EDT JVM"\n')),
                                    ("conformance.yml", "uses: ./.github/actions/setup-edt",
                                     ("      - name: Run MCP conformance suite\n", "      - name: Run MCP 2026-07-28 conformance and Skills\n"))):
            with self.subTest(name):
                text = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8").replace("\r\n", "\n")
                self.assertEqual(1, text.count(start), "EDT is started once")
                self.assertEqual(1, text.count(stop), "and stopped once, through its scope")
                self.assertEqual(1, text.count("name: Stop EDT"))
                job = self.job(text, text.index(start))
                self.assertEqual(job, self.job(text, text.index(stop)), "in the job that starts it")
                self.assertLess(text.index(start), text.index(stop), "after it was started")
                for step in before:
                    self.assertEqual(1, text.count(step), step)
                    self.assertLess(text.index(step), text.index(stop), "the steps that ask EDT run before it is stopped")
        for name in ("e2e-2026.2.yml", "e2e-2027.1.yml", "e2e-2027.1-languagetool.yml"):
            with self.subTest(name):
                text = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8")
                self.assertIn("uses: ./.github/workflows/e2e-tests.yml", text, "reaches the job that stops EDT")

    def test_a_change_of_the_script_starts_every_run_of_these_jobs(self):
        for path in sorted((ROOT / ".github/workflows").glob("*.yml")):
            text = path.read_text(encoding="utf-8")
            if "uses: ./.github/workflows/e2e-tests.yml" in text and "\n    paths:" in text:
                with self.subTest(path.name):
                    self.assertIn('      - ".github/scripts/edt_scope.py"\n', text.replace("\r\n", "\n"))

    @staticmethod
    def job(text, at):
        """The name of the job that holds position `at` of a workflow."""
        return [m[1] for m in re.finditer(r"(?m)^  ([\w-]+):\s*$", text[text.index("\njobs:"):at])][-1]


def scope_module():
    spec = importlib.util.spec_from_file_location("edt_scope", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


@unittest.skipUnless(sys.platform == "linux", "the scope runs on the Linux runners")
class ProcessTest(unittest.TestCase):
    """What the module tells of a real process at the edges of its life."""

    def child(self, *command):
        child = subprocess.Popen(command, stdout=subprocess.PIPE)
        self.addCleanup(lambda: (child.kill(), child.wait(), child.stdout.close()))
        return child

    def state(self, pid):
        return Path("/proc/%d/stat" % pid).read_text().rsplit(")", 1)[1].split()[0]

    def until_zombie(self, pid):
        end = time.monotonic() + 20
        while self.state(pid) != "Z":
            self.assertLess(time.monotonic(), end)
            time.sleep(0.01)

    def test_a_process_is_alive_until_it_is_reaped_and_ended_before_that(self):
        module, child = scope_module(), self.child("sleep", "300")
        handle = os.pidfd_open(child.pid)
        self.addCleanup(os.close, handle)
        self.assertEqual((True, False), (module.alive(handle), module.ended(handle)))
        self.assertIn(child.pid, module.processes())
        child.kill()
        self.until_zombie(child.pid)
        self.assertEqual((True, True), (module.alive(handle), module.ended(handle)), "nobody else can have its pid yet")
        self.assertNotIn(child.pid, module.processes(), "and it does not run")
        tree = {child.pid: ("sleep", handle)}
        self.assertEqual([], module.signal_all(tree, tree, signal.SIGKILL), "no signal ended it")
        child.wait()
        self.assertEqual((False, True), (module.alive(handle), module.ended(handle)))
        self.assertEqual([], module.signal_all(tree, tree, signal.SIGKILL))

    def test_a_process_whose_first_thread_has_ended_runs_on(self):
        module = scope_module()
        child = self.child(sys.executable, "-c", "import ctypes, threading, time\nthreading.Thread(target=time.sleep, args=(300,)).start()\n"
                           "ctypes.CDLL(None).pthread_exit(None)\n")
        self.until_zombie(child.pid)
        self.assertIn(child.pid, module.processes())
        handle = os.pidfd_open(child.pid)
        self.addCleanup(os.close, handle)
        self.assertEqual([child.pid], module.signal_all({child.pid: ("python3", handle)}, [child.pid], signal.SIGKILL))
        self.assertEqual(-signal.SIGKILL, child.wait(timeout=20))

    def test_a_process_is_seen_whatever_its_name(self):
        module = scope_module()
        child = self.child(sys.executable, "-c", "import ctypes, time\nctypes.CDLL(None).prctl(15, b'a) Z 1 \\xff')\nprint(flush=True)\ntime.sleep(300)\n")
        child.stdout.readline()
        self.assertEqual(("a) Z 1 \ufffd", os.getpid()), module.processes()[child.pid])
        self.assertEqual(os.getpid(), module.parent_of(child.pid))

    def test_a_process_that_ends_while_the_table_is_read_is_left_out(self):
        module, child = scope_module(), self.child("sleep", "300")
        for error in (FileNotFoundError, ProcessLookupError):
            def opened(path, *args, **more):
                if path == "/proc/%d/stat" % child.pid:
                    raise error(path)
                return open(path, *args, **more)
            with self.subTest(error=error.__name__), mock.patch.object(module, "open", opened, create=True):
                self.assertNotIn(child.pid, module.processes())
                self.assertIn(os.getpid(), module.processes())

    def test_a_process_runs_below_this_one_through_whoever_runs_between(self):
        module, child = scope_module(), self.child("bash", "-c", "sleep 300 & echo $!; wait")
        self.addCleanup(lambda: os.kill(below, signal.SIGKILL))
        below = int(child.stdout.readline())
        self.assertEqual([True, True, False, False], [module.runs_below(pid) for pid in (child.pid, below, os.getppid(), 1)])


class RunsBelowTest(unittest.TestCase):
    """runs_below() while the parents of a process end one after another, or cannot be seen."""

    def below(self, reads):
        """reads: what each read of a parent gives, None when there is no such process."""
        module, reads = scope_module(), iter(reads)

        def parent_of(pid):
            asked, parent = next(reads)
            self.assertEqual(asked, pid)
            if parent is None:
                raise FileNotFoundError(pid)
            return parent
        with mock.patch.object(module, "parent_of", parent_of):
            return module.runs_below(300), next(reads, None)

    def test_the_way_up_starts_again_when_a_parent_on_it_has_ended(self):
        me = os.getpid()
        self.assertEqual((True, None), self.below([(300, 210), (210, 200), (200, None), (300, 210), (210, None), (300, me)]))
        self.assertEqual((False, None), self.below([(300, 210), (210, None), (300, 1)]))

    def test_a_process_that_has_ended_or_whose_parent_cannot_be_seen_does_not(self):
        self.assertEqual((False, None), self.below([(300, None)]))
        self.assertEqual((False, None), self.below([(300, 210), (210, None), (300, 210), (210, None)]))


class HeldTest(unittest.TestCase):
    """held() over a made-up process table: what /proc and the pidfds say at each read is the test's to choose."""

    def held(self, table, parents, reaped_after_read=()):
        module, me = scope_module(), os.getpid()
        reaped, closed = set(), []

        def parent_of(pid):
            parent = parents[pid]
            reaped.update(p for p in reaped_after_read if p != pid)  # these end and are reaped once this read is done
            return parent
        with mock.patch.object(module.os, "pidfd_open", lambda pid: 1000 + pid, create=True), \
                mock.patch.object(module.os, "close", closed.append), \
                mock.patch.object(module, "parent_of", parent_of), \
                mock.patch.object(module, "alive", lambda handle: handle - 1000 not in reaped):
            taken = module.held({pid: (name, parent if parent != "me" else me) for pid, (name, parent) in table.items()})
        return {pid: name for pid, (name, _) in taken.items()}, closed

    def test_the_processes_below_are_taken_through_their_parents(self):
        me = os.getpid()
        taken, _ = self.held({200: ("xvfb-run", "me"), 300: ("java", 200), 400: ("sleep", 999)}, {200: me, 300: 200, 400: 999})
        self.assertEqual({200: "xvfb-run", 300: "java"}, taken)

    def test_a_process_is_taken_after_its_parent_whatever_the_order_of_the_table(self):
        # to_term() counts on it: it tells what runs below a java by the processes that came before. The JVM here has a lower
        # pid than the wrapper that started it, as a process may once the pids have begun again from the bottom: the order
        # of the three is the order of their pids neither way.
        me = os.getpid()
        for table in ({200: ("java", 300), 300: ("xvfb-run", "me"), 400: ("helper", 200)},
                      {400: ("helper", 200), 300: ("xvfb-run", "me"), 200: ("java", 300)}):
            with self.subTest(first=next(iter(table))):
                taken, _ = self.held(table, {300: me, 200: 300, 400: 200})
                self.assertEqual([300, 200, 400], list(taken))

    def test_a_parent_reaped_while_its_child_was_read_takes_nothing_below_it(self):
        # 300's parent pid read 200, but 200 was reaped right after: that pid may have been another process's when
        # it was read, so 300 may be a process outside the scope, and it is not signalled.
        me = os.getpid()
        taken, closed = self.held({200: ("launcher", "me"), 300: ("sleep", 200)}, {200: me, 300: 200}, reaped_after_read={200})
        self.assertEqual({200: "launcher"}, taken)
        self.assertIn(1300, closed, "the pidfd of what is not taken is closed")

    def test_a_process_reaped_while_it_was_read_is_not_taken(self):
        me = os.getpid()
        taken, _ = self.held({200: ("launcher", "me"), 300: ("sleep", 200)}, {200: me, 300: 200}, reaped_after_read={300})
        self.assertEqual({200: "launcher"}, taken)

    def test_a_process_that_ends_before_its_pidfd_or_its_parent_is_read_is_left_out(self):
        module, me = scope_module(), os.getpid()
        gone = lambda error: mock.Mock(side_effect=error)  # noqa: E731
        for name, change in (("before the pidfd", {"pidfd_open": gone(ProcessLookupError)}), ("before the read", {"parent_of": gone(FileNotFoundError)})):
            with self.subTest(name), mock.patch.object(module.os, "pidfd_open", change.get("pidfd_open", lambda pid: 1000 + pid), create=True), \
                    mock.patch.object(module.os, "close"), mock.patch.object(module, "alive", return_value=True), \
                    mock.patch.object(module, "parent_of", change.get("parent_of", lambda pid: me)):
                self.assertEqual({}, module.held({200: ("java", me)}))


class ToTermTest(unittest.TestCase):
    """Whom each poll of the shutdown sends TERM, over made-up tables and held trees."""

    def test_a_jvm_that_is_held_only_at_a_later_poll_is_still_asked_first(self):
        # The launcher ends between the table and the read: its JVM is the scope's child by then, so this poll holds
        # neither. The JVM is asked at the next poll, when it is held, and never twice.
        module, me, termed = scope_module(), os.getpid(), set()
        above = {100: ("xvfb-run", me), 110: ("Xvfb", 100)}
        self.assertEqual([], module.to_term({**above, 200: ("launcher", 100), 300: ("java", 200)}, {pid: (name, 1000 + pid) for pid, (name, _) in above.items()}, set()),
                         "nor are those it holds asked before the JVM")
        polls = [({200: ("launcher", me), 300: ("java", 200)}, {}),
                 ({300: ("java", me)}, {300: ("java", 1300)}),
                 ({300: ("java", me)}, {300: ("java", 1300)})]
        asked = []
        for table, tree in polls:
            pids = module.to_term(table, tree, termed)
            termed.update(pids)
            asked.append(pids)
        self.assertEqual([[], [300], []], asked)

    def test_without_a_jvm_everything_held_is_asked_once(self):
        module, me = scope_module(), os.getpid()
        table, tree = {200: ("sleep", me)}, {200: ("sleep", 1200)}
        self.assertEqual([200], module.to_term(table, tree, set()))
        self.assertEqual([], module.to_term(table, tree, {200}))

    def test_a_java_outside_the_scope_is_nothing_to_wait_for(self):
        module, me = scope_module(), os.getpid()
        table = {200: ("sleep", me), 300: ("java", 1)}
        self.assertEqual([200], module.to_term(table, {200: ("sleep", 1200)}, set()))

    def test_a_java_another_one_has_started_is_not_edt(self):
        # The second shell has a lower pid than the first: what runs below the JVM is told by the parents, in the order
        # held() gives the processes, and by the pids neither way.
        module, me = scope_module(), os.getpid()
        table = {200: ("java", me), 300: ("java", 200), 310: ("sh", 200), 305: ("sh", 310), 320: ("java", 305)}
        self.assertEqual([200], module.to_term(table, {pid: (name, 1000 + pid) for pid, (name, _) in table.items()}, set()),
                         "nor is one it has started through shells")


class Kernel:
    """The clock and the processes run() finds, for the test to choose. A process is [name, parent pid, when TERM ends it]:
    after so many seconds, "before" the signal reaches it, or never (None). events: {second: processes that start then}.
    stall: when the machine gives the scope no processor for three seconds. torn: {pid: from when on it ends and is reaped
    while the table is read, after its children and before it}. exits: {pid: (when it ends by itself, its wait status)}.
    asked: (second, signal): the scope itself gets that signal then, in its sleep, and Python runs what the scope has set
    for it.

    signals: every signal that reached a process, as (seconds since the start, pid, "TERM" or "KILL"): poll after poll, and
    those of one poll from the lowest pid up, in whatever order the scope sent them. Of that order only one half is the
    scope's: held() takes a process after its parent, and HeldTest states that, for to_term() counts on it. Which of the
    processes one parent has started comes first is the table's order: that of /proc on a runner, from the highest pid
    down here. A test compares the whole of it: a signal too many or too few, one to another process or one at another
    poll fails it."""

    def __init__(self, processes, events, stall, torn, exits, asked):
        self.now, self.processes, self.events, self.stall = 1000.0, processes, sorted(events.items()), stall
        self.torn, self.exits, self.unreaped = dict(torn), dict(exits), []
        self.ending, self.handles, self.sent, self.most, self.count = {}, {}, [], 0, 1000
        self.asked, self.handlers = asked, {}

    @property
    def signals(self):
        return sorted(self.sent, key=lambda one: (one[0], one[1], str(one[2])))

    def sleep(self, seconds):
        self.most = max(self.most, len(self.handles))
        # A sleep takes a hair longer than it was asked to, as on any machine. The clock is a sum of tenths, and without
        # that the rounding of each addition would decide whether a time that is due at a poll is found due at it or at
        # the next one.
        self.now += seconds + 1e-9
        if self.stall is not None and self.now - 1000 >= self.stall:
            self.now, self.stall = self.now + 3, None
        if self.now > 1100:
            raise AssertionError("run() does not end")
        if self.asked is not None and self.asked[0] <= self.now - 1000:
            (_, sig), self.asked = self.asked, None
            self.handlers[sig](sig, None)
        for pid in [pid for pid, end in self.ending.items() if end <= self.now]:
            self.end(pid)
        for pid in [pid for pid, (when, _) in self.exits.items() if pid in self.processes and when <= self.now - 1000]:
            self.end(pid, self.exits.pop(pid)[1])
        while self.events and self.events[0][0] <= self.now - 1000:
            self.processes.update(self.events.pop(0)[1])

    def end(self, pid, status=signal.SIGTERM):
        if self.processes.pop(pid)[1] == os.getpid():
            self.unreaped.append((pid, status))
        self.ending.pop(pid, None)
        for process in self.processes.values():
            process[1] = os.getpid() if process[1] == pid else process[1]

    def table(self):
        table = {}
        for pid in sorted(self.processes, reverse=True):
            if self.torn.get(pid, math.inf) <= self.now - 1000:
                self.end(pid)
            else:
                table[pid] = tuple(self.processes[pid][:2])
        return table

    def parent_of(self, pid):
        if pid not in self.processes:
            raise FileNotFoundError(pid)
        return self.processes[pid][1]

    def open(self, pid):
        self.count += 1
        self.handles[self.count] = pid, self.processes[pid]
        return self.count

    def gone(self, handle):
        pid, process = self.handles[handle]
        return self.processes.get(pid) is not process

    def send(self, handle, sig):
        pid, process = self.handles[handle]
        if self.gone(handle):
            raise ProcessLookupError(pid)
        if sig == 0:
            return
        if process[2] == "before":
            self.end(pid)
            raise ProcessLookupError(pid)
        when = round(self.now - 1000, 1)  # a whole second is an int: a trace that differs then prints as the test wrote it
        self.sent.append((int(when) if when == int(when) else when, pid, {signal.SIGTERM: "TERM", signal.SIGKILL: "KILL"}.get(sig, sig)))
        if sig == signal.SIGKILL:
            self.end(pid)
        elif process[2] is not None:
            self.ending.setdefault(pid, self.now + process[2])

    def wait(self, *_):
        if self.unreaped:
            return self.unreaped.pop(0)
        if not self.processes:
            raise ChildProcessError
        return 0, 0


@unittest.skipUnless(sys.platform == "linux", "the scope runs on the Linux runners")
class RunTest(unittest.TestCase):
    """run() over a made-up kernel, from the request to stop on or from the end of what it had started."""

    def stopped(self, processes, events=(), seconds=30, stall=None, torn=(), exits=()):
        """The kernel and the report. A parent pid of 0 is the scope's."""
        code, kernel, report = self.ran(processes, events, seconds, stall, torn, exits)
        self.assertEqual(0, code)
        return kernel, report

    def ran(self, processes, events=(), seconds=None, stall=None, torn=(), exits=(), asked=None):
        """The exit code, the kernel and the report. The first process is what run() starts; it is asked to stop at once if
        `seconds` are given. With `asked`, (second, signal), nobody leaves a request: the scope itself gets that signal.
        What the report names as killed is told from the lowest pid up, as by_pid() puts it. A run that by_the_rules()
        covers is compared with it here, so every trace a test states by hand for such a run is one the rules give."""
        for process in (*processes.values(), *(one for new in dict(events).values() for one in new.values())):
            process[1] = process[1] or os.getpid()
        ruled = self.ruled(processes, events, seconds, stall, torn, exits, asked)
        module, kernel = scope_module(), Kernel(processes, dict(events), stall, torn, exits, asked)
        with tempfile.TemporaryDirectory() as folder:
            def spawn(*_, **__):
                if seconds is not None:
                    (Path(folder) / "stop").write_text("%g" % seconds)
                return next(iter(processes))
            with mock.patch.multiple(module.os, posix_spawnp=spawn, waitpid=kernel.wait, pidfd_open=kernel.open, close=kernel.handles.pop), \
                    mock.patch.multiple(module.signal, signal=kernel.handlers.__setitem__, pidfd_send_signal=kernel.send), \
                    mock.patch.multiple(module, create=True, ctypes=mock.Mock(**{"CDLL.return_value.prctl.return_value": 0}),
                                        time=types.SimpleNamespace(monotonic=lambda: kernel.now, sleep=kernel.sleep), ended=kernel.gone,
                                        processes=kernel.table, parent_of=kernel.parent_of):
                code = module.run(folder, ["xvfb-run"])
            report = self.by_pid((Path(folder) / "report").read_text())
        if ruled is not None:
            self.assertEqual(self.by_the_rules(*ruled), (kernel.signals, report.partition("; killed: ")[2].partition("\n")[0].split()),
                             "what the rules give, and what the scope sent and named as killed")
        return code, kernel, report

    @staticmethod
    def ruled(processes, events, seconds, stall, torn, exits, asked):
        """What by_the_rules() takes, for a run it covers: one way to stop, a request, a signal to the scope or the end of
        what run() started, with at most one java, and with nothing else that starts, ends by itself, is torn or stalls.
        None for any other run."""
        exits, names = dict(exits), [name for name, _, _ in processes.values()]
        begins = [0] * (seconds is not None) + [when for when, _ in (*[asked] * (asked is not None), *exits.values())]
        if len(begins) != 1 or set(exits) - {next(iter(processes))} or events or stall is not None or torn or names.count("java") > 1 \
                or not all(ends is None or isinstance(ends, (int, float)) for _, _, ends in processes.values()):
            return None
        # seconds_from(): "from EDT_STOP_SECONDS or DIR/stop", and STOP_SECONDS
        wait = seconds if seconds is not None else float(os.environ.get("EDT_STOP_SECONDS", 30))
        return {pid: tuple(process) for pid, process in processes.items() if pid not in exits}, begins[0], wait

    @staticmethod
    def by_the_rules(processes, begins, wait):
        """What edt_scope.py says the scope sends and whom it names as killed, when the stop begins at the second `begins`
        and lasts `wait` seconds: the signals as Kernel.signals tells them, and the names from the lowest pid up.
        `processes` are those that run then, {pid: (name, parent pid, when TERM ends it)}, as ruled() gives them. Nothing is
        taken from a run of the scope: each rule is marked with where the scope states it, and the expected trace of a case
        is what the rules make of its processes. A time is a number of polls from the one that begins the stop, and is
        told in seconds only in what is returned: a sum of tenths of a second is not the tenth it is to be compared with."""
        def poll(seconds):
            """The first poll that is so many seconds after the one that begins the stop, or more: POLL_SECONDS."""
            return math.ceil(round(seconds * 10, 6))

        def below_java(pid):
            parent = processes[pid][1]
            return parent in processes and (processes[parent][0] == "java" or below_java(parent))

        def gone(pid):
            """The poll that finds a process gone, if it ends on its TERM: a poll after the one that asks it."""
            ends = processes[pid][2]
            return math.inf if ends is None else term[pid] + max(poll(ends), 1)

        def at(polls):
            when = (poll(begins) + polls) / 10
            return int(when) if when == int(when) else when

        # run(), the warning: "did not stop by itself within %g seconds; killed". The first poll asks, however short the wait.
        kill = max(poll(wait), 1)
        # run(): "when most of the time is over", which is two thirds of the wait.
        late = max(poll(wait * 2 / 3), 1)
        # to_term(): 'None  nobody has been asked yet: "jvm", or "all" when no process below the scope is called java'.
        jvm = [pid for pid, (name, _, _) in processes.items() if name == "java"]
        term = dict.fromkeys(jvm or processes, 0)
        if jvm:
            # run(): "EDT's JVM first", and "What runs on well after the last java, or when most of the time is over, is asked
            # once as well." Well after is GRACE_SECONDS, and "the time to clean up after the JVM counts from the poll that
            # finds it gone". So a JVM that is found gone when most of the time is over leaves no time to clean up: what is
            # left is asked at that poll.
            found = gone(jvm[0])
            left = min(max(found, late), found + poll(2))
            # to_term(): '"below"  what runs below it too', which is all that poll asks while the JVM runs.
            term.update((pid, min(left, late) if below_java(pid) else left) for pid in processes if pid not in jvm)
        # to_term(): "those of `who` that are not in `termed`", so nobody is asked twice; signal_all(): "those the signal
        # reached before they ended", so nobody that is gone gets one. The kill is of what still runs when the wait is over.
        killed = [pid for pid in sorted(processes) if gone(pid) > kill]
        trace = [(at(term[pid]), pid, "TERM") for pid in processes if term[pid] < kill] + [(at(kill), pid, "KILL") for pid in killed]
        return sorted(trace), ["%s[%d]" % (processes[pid][0], pid) for pid in killed]

    @staticmethod
    def by_pid(report):
        """The report with what was killed named from the lowest pid up. The scope names it in the order of its signals,
        and the order of those of one poll is not the scope's to keep: see Kernel."""
        head, killed, rest = report.partition("; killed: ")
        names, end, tail = rest.partition("\n")
        return head + killed + " ".join(sorted(names.split(" "), key=lambda name: [*map(int, re.findall(r"\d+", name)[-1:])])) + end + tail

    @staticmethod
    def hanging_edt():
        """EDT as a job starts it, with a JVM that does not end: the wrapper, its display, the launcher and the JVM below it.
        No TERM ends any of the four. The scope asks the JVM and leaves the other three alone until it kills what is left."""
        return {200: ["xvfb-run", 0, None], 205: ["Xvfb", 200, None], 210: ["launcher", 200, None], 300: ["java", 210, None]}

    @staticmethod
    def deaf_edt():
        """The same with a JVM that ends a second after it is asked. No TERM ends the other three: the scope asks each of
        them once, two seconds after it finds the JVM gone, and sends them nothing more until it kills what is left."""
        return {**RunTest.hanging_edt(), 300: ["java", 210, 1]}

    def test_whichever_of_what_edt_started_ends_when_asked_each_process_gets_what_the_rules_give_it(self):
        # EDT as a job starts it, a helper below the JVM, and a daemon that was left to the scope itself. Each of the six
        # either ends a tenth of a second after its TERM or is one that no TERM ends, and the JVM may also end late: after
        # two thirds of the wait, before it is over. Every choice of that, on every way to stop, with the wait of a job
        # and with a set one. The whole trace of a case is what by_the_rules() makes of it: for each process one TERM at
        # the poll its rule names, or none; for each that is left when the wait is over one KILL at that poll, and its
        # name in the warning; and nothing else, to nobody.
        # The daemon has a lower pid than the wrapper, as a process may once the pids have begun again from the bottom:
        # the order the processes are given in is not the one they are named in.
        edt = {200: ("xvfb-run", 0), 205: ("Xvfb", 200), 210: ("launcher", 200), 300: ("java", 210), 400: ("helper", 300), 150: ("daemon", 0)}
        ways = {"request": {}, "SIGTERM": {"asked": (1, signal.SIGTERM)}, "SIGINT": {"asked": (1, signal.SIGINT)}, "own exit": {"exits": {200: (5, 13 << 8)}}}
        cases = 0
        for (way, how), (wait, late) in itertools.product(ways.items(), ((30, 25), (9, 7))):
            begins, gone = ("asked" in how) + 5 * ("exits" in how), how.get("exits", ())
            warning = ("::warning::what EDT had started did not stop within %d seconds after EDT had exited; killed: %%s\n" if gone else
                       "::warning::EDT did not stop by itself within %d seconds; killed: %%s\n") % wait
            end = "[edt] nothing to stop: EDT has already exited\n" if gone else "[edt] stopped, nothing left running\n"
            with mock.patch.dict(os.environ, EDT_STOP_SECONDS=str(wait)):
                # The wait of a request is in the request. The scope takes any other from its environment, and thirty
                # seconds when that says nothing.
                if not how or wait == 30:
                    del os.environ["EDT_STOP_SECONDS"]
                for ends in itertools.product(*((0.1, late, None) if name == "java" else (0.1, None) for name, _ in edt.values())):
                    if gone and ends[0] is not None:
                        continue  # the wrapper ends by itself there, whatever a TERM would do to it
                    processes = {pid: [name, parent, end] for (pid, (name, parent)), end in zip(edt.items(), ends)}
                    trace, killed = self.by_the_rules({pid: tuple(process) for pid, process in processes.items() if pid not in gone}, begins, wait)
                    with self.subTest(way, wait=wait, ends=" ".join("%s:%s" % (edt[pid][0], end) for pid, end in zip(edt, ends) if end != 0.1)):
                        code, kernel, report = self.ran(processes, seconds=None if how else wait, **how)
                        self.assertEqual(trace, kernel.signals)
                        self.assertEqual((13 if gone else 0, warning % " ".join(killed) * bool(killed) + end), (code, report))
                    cases += 1
        self.assertEqual(3 * 32 * 3 * 2 + 3 * 16 * 2, cases)

    def test_a_jvm_whose_launcher_ends_while_the_table_is_read_is_asked_first(self):
        # The table holds the JVM and its parent's pid, but not the parent.
        for launchers in ({210: ["launcher", 200, None]}, {210: ["sh", 200, None], 220: ["launcher", 210, None]}):
            with self.subTest(launchers=len(launchers)):
                kernel, report = self.stopped({200: ["xvfb-run", 0, 0.1], 205: ["Xvfb", 200, 0.1], **launchers, 300: ["java", max(launchers), 1]},
                                              torn={pid: 0 for pid in launchers})
                self.assertEqual([(0.1, 300, "TERM"), (3.1, 200, "TERM"), (3.1, 205, "TERM")], kernel.signals,
                                 "the JVM at the poll that holds it; it is gone at 1.1, and the wrapper and the display are asked two seconds later")
                self.assertEqual("[edt] stopped, nothing left running\n", report)

    def test_a_jvm_that_hangs_is_no_reason_to_ask_its_display_when_its_launcher_ends(self):
        # The launcher ends at 6 of the 9 seconds: at two thirds of the wait, when what a JVM that hangs has started is asked.
        kernel, report = self.stopped(self.hanging_edt(), seconds=9, torn={210: 6})
        self.assertEqual([(0, 300, "TERM"), (9, 200, "KILL"), (9, 205, "KILL"), (9, 300, "KILL")], kernel.signals,
                         "neither the wrapper nor the display gets a signal before the wait is over")
        self.assertEqual("::warning::EDT did not stop by itself within 9 seconds; killed: xvfb-run[200] Xvfb[205] java[300]\n"
                         "[edt] stopped, nothing left running\n", report)

    def test_an_edt_that_ends_by_itself_ends_what_it_had_started_and_the_scope_has_its_code(self):
        for status, code in ((13 << 8, 13), (0, 0), (signal.SIGKILL, 128 + 9)):
            with self.subTest(code=code):
                got, kernel, report = self.ran({200: ["xvfb-run", 0, None], 205: ["Xvfb", 200, 0.1], 210: ["launcher", 200, 0.1], 300: ["java", 210, 1],
                                                400: ["helper", 200, 0.1], 410: ["worker", 300, 0.1]}, exits={200: (5, status)})
                self.assertEqual((code, "[edt] nothing to stop: EDT has already exited\n"), (got, report))
                self.assertEqual([(5, 300, "TERM"), (8, 205, "TERM"), (8, 210, "TERM"), (8, 400, "TERM"), (8, 410, "TERM")], kernel.signals,
                                 "nobody while EDT ran; then a JVM that is left first, as when EDT is stopped, and the display, the launcher, the helper "
                                 "and what the JVM had started two seconds after it is gone, none of them before")

    def test_the_scope_of_an_edt_that_ended_by_itself_ends_within_three_polls(self):
        # The wait for the server looks at the scope, not at EDT: it can see EDT's exit once the scope has ended.
        for case, left, asked in (("it left nothing", {}, []), ("what it had started ends when asked", {400: ["helper", 200, 0]}, [(5, 400, "TERM")])):
            with self.subTest(case):
                code, kernel, _ = self.ran({200: ["xvfb-run", 0, None], **left}, exits={200: (5, 13 << 8)})
                self.assertEqual(13, code)
                self.assertEqual(asked, kernel.signals)
                self.assertAlmostEqual(5, kernel.now - 1000, delta=0.3, msg="run() returns within three polls of EDT's exit")

    def test_only_edt_tells_the_code_and_the_end(self):
        code, kernel, _ = self.ran({200: ["xvfb-run", 0, None], 300: ["java", 200, 1], 400: ["helper", 0, None]}, exits={400: (2, 7 << 8), 200: (5, 13 << 8)})
        self.assertEqual(13, code)
        self.assertEqual([(5, 300, "TERM")], kernel.signals, "a helper that ends at 2 is no end of EDT")

    def test_a_process_with_the_pid_edt_had_does_not_change_its_code(self):
        code, kernel, _ = self.ran({200: ["xvfb-run", 0, None], 400: ["helper", 200, 1]}, {5.5: {200: ["rm", 0, 0.1]}}, exits={200: (5, 13 << 8)})
        self.assertEqual(13, code)
        self.assertEqual([(5, 400, "TERM"), (7, 200, "TERM")], kernel.signals,
                         "the process with EDT's pid is asked as anything that is left: two seconds after the helper was")

    def test_what_a_failed_edt_left_and_does_not_end_is_killed_and_named(self):
        code, kernel, report = self.ran({200: ["xvfb-run", 0, None], 400: ["deaf", 200, None]}, exits={200: (5, 13 << 8)})
        self.assertEqual(13, code)
        self.assertEqual([(5, 400, "TERM"), (35, 400, "KILL")], kernel.signals)
        self.assertEqual("::warning::what EDT had started did not stop within 30 seconds after EDT had exited; killed: deaf[400]\n"
                         "[edt] nothing to stop: EDT has already exited\n", report)

    def test_what_a_failed_edt_left_around_a_jvm_that_hangs_gets_no_signal_before_the_kill(self):
        # The wrapper ends by itself at 5 and leaves the rest. The order is that of an EDT that was asked to stop: the JVM
        # at once, what it has started at two thirds of the wait, and the display and the launcher only with the kill. What
        # the JVM has started ends on its TERM, or no TERM ends it: then it is left until the kill as well.
        for wait, (ends, left) in itertools.product((30, 9), ((0.1, ()), (None, (400,)))):
            with self.subTest(wait=wait, ends=ends), mock.patch.dict(os.environ, EDT_STOP_SECONDS=str(wait)):
                code, kernel, report = self.ran({**self.hanging_edt(), 400: ["helper", 300, ends]}, exits={200: (5, 13 << 8)})
                self.assertEqual(13, code)
                self.assertEqual([(5, 300, "TERM"), (5 + wait * 2 // 3, 400, "TERM"),
                                  *((5 + wait, pid, "KILL") for pid in (205, 210, 300, *left))], kernel.signals)
                self.assertEqual("::warning::what EDT had started did not stop within %d seconds after EDT had exited; killed: Xvfb[205] launcher[210] java[300]%s\n"
                                 "[edt] nothing to stop: EDT has already exited\n" % (wait, " helper[400]" * len(left)), report)

    def test_what_a_failed_edt_left_and_no_term_ends_after_the_jvm_is_left_until_the_kill(self):
        # The wrapper ends by itself at 5. The JVM is asked then and is gone at 6; the display and the launcher are asked at 8
        # and get nothing more, TERM or KILL, until the wait after EDT's end is over: the thirty seconds of a job, or nine.
        for wait in (30, 9):
            with self.subTest(wait=wait), mock.patch.dict(os.environ, EDT_STOP_SECONDS=str(wait)):
                code, kernel, report = self.ran(self.deaf_edt(), exits={200: (5, 13 << 8)})
                self.assertEqual(13, code)
                self.assertEqual([(5, 300, "TERM"), (8, 205, "TERM"), (8, 210, "TERM"), (5 + wait, 205, "KILL"), (5 + wait, 210, "KILL")], kernel.signals)
                self.assertEqual("::warning::what EDT had started did not stop within %d seconds after EDT had exited; killed: Xvfb[205] launcher[210]\n"
                                 "[edt] nothing to stop: EDT has already exited\n" % wait, report)

    def test_what_a_failed_edt_left_has_the_whole_wait(self):
        for wait in (30, 7):
            with self.subTest(wait=wait), mock.patch.dict(os.environ, EDT_STOP_SECONDS=str(wait)):
                _, kernel, report = self.ran({200: ["xvfb-run", 0, None], 400: ["deaf", 200, None]}, exits={200: (5, 13 << 8)})
                self.assertEqual([(5, 400, "TERM"), (5 + wait, 400, "KILL")], kernel.signals,
                                 "asked when EDT is found gone, killed when the wait after that is over")
                self.assertEqual("::warning::what EDT had started did not stop within %d seconds after EDT had exited; killed: deaf[400]\n"
                                 "[edt] nothing to stop: EDT has already exited\n" % wait, report)

    def test_a_wrapper_asked_after_the_jvm_has_time_to_clean_up(self):
        kernel, _ = self.stopped({200: ["xvfb-run", 0, 0.5], 300: ["java", 200, 1]}, {3.3: {210: ["rm", 0, 0.1]}})
        self.assertEqual([(0, 300, "TERM"), (3, 200, "TERM"), (5, 210, "TERM")], kernel.signals,
                         "the wrapper two seconds after the JVM is gone at 1, and what it starts then two seconds after the wrapper")

    def test_what_a_hanging_jvm_started_is_asked_at_two_thirds(self):
        # The helper below the JVM ends on its TERM, or no TERM ends it: it is asked once, and in the ten seconds from then
        # to the kill it gets nothing more. The wrapper, the display and the launcher get no signal, TERM or KILL, until the
        # wait is over: the JVM still runs, and it is to end before any of them is touched. The wait is that of a job,
        # thirty seconds.
        for ends, left in ((0.1, ()), (None, (400,))):
            with self.subTest(ends=ends):
                kernel, report = self.stopped({**self.hanging_edt(), 400: ["helper", 300, ends]})
                self.assertEqual([(0, 300, "TERM"), (20, 400, "TERM"), *((30, pid, "KILL") for pid in (200, 205, 210, 300, *left))], kernel.signals)
                self.assertEqual("::warning::EDT did not stop by itself within 30 seconds; killed: xvfb-run[200] Xvfb[205] launcher[210] java[300]%s\n"
                                 "[edt] stopped, nothing left running\n" % (" helper[400]" * len(left)), report,
                                 "the helper was asked, and the one that ends on that was gone before the kill")

    def test_what_no_term_ends_after_the_jvm_is_asked_once_and_left_until_the_kill(self):
        # The JVM is gone at 1, and the wrapper, the display and the launcher are asked at 3. None of them ends on that, and
        # none gets another signal, TERM or KILL, until the wait is over, the thirty seconds of a job or nine: not some time
        # after its TERM, and not at two thirds of the wait.
        for wait in (30, 9):
            with self.subTest(wait=wait):
                kernel, report = self.stopped(self.deaf_edt(), seconds=wait)
                self.assertEqual([(0, 300, "TERM"), (3, 200, "TERM"), (3, 205, "TERM"), (3, 210, "TERM"),
                                  (wait, 200, "KILL"), (wait, 205, "KILL"), (wait, 210, "KILL")], kernel.signals)
                self.assertEqual("::warning::EDT did not stop by itself within %d seconds; killed: xvfb-run[200] Xvfb[205] launcher[210]\n"
                                 "[edt] stopped, nothing left running\n" % wait, report)

    def test_a_scope_that_gets_a_signal_stops_edt_as_a_request_does(self):
        # The scope gets the signal at 1, while EDT runs, and nobody has left a request. The JVM is asked at that poll and
        # is gone at 2; the wrapper, the display and the launcher get no signal before the two seconds after that are over.
        for sig in (signal.SIGTERM, signal.SIGINT):
            with self.subTest(sig.name):
                code, kernel, report = self.ran({200: ["xvfb-run", 0, 0.1], 205: ["Xvfb", 200, 0.1], 210: ["launcher", 200, 0.1],
                                                 300: ["java", 210, 1]}, asked=(1, sig))
                self.assertEqual([(1, 300, "TERM"), (4, 200, "TERM"), (4, 205, "TERM"), (4, 210, "TERM")], kernel.signals)
                self.assertEqual((0, "[edt] stopped, nothing left running\n"), (code, report))

    def test_a_scope_that_gets_a_signal_leaves_what_a_hanging_jvm_keeps_until_the_kill(self):
        # As test_what_a_hanging_jvm_started_is_asked_at_two_thirds, a second later: the wait counts from the poll that
        # finds the signal.
        for sig, (ends, left) in itertools.product((signal.SIGTERM, signal.SIGINT), ((0.1, ()), (None, (400,)))):
            with self.subTest(sig.name, ends=ends):
                code, kernel, report = self.ran({**self.hanging_edt(), 400: ["helper", 300, ends]}, asked=(1, sig))
                self.assertEqual([(1, 300, "TERM"), (21, 400, "TERM"), *((31, pid, "KILL") for pid in (200, 205, 210, 300, *left))], kernel.signals)
                self.assertEqual((0, "::warning::EDT did not stop by itself within 30 seconds; killed: xvfb-run[200] Xvfb[205] launcher[210] java[300]%s\n"
                                     "[edt] stopped, nothing left running\n" % (" helper[400]" * len(left))), (code, report))

    def test_a_scope_that_gets_a_signal_leaves_what_no_term_ends_after_the_jvm_until_the_kill(self):
        # As test_what_no_term_ends_after_the_jvm_is_asked_once_and_left_until_the_kill, a second later.
        for sig, wait in ((signal.SIGTERM, 30), (signal.SIGINT, 30), (signal.SIGTERM, 9), (signal.SIGINT, 9)):
            with self.subTest(sig.name, wait=wait), mock.patch.dict(os.environ, EDT_STOP_SECONDS=str(wait)):
                code, kernel, report = self.ran(self.deaf_edt(), asked=(1, sig))
                self.assertEqual([(1, 300, "TERM"), (4, 200, "TERM"), (4, 205, "TERM"), (4, 210, "TERM"),
                                  (1 + wait, 200, "KILL"), (1 + wait, 205, "KILL"), (1 + wait, 210, "KILL")], kernel.signals)
                self.assertEqual((0, "::warning::EDT did not stop by itself within %d seconds; killed: xvfb-run[200] Xvfb[205] launcher[210]\n"
                                     "[edt] stopped, nothing left running\n" % wait), (code, report))

    def test_a_scope_that_gets_a_signal_waits_as_long_as_the_environment_says(self):
        # Nobody has left a request, so no request tells the wait: it is EDT_STOP_SECONDS, seven seconds here. What the JVM
        # that hangs has started is asked at the first poll after two thirds of them, 4.7 seconds after the signal.
        for sig, (ends, left) in itertools.product((signal.SIGTERM, signal.SIGINT), ((0.1, ()), (None, (400,)))):
            with self.subTest(sig.name, ends=ends), mock.patch.dict(os.environ, EDT_STOP_SECONDS="7"):
                code, kernel, report = self.ran({**self.hanging_edt(), 400: ["helper", 300, ends]}, asked=(1, sig))
                self.assertEqual([(1, 300, "TERM"), (5.7, 400, "TERM"), *((8, pid, "KILL") for pid in (200, 205, 210, 300, *left))], kernel.signals)
                self.assertEqual((0, "::warning::EDT did not stop by itself within 7 seconds; killed: xvfb-run[200] Xvfb[205] launcher[210] java[300]%s\n"
                                     "[edt] stopped, nothing left running\n" % (" helper[400]" * len(left))), (code, report))

    def test_an_edt_that_was_asked_to_stop_was_stopped_whatever_its_code(self):
        kernel, report = self.stopped({200: ["xvfb-run", 0, None], 300: ["java", 200, 1], 400: ["helper", 0, 0.1]}, exits={200: (0.5, 13 << 8)})
        self.assertEqual([(0, 300, "TERM"), (3, 400, "TERM")], kernel.signals)
        self.assertEqual("[edt] stopped, nothing left running\n", report)

    def test_a_java_with_the_pid_of_one_that_was_asked_is_asked_too(self):
        kernel, report = self.stopped({300: ["java", 0, 0.1], 400: ["helper", 0, None]}, {1: {300: ["java", 400, 0.1]}, 2: {400: ["helper", 0, 0]}}, seconds=9)
        self.assertEqual([(0, 300, "TERM"), (1, 300, "TERM"), (3.1, 400, "TERM")], kernel.signals,
                         "the java that starts at 1 is another process with that pid; the helper two seconds after it is gone at 1.1")
        self.assertEqual("[edt] stopped, nothing left running\n", report)

    def test_what_is_left_is_asked_once_well_after_the_last_java(self):
        # EDT's JVM is gone at 5, and the worker it had started is asked then and gone at 6. All that is left is asked two
        # seconds after that, each once, the wrapper, the display and the launcher with it and not before; what does not end
        # on TERM is killed when the wait is over.
        kernel, report = self.stopped({200: ["xvfb-run", 0, 0.1], 205: ["Xvfb", 200, 0.1], 210: ["launcher", 200, 0.1], 300: ["java", 210, 5],
                                       310: ["java", 300, 1], 400: ["helper", 300, 7], 500: ["deaf", 300, None]})
        self.assertEqual([(0, 300, "TERM"), (5, 310, "TERM"),
                          (8, 200, "TERM"), (8, 205, "TERM"), (8, 210, "TERM"), (8, 400, "TERM"), (8, 500, "TERM"), (30, 500, "KILL")], kernel.signals)
        self.assertEqual("::warning::EDT did not stop by itself within 30 seconds; killed: deaf[500]\n[edt] stopped, nothing left running\n", report)

    def test_what_is_left_is_asked_before_the_time_is_over(self):
        kernel, report = self.stopped({200: ["xvfb-run", 0, 0.1], 300: ["java", 200, 1.5], 400: ["helper", 300, 1]}, seconds=3)
        self.assertEqual([(0, 300, "TERM"), (2, 200, "TERM"), (2, 400, "TERM")], kernel.signals,
                         "at two thirds of the wait, not two seconds after the JVM is gone at 1.5: the wrapper as well as what the JVM had started")
        self.assertEqual("[edt] stopped, nothing left running\n", report, "the helper is gone at the poll the wait is over at, and is not killed")

    def test_what_is_left_of_a_jvm_that_ends_late_in_the_wait_is_asked_at_the_poll_that_finds_it_gone(self):
        # The JVM ends after two thirds of the wait. What it has started is asked at two thirds, while it still runs: the
        # helper, which no TERM ends, and the worker the helper has started. The wrapper, the display and the launcher are
        # asked at the poll that finds the JVM gone: not two seconds later, for most of the time is over, and not never. Two
        # thirds of eight seconds are over at the poll at 5.4.
        for wait, late, ends in ((30, 20, 25), (9, 6, 7), (8, 5.4, 7)):
            with self.subTest(wait=wait):
                kernel, report = self.stopped({200: ["xvfb-run", 0, None], 205: ["Xvfb", 200, 0.1], 210: ["launcher", 200, 0.1], 300: ["java", 210, ends],
                                               400: ["helper", 300, None], 410: ["worker", 400, 0.1]}, seconds=wait)
                self.assertEqual([(0, 300, "TERM"), (late, 400, "TERM"), (late, 410, "TERM"),
                                  (ends, 200, "TERM"), (ends, 205, "TERM"), (ends, 210, "TERM"), (wait, 200, "KILL"), (wait, 400, "KILL")], kernel.signals)
                self.assertEqual("::warning::EDT did not stop by itself within %d seconds; killed: xvfb-run[200] helper[400]\n"
                                 "[edt] stopped, nothing left running\n" % wait, report)

    def test_what_is_gone_at_the_poll_a_wait_of_three_tenths_is_over_at_is_not_killed(self):
        # What the JVM that hangs has started is asked at the second poll and is gone at the third, at which the wait is
        # over. Two tenths of a second and one more are a hair more than three tenths, when they are added as seconds.
        kernel, report = self.stopped({**self.hanging_edt(), 400: ["helper", 300, 0.1]}, seconds=0.3)
        self.assertEqual([(0, 300, "TERM"), (0.2, 400, "TERM"), *((0.3, pid, "KILL") for pid in (200, 205, 210, 300))], kernel.signals)
        self.assertEqual("::warning::EDT did not stop by itself within 0.3 seconds; killed: xvfb-run[200] Xvfb[205] launcher[210] java[300]\n"
                         "[edt] stopped, nothing left running\n", report)

    def test_a_jvm_that_ends_the_moment_it_is_asked_is_found_gone_at_the_next_poll(self):
        kernel, report = self.stopped({200: ["xvfb-run", 0, 0.1], 300: ["java", 200, 0]})
        self.assertEqual([(0, 300, "TERM"), (2.1, 200, "TERM")], kernel.signals,
                         "the wrapper two seconds after the poll that finds the JVM gone, which is the one after the poll that asked it")
        self.assertEqual("[edt] stopped, nothing left running\n", report)

    def test_nothing_but_the_jvm_is_asked_while_it_runs(self):
        kernel, _ = self.stopped({200: ["xvfb-run", 0, 0.1], 300: ["java", 200, 8]}, stall=1)
        self.assertEqual([(0, 300, "TERM"), (8 + 2, 200, "TERM")], kernel.signals, "however long the scope did not look")

    def test_a_wrapper_that_ends_in_the_time_to_clean_up_is_never_asked(self):
        # The JVM is gone half a second after it is asked, and what is left is asked at the poll two seconds after the one
        # that finds it gone: at 2.5. A wrapper that ends by itself before that poll, at once or at the last moment, gets
        # no signal at all; one that is still there is asked at it, and not before. A helper outlives the JVM in each case.
        for ends, asked in ((0.6, []), (2.45, []), (2.55, [(2.5, 200, "TERM")])):
            with self.subTest(ends=ends):
                kernel, report = self.stopped({200: ["xvfb-run", 0, None], 300: ["java", 200, 0.5], 400: ["helper", 0, 0.1]},
                                              exits={200: (ends, 0)})
                self.assertEqual([(0, 300, "TERM"), *asked, (2.5, 400, "TERM")], kernel.signals)
                self.assertEqual("[edt] stopped, nothing left running\n", report, "and nobody is killed")

    def test_the_time_to_clean_up_after_the_jvm_counts_from_the_poll_that_finds_it_gone(self):
        # The scope gets no processor from the first second to the fourth, and the JVM ends in between: early, or right
        # before the scope looks again. The last poll that saw the JVM is three seconds old by then.
        for ends in (1.5, 3.95):
            with self.subTest(ends=ends):
                kernel, _ = self.stopped({200: ["xvfb-run", 0, 0.1], 300: ["java", 200, ends]}, stall=1)
                self.assertEqual([(0, 300, "TERM"), (1 + 3 + 2, 200, "TERM")], kernel.signals, "two seconds from the poll that found the JVM gone")

    def test_a_jvm_that_comes_back_holds_the_time_to_clean_up_again(self):
        # The first JVM is gone at 1, another runs from 2 to 3: what is left is asked two seconds after the second is gone.
        kernel, _ = self.stopped({200: ["xvfb-run", 0, 0.1], 300: ["java", 200, 1]}, {2: {301: ["java", 200, 1]}})
        self.assertEqual([(0, 300, "TERM"), (2, 301, "TERM"), (2 + 1 + 2, 200, "TERM")], kernel.signals)

    def test_what_cleans_up_after_a_wrapper_that_was_asked_has_time_for_it(self):
        kernel, _ = self.stopped({200: ["xvfb-run", 0, 0.5]}, {0.3: {210: ["rm", 0, 0.1]}})
        self.assertEqual([(0, 200, "TERM"), (2, 210, "TERM")], kernel.signals)

    def test_edt_is_asked_even_when_there_is_no_time(self):
        kernel, report = self.stopped({**self.hanging_edt(), 400: ["helper", 300, 0.1]}, seconds=0)
        self.assertEqual([(0, 300, "TERM"), *((0.1, pid, "KILL") for pid in (200, 205, 210, 300, 400))], kernel.signals,
                         "the JVM is asked, and it alone, at the one poll before the kill: two thirds of no time are over, and what it has started is not asked")
        self.assertEqual("::warning::EDT did not stop by itself within 0 seconds; killed: xvfb-run[200] Xvfb[205] launcher[210] java[300] helper[400]\n"
                         "[edt] stopped, nothing left running\n", report)

    def test_without_a_subreaper_nothing_is_started(self):
        module = scope_module()
        with tempfile.TemporaryDirectory() as folder, mock.patch.object(module.ctypes, "CDLL") as libc, mock.patch.object(module.os, "posix_spawnp") as spawn:
            libc.return_value.prctl.return_value = -1
            self.assertRaisesRegex(SystemExit, "prctl failed", module.run, folder, ["true"])
        spawn.assert_not_called()

    def test_a_process_that_ends_right_before_a_signal_is_not_named(self):
        kernel, report = self.stopped({300: ["java", 0, "before"]})
        self.assertEqual(([], "[edt] stopped, nothing left running\n"), (kernel.signals, report))
        kernel, report = self.stopped({**self.hanging_edt(), 400: ["helper", 300, "before"]}, seconds=0)
        self.assertEqual([(0, 300, "TERM"), (0.1, 200, "KILL"), (0.1, 205, "KILL"), (0.1, 210, "KILL"), (0.1, 300, "KILL")], kernel.signals)
        self.assertEqual("::warning::EDT did not stop by itself within 0 seconds; killed: xvfb-run[200] Xvfb[205] launcher[210] java[300]\n"
                         "[edt] stopped, nothing left running\n", report, "all that the kill reached, and not the helper")

    def test_no_poll_leaves_a_pidfd_open_but_of_those_asked(self):
        helpers = range(301, 310)
        kernel, report = self.stopped({**self.hanging_edt(), **{pid: ["helper", 300, None] for pid in helpers}}, seconds=9)
        self.assertEqual([(0, 300, "TERM"), *((6, pid, "TERM") for pid in helpers), *((9, pid, "KILL") for pid in (200, 205, 210, 300, *helpers))],
                         kernel.signals)
        self.assertEqual("::warning::EDT did not stop by itself within 9 seconds; killed: xvfb-run[200] Xvfb[205] launcher[210] java[300] %s\n"
                         "[edt] stopped, nothing left running\n" % " ".join("helper[%d]" % pid for pid in helpers), report)
        self.assertLessEqual(kernel.most, 10, "of the JVM and the nine it had started, over ninety polls, and of none that was not asked")
        kernel, report = self.stopped({300: ["java", 0, 6]}, {when: {pid: ["java", 0, 0]} for when, pid in enumerate(range(301, 306))}, seconds=9)
        self.assertEqual([(0, 300, "TERM"), (0.1, 301, "TERM"), (1, 302, "TERM"), (2, 303, "TERM"), (3, 304, "TERM"), (4, 305, "TERM")], kernel.signals)
        self.assertEqual("[edt] stopped, nothing left running\n", report)
        self.assertLessEqual(kernel.most, 2, "nor of those that have ended")


class CommandTest(unittest.TestCase):
    def test_anything_but_a_number_of_seconds_is_the_default(self):
        module = scope_module()
        for text, seconds in (("0", 0), ("1.5", 1.5), ("5\n", 5), ("-1", 30), ("inf", 30), ("1e999", 30), ("nan", 30), ("", 30), (None, 30)):
            with self.subTest(text):
                self.assertEqual(seconds, module.seconds_from(text))

    def test_a_command_line_that_is_none_of_the_two_says_how_to_use_it(self):
        module = scope_module()
        for args in ([], ["run"], ["run", "folder"], ["walk", "folder", "true"], ["stop", "folder", "more"]):
            with self.subTest(args):
                self.assertRaisesRegex(SystemExit, "edt_scope.py run DIR COMMAND", module.main, args)


@unittest.skipUnless(sys.platform == "linux", "the scope runs on the Linux runners")
class StopStepTest(unittest.TestCase):
    """The stop step next to a scope that ends, or does not, while it looks."""

    def test_a_scope_that_is_gone_does_not_run(self):
        module, gone = scope_module(), subprocess.Popen(["true"])
        gone.wait()
        with tempfile.TemporaryDirectory() as folder:
            self.assertFalse(module.scope_runs(folder))
            for pid in (str(gone.pid), "", str(os.getpid())):
                with self.subTest(pid=pid):
                    (Path(folder) / "pid").write_text(pid + "\n")
                    self.assertFalse(module.scope_runs(folder))

    def stopping(self, scope_runs):
        module, now = scope_module(), [0.0]

        def sleep(seconds):
            now[0] += seconds
            self.assertLess(now[0], 100, "the stop step does not end")
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()) as out, \
                mock.patch.dict(os.environ, EDT_STOP_SECONDS="30"), mock.patch.object(module, "scope_runs", scope_runs), \
                mock.patch.object(module, "time", types.SimpleNamespace(monotonic=lambda: now[0], sleep=sleep)):
            (Path(folder) / "pid").write_text("1\n")
            self.assertEqual(0, module.stop(folder))
        return out.getvalue(), now[0]

    def test_a_scope_that_reports_and_ends_between_two_looks_has_reported(self):
        def scope_runs(folder):
            (Path(folder) / "report").write_text("[edt] stopped, nothing left running\n")
            return False
        self.assertEqual("[edt] stopping EDT\n[edt] stopped, nothing left running\n", self.stopping(scope_runs)[0])

    def test_a_scope_that_is_gone_without_a_report_is_not_waited_for(self):
        # The stop step ends at the look that finds the scope gone: its first, or its fourth after three that found it running.
        for looks in (1, 4):
            with self.subTest(looks=looks):
                runs = iter([True] * (looks - 1) + [False])
                out, waited = self.stopping(lambda folder: next(runs))
                self.assertEqual("[edt] stopping EDT\n::warning::the process that ran EDT is gone without a report; what EDT started may still run\n", out)
                self.assertAlmostEqual((looks - 1) * 0.1, waited, msg="one poll between two looks, and none after the last")

    def test_a_scope_that_does_not_report_is_not_waited_for_without_end(self):
        out, waited = self.stopping(lambda folder: True)
        self.assertEqual("[edt] stopping EDT\n::warning::EDT is still being stopped after the wait; what EDT started may still run\n", out)
        self.assertAlmostEqual(45, waited, delta=1)


if __name__ == "__main__":
    unittest.main()
