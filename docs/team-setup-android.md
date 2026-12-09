# Rider Assist: status, setup and testing guide

For teammates setting up the Android app for the first time. Last updated 3 Dec 2026. Final submission: **14 Dec 2026**.

---

## 1. What the app does right now

Rider Assist runs on an Android phone mounted on a two-wheeler. Everything runs on the phone; no internet is needed.

| Part | Status |
|---|---|
| **Home screen** | Ready checks, **Start Ride**, totals, last 10 rides with photos of key moments (share / keep / delete). |
| **Setup** | Required once: your name + 1-3 emergency contacts, test SMS, permissions. |
| **Module 1: Potholes and cracks** | Boxes + "POTHOLE AHEAD" when a pothole is in your path. **New:** each pothole sighting is checked against the phone's motion sensor; if you feel the jolt, it is "confirmed" and put on a map of the ride. |
| **Module 2: Road signs** | Shared model (potholes + signs). Green panel until you pass the sign. |
| **Module 3: Vehicle distance** | Distance + time-to-collision, "VEHICLE AHEAD". **Not calibrated yet.** |
| **Module 4: Accident detection** | Impact + tilt + speed drop + stillness, 20 s cancel countdown, then SMS to all contacts. Every impact is written to `crash_log.csv` with which checks passed. **Crash test mode** (home screen) skips the speed check so a crash can be shown standing still; the SMS then says TEST. |
| **Rides** | Every ride saves the data and **photos of key moments** automatically: confirmed potholes, close vehicles, and the 15 s before a crash alert. No video, no Record button. |
| **Snap** | Saves the exact frame the app sees (for distance calibration). |

## 2. Work still left (final submission 14 Dec)

1. Build and test the new version (section 8).
2. A 10-minute ride to check FPS stays at 10 or more and the key-moment photos look right.
3. Distance calibration photos with Snap (Module 3).
4. Crash tests with **crash test mode** (section 8, step 5).
5. Report and slides with results.

---

## 3. Install Android Studio

**The app is Android only. It will not install on an iPhone.** Use an Android phone, and ideally the same phone the team will use for the demo.

1. Download Android Studio (current stable) from the official Android developer site: https://developer.android.com/studio
2. Install with the default options.
3. On first launch, the setup wizard downloads the Android SDK. Choose **Standard** and accept the licences. This can take 10-20 minutes.

## 4. Get the code and open it

1. In Android Studio's welcome screen: **Clone Repository** (or **Get from VCS**), URL:
   `https://github.com/divyanshkulshrestha23/road-anomaly-detection`
2. If it opens the whole repo, close it: **File → Close Project**.
3. **File → Open** and select the **`app`** folder inside `road-anomaly-detection`. (The Android project is `app/`, not the repo root.) Click **Trust Project** if asked.
4. Wait for **Gradle sync** to finish (green tick in the **Build** tab at the bottom). The first time takes about 15 minutes. Keep the laptop awake and plugged in.
   - If it offers to **upgrade the Android Gradle Plugin**, say **no**.
   - If you see a **JDK / Java version** error: **File → Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK**, pick the bundled one (e.g. "jbr-17" or "jbr-21"), then click the **Sync** (elephant) icon.

Before working each day: **Git → Pull**, so everyone runs the same code.

## 5. Add the model files

The model files are **not in the repo**. Get these three files from Divyansh (Drive/WhatsApp):

- `detector.tflite` (pothole/crack model, 10.7 MB)
- `vehicle.tflite` (vehicle model, 10.8 MB)
- `labels.txt`

Put them in `app/rider/src/main/assets/`:
1. In the left panel, switch the dropdown at the top from **Android** to **Project**.
2. Open `app → rider → src → main → assets`.
3. Right-click **assets → Open In → Explorer** (Finder on Mac) and paste the files. Replace `labels.txt` if asked.

## 6. Build

**Build → Make Project** (Ctrl+F9). Wait for **BUILD SUCCESSFUL** in the Build tab.

If you get red errors, copy **all** the red lines and send them to Divyansh. Don't try to fix them yourself; fixes go into the repo and you just **Git → Pull** and build again.

## 7. Install on the phone

**Option A: USB cable (preferred for testing, gives logs)**

1. On the phone: **Settings → About phone →** tap **Build number** 7 times (on Xiaomi/Realme/Oppo it may be "MIUI version" or "OS version").
2. **Developer options** (often under Settings → System or Additional settings) → turn on **USB debugging**.
3. Connect a USB cable that carries data. Tap **Allow** on the "Allow USB debugging?" prompt.
4. In Android Studio, pick the phone in the device dropdown at the top, then click the green **▶ Run**.
5. Allow **camera** and **location** on the phone.

**Option B: APK file (no cable, but no logs if it crashes)**

