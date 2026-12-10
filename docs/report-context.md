# Report context for the AI writing assistant (for Daksh)

Last updated: 9 Dec 2026. Final submission: **14 Dec 2026**.

**How to use this file (Daksh):** paste everything below the line into your AI assistant as the first
message, then ask it to write the report chapter by chapter. When new results arrive (real ride,
distance calibration, crash tests), Divyansh will update the "Results still to come" section; paste the
updated section in and ask the assistant to fill the matching `[TBD]` places. The repo is the source
of truth: `docs/decisions.md` (all design decisions, numbered), `eval/results/` (model results), and
the READMEs.

---

## 1. Your task and the rules you must follow

You are helping write the **final B.Tech project report** for the project below, for the Department of
Electronics & Communication Engineering, Delhi Technological University (DTU). Write in formal academic
English, in the structure given in section 3.

Rules, in order of importance:

1. **Use only the facts in this document** (and anything Daksh gives you later). Do not invent results,
   numbers, dataset sizes, FPS figures, accuracy values, user studies, battery figures or test outcomes.
   Where a number is not given here, write `[TBD: what is needed]` and move on.
2. **Never invent references.** Every citation must be a real, verifiable publication or web page.
   Section 11 lists references the team has confirmed or should verify. If you want to cite something
   else, write `[CITATION NEEDED: topic]` instead of guessing authors, titles, venues or years.
3. **Do not attribute quotes or claims to real people** unless they come from a cited source.
4. **Report honestly**, including weaknesses (section 9). Examiners value a clear limitation more than
   an inflated claim. Do not describe planned work as done.
5. Keep thresholds and design choices **exactly** as stated here; they match the code.
6. Do not copy text from the sample reports. They show the expected structure only.
7. Use "we" for the team. Name the app **Rider Assist** (its in-app name).
8. Numbers: give units, say which data set (validation or test) a metric comes from, and say "approximately"
   where the source does.

## 2. Project at a glance

- **Title:** Autonomous Road Anomaly Detection for Two-Wheelers
- **Team:** Divyansh Kulshrestha, Harsh Vats, Daksh Kawatra `[TBD: roll numbers]`
- **Supervisor:** Prof. S. Indu, Professor, Department of Electronics & Communication Engineering, DTU
- **Degree / dept:** B.Tech, Electronics & Communication Engineering, DTU
- **Timeline:** mid-term review 29–30 Nov 2026; final submission 14 Dec 2026
- **Code:** https://github.com/divyanshkulshrestha23/road-anomaly-detection (public; trained model files
  are not published, see section 8)
- **One-line summary:** an Android app for a phone mounted on a two-wheeler that, entirely on the phone,
  detects potholes and road cracks, recognises Indian road signs (including partly hidden ones),
  estimates the distance and time-to-collision of vehicles ahead, detects crashes and sends an emergency
  SMS with location, and confirms potholes by combining what the camera sees with the jolt the phone's
  motion sensor feels.

### Problem and motivation (facts to build on; add statistics only with real citations)
- Two-wheelers dominate personal transport in India and account for a large share of road deaths
  `[CITATION NEEDED: MoRTH "Road Accidents in India" latest edition, two-wheeler share]`.
- Commercial driver-assistance systems (ADAS) target cars and use dedicated radar, lidar or cameras;
  two-wheelers rarely have any. A smartphone already has a camera, GPU, accelerometer, gyroscope, GPS
  and SMS, so it can provide basic assistance at no extra hardware cost.
- Indian roads have potholes, varied signage that is often partly hidden by trees, posters or vehicles,
  and mixed traffic; a crashed rider may be alone and unable to call for help.

### Objectives (the four modules plus the integration)
1. **Module 1, pothole and crack detection** from the camera, with a warning when a pothole is in the
   rider's path.
2. **Module 2, road sign recognition**, robust to partial occlusion, with the sign shown until the rider
   passes it.
3. **Module 3, driving assistance:** distance, closing speed and time-to-collision (TTC) of vehicles ahead,
   with a warning.
4. **Module 4, accident detection:** a multi-signal crash rule, a cancel countdown, then an SMS with a map
   link to 1–3 emergency contacts.
5. **Integration:** one Android app running all modules in real time on a mid-range phone, recording
   every ride as evidence; plus **camera–IMU fusion** that confirms potholes (main novel contribution).

