# Evaluation

Scripts and result tables for each module, measured against the provisional targets in `docs/decisions.md`.

- Pothole: mAP@0.5, precision, recall, FPS on target phone
- Signs: mAP, clear vs occluded accuracy
- Distance: mean absolute error against measured road markers
- Accident: crash precision, recall, false alarms per hour of riding
- Whole system: end-to-end latency, battery per hour

Results go in `results/` as CSV, one file per run.

## Distance calibration (Module 3)

1. Mount the phone on the bike as it will be used (the calibration works for portrait and landscape,
   but the phone's tilt on the mount matters). Measure the camera lens height above the road.
2. Park a car straight ahead. Mark 5, 7.5, 10, 15, 20 and 30 m from the camera with a tape.
3. At each mark, press **Snap** in the app (not the phone's camera app: Snap saves the exact
   frame the app analyses). Repeat with a motorcycle. Measure both vehicles' real widths.
4. Copy the Snap photos from **Pictures/RiderAssist/** off the phone and rename each file with class
   and distance, e.g. `car_10m.jpg`, `motorcycle_7.5m.jpg`.
5. Run:
   ```
   python eval/distance_calibrate.py --photos snapshots/ --height 1.05 \
       --width car=1.70 motorcycle=0.78 --weights yolo11n.pt --out distance_calib.json
   ```
   It prints the per-photo error (leave-one-out) and writes `distance_calib.json`; copy it to
   `app/rider/src/main/assets/`. The CSV next to it is the distance-error table for the report.

## Ride analysis (Module 4 tuning, sensor rates, FPS)

On the home screen, tap **Share data** under a ride, send the zip to yourself, unzip it, then:
```
python eval/analyze_ride.py ride_<time>/
```
Writes `report.md` and `ride_plot.png` into the folder: real IMU rate and gaps, GPS fix rate,
detector FPS and inference time, vehicle tracks, and a replay of the crash rule listing every
impact above 2 g with which conditions (tilt, speed drop, stillness) held. Try other thresholds
with e.g. `--impact-g 2.5 --tilt-deg 60`, or add `--test-mode` to skip the speed check like the app's
crash test mode. The rule is a Python port of `app/.../accident/CrashRule.kt`; keep the two in sync.
New rides also contain `crash_log.csv`, written by the app itself for every impact.

Rides recorded before 20 Nov (no `t_wall_ms` column) get all sections except the crash replay.

## Pothole fusion (camera + IMU)

```
python eval/fusion.py ride_<time>/
```
Pairs in-path pothole sightings from `detections.csv` with IMU jolts from `imu.csv` (rules in
`docs/decisions.md` #28) and writes `fusion_events.csv` and `potholes.kml` (open in Google Earth or
My Maps) into the ride folder, plus the confirmation rate and the share of jolts that were seen.
New app rides already contain both files; the script lets you re-run older rides or try other
thresholds.

`kotlin_tests/run.sh [RIDE_DIR ...]` compiles the app's `FusionEngine.kt` and `CrashRule.kt` with their
tests (fusion edge cases; crash scenarios such as a drop in test mode, a shake, a pothole jolt and a crash
at 30 km/h) and, for each ride folder given, replays it through both, printing the same results as
`fusion.py` and `analyze_ride.py`. Needs `kotlinc` and Java.
