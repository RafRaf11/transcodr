# Notes for Claude

**Transcodr**: Android app (Kotlin/Compose, arm64 only) that converts Sony a6700
clips on the owner's Galaxy S23 so they play in the gallery and can be shared
in WhatsApp. Plan, milestones and **open points**: `PLAN.md`.

## Key facts

- The S23 has **no hardware decoder for 4:2:2** (H.264 or HEVC). Those clips are
  decoded in software by FFmpeg.
- FFmpeg comes from `dev.ffmpegkit-maintained:ffmpeg-kit-min-gpl:8.1.7` (a
  maintained fork of the retired ffmpeg-kit; package `com.arthenica.ffmpegkit`).
  It includes `hevc_mediacodec`, `h264_mediacodec`, `libx264`, `libx265` and aac.
- **Engine 2 is the only engine** (`Engine.kt`): FFmpeg decodes to raw
  P010 (or NV12) into a named pipe, Kotlin feeds MediaCodec HEVC (Main10 when
  the encoder offers P010), MediaMuxer writes the MP4, then FFmpeg stream-copies
  it with `-map_metadata` from the source and `+faststart`.
- **Why not `hevc_mediacodec`:** it only takes 8-bit input, and on the S23 it
  wrote VPS/SPS/PPS only into the first frame (`global headers: 0kB`). The
  gallery froze on every seek although keyframes came every 1 s (verified
  2026-12-07 on a real 4K50 4:2:2 clip).
- ffmpeg-kit closes a SAF descriptor after one FFmpeg call: get a fresh
  `getSafParameterForRead` for every call.
- The fork's POM omits `com.arthenica:smart-exception-java`; without it
  `FFmpegKitConfig` fails to load.
- **Portrait clips** carry a display matrix (90°). Decode with `-noautorotate`
  (frames stay w×h as probed), give MediaMuxer `setOrientationHint`, and set
  `-display_rotation` in the remux. Auto-rotated frames are h×w and were read
  as garbage (2026-12-07).
- Encoder input is `getInputImage`: P010 for 10-bit, flexible NV12 for 8-bit.
  An encoder test (v0.2.2–v0.5) showed Image, linear buffer and Surface
  (ImageWriter) input all work on the S23 once rotation is right; v1.0 keeps
  only the Image path.
- **Thermal pause:** at `THERMAL_STATUS_SEVERE` the engine stops feeding frames
  until the phone is back at LIGHT (FFmpeg blocks on the full pipe meanwhile).
- **WhatsApp HD passes a file through untouched** when it is H.264 720p at
  ≤ ~2.4 Mbit/s (verified 2026-12-07: same sample bytes, only re-interleaved).
  At 6 Mbit/s it re-encoded to 2.56 Mbit/s; Standard quality gives 480p
  at 1.4 Mbit/s. Keep `WA_MAX_VIDEO` at WhatsApp's own rate.
- The run log (`Diag.kt`, incl. a keyframe check of each output) can be copied
  from failed jobs; after a crash the app shows Android's exit reason.
- Measured on the S23 (2026-12-07): 4K50 H.264 4:2:2 → 10-bit HEVC runs at
  ~9–10 fps, so 31 s of footage takes ~3 min.
- Output: temp file in `cacheDir`, then a copy into MediaStore
  `Movies/Transcodr` (`IS_PENDING`, `DATE_TAKEN` from `creation_time`).
- **Effects (v1.1, `Effects.kt`):** colour fix via a 33³ LUT computed from the
  S-Log3 / HLG curves (no Sony LUT files), `lut3d` on rgb48 then back to BT.709
  limited YUV; stabilisation = `vidstabdetect` pass + `vidstabtransform`;
  9:16 crop only for clips displayed in landscape; slow motion keeps every frame
  and timestamps them at fps/factor (no audio). HLG sources going to an 8-bit
  output get the HLG fix automatically.
- **Slow motion question (v1.3, `SlowMo.kt`):** `Job.asksSlowMo` = Ready, 100/120 fps
  (`Effects.asksSlowMo`, 1 % tolerance), not answered yet. Auto mode never asks and
  keeps normal speed. Closing the dialog counts as normal speed.
- **Auto mode (`AutoConvert.kt`):** JobScheduler content trigger on MediaStore
  videos (re-armed after each run and on boot); starting the service from the
  background needs the battery-optimisation exemption, else a notification.
- **One conversion at a time.** Two in parallel (v1.1.0-rc1) made the phone
  sluggish; the owner had it removed. Don't bring it back as a default.
- Pure logic (`Clip.kt`, `Presets.kt`, `Effects.kt`) is unit-tested without Android. Keep it
  free of Android/org.json so the tests stay on the JVM.

## Owner's preferences

- Icon follows the Nightline design system (see the memory note / Wattline).
- Compact UI like Homeping: `Compact.kt` (`CompactScale`: dp × 0.88, text × 0.77; `compactTypography()`, line height 1.3 em) wraps the whole tree.
- Colours, theme, top bar and settings page are in `Nightline.kt`, the same file in all of the owner's Compose apps:
  change it everywhere or not at all. `Palette.kt` holds the same colours under short names (Navy = background,
  NavyCard, Teal, Amber, Ink = text, …); `Palette.dark` follows `Look` and is set at the top of the screen.
- Texts stand in both languages where they are used: `tr("English", "Deutsch")` (`Lang.kt`); language and light/dark
  follow the phone unless chosen in the settings.
- Owner records XAVC S 10-bit 4:2:2 and XAVC HS; rarely S-Log3 (no LUT).
- Android only, no PC tool.

## Build

`JAVA_HOME=~/tools/jdk17 ANDROID_HOME=~/tools/android-sdk ./gradlew :app:testDebugUnitTest :app:assembleDebug`
CI (`.github/workflows/ci.yml`) builds the debug APK on every push and PR.

## Workflow

`main` is protected (CI `build` required, admins too): work on a branch, open a PR,
wait for CI, and merge once the owner says it works.

## Releases

- **Release key:** `~/.android-keys/transcodr-release.jks`, passwords in
  `~/.android-keys/transcodr.properties`; `local.properties` points at it via
  `signingProperties=`. Never commit either. Losing the key means users must
  uninstall to update.
- Build `./gradlew :app:assembleRelease`, upload
  `app/build/outputs/apk/release/app-release.apk` as `transcodr-vX.Y.Z.apk` to a
  GitHub release. **Test builds are release-signed too** (pre-releases), so the
  owner can install them over the release without uninstalling.
- v1.0.0 (2026-12-07): versionCode 100. v1.1.0: versionCode 110. v1.1.1: 111.
- **Release builds use R8** (`isMinifyEnabled`, `isShrinkResources`) and
  compressed native libs: APK 43.8 → 11.7 MB. `app/proguard-rules.pro` keeps
  `com.arthenica.**` because libffmpegkit.so calls back into Java by name; any
  new JNI/reflection use needs a keep rule too. Test the **release** APK, not
  only debug. A custom FFmpeg build without x264/x265/xvid would save another
  3–5 MB (not done).
