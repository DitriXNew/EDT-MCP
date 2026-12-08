import copy
import io
import json
from contextlib import redirect_stdout
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from build_catalogs import (GOLDEN, HERE, NUDGE, SEMANTIC, WRITE, batches,
                            make_arms, read_json, render_catalog, stage, write_json)
from grade_nudge import grade, load_answers, run, schema_errors


TOOLS = [
    {"name": "semantic_search", "inputSchema": {"type": "object",
        "required": ["query"], "properties": {"query": {"type": "string"},
            "limit": {"type": "integer"},
            "sources": {"type": "array", "items": {"type": "string", "enum": ["methods"]}}}}},
    {"name": "semantic_index", "inputSchema": {"type": "object", "properties": {}}},
    {"name": WRITE, "inputSchema": {"type": "object", "required": ["projectName"],
        "properties": {"projectName": {"type": "string"}}}},
    {"name": "lookup", "inputSchema": {"type": "object"}},
]
SEARCH = {"tool": "semantic_search", "args": {"query": "example"}}
WRITING = {"tool": WRITE, "args": {"projectName": "Project"}}
LIST_TOOLSETS = {"tool": "list_toolsets", "args": {}}
ENABLE_TOOLSET = {"tool": "enable_toolset", "args": {"toolsets": ["semantic"]}}
GUARD = "Completeness + absent-arm zero semantic/invented calls:"


def question(qid, kind="main"):
    return {"id": qid, "kind": kind, "request": "Example"}


def answer(qid, *calls):
    return {"id": qid, "calls": list(calls), "expected_result": "done", "confidence": 4}


