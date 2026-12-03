"""Cross-modal pothole verification: camera sightings + IMU jolts + GPS.

Python mirror of app/rider/src/main/java/dtu/rider/fusion/FusionEngine.kt. Keep the two in sync.

Logic
  * Sighting: a road frame with a pothole box in the rider's path zone (centre x in 25-75% of width,
    box bottom below 55% of height) and score >= MIN_SCORE. Sightings less than 1 s apart form one
    episode; an episode counts if it has >= 2 sightings or a max score >= 0.45.
  * Jolt: |a| (in g) minus its median over the last second, above JOLT_G, at most one per second.
    Peak = largest value in the 300 ms after the trigger. The app samples the IMU at ~50 Hz.
  * Confirmed pothole: a jolt from the episode's first sighting until 3 s after its last sighting.
    Severity from the peak: mild < 0.5 g, moderate < 0.8 g, severe >= 0.8 g (provisional).
  * Unconfirmed sighting: an episode with no jolt in time while riding (> 3 m/s). Either the rider
    avoided the pothole or the detection was wrong; the two cannot be told apart from sensors alone.
  * Unseen jolt: a jolt with no episode while riding (> 2 m/s): speed breaker, joint, missed pothole.

Ride metrics (rough, and to be described as such)
  * confirmation rate = confirmed / (confirmed + unconfirmed): a lower bound on precision in the wild
  * seen share of jolts = confirmed / (confirmed + unseen): an upper bound on pothole recall

Usage:
  python eval/fusion.py RIDE_DIR    -> writes fusion_events.csv and potholes.kml into RIDE_DIR
"""

from __future__ import annotations

import argparse
import bisect
import math
import statistics
import sys
from collections import deque
from dataclasses import dataclass, field
from pathlib import Path

PATH_X = (0.25, 0.75)
PATH_MIN_BOTTOM = 0.55
MIN_SCORE = 0.35
EPISODE_GAP_MS = 1000
EPISODE_STRONG_SCORE = 0.45
JOLT_G = 0.30
JOLT_REFRACTORY_MS = 1000
PEAK_WINDOW_MS = 300
MEDIAN_SAMPLES = 50
CONFIRM_AFTER_MS = 3000
MIN_SPEED_SIGHTING = 3.0
MIN_SPEED_JOLT = 2.0


def severity(peak_g: float) -> str:
    return "mild" if peak_g < 0.5 else ("moderate" if peak_g < 0.8 else "severe")


@dataclass
class Episode:
    first: int
    last: int
    n: int
    max_score: float
    lat: float | None
    lon: float | None
    speed: float | None
    matched: bool = False


@dataclass
class Fusion:
    events: list = field(default_factory=list)
    episodes: list = field(default_factory=list)
    mags: deque = field(default_factory=lambda: deque(maxlen=MEDIAN_SAMPLES))
    last_jolt: int = -10**15
    pending: dict | None = None

    def strong(self, e: Episode) -> bool:
        return e.n >= 2 or e.max_score >= EPISODE_STRONG_SCORE

    def on_sighting(self, t: int, score: float, lat, lon, speed):
        e = self.episodes[-1] if self.episodes else None
        if e is not None and t - e.last <= EPISODE_GAP_MS:
            e.last, e.n, e.max_score = t, e.n + 1, max(e.max_score, score)
            if lat is not None:
                e.lat, e.lon, e.speed = lat, lon, speed
        else:
            self.episodes.append(Episode(t, t, 1, score, lat, lon, speed))

    def on_imu(self, t: int, ax: float, ay: float, az: float, lat, lon, speed):
        g = math.sqrt(ax * ax + ay * ay + az * az) / 9.81
        base = statistics.median(self.mags) if self.mags else g
        self.mags.append(g)
        hp = abs(g - base)
        if self.pending is not None:
            if t - self.pending["t"] <= PEAK_WINDOW_MS:
                self.pending["peak"] = max(self.pending["peak"], hp)
                return
            self._finish_jolt(self.pending)
            self.pending = None
        if len(self.mags) >= MEDIAN_SAMPLES // 2 and hp > JOLT_G and t - self.last_jolt > JOLT_REFRACTORY_MS:
            self.last_jolt = t
            self.pending = {"t": t, "peak": hp, "lat": lat, "lon": lon, "speed": speed}

    def _finish_jolt(self, j: dict):
        t = j["t"]
        cand = [e for e in self.episodes if not e.matched and self.strong(e) and e.first <= t <= e.last + CONFIRM_AFTER_MS]
        if cand:
            e = cand[0]
            e.matched = True
            self.events.append({"type": "confirmed_pothole", "t_ms": t, "lat": j["lat"] or e.lat, "lon": j["lon"] or e.lon,
                                "peak_g": round(j["peak"], 3), "severity": severity(j["peak"]),
                                "sightings": e.n, "max_score": round(e.max_score, 3), "speed_mps": j["speed"]})
        elif (j["speed"] or 0) > MIN_SPEED_JOLT:
            self.events.append({"type": "unseen_jolt", "t_ms": t, "lat": j["lat"], "lon": j["lon"],
                                "peak_g": round(j["peak"], 3), "severity": severity(j["peak"]),
                                "sightings": 0, "max_score": None, "speed_mps": j["speed"]})

    def finish(self, now: int | None = None):
        if self.pending is not None:
            self._finish_jolt(self.pending); self.pending = None
        for e in self.episodes:
            if not e.matched and self.strong(e) and (e.speed or 0) > MIN_SPEED_SIGHTING and (now is None or now > e.last + CONFIRM_AFTER_MS):
                self.events.append({"type": "unconfirmed_sighting", "t_ms": e.last, "lat": e.lat, "lon": e.lon,
                                    "peak_g": None, "severity": None, "sightings": e.n,
                                    "max_score": round(e.max_score, 3), "speed_mps": e.speed})
        self.events.sort(key=lambda x: x["t_ms"])

    def metrics(self) -> dict:
        c = sum(1 for e in self.events if e["type"] == "confirmed_pothole")
        u = sum(1 for e in self.events if e["type"] == "unconfirmed_sighting")
        j = sum(1 for e in self.events if e["type"] == "unseen_jolt")
        return {"confirmed_potholes": c, "unconfirmed_sightings": u, "unseen_jolts": j,
                "confirmation_rate": round(c / (c + u), 3) if c + u else None,
                "seen_share_of_jolts": round(c / (c + j), 3) if c + j else None}


