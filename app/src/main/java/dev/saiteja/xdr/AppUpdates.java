package dev.saiteja.xdr;

import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/** Foreground, opt-in installation. Network requests never include photo data. */
final class AppUpdates {
    static final int INSTALL_ACCESS = 20;
    private static final String LATEST = "https://api.github.com/repos/" + UpdateRelease.REPO + "/releases/latest";
    private static final String RESULT = "dev.saiteja.xdr.UPDATE_RESULT";
    private final MainActivity activity;
    private final SharedPreferences prefs;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final PackageManager packages;
    private final PackageInfo installed;
    private boolean checking, manual, registered, closed;
    private long lastCheck;
    private UpdateRelease available, requested;
    private AlertDialog progress;
    private Future<?> transfer;
    private int sessionId = -1;

    AppUpdates(MainActivity activity) {
        this.activity = activity;
        prefs = activity.getSharedPreferences("updates", Context.MODE_PRIVATE);
        packages = activity.getPackageManager();
        try {
            installed = packages.getPackageInfo(activity.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException ex) {
            throw new IllegalStateException(ex);
        }
    }

    void onFocus() {
        if (closed || !activity.canUpdate()) return;
        if (available != null) {
            offerUpdate();
        } else if (prefs.getBoolean("automatic", true)
                && System.currentTimeMillis() - lastCheck >= TimeUnit.HOURS.toMillis(1)) {
            check(false);
        }
    }

    void checkManually() {
        if (!activity.canUpdate()) {
            message("Resolve pending Recovery backups before updating.");
            return;
        }
        boolean automatic = prefs.getBoolean("automatic", true);
        new AlertDialog.Builder(activity)
                .setTitle("Version " + installed.versionName + " · Build " + installed.getLongVersionCode())
                .setMultiChoiceItems(new String[]{"Check GitHub automatically"}, new boolean[]{automatic},
                        (d, i, enabled) -> {
                            prefs.edit().putBoolean("automatic", enabled).apply();
                            if (!enabled) available = null;
                        })
                .setPositiveButton("Check now", (d, w) -> check(true))
                .setNegativeButton("Close", null).show();
    }

    private void check(boolean explicit) {
        if (explicit) {
            manual = true;
            message("Checking GitHub for updates…");
        }
        if (checking) return;
        checking = true;
        lastCheck = System.currentTimeMillis();
        network.execute(() -> {
            try {
                UpdateRelease update = latest();
                activity.runOnUiThread(() -> checked(update, false));
            } catch (Exception ex) {
                activity.runOnUiThread(() -> checked(null, true));
            }
        });
    }

    private void checked(UpdateRelease update, boolean failed) {
        if (closed) return;
        checking = false;
        boolean explicit = manual;
        manual = false;
        if (failed) {
            if (explicit) message("Could not check for updates. Try again when online.");
            return;
        }
        if (update == null || !update.newerThan(installed.getLongVersionCode())) {
            if (explicit) message("You have the latest build.");
            return;
        }
        if (!explicit && (!prefs.getBoolean("automatic", true)
                || (prefs.getInt("later", 0) == update.code()
                && prefs.getLong("until", 0) > System.currentTimeMillis()))) return;
        available = update;
        if (activity.canUpdate()) offerUpdate();
    }

    private void offerUpdate() {
        UpdateRelease update = available;
        available = null;
        new AlertDialog.Builder(activity)
                .setTitle("Update XDR Photo Converter?")
                .setMessage("Version " + update.version() + " (build " + update.code()
                        + ") is available on GitHub. Download and verify the APK now? Android will ask you to confirm installation.")
                .setNegativeButton("Later", (d, w) -> defer(update))
                .setOnCancelListener(d -> defer(update))
                .setPositiveButton("Update", (d, w) -> {
                    requested = update;
                    if (packages.canRequestPackageInstalls()) {
                        download();
                        return;
                    }
                    try {
                        Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivityForResult(settings, INSTALL_ACCESS);
                    } catch (RuntimeException ex) {
                        requested = null;
                        message("Allow installs from XDR Photo Converter in Android settings, then try again.");
                    }
                }).show();
    }

    private void defer(UpdateRelease update) {
        prefs.edit().putInt("later", update.code())
                .putLong("until", System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1)).apply();
    }

    void installAccessResult() {
        if (requested == null) return;
        if (packages.canRequestPackageInstalls()) download();
        else {
            requested = null;
            message("Install access was not granted. No update installed.");
        }
    }

