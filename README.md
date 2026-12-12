# Rider Assist: Autonomous Road Anomaly Detection for Two-Wheelers

B.Tech project, Electronics & Communication Engineering, Delhi Technological University (2026).
Team: Divyansh Kulshrestha, Harsh Vats, Daksh Kawatra. Supervisor: Prof. S. Indu.

Rider Assist is an Android app that turns a handlebar-mounted phone into a basic driver-assistance
and accident-alert system for motorcycles and scooters. Everything runs on the phone: no server,
no extra hardware.

![Rider Assist on a ride in Delhi: vehicle warning with sign panel, pothole warning, crack detection](docs/images/ride.jpg)

## Features

| Module | What it does |
|---|---|
| **1. Potholes and cracks** | YOLO11n trained on RDD2022 detects potholes and three crack types; warns when a pothole is in the riding path (2 of 3 frames). |
| **2. Road signs under occlusion** | Five groups of Indian signs (regulatory, warning, hospital, school, speed limit), trained with realistic-size copy-paste and tested with 25% and 50% of each sign hidden. |
| **3. Vehicle distance and TTC** | Monocular distance (vehicle width + ground plane), alpha-beta tracking, time-to-collision warnings. |
| **4. Crash detection** | Impact > 2 g, then a lasting tilt, a GPS speed drop and stillness; 20 s cancel countdown, then an SMS with a Maps link to 1–3 contacts. A test mode allows safe demos. |
| **Camera–IMU fusion** | A pothole the camera sees is *confirmed* when the accelerometer feels the jolt, graded by severity and saved to a KML map. Jolts the camera missed are reported too. |

Every ride is saved with sensor logs, detections, a crash log explaining each decision, a pothole
map and photos of key moments, and can be shared as a ZIP.

<p align="center">
  <img src="docs/images/crash_countdown.jpg" width="230" alt="Crash countdown screen">
  &nbsp;&nbsp;
  <img src="docs/images/fusion_timeline.png" width="560" alt="Camera sightings confirmed by an IMU jolt">
</p>

## Results

Measured on held-out test sets and on a Samsung Galaxy S23 FE (Exynos 2200, Android 16).

| | Result |
|---|---|
| Road damage, mAP@0.5 (shared model, all countries / India) | 0.529 / 0.313 |
| Signs at realistic size, mAP@0.5 (clear / 25% / 50% covered) | 0.906 / 0.802 / 0.443 |
| On-phone throughput (road model every frame, vehicle model every 2nd) | about 11 FPS |
| Road model inference on GPU (median) | 51–53 ms |
| Automated tests (fusion + crash rule) | 23 / 23 pass |

![Sign detection under occlusion](docs/images/signs_occlusion.png)

Full numbers: [`eval/results/`](eval/results). Every design choice and threshold is explained in the
[decision log](docs/decisions.md).

## Architecture

![System architecture](docs/images/architecture.png)

## Repository layout

| Folder | Contents |
|---|---|
| [`app/`](app) | Android app (Kotlin, CameraX, LiteRT). One package per module: `pipeline`, `signs`, `distance`, `accident`, `fusion`, plus `detect`, `sensors`, `ride`, `home`, `emergency`, `ui`. |
| [`detector/`](detector) | Data preparation, Kaggle training notebooks and LiteRT export (Python, Ultralytics YOLO11). |
| [`eval/`](eval) | Results, ride replay (`analyze_ride.py`), fusion reference (`fusion.py`), distance calibration, Kotlin tests. |
| [`docs/`](docs) | Decision log and the Android setup and test guide. |
| [`data/`](data) | Not stored in git; see `data/README.md`. |

## Build and run

1. **Get the models.** Model files are not in the repo (RDD2022 is CC BY-SA 4.0). Train with
   `detector/kaggle_train_shared.ipynb` and export with `detector/kaggle_export.ipynb` or
   `detector/export_tflite.py`; for vehicles, export COCO-pretrained YOLO11n the same way.
2. Copy them to `app/rider/src/main/assets/` as `detector.tflite` and `vehicle.tflite`.
3. Open the `app/` folder in Android Studio (JDK 17), connect a phone (Android 8.0+) and press Run.
4. On first launch, enter your name and 1–3 emergency contacts, and grant camera, location and SMS.

Details: [`app/README.md`](app/README.md), [`detector/README.md`](detector/README.md).

To run the automated tests: `bash eval/kotlin_tests/run.sh`. To replay a recorded ride:
`python eval/analyze_ride.py <ride folder>`.

## Limitations

- Road-damage accuracy on Indian roads is moderate (mAP@0.5 0.313).
- Vehicle distance is not calibrated; distances and TTC are approximate.
- Occlusion results use synthetic occlusion.
- The crash rule depends on GPS speed and was validated with test mode, synthetic scenarios and
  indoor drop tests, not real crashes.
- Tested on one phone model.

## Acknowledgements and licences

Code: MIT licence (see [`LICENSE`](LICENSE)). Datasets keep their own licences:
[RDD2022](https://arxiv.org/abs/2209.08538) (CC BY-SA 4.0) and Indian Traffic SignBoards on
Roboflow Universe (MIT). Built with [Ultralytics YOLO11](https://github.com/ultralytics/ultralytics)
(AGPL-3.0), [LiteRT](https://ai.google.dev/edge/litert) and
[CameraX](https://developer.android.com/media/camera/camerax).
