# Polar EKG

Dark, paper-first Android app for a **Polar H10**: live ECG/HRV, background capture,
full-session paper review, and local recordings. **Wellness/research only, not a
diagnostic device.** A chest strap does not replace a clinical multi-lead ECG.

## Install and use

1. For the latest build, open [Android APK builds](https://github.com/mayberryjp/polar_ekg/actions/workflows/android.yml),
   choose the latest successful **main** run, and download **polar-ekg-signed**
   under **Artifacts** (GitHub sign-in required). Extract the archive and install
   **polar-ekg.apk**. Android **8.0+** is required; allow installation from your
   browser/file manager when prompted. The archive also contains `SHA256SUMS` and
   `signing-certificate.txt` for verification. Tagged releases, when published,
   provide standalone APKs under [Releases](https://github.com/mayberryjp/polar_ekg/releases).
2. Wear an H10 with wet strap electrodes. Enable Bluetooth. Close other sensor
   apps; enable the H10's two-Bluetooth-connections setting in Polar Flow if needed.
3. Grant Nearby devices permissions (Location permission/services on Android 11
   and earlier). Notification permission is recommended for background control.
4. Tap **Find H10**, then **Scan** and your sensor, or enter its printed
   hexadecimal device ID. Connection controls stay in this sheet; use **Sensor**
   to check battery or disconnect after connecting. The live connection continues
   in the background with an ongoing notification, even before recording starts.
5. Wait for live ECG and contact; tap **Start session**. **Finish & save**
   opens paper review. **Mark event** bookmarks the latest saved ECG sample.
   The notification offers **Stop & save** and **Mark event** with the screen off.
6. Saved sessions are under **Sessions**. **Export** offers a **PDF** report or
   **EDF+** waveform, with save/share actions. Optional raw ECG/RR/HR CSV exports
   remain available under **Raw ECG / RR / HR CSV**. No ZIP is created.
   Files are not encrypted. Share only with trusted recipients.

Data stays in the app's private local SQLite database. No accounts, analytics,
cloud sync, or network permission. Android backup is disabled. Delete individual
sessions in their reports; uninstalling removes all local sessions. Exports saved
outside the app must be deleted separately. Export important sessions before
uninstalling. Keep the signing key to install future updates without data loss.

The Android application ID, source package, launcher component, and session
database keep their existing technical identifiers. In particular,
`io.github.mayberryjp.polarpaper` is intentionally unchanged so Polar EKG updates
the existing app instead of installing a separate app. Install updates over the
existing copy; do not uninstall to apply the rename. The signing key must match.

The dark live screen keeps paper, heart rate, recording status, and primary
controls visible without scrolling. **Details** opens recent metrics and rhythm flags;
**Sessions** opens recordings. Finishing a recording does not disconnect the
sensor: use **Sensor > Disconnect** or the notification's **Disconnect** action.
Set age and gender reference group once in **Menu > Settings**. This optional
profile is saved privately on the phone and is not included in exports. Definitions,
study methods, and limitations are under **Menu > Help**, not repeated on every screen.
Use **Menu > Settings > Requests and issues** to open the project's GitHub issues page.

The six KPI cards are **RMSSD**, **SDNN**, **pNN50**, **CV (RR)**, **HR min / mean / max**,
and **Arrhythmia flags**. The last card distinguishes possible ectopic beat flags
from other grouped episodes; neither is a confirmed clinical diagnosis. Tap it to
see the corresponding ECG. Counts stay unavailable (`--`) until there are enough
detected peaks, instead of implying a zero/normal result.
Additional cards show an approximate logarithmic HRV score, pNN200, detected QRS
peaks, and possible ectopic flags as a percentage of detected peaks. QRS duration
and QT/QTc are shown as unavailable because ECG boundary detection is not reliable
enough. The app does not estimate a percentage of incorrectly detected boundaries.

During live capture, **Details > Arrhythmia flags** shows the most recent 60 seconds,
updated approximately every two seconds on a background dispatcher. Select a flag
to freeze a before/during/after snapshot while streaming/recording continues.
**Back to live flags** returns to the updating list. Lost contact or stale ECG
clears the live result; a selected snapshot remains available for inspection.

## Review a recording

* **Paper** is the default, not a text report. Swipe horizontally, drag the
  timeline, or use **Earlier / Later** to read any part of the stored recording.
  Windows are queried from SQLite rather than loading an entire recording into RAM.
* **Events** shows an eight-second ECG snapshot for each manual marker or
  experimental review flag, centered on its start with up to four seconds of
  context on either side. The time axis is scaled to fit the screen; the normal
  paper view retains its standard speed. Amber shading marks the event. Context
  is limited at recording boundaries, and longer episodes extend beyond the
  snapshot. Samples are loaded from the original ECG as events become visible.
* **Details** contains the session metrics and deletion.
  Published profile-specific reference bands appear directly under the HRV values.
  In short/landscape windows, metadata and Export move
  here to leave room for the waveform.
* Existing recordings are preserved by the version-1 to version-2 database
  migration. Their event analysis runs when opened for review.

## Event review: not clinically validated

**Do not use these flags to diagnose or rule out an arrhythmia.** A lack of flags
is not a finding of normal rhythm. No clinical detector certification, sensitivity,
specificity, PAC/PVC classification, or AF diagnosis is claimed.

The QRS front end is inspired by
[Pan and Tompkins (1985)](https://doi.org/10.1109/TBME.1985.325532):
sample-rate-aware 5-18 Hz filtering, slope energy, 150 ms integration, adaptive
signal/noise thresholds, a 200 ms refractory period, T-wave rejection, and
missed-peak search-back. This adaptation is **not the original validated
implementation**. Motion, low-amplitude signals, unusual morphology, and missed
or extra detections can invalidate its results. Gaps over 30 ms and filtered
excursions over 10 mV break analysis continuity. DC baseline offsets are removed
before filtering; raw voltage offset alone no longer rejects the entire recording.

There is **no one-minute minimum**: short/long ectopic-pattern review needs eight
baseline RR intervals plus the short/long pair (**11 detected QRS peaks**).
Sustained-pattern rules need at least **30 seconds and 20 valid RR intervals**.
One clean minute is sufficient for these engineering rules, not a guarantee of
clinical detectability. The UI shows the actual detected peak count instead of a
generic "too few" message. Detector version 2 re-analyzes older cached results
when a saved recording is opened, without modifying its original samples.

Separate, unvalidated RR-pattern rules flag:

* Short/long pairs compatible with a premature-beat pattern: deviation exceeding
  both 20% of a recent RR median and 3.5 median absolute deviations, with a
  compensating long interval. This does not distinguish PAC, PVC, or artifact.
* Detected-beat intervals of at least two seconds; these may be missed detections,
  not pauses.
* At least 30 seconds of substantial RR irregularity, or sustained detected
  rates above 120 / below 45 bpm. Exercise, fitness, breathing, and artifact can
  explain flags. These are review thresholds, not medical normal limits.

Nearby same-kind flags are grouped into episodes. Possible ectopic counts sum the
short/long rule matches; other counts are grouped episodes, not overlapping window
matches or manual markers. Neither is a clinical arrhythmia burden. The detector never modifies saved ECG or
silently corrects the SDK RR used for HRV. Manual markers remain after analysis
and re-opening. Published beat/artifact classification work, such as
[Lipponen and Tarvainen (2019)](https://pubmed.ncbi.nlm.nih.gov/31314618/),
does not validate this application's independent rules.

## Reference information

After setting a profile, the RMSSD, SDNN, pNN50, and CV (RR) cards show published
**25th-75th percentile bands (IQR)** for that age/gender group. These are actual
quartiles, not ranges constructed from mean +/- standard deviation, and are not
medical normal/abnormal cutoffs. Data comes from
[Voss et al. (2015), S1 Complementary Statistics, Tables C and E](https://doi.org/10.1371/journal.pone.0118308.s001).
CVNN ratios in the source are converted to percent; pNN50 in the supplement is
already percent. No extrapolation or invented mixed-gender ranges are supplied.

The source studied 1,906 healthy adults aged 25-74 using five-minute supine ECG
after 5-10 minutes of rest, visual inspection, and ectopic/artifact correction.
The app's 60-second or whole-session, bounds-screened RR is not equivalent. The
gender option selects the source's female/male study cohort. Profiles outside
ages 25-74 or without a selected group get no fabricated range.

**pNN50 method update:** the denominator is now the number of accepted RR intervals,
matching the reference study, rather than the number of available adjacent pairs.
Only genuine adjacent pairs contribute to the numerator; rejected/missing beats
still break adjacency. Saved-session metrics are recomputed from the original RR
data, so earlier captures use this same definition when reopened. Raw CSV is unchanged.

## Sharing formats

* **PDF**: a short summary, beginning/end strips, and a before/during/after page
  for each review event. This is not a full-paper dump of an hours-long recording.
  PDFs use a light grid for printing, independent of the app's dark theme.
* **EDF+ (`.edf`)**: complete ECG and timestamped review-event annotations using
  the [EDF+ specification](https://www.edfplus.info/specs/edfplus.html).
  Discontinuous **EDF+D**, single-sample records preserve every saved sample and
  actual packet gaps without inventing zero-filled ECG. Use a reader that supports
  EDF+D, such as [EDFbrowser](https://www.teuniz.net/edfbrowser/); not all EDF readers
  support discontinuities or subsecond records. Hospital-system compatibility
  is not guaranteed; a particular system may require DICOM or SCP-ECG instead.
* EDF uses 16-bit digital samples with declared microvolt scaling. Values inside
  the default signed-16-bit microvolt range are exact; a larger captured range
  requires quantization. The header's nominal sample period is rounded down to
  fit EDF's eight-character field (about 1 ppm at 130 Hz); annotation onsets retain
  nanosecond-relative sample timing. The recording identifier retains the original
  sensor timestamp origin. Wall-clock start is approximate, not a synchronized
  clinical acquisition clock. Non-increasing acquisition timestamps stop analysis
  and EDF+ export instead of being silently reordered.
* **Raw CSV**, behind the extra export action: original ECG nanoseconds since
  2000-01-01 and integer microvolts, SDK RR/contact/break information, or HR/contact.
  Use the RR CSV, not ECG peak estimates, to reproduce the app's HRV calculations.
  CSV files are separate, not bundled. EDF+ does not contain the raw SDK RR/HR series.

## Try it without an H10

Tap **Try demo** on the live screen for an animated, clearly labeled **simulated
72 bpm** trace. No Bluetooth permissions or sensor are needed. Demo cannot record,
does not create sessions, and stops animating when the app is in the background.
Tap **Exit demo** to return to the real-sensor controls.

For a quick edit/run loop, open this folder in **Android Studio**, let Gradle
sync, create an Android 8.0+ phone in **Device Manager**, and run the **app**
configuration. Tap **Try demo**, edit the Compose UI, and use **Apply Changes**
or Run again. Prefer an emulator for development: debug/release signing keys may
differ. Do not uninstall a recording app to resolve a signing conflict without
first exporting important sessions.

With JDK 21, the Android SDK, and an emulator or USB-debugging phone connected,
these PowerShell commands build, install, and launch the app from this folder:

```powershell
.\gradlew.bat installDebug; if ($LASTEXITCODE -eq 0) { & "$env:ANDROID_HOME\platform-tools\adb.exe" shell am start -W -n io.github.mayberryjp.polarpaper/.MainActivity }
```

Set `ANDROID_HOME` to your SDK directory (Android Studio shows it in SDK Manager).
Then tap **Try demo**. This is a native Android app, not a browser/dev-server app.
The main layout is in [MainActivity.kt](app/src/main/java/io/github/mayberryjp/polarpaper/MainActivity.kt),
the expanding paper renderer in [EcgPaper.kt](app/src/main/java/io/github/mayberryjp/polarpaper/EcgPaper.kt),
and the synthetic waveform in [DemoEcg.kt](app/src/main/java/io/github/mayberryjp/polarpaper/DemoEcg.kt).
The saved-paper layout also has a **Dark saved-paper review** Compose preview in
[SessionReviewScreen.kt](app/src/main/java/io/github/mayberryjp/polarpaper/SessionReviewScreen.kt);
use it to edit the finished-session layout without a sensor or saved recording.

## Metrics and paper

* Instant HR comes from the H10, not a home-grown ECG peak detector.
* Live cards under **Details** show a **trailing 60-second** window. Reports/session-so-far use
  **the entire recorded session**. Min/max/mean HR use contact-valid received
  readings (mean is not time-weighted).
* **HRV = RMSSD**: square root of mean squared successive RR differences.
* **SDNN** (the requested standard-deviation metric): sample standard deviation
  of accepted RR intervals, denominator `n - 1`.
* **pNN50**: percentage of adjacent accepted pairs with absolute difference
  **strictly greater than 50 ms**, denominator the accepted RR interval count.
* **pNN200** uses the same denominator and adjacency rules with a **strictly
  greater than 200 ms** threshold. These metrics use bounds-screened RR, not
  ectopic-corrected NN intervals.
* **HRV log score** is `15 x ln(RMSSD in ms)` for positive RMSSD, otherwise
  unavailable. It approximates the transformation described by
  [ECG Analysis for Polar H10](https://biosignalssolutions.com/measures-stats-polarecganalysis/),
  but uses this app's bounds-screened RR without that app's unspecified noise
  filters; scores are not necessarily comparable.
* **Possible ectopic flags / peaks** divides detected short/long RR-pattern
  matches by detected QRS peaks. Both are experimental estimates; this is not
  an ectopic burden, and missed detections or insufficient context affect it.
* **CV (RR)**: `100 x SDNN / mean RR`, normalized interval variability. RMSSD,
  SDNN, and pNN50 remain the core time-domain measures. CV adds rate-normalized
  context without duplicating RMSSD as SD1 would. Spectral LF/HF is not added:
  very short captures are not a sound basis for a simple "autonomic balance" score.
  See [Shaffer & Ginsberg (2017)](https://doi.org/10.3389/fpubh.2017.00258)
  and the source study's time-domain definitions.
* RR intervals use the SDK's `rrsMs`. Accept 250-2000 ms with skin contact. HR
  accepts 1-240 bpm with contact. Rejects and gaps >5 seconds break adjacency.
  Missing RR also breaks adjacency. No ectopic correction or interpolation is
  applied to these HRV inputs:
  these are bounds-screened RR estimates, not clinically validated NN metrics.
* Insufficient data shows `--`, not zero. Short-term HRV is best compared over at
  least five minutes at rest, with similar posture/breathing. Motion/arrhythmia
  can make these estimates unsuitable.
* H10 ECG normally streams at **130 Hz**, voltage in **microvolts**. The app queries
  supported settings, uses actual sample timestamps, and does not connect gaps
  larger than 30 ms on paper. A schematic grid uses 4 dp/mm, **25 mm/s and
  10 mm/mV**. Paper fills the available
  screen space and wraps into up to four consecutive strips, oldest at the top
  and newest at the bottom right. Live preview retains 30 seconds; saved-paper
  review queries windows from the entire stored capture.
  Strip numbers count upward from the bottom (the live edge), with start/end time
  labels and a visible gutter. Time still runs from the top strip to the bottom.
  **LIVE >** and a bright cursor/dot mark the lower-right entry point for new beats.
  This is not a physical screen-size calibration. The visible time span depends
  on screen width and height; raw recording is unaffected.
* Raw ECG CSV retains SDK nanoseconds since **2000-01-01**, plus time relative to
  the first saved ECG sample. RR times are reconstructed from packet arrival;
  they are not ECG-synchronized R-peak locations.

Loss of connection or >10 seconds without ECG/HR ends the session as interrupted.
No silent auto-reconnect or joining data across separate captures. On process
termination, committed samples remain and the next app launch marks the session
interrupted. OS force-stop/power loss may lose the last in-flight transaction.
Normal finish waits for writes before reporting. Storage failures are surfaced.
Both live streaming and recording use a connected-device foreground service and
a renewed partial wake lock, and continue when switching apps or turning the
screen off. An ongoing notification distinguishes **not saving** from recording.
This uses battery: disconnect when finished. Android force-stop, explicit system
Stop, process death, or vendor battery restrictions can still stop capture.
Interrupted captures are not silently reconnected or stitched together.

## Build

Use Android Studio, **JDK 21**, Android SDK platform **35** and build-tools **35.0.0**.
The checked-in Gradle 8.13 wrapper checks its distribution SHA-256. AGP 8.13.2
supports the SDK/app's Kotlin 2.3 metadata.

Windows:

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug;
.\gradlew.bat connectedDebugAndroidTest # running emulator/device required
```

Linux/macOS: `./gradlew testDebugUnitTest lintDebug assembleDebug`.
Debug APK: `app/build/outputs/apk/debug/app-debug.apk`. Local release builds are
unsigned unless the `SIGNING_*` environment variables below are configured.

## CI and signed release delivery

[GitHub Actions](https://github.com/mayberryjp/polar_ekg/actions) runs on main,
pull requests, version tags, and manual dispatch:

* Unit tests, Android lint, debug APK artifact, and test reports.
* Android 35 emulator tests: paper-first UI, seeking and event context, SQLite
  migration/round-trip, metrics consistency, PDF rendering, EDF/CSV shape,
  interrupted-session recovery, and deletion.
* Trusted pushes/manual runs build a **signed release APK**, verify its signature,
  and upload `polar-ekg-signed` containing `polar-ekg.apk` and its checksum/certificate.
* A `v*` tag publishes those files to GitHub Releases **only after both jobs pass**.
  Installation is sideloading; this does not publish to Google Play or remotely
  install on a phone. Fork PRs never receive signing secrets.

Configure repository Actions secrets:

| Secret | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | Base64 of the release JKS |
| `ANDROID_KEYSTORE_PASSWORD` | Store password |
| `ANDROID_KEY_ALIAS` | Signing alias |
| `ANDROID_KEY_PASSWORD` | Key password |

Never commit a key/password. Keep an offline encrypted backup; losing the key
prevents updating the installed app. The workflow fails explicitly without
signing secrets, rather than passing off an unsigned release as installable.
Local signing env: `SIGNING_KEYSTORE_PATH`, `SIGNING_STORE_PASSWORD`,
`SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`. Version code is the workflow run
number; release version name is the tag without `v`.

To release from Windows:

```powershell
git tag v1.0.0
git push origin v1.0.0
```

## Verification limits

Automated tests do not simulate a real Polar H10. Before relying on a recording,
check a physical H10 on your phone: permissions denied/granted, sensor discovery,
130 Hz ECG/calibration, contact loss, background/screen-off recording, Bluetooth
loss, session report vs exported RR, and an APK update retaining saved sessions.
Battery optimizers and vendor Bluetooth stacks can still interrupt recording.
Synthetic QRS/rhythm tests, export-format tests, or any annotated-dataset checks
are engineering checks, **not clinical validation** of this H10 application.
An engineering spot check of the actual Kotlin QRS front end on the first five
minutes of [MIT-BIH Arrhythmia Database](https://physionet.org/content/mitdb/1.0.0/)
records 100, 101, 103, 105, and 106 (first channel, resampled 360 to 130 Hz using
polyphase resampling, WFDB one-to-one matching within 150 ms) yielded 1,814 matched,
2 extra, and 2 missed peaks. This limited QRS-localization check does **not** measure
ectopic/AF diagnostic accuracy, validate HRV references, or represent a clinical
study of the Polar H10 app.

The test sources also contain a **research-only** multiscale wavelet delineation
prototype inspired by [Martinez et al. (2004)](https://doi.org/10.1109/TBME.2003.821031).
It is not the published implementation and is **not used by the app**. After
development on 30 [QT Database](https://physionet.org/content/qtdb/1.0.0/) records,
an independent check on 18 records with complete QT annotations found:

- QRS estimates for 567/567 selected beats and QT estimates for 498/567; 355/567
  selected beats had QT estimates within 40 ms of their reference.
- 10/18 records passed the QRS record-mean check and 11/18 passed the QT check.
  The checks require at least 80% beat coverage and a record-mean error of at
  most 20 ms for QRS or 40 ms for QT. Estimated means are compared with the
  means of **all** selected reference beats, including missed estimates.

After extending the T-wave search window, a separate evaluation of 16 further
records (sel44 through sel52, sel803, sel808, sel811, sel820, sel821, sel840,
and sel847) yielded QRS estimates for 525/525 selected beats and QT estimates
for 499/525. Only 367/525 QRS estimates were within 20 ms and 373/525 QT
estimates were within 40 ms; 12/16 records passed each record-mean check. The
18-record results above apply to the earlier prototype, not this revision.

These are engineering checks, not clinical acceptance criteria, and neither
prototype passed the evaluation. A record mean can hide large individual
errors. Records sel35 and sel37 had no T annotations and were excluded;
other records and incomplete annotations were not assessed. QTDB annotations
use both leads, while the prototype uses only the first lead; resampling does not
validate Polar H10 recordings. QTc and morphology metrics remain unavailable.

The research benchmark also tests a tentative T-wave cross-scale screening rule.
On the previously examined 16-record set it rejected 243/525 selected beats
(46.3%), but only 226/282 accepted beats had both QRS onset within 20 ms and
T end within 40 ms of the annotations. This is a retrospective engineering
comparison, not independent validation. Scale agreement cannot determine
whether an individual boundary is correct, so this rule is not used by the app.

The optional `WaveletBenchmarkTest` expects `QTDB_BENCH` to identify a directory
and `QTDB_RECORDS` to contain comma-separated record names. Each `<name>.signal`
file contains one first-lead microvolt sample per line; each `<name>.truth` line
contains comma-separated 130 Hz sample indices for QRS onset, beat, QRS end,
T peak and T end. The [preparation script](tools/prepare_qtdb_wavelet.py) requires
Python, NumPy, SciPy, and WFDB; it reads QTDB `.hea`, `.dat`, and `.q1c` files.
It polyphase-resamples 250 Hz first-lead signals by 13/25, includes two seconds
of context on either side, and rounds annotations to the new sample grid. It
selects beats with complete QRS-onset, beat, QRS-end, T-peak, and T-end labels,
including abnormal beat symbols and T waves with an onset marker. Other or
incomplete annotations are excluded. The test
compares both supplied reference beats and the app's detected beats; the latter
are matched within 100 ms. Per-record coverage and signed interval-mean errors
appear in the unit-test XML output. QTDB is
available under the Open Data Commons Attribution License; cite Laguna et al.
(1997) and PhysioNet as requested on its database page.
Run the selected Gradle unit test with `--rerun-tasks` when changing the
environment variables, since their values are not Gradle task inputs.

Design references reviewed: store screenshots of
[ECG Analysis for Polar H10](https://play.google.com/store/apps/details?id=com.biosignalssolutions.polarh10ecganalysis)
(event-centered strips/navigation) and
[Polar Sensor Logger](https://play.google.com/store/apps/details?id=com.j_ware.polarsensorlogger)
(separate setup/graph workflows and manual markers). This app uses its own dark,
paper-first layout rather than copying their screens or stacking all charts.

## Dependency notice

Uses the [official Polar BLE SDK 8.5.0](https://github.com/polarofficial/polar-ble-sdk/tree/8.5.0)
and its [license](https://github.com/polarofficial/polar-ble-sdk/blob/8.5.0/LICENSE).
Polar/H10 names belong to Polar Electro Oy; this is an independent app.
Other dependencies include AndroidX, Kotlin, and kotlinx.coroutines; their
licenses are available from the respective upstream distributions.
