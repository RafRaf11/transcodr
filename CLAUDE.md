# Notes for Claude

**Transcodr**: Android app (Kotlin/Compose, arm64 only) that converts Sony a6700
clips on the owner's Galaxy S23 so they play in the gallery and can be shared
in WhatsApp. Plan and milestones: `PLAN.md`.

## Key facts

- The S23 has **no hardware decoder for 4:2:2** (H.264 or HEVC). Those clips are
  decoded in software by FFmpeg.
- FFmpeg comes from `dev.ffmpegkit-maintained:ffmpeg-kit-min-gpl:8.1.7` (a
  maintained fork of the retired ffmpeg-kit; package `com.arthenica.ffmpegkit`).
  It includes `hevc_mediacodec`, `h264_mediacodec`, `libx264`, `libx265` and aac.
- **FFmpeg's `*_mediacodec` encoders take only 8-bit input** (yuv420p/nv12).
  10-bit HEVC output needs Engine 2 (pipe → Kotlin MediaCodec Main10, P010),
  see `PLAN.md`.
- Output: temp file in `cacheDir`, then a copy into MediaStore
  `Movies/Transcodr` (`IS_PENDING`, `DATE_TAKEN` from `creation_time`).
- Pure logic (`Clip.kt`, `Presets.kt`) is unit-tested without Android. Keep it
  free of Android/org.json so the tests stay on the JVM.

## Owner's preferences

- Icon follows the Nightline design system (see the memory note / Wattline).
- Owner records XAVC S 10-bit 4:2:2 and XAVC HS; rarely S-Log3 (no LUT).
- Android only, no PC tool.

## Build

`JAVA_HOME=~/tools/jdk17 ANDROID_HOME=~/tools/android-sdk ./gradlew :app:testDebugUnitTest :app:assembleDebug`
CI (`.github/workflows/ci.yml`) builds the debug APK on every push and PR.

## Workflow

`main` is protected (CI `build` required, admins too): work on a branch, open a PR,
wait for CI, and merge once the owner says it works.
