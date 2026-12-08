package app.revanced.extension.tiktok.update;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CancellationException;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class UpdateRelease {
    private static final int MAX_METADATA_BYTES = 64 * 1024;
    private static final long MAX_APK_BYTES = 2L * 1024 * 1024 * 1024;

    final URL apkUrl;
    final long versionCode;
    final String versionName;
    final long size;
    final String sha256;
    final String signerSha256;

    interface Progress {
        void update(int percent);
    }

    static UpdateRelease find(String packageName, long installedVersion, String signer,
                              int sdk, String[] deviceAbis) throws IOException, JSONException {
        String variant;
        switch (packageName) {
            case "com.zhiliaoapp.musically":
                variant = "original";
                break;
            case "com.ss.android.ugc.trill":
                variant = "asia";
                break;
            default:
                throw new IOException("Unsupported app package");
        }
        String repo = UpdateBuildConfig.REPOSITORY_URL;
        String path = new URL(repo).getPath();
        URL url = new URL("https://raw.githubusercontent.com" + path
                + "/refs/heads/updates/" + variant + "/update.json");
        HttpURLConnection connection = open(url, false);
        try {
            if (connection.getResponseCode() == HttpURLConnection.HTTP_NOT_FOUND) return null;
            requireSuccess(connection);
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                for (int read; (read = input.read(buffer)) != -1; ) {
                    if (output.size() + read > MAX_METADATA_BYTES) {
                        throw new IOException("Update metadata is too large");
                    }
                    output.write(buffer, 0, read);
                }
                JSONObject json = new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
                if (json.getInt("schemaVersion") != 1 || !packageName.equals(json.getString("packageName"))
                        || !variant.equals(json.getString("variant"))) {
                    throw new IOException("Update channel does not match the installed app");
                }
                long version = json.getLong("versionCode");
                if (version <= installedVersion || json.getInt("minSdk") > sdk) return null;

                JSONArray abis = json.getJSONArray("abis");
                boolean supported = false;
                var supportedAbis = Arrays.asList(deviceAbis);
                for (int i = 0; i < abis.length(); i++) {
                    if (supportedAbis.contains(abis.getString(i))) {
                        supported = true;
                        break;
                    }
                }
                if (!supported) return null;

                UpdateRelease release = new UpdateRelease(repo, variant, json);
                if (!signer.equals(release.signerSha256)) {
                    throw new IOException("Release signing certificate differs from the installed app");
                }
                return release;
            }
        } finally {
            connection.disconnect();
        }
    }

    private UpdateRelease(String repo, String variant, JSONObject json) throws JSONException, IOException {
        String build = json.getString("buildId");
        if (!build.matches(variant + "-[0-9]+-[0-9]+")) {
            throw new IOException("Invalid release tag");
        }
        String expected = repo + "/releases/download/" + build + "/tiktok-rv-" + variant + ".apk";
        if (!expected.equals(json.getString("apkUrl"))) {
            throw new IOException("APK URL does not match the configured repository and release");
        }

        apkUrl = new URL(expected);
        versionCode = json.getLong("versionCode");
        versionName = json.getString("upstreamVersionName");
        size = json.getLong("size");
        sha256 = json.getString("sha256");
        signerSha256 = json.getString("signerSha256");
        if (size <= 0 || size > MAX_APK_BYTES || !sha256.matches("[0-9a-f]{64}")
                || !signerSha256.matches("[0-9a-f]{64}")) {
            throw new IOException("Invalid APK size or checksum in update metadata");
        }
    }

    void download(File target, Progress progress) throws IOException, CancellationException {
        HttpURLConnection connection = open(apkUrl, true);
        try {
            requireSuccess(connection);
            String length = connection.getHeaderField("Content-Length");
            if (length != null && !Long.toString(size).equals(length)) {
                throw new IOException("APK response size differs from the release");
            }
            MessageDigest digest = sha256Digest();
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(target)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                for (int read; (read = input.read(buffer)) != -1; ) {
                    total += read;
                    if (total > size) throw new IOException("APK is larger than the release");
                    digest.update(buffer, 0, read);
                    output.write(buffer, 0, read);
                    progress.update((int) (total * 100 / size));
                }
                if (total != size || !sha256.equals(hex(digest.digest()))) {
                    throw new IOException("APK size or SHA-256 differs from the release");
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection open(URL url, boolean asset) throws IOException {
        for (int redirects = 0; redirects <= 5; redirects++) {
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(30_000);
            boolean keepOpen = false;
            try {
                connection.setUseCaches(false);
                if (!asset) connection.setRequestProperty("Cache-Control", "no-cache");
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (!asset || location == null) throw new IOException("Unexpected update redirect");
                    URL redirect = new URL(url, location);
                    String host = redirect.getHost().toLowerCase(Locale.ROOT);
                    if (!"https".equals(redirect.getProtocol()) || redirect.getUserInfo() != null
                            || (redirect.getPort() != -1 && redirect.getPort() != 443)
                            || !("release-assets.githubusercontent.com".equals(host)
                            || "objects.githubusercontent.com".equals(host)
                            || "github-releases.githubusercontent.com".equals(host))) {
                        throw new IOException("Redirect is outside GitHub release storage");
                    }
                    url = redirect;
                } else {
                    keepOpen = true;
                    return connection;
                }
            } finally {
                if (!keepOpen) connection.disconnect();
            }
        }
        throw new IOException("Too many GitHub release redirects");
    }

    private static void requireSuccess(HttpURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        if (status != HttpURLConnection.HTTP_OK) throw new IOException("GitHub returned HTTP " + status);
    }

    static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new AssertionError(error);
        }
    }

    static String hex(byte[] bytes) {
        char[] chars = new char[bytes.length * 2];
        String alphabet = "0123456789abcdef";
        for (int i = 0; i < bytes.length; i++) {
            chars[2 * i] = alphabet.charAt((bytes[i] & 0xff) >>> 4);
            chars[2 * i + 1] = alphabet.charAt(bytes[i] & 0x0f);
        }
        return new String(chars);
    }
}