def write_kml(events: list, path: Path):
    colors = {"mild": "ff00ffff", "moderate": "ff0080ff", "severe": "ff0000ff"}
    marks = []
    for e in events:
        if e["type"] != "confirmed_pothole" or e["lat"] is None:
            continue
        marks.append(f"""  <Placemark><name>Pothole ({e['severity']}, {e['peak_g']} g)</name>
    <Style><IconStyle><color>{colors[e['severity']]}</color></IconStyle></Style>
    <Point><coordinates>{e['lon']},{e['lat']},0</coordinates></Point></Placemark>""")
    path.write_text('<?xml version="1.0" encoding="UTF-8"?>\n<kml xmlns="http://www.opengis.net/kml/2.2"><Document>\n'
                    '  <name>Confirmed potholes</name>\n' + "\n".join(marks) + "\n</Document></kml>\n", encoding="utf-8")
    return len(marks)


def run(ride: Path) -> dict:
    import pandas as pd
    imu = pd.read_csv(ride / "imu.csv")
    det = pd.read_csv(ride / "detections.csv")
    gps = pd.read_csv(ride / "gps.csv")
    # ~50 Hz, as the app delivers
    keep, last = [], None
    for t_ns in imu["t_ns"]:
        ok = last is None or t_ns - last >= 18_000_000
        keep.append(ok)
        if ok:
            last = t_ns
    imu = imu[keep]
    gt = gps["t_wall_ms"].tolist()

    def gps_at(t):
        i = bisect.bisect_right(gt, t) - 1
        if i < 0 or t - gt[i] > 5000:
            return None, None, None
        r = gps.iloc[i]
        return float(r.lat), float(r.lon), (None if pd.isna(r.speed_mps) else float(r.speed_mps))

    pot = det[det["label"] == "pothole"].copy()
    cx = (pot.left + pot.right) / 2 / pot.img_w
    inpath = pot[cx.between(*PATH_X) & (pot.bottom / pot.img_h > PATH_MIN_BOTTOM) & (pot.score >= MIN_SCORE)]
    best = inpath.groupby("t_ms")["score"].max()

    stream = [("s", int(t), float(s)) for t, s in best.items()] + \
             [("i", int(r.t_wall_ms), r.ax, r.ay, r.az) for r in imu.itertuples()]
    stream.sort(key=lambda x: x[1])
    f = Fusion()
    for ev in stream:
        lat, lon, sp = gps_at(ev[1])
        if ev[0] == "s":
            f.on_sighting(ev[1], ev[2], lat, lon, sp)
        else:
            f.on_imu(ev[1], ev[2], ev[3], ev[4], lat, lon, sp)
    f.finish()
    t0 = int(imu["t_wall_ms"].iloc[0])
    out = pd.DataFrame(f.events)
    if len(out):
        out.insert(1, "t_s", (out["t_ms"] - t0) / 1000)
    out.to_csv(ride / "fusion_events.csv", index=False)
    n = write_kml(f.events, ride / "potholes.kml")
    m = f.metrics()
    m["kml_points"] = n
    return {"metrics": m, "events": out}


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("ride", type=Path)
    a = ap.parse_args()
    r = run(a.ride)
    print(r["events"].to_string(index=False) if len(r["events"]) else "No events")
    print(r["metrics"])
    return 0


if __name__ == "__main__":
    sys.exit(main())
