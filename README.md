<p align="center">
  <img src="docs/icon.svg" width="112" alt="Transcodr icon: an amber play triangle above a teal line that settles down">
</p>

<h1 align="center">Transcodr</h1>

<p align="center">
  <b>Turn Sony a6700 4:2:2 clips into videos your phone can play and share.</b><br>
  An Android app, using FFmpeg and the phone's hardware encoder.
</p>

Android app that converts Sony a6700 clips (XAVC S H.264 10-bit 4:2:2,
XAVC HS H.265 4:2:2) into files a phone can play and share.

Phones like the Galaxy S23 have no hardware decoder for 4:2:2 video, so the
gallery, WhatsApp and most editors can't open these clips. Transcodr decodes
them in software with FFmpeg and encodes with the phone's hardware encoder.

<p align="center">
  <img src="docs/screenshots/clip.png" width="260" alt="A 4K clip from the Sony a6700, with its codec details and the expected output sizes">
  <img src="docs/screenshots/options.png" width="260" alt="Options for a clip: colours, stabilising, crop to 9:16 and slow motion">
  <img src="docs/screenshots/converting.png" width="260" alt="Three clips in the queue: one done, one converting with speed and time left, one waiting">
</p>

<p align="center">
  <img src="docs/screenshots/tablet-converting.png" width="540" alt="The queue on a tablet held sideways">
  <img src="docs/screenshots/tall-options.png" width="250" alt="The options on a tablet held upright">
</p>

<p align="center"><sub>Phone and tablet, with made-up clips.</sub></p>

## Presets

| Preset | Output | Use |
|---|---|---|
| H.265 10-bit 4K | original resolution and frame rate | gallery, full quality |
| H.265 10-bit 1080p | 1080p, original frame rate | gallery, about a third of the size |
| H.264 720p | 720p, 25/30 fps, ≤ 2.4 Mbit/s | WhatsApp with HD on: sent unchanged |
| H.264 1080p | 1080p, up to 50/60 fps, ≤ 1.9 GB | WhatsApp via 📎 → Document |

Settings can switch the chips to use-case names (Phone 4K, Phone 1080p,
WA 720p, WA 1080p) or replace the presets with a free choice of codec
(H.265 10-bit / 8-bit, H.264) and resolution (original / 1080p / 720p).

## Features

- Share clips in from the gallery or the Sony Creators' App, or pick them.
- Shows codec, bit depth, chroma, resolution, frame rate, duration and size,
  and whether a clip needs converting.
- Trim start and end with preview frames.
- Queue of clips, converted in the background with progress and cancel;
  pauses automatically when the phone gets too hot.
- Portrait clips stay upright; the recording date is kept.
- Results land in `Movies/Transcodr`, with a Share button.
- Per clip: S-Log3/HLG → normal colours (computed 3D LUT), stabilisation
  (vid.stab, two passes), 9:16 crop with adjustable position, slow motion for
  50p/100p clips, and full-resolution photos from the trim view.
- Add a 100 or 120 fps clip and the app asks whether to make it 4× slower, at
  25 or 30 fps (can be switched off in the settings).
- Each card shows the expected size for every preset.
- Settings: auto mode (converts new clips the phone
  can't play, optionally only while charging); offer to move originals to the bin.

## Build

```
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release builds are signed when `local.properties` has
`signingProperties=/path/to/transcodr.properties` (storeFile, storePassword,
keyAlias, keyPassword).

## Licence

GPL-3.0. Uses FFmpeg via [ffmpegkit-maintained](https://github.com/ffmpegkit-maintained/ffmpeg)
(GPL build with x264/x265).