## 3. Report structure to follow (DTU format, as in the sample reports)

Front matter: title page; Candidate's Declaration; Certificate (supervisor); Abstract (about 250–300
words, with keywords); Acknowledgement; Contents; List of Figures; List of Tables; List of Abbreviations.

1. **Introduction:** background and motivation, problem statement, objectives, scope, organisation of
   the report.
2. **Literature review:** object detection and YOLO; road damage detection (RDD2022 and the CRDDC
   challenge); traffic sign detection and occlusion; monocular distance estimation and TTC; smartphone
   IMU crash detection for two-wheelers; on-device inference (LiteRT/TFLite, GPU delegate); summary and
   research gap. Every claim about prior work needs a real citation.
3. **System architecture and design:** overall architecture (section 4 below), threading, data flow,
   module interfaces, storage.
4. **Methodology:** datasets and preparation, training, export, each module's algorithm (section 5),
   cross-modal fusion (section 6), crash rule (section 5.4).
5. **Android application:** screens and user flow, ride recording, key-moment photos, emergency SMS,
   permissions, privacy (section 7).
6. **Results and discussion:** model results (section 8), phone performance, fusion results, crash tests,
   distance calibration; discussion of each.
7. **Challenges and solutions** (section 10).
8. **Conclusion, limitations and future work** (section 9).
References; Appendices (configuration tables, thresholds, sample SMS, file formats, test procedure).

Suggested figures `[TBD: Daksh/Divyansh to supply images]`: system architecture block diagram; data
pipeline (training to phone); screenshots (home, setup, ride screen with boxes, crash countdown, ride
summary); sample key-moment photos (confirmed pothole, close vehicle, crash pre-frames); occlusion
examples (clear, 25%, 50%); mAP-vs-occlusion bar chart; pothole map (KML) of a ride; crash rule state
diagram; fusion timing diagram (sighting window, jolt, confirmation).

## 4. System architecture

- **Hardware:** one Android phone on the handlebar mount, rear camera facing the road. No external
  sensors. Test phone: **Samsung Galaxy S23 FE (SM-S711B), Exynos 2200 SoC, Android 16 (API 36)**.
- **Software stack:** Kotlin; CameraX 1.3.4 (preview + image analysis, RGBA frames, keep-only-latest
  back-pressure); LiteRT 1.4.2 (TensorFlow Lite interpreter) with GPU delegate and automatic CPU
  fallback; minSdk 26 (Android 8.0), compileSdk 34; Android Gradle Plugin 8.5.2, Gradle 8.7.
- **Models on the phone:** two FP32 LiteRT models, each about 10.7 MB, input 640×640 (NCHW):
  (a) the **shared road model** (9 classes: 4 road-damage + 5 sign classes); (b) a **vehicle model**
  (COCO-pretrained YOLO11n, used without retraining: car, motorcycle, bus, truck, bicycle).
- **Per-frame pipeline:** camera frame (analysis resolution 480×640 in portrait) → rotate upright → road
  model **every frame**, vehicle model **every 2nd frame** (FrameScheduler) → Module 1 pothole warning,
  Module 2 sign board, Module 3 tracker and collision warning → overlay boxes on the preview, alerts with
  sound, logs, fusion and key-moment photos.
- **Sensors:** accelerometer and gyroscope (phone delivers up to 500 Hz; the app keeps ~50 Hz, at least
  18 ms apart, but carries forward the **peak** acceleration of skipped samples so short impacts are not
  lost); GPS at 1 Hz (fixes older than 5 s are treated as stale).
- **Threads:** camera analysis and model inference on one background thread; sensors, GPS, crash rule and
  fusion on the main thread; models are loaded on the background thread so crash detection is active
  from the first second of a ride; JPEG writing on its own thread.
- **Decoder:** YOLO output `[1, 4+classes, 8400]` with normalised boxes; score threshold, per-class NMS
  in Kotlin; verified to match the Ultralytics Python outputs exactly on test inputs.

## 5. Modules: method and parameters

### 5.1 Module 1: potholes and cracks
- Classes: pothole, longitudinal crack, transverse crack, alligator crack (RDD2022 codes D40, D00, D10,
  D20). The Kaggle copy of RDD2022 had YOLO labels without a names file; the mapping was established by
  rendering label previews.
