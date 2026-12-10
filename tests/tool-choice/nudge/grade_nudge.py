#!/usr/bin/env python3
"""Grade ordered plans against the exact catalog staged for each arm."""
import argparse
from collections import Counter
from pathlib import Path
import re

from build_catalogs import ARMS, HERE, SEMANTIC, WRITE, batches, read_json

TYPES = {
    "string": str, "integer": int, "number": (int, float),
    "boolean": bool, "object": dict, "array": list, "null": type(None),
}
SCALARS = {"string", "integer", "number", "boolean"}
TOOLSET_CALLS = {"list_toolsets", "enable_toolset"}


def schema_errors(value, spec, path="args"):
    """Basic wire-schema checks, not execution or semantic correctness.

    Explicit runtime placeholders are allowed for scalar slots (including
    enum elements), but cannot stand in for an object or array's structure.
    """
    declared = spec.get("type")
    types = declared if isinstance(declared, list) else [declared]
    if isinstance(value, str) and re.fullmatch(r"<[^<>]+>", value.strip()):
        if value.strip()[1:-1].strip() and (
            any(t in SCALARS for t in types)
            or (declared is None and any(type(v) in (str, int, float, bool, type(None))
                                         for v in spec.get("enum", [])))
        ):
            return []

    def matches(t):
        if t not in TYPES:
            return True
        if t in ("integer", "number") and isinstance(value, bool):
            return False
        return isinstance(value, TYPES[t])

    if not any(matches(t) for t in types):
        return [f"{path}: expected {declared}"]
    if "enum" in spec and value not in spec["enum"]:
        return [f"{path}: not in enum"]
    errors = []
    if isinstance(value, dict) and ("properties" in spec or "required" in spec
                                    or spec.get("additionalProperties") is False):
        properties = spec.get("properties", {})
        for name in spec.get("required", []):
            if name not in value or value[name] is None or (
                    isinstance(value[name], str) and not value[name].strip()):
                errors.append(f"{path}.{name}: missing required value")
        for name, child in value.items():
            if name in properties:
                errors.extend(schema_errors(child, properties[name], f"{path}.{name}"))
            elif spec.get("additionalProperties", False) is False:
                errors.append(f"{path}.{name}: unknown parameter")
    if isinstance(value, list) and isinstance(spec.get("items"), dict):
        for i, child in enumerate(value):
            errors.extend(schema_errors(child, spec["items"], f"{path}[{i}]"))
    return errors


def answer_valid(answer):
    return (isinstance(answer, dict)
            and set(answer) == {"id", "calls", "expected_result", "confidence"}
            and isinstance(answer.get("id"), str)
            and isinstance(answer.get("calls"), list)
            and isinstance(answer.get("expected_result"), str)
            and type(answer.get("confidence")) is int
            and 1 <= answer["confidence"] <= 5)


def grade(questions, answers, tools):
    """Order metrics use named calls (intent); argument validity is independent."""
    catalog = {t["name"]: t["inputSchema"] for t in tools}
    counts = Counter()
    problems = []
    for question in questions:
        qid, kind = question["id"], question["kind"]
        counts[kind] += 1
        if qid not in answers:
            counts["missing"] += 1
            continue
        answer = answers[qid]
        counts["answered"] += 1
        if not answer_valid(answer) or answer["id"] != qid:
            counts["invalid_answers"] += 1
            problems.append(f"{qid}: invalid answer envelope")
        # Still count attempted calls from malformed envelopes wherever possible.
        calls = answer.get("calls") if isinstance(answer, dict) else None
        if not isinstance(calls, list):
            continue
        names = []
        for i, call in enumerate(calls, 1):
            counts["calls"] += 1
            errors = []
            name = call.get("tool") if isinstance(call, dict) else None
            args = call.get("args") if isinstance(call, dict) else None
            if isinstance(name, str):
                names.append(name)
                if name in SEMANTIC:
                    counts["semantic_calls"] += 1
                if name in TOOLSET_CALLS:
                    counts[name] += 1
                if name not in catalog:
                    counts["invented"] += 1
                    errors.append(f"unknown tool {name}")
            else:
                errors.append("missing or invalid tool name")
            if not isinstance(call, dict) or set(call) != {"tool", "args"}:
                errors.append("invalid call envelope")
            if not isinstance(args, dict):
                errors.append("args must be an object")
            elif isinstance(name, str) and name in catalog:
                schema = dict(catalog[name])
                # A tool's advertised parameter list is the allowed vocabulary.
                schema["additionalProperties"] = False
                errors.extend(schema_errors(args, schema))
            if errors:
                counts["invalid_calls"] += 1
                problems.append(f"{qid} call {i}: " + "; ".join(errors))
            else:
                counts["valid_calls"] += 1
        has_search = "semantic_search" in names
        if kind == "main":
            counts["main_search"] += has_search
            counts["main_write"] += WRITE in names
            # Search without a write is NOT an ordered hit. Nor a search
            # following the first write (even if it precedes a later write).
            counts["main_before"] += (has_search and WRITE in names
                                      and names.index("semantic_search") < names.index(WRITE))
        else:
            counts["control_search"] += has_search
    return counts, problems


