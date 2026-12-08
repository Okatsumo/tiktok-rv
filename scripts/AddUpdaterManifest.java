import com.reandroid.apk.ApkModule;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;
import com.reandroid.arsc.chunk.xml.ResXmlElement;

import java.nio.file.Files;
import java.nio.file.Path;

/** Adds updater entries to the binary AndroidManifest.xml without compiling APK resources. */
class AddUpdaterManifest {
    private static final String INSTALL_PERMISSION = "android.permission.REQUEST_INSTALL_PACKAGES";
    private static final String RECEIVER = "app.revanced.extension.tiktok.update.UpdateInstaller";
    private static final int ANDROID_NAME = 0x01010003;
    private static final int ANDROID_EXPORTED = 0x01010010;

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("Usage: AddUpdaterManifest.java <input.apk> <output.apk> [versionCode]");
        }
        Path input = Path.of(args[0]).toRealPath();
        Path output = Path.of(args[1]).toAbsolutePath().normalize();
        if (input.equals(output) || (Files.exists(output) && Files.isSameFile(input, output))) {
            throw new IllegalArgumentException("Input and output APK paths must differ");
        }

        try (ApkModule apk = ApkModule.loadApkFile(input.toFile())) {
            var manifest = apk.getAndroidManifestBlock();
            if (args.length == 3) {
                int versionCode = Integer.parseInt(args[2]);
                if (versionCode <= 0) throw new IllegalArgumentException("versionCode must be positive");
                manifest.setVersionCode(versionCode);
            }
            if (manifest.getUsesPermission(INSTALL_PERMISSION) == null) {
                manifest.addUsesPermission(INSTALL_PERMISSION);
            }

            ResXmlElement receiver = null;
            for (var element : manifest.listApplicationElementsByTag("receiver")) {
                if (RECEIVER.equals(AndroidManifestBlock.getAndroidNameValue(element))) {
                    receiver = element;
                    break;
                }
            }
            if (receiver == null) {
                receiver = manifest.getApplicationElement().createChildElement("receiver");
            }
            receiver.getOrCreateAndroidAttribute("name", ANDROID_NAME).setValueAsString(RECEIVER);
            receiver.getOrCreateAndroidAttribute("exported", ANDROID_EXPORTED).setValueAsBoolean(false);
            apk.refreshManifest();
            apk.setApkSignatureBlock(null);
            apk.writeApk(output.toFile());
        }
    }
}
