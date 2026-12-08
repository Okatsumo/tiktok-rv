package app.revanced.patches.tiktok.misc.update

import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.firstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.patch.resourcePatch
import app.revanced.patches.tiktok.misc.settings.settingsPatch
import app.revanced.util.asSequence
import app.revanced.util.getNode
import org.w3c.dom.Element

private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
private const val INSTALL_PERMISSION = "android.permission.REQUEST_INSTALL_PACKAGES"
private const val RECEIVER = "app.revanced.extension.tiktok.update.UpdateInstaller"

private val updaterManifestPatch = resourcePatch {
    apply {
        document("AndroidManifest.xml").use { document ->
            val manifest = document.getNode("manifest")
            val permissions = document.getElementsByTagName("uses-permission").asSequence()
            if (permissions.none { (it as Element).getAttributeNS(ANDROID_NAMESPACE, "name") == INSTALL_PERMISSION }) {
                manifest.appendChild(document.createElement("uses-permission").apply {
                    setAttributeNS(ANDROID_NAMESPACE, "android:name", INSTALL_PERMISSION)
                })
            }

            val application = document.getNode("application")
            application.appendChild(document.createElement("receiver").apply {
                setAttributeNS(ANDROID_NAMESPACE, "android:name", RECEIVER)
                setAttributeNS(ANDROID_NAMESPACE, "android:exported", "false")
            })
        }
    }
}

@Suppress("unused")
val tiktokUpdaterPatch = bytecodePatch(
    name = "TikTok updater",
    description = "Checks for new tiktok-rv releases and installs verified updates.",
    use = false,
) {
    dependsOn(settingsPatch, updaterManifestPatch)

    compatibleWith(
        "com.ss.android.ugc.trill",
        "com.zhiliaoapp.musically",
    )

    apply {
        firstMethodDeclaratively {
            definingClass("Lcom/ss/android/ugc/aweme/main/MainActivity;")
            name("onCreate")
            parameterTypes("Landroid/os/Bundle;")
        }.addInstruction(
            0,
            "invoke-static/range { p0 .. p0 }, " +
                "Lapp/revanced/extension/tiktok/update/UpdatePreference;->onAppLaunch(Landroid/content/Context;)V",
        )
    }
}
