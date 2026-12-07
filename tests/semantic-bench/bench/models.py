"""Candidate embedding models for Phase 0A (card #1129, Phase 0A step 4).

Prompts are explicit strings, applied here, never left to a model's default prompt:
USER2's generic "query"/"document" prompts are empty, so its named prompts are spelled out.
"""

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
        else:
            raise SystemExit(f"unknown model option {o!r} (int8, lenN)")
    return base, out


def load(model_id, max_seq_length=512):
    from sentence_transformers import SentenceTransformer

    base, opts = parse(model_id)
    spec = MODELS[base]
    max_seq_length = opts.get("max_len", max_seq_length)
    import torch

    m = SentenceTransformer(
        spec["hf"], device="cpu",
        model_kwargs={"dtype": torch.float32},  # some configs default to bf16: slow and lossy on CPU
        trust_remote_code=spec.get("trust_remote_code", False),
        tokenizer_kwargs=spec.get("tokenizer_kwargs"),
    )
    m.max_seq_length = max_seq_length
    if opts.get("quant") == "int8":
        # Dynamic int8 on Linear layers: a CPU stand-in for an ONNX int8 export, for quality and rough speed.
        m = torch.ao.quantization.quantize_dynamic(m, {torch.nn.Linear}, dtype=torch.qint8)
    return m, spec
