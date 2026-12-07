# Transcodr

Sideloaded Android app that converts Sony a6700 video clips (XAVC S H.264
10-bit 4:2:2, XAVC HS H.265 4:2:2) into files the phone can play and share.

Phones like the Galaxy S23 have no hardware decoder for 4:2:2 video, so the
gallery, WhatsApp and most editors can't open these clips. Transcodr decodes
them in software with FFmpeg and re-encodes to H.265 4:2:0 using the phone's
hardware encoder.

- Share clips into the app from the gallery or the Sony Creators' App, or pick them.
- Shows codec, bit depth, chroma, resolution, fps, duration and size, and
  whether a clip needs converting at all.
- Runs in the background with progress and cancel; results land in
  `Movies/Transcodr` with the original recording date.

Status: v0.1 (phone preset, 8-bit). 10-bit output and a WhatsApp preset are
next; see [PLAN.md](PLAN.md).

## Build

```
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Licence

GPL-3.0. Uses FFmpeg via [ffmpegkit-maintained](https://github.com/ffmpegkit-maintained/ffmpeg)
(GPL build with x264/x265).
