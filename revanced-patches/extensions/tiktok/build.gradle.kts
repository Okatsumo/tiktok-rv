dependencies {
    compileOnly(project(":extensions:shared:library"))
    compileOnly(project(":extensions:tiktok:stub"))
    compileOnly(libs.annotation)
}

android {
    defaultConfig {
        minSdk = 22
    }
}

val updateRepository = providers.environmentVariable("UPDATE_REPOSITORY_URL")
    .orElse("https://github.com/thelok1s/tiktok-rv")
    .map { it.trim().trimEnd('/') }
val updateConfigDirectory = layout.buildDirectory.dir("generated/update-config")
val generateUpdateConfig by tasks.registering {
    inputs.property("updateRepository", updateRepository)
    outputs.dir(updateConfigDirectory)
    doLast {
        val repository = updateRepository.get()
        require(repository.matches(Regex("https://github\\.com/[A-Za-z0-9-]+/[A-Za-z0-9_.-]+"))) {
            "UPDATE_REPOSITORY_URL must be an HTTPS GitHub repository URL (https://github.com/owner/repo)"
        }
        val source = updateConfigDirectory.get().file(
            "app/revanced/extension/tiktok/update/UpdateBuildConfig.java",
        ).asFile
        source.parentFile.mkdirs()
        source.writeText(
            """
            package app.revanced.extension.tiktok.update;

            final class UpdateBuildConfig {
                static final String REPOSITORY_URL = "$repository";
            }
            """.trimIndent() + "\n",
        )
    }
}
android.sourceSets.getByName("main").java.srcDir(updateConfigDirectory)
tasks.withType<JavaCompile>().configureEach {
    dependsOn(generateUpdateConfig)
}
