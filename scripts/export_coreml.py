"""Build the CoreML models for the NoorWayz iPhone app (run on macOS: needs xcrun coremlcompiler).
  - yolo11s: object names, 416 px, with NMS, fp16 → Neural Engine
  - depth:   Depth Anything V2 metric (indoor, small), 168x224 portrait, metres per pixel.
             Only used on iPhones without LiDAR; Pro iPhones use the LiDAR sensor instead.
Output: <out>/yolo11s.mlmodelc and <out>/depth.mlmodelc"""
import os, shutil, subprocess, sys, tempfile

OUT = os.path.abspath(sys.argv[1])
os.makedirs(OUT, exist_ok=True)
TMP = tempfile.mkdtemp()


def compile_pkg(pkg, name):
    subprocess.run(["xcrun", "coremlcompiler", "compile", pkg, TMP], check=True)
    src = os.path.join(TMP, os.path.splitext(os.path.basename(pkg))[0] + ".mlmodelc")
    dst = os.path.join(OUT, name + ".mlmodelc")
    shutil.rmtree(dst, ignore_errors=True)
    shutil.move(src, dst)
    print("compiled", dst)


# ---------- YOLO11s ----------
from ultralytics import YOLO
os.chdir(TMP)
pkg = YOLO("yolo11s.pt").export(format="coreml", imgsz=416, nms=True, half=True)
compile_pkg(str(pkg), "yolo11s")

# ---------- Depth Anything V2 metric ----------
try:
    import numpy as np, torch, coremltools as ct
    from PIL import Image
    from transformers import AutoModelForDepthEstimation

    W, H = 168, 224
    m = AutoModelForDepthEstimation.from_pretrained("depth-anything/Depth-Anything-V2-Metric-Indoor-Small-hf").eval()
    emb = m.backbone.embeddings
    n = (H // 14) * (W // 14)
    with torch.no_grad():   # freeze the resized position embeddings (avoids bicubic resize in CoreML)
        pe = emb.interpolate_pos_encoding(torch.zeros(1, n + 1, emb.position_embeddings.shape[-1]), H, W).detach().clone()
    emb.interpolate_pos_encoding = lambda e, h, w: pe

    class Wrap(torch.nn.Module):
        def __init__(s, m):
            super().__init__(); s.m = m
            s.register_buffer("mean", torch.tensor([0.485, 0.456, 0.406]).view(1, 3, 1, 1))
            s.register_buffer("std", torch.tensor([0.229, 0.224, 0.225]).view(1, 3, 1, 1))
        def forward(s, x):
            return s.m(pixel_values=(x - s.mean) / s.std).predicted_depth

    w = Wrap(m).eval()
    x = torch.rand(1, 3, H, W)
    with torch.no_grad():
        ref = w(x).numpy()
        tr = torch.jit.trace(w, x)
    ml = ct.convert(tr, inputs=[ct.ImageType(name="image", shape=(1, 3, H, W), scale=1 / 255.0, color_layout=ct.colorlayout.RGB)],
                    outputs=[ct.TensorType(name="depth")], convert_to="mlprogram",
                    minimum_deployment_target=ct.target.iOS16, compute_precision=ct.precision.FLOAT16)
    p = os.path.join(TMP, "depth.mlpackage"); ml.save(p)
    img = Image.fromarray((x[0].permute(1, 2, 0).numpy() * 255).astype("uint8"))
    out = ml.predict({"image": img})["depth"]
    print("depth coreml out", out.shape, "mean abs diff vs torch %.3f m" % float(np.abs(out.reshape(ref.shape) - ref).mean()))
    compile_pkg(p, "depth")
except Exception as e:  # the app still works without it (LiDAR iPhones don't need it)
    print("DEPTH EXPORT FAILED:", repr(e))
print(os.listdir(OUT))
