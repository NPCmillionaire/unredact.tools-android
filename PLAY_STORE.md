# Google Play submission kit

Everything Play Console asks for, pre-filled. Items marked **YOU** need your account or a device.

**1.1.0 (versionCode 2) - what's new (Play "Release notes", <500 chars):**
```
Now handles more than photos:
• PDFs: rebuilt page by page from pixels, so authors, attachments, JavaScript, unapplied redactions and earlier revisions are gone.
• Word, Excel and PowerPoint: removes document properties and comments, accepts tracked changes, strips metadata from embedded images.
• Printer tracking dots: detects the yellow dot grid, decodes the printer serial and print time (Xerox DocuColor) and removes it.
• Pixelated regions are flagged as possibly reversible and can be blacked out.
```

## 1. Account and testing gate (YOU)
- [ ] Developer account ($25). New *personal* accounts must run a **closed test with 12+ testers opted in for 14 consecutive days** before production access opens. Start this first; it's the long pole.
- [ ] Generate an upload key (keep it out of git; `keystore.properties` and `*.jks` are gitignored):
  ```sh
  keytool -genkeypair -v -keystore ~/keys/unredact-upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000
  printf 'storeFile=/Users/cam/keys/unredact-upload.jks\nstorePassword=…\nkeyAlias=upload\nkeyPassword=…\n' > keystore.properties
  ./gradlew :app:bundleRelease   # -> app/build/outputs/bundle/release/app-release.aab
  ```
- [ ] Enroll in Play App Signing (default). Upload the `.aab`, not an APK. Play serves per-ABI splits: ~3.5 MB download (universal APK is 4.8 MB).

## 2. Store listing
**App name** (30 max): `unredact: Photo Metadata Scrub` (30)

**Short description** (80 max):
`See the GPS, serials & hidden video in your photos. Make a clean copy. Offline.` (79)

**Full description** (4000 max):
```
Every photo or document you share can carry more than what's on screen: the exact GPS spot where it was taken, your phone's model and serial number, the time to the second, an uncropped thumbnail of the original, and on many phones a few seconds of hidden video.

unredact shows you, in plain English, what the person you send a file to can learn, then makes a clean copy and re-scans it to prove nothing survived.

WHAT IT FINDS
• WHERE: GPS coordinates, altitude, compass direction, city/country tags, time-zone
• WHO: author and owner names, usernames in file paths, emails, tagged people, visible faces
• DEVICE: phone make/model, camera and lens serial numbers, vendor MakerNote blobs
• HIDDEN: motion-photo video, uncropped thumbnails, appended files, depth/HDR maps, AI-generation prompts
• TRACKING: unique image IDs, document IDs, Content Credentials (C2PA) manifests, printer tracking dots (often the printer serial and print time)
• QR codes and boarding-pass barcodes that decode to your name and booking reference
• In PDFs: author, producer, attachments, JavaScript, unapplied redactions, form fields, earlier revisions
• In Word/Excel/PowerPoint: author and last-modified-by, comments and their authors, tracked changes, hidden text/sheets/slides, speaker notes, embedded objects, macros, external links

WHAT IT DOES
• Rebuilds each photo from its visible pixels only, so no metadata block can survive
• Bakes in rotation so the clean copy looks right everywhere
• Blurs faces irreversibly (not a reversible mosaic)
• Blacks out QR codes, barcodes, pixelated regions and any area you mark
• Removes printer tracking dots
• Rebuilds PDFs page by page from pixels; cleans Office properties, comments and tracked changes
• Renames files so the name doesn't reveal the capture date
• Re-scans the result and shows you the before → after count

HOW TO USE
Share a photo or document → "Scrub with unredact" → Share clean copy. Or open the app and choose files.

PRIVATE BY DESIGN
unredact has no internet permission: it physically cannot upload your files. No accounts, no ads, no analytics. Everything runs on your phone.

Works with JPEG, PNG, WebP, HEIC and AVIF photos, PDFs, and Word, Excel and PowerPoint documents. From the makers of the unredact.tools desktop and web scanner.
```

