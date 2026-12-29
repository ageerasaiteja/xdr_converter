# XDR Photo Converter for Android 14+

Convert up to 200 local SDR JPEGs to Ultra HDR. The Java image processor works offline. Only the update checker and APK downloader use the network. No photos, filenames, or image metadata are sent to GitHub.

## Install and update

Download **XDR-Photo-Converter.apk** from the [latest signed release](https://github.com/ageerasaiteja/xdr_converter/releases/latest). The [Actions workflow](https://github.com/ageerasaiteja/xdr_converter/actions/workflows/build-apk.yml) also retains a zipped copy of the same APK.

**Moving from v1.0** — The old debug APK and v1.1 use different signing keys. Open **Recovery** in v1.0 and resolve all pending backups first. Uninstalling deletes the app's private backups. Once Recovery is empty, uninstall the old debug build and install the signed release. Keep separate copies of important photos.

- Starting with v1.1, the app checks GitHub on launch and again when it regains focus after an hour. The **Updates** menu shows the installed version and build. You can turn off automatic checks there or tap **Check now**.
- Choose **Update** to download a newer build, or **Later** to defer that build for a day. Android may require permission to install apps from this source and a final confirmation. The app verifies the download size, SHA-256 digest, package ID, version, and signing certificate before passing the APK to Android.
- Automatic checks fail quietly when offline. Updates wait until conversion is idle and Recovery is clear.

## Choose photos and convert

Test first with a copy of a non-HDR JPEG.

- The home screen starts empty. Tap **Select photos** to open the system document picker. Select local JPEGs from Images or internal storage. Long-press a photo to begin a multiple selection if needed.
- Alternatively, tap **Browse albums** and grant access to selected photos or the gallery. Open a folder, tap thumbnails, then choose **Done** or **Add & browse**. **Cancel** discards changes in the open folder. Use **Change access** to adjust which photos Android makes available.
- The home screen shows only selected photos. Tap a preview marked × to remove it or use **Clear** to empty the selection. Neither action deletes files. Only local JPEGs that resolve to a specific MediaStore image can be replaced.
- Optionally turn off automatic correction (an adaptive, conservative curve applied only when a photo appears bright and low-contrast). HDR intensity defaults to 1.5 stops.
- Tap **Convert to HDR**. Allow photo access and embedded location metadata. If you choose limited access, include the photos you picked. Existing HDR photos are skipped.
- Choose **Save HDR copies** to keep the originals and create new JPEGs in **Pictures/XDR**. The result lists the filenames that Android assigned. Check the XDR album in OPPO Photos for the ProXDR label. The capture date can affect where a photo appears in the timeline.
- Choose **Replace originals** to edit the same gallery entries. Confirm the replacement and approve Android's edit prompt. The app keeps the original files in **Recovery** even after successful replacement. These private backups use storage until you restore or remove them.
- If the gallery entry disappears, select **Recovery → Export original** and choose a destination. **Restore in place** requires the existing gallery entry. Uninstalling the app deletes private backups.

## Implementation / constraints
- Copies are written to a new pending MediaStore entry, verified, then published. The app checks the indexed size, MIME type, visibility flags and SHA-256 before reporting success. In-place edits use the original gallery URI. A synced private backup and recovery journal protect against interrupted writes.
- Metadata encoding uses Adobe HDR gain-map XMP, Google container XMP and JPEG MPF, the structure previously tested on the Reno15. The native Android decoder must also recognise the gain map before any overwrite is attempted.
- The app estimates a highlight gain map from SDR pixel values. It cannot reconstruct missing sensor data; it is not the proprietary OPPO capture pipeline. A newly encoded file may need the OPPO Gallery thumbnail/cache to refresh.
- JPEG only, up to 24 MP and 100 MB per input. Higher resolution, unsupported formats, invalid or unreadable files are skipped/fail safely. A normal 3072x4096 Reno15 image is supported. Processing may consume substantial memory, so the batch is sequential.
- JPEG is re-encoded at quality 96 with the same pixel resolution. The original EXIF block is copied byte for byte, including lens data, MakerNotes, capture time, GPS and any embedded thumbnail. The thumbnail may still show the original image. The app generates new HDR XMP and MPF data, normalises pixels to sRGB and omits other source metadata such as IPTC and custom XMP.
- MediaStore update permission and gallery behavior depend on the OS and device; actual write/restore behavior must be verified on a phone. There is no bypass of Android consent.
- Interrupted replacements block further conversions until the original is restored or a verified copy is exported. Retained backups from completed edits remain available in Recovery.

## Builds and signing

All APK builds run in GitHub Actions. Push to `main` or manually run **Build Android APK** on that branch. After the Java tests pass, the workflow builds a release APK, signs it, verifies the certificate, and uploads the artifact. A separate job publishes a release for the current head of `main`. The app uses the public GitHub Releases API so no GitHub credentials are embedded in the APK.

The workflow run number is the Android version code. The release tag has the form `v1.1-build.2`. Each new workflow run on the same branch can ship an update even if the display version stays the same. Keep version codes increasing and change the numeric display version in `app/build.gradle` for named releases.

Signing uses the repository secrets `XDR_KEYSTORE_BASE64` (PKCS12 with alias `xdr`) and `XDR_SIGNING_PASSWORD`. Keep the encrypted key and its password backed up securely outside Git. Future upgrades require that same signing key. The workflow checks the certificate fingerprint before publishing.

## Local Java tests

Run with JDK 17. These tests do not build an APK.

```sh
src=app/src/main/java/dev/saiteja/xdr
javac -d build/tests "$src/PhotoSelection.java" "$src/UpdateRelease.java" "$src/UltraHdr.java" tests/*.java
java -cp build/tests dev.saiteja.xdr.SelectionTest
java -cp build/tests dev.saiteja.xdr.UpdateReleaseTest
java -cp build/tests dev.saiteja.xdr.CodecTest
```

Selection tests cover duplicates, album drafts, the batch limit and removal. Update tests cover version comparisons, release URLs, malformed metadata and download integrity. The codec tests verify image dimensions, JPEG decoding, pixel samples, MPF bounds, truncation rejection and HDR detection.
