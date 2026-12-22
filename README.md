# NoorWayz (نور وايز) — vision assistant for blind users

Android app: the phone camera + YOLO11n speaks what is in front of the user (Arabic or English),
with direction and approximate distance, warns about vehicles and close obstacles,
records the day in 5-minute video segments for the family, and sends an SOS (SMS with location + call).

Download the latest APK: https://github.com/SynZOZZ/fastapi-learning/releases/download/latest-apk/NoorWayz.apk

## For the blind user
- Tap anywhere on the screen, or press **Volume Down**: describe everything in front.
- **Hold Volume Up for 2 seconds**: SOS → SMS with Google Maps location to the family + phone call.
- Automatic spoken warnings (with vibration) for cars, buses, motorcycles, bicycles within ~6 m and anything very close ahead.
- Phone worn on the chest (chest mount / lanyard), back camera facing forward.

## For the family (gear button, bottom corner)
- Language, speech speed, continuous narration on/off.
- Recording on/off, audio on/off, storage limit (oldest segments deleted automatically).
- Emergency name and phone number, test voice, test SOS.
- Black screen mode saves battery (camera keeps working).

## Recordings
- Videos: `Movies/NoorWayz/noorwayz_YYYY-MM-DD_HH-MM-SS.mp4` (5-minute segments).
- GPS + what was seen per second: `Download/NoorWayz/<same name>.csv`.
- Segments containing an alert (SOS, hard jolt/push/fall, 2+ people very close for 10 s+) are renamed `_ALERT`
  and are never auto-deleted.
- Tip: turn on Google Photos backup for the "NoorWayz" folder so the family can watch from their own phones.

## Performance (v3, tuned for Galaxy M52 / Snapdragon 778G)
- Camera + YOLO run natively: CameraX 640×480 analysis + ONNX Runtime Android (XNNPACK, 4 big cores).
- Recording uses CameraX + the hardware H.264 encoder (480p MP4 with audio), not JavaScript.
- Screen capped at 60 Hz, preview hidden in black-screen mode, detection slows down automatically when the phone gets hot.
- arm64-v8a only.

## Build
Push to the `yolo-apk` branch → GitHub Actions builds and publishes the APK to the `latest-apk` release.
Signed with `app/basira.keystore` (fixed key, so new builds install as updates).
