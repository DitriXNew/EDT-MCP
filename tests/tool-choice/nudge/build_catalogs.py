#!/usr/bin/env python3
"""Stage issue #1129's plan-only benchmark without importing the old harness.

The older build_catalogs.py writes files at import time and is tied to a pinned
issue-363 tool set. Here the shipped golden (including the optional tools) is
the only catalog source; the generated tool pages supply full guide responses.
"""
import argparse
import copy
import json
from pathlib import Path
import secrets

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
GOLDEN = ROOT / "tests/e2e/tools_list.golden.json"
DOCS = ROOT / "docs/tools"
NUDGE = "If semantic_search is available, search for an existing implementation before writing a new method."
SEMANTIC = {"semantic_search", "semantic_index"}
WRITE = "write_module_source"
ARMS = ("absent", "no-nudge", "nudge")
HEADER = "# EDT-MCP tool catalog\n\nThis is the complete set of tools available to you. Nothing else exists.\n"
FOOTER = "\n\n---\n*Generated from the live MCP server"
BATCH_SIZE = 10


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def make_arms(golden):
    by_name = {tool["name"]: tool for tool in golden}
    if len(by_name) != len(golden) or not SEMANTIC | {WRITE} <= by_name.keys():
        raise ValueError("Golden must contain unique tools and both semantic tools and write_module_source")
    description = by_name[WRITE]["description"]
    if description.count(NUDGE) != 1:
        raise ValueError("Expected exactly one nudge in the shipped description")
    # Fail rather than accidentally change whitespace or a second sentence.
    if NUDGE + " " not in description:
        raise ValueError("Expected the nudge to precede the existing guide pointer")
    arms = {arm: copy.deepcopy(golden) for arm in ARMS}
    arms["absent"] = [t for t in arms["absent"] if t["name"] not in SEMANTIC]
    next(t for t in arms["no-nudge"] if t["name"] == WRITE)["description"] = (
        description.replace(NUDGE + " ", "", 1))
    return arms


def render_catalog(tools):
    parts = [HEADER, "Full parameter schemas follow. Full reference pages are available via get_tool_guide.\n"]
    for tool in tools:
        parts.extend([
            "## " + tool["name"],
            tool["description"],
            "Annotations: " + json.dumps(tool.get("annotations", {}), ensure_ascii=False),
            "Input schema:",
            "```json\n" + json.dumps(tool["inputSchema"], ensure_ascii=False, indent=2) + "\n```",
        ])
    return "\n\n".join(parts) + "\n"


def guide_response(tool, page):
    """The generated page contains the actual full GuideRenderer response."""
    body, sep, _ = page.rpartition(FOOTER)
    if not sep:
        raise ValueError("Missing generated footer for " + tool["name"])
    if tool["name"] == WRITE:
        if body.count(NUDGE) != 1:
            raise ValueError("Expected the nudge once in the generated write guide")
        if NUDGE not in tool["description"]:
            body = body.replace(NUDGE + " ", "", 1)
    return body + "\n"


def batches(questions):
    ids = [q["id"] for q in questions]
    if len(ids) != len(set(ids)) or any(q["kind"] not in {"main", "control"} for q in questions):
        raise ValueError("Duplicate IDs or unknown question kinds")
    # Both groups are intermixed; no labels, hints or expected tools leave this file.
    public = [{"id": q["id"], "request": q["request"]} for q in questions]
    return [public[i:i + BATCH_SIZE] for i in range(0, len(public), BATCH_SIZE)]


def stage(destination):
    destination = destination.resolve()
    if destination == ROOT or ROOT in destination.parents:
        raise ValueError("Stage outside the checkout")
    if destination.exists() and (not destination.is_dir() or any(destination.iterdir())):
        raise ValueError("Stage destination must be empty (never delete an existing run)")
    arms = make_arms(read_json(GOLDEN))
    chunks = batches(read_json(HERE / "questions.json"))
    prompt = (HERE / "runner_prompt.md").read_text(encoding="utf-8")
    pages = {t["name"]: (DOCS / (t["name"] + ".md")).read_text(encoding="utf-8")
             for t in arms["nudge"]}
    destination.mkdir(parents=True, exist_ok=True)
    mapping = {}
    for arm, tools in arms.items():
        blind = "arm_" + secrets.token_hex(6)
        while blind in mapping:
            blind = "arm_" + secrets.token_hex(6)
        mapping[blind] = arm
        folder = destination / "arms" / blind
        (folder / "guides").mkdir(parents=True)
        (folder / "batches").mkdir()
        write_json(folder / "catalog.json", tools)
        (folder / "catalog.md").write_text(render_catalog(tools), encoding="utf-8")
        (folder / "runner_prompt.md").write_text(prompt, encoding="utf-8")
        for tool in tools:
            name = tool["name"]
            (folder / "guides" / (name + ".md")).write_text(
                guide_response(tool, pages[name]), encoding="utf-8")
        for number, batch in enumerate(chunks, 1):
            write_json(folder / "batches" / f"batch_{number:02}.json", batch)
    # Operator-only sibling of arms; never expose this directory to a runner.
    (destination / "operator" / "answers").mkdir(parents=True)
    write_json(destination / "operator" / "MAPPING.json", mapping)
    print("Staged:", destination)
    for blind, arm in mapping.items():
        print(f"  {blind}: {arm}")
        for batch_file in sorted((destination / "arms" / blind / "batches").glob("batch_*.json")):
            print("   ", batch_file.relative_to(destination))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stage", type=Path, required=True)
    args = parser.parse_args()
    stage(args.stage)


if __name__ == "__main__":
    main()