- Data preparation: RDD2022's own split; China drone (aerial) subset excluded; "other corruption" class
  dropped; background-only training images capped at 20%. Resulting images: **19,237 train / 5,409 val /
  5,381 test**. India-only validation (1,172 images) and test results reported separately.
- **Warning rule:** a pothole box (score ≥ 0.45) overlapping the **path zone** (centre 25–75% of width,
  lower part of the frame below 55% of height; drawn dashed on screen) in **2 of the last 3 frames** →
  "POTHOLE AHEAD" with a beep (4 s cooldown per alert type).

### 5.2 Module 2: road signs with occlusion
- Classes (grouped): regulatory, warning, hospital, school, speed_limit.
- Data: Roboflow "Indian Traffic SignBoards" (MIT licence, 75 classes), grouped into the 5 classes by
  keyword rules (`detector/configs/signs_map.yaml`). An earlier candidate (a 37-class Roboflow set) had
  been removed from Roboflow.
- **Scale problem and fix:** the sign dataset is mostly close-ups (median box 62% of the image; 3% of boxes
  under 1%), unlike signs seen from a bike. **Copy-paste augmentation:** sign crops scaled to **2.5–12% of
  frame width** and pasted at the roadside (70% on the left) into RDD road scenes of the same split, keeping
  the RDD damage labels. Training gets 2 composites per sign image; validation/test get 1. Rare classes
  hospital (46 train / 8 test boxes) and school (40 / 20) are oversampled **6×** in the pasted training set.
- **Occlusion evaluation:** test sets copied with **25% and 50%** of each sign covered by a patch cut from
  another road image, entering from a random side (identical placement across conditions). 30% of
  training sign images also get occluded copies.
- **On the phone:** a sign is accepted after **2 of 3 frames** (score ≥ 0.45) and must look plausible
  (box ≤ 25% of frame width, box bottom above 85% of frame height, score ≥ 0.55; this removed false
  positives from the speedometer and close objects). Approximate distance from box width assuming a 0.75 m
  sign face. The sign stays listed in a panel until GPS shows the rider has travelled past it (distance +
  10 m), or 30 s, or 12 s after last seen without GPS.

### 5.3 Module 3: vehicle distance, closing speed, TTC
- Vehicle model: COCO-pretrained YOLO11n (no retraining); auto-rickshaws are not a COCO class (limitation).
- **Distance:** monocular. (a) width-based, Z = W·f / w_px, with assumed widths car 1.75 m, motorcycle
  0.80 m, bicycle 0.60 m, bus 2.55 m, truck 2.50 m; (b) ground-plane, from camera height (default 1.0 m)
  and the box bottom's offset from the horizon; fused as the mean when they agree within 2×, otherwise the
  width estimate. Focal length and horizon are stored relative to the image's long side so one calibration
  works in portrait and landscape. Calibration uses Snap photos of vehicles at taped distances
  (`eval/distance_calibrate.py`). **Not calibrated for the submission: the app uses default values
  (assumed vehicle widths, camera height 1.0 m, default focal length), so distances are rough
  estimates. State this as a limitation; give no distance-accuracy figures.** `[TBD: only if calibration
  photos arrive before submission]`
- **Tracking:** alpha-beta filter (α = 0.4, β = 0.1) per vehicle track; matching by box overlap or nearby
  centre of similar size; closing speed clamped to ±25 m/s; TTC only after a track has 4 updates.
- **Ego-vehicle filter:** the rider's own bike appeared as "motorcycle ~1 m" in 23% of vehicle detections
  on the first ride; boxes with bottom > 90% of frame height, width > 35% and centred are dropped.
- **Warning:** "VEHICLE AHEAD" when TTC < 3 s, or distance < 5 m while closing, for vehicles in the centre
  band (30–70% of width).

### 5.4 Module 4: crash detection and emergency SMS
A rule, not a learned model (no crash data can be collected safely). An impact alone never alerts.
1. **Impact:** acceleration magnitude > **2 g** (including the peak of throttled samples) starts an
   evaluation.
