"""Export Depth Anything V2 (metric, indoor, small) to ONNX for Basira.
Gives distance in metres for every pixel, so walls, poles and any other obstacle can be found
even when YOLO has no name for them. Input 168x224 (portrait, multiples of 14)."""
import sys, numpy as np, torch
from transformers import AutoModelForDepthEstimation

OUT = sys.argv[1]
W, H = 168, 224
m = AutoModelForDepthEstimation.from_pretrained("depth-anything/Depth-Anything-V2-Metric-Indoor-Small-hf").eval()

class Wrap(torch.nn.Module):
    def __init__(s, m): super().__init__(); s.m = m
    def forward(s, x): return s.m(pixel_values=x).predicted_depth

w = Wrap(m)
x = torch.randn(1, 3, H, W)
with torch.no_grad():
    ref = w(x).numpy()
torch.onnx.export(w, x, OUT, opset_version=17, input_names=["pixel_values"], output_names=["depth"])

import onnxruntime as ort
s = ort.InferenceSession(OUT)
out = s.run(None, {"pixel_values": x.numpy()})[0]
print("onnx out", out.shape, "max diff vs torch", float(np.abs(out - ref).max()))

# sanity check on a synthetic corridor: near wall on top half, floor getting farther
img = np.zeros((H, W, 3), np.float32)
img[:] = 0.55
img[: H // 2] = 0.8
mean = np.array([0.485, 0.456, 0.406], np.float32); std = np.array([0.229, 0.224, 0.225], np.float32)
t = ((img - mean) / std).transpose(2, 0, 1)[None].astype(np.float32)
d = s.run(None, {"pixel_values": t})[0].reshape(H, W)
print("synthetic depth m: min %.2f median %.2f max %.2f" % (d.min(), np.median(d), d.max()))
assert out.size == H * W, "unexpected output size"
