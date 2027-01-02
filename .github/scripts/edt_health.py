#!/usr/bin/env python3
"""Checks that show whether EDT itself is healthy on a CI runner (#1675): the e2e suite only sees what tools answer.

    edt_health.py trace PID FILE   append the load of the machine to FILE every 15 seconds until PID ends
    edt_health.py idle PID         fail when the EDT started as PID is still busy with nobody calling it

PID is what the step that starts EDT gets for `xvfb-run ... eclipse ... &`; the processes below it are measured.
"""
import os
import re
import subprocess
import sys
import time

TRACE_SECONDS = 15
# How long EDT is measured at once, and how often before it counts as busy: it may still finish a build.
IDLE_SECONDS = float(os.environ.get("EDT_IDLE_SECONDS", "10"))
IDLE_ATTEMPTS = 6
# Processor time a second, in cores. An idle EDT needs a few hundredths.
BUSY_CORES = 0.5
SHOWN = 5
STACK_LINES = 12

_TICKS = os.sysconf("SC_CLK_TCK")
_THREAD = re.compile(r'^"(?P<name>.*)" .*?\bcpu=(?P<cpu>[\d.]+)ms.*?\btid=(?P<tid>\S+)')


def processes():
    """Every process by pid: its parent, its name, its threads, when it started, the processor seconds it has used and
    those of the children it has reaped. A process that has exited and waits to be reaped is one too (`zombie`): the
    time it used is in no other process's yet."""
    found = {}
    # Children usually have higher pids than their parents. Read so, a child reaped meanwhile is counted twice at
    # worst, and snapshot() reads again; read the other way it could be counted nowhere.
    for pid in sorted(filter(str.isdigit, os.listdir("/proc")), key=int, reverse=True):
        try:
            with open("/proc/%s/stat" % pid, encoding="utf-8", errors="replace") as f:
                name, rest = f.read().split("(", 1)[1].rsplit(")", 1)
        except (OSError, IndexError):
            continue  # it ended meanwhile
        fields = rest.split()
        found[int(pid)] = {"parent": int(fields[1]), "name": name, "threads": int(fields[17]),
                           "start": int(fields[19]), "zombie": fields[0] == "Z",
                           "cpu": (int(fields[11]) + int(fields[12])) / _TICKS,
                           "reaped": (int(fields[13]) + int(fields[14])) / _TICKS}
    return found


def snapshot(root, tries=5):
    """processes(), read again until a second read shows that nothing in the tree of `root` was reaped while the first
    was read. A child reaped between the reads of two stat files moves its time from its own file into its parent's:
    read before the move in one and after it in the other, its time is counted twice or not at all. And a process that
    was read before its parent ended, and got another one, is in the tree of neither."""
    table = processes()
    for _ in range(tries):
        again = processes()
        tree = below(root, table)
        settled = all(same(pid, table, again) and table[pid]["reaped"] == again[pid]["reaped"] for pid in tree)
        orphans = any(process["parent"] and process["parent"] not in table for pid, process in table.items() if pid != root)
        if settled and not orphans:
            return table
        table = again
    return table


def below(root, all_processes):
    """The pids of `root` and of everything it started that is still attached to it."""
    tree = [root] if root in all_processes else []
    for pid in tree:
        tree.extend(child for child, process in all_processes.items() if process["parent"] == pid)
    return tree


def running(root, all_processes):
    return root in all_processes and not all_processes[root]["zombie"]


def same(pid, before, after):
    """Whether `pid` is the same process in both snapshots, and not another one that got its pid."""
    return pid in before and pid in after and before[pid]["start"] == after[pid]["start"]


def cores(before, after, seconds):
    """How many cores each process of `after` used itself since `before`. One that got the pid of another counts
    from its start."""
    return {pid: max(process["cpu"] - (before[pid]["cpu"] if same(pid, before, after) else 0), 0) / seconds
            for pid, process in after.items()}


def tree_cores(root, before, after, seconds):
    """How many cores the processes below `root` used since `before`, those that started and ended meanwhile too.

    Every processor second of the tree is at any moment in exactly one process of it: in its own time while it runs
    or waits to be reaped, then in the reaped time of the process that reaped it. So the tree's use is the difference
    of two sums over the tree, and no process has to be matched to another. A process that runs outside the tree by
    `after` has left it, and is in neither sum; what it used before it left is not counted. Nor is a child whose parent
    ignores SIGCHLD: the kernel adds its time to nobody's."""
    now = below(root, after)
    left = {pid for pid in after if pid not in set(now) and same(pid, before, after)}
    then = [pid for pid in below(root, before) if pid not in left]
    total = lambda pids, table: sum(table[pid]["cpu"] + table[pid]["reaped"] for pid in pids)  # noqa: E731
    return max(total(now, after) - total(then, before), 0) / seconds


def busiest(used, all_processes, floor=0.01):
    """The processes that used the most, as `name[pid] cores, threads`."""
    top = sorted((pid for pid in used if used[pid] >= floor), key=used.get, reverse=True)[:SHOWN]
    return ["%s[%d] %.2f cores, %d threads" % (all_processes[pid]["name"], pid, used[pid], all_processes[pid]["threads"])
            for pid in top]


def machine():
    """The processor time of the whole machine by kind."""
    with open("/proc/stat", encoding="ascii") as f:
        user, nice, system, idle, iowait, irq, softirq, steal = map(int, f.readline().split()[1:9])
    return {"user": user + nice, "system": system + irq + softirq, "idle": idle + iowait, "steal": steal}


