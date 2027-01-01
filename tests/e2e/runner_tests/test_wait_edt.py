"""The EDT start steps stop waiting as soon as EDT is gone, and say why (issue #1683)."""

import http.server
import contextlib
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import threading
import time
import unittest


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / ".github/scripts/wait-edt.sh"
# `curl` and `sleep` as the wait calls them, each only writing itself down. The probe of the number given here lets EDT
# end and returns once the shell no longer has it. The calls are printed when the step ends.
COUNTED = """edt=$! probes=0 calls=
trap 'echo "calls:$calls"' EXIT
curl() {
  calls+=" curl"
  if [ $((++probes)) = %d ]; then
    touch "$TMP_DIR/go"
    while kill -0 "$edt" 2>/dev/null; do command sleep 0.01; done
  fi
  return 1
}
sleep() { calls+=" sleep"; }
"""


class Health(http.server.BaseHTTPRequestHandler):
    asked = []  # the paths the server was asked for

    def do_GET(self):
        Health.asked.append(self.path)
        self.send_response(200 if self.path == "/health" else 404)
        self.end_headers()

    def log_message(self, *args):
        pass


@contextlib.contextmanager
def refused_port():
    """A port that is bound and never listened on, so a connection to it is refused, for as long as the block runs."""
    with socket.socket() as reserved:
        reserved.bind(("127.0.0.1", 0))
        yield reserved.getsockname()[1]


@unittest.skipIf(os.name == "nt" or shutil.which("bash") is None or shutil.which("curl") is None,
                 "the script runs on the Linux runners")
class WaitForEdtTest(unittest.TestCase):
    def wait(self, edt, port, poll="0.1", stubs=""):
        """Run the start step's shape with `edt` in place of EDT: (exit code, output, seconds). `stubs` are shell lines
        that run right before the wait."""
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            (folder / "ws/.metadata").mkdir(parents=True)
            (folder / "ws/.metadata/.log").write_text("!MESSAGE from the workspace log\n", encoding="utf-8")
            step = ('set -uo pipefail\n%s > "$TMP_DIR/edt.log" 2>&1 &\nsource "%s"\n%s'
                    'wait_for_edt "$!" %d "$TMP_DIR/edt.log" "$TMP_DIR/ws"' % (edt, SCRIPT.as_posix(), stubs, port))
            env = dict(os.environ, TMP_DIR=str(folder), EDT_WAIT_POLL_SECONDS=poll, no_proxy="127.0.0.1")
            began = time.monotonic()
            run = subprocess.run([shutil.which("bash"), "-e", "-c", step], env=env, capture_output=True, text=True,
                                 timeout=60)
            return run.returncode, run.stdout, time.monotonic() - began

    def test_an_edt_that_exited_ends_the_wait_with_its_code_and_logs(self):
        with refused_port() as port:
            # One poll a second: a wait that only saw the exit after its 120 polls would take two minutes.
            code, out, seconds = self.wait("bash -c 'echo no such bundle; exit 13'", port, poll="1")
        self.assertEqual(1, code)
        self.assertLess(seconds, 30, "the exit ends the wait at the next poll, not after 120 of them")
        self.assertIn("::error::MCP server on :%d did not come up: EDT exited with code 13" % port, out.splitlines())
        self.assertIn("no such bundle", out)
        self.assertIn("!MESSAGE from the workspace log", out)

    def test_the_wait_ends_in_the_round_edt_is_gone_in(self):
        """No clock is read: `curl` and `sleep` are shell functions that write themselves down, and EDT ends while the
        first or the second probe runs, so every call after that probe is one the wait made with EDT gone."""
        told = 'bash -c \'until [ -e "$TMP_DIR/go" ] || [ ! -d "$TMP_DIR" ]; do sleep 0.01; done; exit 13\''
        for probes in (1, 2):
            with self.subTest(probes=probes):
                code, out, _ = self.wait(told, 8765, stubs=COUNTED % probes)
                self.assertEqual(1, code, out)
                self.assertIn("::error::MCP server on :8765 did not come up: EDT exited with code 13", out.splitlines())
                self.assertIn("calls: curl" + " sleep curl" * (probes - 1), out.splitlines(),
                              "no further probe and no sleep once EDT is gone")

    def test_a_server_that_answers_ends_the_wait_well(self):
        Health.asked.clear()
        with http.server.ThreadingHTTPServer(("127.0.0.1", 0), Health) as server:
            threading.Thread(target=server.serve_forever, daemon=True).start()
            code, out, _ = self.wait("sleep 20", server.server_port)
            server.shutdown()
        self.assertEqual(0, code, out)
        self.assertIn("MCP server UP on %d" % server.server_port, out)
        self.assertNotIn("::error::", out)
        self.assertIn("/health", Health.asked, "the wait ends on an answer to /health")

    def test_an_edt_that_runs_but_does_not_answer_is_not_up(self):
        with refused_port() as port:
            code, out, _ = self.wait("sleep 30", port, poll="0.05")
        self.assertEqual(1, code, out)
        self.assertNotIn("MCP server UP", out)
        self.assertIn("::error::MCP server on :%d did not come up within ~10 min" % port, out.splitlines())

    def test_both_places_that_boot_edt_use_it(self):
        for name in (".github/workflows/e2e-tests.yml", ".github/actions/setup-edt/action.yml"):
            text = (ROOT / name).read_text(encoding="utf-8")
            self.assertEqual(1, text.count("xvfb-run -a -s"), name)
            boot = text[text.index("xvfb-run -a -s"):]
            self.assertIn('.github/scripts/wait-edt.sh"', boot, name)
            self.assertIn('wait_for_edt "$edt_pid" "$MCP_PORT" "$LOG" "$WS"', boot, name)
            self.assertNotIn("/health", text, name)


if __name__ == "__main__":
    unittest.main()
