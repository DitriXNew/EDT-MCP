# SPDX-License-Identifier: AGPL-3.0-or-later
"""Build two local, batch-independent candidate graphs; never download models."""
import argparse
import random
import sys
from pathlib import Path
import onnx
from onnxruntime.quantization import CalibrationDataReader, QuantFormat, QuantType, quantize_static
from onnxruntime.quantization.matmul_nbits_quantizer import MatMulNBitsQuantizer
from transformers import AutoTokenizer

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("model_dir", type=Path)
p.add_argument("harness", type=Path)
p.add_argument("--candidate", choices=["weight", "static"], required=True)
a = p.parse_args()
source = a.model_dir / "model.onnx"
if a.candidate == "weight":
    q = MatMulNBitsQuantizer(str(source), bits=8, block_size=32, is_symmetric=True,
                            op_types_to_quantize=("MatMul",))
    q.process()
    q.model.save_model_to_file(str(a.model_dir / "model-weight8.onnx"), False)
else:
    sys.path.insert(0, str(a.harness))
    from bench.docs import load_corpus, embed_text
    rng = random.Random(20261207)
    docs = [embed_text(d, "pwsd") for corpus in ("jet", "irp")
            for d in rng.sample(load_corpus(corpus), 100)]
    tok = AutoTokenizer.from_pretrained(a.model_dir, local_files_only=True)

    class Reader(CalibrationDataReader):
        def __init__(self):
            self.items = iter(docs)
        def get_next(self):
            text = next(self.items, None)
            if text is None:
                return None
            encoded = tok("search_document: " + text, truncation=True,
                          max_length=512, return_tensors="np")
            return {k: encoded[k] for k in ("input_ids", "attention_mask")}

    model = onnx.load(source)
    constants = {i.name for i in model.graph.initializer}
    names = [n.name for n in model.graph.node if n.op_type == "MatMul" and n.input[1] in constants]
    print("calibration texts", len(docs), "constant MatMuls", len(names), flush=True)
    # Calibrator may create intermediate files in its temporary directory.
    import tempfile
    tempfile.tempdir = str(a.model_dir)
    quantize_static(source, a.model_dir / "model-static8.onnx", Reader(),
                    quant_format=QuantFormat.QDQ, nodes_to_quantize=names,
                    op_types_to_quantize=["MatMul"], per_channel=True, reduce_range=True,
                    activation_type=QuantType.QUInt8, weight_type=QuantType.QInt8)
