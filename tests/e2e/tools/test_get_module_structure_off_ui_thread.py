"""BSL reads off EDT's UI thread while another session parses a large module (#1225).

Before #1225 get_module_structure, read_method_source and the other BSL read tools ran inside
Display.syncExec in a windowed EDT, so one heavy parse queued every other MCP call behind it and
froze the IDE: a short get_module_structure took 0.26 s alone and 3.69 s (p50) while another
session parsed a 10 MB module. They now run on the calling thread, inside the same BM reads.
"""

import statistics
import threading
import time
import uuid
from contextlib import contextmanager

from harness import (
    module_address,
    module_file,
    PROJECT,
    assert_contains,
    assert_ok,
    call,
    close_raw_session,
    e2e_test,
    follow_pending,
    has_result,
    open_raw_session,
    poll_disk_contains,
    quietly,
    raw_tool_call,
    reset_model,
    running_calls,
    settle_or_fail,
    wait_until,
)


_BIG = "E2E1225BigModule"
_BIG_PATH = module_file("CommonModules/%s/Module.bsl" % _BIG, "CommonModule." + _BIG, "Module")
# Few procedures with long bodies: parsing them is heavy while EDT's derived data stays small (a module of
# 100k+ short procedures kept the project building for over 30 minutes). write_module_source takes at most
# 500,000 characters per call, so the ~3.4 MB module is written in _PARTS parts.
_PARTS = 8
_PROCEDURES_PER_PART = 5
_LINES_PER_PROCEDURE = 4000
# One parse of the seeded module must take at least this long, or the overlap below proves nothing.
_MIN_BIG_PARSE_SECONDS = 0.8
# Session B keeps this many parses in flight, so before #1225 a short read always queued behind one.
_PARSERS = 2
_SHORT_PATH = module_file("CommonModules/Calc/Module.bsl", "CommonModule.Calc", "Module")
_SHORT_METHOD = "Add"
_PROBES = 10
# A floor under 2x the solo time: sub-second timings on a loaded stand are noisy.
_SHORT_FLOOR_SECONDS = 0.5
_UI_ANSWER_SECONDS = 1.0


def _seed(tool, arguments, what):
    """One seed write, followed to its outcome: a write that outlives the inline wait goes on as a job."""
    result = follow_pending(call(tool, {"projectName": PROJECT, **arguments}), what, writes=True)
    assert_ok(result, what)


def _procedure(number):
    statements = "".join("    X%d = X%d + %d;\n" % (i % 50, (i + 1) % 50, i)
                         for i in range(_LINES_PER_PROCEDURE))
    return "Procedure P%04d() Export\n%sEndProcedure\n\n" % (number, statements)


def _part(index):
    first = index * _PROCEDURES_PER_PART
    return "".join(_procedure(n) for n in range(first, first + _PROCEDURES_PER_PART))


@contextmanager
def _seed_big_module():
    """A disposable common module of a few MB, restored by the harness afterwards."""
    try:
        _seed("create_metadata", {"fqn": "CommonModule." + _BIG, "commonModuleKind": "Server"},
              "create the disposable large module")
        settle_or_fail("write the disposable large module")
        for index in range(_PARTS):
            _seed("write_module_source", {**module_address(_BIG_PATH), "source": _part(index),
                                          "mode": "create" if index == 0 else "append"},
                  "seed part %d of the large module" % index)
        last = "P%04d" % (_PARTS * _PROCEDURES_PER_PART - 1)
        poll_disk_contains("src/" + _BIG_PATH, last, timeout=120,
                           ctx="the large module must be exported before it is parsed")
        settle_or_fail("build the large-module fixture")
        yield
    finally:
        reset_model()


def _short_reads():
    """One short get_module_structure and one short read_method_source; their total seconds."""
    started = time.monotonic()
    structure = call("get_module_structure", {"projectName": PROJECT, **module_address(_SHORT_PATH)})
    method = call("read_method_source", {"projectName": PROJECT, **module_address(_SHORT_PATH),
                                         "methodName": _SHORT_METHOD})
    seconds = time.monotonic() - started
    assert_ok(structure, "short get_module_structure")
    assert_contains(structure.text, "## Module Structure: CommonModule.Calc Module", "short get_module_structure header")
    assert_contains(structure.text, "### Methods", "short get_module_structure methods table")
    for name in (_SHORT_METHOD, "Test"):
        assert_contains(structure.text, name, "short get_module_structure must list %s" % name)
    assert_ok(method, "short read_method_source")
    assert_contains(method.text, "method: " + _SHORT_METHOD, "short read_method_source front matter")
    assert_contains(method.text, "Функция Add(A, B) Экспорт",
                    "short read_method_source signature")
    assert_contains(method.text, "Возврат A + B;", "short read_method_source body")
    return seconds