**Category:** Tools · **Tags:** Privacy, Photo editing · **Contact email (YOU):** a support address · **Website:** https://unredact.tools

**Graphics:** ready in `store/`: `icon_512.png`, `feature_graphic_1024x500.png`, and 4 phone screenshots (1233×2463) of the real app: Home → review (faces blurred, 18 leaks) → region editor → "18 → 0". Regenerate:
```sh
./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*' && cp app/build/screenshots/*.png store/
fixtures-src/.venv/bin/python -I fixtures-src/make_feature_graphic.py
```
The demo photo is a public-domain NASA portrait with invented Pixel metadata (`fixtures-src/make_showcase.py`).

## 3. App content declarations
**Privacy policy URL:** `https://unredact.tools/privacy#android`. The section is in PR #4 of the desktop repo (based on `chrome-extension`); **/privacy is a 404 until that's deployed.** Text:
> The unredact Android app processes photos and documents entirely on your device. It does not request internet access, so it cannot transmit files, results or any other data. It does not collect personal or device data, use analytics, or show ads. Clean copies are written to the app's private cache (deleted after an hour) and, only if you tap Save, to Pictures/unredact (photos) or Downloads/unredact (documents) on your device. The app requests "media location" only so Android lets it read GPS tags it needs to show you; that data never leaves your phone.

**Data safety form**
| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **No** |
| Is all of the user data collected by your app encrypted in transit? | N/A (none collected) |
| Do you provide a way for users to request that their data be deleted? | N/A (none collected) |

Justification you can cite: manifest declares no `INTERNET` permission (verify: `aapt2 dump permissions app-release.apk`). Face detection, tracking-dot decoding and pixelation detection are pure Kotlin; the native libraries are zxing-cpp (barcode decoding) and PdfBox-Android (PDF parsing), neither of which has network code.

**Permissions**
- `ACCESS_MEDIA_LOCATION`: not a restricted permission; no declaration form. Rationale (shown in-app): without it Android hides GPS from the scan while leaving it in the file.
- No storage permissions: uses the system file picker, share intents, and MediaStore writes of its own files.

**Content rating (IARC questionnaire):** category Utility/Productivity; answer No to violence, sexual content, gambling, user-generated content sharing, location sharing (the app shows location metadata to the user but does not share it). Expected: Everyone / PEGI 3.

**Target audience:** 18+ (avoid "Designed for Families" obligations); not directed at children.

**Ads:** No. **Government app:** No. **Financial features:** None. **Health:** None.

## 4. Policy framing notes
- Describe it as checking **your own** photos before sharing. Avoid "unredact other people's documents" phrasing in the listing; reviewers read the name literally.
- Monetization later: digital unlocks sold in-app must use **Play Billing** (the site's token/credit model can't be sold in-app via outside payment).

## 5. Pre-launch checks
Done on an Android 37 emulator with the signed, R8-minified release APK (2026-11-25):
- [x] Picker, 4 photos at once (JPEG, HEIC, PNG screenshot, QR photo): all decoded; HEIC GPS shown
- [x] Pixel-style photo: GPS, serial, owner, motion-photo video flagged; 3 faces found, blur on by default
- [x] Boarding-pass PDF417 decoded and parsed (name + booking ref, CRITICAL); Wi-Fi QR decoded; both blacked out
- [x] Scrub all → every card 0 leaks; Save → Pictures/unredact; the desktop scanner also reports no leaks on the saved files
- [x] Share sheet opens with all 4 copies (we're excluded from our own sheet)
- [x] Location permission denied: Android really does hide GPS (report drops it), and the review screen now says so
- [ ] **YOU, on a real phone:** share from Google Photos / Samsung Gallery (adb can't grant media URIs, so the share-in path was only tested via the picker), and a 48–200 MP photo
- [ ] Play pre-launch report (runs automatically on upload to a test track): no crashes

Note for the listing: on Android 13+, asking for media location shows the system "Allow unredact to access photos and videos?" dialog. Home explains why before you tap Choose photos; the review screen explains what's missing if you say no.
