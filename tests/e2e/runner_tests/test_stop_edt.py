"""The Stop EDT steps end EDT itself and all it started, not only the xvfb-run script (issue #1679)."""

import contextlib
import importlib.util
import io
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
# What xvfb-run does: it starts a display, runs its command as a child and cleans up when the command ends.
WRAPPER = """#!/bin/bash
cd "$(dirname "$0")"
sleep 300 &
echo $! >> pids
trap "kill $!; touch cleaned" EXIT
./launcher
"""
# The same, with a display that tells whether it was signalled before the JVM had ended, and a wrapper that tells
# whether it was signalled at all: EDT's JVM must end first, and the wrapper end its display itself.
ORDERED_WRAPPER = """#!/bin/bash
cd "$(dirname "$0")"
bash -c 'trap "[ -e jvm-ended ] || touch display-early; exit 0" TERM; while :; do sleep 0.1; done' &
echo $! >> pids
trap "touch wrapper-signalled" TERM
trap "kill $!; touch cleaned" EXIT
./launcher
"""
LAUNCHER = """#!/bin/bash
./java 300 &
echo $! >> pids
[ -n "$(head -c 2 java | grep '#!')" ] || touch ready
wait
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

    def start(self, java, wrapper=WRAPPER):
        """`edt_scope.py run` over a stand-in for `xvfb-run ... eclipse ...`; the JVM is a program with that name."""
        for name, text in {"xvfb-run": wrapper, "launcher": LAUNCHER, "java": java}.items():
            (self.folder / name).write_bytes(text if isinstance(text, bytes) else text.encode("utf-8"))
            (self.folder / name).chmod(0o755)
        scope = subprocess.Popen([sys.executable, str(SCRIPT), "run", str(self.scope), str(self.folder / "xvfb-run")],
                                 env=dict(os.environ, PIDS_OF_THIS_TEST="1"))
        self.addCleanup(self.end, scope)
        return self.until(lambda: (self.folder / "ready").exists() and len(numbers(self.folder / "pids")) >= 2,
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

    def stop(self, *args, seconds="3"):
        """The stop step's whole output, both streams. How long EDT may take is the stop step's to say, as in CI."""
        run = subprocess.run([sys.executable, str(SCRIPT), "stop", *args], env=dict(os.environ, EDT_STOP_SECONDS=seconds),
                             capture_output=True, text=True, timeout=90)
        self.assertEqual(0, run.returncode, run.stderr)
        return run.stdout + run.stderr

    def test_edt_and_the_display_end_and_the_wrapper_cleans_up(self):
        pids = self.start(Path(shutil.which("sleep")).read_bytes())
        out = self.stop(str(self.scope))
        self.assertEqual("[edt] stopping EDT\n[edt] stopped, nothing left running\n", out)
        self.assertEqual([], [p for p in pids if alive(p)])
        self.assertTrue((self.folder / "cleaned").exists(), "the JVM ended first, so the wrapper removed what it had made")

    def test_the_jvm_ends_before_the_display_or_the_wrapper_is_signalled(self):
        pids = self.start("#!/bin/bash\ntrap 'sleep 0.5; touch jvm-ended; exit 0' TERM\ntouch ready\nwhile :; do sleep 0.1; done\n",
                          ORDERED_WRAPPER)
        out = self.stop(str(self.scope), seconds="5")
        self.assertEqual("[edt] stopping EDT\n[edt] stopped, nothing left running\n", out)
        self.assertTrue((self.folder / "jvm-ended").exists(), "the JVM was asked to stop")
        self.assertFalse((self.folder / "display-early").exists(), "the display was signalled while the JVM still ran")
        self.assertFalse((self.folder / "wrapper-signalled").exists(), "the wrapper was signalled")
        self.assertTrue((self.folder / "cleaned").exists(), "the wrapper ended its display itself")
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
        # Each relay starts the next one in a session of its own and ends, all through the stop and the kill.
        relay = self.folder / "relay"
        relay.write_text('#!/bin/bash\necho $$ >> "$(dirname "$0")/relays"\n'
                         '[ "$1" -gt 0 ] && setsid "$0" $(($1 - 1)) &\nsleep 0.05\n')
        relay.chmod(0o755)
        self.start("#!/bin/bash\n%s 80 &\ntouch ready\nwhile :; do sleep 0.1; done\n" % relay)
        out = self.stop(str(self.scope), seconds="2")
        self.assertTrue(out.endswith("[edt] stopped, nothing left running\n"), out)
        relays = numbers(self.folder / "relays")
        self.assertGreater(len(relays), 10, "the chain was handed on while EDT was stopped")
        self.assertEqual([], [p for p in relays + numbers(self.folder / "pids") if alive(p)], out)

    def test_what_outlives_the_jvm_is_asked_to_stop_too(self):
        self.start("#!/bin/bash\nsetsid -f /bin/bash -c 'trap \"touch asked; exit 0\" TERM; echo $$ > helper; while :; do sleep 0.1; done'\n"
                   "trap 'exit 0' TERM\ntouch ready\nwhile :; do sleep 0.1; done\n", ORDERED_WRAPPER)
        helper = self.folder / "helper"
        self.until(lambda: numbers(helper), "the helper did not start")
        out = self.stop(str(self.scope), seconds="20")
        self.assertEqual("[edt] stopping EDT\n[edt] stopped, nothing left running\n", out, "nothing had to be killed")
        self.assertTrue((self.folder / "asked").exists(), "the helper got TERM")
        self.assertFalse((self.folder / "wrapper-signalled").exists(), "the wrapper had time to end by itself")
        self.assertFalse(alive(numbers(helper)[0]))

    def test_what_a_jvm_that_hangs_has_started_is_asked_before_it_is_killed(self):
        pids = self.start("#!/bin/bash\ntrap : TERM\n/bin/bash -c 'trap \"touch asked; exit 0\" TERM; touch ready; while :; do sleep 0.1; done' &\n"
                          "while :; do sleep 0.1; done\n", ORDERED_WRAPPER)
        out = self.stop(str(self.scope), seconds="3")
        self.assertRegex(out, r"::warning::EDT did not stop by itself within 3 seconds; killed: .*\bjava\[%d\]" % pids[1])
        self.assertTrue((self.folder / "asked").exists(), "what runs below the JVM got TERM")
        for name in ("display-early", "wrapper-signalled"):
            self.assertFalse((self.folder / name).exists(), "neither the display nor the wrapper did while the JVM ran")

    def test_a_scope_that_is_asked_to_end_stops_edt_first(self):
        pids = self.start("#!/bin/bash\ntrap 'touch jvm-ended; exit 0' TERM\ntouch ready\nwhile :; do sleep 0.1; done\n")
        os.kill(numbers(self.scope / "pid")[0], signal.SIGTERM)
        self.until((self.scope / "report").exists, "the scope did not stop EDT")
        self.assertEqual("[edt] stopped, nothing left running\n", (self.scope / "report").read_text())
        self.assertTrue((self.folder / "jvm-ended").exists(), "the JVM was asked to stop")
        self.assertEqual([], [p for p in pids if alive(p)])

    def test_a_scope_that_was_killed_is_a_warning(self):
        pids = self.start(Path(shutil.which("sleep")).read_bytes())
        self.addCleanup(self.until, lambda: not any(alive(p) for p in pids), "the test left something running")
        self.addCleanup(os.kill, pids[1], signal.SIGKILL)  # the wrapper then ends the rest
        os.kill(numbers(self.scope / "pid")[0], signal.SIGKILL)
        started = time.monotonic()
        self.assertEqual("[edt] stopping EDT\n::warning::the process that ran EDT is gone without a report; what EDT started may still run\n",
                         self.stop(str(self.scope)))
        self.assertLess(time.monotonic() - started, 10, "and there is nothing to wait for")

    def test_edt_does_not_ignore_the_signals_python_ignores(self):
        pids = self.start(Path(shutil.which("sleep")).read_bytes())
        ignored = int(re.search(r"SigIgn:\s+(\w+)", Path("/proc/%d/status" % pids[1]).read_text())[1], 16)
        self.assertEqual(0, ignored & (1 << (signal.SIGPIPE - 1) | 1 << (signal.SIGXFSZ - 1)))

    def test_an_edt_that_ends_within_the_wait_is_no_warning(self):
        self.start("#!/bin/bash\ntrap 'sleep 0.5; exit 0' TERM\ntouch ready\nwhile :; do sleep 0.1; done\n")
        self.assertEqual("[edt] stopping EDT\n[edt] stopped, nothing left running\n", self.stop(str(self.scope), seconds="1"))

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
        tools = self.folder / "bin"
        tools.mkdir()
        (tools / "xvfb-run").write_text('#!/bin/bash\nwhile [ "${1#-}" != "$1" ]; do [ "$1" = -s ] && shift; shift; done\n'
                                        'sleep 300 &\necho $! >> "$PIDS"\ntrap "kill $!" EXIT\n"$@"\n')
        (tools / "xvfb-run").chmod(0o755)
        for case, payload, expected in (
                ("a running EDT", 'sleep 300 &\necho $! >> "$PIDS"\ntouch "$PIDS.ready"\nwait\n',
                 "[edt] stopping EDT\n[edt] stopped, nothing left running\n"),
                ("an EDT that fails after it started", 'touch "$PIDS.ready"\nexit 13\n',
                 "[edt] nothing to stop: EDT has already exited\n"),
                ("no EDT to start", None, "[edt] nothing to stop: EDT has already exited\n")):
            for workflow in (".github/workflows/e2e-tests.yml", ".github/actions/setup-edt/action.yml"):
                with self.subTest(case, workflow=workflow):
                    run = self.folder / ("%d-%s" % (len(case), Path(workflow).stem))
                    (run / "eclipse").mkdir(parents=True)
                    if payload is not None:
                        (run / "eclipse" / "eclipse").write_text("#!/bin/bash\n" + payload)
                        (run / "eclipse" / "eclipse").chmod(0o755)
                    pids, env_file = run / "pids", run / "github-env"
                    env = dict(os.environ, PATH="%s:%s" % (tools, os.environ["PATH"]), GITHUB_ENV=str(env_file),
                               RUNNER_TEMP=str(run), GITHUB_WORKSPACE=str(ROOT), ECLIPSE=str(run / "eclipse"),
                               WS=str(run / "ws"), LOG=str(run / "edt.log"), PIDS=str(pids), JACOCO_AGENT="agent.jar",
                               EDT_JAVA="25")
                    subprocess.run(["bash", "-e", "-c", self.launch_lines(workflow)], env=env, cwd=ROOT, check=True, timeout=30)
                    written = dict(line.split("=", 1) for line in env_file.read_text().split())
                    self.assertEqual({"edt_scope", "edt_pid"}, set(written), written)
                    report = Path(written["edt_scope"]) / "report"
                    self.until(lambda: Path(str(pids) + ".ready").exists() or report.exists(), "the stand-in did not start")
                    if payload is None or "exit" in payload:
                        self.until(report.exists, "the scope did not end with EDT")
                    out = self.stop_step(workflow, {"PATH": os.environ["PATH"], "edt_scope": written["edt_scope"]})
                    self.assertEqual(expected, out)
                    self.assertEqual([], [p for p in numbers(pids) + [int(written["edt_pid"])] if alive(p)], out)

    def launch_lines(self, workflow):
        """The lines of a launch step from the scope's comment to the export of edt_pid, as bash runs them."""
        text = (ROOT / workflow).read_text(encoding="utf-8").splitlines()
        at = next(i for i, line in enumerate(text) if "Every process EDT starts stays below edt_scope.py" in line)
        last = next(i for i in range(at, len(text)) if re.fullmatch(r'echo "edt_pid=\$(?:!|edt_pid)" >> "\$GITHUB_ENV"', text[i].strip()))
        return "\n".join(line.strip() for line in text[at:last + 1]).replace("${{ inputs.java-runtime }}", "25")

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
        for name, start in (("e2e-tests.yml", 'python3 .github/scripts/edt_scope.py run "$edt_scope" xvfb-run '),
                            ("conformance.yml", "uses: ./.github/actions/setup-edt")):
            with self.subTest(name):
                text = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8").replace("\r\n", "\n")
                self.assertEqual(1, text.count(start), "EDT is started once")
                self.assertEqual(1, text.count(stop), "and stopped once, through its scope")
                self.assertEqual(1, text.count("name: Stop EDT"))
                job = self.job(text, text.index(start))
                self.assertEqual(job, self.job(text, text.index(stop)), "in the job that starts it")
                self.assertLess(text.index(start), text.index(stop), "after it was started")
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
        module, me = scope_module(), os.getpid()
        table = {200: ("java", me), 300: ("java", 200), 310: ("sh", 200), 320: ("java", 310)}
        self.assertEqual([200], module.to_term(table, {pid: (name, 1000 + pid) for pid, (name, _) in table.items()}, set()),
                         "nor is one it has started through a shell")


