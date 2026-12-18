import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties

abstract class ResolveEmbeddedEngineAar : DefaultTask() {
    @get:Input abstract val releaseVersion: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Input abstract val offline: Property<Boolean>
    @get:Internal abstract val localAar: RegularFileProperty
    @get:OutputFile abstract val aar: RegularFileProperty

    @TaskAction
    fun resolve() {
        val expected = sha256.get()
        val override = localAar.orNull?.asFile
        check(override == null || expected.isNotBlank()) {
            "Set plasma.engineAarSha256 together with plasma.engineAar to verify the local AAR."
        }
        check(expected.matches(Regex("[a-f0-9]{64}"))) {
            "SHA-256 pin for nuvio-engine v${releaseVersion.get()} is pending. See engine/embedded/README.md."
        }

        val output = aar.get().asFile.toPath()
        if (override == null && Files.exists(output)) {
            verify(output.toFile(), expected)
            return
        }
        if (override != null) {
            check(override.isFile) { "plasma.engineAar does not point to an AAR file: $override" }
        } else {
            check(!offline.get()) {
                "nuvio-engine v${releaseVersion.get()} is not cached. Run an online Android build first."
            }
        }

        Files.createDirectories(output.parent)
        val temporary = Files.createTempFile(output.parent, "nuvio-engine-", ".part")
        try {
            if (override != null) {
                Files.copy(override.toPath(), temporary, StandardCopyOption.REPLACE_EXISTING)
            } else {
                val version = releaseVersion.get()
                val url = URI("https://github.com/plasma-media/nuvio-engine/releases/download/v$version/nuvio-engine-android-$version.aar")
                val connection = url.toURL().openConnection().apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                }
                logger.lifecycle("Downloading nuvio-engine v$version")
                connection.getInputStream().use { input ->
                    Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING)
                }
            }
            verify(temporary.toFile(), expected)
            Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun verify(file: File, expected: String) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                digest.update(buffer, 0, count)
            }
        }
        check(HexFormat.of().formatHex(digest.digest()) == expected) {
            "nuvio-engine AAR SHA-256 mismatch. Check plasma.engineAar or remove the damaged cached AAR at ${aar.get().asFile}."
        }
    }
}

val pins = Properties().apply { file("gradle/engine.properties").inputStream().use { load(it) } }
val local = Properties().apply { file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) } }
val version = pins.getProperty("version")
val releaseSha = pins.getProperty("sha256")
val overridePath = providers.gradleProperty("plasma.engineAar").orNull ?: local.getProperty("plasma.engineAar")
val overrideSha = providers.gradleProperty("plasma.engineAarSha256").orNull ?: local.getProperty("plasma.engineAarSha256")
val expectedSha = if (overridePath == null) releaseSha else overrideSha.orEmpty()

tasks.register<ResolveEmbeddedEngineAar>("resolveEmbeddedEngineAar") {
    releaseVersion.set(version)
    sha256.set(expectedSha)
    offline.set(gradle.startParameter.isOffline)
    overridePath?.let { localAar.set(file(it)) }
    val source = if (overridePath == null) "release" else "local"
    val cacheKey = if (expectedSha.matches(Regex("[a-f0-9]{64}"))) expectedSha else "pending"
    aar.set(layout.projectDirectory.file(".gradle/embedded-engine/$source/$version/$cacheKey/nuvio-engine-android-$version.aar"))
    // Revalidate both cached releases and local inputs before they enter any compile or APK.
    outputs.upToDateWhen { false }
}
