#!/usr/bin/env python3
"""Runs EDT so that Stop EDT ends all it started and nothing else (#1679).

    edt_scope.py run DIR COMMAND...   run COMMAND (xvfb-run ... eclipse ...) and stay until it and all it started end;
                                      when COMMAND ends by itself, stop what it left and exit with its code
    edt_scope.py stop DIR             ask the scope in DIR to stop EDT, wait and print what it reports

The scope is a child subreaper (prctl PR_SET_CHILD_SUBREAPER): when a process below it ends, the kernel hands that
process's children to the scope instead of to init, whatever session or environment they have. So all EDT starts stays
below the scope, and once waitpid says the scope has no child left, nothing EDT started runs: no listing of processes
is taken for proof. A process is signalled only through a pidfd, and only once a chain of held processes from the scope
down to it shows it below the scope, so a pid that another program got in the meantime is never signalled.

The stop step signals nobody. It leaves DIR/stop and waits for DIR/report, which the scope writes when the last process
has ended. It leaves DIR/stop before it looks for the scope, and the scope looks for DIR/stop after it has published
its pid and before it starts EDT, so a scope that starts late starts nothing. The stop step never fails the job.
"""
import ctypes
import math
import os
import select
import signal
import sys
import time

PR_SET_CHILD_SUBREAPER = 36
POLL_SECONDS = 0.1
STOP_SECONDS = 30.0
GRACE_SECONDS = 2.0  # what xvfb-run and the like have to clean up after EDT's JVM before they are asked to end themselves


def seconds_from(text, default=STOP_SECONDS):
    """How long EDT may take to stop, from EDT_STOP_SECONDS or DIR/stop: anything but a number of seconds is the default."""
    try:
        value = float(text)
    except (TypeError, ValueError):
        return default
    return value if math.isfinite(value) and value >= 0 else default


def processes():
    """{pid: (name, parent pid)} of every running process."""
    found = {}
    for name in os.listdir("/proc"):
        if name.isdigit():
            try:
                with open("/proc/%s/stat" % name, encoding="utf-8", errors="replace") as stat:
                    text = stat.read()
                fields = text.rsplit(")", 1)[1].split()
                # A process whose first thread has ended is a Z too, however many others go on.
                if fields[0] != "Z" or len(os.listdir("/proc/%s/task" % name)) > 1:
                    found[int(name)] = (text[text.index("(") + 1:text.rindex(")")], int(fields[1]))
            except (OSError, IndexError, ValueError):
                continue
    return found


def parent_of(pid):
    with open("/proc/%d/stat" % pid, encoding="utf-8", errors="replace") as stat:
        return int(stat.read().rsplit(")", 1)[1].split()[1])


def alive(handle):
    """Whether the process a pidfd holds has not been reaped: until it is, its pid is given to no other process."""
    try:
        signal.pidfd_send_signal(handle, 0)
        return True
    except OSError:
        return False


def ended(handle):
    """Whether the process a pidfd holds has ended, reaped or not."""
    poll = select.poll()
    poll.register(handle, select.POLLIN)
    return bool(poll.poll(0))


def held(table):
    """{pid: (name, pidfd)} of the processes of `table` proved to run below this one, from the top down.

    A process is taken when, with a pidfd of it open, its parent read from /proc is a process already taken, and
    afterwards neither of the two has been reaped: so the read was of that very process, and the parent pid it gave
    still belonged to the taken parent. A process below a subreaper stays below it, so what is taken stays below.
    The caller closes the pidfds."""
    me, taken, frontier = os.getpid(), {}, [os.getpid()]
    while frontier:
        parent = frontier.pop()
        for pid, (name, ppid) in table.items():
            if ppid != parent or pid in taken:
                continue
            try:
                handle = os.pidfd_open(pid)
            except OSError:
                continue
            try:
                ok = parent_of(pid) == parent and alive(handle) and (parent == me or alive(taken[parent][1]))
            except (OSError, IndexError, ValueError):
                ok = False
            if ok:
                taken[pid] = (name, handle)
                frontier.append(pid)
            else:
                os.close(handle)
    return taken