    private static HttpsURLConnection open(URL url) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setRequestProperty("User-Agent", "XDR-Photo-Converter");
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(20000);
        connection.setUseCaches(false);
        return connection;
    }

    private static UpdateRelease latest() throws Exception {
        HttpsURLConnection connection = open(new URL(LATEST));
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int status = connection.getResponseCode();
            if (status == 404) return null;
            if (status != 200) throw new IOException("GitHub unavailable");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] block = new byte[8192];
                int n;
                while ((n = input.read(block)) != -1) {
                    if (bytes.size() + n > 512 * 1024) throw new IOException("Release metadata too large");
                    bytes.write(block, 0, n);
                }
            }
            JSONObject json = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            if (json.getBoolean("draft") || json.getBoolean("prerelease")) return null;
            JSONArray assets = json.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.getJSONObject(i);
                if (UpdateRelease.APK.equals(asset.getString("name")) && "uploaded".equals(asset.getString("state"))) {
                    return UpdateRelease.parse(json.getString("tag_name"), asset.getLong("size"), asset.getString("digest"));
                }
            }
            throw new IOException("Missing APK");
        } finally {
            connection.disconnect();
        }
    }

    private void download() {
        UpdateRelease update = requested;
        requested = null;
        activity.setBusy(true);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Updating XDR Photo Converter")
                .setMessage("Downloading and verifying the signed APK…").setCancelable(false)
                .setNegativeButton("Cancel", (d, w) -> {
                    transfer.cancel(true);
                    abandon();
                    finish("Update cancelled.");
                }).show();
        progress = dialog;
        transfer = network.submit(() -> {
            File apk = null;
            try {
                apk = File.createTempFile("update-", ".apk", activity.getCacheDir());
                HttpsURLConnection connection = open(update.url());
                try {
                    if (connection.getResponseCode() != 200) throw new IOException("Download failed");
                    try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(apk)) {
                        update.copyVerified(in, out);
                    }
                } finally {
                    connection.disconnect();
                }
                if (Thread.currentThread().isInterrupted()) return;
                verifyPackage(apk, update);
                int id = stage(apk);
                activity.runOnUiThread(() -> {
                    if (progress == dialog) commit(id);
                    else packages.getPackageInstaller().abandonSession(id);
                });
            } catch (Exception ex) {
                activity.runOnUiThread(() -> {
                    if (progress == dialog) finish("Download or verification failed. No update installed.");
                });
            } finally {
                if (apk != null) apk.delete();
            }
        });
    }

    private void verifyPackage(File apk, UpdateRelease update) throws IOException {
        PackageInfo candidate = packages.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (candidate == null || !installed.packageName.equals(candidate.packageName)
                || candidate.getLongVersionCode() != update.code() || !update.newerThan(installed.getLongVersionCode())
                || !update.version().equals(candidate.versionName)
                || installed.signingInfo == null || candidate.signingInfo == null
                || !Arrays.equals(installed.signingInfo.getApkContentsSigners(), candidate.signingInfo.getApkContentsSigners())) {
            throw new IOException("Untrusted APK");
        }
    }

    private int stage(File apk) throws IOException {
        PackageInstaller installer = packages.getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(installed.packageName);
        params.setSize(apk.length());
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id);
             InputStream in = new FileInputStream(apk);
             OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
            in.transferTo(out);
            session.fsync(out);
            return id;
        } catch (IOException | RuntimeException ex) {
            installer.abandonSession(id);
            throw ex;
        }
    }

    private void commit(int id) {
        PackageInstaller installer = packages.getPackageInstaller();
        if (closed || activity.isFinishing()) {
            installer.abandonSession(id);
            return;
        }
        sessionId = id;
        progress.setMessage("Waiting for Android to confirm installation…");
        try (PackageInstaller.Session session = installer.openSession(id)) {
            activity.registerReceiver(result, new IntentFilter(RESULT), Context.RECEIVER_NOT_EXPORTED);
            registered = true;
            // Android fills in the status and confirmation intent. Limit delivery to this package.
            Intent callback = new Intent(RESULT).setPackage(activity.getPackageName());
            PendingIntent pending = PendingIntent.getBroadcast(activity, id, callback,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(pending.getIntentSender());
        } catch (IOException | RuntimeException ex) {
            abandon();
            finish("Could not start the Android installer.");
        }
    }

    private final BroadcastReceiver result = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != sessionId) return;
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
                try {
                    if (confirm == null) throw new IllegalStateException();
                    activity.startActivity(confirm);
                } catch (RuntimeException ex) {
                    abandon();
                    finish("Could not open the Android installer.");
                }
            } else {
                sessionId = -1;
                finish(status == PackageInstaller.STATUS_SUCCESS ? "Update installed." : "Update was not installed.");
            }
        }
    };

    private void abandon() {
        if (sessionId == -1) return;
        try { packages.getPackageInstaller().abandonSession(sessionId); }
        catch (RuntimeException ignored) { /* Android may already have closed it. */ }
        sessionId = -1;
    }

    private void message(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }

    private void finish(String text) {
        transfer = null;
        if (registered) {
            activity.unregisterReceiver(result);
            registered = false;
        }
        if (progress != null) {
            progress.dismiss();
            progress = null;
        }
        if (!closed) {
            activity.setBusy(false);
            message(text);
        }
    }

    void close() {
        closed = true;
        network.shutdownNow();
        abandon();
        finish("");
    }
}
