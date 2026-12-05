"""Offline coverage of every_slot_held and its checks against a fake server; no live server is contacted.

The fake keeps EXECUTION_SLOTS slots and starts its holders slowly - the way an EDT busy after earlier tests does. Its
holders end only when they are let go - by a call that waits for one of their slots, or once a call that is no holder
was answered and the test looks at what runs - so nothing it does depends on the holders' duration or on a clock.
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
    """Holders take a slot each and keep it until they are let go. A call that is no holder is answered at once when
    it has slots of its own (`own_slots`) or the server does not queue it; otherwise it lets the holders go and waits
    for one of their slots. As the plugin does, a holder leaves the running calls before it gives its slot back.

    `holders_end_under_a_long_call`: the holders took their whole hold to start and end on their own while a call that
    runs for a while (SLOW_TOOL) is under way - that call is answered only after one of them did; a call answered at
    once is not."""

    def __init__(self, harness, queues=True, own_slots=("list_projects",), holders_end_under_a_long_call=False):
        self.harness = harness
        self.queues = queues
        self.own_slots = own_slots
        self.holders_end_under_a_long_call = holders_end_under_a_long_call
        self.slots = threading.Semaphore(harness.EXECUTION_SLOTS)
        self.running = []
        self.holders = []
        self.lock = threading.Lock()
        self.end = threading.Event()
        self.answered = threading.Event()

    def raw_tool_call(self, request_id, tool, arguments, session=None, timeout=None, url=None):
        if request_id.startswith("e2e-hold-"):
            return self.hold(request_id)
        if tool in self.own_slots or not self.queues:
            if self.holders_end_under_a_long_call and tool == self.harness.SLOW_TOOL:
                self.end.set()
                # Answered once a holder has its own answer: the holder's thread has ended.
                self.holders[0].join(30)
        else:
            self.end.set()
            self.slots.acquire()
            self.slots.release()
        self.answered.set()
        return self.result()

    def hold(self, request_id):
        with self.lock:
            self.holders.append(threading.current_thread())
        self.slots.acquire()
        time.sleep(SLOW_START_SECONDS)
        with self.lock:
            self.running.append(request_id)
        self.end.wait(30)
        with self.lock:
            self.running.remove(request_id)
        self.slots.release()
        return self.result()

    def running_calls(self, tool, project_name=None, snapshot=None):
        with self.lock:
            listed = list(self.running) if tool == self.harness.SLOW_TOOL else []
        if self.answered.is_set():
            # The holders end a moment after a call that is no holder was answered: after this look, not before it.
            self.end.set()
        return listed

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

    def test_a_call_beyond_the_slots_that_did_not_wait_fails_though_the_holders_ended_on_their_own_meanwhile(self):
        self.serve(FakeServer(self.harness, queues=False, holders_end_under_a_long_call=True))
        with self.assertRaisesRegex(self.harness.E2EAssertion, "did not wait for a slot"):
            self.cancellation.test_a_call_beyond_every_slot_waits_and_then_runs()

    def test_a_tool_that_waited_for_a_slot_of_the_holders_fails(self):
        self.serve(FakeServer(self.harness, own_slots=()))
        with self.assertRaisesRegex(self.harness.E2EAssertion, "slot one of them gave back"):
            self.harness.answered_while_every_slot_is_held("list_projects", "e2e-slot-order")


if __name__ == "__main__":
    unittest.main()
