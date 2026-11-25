# unredact for Android

See what your photos give away, then scrub it. The phone counterpart of [unredact.tools](https://unredact.tools): fully on-device, no internet permission.

**Flow:** Share a photo → *Scrub with unredact* → plain-English report (WHERE / WHO / DEVICE / WHEN / HIDDEN / TRACKING) → optional face blur, QR blackout, manual black boxes → clean copy → re-scan shows `before → after` → Share / Save.

## Layout
| Path | What |
|---|---|
| `app/src/main/java/tools/unredact/app/core/` | Pure Kotlin, no Android UI deps. Container walkers (JPEG/PNG/WebP/HEIF/GIF), TIFF/EXIF, XMP, IPTC, ICC, leak regexes, YuNet decode, boarding-pass parser, container strip. Port of `unredact_tools/image.py`, `xmp.py`, `common.py`. |
| `.../scrub/` | `Analyzer` (scan → detect → scrub → re-scan) and `Scrubber` (ImageDecoder → sRGB → redact → re-encode → strip). |
| `.../vision/` | YuNet face detection on ONNX Runtime (same model as desktop), zxing-cpp for QR/barcodes. |
| `.../io/Files.kt` | Reads originals (`ACCESS_MEDIA_LOCATION` + `setRequireOriginal`, or Android hides GPS), neutral output names, share/save. |
| `.../ui/` | Compose screens; colors from the site's `site.css`. |
| `fixtures-src/` | Generates leaky test images and golden findings from the desktop tool. |

## Build & test
```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:testDebugUnitTest      # 23 JVM tests (Robolectric, native graphics)
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:bundleRelease          # needs keystore.properties, see PLAY_STORE.md
```

## What the tests prove
- **Desktop parity:** every (severity, title) the desktop scanner reports on each fixture, the app reports too (`*.golden.tsv`, regenerate with `fixtures-src/make_goldens.sh`).
- **Scrub = 0 leaks:** every fixture's clean copy re-scans to zero, through the real Skia decode/encode path. The outputs land in `app/build/scrubbed/`; the desktop scanner also reports zero on them:
  `for f in app/build/scrubbed/*; do fixtures-src/.venv/bin/unredact.tools scan --fast "$f"; done`
- **Rotation** is baked into pixels; **manual boxes** are solid black; **face blur** destroys detail.
- **YuNet decode** matches OpenCV `FaceDetectorYN` on raw tensors from a public-domain NASA photo (`make_yunet_reference.py`).
- **Fuzzing:** 600 truncated/bit-flipped files never crash the scanner.
- **No network:** the merged manifest requests only `ACCESS_MEDIA_LOCATION` (ONNX Runtime's INTERNET is stripped).

Not covered by JVM tests (needs a device): ONNX Runtime and zxing native calls, HEIC/AVIF decode, the UI.

## Known gaps / next
- ONNX Runtime is ~14 MB of the ~16 MB per-device download. A lighter runtime (or a hand-written YuNet forward pass) would get the app under 5 MB.
- v1.1: PDFs and Office docs, OCR-based text redaction, license plates.
- Ultra HDR / MPF gain maps are dropped on scrub (the clean copy is SDR).
