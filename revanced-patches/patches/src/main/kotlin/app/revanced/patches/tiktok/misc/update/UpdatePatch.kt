package app.revanced.patches.tiktok.misc.update

import app.revanced.patcher.definingClass
import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.firstMethodDeclaratively
import app.revanced.patcher.name
import app.revanced.patcher.parameterTypes
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.tiktok.misc.settings.settingsPatch

@Suppress("unused")
val tiktokUpdaterPatch = bytecodePatch(
    name = "TikTok updater",
    description = "Checks for new tiktok-rv releases and installs verified updates.",
    use = false,
) {
    dependsOn(settingsPatch)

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