def trace(root, path):
    """One line a sample: the time, the load average, the shares of processor time, the busiest processes."""
    now, load, all_processes = time.time(), machine(), processes()
    with open(path, "a", encoding="utf-8") as out:
        while running(root, all_processes):
            time.sleep(TRACE_SECONDS)
            was, before, earlier = now, load, all_processes
            now, load, all_processes = time.time(), machine(), processes()
            spent = {kind: load[kind] - before[kind] for kind in load}
            total = sum(spent.values()) or 1
            print(time.strftime("%H:%M:%S", time.gmtime(now)), "load " + " ".join("%.1f" % n for n in os.getloadavg()),
                  ", ".join("%s %d%%" % (kind, round(100 * ticks / total)) for kind, ticks in spent.items()),
                  "; ".join(busiest(cores(earlier, all_processes, now - was), all_processes)),
                  sep=" | ", file=out, flush=True)


def is_jvm(pid):
    """Whether a process runs a JVM, by the library it loaded: the native Eclipse launcher hosts one under its own name."""
    try:
        with open("/proc/%d/maps" % pid, encoding="utf-8", errors="replace") as maps:
            return any(line.rstrip().endswith("/libjvm.so") for line in maps)
    except OSError:
        return False


def thread_dump(pid):
    """The threads of a JVM by the header line of each: the processor seconds it has used and its stack."""
    jcmd = os.path.join(os.environ["JAVA_HOME"], "bin", "jcmd") if os.environ.get("JAVA_HOME") else "jcmd"
    try:
        dump = subprocess.run([jcmd, str(pid), "Thread.print"], capture_output=True, text=True, errors="replace", timeout=60).stdout
    except (OSError, subprocess.TimeoutExpired) as e:
        print("[edt] no thread dump of %d: %s" % (pid, e))
        return {}
    threads = {}
    for block in re.split(r"\n(?=\")", dump):
        header = _THREAD.match(block)
        if header:
            # Names repeat, and Eclipse renames a worker with every job it runs.
            threads[header["tid"]] = {"name": header["name"], "cpu": float(header["cpu"]) / 1000, "stack": block.splitlines()[1:]}
    return threads


def busy_threads(before, after, seconds):
    """The threads that used the most between two dumps, each with the top of its stack."""
    used = {key: (thread["cpu"] - before.get(key, {"cpu": 0})["cpu"]) / seconds for key, thread in after.items()}
    lines = []
    for key in sorted(used, key=used.get, reverse=True)[:SHOWN]:
        if used[key] >= 0.01:
            lines.append("  %.2f cores: %s" % (used[key], after[key]["name"]))
            lines += ["    " + line.strip() for line in after[key]["stack"][:STACK_LINES] if line.strip()]
    ended = len(before.keys() - after.keys())
    if ended:
        lines.append("  %d threads ended meanwhile; what they used is not counted" % ended)
    return lines


def measure(root, attempt, note=""):
    """(cores in use, cores by pid, the processes, seconds) of EDT's tree over IDLE_SECONDS; None when it does not run."""
    before = snapshot(root)
    # The time between the snapshots and not in them: a pause in one may make EDT look busier than it is, never idler.
    started = time.monotonic()
    time.sleep(IDLE_SECONDS)
    seconds = time.monotonic() - started
    after = snapshot(root)
    if not running(root, after):
        print("[edt] nothing to measure: EDT is not running")
        return None
    used = cores(before, {pid: after[pid] for pid in below(root, after)}, seconds)
    # A process that left the tree and ended there takes its whole past out of the sums; what the others used stays.
    total = max(tree_cores(root, before, after, seconds), sum(used.values()))
    shown = busiest(used, after)
    ended = total - sum(used.values())
    if ended >= 0.01:
        shown.append("processes that ended meanwhile %.2f cores" % ended)
    print("[edt] %.2f cores in use with no call running (measurement %d%s): %s"
          % (total, attempt, note, "; ".join(shown) or "nothing"), flush=True)
    return total, used, after, seconds


def idle(root):
    """0 as soon as EDT rests, 1 when it never does; then the threads that keep it busy are printed."""
    for attempt in range(1, IDLE_ATTEMPTS + 1):
        measured = measure(root, attempt)
        if measured is None or measured[0] <= BUSY_CORES:
            return 0
    # The last measurement may have caught the end of the work. One more, with the thread dumps around it, decides.
    _, used, after, _ = measured
    jvms = [pid for pid in sorted(used, key=used.get, reverse=True) if used[pid] > BUSY_CORES / 2 and is_jvm(pid)]
    dumps = {}
    for pid in jvms:  # each JVM is timed from its own dump: a slow dump of one says nothing of another
        dumps[pid] = (thread_dump(pid), time.monotonic())
    measured = measure(root, IDLE_ATTEMPTS + 1, ", to confirm")
    if measured is None or measured[0] <= BUSY_CORES:
        return 0
    for pid in jvms:
        first, taken = dumps[pid]
        second = thread_dump(pid)
        print("[edt] the busiest threads of %s[%d]:" % (after[pid]["name"], pid))
        print("\n".join(busy_threads(first, second, time.monotonic() - taken)), flush=True)
    print("::error title=EDT does not come to rest::%.2f cores in use %d seconds after the last call. "
          "The log of this step names the busiest processes and threads." % (measured[0], (IDLE_ATTEMPTS + 1) * IDLE_SECONDS))
    return 1


if __name__ == "__main__":
    if len(sys.argv) < 3 or sys.argv[1] not in ("trace", "idle"):
        sys.exit(__doc__)
    if not sys.argv[2].isdigit():
        print("[edt] nothing to measure: EDT was not started")
    elif sys.argv[1] == "trace":
        trace(int(sys.argv[2]), sys.argv[3])
    else:
        sys.exit(idle(int(sys.argv[2])))
