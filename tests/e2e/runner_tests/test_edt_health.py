"""edt_health.py tells an EDT that keeps a CI runner busy from one that rests (#1675)."""
import importlib.util
import io
import os
import re
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from contextlib import ExitStack, redirect_stdout, suppress
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / ".github" / "scripts" / "edt_health.py"
SPIN = "while True: pass"
FOUR = "import os\nos.fork(); os.fork()\n"  # four of what follows, to get half a core of a machine that others use too


def proc(parent, cpu, reaped=0.0, start=1, zombie=False, name="python3"):
    """A process as processes() gives it."""
    return {"parent": parent, "name": name, "threads": 1, "start": start, "zombie": zombie, "cpu": cpu, "reaped": reaped}


def busy(snapshot, *pids):
    """A table where each of `pids` has used half a processor second more with every snapshot: one core while measured."""
    return {100: proc(1, 0), **{pid: proc(100, 0.5 * snapshot, name="java") for pid in pids}}
REST = "import time; time.sleep(600)"


class FakeProc:
    """/proc for processes(): each stat file is read through open(), and `event` runs before the read it is set for."""

    def __init__(self, health, table, event=None, at=None):
        self.health, self.table, self.event, self.at, self.reads = health, table, event, at, 0

    def listdir(self, path):
        return [str(pid) for pid in self.table] + ["self"]

    def open(self, path, **_):
        if self.reads == self.at:
            self.event(self.table)
        self.reads += 1
        pid = int(path.split("/")[2])
        if pid not in self.table:
            raise FileNotFoundError(path)
        p, ticks = self.table[pid], self.health._TICKS
        fields = ["Z" if p["zombie"] else "S", p["parent"]] + [0] * 9 + [round(p["cpu"] * ticks), 0,
                                                                         round(p["reaped"] * ticks), 0] + [0] * 2
        fields += [p["threads"], 0, p["start"]] + [0] * 30
        return io.StringIO("%d (%s) %s" % (pid, p["name"], " ".join(map(str, fields))))

    def patch(self):
        stack = ExitStack()
        stack.enter_context(mock.patch.object(self.health.os, "listdir", self.listdir))
        stack.enter_context(mock.patch.object(self.health, "open", self.open, create=True))
        return stack
DUMP = '''2026-12-29 19:00:00
Full thread dump OpenJDK 64-Bit Server VM:

"main" #1 [10] prio=6 os_prio=0 cpu=%s elapsed=100.00s tid=0x01 nid=10 waiting on condition  [0x01]
   java.lang.Thread.State: WAITING (parking)
\tat jdk.internal.misc.Unsafe.park(java.base@25/Native Method)

"Worker "x" 1" #2 [11] prio=5 os_prio=0 cpu=%s elapsed=90.00s tid=0x02 nid=11 runnable  [0x02]
   java.lang.Thread.State: RUNNABLE
\tat com.example.Render.loop(Render.java:7)

"GC Thread#0" os_prio=0 cpu=%s elapsed=100.00s tid=0x03 nid=12 runnable
'''


