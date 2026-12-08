"""
e2e tests for get_bm_activity (kind: read).

WHAT THE TOOL DOES
------------------
get_bm_activity reads the BM platform's operation gate without taking any lock (private
counters by reflection plus two thread dumps sampleMs apart) and says whether EDT is
idle, busy, waiting, likelyStuck, deadlocked (a proven cycle only) or unknown. The gate
is workspace-global. It is admitted on the control slots, so it answers even when every
execution slot is held. It is read-only: no BM transaction, no UI call.

RESPONSE SHAPE
--------------
JSON tool; payload in r.structured:
  success: {"success": true, "verdict", "verdictReason", "advice", "gate": {...},
            "transactions": [...], "waitingServiceOperations": [...],
            "blockedOnGate": [...], "uiThread"?, "startingProjects": [...],
            "sampleMs"}
  error:   {"success": false, "error": "..."}

CI STRATEGY
-----------
Nothing here makes the gate busy on purpose (one MCP client, no async clean), so the
workspace is idle or has a short background transaction: the verdict is retried until
it is idle or busy. It must never be deadlocked, likelyStuck or unknown on a healthy
EDT. The busy and stuck paths are unit-tested and checked by hand on the stand.
"""

import time

from harness import (
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    e2e_test,
)

_HEALTHY = ("idle", "busy")
_ALL_VERDICTS = ("idle", "busy", "waiting", "likelyStuck", "deadlocked", "unknown")
# One call, sampleMs=200 included, must come back far inside this; a hang is the failure.
_RESPONSE_BOUND_S = 30


def _healthy_snapshot(arguments, attempts=5):
    """Calls the tool until the verdict is idle or busy; returns the payload (and fails on a bad verdict)."""
    last = None
    for _ in range(attempts):
        r = call("get_bm_activity", arguments)
        assert_ok(r, "get_bm_activity")
        s = r.structured or {}
        if not s.get("success"):
            raise AssertionError("expected success envelope, got: %r" % (s,))
        verdict = s.get("verdict")
        if verdict in ("deadlocked", "likelyStuck", "unknown"):
            raise AssertionError("a healthy idle workspace must not read as %r: %r" % (verdict, s))
        if verdict in _HEALTHY:
            return s
        last = s
        time.sleep(1.0)
    raise AssertionError("the verdict never settled to idle or busy in %d tries: %r" % (attempts, last))


@e2e_test(tool="get_bm_activity", kind="read")
def test_bm_activity_idle_workspace():
    """On a quiet workspace the verdict is idle or busy and the envelope carries the diagnostic fields."""
    s = _healthy_snapshot({"sampleMs": 200})
    for key in ("verdict", "verdictReason", "advice", "gate", "transactions", "waitingServiceOperations",
                "blockedOnGate", "startingProjects", "sampleMs"):
        if key not in s:
            raise AssertionError("structuredContent missing %r: %r" % (key, s))
    if s["verdict"] not in _ALL_VERDICTS:
        raise AssertionError("verdict outside the documented set: %r" % (s["verdict"],))
    if not s["verdictReason"] or not s["advice"]:
        raise AssertionError("verdictReason and advice must not be empty: %r" % (s,))
    if s["sampleMs"] != 200:
        raise AssertionError("sampleMs must echo the sample length used: %r" % (s["sampleMs"],))
    gate = s["gate"]
    for counter in ("activeTransactions", "waitingServiceOperations"):
        value = gate.get(counter)
        if not isinstance(value, int) or value < 0:
            raise AssertionError("gate.%s must be a non-negative integer: %r" % (counter, gate))
    for key in ("transactions", "waitingServiceOperations", "blockedOnGate", "startingProjects"):
        if not isinstance(s[key], list):
            raise AssertionError("%s must be a list: %r" % (key, s[key]))
    if s["verdict"] == "idle" and (s["transactions"] or s["waitingServiceOperations"]):
        raise AssertionError("an idle verdict with transactions or waiters listed: %r" % (s,))
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_bm_activity", kind="read")
def test_bm_activity_responds_within_bound_with_defaults():
    """The default call (1000 ms sample, 12 frames) answers inside the bound and honours maxFrames."""
    started = time.time()
    s = _healthy_snapshot({"maxFrames": 1})
    elapsed = time.time() - started
    if elapsed > _RESPONSE_BOUND_S:
        raise AssertionError("get_bm_activity took %.1fs, bound is %ds" % (elapsed, _RESPONSE_BOUND_S))
    if s["sampleMs"] != 1000:
        raise AssertionError("the default sample is 1000 ms: %r" % (s["sampleMs"],))
    for entry in s["transactions"]:
        frames = (entry.get("thread") or {}).get("topFrames") or []
        if len(frames) > 1:
            raise AssertionError("maxFrames=1 must cap topFrames: %r" % (entry,))
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_bm_activity", kind="read")
def test_bm_activity_zero_sample_skips_the_progress_check():
    """sampleMs=0 is valid: no second thread dump, an answer at once, the verdict stays defined."""
    r = call("get_bm_activity", {"sampleMs": 0})
    assert_ok(r, "sampleMs=0")
    s = r.structured or {}
    if s.get("verdict") not in _ALL_VERDICTS or s.get("sampleMs") != 0:
        raise AssertionError("sampleMs=0 must be accepted and echoed: %r" % (s,))
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_bm_activity", kind="read")
def test_bm_activity_param_bounds_are_refused():
    """sampleMs and maxFrames outside their ranges are refused naming the parameter and its range."""
    cases = (
        ({"sampleMs": -1}, "sampleMs"),
        ({"sampleMs": 2001}, "sampleMs"),
        ({"sampleMs": 60000}, "sampleMs"),
        ({"maxFrames": 0}, "maxFrames"),
        ({"maxFrames": 1000}, "maxFrames"),
    )
    for arguments, name in cases:
        r = call("get_bm_activity", arguments)
        err = assert_error(r, "out-of-range %r" % (arguments,))
        assert_error_quality(err, names=[name], ctx="out-of-range %r" % (arguments,))
    assert_no_diff("a refused read must not touch the project on disk")
