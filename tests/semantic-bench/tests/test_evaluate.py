import sys

import numpy as np
import pytest

from bench import evaluate
from bench.evaluate import bootstrap_diff, ndcg, pinned, pooled_score, target_grades


def doc(module, name, script="en"):
    return {"key": f"CommonModules/{module}/Module.bsl::{name}#0", "name": name, "call_path": f"{module}.{name}",
            "signature": f"Function {name}() Export", "description": "", "parameters": "", "script": script,
            "exported": True, "module_kind": "common"}


DOCS = [doc("X", "Find"), doc("Y", "Find"), doc("Z", "Other"), doc("W", "ObjectAttributeValue")]


def test_pin_call_keeps_ranking_order():
    assert pinned("use Find() here", DOCS, [1, 2, 0])[:2] == [1, 0]


def test_pin_qualified_before_bare():
    assert pinned("X.Find", DOCS, [1, 2, 0])[:3] == [0, 1, 2]
    assert pinned("call Y.Find", DOCS, [0, 2])[:2] == [1, 0]


def test_pin_whole_query_and_camel_case_but_not_prose():
    assert pinned("Find", DOCS, [2, 1, 0])[:2] == [1, 0]
    assert pinned("find something", DOCS, [2, 1, 0]) == [2, 1, 0]
    assert pinned("read ObjectAttributeValue quickly", DOCS, [2])[:2] == [3, 2]


def test_pin_unranked_match_goes_after_ranked_ones():
    assert pinned("Find()", DOCS, [2, 1]) == [1, 0, 2]


def strata_matrix():
    # cells: ru->ru, en->ru, ru->en, en->en; 8 rows in the ru stratum, 2 in en.
    cells = ["ru->ru", "en->ru", "ru->en", "en->en"]
    m = np.full((10, 4), np.nan)
    m[:8, :2] = 0.5
    m[8:, 2:] = 0.9
    return m, cells, ["ru"] * 8 + ["en"] * 2


def test_bootstrap_is_stratified():
    m, cells, strata = strata_matrix()
    zero = np.zeros_like(m)
    zero[np.isnan(m)] = np.nan
    point, lo, hi = bootstrap_diff(m, zero, cells, strata, n=2000)
    # Every resample keeps both strata, so a constant per-cell difference has a degenerate CI.
    assert point == pytest.approx(pooled_score(m, cells))
    assert lo == pytest.approx(point) and hi == pytest.approx(point)


def test_bootstrap_resamples_within_stratum():
    m, cells, strata = strata_matrix()
    m[:8, 0] = np.linspace(0, 1, 8)
    base = np.where(np.isnan(m), np.nan, 0.0)
    point, lo, hi = bootstrap_diff(m, base, cells, strata, n=2000)
    assert lo < point < hi


def test_missing_target_grades_stay_in_ideal():
    grades, missing = target_grades([doc("X", "Find")], [
        {"key": "CommonModules/X/Module.bsl::Find", "grade": 3},
        {"key": "CommonModules/Q/Module.bsl::Gone", "grade": 3}])
    assert missing == [("CommonModules/Q/Module.bsl::Gone", 3)]
    keys = ["CommonModules/X/Module.bsl::Find#0"]
    assert ndcg(keys, grades) == 1.0
    assert ndcg(keys, grades, missing_grades=[3]) < 1.0
    assert ndcg(keys, {}, missing_grades=[3]) == 0.0


@pytest.fixture
def fake_corpus(monkeypatch, tmp_path):
    import bench.docs
    docs = [doc("X", "Find"), doc("Y", "Other")]
    monkeypatch.setattr(bench.docs, "load_corpus", lambda name, scope="default": docs)
    intents = tmp_path / "i.yaml"
    intents.write_text(
        "- {id: found, split: locked, en: find, targets: {c: [{key: CommonModules/X/Module.bsl::Find, grade: 3}]}}\n"
        "- {id: lost, split: locked, en: other, targets: {c: [{key: CommonModules/Q/Module.bsl::Gone, grade: 3}]}}\n",
        encoding="utf-8")
    return str(intents)


def run_main(monkeypatch, *args):
    monkeypatch.setattr(sys, "argv", ["evaluate", *args])
    evaluate.main()


def test_missing_target_fails(monkeypatch, capsys, fake_corpus):
    with pytest.raises(SystemExit) as e:
        run_main(monkeypatch, "--intents", fake_corpus, "--systems", "bm25")
    assert e.value.code not in (0, None)
    assert "lost/c: CommonModules/Q/Module.bsl::Gone" in capsys.readouterr().out


def test_allow_missing_keeps_intent_as_zero(monkeypatch, capsys, fake_corpus):
    run_main(monkeypatch, "--intents", fake_corpus, "--systems", "bm25", "--allow-missing")
    out = capsys.readouterr().out
    assert "Coverage: 1/2 targets found; 1 intent(s) with no target found, scored 0: lost/c" in out
    assert "en->en (n=2)" in out
    assert "| bm25 | 0.500 / 0.50 | 0.500 |" in out