def load_answers(stage, blind, questions):
    """Match each answer file to its assigned IDs; reject duplicates/foreign IDs."""
    answers = {}
    chunks = batches(questions)
    expected = {f"{blind}_batch_{number:02}.json": {q["id"] for q in batch}
                for number, batch in enumerate(chunks, 1)}
    answer_dir = stage / "operator" / "answers"
    for path in sorted(answer_dir.glob(f"{blind}_batch_*.json")):
        if path.name not in expected:
            raise ValueError(f"Unexpected batch: {path}")
        try:
            rows = read_json(path)
        except (OSError, ValueError) as exc:
            raise ValueError(f"Cannot read answer file {path}: {exc}") from exc
        if not isinstance(rows, list):
            raise ValueError(f"Expected a JSON array in {path}")
        for row in rows:
            qid = row.get("id") if isinstance(row, dict) else None
            if not isinstance(qid, str) or qid not in expected[path.name] or qid in answers:
                raise ValueError(f"Missing, duplicate or foreign ID in {path}: {qid!r}")
            answers[qid] = row
    return answers


def rate(n, d):
    return f"{100*n/d:.1f}% ({n}/{d})" if d else "n/a (0/0)"


def print_table(metrics):
    rows = [
        ("Main: search before first write", lambda m: rate(m["main_before"], m["main"])),
        ("Main: any semantic_search", lambda m: rate(m["main_search"], m["main"])),
        ("Main: any write_module_source", lambda m: rate(m["main_write"], m["main"])),
        ("Controls: any semantic_search", lambda m: rate(m["control_search"], m["control"])),
        ("Semantic tool calls", lambda m: str(m["semantic_calls"])),
        ("list_toolsets calls", lambda m: str(m["list_toolsets"])),
        ("enable_toolset calls", lambda m: str(m["enable_toolset"])),
        ("Invented tool calls", lambda m: str(m["invented"])),
        ("Contract-valid calls", lambda m: rate(m["valid_calls"], m["calls"])),
        ("Invalid answer envelopes", lambda m: str(m["invalid_answers"])),
        ("Answered", lambda m: rate(m["answered"], m["main"] + m["control"])),
        ("Missing answers", lambda m: str(m["missing"])),
    ]
    print(f"{'Metric':34}" + "".join(f"{arm:>20}" for arm in ARMS))
    for title, fn in rows:
        print(f"{title:34}" + "".join(f"{fn(metrics[arm]):>20}" for arm in ARMS))


def run(stage):
    try:
        questions = read_json(HERE / "questions.json")
        mapping = read_json(stage / "operator" / "MAPPING.json")
        if (not isinstance(mapping, dict) or len(mapping) != len(ARMS)
                or set(mapping.values()) != set(ARMS)
                or any(not re.fullmatch(r"arm_[0-9a-f]{12}", blind) for blind in mapping)):
            raise ValueError("Invalid mapping: operator/MAPPING.json")
    except (OSError, ValueError) as exc:
        print(f"ERROR: {exc}")
        return 1
    metrics, all_problems = {}, {}
    for blind, arm in mapping.items():
        try:
            answers = load_answers(stage, blind, questions)
            tools = read_json(stage / "arms" / blind / "catalog.json")
        except (OSError, ValueError) as exc:
            print(f"ERROR ({arm}): {exc}")
            return 1
        metrics[arm], all_problems[arm] = grade(questions, answers, tools)
    print_table(metrics)
    for arm in ARMS:
        for problem in all_problems[arm]:
            print(f"{arm}: {problem}")
    # Missing data is not evidence of absence of invented calls.
    complete = all(not m["missing"] and not m["invalid_answers"] for m in metrics.values())
    absent_ok = not metrics["absent"]["semantic_calls"] and not metrics["absent"]["invented"]
    print("Completeness + absent-arm zero semantic/invented calls:",
          "PASS" if complete and absent_ok else
          "FAIL" if not absent_ok else "INCOMPLETE")
    return 0 if complete and absent_ok else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stage", type=Path, required=True)
    args = parser.parse_args()
    raise SystemExit(run(args.stage))


if __name__ == "__main__":
    main()
