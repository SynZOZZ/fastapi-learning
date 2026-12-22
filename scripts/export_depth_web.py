"""Depth model for the web app (WebGPU): an fp16 copy (half the download) plus reference values.
The browser runs a fixed test pattern through the model it downloaded and compares the result with
these fp32 reference values; if the phone's GPU gets it wrong, the app switches to the fp32 model."""
import json, sys, numpy as np, onnx
from onnxconverter_common import float16
import onnxruntime as ort
src, dst, ref_json = sys.argv[1], sys.argv[2], sys.argv[3]
# 1) fold constants: the fixed-size position-embedding resize (bicubic) becomes a plain table
import os
folded = os.path.join(os.path.dirname(dst) or ".", "depth_fp32.onnx")
so = ort.SessionOptions(); so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
so.optimized_model_filepath = folded
ort.InferenceSession(src, so, providers=["CPUExecutionProvider"])
# 2) fp16 copy, keeping the remaining (bilinear) resize steps in fp32
onnx.save(float16.convert_float_to_float16(onnx.load(folded), keep_io_types=True,
                                           op_block_list=list(float16.DEFAULT_OP_BLOCK_LIST) + ["Resize"]), dst)

H, W = 224, 168
n = 3 * H * W
i = np.arange(n, dtype=np.int64)
x = (((i * 2654435761) % 1000) / 1000.0).astype(np.float32).reshape(1, 3, H, W) * 2 - 1   # same pattern in app.js
out = ort.InferenceSession(src).run(None, {"pixel_values": x})[0].reshape(-1)
q = H * W
idx = [int((k * 877) % q) for k in range(256)]
json.dump({"idx": idx, "val": [round(float(out[j]), 4) for j in idx]}, open(ref_json, "w"))
print("reference saved; fp32 range %.2f..%.2f m" % (out.min(), out.max()))
try:
    o16 = ort.InferenceSession(dst).run(None, {"pixel_values": x})[0].reshape(-1)
    print("fp16 on CPU: mean diff %.3f m" % float(np.abs(o16 - out).mean()))
except Exception as e:
    print("fp16 not runnable on CPU here (checked in the browser instead):", str(e)[:100])
