# XDR Photo Converter (Android V1)

Native, offline Android app for OPPO Reno15 / Android 14+. Converts selected SDR JPEGs to JPEG/R-style HDR and overwrites their existing MediaStore entries after Android grants batch write access. No Internet permission, account, server, or third-party runtime dependencies.

## Build / install
1. Extract the project and open the `XdrPhotoConverter` folder (containing settings.gradle) in Android Studio.
2. Install Android SDK Platform 35, a JDK 17 or newer, and Gradle 8.9 (AGP 8.7.3). In Android Studio, select a local Gradle 8.9 installation under Settings > Build, Execution, Deployment > Build Tools > Gradle, or generate a wrapper with an installed Gradle.
3. If using a terminal from the project folder, run `gradle wrapper --gradle-version 8.9` once, then `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`). Alternatively use Android Studio Build > Build APK(s).
4. The APK should be in `app/build/outputs/apk/debug/app-debug.apk`. Install it on the Reno15 (or Run from Android Studio over USB).

The wrapper binary is not bundled. This source archive is not an APK; Android SDK and Gradle were unavailable in the creation workspace, so Android compilation/install has not been verified.

## Use (first test with a duplicate of one non-HDR JPEG)
- Open the app, tap Photo access and grant selected or all photo access. The grid shows accessible JPEGs; select up to 20.
- Optionally turn off automatic correction (an adaptive, conservative curve applied only when a photo appears bright and low-contrast). HDR intensity defaults to 1.5 stops.
- Tap Convert & replace. Grant original-file metadata access when requested; the location-metadata permission enables byte-exact backup reads, not device tracking. Approve Android's batch edit prompt.
- Keep the app open until done. Open the same gallery entry in OPPO Photos and check the ProXDR label. Existing HDR photos are skipped; the app does not delete gallery entries or create additional entries.
- If a conversion fails before overwrite, the gallery original remains unchanged. If a write or read-back fails, the app attempts to restore the original. If interrupted, open Recovery and restore or export the saved original. Do not uninstall while recovery is pending.
- After an acknowledged verified conversion, the temporary original is removed. There is **no undo for a completed conversion**. Keep your own backups of important photos.

## Implementation / constraints
- The same gallery URI and display name are used; no rename or delete/reinsert. On-disk file write is not atomic; a synced private original and persistent recovery journal protect against interruption. The app verifies SHA-256 of the written bytes and verifies the backup hash before restoring.
- Metadata encoding uses Adobe HDR gain-map XMP, Google container XMP and JPEG MPF, the structure previously tested on the Reno15. The native Android decoder must also recognise the gain map before any overwrite is attempted.
- The app estimates a highlight gain map from SDR pixel values. It cannot reconstruct missing sensor data; it is not the proprietary OPPO capture pipeline. A newly encoded file may need the OPPO Gallery thumbnail/cache to refresh.
- JPEG only, up to 24 MP and 100 MB per input. Higher resolution, unsupported formats, invalid or unreadable files are skipped/fail safely. A normal 3072x4096 Reno15 image is supported. Processing may consume substantial memory, so the batch is sequential.
- JPEG is re-encoded at quality 96. Pixel resolution is retained. EXIF orientation, capture date, common camera fields and available GPS tags are copied; manufacturer-specific MakerNotes, original thumbnail, custom metadata, color profile (normalised to sRGB) and possible other fields may change or be removed. HDR encoding may increase file size.
- MediaStore update permission and gallery behavior depend on the OS and device; actual write/restore behavior must be verified on a phone. There is no bypass of Android consent.
- If recovery shows a record, subsequent conversions are blocked until it is resolved.

## Local codec tests
With JDK 17+ installed:
```sh
mkdir -p out
javac -d out app/src/main/java/dev/saiteja/xdr/UltraHdr.java tests/CodecTest.java
java -cp out dev.saiteja.xdr.CodecTest
```
Optional arguments: base JPEG, gain-map JPEG, output JPEG. The codec tests verify primary/gain dimensions and decoding, unchanged sample pixels at the packaging stage, byte bounds, truncation rejection, and existing HDR metadata detection.