def _ui_probe():
    """edt_dialog list runs on EDT's UI thread; its seconds."""
    started = time.monotonic()
    listed = call("edt_dialog", {"action": "list"})
    seconds = time.monotonic() - started
    assert_ok(listed, "EDT's UI thread must answer")
    assert isinstance(listed.structured, dict) and isinstance(listed.structured.get("dialogs"), list), (
        "edt_dialog list must answer its dialogs list: %r" % (listed.structured,))
    return seconds


def _large_parses():
    """The large parses the server is running now, each by its start time. The short reads of this test run on its own
    thread and have answered by then, so every get_module_structure listed is session B's."""
    return {entry.get("startedAtMs") for entry in running_calls("get_module_structure", PROJECT)}


@contextmanager
def _parsing_in_another_session():
    """Session B parses the large module in _PARSERS loops; entered once the server runs such a parse."""
    stop = threading.Event()
    failures = []
    sessions = []
    workers = []

    def parse_loop(session):
        while not stop.is_set():
            try:
                answer = raw_tool_call("e2e-1225-big-" + uuid.uuid4().hex, "get_module_structure",
                                       {"projectName": PROJECT, **module_address(_BIG_PATH)}, session=session)
            except Exception as e:  # noqa: BLE001 - reported by the test thread
                failures.append(repr(e))
                return
            if answer.status != 200 or not has_result(answer):
                failures.append("%s %r" % (answer.status, answer.text[:300]))
                return

    try:
        for n in range(_PARSERS):
            session = open_raw_session("e2e-1225-parser-%d" % n, opened=sessions)
            worker = threading.Thread(target=parse_loop, args=(session,), name="e2e-1225-parser-%d" % n,
                                      daemon=True)
            worker.start()
            workers.append(worker)
        wait_until("a large parse of session B to run on the server", lambda: failures or _large_parses(), 60)
        assert not failures, "the large-module parse of session B failed: %s" % failures
        yield
    finally:
        stop.set()
        for worker in workers:
            worker.join(300)
        for opened in sessions:
            quietly(lambda opened=opened: close_raw_session(opened))
    assert not failures, "the large-module parse of session B failed: %s" % failures


def _overlapped(probe, limit, count, seconds):
    """The seconds of the probes a large parse ran beside: one the server listed before the probe and still lists after
    it. A probe over the limit counts without the second look: it may have waited for that parse to end, which is
    the very defect this test looks for."""
    taken = []
    deadline = time.monotonic() + seconds
    while len(taken) < count and time.monotonic() < deadline:
        before = _large_parses()
        if not before:
            time.sleep(0.05)
            continue
        spent = probe()
        if spent > limit or before & _large_parses():
            taken.append(spent)
    return taken


@e2e_test(tool="get_module_structure", kind="write-metadata")
def test_short_reads_and_the_ui_thread_answer_while_another_session_parses_a_large_module():
    with _seed_big_module():
        started = time.monotonic()
        assert_ok(call("get_module_structure", {"projectName": PROJECT, **module_address(_BIG_PATH)}),
                  "parse the large module alone")
        big = time.monotonic() - started
        assert big >= _MIN_BIG_PARSE_SECONDS, (
            "one parse of the seeded module took %.2fs, below %.1fs: the overlap would prove nothing - "
            "raise _LINES_PER_PROCEDURE" % (big, _MIN_BIG_PARSE_SECONDS))
        _short_reads()  # warm-up: the first read of a module also loads EDT's caches
        solo = statistics.median(_short_reads() for _ in range(_PROBES))
        limit = max(2.0 * solo, _SHORT_FLOOR_SECONDS)
        with _parsing_in_another_session():
            reads = _overlapped(_short_reads, limit, _PROBES, 120)
            ui = _overlapped(_ui_probe, _UI_ANSWER_SECONDS, _PROBES, 60)
        assert len(reads) >= 3 and len(ui) >= 3, (
            "only %d short reads and %d UI probes ran wholly beside a parse of session B"
            % (len(reads), len(ui)))
        concurrent = statistics.median(reads)
        assert concurrent <= limit, (
            "short reads took %.2fs (median of %d) while session B parsed the large module (one parse "
            "%.2fs), over the limit %.2fs (solo median %.2fs): they still wait for the other session"
            % (concurrent, len(reads), big, limit, solo))
        ui_median = statistics.median(ui)
        assert ui_median < _UI_ANSWER_SECONDS, (
            "edt_dialog list took %.2fs (median of %d) while session B parsed the large module: "
            "the parses still hold EDT's UI thread" % (ui_median, len(ui)))