def runs_below(pid):
    """Whether a process runs below this one now. What a process on the way up had started has another parent once it has
    ended, so the way starts again. One that is missing twice has not ended: this user may not see it."""
    me, at, missing = os.getpid(), pid, None
    while at > 1 and at != me:
        try:
            at = parent_of(at)
        except (OSError, IndexError, ValueError):
            if at in (pid, missing):
                return False
            at, missing = pid, at
    return at == me


def java_below(table):
    """Whether any process of `table` below this one is called java, held or not. A parent that ended while the table was
    read is not in it, so for a java the table does not lead to the parents are read anew."""
    below, frontier = set(), [os.getpid()]
    while frontier:
        parent = frontier.pop()
        for pid, (_, ppid) in table.items():
            if ppid == parent and pid not in below:
                below.add(pid)
                frontier.append(pid)
    return any(name == "java" and (pid in below or runs_below(pid)) for pid, (name, _) in table.items())


def to_term(table, tree, termed, who=None):
    """Whom this poll sends TERM: those of `who` that are not in `termed`.

    "jvm"    EDT's JVM, the topmost process called java. One that is not held yet, because its parent ended between the
             table and the read, is asked at the next poll
    "below"  what runs below it too
    "all"    everything
    None     nobody has been asked yet: "jvm", or "all" when no process below the scope is called java"""
    if who is None:
        who = "jvm" if java_below(table) else "all"
    under = set()  # the processes below a java: in `tree` a parent comes before its children
    for pid in tree:
        parent = table[pid][1]
        if parent in under or parent in tree and tree[parent][0] == "java":
            under.add(pid)
    return [pid for pid, (name, _) in tree.items() if pid not in termed
            and (who == "all" or who == "below" and pid in under or name == "java" and pid not in under)]


def signal_all(tree, pids, sig):
    """The pids of those the signal reached before they ended."""
    reached = []
    for pid in pids:
        try:
            if not ended(tree[pid][1]):
                signal.pidfd_send_signal(tree[pid][1], sig)
                reached.append(pid)
        except OSError:
            pass
    return reached


def write(folder, name, text):
    """Writes DIR/name whole or not at all."""
    path = os.path.join(folder, name)
    with open(path + ".part", "w", encoding="utf-8") as out:
        out.write(text)
    os.replace(path + ".part", path)


def run(folder, command):
    if ctypes.CDLL(None, use_errno=True).prctl(PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0) != 0:
        sys.exit("[edt] cannot keep what EDT starts below this process: prctl failed")
    asked = []
    for sig in (signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, lambda *_: asked.append(True))
    seconds = seconds_from(os.environ.get("EDT_STOP_SECONDS"))
    write(folder, "pid", "%d\n" % os.getpid())
    if os.path.exists(os.path.join(folder, "stop")):  # the stop step ran before this scope published its pid
        write(folder, "report", "[edt] nothing to stop: EDT was not started\n")
        return 0
    try:
        # Python ignores these two, and what a program ignores the programs it starts ignore as well.
        edt = os.posix_spawnp(command[0], command, os.environ, setsigdef=(signal.SIGPIPE, signal.SIGXFSZ))
    except OSError as error:
        write(folder, "report", "[edt] EDT could not be started: %s\n" % error)
        return 127
    # termed: {pid: pidfd} of those asked that have not been reaped. java_at: when a poll first saw no java, or when somebody
    # was last asked with no java left; infinite while a java runs. So the time to clean up after the JVM counts from the
    # poll that finds it gone: the last one that saw it may be long ago, when the scope got no processor in between.
    # code: what EDT exited with before anybody asked it to stop.
    stopping, polled, java_at, termed, killed, status, code = None, False, None, {}, {}, None, None
    while True:
        try:
            pid = -1
            while pid:
                pid, how = os.waitpid(-1, os.WNOHANG)
                if pid == edt:
                    status = how
        except ChildProcessError:
            break  # no child left, so nothing that EDT started runs
        if stopping is None and (asked or os.path.exists(os.path.join(folder, "stop"))):
            stopping, seconds = time.monotonic(), asked_seconds(folder, seconds)
        elif stopping is None and status is not None:  # told now: later another process may have EDT's pid
            stopping, code = time.monotonic(), exit_code(status)
        if stopping is not None:
            table, now = processes(), time.monotonic()
            tree = held(table)
            for pid in [pid for pid, handle in termed.items() if not alive(handle)]:
                os.close(termed.pop(pid))  # another process may have this pid now
            try:
                if not polled or now - stopping < seconds:
                    # EDT's JVM first: it shuts EDT down, and xvfb-run then ends its display and cleans up after itself.
                    # What runs on well after the last java, or when most of the time is over, is asked once as well.
                    java, late, who = java_below(table), now - stopping >= seconds * 2 / 3, "jvm"
                    if java_at is None:
                        who = None
                    elif late and java:
                        who = "below"
                    elif not java and (late or now - java_at >= GRACE_SECONDS):
                        who = "all"
                    pids = to_term(table, tree, termed, who)
                    termed.update((pid, tree[pid][1]) for pid in signal_all(tree, pids, signal.SIGTERM))
                    java_at = math.inf if java else now if pids or java_at == math.inf else java_at
                    polled = True
                else:
                    for pid in signal_all(tree, list(tree), signal.SIGKILL):
                        killed.setdefault(pid, "%s[%d]" % (tree[pid][0], pid))
            finally:
                kept = set(termed.values())
                for _, handle in tree.values():
                    if handle not in kept:
                        os.close(handle)
        time.sleep(POLL_SECONDS)
    if stopping is None:
        code = exit_code(status)
    if code is not None:
        write(folder, "report", ("::warning::what EDT had started did not stop within %g seconds after EDT had exited; killed: %s\n"
                                 % (seconds, " ".join(killed.values())) if killed else "")
              + "[edt] nothing to stop: EDT has already exited\n")
        return code
    if killed:
        write(folder, "report", "::warning::EDT did not stop by itself within %g seconds; killed: %s\n"
              "[edt] stopped, nothing left running\n" % (seconds, " ".join(killed.values())))
    else:
        write(folder, "report", "[edt] stopped, nothing left running\n")
    return 0


