# Android app (Kotlin): Rider Assist

Gradle project root is this folder (`app/`); the app module is `rider/`.

## Build and run

1. Install Android Studio (recent stable). Open the `app/` folder (not the repo root).
2. If Studio asks to create or update the Gradle wrapper, accept. The plugin versions in
   `build.gradle.kts` are a starting point; accept Studio's suggested upgrades if the sync fails.
   JDK 17 is required.
3. Copy the trained model to `rider/src/main/assets/detector.tflite`
   (output of `detector/export_tflite.py`: a float32 LiteRT model, ~10.7 MB for YOLO11n).
   Current Ultralytics exports take input `[1, 3, 640, 640]` (channels first); the app reads the
   layout from the model, so older `[1, 640, 640, 3]` exports also work.
4. Enable USB debugging on the test phone, connect it, and press Run.

4b. For Module 3, also copy `vehicle.tflite` (COCO-pretrained YOLO11n, exported with the same
   script; `vehicle_labels.txt` is already in assets) and, once calibrated, `distance_calib.json`.

Without a model the app still starts and shows a message; sensors and recording still work.

## What it does today

- **Home screen**: ready checks (contacts, permissions, models, calibration, storage), **Start Ride**,
  lifetime totals, and the last rides with key-moment photos, Share data / Keep / Delete.
- **Setup (required before the first ride)**: rider name, 1-3 emergency contacts, test SMS, and an
  explanation of each permission.
- **Ride screen** (opens with Start Ride, closes with **End Ride** or Back): rear camera with detection
  boxes (CameraX + LiteRT, GPU if available). Every ride automatically saves IMU (~50 Hz), GPS (1 Hz),
  detections, vehicle tracks, pothole fusion events, a pothole map (KML), a summary, and **photos of
  key moments** into `Android/data/dtu.rider/files/rides/ride_<time>/`. The 10 newest rides are kept;
  rides with a crash alert are locked until deleted. A summary is shown when the ride ends.
- **Key moments (no video)**: a photo of each confirmed pothole (best sighting before the jolt), each
  close-vehicle warning, and the 15 s before a crash countdown (`moments/`, `moments.csv`).
- **Potholes (Module 1)**: warning when a pothole sits in the dashed path zone in 2 of the last 3 frames.
- **Pothole fusion**: a sighting is confirmed when the IMU feels the jolt; confirmed potholes get a
  severity and go on the ride's map (`docs/decisions.md` #28).
- **Road signs (Module 2)**: a sign seen in 2 of 3 frames is announced and listed in a green panel
  with its approximate distance until GPS shows the rider has passed it.
- **Vehicles (Module 3)**: COCO-pretrained detector on every 2nd frame; tracked with distance and
  time-to-collision; "VEHICLE AHEAD" for TTC < 3 s or closer than 5 m while closing.
- **Crash (Module 4)**: an impact (> 2 g, including short spikes between logged samples) followed by
  tilt (> 50° from the phone's position just before the impact, held 1 s), a GPS speed drop
  (from >= 15 km/h to <= 5 km/h) and stillness. Then a 20 s cancel countdown (tap the red banner) and
  an SMS with a map link to every contact; fusion adds "after hitting a pothole" when relevant.
  Every impact is logged to `crash_log.csv` with which checks passed. **Crash test mode** (home screen)
  skips the speed check for safe demos and marks the SMS TEST. The rule is plain Kotlin
  (`accident/CrashRule.kt`), mirrored in `eval/analyze_ride.py` and tested in `eval/kotlin_tests/`.
  Sensors start before the models load, so crash detection is on from the first second of a ride.
- **Snap**: saves the exact analysed frame to **Pictures/RiderAssist/** (for distance calibration).
- **Portrait or landscape**: follows the phone's rotation without restarting the camera.

## Packages (`rider/src/main/java/dtu/rider/`)

- `pipeline/`: frame scheduler, pothole warning logic
- `detect/`: YOLO TFLite wrapper (letterbox, decode, NMS)
- `ui/`: overlay drawing
- `alerts/`: priority alert queue with cooldown and beep
- `sensors/`: IMU + GPS streaming and CSV recording
- `accident/`: crash rule
- `signs/`: sign panel and GPS-based removal
- `home/`: home screen, setup screen, permission list
- `ride/`: ride folder storage (keep 10, locks), per-ride counters, summary and totals, key-moment photos
- `fusion/`: camera + IMU pothole fusion (pure Kotlin, tested in `eval/kotlin_tests/`)
- `emergency/`: rider profile (name, 1-3 contacts) and crash SMS
- `distance/`: distance estimate (mirror of `eval/distance_model.py`), vehicle tracker
  (alpha-beta smoothing of distance and closing speed), collision warning
- Signs and vehicle distance plug into `FrameScheduler` once their models exist.

## Runtime

LiteRT 1.4.2 (`com.google.ai.edge.litert:litert` + `litert-gpu`), the renamed TensorFlow Lite with
the same `org.tensorflow.lite.Interpreter` API. The GPU delegate is tried first and the app falls
back to CPU if it fails. If the model will not load ("unsupported op"), switch to `litert:2.3.0`
(Interpreter is CPU-only there) and remove `litert-gpu`.

The app's letterbox + decode + NMS was checked against Ultralytics on the same padded image:
identical boxes, classes and scores.

## Not compiled yet

This code was written without an Android SDK to hand. Expect a few fixes on the first build;
paste any build errors back so they can be fixed in the repo.
