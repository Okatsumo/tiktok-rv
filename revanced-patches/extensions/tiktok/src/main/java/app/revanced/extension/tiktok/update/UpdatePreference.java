package app.revanced.extension.tiktok.update;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.ProgressDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.preference.Preference;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import app.revanced.extension.tiktok.Utils;

import java.io.File;
import java.lang.ref.WeakReference;
import java.text.NumberFormat;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("deprecation")
public final class UpdatePreference extends Preference {
    private static final String TAG = "TikTokRvUpdater";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final StartupPrompt STARTUP_PROMPT = new StartupPrompt();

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

    // Called on the main thread from the host MainActivity hook.
    public static void onAppLaunch(Context context) {
        if (!(context instanceof Activity)) return;
        Activity activity = (Activity) context;
        if (STARTUP_PROMPT.attach(activity)) {
            Context app = activity.getApplication();
            WORKER.execute(() -> {
                try {
                    UpdateRelease release = check(app);
                    if (release != null) MAIN.post(() -> STARTUP_PROMPT.offer(release));
                } catch (Exception error) {
                    Log.w(TAG, "Automatic update check failed", error);
                }
            });
        }
    }

    private static UpdateRelease check(Context context) throws Exception {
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
                if (candidate != null && isOpen(activity)) offerInstall(activity, candidate, this);
            });
        });
    }

    private static void offerInstall(Activity activity, UpdateRelease release, UpdatePreference preference) {
        String size = NumberFormat.getIntegerInstance().format(
                Math.max(1, (release.size + 1_048_575) / 1_048_576));
        new AlertDialog.Builder(activity)
                .setTitle("Update to TikTok " + release.versionName)
                .setMessage("Download " + size + " MiB from GitHub?")
                .setNegativeButton("Not now", null)
                .setPositiveButton("Download and install", (dialog, which) -> startDownload(activity, release, preference))
                .show();
    }

    private static void startDownload(Activity activity, UpdateRelease release, UpdatePreference preference) {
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
        if (preference != null) preference.setEnabled(false);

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
                    if (isOpen(activity)) progress.dismiss();
                    if (preference != null) {
                        preference.setEnabled(true);
                        if (message != null) preference.setSummary(message);
                    } else if (message != null && isOpen(activity)) {
                        toast(activity, message);
                    }
                });
            }
        });
    }

    private static final class StartupPrompt implements Application.ActivityLifecycleCallbacks {
        private WeakReference<Activity> host = new WeakReference<>(null);
        private boolean registered;
        private boolean resumed;
        private UpdateRelease pending;

        boolean attach(Activity activity) {
            host = new WeakReference<>(activity);
            resumed = false;
            if (registered) return false;
            activity.getApplication().registerActivityLifecycleCallbacks(this);
            registered = true;
            return true;
        }

        void offer(UpdateRelease release) {
            pending = release;
            showIfResumed();
        }

        private void showIfResumed() {
            Activity activity = host.get();
            if (!resumed || pending == null || activity == null || !isOpen(activity)) return;
            UpdateRelease release = pending;
            pending = null;
            offerInstall(activity, release, null);
        }

        @Override
        public void onActivityResumed(Activity activity) {
            if (activity != host.get()) return;
            resumed = true;
            showIfResumed();
        }

        @Override
        public void onActivityPaused(Activity activity) {
            if (activity == host.get()) resumed = false;
        }

        @Override
        public void onActivityDestroyed(Activity activity) {
            if (activity == host.get()) {
                host.clear();
                resumed = false;
            }
        }

        @Override public void onActivityCreated(Activity activity, Bundle state) {}
        @Override public void onActivityStarted(Activity activity) {}
        @Override public void onActivityStopped(Activity activity) {}
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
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