class Kernel:
    """The clock and the processes run() finds, for the test to choose. A process is [name, parent pid, when TERM ends it]:
    after so many seconds, "before" the signal reaches it, or never (None). events: {second: processes that start then}.
    stall: when the machine gives the scope no processor for three seconds."""

    def __init__(self, processes, events, stall):
        self.now, self.processes, self.events, self.stall = 1000.0, processes, sorted(events.items()), stall
        self.ending, self.handles, self.signals, self.most, self.count = {}, {}, [], 0, 1000

    def sleep(self, seconds):
        self.most = max(self.most, len(self.handles))
        self.now += seconds
        if self.stall is not None and self.now - 1000 >= self.stall:
            self.now, self.stall = self.now + 3, None
        if self.now > 1100:
            raise AssertionError("run() does not end")
        for pid in [pid for pid, end in self.ending.items() if end <= self.now]:
            self.end(pid)
        while self.events and self.events[0][0] <= self.now - 1000:
            self.processes.update(self.events.pop(0)[1])

    def end(self, pid):
        del self.processes[pid]
        self.ending.pop(pid, None)
        for process in self.processes.values():
            process[1] = os.getpid() if process[1] == pid else process[1]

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
        self.signals.append((round(self.now, 1), pid, sig))
        if sig == signal.SIGKILL:
            self.end(pid)
        elif process[2] is not None:
            self.ending.setdefault(pid, self.now + process[2])

    def wait(self, *_):
        if not self.processes:
            raise ChildProcessError
        return 0, 0