def exit_code(status):
    """The code a shell tells for a wait status."""
    return 128 + os.WTERMSIG(status) if os.WIFSIGNALED(status) else os.WEXITSTATUS(status)


def asked_seconds(folder, default):
    """How long the stop step lets EDT stop by itself: it writes that into DIR/stop."""
    try:
        with open(os.path.join(folder, "stop"), encoding="utf-8") as request:
            return seconds_from(request.read(), default)
    except OSError:
        return default


def scope_runs(folder):
    """Whether the scope that wrote DIR/pid still runs: its command line names DIR, which is made fresh for one EDT."""
    try:
        with open(os.path.join(folder, "pid"), encoding="utf-8") as pid_file:
            pid = int(pid_file.read())
        with open("/proc/%d/cmdline" % pid, "rb") as cmdline:
            return os.fsencode(folder) in cmdline.read().split(b"\0")
    except (OSError, ValueError):
        return False


def stop(folder):
    """Never fails the job: what it cannot do it says in a warning."""
    try:
        return stopping(folder)
    except OSError as error:
        print("::warning::EDT could not be stopped: %s; what EDT started may still run" % (error.strerror or type(error).__name__))
        return 0


def stopping(folder):
    if not folder or not os.path.isdir(folder):
        print("[edt] nothing to stop: EDT was not started")
        return 0
    report = os.path.join(folder, "report")
    if not os.path.exists(report):
        seconds = seconds_from(os.environ.get("EDT_STOP_SECONDS"))
        write(folder, "stop", "%g\n" % seconds)
        if not os.path.exists(os.path.join(folder, "pid")):
            print("[edt] nothing to stop: EDT was not started")
            return 0
        print("[edt] stopping EDT", flush=True)
        end = time.monotonic() + seconds + 15
        while not os.path.exists(report):
            if not scope_runs(folder) and not os.path.exists(report):  # it writes the report and ends
                print("::warning::the process that ran EDT is gone without a report; what EDT started may still run")
                return 0
            if time.monotonic() > end:
                print("::warning::EDT is still being stopped after the wait; what EDT started may still run")
                return 0
            time.sleep(POLL_SECONDS)
    with open(report, encoding="utf-8") as text:
        print(text.read(), end="")
    return 0


def main(args):
    if len(args) >= 3 and args[0] == "run":
        return run(args[1], args[2:])
    if len(args) in (1, 2) and args[0] == "stop":
        return stop(args[1] if len(args) == 2 else "")
    sys.exit(__doc__)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
