package app.revanced.extension.tiktok.update;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;

public final class UpdateInstaller extends BroadcastReceiver {
    private static final String ACTION = "app.revanced.extension.tiktok.UPDATE_INSTALL_STATUS";

    static PackageInfo installedInfo(Context context) throws PackageManager.NameNotFoundException {
        return context.getPackageManager().getPackageInfo(context.getPackageName(), signingFlags());
    }

    private static int signingFlags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES
                                          : PackageManager.GET_SIGNATURES;
    }

    static long version(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    static String signer(PackageInfo info) throws IOException {
        Signature[] signers = info.signatures;
        if (Build.VERSION.SDK_INT >= 28) {
            signers = info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
        }
        if (signers == null || signers.length != 1) throw new IOException("Expected one APK signer");
        return UpdateRelease.hex(UpdateRelease.sha256Digest().digest(signers[0].toByteArray()));
    }

    static void install(Context context, File file, UpdateRelease release, Runnable checkCancelled)
            throws IOException, PackageManager.NameNotFoundException {
        PackageManager manager = context.getPackageManager();
        PackageInfo candidate = manager.getPackageArchiveInfo(file.getAbsolutePath(), signingFlags());
        PackageInfo current = installedInfo(context);
        if (candidate == null || !context.getPackageName().equals(candidate.packageName)
                || version(candidate) != release.versionCode || version(candidate) <= version(current)
                || !signer(candidate).equals(signer(current))
                || !signer(candidate).equals(release.signerSha256)) {
            throw new IOException("Downloaded APK does not match the installed app and verified release");
        }

        PackageInstaller installer = manager.getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        params.setSize(file.length());
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        }

        int id = installer.createSession(params);
        boolean committed = false;
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (FileInputStream input = new FileInputStream(file);
                 OutputStream output = session.openWrite("base.apk", 0, file.length())) {
                byte[] buffer = new byte[64 * 1024];
                for (int read; (read = input.read(buffer)) != -1; ) {
                    checkCancelled.run();
                    output.write(buffer, 0, read);
                }
                session.fsync(output);
            }

            checkCancelled.run();
            Intent callback = new Intent(context, UpdateInstaller.class).setAction(ACTION);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent result = PendingIntent.getBroadcast(context, id, callback, flags);
            session.commit(result.getIntentSender());
            committed = true;
        } finally {
            if (!committed) installer.abandonSession(id);
        }
    }

    @Override
    public void onReceive(Context context, Intent result) {
        if (!ACTION.equals(result.getAction())) return;
        int status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmation = Build.VERSION.SDK_INT >= 33
                    ? result.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                    : result.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirmation != null) {
                try {
                    context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                } catch (RuntimeException ignored) {
                    // The app may have gone to the background while preparing the session.
                }
            }
            int id = result.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
            if (id >= 0) {
                try {
                    context.getPackageManager().getPackageInstaller().abandonSession(id);
                } catch (SecurityException ignored) {
                    // The session may already have closed.
                }
            }
            Toast.makeText(context, "Open TikTok and try installing the update again.", Toast.LENGTH_LONG).show();
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(context, "TikTok update installed.", Toast.LENGTH_SHORT).show();
        } else if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
            Toast.makeText(context, "Android could not install the TikTok update.", Toast.LENGTH_LONG).show();
        }
    }
}
