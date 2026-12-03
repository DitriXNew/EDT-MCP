"""Offline coverage of every_slot_held and its two checks against a fake server; no live server is contacted.

The fake keeps EXECUTION_SLOTS slots, starts its holders slowly - the way an EDT busy after earlier tests does - and
ends them only once a call that is not a holder has come in, so nothing it does depends on the holders' duration.
"""

import importlib.util
import os
import sys
import threading
import time
import types
import unittest
from unittest import mock


E2E_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# Longer than the 2 s that every_slot_held used to allow for getting its holders running.
SLOW_START_SECONDS = 2.5


class FakeServer:
    """Holders take a slot each and keep it until a call that is no holder came in; such a call ends them a moment
    later, and one beyond the slots then waits for a slot and runs a moment longer - unless the server is told
    not to queue it."""

    def __init__(self, harness, queues=True):
        self.harness = harness
        self.queues = queues
        self.slots = threading.Semaphore(harness.EXECUTION_SLOTS)
        self.running = []
        self.lock = threading.Lock()
        self.end = threading.Event()

    def raw_tool_call(self, request_id, tool, arguments, session=None, timeout=None, url=None):
        if tool != self.harness.SLOW_TOOL:
            self.end_holders()
            return self.result()
        if request_id.startswith("e2e-hold-"):
            self.slots.acquire()
            time.sleep(SLOW_START_SECONDS)
            with self.lock:
                self.running.append(request_id)
            self.end.wait(30)
            with self.lock:
                self.running.remove(request_id)
            self.slots.release()
            return self.result()
        if not self.queues:
            time.sleep(0.3)
            self.end_holders()
            return self.result()
        self.end_holders()
        self.slots.acquire()
        self.slots.release()
        time.sleep(0.3)
        return self.result()

    def end_holders(self):
        threading.Timer(0.3, self.end.set).start()

    def running_calls(self, tool, project_name=None, snapshot=None):
        with self.lock:
            return list(self.running) if tool == self.harness.SLOW_TOOL else []

    @staticmethod
    def result():
        return types.SimpleNamespace(status=200, text='{"result":{}}', body={"result": {}})


class SlotHoldOrderTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        sys.path.insert(0, E2E_DIR)
        try:
            import harness

            cls.harness = harness
            spec = importlib.util.spec_from_file_location(
                "edt_mcp_e2e_transport_cancellation_slots", os.path.join(E2E_DIR, "tools", "test_transport_cancellation.py"))
            cls.cancellation = importlib.util.module_from_spec(spec)
            with mock.patch.object(harness, "REGISTRY", []):
                spec.loader.exec_module(cls.cancellation)
        finally:
            sys.path.remove(E2E_DIR)

    def serve(self, server):
        patches = [mock.patch.object(self.harness, "open_raw_session",
                                     lambda client_name, url=None, opened=None: opened.append("s") or "s"),
                   mock.patch.object(self.harness, "close_raw_session", lambda session, url=None: None)]
        for module in (self.harness, self.cancellation):
            for name in ("raw_tool_call", "running_calls"):
                if hasattr(module, name):
                    patches.append(mock.patch.object(module, name, getattr(server, name)))
        patches.append(mock.patch.object(self.cancellation, "assert_no_diff", lambda what: None))
        for patch in patches:
            patch.start()
            self.addCleanup(patch.stop)

    def test_a_tool_with_its_own_slots_passes_however_long_the_holders_took_to_start(self):
        self.serve(FakeServer(self.harness))
        self.harness.answered_while_every_slot_is_held("list_projects", "e2e-slot-order")

    def test_a_call_beyond_the_slots_passes_however_long_the_holders_took_to_start(self):
        self.serve(FakeServer(self.harness))
        self.cancellation.test_a_call_beyond_every_slot_waits_and_then_runs()

    def test_a_call_beyond_the_slots_that_did_not_wait_still_fails(self):
        self.serve(FakeServer(self.harness, queues=False))
        with self.assertRaisesRegex(self.harness.E2EAssertion, "did not wait for a slot"):
            self.cancellation.test_a_call_beyond_every_slot_waits_and_then_runs()


if __name__ == "__main__":
    unittest.main()
