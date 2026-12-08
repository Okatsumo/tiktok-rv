import com.android.build.api.variant.ApplicationAndroidComponentsExtension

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

val configuredUpdateRepository = providers.environmentVariable("UPDATE_REPOSITORY_URL")
    .orElse("https://github.com/Okatsumo/tiktok-rv")
    .map { it.trim().trimEnd('/') }
abstract class GenerateUpdateConfig : DefaultTask() {
    @get:Input
    abstract val updateRepository: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val repository = updateRepository.get()
        require(repository.matches(Regex("https://github\\.com/[A-Za-z0-9-]+/[A-Za-z0-9_.-]+"))) {
            "UPDATE_REPOSITORY_URL must be an HTTPS GitHub repository URL (https://github.com/owner/repo)"
        }
        val source = outputDirectory.file(
            "app/revanced/extension/tiktok/update/UpdateBuildConfig.java",
        ).get().asFile
        source.parentFile.mkdirs()
        source.writeText(
            """
            package app.revanced.extension.tiktok.update;

            public final class UpdateBuildConfig {
                public static final String REPOSITORY_URL = "$repository";
            }
            """.trimIndent() + "\n",
        )
    }
}

extensions.configure<ApplicationAndroidComponentsExtension> {
    onVariants { variant ->
        val task = tasks.register<GenerateUpdateConfig>(
            "generate${variant.name.replaceFirstChar { it.uppercaseChar() }}UpdateConfig",
        ) {
            updateRepository.set(configuredUpdateRepository)
        }
        requireNotNull(variant.sources.java).addGeneratedSourceDirectory(
            task, GenerateUpdateConfig::outputDirectory,
        )
    }
}