2. Within **10 s**, all three must hold:
   - **Tilt:** gravity direction > **50°** away from its direction **just before the impact** (mean of the
     low-passed gravity vector 2.0–0.3 s before), held for **1 s**. Using the pre-impact orientation makes
     the rule independent of how the phone is mounted.
   - **Speed drop:** GPS speed ≥ **15 km/h** (4.2 m/s) in the 5 s before, ≤ **5 km/h** (1.5 m/s) now.
     Only GPS fixes with reported accuracy ≤ **25 m** are used (indoors, inaccurate fixes produced fake
     speeds of 15–38 km/h; see section 8.5).
   - **Stillness:** at least 3 s after the impact, the standard deviation of acceleration magnitude over the
     last 3 s < **0.6 m/s²**.
3. Then a **20 s countdown**: a large red banner with the seconds left, beeping every second; tapping it
   cancels.
4. If not cancelled: SMS to every contact (1–3): "Rider Assist: <name> may have crashed at <time> and did
   not cancel the alert. Location: <Google Maps link> (accuracy N m)". If a fusion-confirmed pothole jolt
   happened in the 10 s before, the SMS adds "after hitting a pothole N s earlier". Fusion never relaxes
   or suppresses the crash rule.
5. Every impact is written to `crash_log.csv` (peak g, max tilt, speeds, stillness, which checks passed,
   outcome), so each alert or non-alert can be explained.
6. **Crash test mode** (home screen switch) skips only the speed check, so the full chain can be
   demonstrated safely while standing still; the SMS is then marked TEST.
- The rule is implemented once in plain Kotlin (`CrashRule.kt`) and mirrored in Python
  (`eval/analyze_ride.py`); both give identical results on a recorded test ride.

## 6. Cross-modal pothole fusion (main novel contribution)

Idea: the camera sees a pothole ahead; about a second later, if the bike actually hits it, the phone's
accelerometer feels a jolt. Pairing the two turns an unverified detection into a **confirmed** pothole
with a measured **severity** and a GPS location, and also reveals potholes the camera missed.

- **Sighting episodes:** a pothole in the path zone (centre 25–75% of width, box bottom below 55% of
  height, score ≥ 0.35). Sightings less than 1 s apart form one episode. An episode counts if it has ≥ 2
  sightings or a maximum score ≥ 0.45.
- **Jolt:** |acceleration magnitude − median of the last 50 samples| > **0.30 g**; 1 s refractory period;
  peak taken within 300 ms.
- **Events:**
  - CONFIRMED_POTHOLE: a jolt between the episode's first sighting and 3 s after its last sighting.
  - UNCONFIRMED_SIGHTING: an episode with no jolt (only counted when speed > 3 m/s).
  - UNSEEN_JOLT: a jolt with no sighting (only when speed > 2 m/s), i.e. a pothole/bump the camera missed.
- **Severity** from the jolt peak: mild < 0.5 g, moderate < 0.8 g, severe ≥ 0.8 g.
- **Outputs per ride:** `fusion_events.csv`; `potholes.kml` (confirmed potholes, opens in Google Earth/My
  Maps); a photo of each confirmed pothole (the best in-path sighting frame from the 6 s before the jolt).
- **Metrics:** confirmation rate (confirmed / all sighting episodes) and seen share (confirmed / all jolts).
- **Verification:** Kotlin implementation (`fusion/FusionEngine.kt`) and Python reference
  (`eval/fusion.py`) produce identical events on the 22 Nov ride; 11 edge-case unit tests pass.
- **Result on the 22 Nov 83 s ride (old app build, single ride, indicative only):** 1 confirmed pothole,
  2 unconfirmed sightings, 10 unseen jolts → confirmation rate 0.33, seen share 0.09. The many unseen jolts
  suggest bumps, joints or potholes outside the camera's view or below the model's threshold.
  `[TBD: results from the new real ride]`.
- **Why it matters:** single-sensor systems either detect potholes visually (no proof the rider hit one,
  no severity) or from vibration (no look-ahead warning, cannot tell a pothole from a speed breaker).
  Fusion gives both: a warning ahead and a verified, geolocated, severity-graded record usable for road
  maintenance mapping. `[CITATION NEEDED: prior vision-only and IMU-only pothole detection work]`.

Other contributions worth stating (secondary): realistic-scale copy-paste augmentation and a
systematic occlusion evaluation for Indian signs; an orientation-independent crash rule with an
explainable per-impact log and a safe test mode; key-moment photo evidence instead of video; all
inference on-device; Kotlin–Python parity testing of the safety logic on recorded data.