1. **Build → Build App Bundle(s) / APK(s) → Build APK(s)** (newer versions: **Build → Generate App Bundles or APKs → Generate APKs**).
2. The file is at `app\rider\build\outputs\apk\debug\rider-debug.apk`. Share it via Google Drive.
3. On the phone, open it and allow "Install unknown apps" for the app you opened it from. If Play Protect warns, choose **More details → Install anyway**.

## 8. Testing

**Updating from the previous version:** in Android Studio, **Git → Pull**, then **Build → Clean Project**, then Run.
The model files in `assets/` stay as they are (no new model files). Do not run `git clean -x`; it deletes them.

Go in this order. Note what you see at each step.

**Step 1: Setup and home screen (desk, 5 min)**
- On first launch the **setup screen** opens by itself. Enter your name and 1-3 contacts (use your own number as one of them).
- Tap **Grant permissions** and allow camera, location and SMS. Tap **Send test SMS to contacts**: every contact should get "TEST from Rider Assist for <name>".
- Tap **Save and continue**. The home screen should show ticks for contacts, permissions, both models and storage ("Distance not calibrated" is expected).
- Tap **Edit name and emergency contacts**: your details should be filled in.

**Step 2: Short test ride at the desk (5 min)**
- Tap **Start Ride**. The top bar should show **FPS**, road/veh ms, GPU/CPU, GPS and **● RIDE 0:05 · 0 photos** counting up.
- Point the phone at a pothole photo and a traffic photo on a laptop: boxes should appear. (Pothole photos are only saved when the phone also feels a jolt, so expect none at the desk. Moving the phone quickly towards a traffic photo may trigger "VEHICLE AHEAD" and a photo.)
- Rotate the phone: the view should follow without restarting.
- Tap **Snap**: "Saved to Pictures/RiderAssist/...".
- Tap **End Ride** → **End ride**. A "Ride saved" summary appears; tap **Done**.
- On the home screen the ride appears under **Recent rides**, with photo thumbnails if any were saved; tap one to open it. Try **Share data** (sends a zip with the data and photos) and **Keep** (shows 🔒).

**Step 3: Outdoors, standing still (10 min)**
- Hold the phone at about handlebar height by a road, Start Ride, leave it running 5-10 minutes in daylight.
- Note whether FPS drops as the phone heats up.

**Step 4: Real ride, 10 minutes (only after steps 1-3 work)**
- Mount the phone **securely**. Start Ride, ride 10 min on a familiar road with some potholes and one hard brake, then End Ride.
- Keep the app on screen during the ride. Leaving the app (home button, a call) stops the camera until you come back.
- Afterwards, check the photos: do the pothole photos actually show the pothole you hit? Do the vehicle photos show the close vehicle?
- **Do not look at the screen while riding.** Check afterwards.
- **No staged falls.** Crash testing is done in step 5 with crash test mode. **Crash test mode must be OFF** for this ride: we want zero crash countdowns here (that's our false-alarm figure).

**Step 5: Crash tests (15 min, indoors, over a bed or sofa)**

Tell your emergency contacts first: they will get SMS messages marked TEST.

On the home screen, tick **Crash test mode**. A ⚠ line appears in the ready checks. Then Start Ride and **wait until the top bar shows "CRASH TEST MODE"** (it shows "crash: starting" for the first second; the camera view may take a few seconds longer while the models load, but crash detection is already on).

Hold the phone upright as if it were mounted, then:

| # | Do this | Expected |
|---|---|---|
| A | Drop it about 1 m onto the bed. **Don't touch it** for 15 s. | A big red **CRASH DETECTED** box appears, counts down from 20 and beeps. Tap it to cancel: "Crash alert cancelled". |
| B | Same drop, leave it for 30 s. | Countdown runs out; TEST SMS reaches all contacts; ride shows 🔒 kept. |
| C | Shake the phone hard for 3 s, keep holding it. | Nothing. |
| D | Drop it onto the bed and **pick it up straight away**. | Nothing. |
| E | Put it down gently on a table and leave it. | Nothing (no impact). |

End Ride and **Share data** for this ride. Then **untick crash test mode** and do one more ride:

| # | Do this | Expected |
|---|---|---|
| F | Normal mode: drop it onto the bed and leave it 15 s. | Nothing: in normal mode a crash needs the bike to have been moving at 15 km/h or more. |

Share data for that ride too. Note roughly the time you did each test (or do them about a minute apart) so we can match them to `crash_log.csv`.

**Send Divyansh:**
- FPS, road ms, veh ms, GPU/CPU and the phone model.
- The ride summary numbers, especially "Potholes confirmed by a jolt".
- **Share data** zip of each test ride (it includes the photos and `crash_log.csv`).
- For the crash tests: which tests (A-F) behaved as expected and which didn't.
- If the app **crashes**: a crash report is saved to **Download/RiderAssist**; send it. Or connect by USB, open **Logcat**, filter `RiderAssist`, and send the red lines.
