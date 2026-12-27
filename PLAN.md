# Transcodr: plan

Converts Sony a6700 clips on the Galaxy S23 so they play in the gallery and
can be shared in WhatsApp. Personal app, sideloaded, Kotlin + Compose, arm64 only.

## Interview results (2026-12-07)

| Question | Answer |
|---|---|
| Formats recorded | XAVC S **H.264 10-bit 4:2:2** and XAVC HS **H.265** (4:2:0 or 4:2:2) |
| v1 priority | **Phone playback** preset first, WhatsApp after |
| Phone preset default | **4K HEVC 10-bit 4:2:0** |
| S-Log3 | Never or rarely, so no LUT |
| Transfer | Sony Creators' App, so clips end up in shared storage and the share sheet |
| PC fallback | Not wanted. Android only |

## The core problem

The S23 has no hardware decoder for **4:2:2** (H.264 or HEVC), so those clips
must be **decoded in software**, and everything that uses MediaCodec for
decoding fails (gallery, WhatsApp, Media3 Transformer).

## Technical decisions

- **FFmpeg:** `dev.ffmpegkit-maintained:ffmpeg-kit-min-gpl:8.1.7` from Maven
  Central. It's a maintained fork of the retired ffmpeg-kit with the same API
  (`com.arthenica.ffmpegkit`). It contains the H.264/HEVC software decoders,
  `hevc_mediacodec`/`h264_mediacodec`, `libx264`/`libx265` and native AAC.
  It's GPL-3.0, which fits because the repo is GPL-3.0.
- **FFmpeg's MediaCodec encoder only takes 8-bit input** (yuv420p/nv12; checked
  in `libavcodec/mediacodecenc.c`). So:
  - **Engine 1 (v0.1):** FFmpeg decodes in software, then hardware HEVC
    encodes it in **8-bit** 4:2:0 (`hevc_mediacodec`), in one FFmpeg command.
    It's simple and good for non-Log footage.
  - **Engine 2 (v0.2), the 10-bit default the user asked for:** FFmpeg decodes
    and converts to `p010le`, then writes raw frames into a pipe. Kotlin feeds
    them into MediaCodec HEVC **Main10** (`COLOR_FormatYUVP010`) and gets an
    HEVC elementary stream. A final FFmpeg remux (`-c copy`) adds the audio
    (AAC) and metadata. A 4K P010 frame is 24.9 MB, so at about 15 fps decode
    that's about 370 MB/s through the pipe, which is fine.
  - `libx265` stays as an "if all else fails" fallback (much too slow for 4K
    on the phone, maybe 1–2 fps).
- **Media3 Transformer:** not used. 4:2:0 files already play anyway, so for
  the phone preset they get a "doesn't need conversion" note.
- **Output:** first a temp file in the app cache (MP4 needs seekable output,
  and this keeps half-finished files out of the gallery). Then it's copied into
  MediaStore `Movies/Transcodr` with `IS_PENDING`, `DATE_TAKEN` taken from the
  clip's `creation_time`, and `-map_metadata 0`.
- **Background:** a foreground service (`mediaProcessing`, available from
  API 35, otherwise `dataSync`), a partial wake lock, a notification with
  progress and Cancel, and the thermal status shown (pause at SEVERE, later).

## Presets

| Preset | Video | Audio | Container |
|---|---|---|---|
| **Phone** (v0.1 8-bit, v0.2 10-bit) | HEVC 4:2:0, same resolution and frame rate, 45 Mbit/s at 4K, 15 at 1080p | AAC 192k stereo | MP4, `hvc1` tag |
| **WhatsApp** (v0.3) | H.264 8-bit 4:2:0, 720p, 25/30 fps | AAC 128k | MP4, `+faststart` |

WhatsApp limits (official FAQ, checked 2026-12-07): media is **100 MB / 720p**
(64 MB / 480p on slow connections), documents up to 2 GB. The WhatsApp preset
computes the bitrate from the duration so the file fits under ~95 MB. If even
720p at ≥ 1.5 Mbit/s doesn't fit, the app suggests "send as document".

## Milestones

1. **v0.1:** share-in plus file picker, probe (codec, profile, bit depth,
   chroma, resolution, fps, duration, size), "needs conversion?" detection,
   phone preset with Engine 1, foreground service with progress and cancel,
   gallery output, share button. Batch queue: multiple clips are processed one
   after another.
2. **v0.2:** Engine 2 (10-bit hardware) is the only engine. Engine 1 was dropped
   because seeking froze in its output (parameter sets only in frame 1).
3. **v0.3:** WhatsApp HD preset: H.264 720p, 25/30 fps, bitrate from duration to stay under 95 MB, warning when it cannot fit (WhatsApp HD caps at 720p; 1080p only as document).
4. **v0.4:** presets Phone 4K, Phone 1080p, WhatsApp HD, WhatsApp file (1080p H.264, ≤ 1.9 GB). Next: trimming, thermal pause, v1.0 cleanup.
5. **v0.5–0.6:** trimming with preview frames, compact header, settings
   (technical preset names, free codec × resolution choice).
6. **v1.0.0 (2026-12-07):** thermal pause, diagnostics removed, release-signed.
7. **v1.1.0:** auto mode, originals to bin (settings; parallel conversions tried and removed);
   S-Log3/HLG colour fix, stabilisation, 9:16 crop, slow motion, photo from
   video, per-preset size estimate.

## Test plan

Real a6700 clips on the S23: XAVC S 4K 25p 10-bit 4:2:2, 4K 50p, 100p,
XAVC HS 4:2:2. Check that the output plays in the Samsung gallery, that
the date is right, that the colours match, and the speed (fps) and
temperature.

## Open points (as of 2026-12-07, v1.1.0)

**Not yet tested on the S23** (shipped in 1.1.0 at the owner's request, to be
tested in daily use; a 1.1.1 follows if something is off):
- Colour fix S-Log3 → Rec.709 and HLG → Rec.709 (computed LUT; check skin
  tones and highlights against the camera's own LUT look).
- Stabilisation (vid.stab, two passes; check speed and the zoom).
- 9:16 crop with position slider.
- Slow motion 2×/4× (50p/100p clips). Since 1.3.0 the app asks about 4× when a
  100 or 120 fps clip is added (`SlowMo.kt`).

**Offered, not decided:**
- Auto mode folder filter: "all folders" (current) or only the Creators' App
  folder.
- From the feature list: audio only (M4A), update check against GitHub
  releases, faster decoding.

**Decided against:**
- Two conversions at once (made the phone sluggish, removed in 1.1.0).
- Sharing several clips to WhatsApp at once.