## 7. The Android app (Rider Assist)

- **Home screen:** ready checks (emergency contacts; camera, precise location, SMS permissions; road model;
  vehicle model; free storage), **Start Ride** button, crash test mode switch,
  lifetime totals (rides, km, pothole alerts, potholes confirmed by a jolt, vehicle warnings, road signs),
  and recent rides with key-moment photo thumbnails and Share data / Keep / Delete.
- **Setup screen (required before the first ride):** rider name, 1–3 emergency contacts (validated
  numbers), "Send test SMS to contacts", permission explanations and "Grant permissions".
- **Ride screen:** camera preview with boxes and the dashed path zone; status bar (FPS, road and vehicle
  inference time, GPU/CPU, speed or GPS state, crash detection status, ride timer and photo count); sign
  panel; alert banner; Snap (saves the analysed frame, used for calibration); End Ride (or Back) → ride
  summary dialog.
- **Ride storage:** every ride saves automatically to the app's private folder
  `rides/ride_<date>_<time>/`: `imu.csv`, `gps.csv`, `detections.csv`, `vehicles.csv`, `fusion_events.csv`,
  `potholes.kml`, `crash_log.csv`, `moments.csv` + `moments/` photos, `summary.json`, `device.txt`. Files
  are flushed every second. The 10 newest rides are kept; rides with a crash alert are locked until the
  rider deletes them. "Share data" zips a ride for analysis.
- **Key-moment photos (instead of continuous video):** confirmed potholes; each collision warning (10 s
  cooldown); and, when a crash countdown starts, one frame per second from the previous 15 s. Annotated
  and clean copies; at most 30 pothole/vehicle photos per ride (crash photos always kept). Video was
  dropped because of phone heating, storage, and cameras that cannot record video alongside analysis.
- **Privacy:** all processing on the phone; no server; data leaves the phone only when the rider shares it
  or the SMS is sent.

## 8. Results available now

### 8.1 Training setup
- YOLO11n (Ultralytics 8.4.215), 640 px input, batch 32, one NVIDIA Tesla T4 on Kaggle Notebooks.
- Export: Ultralytics LiteRT export, **FP32** (10.7 MB). INT8 export with static calibration ran out of
  memory; a dynamic-range INT8 version (3.0 MB) changed some box coordinates by up to 10% of the image, so
  FP32 is used. FP16 export is no longer offered by this Ultralytics version.
- Licences: RDD2022 is CC BY-SA 4.0 (attribution, share-alike), so trained weights are shared privately,
  not in the public repo. Sign dataset: MIT. `[TBD: Ultralytics licence statement, AGPL-3.0, to confirm]`.

### 8.2 Pothole-only model (pothole_v1; 138 epochs, early stopping, best epoch 123; ~9.5 h)
| Test set | mAP@0.5 | mAP@0.5:0.95 | Precision | Recall |
|---|---|---|---|---|
| All countries | 0.555 | 0.281 | 0.630 | 0.517 |
| India only | 0.364 | 0.161 | 0.432 | 0.326 |
Per class, mAP@0.5:0.95 (test, all / India): pothole 0.208 / 0.176; longitudinal 0.313 / 0.157;
transverse 0.246 / 0.005; alligator 0.359 / 0.304. Validation mAP@0.5 plateaued at ~0.54 from epoch ~90.

### 8.3 Shared model used in the app (shared_v1; 9 classes; 51 epochs, stopped by the 5 h limit)
Road damage, mAP@0.5 (test): all countries **0.529** (pothole-only model 0.555); India **0.313** (0.364).
Per class, all / India: pothole 0.440 / 0.385; longitudinal 0.539 / 0.255; transverse 0.483 / 0.017;
alligator 0.653 / 0.594. Adding signs cost some road-damage accuracy, most on Indian roads (fewer epochs,
shared capacity, unlabelled signs in road images and unlabelled damage in sign images).

Signs only, mAP@0.5 (test):
| Sign size | Clear | 25% covered | 50% covered |
|---|---|---|---|
| Close-up (original images) | 0.937 | 0.913 | 0.837 |
| **Realistic size (pasted into road scenes)** | **0.906** | **0.802** | **0.443** |