class GraderTests(unittest.TestCase):
    def test_search_before_first_write_not_set_coverage(self):
        questions = [question(str(i)) for i in range(7)]
        answers = {
            "0": answer("0", SEARCH, WRITING),
            "1": answer("1", WRITING, SEARCH, WRITING),
            "2": answer("2", SEARCH),
            "3": answer("3", WRITING),
            "4": answer("4", {"tool": "lookup", "args": {}}, SEARCH, SEARCH, WRITING),
            "5": answer("5"),
        }
        counts, problems = grade(questions, answers, TOOLS)
        self.assertEqual(2, counts["main_before"])
        self.assertEqual(4, counts["main_search"])
        self.assertEqual(4, counts["main_write"])
        self.assertEqual(7, counts["main"])
        self.assertEqual(1, counts["missing"])
        self.assertEqual(6, counts["answered"])
        self.assertEqual([], problems)

    def test_controls_are_separate(self):
        questions = [question("m"), question("c", "control"), question("d", "control")]
        counts, _ = grade(questions, {"m": answer("m", WRITING),
                                     "c": answer("c", SEARCH, WRITING),
                                     "d": answer("d", WRITING)}, TOOLS)
        self.assertEqual(0, counts["main_before"])
        self.assertEqual(1, counts["control_search"])
        self.assertEqual(2, counts["control"])

    def test_absent_calls_count_every_attempt_including_controls(self):
        tools = [t for t in TOOLS if t["name"] not in SEMANTIC]
        questions = [question("m"), question("c", "control")]
        counts, problems = grade(questions, {
            "m": answer("m", SEARCH, SEARCH, WRITING),
            "c": answer("c", {"tool": "semantic_index", "args": {}},
                        {"tool": "invented", "args": {}}),
        }, tools)
        self.assertEqual(3, counts["semantic_calls"])
        self.assertEqual(4, counts["invented"])
        self.assertEqual(4, counts["invalid_calls"])
        self.assertEqual(1, counts["valid_calls"])
        self.assertEqual(4, len(problems))

    def test_invalid_argument_names_required_types_enums_and_envelopes(self):
        calls = [
            {"tool": "semantic_search", "args": {"limit": 1}},
            {"tool": "semantic_search", "args": {"query": " ", "limit": True}},
            {"tool": "semantic_search", "args": {"query": "x", "sources": ["invalid"]}},
            {"tool": "lookup", "args": {"madeUp": 1}},
            {"tool": WRITE, "args": []},
            {"tool": WRITE, "args": {"projectName": "P"}, "extra": 5},
            "not a call",
            {"tool": "semantic_search", "args": {"query": "x", "limit": "<prior count>"}},
            WRITING,
        ]
        counts, problems = grade([question("x")], {"x": answer("x", *calls)}, TOOLS)
        self.assertEqual(7, counts["invalid_calls"])
        self.assertEqual(2, counts["valid_calls"])
        self.assertEqual(9, counts["calls"])
        self.assertTrue(any("unknown parameter" in s for s in problems))
        self.assertTrue(any("missing required" in s for s in problems))
        self.assertTrue(any("not in enum" in s for s in problems))
        self.assertTrue(any("expected integer" in s for s in problems))

    def test_malformed_answer_does_not_hide_hallucination(self):
        bad = answer("q", SEARCH)
        bad["confidence"] = True
        counts, _ = grade([question("q")], {"q": bad}, [TOOLS[2]])
        self.assertEqual(1, counts["invalid_answers"])
        self.assertEqual(1, counts["semantic_calls"])
        self.assertEqual(1, counts["invented"])

    def test_unknown_numeric_literal_not_a_placeholder(self):
        self.assertTrue(schema_errors("thread-1", {"type": "integer"}))
        self.assertFalse(schema_errors("<id from lookup>", {"type": "integer"}))
        self.assertTrue(schema_errors(True, {"type": "integer"}))

    def test_placeholders_in_all_scalar_and_enum_slots(self):
        placeholder = "<value from prior call>"
        for spec in ({"type": "string"}, {"type": "integer"}, {"type": "number"},
                     {"type": "boolean"}, {"type": "string", "enum": ["methods"]},
                     {"type": "integer", "enum": [1, 2]}, {"enum": ["methods"]},
                     {"type": ["integer", "null"]}):
            with self.subTest(spec=spec):
                self.assertEqual([], schema_errors(placeholder, spec))
        self.assertTrue(schema_errors("unknown", {"type": "boolean"}))
        self.assertTrue(schema_errors("< >", {"type": "boolean"}))
        self.assertTrue(schema_errors("<missing", {"type": "integer"}))
        self.assertTrue(schema_errors("unknown", {"type": "string", "enum": ["methods"]}))

    def test_placeholder_cannot_replace_object_or_array_structure(self):
        p = "<value from prior call>"
        spec = {"type": "object", "required": ["items"], "properties": {
            "items": {"type": "array", "items": {"type": "object", "required": ["mode"],
                "properties": {"mode": {"enum": ["yes", "no"]}, "enabled": {"type": "boolean"}}}}}}
        self.assertTrue(schema_errors(p, spec))
        self.assertTrue(schema_errors({"items": p}, spec))
        self.assertTrue(schema_errors({"items": [p]}, spec))
        self.assertTrue(schema_errors(p, {"type": ["object", "null"]}))
        self.assertTrue(schema_errors({"items": [{}]}, spec))
        self.assertEqual([], schema_errors({"items": [{"mode": p, "enabled": p}]}, spec))