@unittest.skipUnless(sys.platform == "linux", "the checks read /proc")
class EdtHealthTest(unittest.TestCase):
    def setUp(self):
        spec = importlib.util.spec_from_file_location("edt_health", SCRIPT)
        self.health = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.health)
        self.health.IDLE_SECONDS = 0.5
        self.health.IDLE_ATTEMPTS = 2

    def start(self, code):
        """A process below a shell, as EDT runs below the xvfb-run script; the pid is that of the shell."""
        shell = subprocess.Popen(["sh", "-c", '"$0" -c "$1"; true', sys.executable, code])
        self.addCleanup(self.stop, shell)
        while len(self.health.below(shell.pid, self.health.processes())) < 2:
            time.sleep(0.01)
        return shell.pid

    def stop(self, shell):
        while True:
            running = {pid: process for pid, process in self.health.processes().items() if not process["zombie"]}
            tree = self.health.below(shell.pid, running)
            for pid in tree:  # from the top: whoever starts the others goes first
                with suppress(ProcessLookupError):  # it has ended by itself
                    os.kill(pid, 9)
            if not tree:
                break
        shell.wait()

    def idle(self, pid):
        with redirect_stdout(io.StringIO()) as out:
            code = self.health.idle(pid)
        return code, out.getvalue()

    def test_a_process_that_never_rests_fails_and_is_named(self):
        code, out = self.idle(self.start(SPIN))
        self.assertEqual(1, code)
        self.assertIn("measurement 2", out)
        self.assertIn("(measurement 3, to confirm)", out)
        self.assertRegex(out, r"python[\d.]*\[\d+\] \d\.\d\d cores")
        self.assertIn("::error title=EDT does not come to rest::", out)

    def test_a_resting_process_passes_at_once(self):
        code, out = self.idle(self.start(REST))
        self.assertEqual(0, code)
        self.assertNotIn("measurement 2", out)

    def snapshots(self, tables, run=None):
        """The module sees `tables`, one a snapshot of the tree, and a clock that only its sleep and `run` move."""
        tables, clock = list(tables), [1000.0]

        def sleep(seconds):
            clock[0] += seconds
        fake = mock.Mock(time=lambda: clock[0], monotonic=lambda: clock[0], sleep=sleep)
        stack = ExitStack()
        stack.enter_context(mock.patch.object(self.health, "snapshot", lambda root: tables.pop(0)))
        stack.enter_context(mock.patch.object(self.health, "time", fake))
        stack.enter_context(mock.patch.object(self.health, "is_jvm", lambda pid: pid in (101, 102)))
        if run:
            stack.enter_context(mock.patch.object(self.health.subprocess, "run", lambda command, **_: run(command, clock)))
        return stack

    def test_half_a_core_is_rest_and_more_is_not(self):
        for cores, expected in ((0.5, 0), (0.52, 1)):
            with self.subTest(cores=cores), self.snapshots([{100: proc(1, cores / 2 * n)} for n in (0, 1, 1, 2, 2, 3)]):
                self.assertEqual(expected, self.idle(100)[0])

    def test_work_that_ends_is_waited_for(self):
        rested = {100: proc(1, 0), 101: proc(100, 0.5)}
        with self.snapshots([busy(0, 101), busy(1, 101), rested, rested]):
            code, out = self.idle(100)
        self.assertEqual(0, code, out)
        self.assertIn("(measurement 1): java[101] 1.00 cores", out)
        self.assertIn("(measurement 2): nothing", out)

    def test_work_that_ends_in_the_last_measurement_is_no_failure(self):
        rested = {100: proc(1, 0), 101: proc(100, 1.0)}
        dumps = lambda command, clock: mock.Mock(stdout=DUMP % ("1.00ms", "1.00ms", "1.00ms"))  # noqa: E731
        with self.snapshots([busy(0, 101), busy(1, 101), busy(1, 101), busy(2, 101), rested, rested], dumps):
            code, out = self.idle(100)
        self.assertEqual(0, code, out)
        self.assertIn("(measurement 2): java[101] 1.00 cores", out)
        self.assertIn("(measurement 3, to confirm): nothing", out)
        self.assertNotIn("::error", out)

    def test_an_edt_that_ends_before_the_last_measurement_is_no_failure(self):
        with self.snapshots([busy(n, 101) for n in range(5)] + [{}]):
            code, out = self.idle(100)
        self.assertEqual(0, code, out)
        self.assertRegex(out, r"nothing to measure: EDT is not running\n$")

    def test_the_busiest_processes_are_shown_first_and_those_that_ended_last(self):
        before = {100: proc(1, 0), **{pid: proc(100, 0) for pid in range(101, 107)}, 107: proc(100, 1)}
        after = {100: proc(1, 0, reaped=2), **{pid: proc(100, 107 - pid) for pid in range(101, 107)}}
        with self.snapshots([before, after, after, after]):
            code, out = self.idle(100)
        self.assertEqual(0, code, out)
        self.assertEqual(["101", "102", "103", "104", "105"], re.findall(r"python3\[(\d+)\]", out))
        self.assertIn("; processes that ended meanwhile 2.00 cores\n", out)

    def test_only_a_busy_jvm_is_asked_for_its_threads(self):
        self.health.IDLE_SECONDS = 2
        tables = [{100: proc(1, 0), 101: proc(100, 2 * n, name="java"), 102: proc(100, 2 * n), 103: proc(100, 0.4 * n, name="java")} for n in range(6)]
        with self.snapshots(tables), mock.patch.object(self.health, "is_jvm", lambda pid: pid != 102), \
                mock.patch.object(self.health, "thread_dump", return_value={}) as dump:
            code, out = self.idle(100)
        self.assertEqual((1, [mock.call(101)] * 2), (code, dump.call_args_list))
        self.assertIn("2.20 cores in use 6 seconds after the last call", out)

    def test_each_jvm_is_timed_from_its_own_thread_dump(self):
        calls = []

        def run(command, clock):
            calls.append(command[1])
            if calls == ["101", "102"]:
                clock[0] += 30  # the first dump of the second JVM takes 30 seconds
            first = calls.count(command[1]) == 1
            return mock.Mock(stdout=DUMP % ("1.00ms", "1000.00ms" if first else "3000.00ms", "1.00ms"))
        with self.snapshots([busy(i, 101, 102) for i in range(6)], run):
            code, out = self.idle(100)
        self.assertEqual(1, code, out)
        # 2 seconds of the worker: the first JVM over the slow dump and the window, the second over the window alone.
        self.assertIn("the busiest threads of java[101]:\n  0.07 cores: Worker", out)
        self.assertIn("the busiest threads of java[102]:\n  4.00 cores: Worker", out)

    def test_a_child_reaped_by_a_child_that_was_reaped_counts_only_within_the_window(self):
        # A -> B -> C; C uses one second more, B reaps C, then A reaps B: A's reaped time holds both whole lives.
        before = {100: proc(1, 0), 101: proc(100, 0), 102: proc(101, 2), 103: proc(102, 10)}
        after = {100: proc(1, 0), 101: proc(100, 0, reaped=2 + 11)}
        self.assertAlmostEqual(1.0, self.health.tree_cores(100, before, after, 1.0))

    def test_a_process_that_got_the_pid_of_another_counts_from_its_start(self):
        before = {100: proc(1, 0), 200: proc(1, 10, start=5, name="other")}
        after = {100: proc(1, 0), 200: proc(100, 1, start=50, name="java")}
        self.assertAlmostEqual(1.0, self.health.tree_cores(100, before, after, 1.0))
        self.assertAlmostEqual(1.0, self.health.cores(before, after, 1.0)[200])

    def test_a_child_that_exited_unreaped_keeps_its_time_out_of_its_parents(self):
        before = {100: proc(1, 0), 101: proc(100, 0), 102: proc(101, 0.8)}
        after = {100: proc(1, 0), 101: proc(100, 0.98), 102: proc(101, 0.8, zombie=True)}
        self.assertAlmostEqual(0.98, self.health.tree_cores(100, before, after, 1.0))

    def test_a_zombie_is_read_with_the_time_it_used(self):
        fake = FakeProc(self.health, {100: proc(1, 0), 101: proc(100, 0.98), 102: proc(101, 0.8, start=7, zombie=True)})
        with fake.patch():
            read = self.health.processes()
        self.assertEqual(proc(101, 0.8, start=7, zombie=True), read[102])

    def test_a_child_reaped_while_the_tree_is_read_is_counted_once(self):
        # The parent used 1 s and its child 0.6 s; the parent reaps the child before some read of a stat file. Each
        # read of the snapshot holds the child's time exactly once, wherever the reaping falls.
        def reap(table):
            child = table.pop(200)
            table[100]["reaped"] += child["cpu"]
        for at in range(8):
            with self.subTest(reaped_before_read=at):
                fake = FakeProc(self.health, {100: proc(1, 1.0), 200: proc(100, 0.6, zombie=True)}, reap, at)
                with fake.patch():
                    table = self.health.snapshot(100)
                self.assertAlmostEqual(1.6, sum(table[p]["cpu"] + table[p]["reaped"] for p in self.health.below(100, table)))

    def test_a_child_reaped_before_it_is_read_is_counted_once(self):
        # Pids start again from the lowest: this child has a lower one than its parent, so its parent is read first.
        def reap(table):
            table[300]["reaped"] += table.pop(200)["cpu"]
        for at in range(8):
            with self.subTest(reaped_before_read=at):
                fake = FakeProc(self.health, {300: proc(100, 1.0), 200: proc(300, 0.6, zombie=True), 100: proc(1, 0)}, reap, at)
                with fake.patch():
                    table = self.health.snapshot(100)
                self.assertAlmostEqual(1.6, sum(table[p]["cpu"] + table[p]["reaped"] for p in self.health.below(100, table)))

    def test_a_process_whose_parent_ends_while_the_tree_is_read_is_counted_once(self):
        # Below a subreaper (100) an orphan gets a new parent in the tree. Its old one is gone when it is its turn to be read,
        # and the orphan may end before the subreaper is read.
        def orphan(table):
            del table[200]
            table[300]["parent"] = 100

        def orphan_that_ends(table):
            orphan(table)
            table[100]["reaped"] += table.pop(300)["cpu"]
        before = {300: proc(200, 50), 200: proc(100, 0), 100: proc(1, 0)}
        for event in (orphan, orphan_that_ends):
            for at in range(8):
                with self.subTest(event.__name__, before_read=at):
                    fake = FakeProc(self.health, {pid: dict(process) for pid, process in before.items()}, event, at)
                    with fake.patch():
                        table = self.health.snapshot(100)
                    self.assertEqual(50, sum(table[pid]["cpu"] + table[pid]["reaped"] for pid in self.health.below(100, table)))
                    self.assertAlmostEqual(0, self.health.tree_cores(100, before, table, 10))

    def test_a_tree_at_rest_is_read_twice(self):
        tree = {100: proc(1, 0), 101: proc(100, 5)}
        for table in ({2: proc(0, 0, name="kthreadd"), 1: proc(0, 0), **tree}, tree):  # who started the root does not matter
            fake = FakeProc(self.health, table)
            with self.subTest(list(table)), fake.patch():
                self.assertEqual(table, self.health.snapshot(100))
                self.assertEqual(2 * len(table), fake.reads)

    def test_a_tree_that_never_settles_is_taken_as_it_was_read_last(self):
        reads = [{100: proc(1, 0, reaped=n)} for n in range(6)]
        with mock.patch.object(self.health, "processes", side_effect=reads):
            self.assertEqual(reads[-1], self.health.snapshot(100))

    def test_a_process_outside_the_tree_with_the_pid_of_one_that_ended_in_it_is_another(self):
        before = {100: proc(1, 0), 101: proc(100, 50)}
        after = {100: proc(1, 0, reaped=50), 101: proc(1, 3, start=9)}
        self.assertEqual(0, self.health.tree_cores(100, before, after, 10))

    def measured(self, before, after, pause=lambda clock: None):
        """What a measurement of ten seconds says of two snapshots. pause(clock) runs while the closing one is read."""
        clock, tables = {"time": 1000.0, "monotonic": 5.0}, [before, after]

        def snapshot(root):
            if len(tables) == 1:
                pause(clock)
            return tables.pop(0)

        def sleep(seconds):
            for name in clock:
                clock[name] += seconds
        self.health.IDLE_SECONDS = 10
        fake = mock.Mock(time=lambda: clock["time"], monotonic=lambda: clock["monotonic"], sleep=sleep)
        with mock.patch.object(self.health, "snapshot", snapshot), mock.patch.object(self.health, "time", fake), \
                redirect_stdout(io.StringIO()):
            return self.health.measure(100, 1)[0]

    def test_a_process_that_left_the_tree_and_ended_there_does_not_hide_the_others(self):
        # 101 ends, so its child 102 leaves the tree, and ends too: init has reaped the 50 seconds it once used.
        before = {100: proc(1, 0), 101: proc(100, 1), 102: proc(101, 50), 103: proc(100, 5)}
        after = {1: proc(0, 0, reaped=50), 100: proc(1, 0, reaped=1), 103: proc(100, 15)}
        self.assertAlmostEqual(1.0, self.measured(before, after))

    def test_a_pause_or_a_new_time_of_day_is_not_taken_for_rest(self):
        def pause(clock):
            clock["time"] += 7
            clock["monotonic"] += 7

        def set_forward(clock):
            clock["time"] += 11
        for change in (pause, set_forward):
            with self.subTest(change.__name__):
                self.assertAlmostEqual(0.8, self.measured({100: proc(1, 0)}, {100: proc(1, 8)}, change))

    def test_a_process_that_left_the_tree_takes_none_of_its_past_away(self):
        before = {100: proc(1, 0), 101: proc(100, 5), 102: proc(100, 50)}
        after = {100: proc(1, 0), 101: proc(100, 6), 102: proc(1, 51)}
        self.assertAlmostEqual(1.0, self.health.tree_cores(100, before, after, 1.0))

    def test_work_in_short_children_that_end_within_the_window_counts(self):
        # Each worker computes for 80 ms and is reaped at once, so no snapshot ever holds it.
        worker = "import time\nend = time.time() + 0.08\nwhile time.time() < end: pass"
        code, out = self.idle(self.start("import subprocess, sys\nwhile True: subprocess.run([sys.executable, '-c', %r])" % worker))
        self.assertEqual(1, code, out)
        self.assertNotIn("(measurement 1): nothing", out)

    def test_the_time_the_system_spends_for_a_process_or_its_children_counts(self):
        with mock.patch.object(self.health.os, "listdir", lambda path: ["7"]), \
                mock.patch.object(self.health, "open", lambda *_, **__: io.StringIO("7 (a) S 1 " + "0 " * 9 + "100 20 3 4000 " + "0 " * 30), create=True):
            read = self.health.processes()[7]
        self.assertEqual((120 / self.health._TICKS, 4003 / self.health._TICKS), (read["cpu"], read["reaped"]))
        copying = FOUR + "zero, null = os.open('/dev/zero', os.O_RDONLY), os.open('/dev/null', os.O_WRONLY)\nwhile True: os.write(null, os.read(zero, 1 << 22))"
        code, out = self.idle(self.start(copying))
        self.assertEqual(1, code, out)

    def test_the_command_ends_as_the_check_does(self):
        for code, expected in ((FOUR + SPIN, 1), (REST, 0)):
            with self.subTest(code):
                run = subprocess.run([sys.executable, str(SCRIPT), "idle", str(self.start(code))], capture_output=True, text=True,
                                     env={**os.environ, "EDT_IDLE_SECONDS": "0.3"}, timeout=60)
                self.assertEqual((expected, ""), (run.returncode, run.stderr), run.stdout)
                self.assertEqual(expected, run.stdout.count("::error title=EDT does not come to rest::"))

    def test_a_process_that_loaded_the_library_of_a_jvm_is_one(self):
        with tempfile.TemporaryDirectory() as folder:
            library = Path(folder, "libjvm.so")
            library.write_bytes(b"\0" * 4096)
            code = "import mmap, sys, time\nlibrary = open(%r, 'rb')\nheld = mmap.mmap(library.fileno(), 0, access=mmap.ACCESS_READ)\nprint(flush=True)\ntime.sleep(600)"
            child = subprocess.Popen([sys.executable, "-c", code % str(library)], stdout=subprocess.PIPE)
            self.addCleanup(lambda: (child.kill(), child.wait(), child.stdout.close()))
            child.stdout.readline()
            self.assertTrue(self.health.is_jvm(child.pid))
        self.assertFalse(self.health.is_jvm(os.getpid()))
        gone = subprocess.Popen(["true"])
        gone.wait()
        self.assertFalse(self.health.is_jvm(gone.pid))

    def test_the_busiest_threads_of_a_jvm_are_shown_whatever_its_process_is_called(self):
        # The native Eclipse launcher hosts the JVM in a process called eclipse; here a Python process stands for it.
        pid = self.start(SPIN)
        jvm = next(child for child in self.health.below(pid, self.health.processes()) if child != pid)
        dumps = [mock.Mock(stdout=DUMP % ("100.00ms", "1000.00ms", "5.00ms")), mock.Mock(stdout=DUMP % ("101.00ms", "3000.00ms", "5.00ms"))]
        with mock.patch.object(self.health, "is_jvm", lambda p: p == jvm), \
                mock.patch.object(self.health.subprocess, "run", side_effect=dumps) as run, \
                mock.patch.dict(os.environ, {"JAVA_HOME": "/jdk"}):
            code, out = self.idle(pid)
        self.assertEqual(1, code)
        self.assertEqual([mock.call(["/jdk/bin/jcmd", str(jvm), "Thread.print"], capture_output=True, text=True, errors="replace", timeout=60)] * 2,
                         run.call_args_list)
        self.assertRegex(out, r"the busiest threads of python[\d.]*\[%d\]:\n  \d\.\d\d cores: Worker \"x\" 1" % jvm)

    def test_an_edt_that_does_not_run_is_no_failure(self):
        gone = subprocess.Popen(["true"])
        gone.wait()
        self.assertEqual(0, self.idle(gone.pid)[0])
        for command in ("idle", "trace"):
            run = subprocess.run([sys.executable, str(SCRIPT), command, "", "unused"], capture_output=True, text=True)
            self.assertEqual((0, ""), (run.returncode, run.stderr))

    def test_a_command_that_names_no_check_or_no_process_says_so(self):
        for args, code in (([], 1), (["idle"], 1), (["walk", "1"], 1), (["idle", ""], 0)):
            with self.subTest(args):
                run = subprocess.run([sys.executable, str(SCRIPT), *args], capture_output=True, text=True)
                said = (self.health.__doc__ + "\n", "") if code else ("", "[edt] nothing to measure: EDT was not started\n")
                self.assertEqual((code, *said), (run.returncode, run.stderr, run.stdout))

    def test_the_trace_shows_the_shares_of_the_processor_time(self):
        stats = ["cpu 1 1 1 1 1 1 1 1 0 0\n"] + ["cpu 21 41 11 81 21 7 5 21 0 0\n"] * 2
        with tempfile.TemporaryDirectory() as folder, \
                mock.patch.object(self.health, "open", lambda path, *args, **more: io.StringIO(stats.pop(0)) if path == "/proc/stat" else open(path, *args, **more), create=True), \
                mock.patch.object(self.health, "processes", side_effect=[{100: proc(1, 0)}] * 2 + [{}]), \
                mock.patch.object(self.health.time, "sleep"):
            self.health.trace(100, folder + "/load.log")
            lines = Path(folder, "load.log").read_text(encoding="utf-8").splitlines()
        self.assertEqual(["user 30%, system 10%, idle 50%, steal 10%", "user 0%, system 0%, idle 0%, steal 0%"], [line.split(" | ")[2] for line in lines])

    def test_the_trace_names_the_busiest_process_and_ends_with_edt(self):
        self.health.TRACE_SECONDS = 0.5
        pid = self.start(SPIN)
        spinner = next(child for child in self.health.below(pid, self.health.processes()) if child != pid)
        with tempfile.TemporaryDirectory() as folder:
            log = Path(folder, "load.log")

            def sleep(seconds, real=time.sleep):
                real(seconds)
                if log.exists() and log.read_text(encoding="utf-8").count("\n") == 2:
                    for child in reversed(self.health.below(pid, self.health.processes())):
                        os.kill(child, 9)
                    os.waitpid(pid, 0)

            with mock.patch.object(self.health.time, "sleep", sleep):
                self.health.trace(pid, str(log))
            lines = log.read_text(encoding="utf-8").splitlines()
        self.assertEqual(3, len(lines))
        self.assertRegex(lines[0], r"^\d\d:\d\d:\d\d \| load [\d. ]+ \| user \d+%, system \d+%, idle \d+%, steal \d+% \| ")
        self.assertRegex(lines[0], r"\[%d\] [\d.]+ cores" % spinner, "the process that keeps computing is named")

    def test_the_trace_ends_when_edt_exits_though_nobody_reaped_it(self):
        self.health.TRACE_SECONDS = 0.2
        root = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(0.5)"])
        self.addCleanup(root.wait)
        with tempfile.TemporaryDirectory() as folder:
            sampler = threading.Thread(target=self.health.trace, args=(root.pid, str(Path(folder, "load.log"))), daemon=True)
            sampler.start()
            sampler.join(5)
            self.assertFalse(sampler.is_alive(), "the trace stopped with EDT")
        state = Path("/proc/%d/stat" % root.pid).read_text().rsplit(")", 1)[1].split()[0]
        self.assertEqual("Z", state, "EDT had exited and was not reaped yet")

    def test_the_threads_that_used_the_most_are_shown_with_their_stacks(self):
        dumps = [DUMP % ("100.00ms", "1000.00ms", "5.00ms"), DUMP % ("101.00ms", "3000.00ms", "505.00ms")]
        with mock.patch.object(self.health.subprocess, "run",
                               side_effect=[mock.Mock(stdout=dump) for dump in dumps]) as run, \
                mock.patch.dict(os.environ, {"JAVA_HOME": ""}):
            before, after = self.health.thread_dump(7), self.health.thread_dump(7)
        self.assertEqual([mock.call(["jcmd", "7", "Thread.print"], capture_output=True, text=True, errors="replace", timeout=60)] * 2,
                         run.call_args_list)
        self.assertEqual(["  1.00 cores: Worker \"x\" 1", "    java.lang.Thread.State: RUNNABLE",
                          "    at com.example.Render.loop(Render.java:7)", "  0.25 cores: GC Thread#0"],
                         self.health.busy_threads(before, after, 2))

    def test_a_worker_that_got_another_name_is_the_same_thread(self):
        dump = '"Worker-1: %s" #2 [11] prio=5 os_prio=0 cpu=%sms elapsed=90.00s tid=0x02 nid=11 runnable  [0x02]\n   java.lang.Thread.State: RUNNABLE\n'
        with mock.patch.object(self.health.subprocess, "run", side_effect=[mock.Mock(stdout=dump % one) for one in (("Building", 90000), ("Indexing", 92000))]):
            before, after = self.health.thread_dump(7), self.health.thread_dump(7)
        self.assertEqual(["  1.00 cores: Worker-1: Indexing", "    java.lang.Thread.State: RUNNABLE"], self.health.busy_threads(before, after, 2))

    def test_a_jvm_that_gives_no_dump_has_no_threads_to_show(self):
        for error in (FileNotFoundError("jcmd"), subprocess.TimeoutExpired("jcmd", 60)):
            with self.subTest(error), mock.patch.object(self.health.subprocess, "run", side_effect=error), redirect_stdout(io.StringIO()) as out:
                self.assertEqual({}, self.health.thread_dump(7))
                self.assertRegex(out.getvalue(), r"^\[edt\] no thread dump of 7: .*jcmd")
        self.assertEqual(["  1 threads ended meanwhile; what they used is not counted"], self.health.busy_threads({"0x01": {"cpu": 1}}, {}, 2))

    def test_a_dump_that_is_no_utf_8_is_read(self):
        with tempfile.TemporaryDirectory() as home:
            jcmd = Path(home, "bin", "jcmd")
            jcmd.parent.mkdir()
            jcmd.write_bytes(b"#!/bin/sh\nprintf '\"Worker \\377\" #2 prio=5 cpu=5.00ms elapsed=90.00s tid=0x02 nid=11 runnable\\n'\n")
            jcmd.chmod(0o755)
            with mock.patch.dict(os.environ, {"JAVA_HOME": home, "LC_ALL": "C.UTF-8"}):
                self.assertEqual(["Worker \ufffd"], [thread["name"] for thread in self.health.thread_dump(7).values()])


