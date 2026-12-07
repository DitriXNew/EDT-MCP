# Semantic-search benchmark (Phase 0A, #1129)

Offline relevance benchmark for semantic search over BSL methods: which embedding model, which
document text, and whether vectors beat keyword search. The design and the frozen decision rules
are in the #1129 design card.

Configuration sources and everything derived from them (`out/`, `cache/`) stay local and are never
committed.

## Setup

```
uv venv .venv --python 3.12
uv pip install -r requirements.txt
```

## Run

```
# 1. Extract one document per method (EDT project or Designer XML dump)
python -m bench.extract <configuration-root> jet          # --bodies also writes method bodies

# 2. Embed (vectors are cached per corpus/model/scope/variant)
python -m bench.embed --corpus jet --model user2-1c

# 3. Score
python -m bench.evaluate --intents intents/jet.yaml \
    --systems bm25,user2-1c,pin:user2-1c,hybrid:user2-1c,e5-small
```

Systems: `bm25`, `bm25body` (header + exported body, needs `--bodies`), a model id from
`bench/models.py` (optionally `@int8`, `@lenN`), `hybrid:<model>` (RRF of BM25 and dense),
`hybridbody:<model>`, `pin:<system>` (exact-name pinning in front). `--dim 256` truncates MRL models.
`--variant` picks the document text: p = call path, w = name split into words, s = signature,
d = description, a = parameters section (default `pwsd`).

Intent files: `intents/<corpus>.yaml`; targets are `module/path.bsl::MethodName` with a grade 1..3.

## Intent sets

- `intents/jet.yaml`: the 33-intent pilot (not blind).
- `intents/en.yaml` (Jet + IRP) and `intents/erp.yaml`: 100 locked intents, difficulty 1..3, each with a Russian and an
  English query. Goldens were written with the code open and cross-checked by a blind annotator:
  `python -m bench.blind export intents/erp.yaml` writes question-only batches, and
  `python -m bench.blind compare intents/erp.yaml out/blind/answers-*.json` lists the disagreements.
- `python -m bench.find <corpus> <regex...>` browses a corpus while writing intents.
