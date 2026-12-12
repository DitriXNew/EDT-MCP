# SPDX-License-Identifier: AGPL-3.0-or-later
"""Export a local ModernBERT sentence-transformer to self-contained ONNX."""
import argparse
import json
import hashlib
import importlib.metadata
import shutil
from pathlib import Path

import torch
from transformers import AutoModel, AutoTokenizer
from onnxruntime.quantization import quantize_dynamic, QuantType
from quantize_rowwise import quantize_rowwise


class Transformer(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model
        self.window = model.config.sliding_window

    def forward(self, input_ids, attention_mask):
        # Explicit masks avoid tracing the transformers masking dispatch.
        positions = torch.arange(input_ids.shape[1], device=input_ids.device)
        valid = attention_mask[:, None, None, :] != 0
        local = (positions[:, None] - positions[None, :]).abs() <= self.window
        minimum = torch.finfo(torch.float32).min
        masks = {
            "full_attention": torch.where(valid, 0.0, minimum),
            "sliding_attention": torch.where(valid & local, 0.0, minimum),
        }
        return self.model(input_ids=input_ids, attention_mask=masks).last_hidden_state


def write_manifest(output, source_id, revision, fp16=False):
    files = {}
    for path in sorted(output.rglob("*")):
        if path.is_file() and path.name != "export_manifest.json":
            with path.open("rb") as f:
                digest = hashlib.file_digest(f, "sha256").hexdigest()
            files[path.relative_to(output).as_posix()] = {
                "sha256": digest, "size": path.stat().st_size}
    manifest = {
        "source": source_id, "revision": revision,
        "opset": 17,
        "quantization": "rowwise symmetric U8 activations, reduced-range per-column signed int8 MatMul weights, rowwise signed int8 embedding weights",
        **({"fp16": "model-fp16.onnx: onnxruntime.transformers.float16.convert_float_to_float16("
                    "model.onnx, keep_io_types=True); for DirectML, where the int8 graph fails"} if fp16 else {}),
        "packages": {name: importlib.metadata.version(name) for name in
                     ("torch", "transformers", "onnx", "onnxruntime", "tokenizers")},
        "files": files,
    }
    (output / "export_manifest.json").write_text(
        json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("source", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--source-id", default="local snapshot")
    p.add_argument("--revision", help="pinned source revision; defaults to snapshot directory name")
    p.add_argument("--fp16", action="store_true",
                   help="also write model-fp16.onnx, the graph GPU (DirectML) indexing runs")
    p.add_argument("--dynamic-baseline", action="store_true",
                   help="also generate the experimental per-tensor activation baseline")
    a = p.parse_args()
    torch.set_num_threads(4)
    a.output.mkdir(parents=True, exist_ok=True)
    tokenizer = AutoTokenizer.from_pretrained(a.source, local_files_only=True)
    tokenizer.save_pretrained(a.output)
    (a.output / "special_tokens_map.json").write_text(
        json.dumps(tokenizer.special_tokens_map, ensure_ascii=False), encoding="utf-8")
    for name in ("config.json", "modules.json", "config_sentence_transformers.json",
                 "sentence_bert_config.json", "1_Pooling/config.json"):
        dest = a.output / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(a.source / name, dest)
    model = AutoModel.from_pretrained(a.source, local_files_only=True,
                                     attn_implementation="eager").eval()
    model.config.compile_model = False
    batch = tokenizer(["search_document: Procedure Example()", "search_query: value"],
                      padding=True, return_tensors="pt")
    fp32 = a.output / "model.onnx"
    with torch.no_grad():
        torch.onnx.export(
            Transformer(model), (batch.input_ids, batch.attention_mask), str(fp32),
            input_names=["input_ids", "attention_mask"], output_names=["last_hidden_state"],
            dynamic_axes={key: {0: "batch", 1: "sequence"}
                          for key in ("input_ids", "attention_mask", "last_hidden_state")},
            opset_version=17, dynamo=False)
    print("FP32 exported", fp32.stat().st_size, flush=True)
    quantize_rowwise(fp32, a.output / "model-int8.onnx")
    if a.fp16:
        import onnx
        from onnxruntime.transformers.float16 import convert_float_to_float16
        onnx.save(convert_float_to_float16(onnx.load(str(fp32)), keep_io_types=True),
                  str(a.output / "model-fp16.onnx"))
        print("FP16 exported", (a.output / "model-fp16.onnx").stat().st_size, flush=True)
    if a.dynamic_baseline:
        # Full-range per-tensor baseline for reproducing drift/quality measurements.
        quantize_dynamic(str(fp32), str(a.output / "model-int8-dynamic.onnx"),
                         weight_type=QuantType.QInt8, per_channel=True,
                         op_types_to_quantize=["MatMul", "Gather"],
                         extra_options={"MatMulConstBOnly": True})
    write_manifest(a.output, a.source_id, a.revision or a.source.name, a.fp16)


if __name__ == "__main__":
    main()
