# Verification performed

- Compiled the standalone Java JPEG/R encoder and JVM test harness via the JDK compiler module.
- Synthetic grayscale and RGB secondary JPEGs: both passed metadata, MPF offset, full decoding, pixel sample and dimension checks.
- Original-size Reno15-based 3072x4096 corrected JPEG with 1536x2048 gain map: passed the same checks; 8,958,993 bytes.
- Independently parsed the MPF directory and decoded both embedded JPEGs using Pillow: passed.
- Invalid strength and truncation tests: passed.
- Android APK compilation, Gallery access, Android native HDR decoding, OPPO Gallery recognition of this app's files, actual overwrite and recovery: **not tested** (no Android SDK/Gradle/device in this workspace). The prior separately constructed file was recognised by OPPO Gallery, which motivated the encoding format.

No personal photos are included in this archive.
