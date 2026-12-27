#!/usr/bin/env python3
"""Build a tiny (<2KB) ONNX classifier for mastering quality triage (zero training RAM)."""
import os
import numpy as np
import onnx
from onnx import helper, TensorProto

W = np.zeros((40, 3), dtype=np.float32)
b = np.array([-2.0, -4.2, -1.2], dtype=np.float32)
W[32, 0] = 5.5
W[32, 1] = -6.5
W[36, 2] = 14.0
W[35, 2] = -4.0

graph = helper.make_graph([
    helper.make_node("MatMul", ["features", "W"], ["mm"]),
    helper.make_node("Add", ["mm", "B"], ["logits"]),
    helper.make_node("Softmax", ["logits"], ["probabilities"], axis=1),
], "nekoaudio_quality_tiny", [helper.make_tensor_value_info("features", TensorProto.FLOAT, [1, 40])],
   [helper.make_tensor_value_info("probabilities", TensorProto.FLOAT, [1, 3])],
   initializer=[
       helper.make_tensor("W", TensorProto.FLOAT, W.shape, W.flatten().tolist()),
       helper.make_tensor("B", TensorProto.FLOAT, b.shape, b.tolist()),
   ])
model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 13)], producer_name="nekoaudio")
model.ir_version = 8
onnx.checker.check_model(model)
out = os.path.join(os.path.dirname(__file__), "../app/src/main/assets/nekoaudio_quality.onnx")
onnx.save(model, out)
print("Wrote tiny model:", out, os.path.getsize(out), "bytes")