@unittest.skipUnless(sys.platform == "linux", "the scope runs on the Linux runners")
class RunTest(unittest.TestCase):
    """run() from the request to stop on, over a made-up kernel."""

    def stopped(self, processes, events=(), seconds=30, stall=None):
        """The kernel and the report. A parent pid of 0 is the scope's."""
        for process in (*processes.values(), *(one for new in dict(events).values() for one in new.values())):
            process[1] = process[1] or os.getpid()
        module, kernel = scope_module(), Kernel(processes, dict(events), stall)
        with tempfile.TemporaryDirectory() as folder:
            spawn = lambda *_, **__: (Path(folder) / "stop").write_text("%g" % seconds)  # noqa: E731
            with mock.patch.multiple(module.os, posix_spawnp=spawn, waitpid=kernel.wait, pidfd_open=kernel.open, close=kernel.handles.pop), \
                    mock.patch.multiple(module.signal, signal=mock.DEFAULT, pidfd_send_signal=kernel.send), \
                    mock.patch.multiple(module, create=True, ctypes=mock.Mock(**{"CDLL.return_value.prctl.return_value": 0}),
                                        time=types.SimpleNamespace(monotonic=lambda: kernel.now, sleep=kernel.sleep), ended=kernel.gone,
                                        processes=lambda: {pid: tuple(process[:2]) for pid, process in kernel.processes.items()},
                                        parent_of=lambda pid: kernel.processes[pid][1]):
                self.assertEqual(0, module.run(folder, ["xvfb-run"]))
            return kernel, (Path(folder) / "report").read_text()

    def test_a_java_with_the_pid_of_one_that_was_asked_is_asked_too(self):
        kernel, report = self.stopped({300: ["java", 0, 0.1], 400: ["helper", 0, None]}, {1: {300: ["java", 400, 0.1]}, 2: {400: ["helper", 0, 0]}}, seconds=9)
        self.assertEqual([300, 300], [pid for _, pid, sig in kernel.signals if pid == 300 and sig == signal.SIGTERM])
        self.assertEqual("[edt] stopped, nothing left running\n", report)

    def test_what_is_left_is_asked_once_well_after_the_last_java(self):
        kernel, report = self.stopped({200: ["xvfb-run", 0, 0.1], 300: ["java", 200, 5], 310: ["java", 300, 1], 400: ["helper", 300, 7], 500: ["deaf", 300, None]})
        asked = {pid: [when for when, one, sig in kernel.signals if one == pid and sig == signal.SIGTERM] for pid in (300, 310, 200, 400, 500)}
        self.assertEqual([1] * 5, [len(when) for when in asked.values()], asked)
        (jvm,), (worker,), *rest = asked.values()
        self.assertAlmostEqual(5, worker - jvm, delta=0.3, msg="the worker once EDT's JVM has ended")
        for when, in rest:
            self.assertAlmostEqual(worker + 1 + 2, when, delta=0.3, msg="the others two seconds after the worker")
        self.assertRegex(report, r"killed: deaf\[500\]\n")

    def test_what_is_left_is_asked_before_the_time_is_over(self):
        kernel, report = self.stopped({300: ["java", 0, 1.5], 400: ["helper", 300, 0.5]}, seconds=3)
        self.assertEqual("[edt] stopped, nothing left running\n", report)

    def test_nothing_but_the_jvm_is_asked_while_it_runs(self):
        kernel, _ = self.stopped({200: ["xvfb-run", 0, 0.1], 300: ["java", 200, 8]}, stall=1)
        (first, jvm, _), (second, wrapper, _) = kernel.signals
        self.assertEqual((300, 200), (jvm, wrapper))
        self.assertAlmostEqual(8 + 2, second - first, delta=0.3, msg="however long the scope did not look")

    def test_what_cleans_up_after_a_wrapper_that_was_asked_has_time_for_it(self):
        kernel, _ = self.stopped({200: ["xvfb-run", 0, 0.5]}, {0.3: {210: ["rm", 0, 0.1]}})
        (first, one, _), (second, other, _) = kernel.signals
        self.assertEqual((200, 210), (one, other))
        self.assertAlmostEqual(2, second - first, delta=0.2)

    def test_edt_is_asked_even_when_there_is_no_time(self):
        kernel, report = self.stopped({300: ["java", 0, None]}, seconds=0)
        self.assertEqual([signal.SIGTERM, signal.SIGKILL], [sig for _, _, sig in kernel.signals])

    def test_without_a_subreaper_nothing_is_started(self):
        module = scope_module()
        with tempfile.TemporaryDirectory() as folder, mock.patch.object(module.ctypes, "CDLL") as libc, mock.patch.object(module.os, "posix_spawnp") as spawn:
            libc.return_value.prctl.return_value = -1
            self.assertRaisesRegex(SystemExit, "prctl failed", module.run, folder, ["true"])
        spawn.assert_not_called()

    def test_a_process_that_ends_right_before_a_signal_is_not_named(self):
        self.assertEqual("[edt] stopped, nothing left running\n", self.stopped({300: ["java", 0, "before"]})[1])
        kernel, report = self.stopped({300: ["java", 0, None], 400: ["helper", 300, "before"]}, seconds=0)
        self.assertRegex(report, r"killed: java\[300\]\n")

    def test_no_poll_leaves_a_pidfd_open_but_of_those_asked(self):
        kernel, _ = self.stopped({pid: ["java" if pid == 300 else "helper", 300 if pid > 300 else 0, None] for pid in range(300, 310)}, seconds=9)
        self.assertLessEqual(kernel.most, 10, "of ten processes, over ninety polls")
        kernel, _ = self.stopped({300: ["java", 0, 6]}, {when: {pid: ["java", 0, 0]} for when, pid in enumerate(range(301, 306))}, seconds=9)
        self.assertEqual(5, len({pid for _, pid, sig in kernel.signals if pid > 300 and sig == signal.SIGTERM}))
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

    def test_a_scope_that_does_not_report_is_not_waited_for_without_end(self):
        out, waited = self.stopping(lambda folder: True)
        self.assertEqual("[edt] stopping EDT\n::warning::EDT is still being stopped after the wait; what EDT started may still run\n", out)
        self.assertAlmostEqual(45, waited, delta=1)


if __name__ == "__main__":
    unittest.main()