Per class, realistic size (clear / 25% / 50%; test boxes): regulatory 0.975 / 0.960 / 0.607 (358);
warning 0.951 / 0.932 / 0.559 (335); speed_limit 0.955 / 0.921 / 0.558 (120); hospital 0.982 / 0.648 /
0.352 (8); school 0.666 / 0.550 / 0.142 (20). Hospital and school rest on very few boxes (noisy).
Reading: signs are detected well when clear and remain usable at 25% occlusion; accuracy roughly halves at
50%, and small signs suffer more than close-ups. Occlusion is synthetic (patches from road images), a
proxy for real occluders.

### 8.4 On the phone (Galaxy S23 FE, first ride test 22 Nov 2026, 83 s, max 47 km/h)
- Overall **10.9 FPS** (road model every frame, vehicle model every 2nd); 10–13.7 FPS shown on screen.
- Road model on GPU: median **51 ms**, 95th percentile 62 ms; vehicle model ~45–71 ms when it runs.
- GPS 1 Hz, median accuracy 2 m outdoors; IMU delivered at 500 Hz (app keeps ~50 Hz).
- Max acceleration on the ride 1.55 g; crash rule replay: no false alarm.
- Original FPS target was 15; revised to "≥ 10 FPS sustained over a 10-minute ride" `[TBD: sustained FPS
  result]`.

### 8.5 Crash tests so far
- Synthetic scenarios (`eval/kotlin_tests/CrashTests.kt`), all pass: drop and leave (test mode) →
  countdown; drop while standing still (normal mode) → no alert (speed); drop and pick up → no alert;
  hard shake → no alert; simulated crash at 30 km/h → countdown; pothole jolt while riding → no alert;
  phone lying flat at ride start, pothole later → no alert; impact visible only in skipped samples →
  detected; cancel works; countdown expiry → alert.
