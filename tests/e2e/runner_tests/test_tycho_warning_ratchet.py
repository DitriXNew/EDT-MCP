# SPDX-License-Identifier: AGPL-3.0-or-later
"""Test the warning ratchet without starting Maven."""

import importlib.util
import io
from pathlib import Path
import unittest

SCRIPT = Path(__file__).resolve().parents[3] / ".github/scripts/check_tycho_warnings.py"
SPEC = importlib.util.spec_from_file_location("check_tycho_warnings", SCRIPT)
RATCHET = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RATCHET)


class TychoWarningRatchetTests(unittest.TestCase):
    def test_reads_windows_and_linux_compiler_entries_and_ignores_maven_warnings(self):
        log = io.StringIO(
            "\x1b[34m[INFO]\x1b[m Compiling 2 source files to D:\\build dir\\mcp\\bundles\\server\\target\\classes using Eclipse Compiler\r\n"
            "[INFO] Compiling 1 source file to /home/build/mcp/tests/server.tests/target/classes using Eclipse Compiler\n"
            "[WARNING] Problems resolving provisioning plan.\n"
            "[WARNING] D:\\build dir\\mcp\\bundles\\server\\src\\Example.java:[7]\r\n"
            "\timport java.util.Set;\r\n\t       ^^^^^^^^^^^^^\r\nThe import java.util.Set is never used\r\n"
            "[WARNING] /home/build/mcp/tests/server.tests/src/ExampleTest.java:[12,43]\n"
            "\tresult = (List<String>) raw;\n\t         ^^^^^^^^^^^^^^^\n"
            "Type safety: Unchecked cast from List to List<String>\n"
        )
        compiled, counts, details = RATCHET.read_log(log)
        self.assertEqual({"server", "server.tests"}, compiled)
        self.assertEqual({("server", "unused"): 1, ("server.tests", "type-safety"): 1}, counts)
        self.assertEqual(
            ["/home/build/mcp/tests/server.tests/src/ExampleTest.java:12: "
             "Type safety: Unchecked cast from List to List<String>"],
            details["server.tests", "type-safety"],
        )

    def test_classifies_known_kinds_and_counts_unfamiliar_diagnostics(self):
        cases = {
            "The value of the field x is not used": "unused",
            "The method f() from type A is deprecated": "deprecation",
            "List is a raw type": "type-safety",
            "The serializable class A does not declare a static final serialVersionUID field of type long": "serial-version",
            "Discouraged access: The type A is not API": "discouraged-access",
            "Resource leak: 'socket' is never closed": "resource-leak",
            "An unfamiliar diagnostic": "other",
        }
        for message, kind in cases.items():
            with self.subTest(message=message):
                self.assertEqual(kind, RATCHET.warning_kind(message))

    def test_fails_when_a_kind_grows_in_one_module_despite_an_offsetting_drop(self):
        changes = list(RATCHET.regressions(
            {"server", "server.tests"}, {("server.tests", "deprecation"): 1},
            {("server.tests", "deprecation"): ["ExampleTest.java:7: deprecated API"]},
            {"server": {"deprecation": 1}, "server.tests": {"unused": 1}},
        ))
        self.assertEqual([
            "server.tests deprecation: warning count 1 exceeds baseline 0.",
            "  ExampleTest.java:7: deprecated API",
        ], changes)

    def test_accepts_a_warning_free_compile_and_requires_the_expected_modules(self):
        compiled, counts, details = RATCHET.read_log(io.StringIO(
            "[INFO] Compiling 2 source files to /build/mcp/bundles/server/target/classes using Eclipse Compiler\n"
        ))
        self.assertEqual([], list(RATCHET.regressions(compiled, counts, details, {"server": {}})))
        self.assertEqual(
            ["server.tests: no compilation found. Use the complete Maven clean verify log for the full reactor."],
            list(RATCHET.regressions(compiled, counts, details, {"server": {}, "server.tests": {}})),
        )

    def test_detects_an_incomplete_compiler_warning(self):
        log = io.StringIO("[WARNING] /build/mcp/tests/server.tests/src/Example.java:[7]\n")
        with self.assertRaisesRegex(ValueError, "Example.java:7: incomplete compiler warning"):
            RATCHET.read_log(log)