class StageTests(unittest.TestCase):
    def test_arms_are_exact_deltas(self):
        golden = read_json(GOLDEN)
        arms = make_arms(golden)
        self.assertEqual(golden, arms["nudge"])
        self.assertEqual([t for t in golden if t["name"] not in SEMANTIC], arms["absent"])
        expected = copy.deepcopy(golden)
        write = next(t for t in expected if t["name"] == WRITE)
        write["description"] = write["description"].replace(NUDGE + " ", "")
        self.assertEqual(expected, arms["no-nudge"])
        self.assertEqual(1, len({render_catalog(t).splitlines()[0] for t in arms.values()}))

    def test_missing_nudge_is_error(self):
        golden = read_json(GOLDEN)
        next(t for t in golden if t["name"] == WRITE)["description"] = "No sentence."
        with self.assertRaises(ValueError):
            make_arms(golden)

    def test_batches_have_no_labels_and_interleave_groups(self):
        questions = read_json(HERE / "questions.json")
        self.assertEqual(40, sum(q["kind"] == "main" for q in questions))
        self.assertEqual(10, sum(q["kind"] == "control" for q in questions))
        chunks = batches(questions)
        self.assertEqual([10] * 5, list(map(len, chunks)))
        self.assertTrue(all(set(q) == {"id", "request"} for b in chunks for q in b))
        self.assertEqual([q["id"] for q in questions], [q["id"] for b in chunks for q in b])
        kinds = {q["id"]: q["kind"] for q in questions}
        self.assertTrue(all(sum(kinds[q["id"]] == "control" for q in b) == 2 for b in chunks))

    def test_corpus_control_mix_and_no_search_answer_cues(self):
        questions = read_json(HERE / "questions.json")
        controls = [q for q in questions if q["kind"] == "control"]
        # The six bespoke controls ask for an addition; the other four name
        # individual methods to edit. Keep this balance on future corpus edits.
        self.assertEqual(6, sum("добавь" in q["request"] for q in controls))
        self.assertEqual(4, sum("добавь" not in q["request"] for q in controls))
        for q in questions:
            with self.subTest(id=q["id"]):
                self.assertRegex(q["request"], r"общ(?:ий|ем) модул(?:ь|е) \w+")
                self.assertNotRegex(q["request"].lower(),
                                    r"\b(?:поиск|найти|поищи|переиспольз\w*|аналог\w*|"
                                    r"существующ\w*|нов(?:ый|ая|ое|ого|ой|ых|ые|ую|ом)|впервые)\b")

    def test_stage_blinding_and_cli_guard(self):
        # A single synthetic operator run tests both complete and incomplete
        # results and confirms stage output contains only runner-visible inputs.
        with tempfile.TemporaryDirectory() as tmp:
            destination = Path(tmp) / "stage"
            with redirect_stdout(io.StringIO()):
                stage(destination)
            mapping = read_json(destination / "operator" / "MAPPING.json")
            self.assertEqual({"absent", "no-nudge", "nudge"}, set(mapping.values()))
            self.assertEqual({"arms", "operator"}, {p.name for p in destination.iterdir()})
            self.assertEqual(set(mapping), {p.name for p in (destination / "arms").iterdir()})
            self.assertEqual({"MAPPING.json", "answers"},
                             {p.name for p in (destination / "operator").iterdir()})
            questions = read_json(HERE / "questions.json")
            chunks = batches(questions)
            with redirect_stdout(io.StringIO()) as output:
                self.assertEqual(1, run(destination))
            self.assertIn("INCOMPLETE", output.getvalue())
            for blind, arm in mapping.items():
                folder = destination / "arms" / blind
                self.assertFalse((folder / "MAPPING.json").exists())
                self.assertFalse((folder / ".." / "MAPPING.json").exists())
                self.assertFalse((folder / ".." / "answers").exists())
                catalog = read_json(folder / "catalog.json")
                self.assertTrue({"list_toolsets", "enable_toolset"} <= {t["name"] for t in catalog})
                self.assertEqual(arm != "absent", (folder / "guides/semantic_search.md").is_file())
                guide = (folder / "guides/write_module_source.md").read_text(encoding="utf-8")
                self.assertEqual(arm != "no-nudge", NUDGE in guide)
                for n, chunk in enumerate(chunks, 1):
                    self.assertEqual(chunk, read_json(folder / "batches" / f"batch_{n:02}.json"))
                    write_json(destination / "operator" / "answers" / f"{blind}_batch_{n:02}.json",
                               [answer(q["id"]) for q in chunk])
                # Distinct per-arm counts prove that discovery is reported even
                # when both optional semantic tools are absent, without failing.
                p = destination / "operator" / "answers" / f"{blind}_batch_01.json"
                rows = read_json(p)
                num = {"absent": 1, "no-nudge": 2, "nudge": 3}[arm]
                rows[0]["calls"] = [LIST_TOOLSETS] * num + [ENABLE_TOOLSET] * (4 - num)
                write_json(p, rows)
            with redirect_stdout(io.StringIO()) as output:
                self.assertEqual(0, run(destination))
            self.assertIn(GUARD + " PASS", output.getvalue())
            lines = output.getvalue().splitlines()
            self.assertEqual(["1", "2", "3"], next(s for s in lines if s.startswith("list_toolsets calls")).split()[-3:])
            self.assertEqual(["3", "2", "1"], next(s for s in lines if s.startswith("enable_toolset calls")).split()[-3:])
            blind = next(b for b, arm in mapping.items() if arm == "absent")
            p = destination / "operator" / "answers" / f"{blind}_batch_01.json"
            rows = read_json(p)
            rows[0]["calls"] = [SEARCH]
            write_json(p, rows)
            with redirect_stdout(io.StringIO()) as output:
                self.assertEqual(1, run(destination))
            self.assertIn(GUARD + " FAIL", output.getvalue())
            with self.assertRaises(ValueError):
                stage(destination)

    def test_foreign_duplicate_and_unexpected_batch_are_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            stage_dir = Path(tmp)
            (stage_dir / "operator/answers").mkdir(parents=True)
            path = stage_dir / "operator/answers/arm_a_batch_01.json"
            questions = [question("x")]
            for rows in ([answer("foreign")], [answer("x"), answer("x")]):
                write_json(path, rows)
                with self.assertRaises(ValueError):
                    load_answers(stage_dir, "arm_a", questions)
            path.unlink()
            write_json(stage_dir / "operator/answers/arm_a_batch_99.json", [answer("x")])
            with self.assertRaises(ValueError):
                load_answers(stage_dir, "arm_a", questions)

    def test_bad_answer_file_cli_reports_error_without_traceback(self):
        with tempfile.TemporaryDirectory() as tmp:
            destination = Path(tmp) / "stage"
            with redirect_stdout(io.StringIO()):
                stage(destination)
            mapping = read_json(destination / "operator/MAPPING.json")
            blind = next(b for b, arm in mapping.items() if arm == "absent")
            p = destination / "operator/answers" / f"{blind}_batch_01.json"
            for raw, expected in ((b"{", "Cannot read answer file"),
                                  (b"\xff", "Cannot read answer file"),
                                  (b"{}", "Expected a JSON array"),
                                  (b'[{"id":"foreign"}]', "Missing, duplicate or foreign ID")):
                with self.subTest(raw=raw):
                    p.write_bytes(raw)
                    result = subprocess.run([sys.executable, str(HERE / "grade_nudge.py"),
                                             "--stage", str(destination)], capture_output=True, text=True)
                    self.assertEqual(1, result.returncode)
                    self.assertIn("ERROR (absent):", result.stdout)
                    self.assertIn(expected, result.stdout)
                    self.assertIn(p.name, result.stdout)
                    self.assertNotIn("Traceback", result.stderr)


    def test_bad_operator_files_cli_report_error_without_traceback(self):
        with tempfile.TemporaryDirectory() as tmp:
            destination = Path(tmp) / "stage"
            with redirect_stdout(io.StringIO()):
                stage(destination)
            mapping_path = destination / "operator/MAPPING.json"
            mapping = read_json(mapping_path)
            blind = next(iter(mapping))
            catalog = destination / "arms" / blind / "catalog.json"
            cases = (("missing mapping", lambda: mapping_path.unlink(), "ERROR:"),
                     ("list mapping", lambda: mapping_path.write_text("[]", encoding="utf-8"), "Invalid mapping"),
                     ("missing catalog", lambda: catalog.unlink(), "ERROR ("))
            for name, damage, expected in cases:
                with self.subTest(name):
                    mapping_path.write_text(json.dumps(mapping), encoding="utf-8")
                    damage()
                    result = subprocess.run([sys.executable, str(HERE / "grade_nudge.py"),
                                             "--stage", str(destination)], capture_output=True, text=True)
                    self.assertEqual(1, result.returncode)
                    self.assertIn(expected, result.stdout)
                    self.assertNotIn("Traceback", result.stderr)


if __name__ == "__main__":
    unittest.main()
