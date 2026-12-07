"""Candidate embedding models for Phase 0A (card #1129, Phase 0A step 4).

Prompts are explicit strings, applied here, never left to a model's default prompt:
USER2's generic "query"/"document" prompts are empty, so its named prompts are spelled out.
"""
import json
from pathlib import Path

# Task instruction for instruction-tuned models (a 0A variable; the model's own default is the other arm).
TASK = ("Given a description of what a 1C:Enterprise developer needs, "
        "retrieve the existing BSL method that implements it")

MODELS = {
    "user2-1c": {
        "hf": "PruhaNLP/USER2-1C-code", "license": "apache-2.0", "pooling": "mean",
        "query": "search_query: ", "document": "search_document: ", "mrl": [768, 512, 384, 256, 128],
    },
    "user2-base": {  # the base USER2-1C-code was fine-tuned from: does the 1C fine-tune help?
        "hf": "deepvk/USER2-base", "license": "apache-2.0", "pooling": "mean",
        "query": "search_query: ", "document": "search_document: ", "mrl": [768, 512, 384, 256, 128],
    },
    "e5-small": {
        "hf": "intfloat/multilingual-e5-small", "license": "mit", "pooling": "mean",
        "query": "query: ", "document": "passage: ",
    },
    "e5-base": {
        "hf": "intfloat/multilingual-e5-base", "license": "mit", "pooling": "mean",
        "query": "query: ", "document": "passage: ",
    },
    "qwen3-0.6b": {
        "hf": "Qwen/Qwen3-Embedding-0.6B", "license": "apache-2.0", "pooling": "lasttoken",
        "query": f"Instruct: {TASK}\nQuery:", "document": "", "mrl": [1024, 512, 256],
        "tokenizer_kwargs": {"padding_side": "left"},
    },
    "f2llm-v2-0.6b": {
        "hf": "codefuse-ai/F2LLM-v2-0.6B", "license": "apache-2.0", "pooling": "lasttoken",
        "query": f"Instruct: {TASK}\nQuery: ", "document": "", "mrl": [1024, 512, 256, 128],
    },
    "f2llm-v2-80m": {
        "hf": "codefuse-ai/F2LLM-v2-80M", "license": "apache-2.0", "pooling": "lasttoken",
        "query": f"Instruct: {TASK}\nQuery: ", "document": "",
    },
    "c2llm-0.5b": {
        "hf": "codefuse-ai/C2LLM-0.5B", "license": "apache-2.0", "pooling": "pma (remote code)",
        "query": "Given a query from a web search, retrieve code that is helpful in addressing the query.\n",
        "document": "Retrieved Answer:", "trust_remote_code": True,
        "tokenizer_kwargs": {"padding_side": "left"},
    },
}


def parse(model_id):
    """'user2-1c@int8+len256' -> ('user2-1c', {'quant': 'int8', 'max_len': 256}); a bare id has no options."""
    base, _, opts = model_id.partition("@")
    if base not in MODELS:
        raise SystemExit(f"unknown model {base!r}; known: {', '.join(sorted(MODELS))}")
    out = {}
    for o in filter(None, opts.split("+")):
        if o == "int8":
            out["quant"] = "int8"
        elif o.startswith("len") and o[3:].isdigit():
            out["max_len"] = int(o[3:])
        elif o.startswith("b") and o[1:].isdigit():
            # Document batch size: @int8 quantizes activations per batch, so b1 makes a vector depend on its text only.
            out["batch"] = int(o[1:])
        else:
            raise SystemExit(f"unknown model option {o!r} (int8, lenN, bN)")
    return base, out


def snapshot(hf_id, download=False):
    """Local snapshot directory of a Hub model; its name is the resolved commit hash.

    The cached snapshot wins: the Hub is asked only when nothing is cached and download is True."""
    from huggingface_hub import snapshot_download
    from huggingface_hub.errors import LocalEntryNotFoundError

    try:
        return Path(snapshot_download(hf_id, local_files_only=True))
    except LocalEntryNotFoundError:
        if not download:
            raise
        return Path(snapshot_download(hf_id))


def fingerprint(model_id, max_seq_length=512, download=False):
    """Everything that decides a document vector except the text, read without loading weights.

    Raises huggingface_hub's LocalEntryNotFoundError when the model is not cached and download is False."""
    import sentence_transformers
    import torch

    base, opts = parse(model_id)
    spec = MODELS[base]
    snap = snapshot(spec["hf"], download)
    tok_cfg = snap / "tokenizer_config.json"
    limit = json.loads(tok_cfg.read_text(encoding="utf-8")).get("model_max_length") if tok_cfg.exists() else None
    max_len = opts.get("max_len", max_seq_length)
    if isinstance(limit, int) and limit < 10 ** 6:
        max_len = min(max_len, limit)
    return {
        "hf": spec["hf"], "revision": snap.name, "document_prompt": spec["document"], "max_seq_length": max_len,
        "quant": opts.get("quant", "none"), "torch": torch.__version__,
        "sentence_transformers": sentence_transformers.__version__,
        **({"batch": opts["batch"]} if "batch" in opts else {}),
    }


def load(model_id, max_seq_length=512):
    """(model, spec, fingerprint); the model is loaded from exactly the fingerprinted snapshot."""
    from sentence_transformers import SentenceTransformer

    base, opts = parse(model_id)
    spec = MODELS[base]
    fp = fingerprint(model_id, max_seq_length, download=True)
    import torch

    m = SentenceTransformer(
        str(snapshot(spec["hf"])), device="cpu",
        model_kwargs={"dtype": torch.float32},  # some configs default to bf16: slow and lossy on CPU
        trust_remote_code=spec.get("trust_remote_code", False),
        tokenizer_kwargs=spec.get("tokenizer_kwargs"),
    )
    m.max_seq_length = fp["max_seq_length"]
    if m.max_seq_length != fp["max_seq_length"]:
        raise SystemExit(f"{model_id}: max_seq_length {m.max_seq_length} != fingerprint {fp['max_seq_length']}")
    if opts.get("quant") == "int8":
        # Dynamic int8 on Linear layers: a CPU stand-in for an ONNX int8 export, for quality and rough speed.
        m = torch.ao.quantization.quantize_dynamic(m, {torch.nn.Linear}, dtype=torch.qint8)
    return m, spec, fp
