# unredact for Android

See what your photos and documents give away, then scrub it. The phone counterpart of [unredact.tools](https://unredact.tools): fully on-device, no internet permission.

**Flow:** Share a file → *Scrub with unredact* → plain-English report (WHERE / WHO / DEVICE / WHEN / HIDDEN / TRACKING) → optional face blur, QR blackout, pixelation blackout, tracking-dot removal, manual black boxes → clean copy → re-scan shows `before → after` → Share / Save.

**File types:** JPEG, PNG, WebP, HEIC, AVIF, GIF (photos); PDF (raster scrub: every page rebuilt from pixels); DOCX, XLSX, PPTX and their macro variants (properties, comments, tracked changes, hidden content and embedded-image metadata removed).

## Install and test it

**You need:** a phone or tablet on **Android 10 (API 29) or newer**, or an emulator. No account, no Play Store, no internet on the device.

### 1. Get the APK

Either build it (see below) or use one someone already built:

- Signed release: `app/build/outputs/apk/release/app-release.apk` (smallest, what testers should use)
- Debug: `app/build/outputs/apk/debug/app-debug.apk` (bigger, works without a signing key)

A fresh clone has no APK. Build the debug one, which needs no key:

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:assembleDebug
# -> app/build/outputs/apk/debug/app-debug.apk
```

The release build needs `keystore.properties` and an upload key; see [PLAY_STORE.md](PLAY_STORE.md) §1.

### 2a. Install over USB (adb)

```sh
# with a phone plugged in and USB debugging on, or an emulator running:
adb devices                          # your device should be listed
adb install -r app/build/outputs/apk/debug/app-debug.apk
# or: ./gradlew :app:installDebug
```

If the install fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, a copy signed with a different key is already installed (for example the Play version):

```sh
adb uninstall tools.unredact.app
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 2b. Install from the phone

Copy the APK to the phone (USB, Drive, email), tap it in the file manager, and allow "install unknown apps" for that app when Android asks.

### 3. Try it

Open the app or share a file to it, then check:

- [ ] **Photo**: share a camera photo → report shows GPS/time/device → *Scrub* → the clean copy says `before → after` and the after count is 0.
- [ ] **Faces / QR**: a photo with people and a QR code → both are offered → blur and blackout → re-scan finds none.
- [ ] **Permission denied**: say no to "media location" → the app still scans, and warns that Android is hiding GPS.
- [ ] **PDF**: share a PDF → author/attachments/JavaScript/revisions are listed → scrub → the result is a fresh image-only PDF that re-scans clean.
- [ ] **Office**: share a `.docx`, `.xlsx` or `.pptx` → author and tracked changes appear → scrub → re-scan has no author.
- [ ] **Tracking dots**: scan a page printed on a colour laser printer → dots are detected, and decoded if it is a Xerox DocuColor.
- [ ] **Share / Save**: the clean copy opens in another app; Save puts photos in `Pictures/unredact` and documents in `Downloads/unredact`.

Testing on an emulator: create one in Android Studio's Device Manager (API 29+), start it, then `adb install -r ...`.

### Report a bug

Open an issue with: device and Android version, the file type, what you expected, what happened, and a logcat snippet:

```sh
adb logcat -d | grep -i unredact
```

Never attach the real file if it is sensitive; a generated lookalike or a cropped screenshot is enough.

## Build it yourself

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:testDebugUnitTest      # 44 JVM tests (Robolectric, native graphics)
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease        # needs keystore.properties, see PLAY_STORE.md
./gradlew :app:bundleRelease          # Play upload bundle (.aab)
```

The SDK platform is `android-37.2`; install it with `sdkmanager "platforms;android-37.2"` if Gradle asks.

## Layout
| Path | What |
|---|---|
| `app/src/main/java/tools/unredact/app/core/` | Pure Kotlin, no Android UI deps. Container walkers (JPEG/PNG/WebP/HEIF/GIF), TIFF/EXIF, XMP, IPTC, ICC, leak regexes, YuNet decode, boarding-pass parser, container strip. Port of `unredact_tools/image.py`, `xmp.py`, `common.py`. |
| `app/.../core/Pdf.kt`, `Office.kt` | PDF and Office Open XML scanning + sanitizing (PdfBox-Android for PDFs; zip + DOM for Office). |
| `.../core/PrinterDots.kt`, `Pixelation.kt` | Printer tracking dots (detect, decode Xerox DocuColor, remove) and reversible-mosaic detection, both pure Kotlin. |
| `.../scrub/` | `Analyzer` (scan → detect → scrub → re-scan), `Scrubber` (ImageDecoder → sRGB → redact → re-encode → strip) and `PdfRaster` (render pages, redact page 1, rebuild as image-only PDF). |
| `.../vision/` | YuNet face detection (same model as desktop) run by `core/TinyOnnx.kt`, a ~300-line pure-Kotlin ONNX interpreter; zxing-cpp for QR/barcodes. |
| `.../io/Files.kt` | Reads originals (`ACCESS_MEDIA_LOCATION` + `setRequireOriginal`, or Android hides GPS), neutral output names, share/save. |
| `.../ui/` | Compose screens; colors from the site's `site.css`. |
| `fixtures-src/` | Generates leaky test images and golden findings from the desktop tool, the showcase photo and the feature graphic. |
| `store/` | Play listing graphics. |

## What the tests prove
- **Desktop parity:** every (severity, title) the desktop scanner reports on each fixture, the app reports too (`*.golden.tsv`, regenerate with `fixtures-src/make_goldens.sh`).
- **Scrub = 0 leaks:** every fixture's clean copy re-scans to zero, through the real Skia decode/encode path. The outputs land in `app/build/scrubbed/`; the desktop scanner also reports zero on them:
  `for f in app/build/scrubbed/*; do fixtures-src/.venv/bin/unredact.tools scan --fast "$f"; done`
- **Rotation** is baked into pixels; **manual boxes** are solid black; **face blur** destroys detail.
- **Face detection** matches OpenCV: every raw output tensor of the Kotlin forward pass is within 1e-3 of OpenCV DNN on the same input, and the shipping `FaceDetector` finds the same 3 faces in a public-domain NASA photo, at 1280px and at 12.6 MP (tiled). After *Blur faces*, YuNet finds none (`make_yunet_reference.py`, `FaceDetectorTest`).
- **Fuzzing:** 600 truncated/bit-flipped files never crash the scanner.
- **No network:** the merged manifest requests only `ACCESS_MEDIA_LOCATION`.
- **Tracking dots:** a synthetic page encodes to a DocuColor matrix, is detected on a grid, decodes back to the same serial and print time, and the dots are then removed.
- **Pixelation:** a regular mosaic is found with its block size; a smooth gradient is not.
- **PDF:** document info (author, subject) is found, stripped by `stripMetadata`, and incremental updates are flagged.
- **Office:** a minimal docx yields its author and tracked changes; sanitize drops `docProps`, accepts changes and leaves no author behind.
- **UI:** `ScreenshotTest` drives the real share flow (intent → analysis → region editor → scrub → done) and renders every screen; the store screenshots in `store/` come from it.

Not covered by JVM tests: zxing-cpp native calls, HEIC/AVIF decode, share-sheet integration, PdfRenderer output, and ML Kit (not used). These need a device or emulator; see PLAY_STORE.md §5.

## Known gaps / next
- OCR-based text redaction and license-plate reading: the desktop uses tesseract, which the app deliberately doesn't bundle. Scene analysis on the desktop calls an AI model, which the app can't do without a network.
- PDF: hidden text under redaction boxes and object-level revision recovery are not ported; the raster scrub removes them anyway. Redactions apply to page 1 only (the page the UI shows).
- Office: embedded objects and macros are reported, not removed; hidden text is reported, not deleted.
- Ultra HDR / MPF gain maps are dropped on scrub (the clean copy is SDR).
