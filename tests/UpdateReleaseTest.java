package dev.saiteja.xdr;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public class UpdateReleaseTest {
    private static final String SHA = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private interface Attempt { void run() throws Exception; }

    private static void rejects(Attempt attempt) throws Exception {
        try { attempt.run(); }
        catch (IOException expected) { return; }
        throw new AssertionError("Unexpectedly accepted invalid update");
    }

    private static String copy(UpdateRelease release, String input) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        release.copyVerified(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), out);
        return out.toString(StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        UpdateRelease release = UpdateRelease.parse("v1.1-build.12", 3, SHA);
        if (!release.newerThan(11) || release.newerThan(12) || release.newerThan(13))
            throw new AssertionError("Only higher version codes are eligible");
        if (!release.url().toString().equals("https://github.com/ageerasaiteja/xdr_converter/releases/download/v1.1-build.12/XDR-Photo-Converter.apk"))
            throw new AssertionError("Unexpected APK URL");
        if (!"abc".equals(copy(release, "abc"))) throw new AssertionError("Verified copy");
        rejects(() -> copy(release, "ab"));
        rejects(() -> copy(release, "abd"));
        rejects(() -> copy(release, "abcd"));
        rejects(() -> UpdateRelease.parse("v1.1-build.12/../wrong", 3, SHA));
        rejects(() -> UpdateRelease.parse("v1.1-build.0", 3, SHA));
        rejects(() -> UpdateRelease.parse("v1.1-build.9999999999", 3, SHA));
        rejects(() -> UpdateRelease.parse("v1.1-build.12", 0, SHA));
        rejects(() -> UpdateRelease.parse("v1.1-build.12", 100000000, SHA));
        rejects(() -> UpdateRelease.parse("v1.1-build.12", 3, "sha256:bad"));
        System.out.println("All update checks passed.");
    }
}
