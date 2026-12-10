# SPDX-License-Identifier: AGPL-3.0-or-later
"""Convert an opset-17 ModernBERT graph to batch-independent int8 weights."""
import argparse
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper


def quantize_rowwise(source, output):
    model = onnx.load(source)
    if not any(op.domain == "" and op.version == 17 for op in model.opset_import):
        raise ValueError("expected opset 17")
    graph = model.graph
    weights = {w.name: w for w in graph.initializer}
    nodes = []
    new_weights = []
    replaced = set()

    def array(name, value):
        new_weights.append(numpy_helper.from_array(np.asarray(value), name))
        return name

    def node(op, inputs, out, **attrs):
        nodes.append(helper.make_node(op, inputs, [out], name=out, **attrs))

    lim = array("rowwise_limit", np.float32(127))
    eps = array("rowwise_eps", np.float32(1e-9))
    amin = array("rowwise_clip_min", np.float32(-127))
    amax = array("rowwise_clip_max", np.float32(127))
    off = array("rowwise_offset", np.float32(128))
    zp_a = array("rowwise_zero_a", np.uint8(128))
    zp_b = array("rowwise_zero_b", np.int8(0))
    matrices = 0
    for n in graph.node:
        if n.op_type == "MatMul" and n.input[1] in weights:
            a, b = n.input
            w = numpy_helper.to_array(weights[b])
            if w.ndim != 2 or w.dtype != np.float32:
                nodes.append(n)
                continue
            if b in replaced:
                raise ValueError(f"shared matrix not supported: {b}")
            matrices += 1
            # Reduced signed weight range avoids AVX2 U8xS8 pair saturation.
            scale = np.maximum(np.max(np.abs(w), axis=0) / 63, 1e-12).astype(np.float32)
            q = np.clip(np.round(w / scale), -63, 63).astype(np.int8)
            qb = array(b + "_int8", q)
            sb = array(b + "_scale", scale)
            replaced.add(b)
            o = n.output[0]
            # One symmetric activation scale per token row, never per batch.
            node("Abs", [a], o + "_abs")
            node("ReduceMax", [o + "_abs"], o + "_max", axes=[-1], keepdims=1)
            node("Div", [o + "_max", lim], o + "_s0")
            node("Max", [o + "_s0", eps], o + "_s")
            node("Div", [a, o + "_s"], o + "_scaled")
            node("Round", [o + "_scaled"], o + "_rounded")
            node("Clip", [o + "_rounded", amin, amax], o + "_clip")
            node("Add", [o + "_clip", off], o + "_u8f")
            node("Cast", [o + "_u8f"], o + "_u8", to=TensorProto.UINT8)
            node("MatMulInteger", [o + "_u8", qb, zp_a, zp_b], o + "_int")
            node("Cast", [o + "_int"], o + "_float", to=TensorProto.FLOAT)
            node("Mul", [o + "_s", sb], o + "_scale")
            node("Mul", [o + "_float", o + "_scale"], o)
        elif (n.op_type == "Gather" and n.input[0] in weights
              and len(weights[n.input[0]].dims) == 2
              and weights[n.input[0]].dims[0] > 50000):
            b, ids = n.input
            w = numpy_helper.to_array(weights[b])
            if b in replaced:
                raise ValueError(f"shared embedding matrix not supported: {b}")
            # Quantize embeddings rowwise; dequantize only the selected tokens.
            scale = np.maximum(np.max(np.abs(w), axis=1, keepdims=True) / 127, 1e-12).astype(np.float32)
            q = np.clip(np.round(w / scale), -127, 127).astype(np.int8)
            qb = array(b + "_int8", q)
            sb = array(b + "_scale", scale)
            replaced.add(b)
            o = n.output[0]
            node("Gather", [qb, ids], o + "_int", axis=0)
            node("Gather", [sb, ids], o + "_scale", axis=0)
            node("Cast", [o + "_int"], o + "_float", to=TensorProto.FLOAT)
            node("Mul", [o + "_float", o + "_scale"], o)
        else:
            nodes.append(n)
    if matrices == 0:
        raise ValueError("no constant MatMul weights found")
    used = {i for n in nodes for i in n.input}
    kept = [w for w in graph.initializer if w.name not in replaced or w.name in used]
    del graph.node[:]
    graph.node.extend(nodes)
    del graph.initializer[:]
    graph.initializer.extend(kept + [w for w in new_weights if w.name in used])
    onnx.checker.check_model(model)
    onnx.save(model, output)
    print("rowwise int8", matrices, Path(output).stat().st_size, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("source", type=Path)
    p.add_argument("output", type=Path)
    a = p.parse_args()
    quantize_rowwise(a.source, a.output)