- Indoor test 8 Dec 2026 (test mode, 3.5 min, phone dropped onto a bed): 7 impacts (peaks 11–14 g); 3
  started the countdown and sent the TEST SMS; 4 correctly gave no alert (2 tilt not reached, 1 not still,
  1 neither). The app's crash log matched the offline replay exactly. `[TBD: mapping to tests A–F and
  the re-test after the countdown fix]`.
- Indoor test 9 Dec 2026 (**normal mode**, 3 min, phone repeatedly dropped onto a bed in a room; 10 impacts,
  11.6–13.9 g): the persistent countdown banner worked (counted down with beeps; one countdown was
  cancelled by tapping, one ran out and the SMS reached all three contacts). But these two countdowns were
  **false alarms**: indoor GPS fixes were 29–104 m inaccurate (median 39 m) and reported speeds of up to
  38 km/h, so the speed check passed. Fix: ignore speeds from fixes worse than 25 m (all fake-speed fixes
  were ≥ 34 m; outdoors the median accuracy was 2 m). Replaying the recorded ride through the fixed rule:
  0 countdowns in normal mode, 5 in test mode; Kotlin and Python replays agree. Trade-off to state: a real
  crash in very poor GPS (tunnels, dense high-rises) would not alert.
- Same 9 Dec session, performance over 174 s: **10.6 FPS**, road model median 53 ms, 95th percentile 70 ms
  (indoors at night; consistent with the 22 Nov ride).
- Real riding in normal mode: 22 Nov ride had no impacts above 2 g, so no false alarms.
  `[TBD: false alarms per hour on the new real ride]`.

## 9. Limitations and future work (state these honestly)
- Road-damage accuracy on Indian roads is moderate (mAP@0.5 0.313 with the shared model); transverse
  cracks are almost never detected on Indian test images. Future: longer or India-weighted training,
  fine-tuning from the pothole-only weights, larger input size.
- Occlusion results use synthetic occlusion; a real occluded-sign test set would strengthen them.
- Hospital and school sign results rest on 8 and 20 test boxes.
- Vehicle distance is not calibrated for this submission (default camera values and assumed vehicle
  widths), so distances and TTC are approximate and their accuracy was not measured. Calibration method
  and script exist (Snap photos at taped distances). Vehicle model is COCO-pretrained: no auto-rickshaw class.
- Crash rule cannot be validated on real crashes; validated with test mode, synthetic scenarios and
  false-alarm counts. The speed check depends on GPS: inaccurate fixes (> 25 m) are ignored, so a crash
  where GPS is very poor will not alert.
- FP32 models (10.7 MB each); INT8 not used because of accuracy loss in the tested export.
- Rides are foreground only (leaving the app stops the camera); one test phone model.
- Single-ride fusion statistics so far; needs more riding for reliable rates.
- Future: road-maintenance map from many riders' confirmed potholes; learned crash classifier once data
  exists; INT8/NPU acceleration; auto-rickshaw class; real occlusion data; background service.

## 10. Challenges and how they were solved (good material for the challenges chapter)
1. Free Colab compute too low → training moved to Kaggle Notebooks (T4, dataset attached directly).
2. RDD2022 Kaggle copy had no class names → mapping found by rendering label previews.
3. Slow label reading on Kaggle → parallel reading.
4. INT8 export ran out of memory and FP16 was no longer offered → FP32 LiteRT; checked outputs match
   PyTorch exactly.
5. Model input was NCHW (channels first) → the app detects the input layout from the model.
6. Chosen sign dataset was deleted from Roboflow → switched to Indian Traffic SignBoards with keyword-based
   class grouping that works for any Indian sign dataset.
7. Sign dataset mostly close-ups → realistic-scale copy-paste into road scenes.
8. App crashed at start on Android (VerifyError from an inline function with a synchronized block) →
   replaced with an explicit lock; a crash reporter saves reports to Download/RiderAssist.
9. First ride: IMU at 500 Hz broke timing → throttled to ~50 Hz; own bike detected as a vehicle →
   ego filter; speedometer/keyboard detected as signs → plausibility rule; fragmented vehicle tracks →
   tolerant matching and TTC after 4 updates.
10. Crash rule missed drops: tilt reference learned at ride start (phone lying flat made it always
    "tilted"); short impact spikes lost to throttling; sensors blocked for ~6–8 s while models loaded;
    unflushed logs lost data when the app was closed → pre-impact tilt reference, peak carry-over,
    background model loading, per-second flushing, and a per-impact crash log.
11. The crash countdown banner disappeared after 2 s, so riders could not cancel → persistent countdown
    banner with seconds left and beeps.
13. Indoor GPS reported fake speeds (up to 38 km/h at 29–104 m accuracy), which let phone drops pass the
    crash speed check and send real SMS → speeds from fixes worse than 25 m are ignored.
12. Continuous ride video heated the phone and used storage → key-moment photos.

## 11. References (verify each before use; add page numbers/DOIs from the source)
Confirmed as used in the project:
- RDD2022 dataset: D. Arya et al., "RDD2022: A multi-national image dataset for automatic road damage
  detection," arXiv:2209.08538, 2022. `[verify author list and year]`
- Ultralytics YOLO11: G. Jocher and J. Qiu, Ultralytics YOLO11, 2024, https://github.com/ultralytics/ultralytics
  `[verify preferred citation on the Ultralytics docs]`
- Roboflow Universe, "Indian Traffic SignBoards" dataset (workspace major-project-166na), MIT licence.
  `[TBD: exact URL and version from Divyansh]`
- LiteRT (TensorFlow Lite) documentation, Google AI Edge. `[TBD: URL and access date]`
- Android CameraX documentation, Android Developers. `[TBD: URL and access date]`
Standard background works (well known; still verify details):
- J. Redmon, S. Divvala, R. Girshick, A. Farhadi, "You Only Look Once: Unified, Real-Time Object
  Detection," CVPR 2016.
- T.-Y. Lin et al., "Microsoft COCO: Common Objects in Context," ECCV 2014.
- G. Ghiasi et al., "Simple Copy-Paste is a Strong Data Augmentation Method for Instance Segmentation,"
  CVPR 2021.
- World Health Organization, Global Status Report on Road Safety 2023.
- Ministry of Road Transport and Highways (India), Road Accidents in India (latest edition).
Everything else: `[CITATION NEEDED]` until Daksh supplies a real source.

## 12. Results still to come (Divyansh will update this section)
- Real 10–15 minute ride in normal mode with the 9 Dec build: sustained FPS, confirmed potholes, pothole
  map, vehicle warnings, crash false alarms. `[TBD]`
- Distance calibration from Snap photos at known distances: error per distance. `[TBD]`
- Crash tests A–F with the persistent countdown: table of expected vs observed. `[TBD]`
- Screenshots and key-moment photos for figures. `[TBD]`
