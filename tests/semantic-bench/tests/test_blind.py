import json

from bench.blind import load_answers, top_unique


def test_top_five_distinct_answers():
    keys = ["a::A", "A::a", "b::B", "c::C", "b::B", "d::D", "e::E", "f::F"]
    assert top_unique(keys) == ["a::A", "b::B", "c::C", "d::D", "e::E"]


def test_malformed_answers_are_reported(tmp_path):
    p = tmp_path / "answers.json"
    p.write_text(json.dumps({"i1": ["m.bsl::A", 7, "no separator"], "i2": "m.bsl::B", "zz": []}), encoding="utf-8")
    answers, problems = load_answers([p], {"i1", "i2"})
    assert answers == {"i1": ["m.bsl::A"], "zz": []}
    assert len(problems) == 4
    assert any("i2: not a list" in x for x in problems)
    assert any("zz: unknown intent id" in x for x in problems)
