package app.revanced.extension.tiktok.update;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.preference.Preference;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import app.revanced.extension.tiktok.Utils;

import java.io.File;
import java.text.NumberFormat;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("deprecation")
public final class UpdatePreference extends Preference {
    private static final String TAG = "TikTokRvUpdater";
    private static final String LAST_CHECK = "last_check";
    private static final long CHECK_INTERVAL = TimeUnit.DAYS.toMillis(1);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean AUTO_CHECKING = new AtomicBoolean();

    public UpdatePreference(Context context) {
        super(context);
        setTitle("Check for tiktok-rv updates");
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            setSummary("Installed TikTok " + info.versionName);
        } catch (PackageManager.NameNotFoundException ignored) {
            setSummary("Download a newer build from GitHub");
        }
    }

    public static boolean isAvailable(Context context) {
        try {
            context.getPackageManager().getReceiverInfo(new ComponentName(context, UpdateInstaller.class), 0);
            return true;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        }
    }

    // Called from the host MainActivity hook. All network access stays off the main thread.
    public static void onAppLaunch(Context context) {
        Context app = context.getApplicationContext();
        if (app == null || !AUTO_CHECKING.compareAndSet(false, true)) return;

        WORKER.execute(() -> {
            try {
                long elapsed = System.currentTimeMillis() - updatePreferences(app).getLong(LAST_CHECK, 0);
                if (elapsed >= 0 && elapsed < CHECK_INTERVAL) return;
                UpdateRelease release = check(app);
                if (release != null) {
                    MAIN.post(() -> toast(app, "TikTok update available. Open ReVanced settings to install it."));
                }
            } catch (Exception error) {
                Log.w(TAG, "Automatic update check failed", error);
            } finally {
                AUTO_CHECKING.set(false);
            }
        });
    }

    private static SharedPreferences updatePreferences(Context context) {
        return context.getSharedPreferences("tiktok_rv_updates", Context.MODE_PRIVATE);
    }

    private static UpdateRelease check(Context context) throws Exception {
        updatePreferences(context).edit().putLong(LAST_CHECK, System.currentTimeMillis()).apply();
        PackageInfo installed = UpdateInstaller.installedInfo(context);
        return UpdateRelease.find(context.getPackageName(), UpdateInstaller.version(installed),
                UpdateInstaller.signer(installed), Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS);
    }

    @Override
    protected void onClick() {
        if (!(getContext() instanceof Activity)) return;
        Activity activity = (Activity) getContext();
        setEnabled(false);
        setSummary("Checking GitHub for updates…");
        WORKER.execute(() -> {
            UpdateRelease release = null;
            String status = "No compatible update available";
            try {
                release = check(activity.getApplicationContext());
                if (release != null) status = "TikTok " + release.versionName + " is available";
            } catch (Exception error) {
                Log.w(TAG, "Manual update check failed", error);
                status = "Could not check for updates. Tap to retry.";
            }

            UpdateRelease candidate = release;
            String summary = status;
            MAIN.post(() -> {
                setEnabled(true);
                setSummary(summary);
                if (candidate != null && isOpen(activity)) offerInstall(activity, candidate);
            });
        });
    }

    private void offerInstall(Activity activity, UpdateRelease release) {
        String size = NumberFormat.getIntegerInstance().format(
                Math.max(1, (release.size + 1_048_575) / 1_048_576));
        new AlertDialog.Builder(activity)
                .setTitle("Update to TikTok " + release.versionName)
                .setMessage("Download " + size + " MiB from GitHub?")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Download and install", (dialog, which) -> startDownload(activity, release))
                .show();
    }

    private void startDownload(Activity activity, UpdateRelease release) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            Intent permission = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName()));
            try {
                activity.startActivity(permission);
                toast(activity, "Allow installs from this app, then check for updates again.");
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not open permission settings", error);
                toast(activity, "Android did not open the permission to install APKs.");
            }
            return;
        }

        AtomicBoolean cancelled = new AtomicBoolean();
        ProgressDialog progress = new ProgressDialog(activity);
        progress.setTitle("Downloading TikTok update");
        progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progress.setMax(100);
        progress.setCancelable(true);
        progress.setCanceledOnTouchOutside(false);
        progress.setOnCancelListener(dialog -> cancelled.set(true));
        progress.setButton(ProgressDialog.BUTTON_NEGATIVE, activity.getString(android.R.string.cancel),
                (dialog, which) -> cancelled.set(true));
        progress.show();
        setEnabled(false);

        Context app = activity.getApplicationContext();
        WORKER.execute(() -> {
            File apk = null;
            String failure = null;
            try {
                apk = File.createTempFile("tiktok-rv-update-", ".apk", app.getCacheDir());
                int[] lastPercent = {-1};
                release.download(apk, percent -> {
                    if (cancelled.get()) throw new CancellationException();
                    if (percent != lastPercent[0]) {
                        lastPercent[0] = percent;
                        MAIN.post(() -> progress.setProgress(percent));
                    }
                });
                UpdateInstaller.install(app, apk, release, () -> {
                    if (cancelled.get()) throw new CancellationException();
                });
            } catch (CancellationException ignored) {
                // The user dismissed the download.
            } catch (Exception error) {
                Log.w(TAG, "Could not prepare update installation", error);
                failure = "Could not download or verify the update. Tap to retry.";
            } finally {
                if (apk != null && !apk.delete()) Log.w(TAG, "Could not remove temporary update APK");
                String message = failure;
                MAIN.post(() -> {
                    setEnabled(true);
                    if (isOpen(activity)) progress.dismiss();
                    if (message != null) setSummary(message);
                });
            }
        });
    }

    private static boolean isOpen(Activity activity) {
        return !activity.isFinishing() && !activity.isDestroyed();
    }

    private static void toast(Context context, String message) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onBindView(View view) {
        super.onBindView(view);
        Utils.setTitleAndSummaryColor(view);
    }
}
