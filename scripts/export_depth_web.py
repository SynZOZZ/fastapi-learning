"""fp16 copy of the depth model for the web app (WebGPU). Checks it against the fp32 model."""
import sys, numpy as np, onnx
from onnxconverter_common import float16

src, dst = sys.argv[1], sys.argv[2]
m16 = float16.convert_float_to_float16(onnx.load(src), keep_io_types=True)
onnx.save(m16, dst)

H, W = 224, 168
rng = np.random.default_rng(0)
img = np.zeros((H, W, 3), np.float32) + 0.55; img[: H // 2] = 0.8
img += rng.normal(0, 0.03, img.shape).astype(np.float32)
mean = np.array([0.485, 0.456, 0.406], np.float32); std = np.array([0.229, 0.224, 0.225], np.float32)
x = ((img - mean) / std).transpose(2, 0, 1)[None].astype(np.float32)

import onnxruntime as ort
ref = ort.InferenceSession(src).run(None, {"pixel_values": x})[0]
try:
    out = ort.InferenceSession(dst).run(None, {"pixel_values": x})[0]
except Exception as e:
    print("ORT CPU cannot run fp16 (", str(e)[:120], ") -> onnx reference evaluator")
    from onnx.reference import ReferenceEvaluator
    out = ReferenceEvaluator(dst).run(None, {"pixel_values": x})[0]
d = np.abs(out.astype(np.float32) - ref)
print("fp16 vs fp32: mean %.3f m, max %.3f m, ref median %.2f m" % (d.mean(), d.max(), float(np.median(ref))))
assert np.isfinite(out).all() and d.mean() < 0.15, "fp16 model too far from fp32"
