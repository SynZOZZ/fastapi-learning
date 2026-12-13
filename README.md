# YOLO Sensor Cam (Android)

Real-time object detection (YOLOv8n, 80 COCO classes) on the phone camera, with live GPS,
gyroscope/orientation, accelerometer, compass, artificial horizon, harsh-motion events
and CSV logging. Runs fully offline — model and ONNX Runtime are bundled in the APK.

## Get the APK (no Android Studio needed)
1. Create a new GitHub repo and push this folder:
   ```
   git init && git add . && git commit -m "YOLO Sensor Cam"
   git branch -M main
   git remote add origin https://github.com/<you>/yolo-sensor-cam.git
   git push -u origin main
   ```
2. Open the repo → **Actions** → "Build APK" runs automatically (~5 min).
3. Open the finished run → download **YoloSensorCam-apk** (zip with the .apk).
4. Copy to the phone, allow "install unknown apps", install, grant Camera + Location.

## Or build locally
Open the folder in Android Studio (Hedgehog or newer) → let it sync → Build → Build APK(s).
Or with Gradle 8.7+ and Android SDK 34 installed: `gradle assembleRelease`.
APK: `app/build/outputs/apk/release/app-release.apk`.

## Structure
- `app/src/main/java/.../MainActivity.kt` — WebView shell, permissions, CSV save bridge
- `app/src/main/assets/www/index.html, app.js` — UI, YOLO pre/post-processing, sensors, logging
- `app/src/main/assets/www/yolov8n.onnx` — YOLOv8n exported at 416×416 (opset 12)
- `ort.webgpu.min.js` + `ort-wasm-simd-threaded.jsep.*` — onnxruntime-web 1.20.1 (WebGPU → WASM fallback)

## Swap in your own model
Train with Ultralytics, then: `yolo export model=best.pt format=onnx imgsz=416 opset=12`.
Replace `yolov8n.onnx`, edit `LABELS` (and `SZ` if you change imgsz) in `app.js`.

## CSV columns
time, event, lat, lon, acc_m, speed_kmh, gps_heading, compass, alpha, beta, gamma,
rot_a/b/g (°/s), acc_x/y/z, acc_mag (m/s²), det_count, detections (class:count;…).
Logged every 250 ms plus a `HARSH_MOTION` row when |accel| > 4 m/s² or rotation > 150 °/s.
Saved to `Downloads/YoloSensorCam/`.

## Debugging
Connect phone via USB → Chrome on PC → `chrome://inspect` → inspect the WebView.
