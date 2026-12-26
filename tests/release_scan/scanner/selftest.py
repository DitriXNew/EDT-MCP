"""A check of the checks: an answer without a parameter must not pass the check of that parameter."""

from __future__ import annotations

from . import checks
from .effects import EFFECTS, passes
from .lab import Lab


def run(lab: Lab) -> None:
    blind = []
    for e in EFFECTS:
        if not lab.has(e.tool, e.param) or e.param in lab.schema[e.tool]["required"] or e.value in ("ru", "Demo") or (e.tool, e.param) in OK:
            continue
        b = lab.call(e.tool, checks.with_project(lab, e.tool, e.rest))
        c = lab.call(e.tool, checks.with_project(lab, e.tool, e.whole)) if e.whole is not None else None
        try:
            if passes(e, b, b, c):
                blind.append(f"{e.tool}.{e.param}")
        except Exception:  # noqa: BLE001 — the check is not supposed to pass on an answer without the parameter
            pass
    lab.add("scanner.effects", "Parameter checks do not pass without the parameter itself", not blind, area="source", sev="minor", cause="scanner", table="Workspace", expected="each one tells an answer with the parameter from an answer without it", actual=", ".join(blind))


# Here the value equals the default one: the check is that the call does not break.
OK = {("list_common_pictures", "limit"), ("validate_xdto_package", "limit"), ("get_form_layout_snapshot", "refresh"), ("get_method_call_hierarchy", "exactTotal"), ("get_bm_activity", "maxFrames"), ("list_configurations", "type"), ("list_breakpoints", "projectName"), ("search_in_dcs", "objectFqns"),
      ("get_problem_summary", "top"), ("get_markers", "objectFqns"), ("edt_dialog", "action"), ("find_references", "scope"), ("validate_query", "dcsMode")}
