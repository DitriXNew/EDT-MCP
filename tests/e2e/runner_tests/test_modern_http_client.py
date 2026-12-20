"""Exercise the sessionless HTTP client without a listener."""

import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import harness as h


class ModernHttpClientTest(unittest.TestCase):
    def test_session_and_name_encoding(self):
        with patch.object(h, "_SESSION_ID", "do-not-send"):
            req = h.modern_request("resources/read", {"uri": "\u00e9"}, request_id="read")
        self.assertIsNone(req.get_header("Mcp-session-id"))
        self.assertEqual("=?base64?w6k=?=", req.get_header("Mcp-name"))
        self.assertEqual("resources/read", req.get_header("Mcp-method"))
        self.assertEqual("2026-07-28", req.get_header("Mcp-protocol-version"))
        params = json.loads(req.data)["params"]
        self.assertEqual({}, params["_meta"]["io.modelcontextprotocol/clientCapabilities"])
        self.assertEqual("\u00e9", params["uri"])

    def test_stream_and_wrong_id(self):
        body = 'data: {"jsonrpc":"2.0","id":"a","result":{"resultType":"complete","content":[]}}\n\n'
        with patch.object(h, "_raw_response", return_value=h.RawResponse(200, {}, ": keep-alive\n\n" + body)):
            self.assertEqual([], h.modern_rpc("tools/call", {"name": "x"}, request_id="a")["content"])
            with self.assertRaises(h.E2EAssertion):
                h.modern_rpc("tools/call", {"name": "x"}, request_id="b")