class WorkflowTest(unittest.TestCase):
    """The steps of the e2e job that run the checks."""

    def setUp(self):
        self.text = (ROOT / ".github/workflows/e2e-tests.yml").read_text(encoding="utf-8").replace("\r\n", "\n")

    def at(self, text):
        self.assertEqual(1, self.text.count(text), text)
        return self.text.index(text)

    def step(self, name):
        start = self.at("      - name: %s\n" % name)
        return re.match(r"      - .*\n(?:        .*\n|\s*\n)*", self.text[start:])[0].rstrip() + "\n"

    def trace(self):
        return next(line.strip() for line in self.text.splitlines() if "edt_health.py trace" in line)

    def test_edt_is_checked_after_the_tests_and_before_it_is_stopped(self):
        self.assertEqual("      - name: EDT is idle after the tests\n        if: ${{ !cancelled() }}\n"
                         "        run: python3 .github/scripts/edt_health.py idle \"${edt_pid:-}\"\n", self.step("EDT is idle after the tests"))
        order = [self.at("edt_health.py trace "), self.text.rindex("tests/e2e/run_all.py "), self.at("- name: EDT is idle after the tests\n"), self.at("- name: Stop EDT\n")]
        self.assertEqual(sorted(order), order)
        self.assertNotRegex(self.text[order[0]:order[-1]], r"(?m)^  \w", "all in one job")

    def test_the_load_is_traced_from_the_start_of_edt_and_uploaded(self):
        started = re.search(r' > "\$LOG" 2>&1 &\n +edt_pid=\$!\n +echo "edt_pid=\$(?:edt_pid|!)" >> "\$GITHUB_ENV"\n', self.text)
        self.assertLess(started.end(), self.text.index(self.trace()), "$! is EDT's as long as nothing else is started")
        self.assertIn("            ${{ runner.temp }}/edt-load.log\n", self.step("Upload EDT log"))

    @unittest.skipUnless(sys.platform == "linux", "the checks read /proc")
    def test_the_trace_runs_beside_the_launch_step(self):
        edt = subprocess.Popen(["sleep", "600"])
        self.addCleanup(lambda: (edt.kill(), edt.wait()))
        with tempfile.TemporaryDirectory() as folder:
            script = "edt_pid=%d\n%s\necho $!" % (edt.pid, self.trace())
            step = subprocess.run(["bash", "-e", "-c", script], cwd=ROOT, env={**os.environ, "RUNNER_TEMP": folder}, stdout=subprocess.PIPE,
                                  stderr=subprocess.STDOUT, text=True, timeout=10)  # until nobody holds its output, as the runner waits
            self.addCleanup(os.kill, int(step.stdout), 9)
            command = Path("/proc", step.stdout.strip(), "cmdline")
            end = time.monotonic() + 10
            while not Path(folder, "edt-load.log").exists():
                self.assertLess(time.monotonic(), end, "nothing is traced")
                time.sleep(0.05)
            self.assertEqual(["trace", str(edt.pid), folder + "/edt-load.log"], command.read_text().split("\0")[-4:-1])

    def test_a_change_of_the_checks_starts_every_run_of_the_job(self):
        workflows = ROOT / ".github/workflows"
        for path in sorted(workflows.glob("*.yml")):
            text = path.read_text(encoding="utf-8")
            if "uses: ./.github/workflows/e2e-tests.yml" in text and "\n    paths:" in text:
                with self.subTest(path.name):
                    self.assertIn('      - ".github/scripts/edt_health.py"\n', text.replace("\r\n", "\n"))


if __name__ == "__main__":
    unittest.main()
