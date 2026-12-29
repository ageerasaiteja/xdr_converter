package dev.saiteja.xdr;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only accept the APK and version format published by build-apk.yml. */
record UpdateRelease(String version, int code, long size, String digest) {
    static final String REPO = "ageerasaiteja/xdr_converter";
    static final String APK = "XDR-Photo-Converter.apk";
    private static final Pattern TAG = Pattern.compile("v([0-9]+(?:\\.[0-9]+)+)-build\\.([1-9][0-9]*)");

    static UpdateRelease parse(String tag, long size, String digest) throws IOException {
        Matcher match = TAG.matcher(tag);
        if (!match.matches() || size <= 0 || size > 32 * 1024 * 1024
                || !digest.matches("sha256:[0-9a-f]{64}")) {
            throw new IOException("Invalid release metadata");
        }
        try {
            return new UpdateRelease(match.group(1), Integer.parseInt(match.group(2)), size, digest);
        } catch (NumberFormatException ex) {
            throw new IOException("Invalid build number", ex);
        }
    }

    boolean newerThan(long installed) { return code > installed; }

    URL url() throws IOException {
        return new URL("https://github.com/" + REPO + "/releases/download/v" + version
                + "-build." + code + "/" + APK);
    }

    void copyVerified(InputStream input, OutputStream output) throws IOException {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IOException(ex);
        }
        byte[] buffer = new byte[32768];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > size || Thread.currentThread().isInterrupted()) {
                throw new IOException("Download interrupted or larger than expected");
            }
            sha.update(buffer, 0, count);
            output.write(buffer, 0, count);
        }
        StringBuilder actual = new StringBuilder("sha256:");
        for (byte b : sha.digest()) actual.append(String.format(Locale.ROOT, "%02x", b & 255));
        if (total != size || !digest.contentEquals(actual)) throw new IOException("Incomplete or invalid APK");
    }
}
