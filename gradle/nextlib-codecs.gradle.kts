import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.tasks.PathSensitivity

abstract class PatchNextlibAar : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val upstream: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val codecs: RegularFileProperty

    @get:OutputFile
    abstract val patched: RegularFileProperty

    @TaskAction
    fun patch() {
        val libraryClass = "io/github/anilbeesetti/nextlib/media3ext/ffdecoder/FfmpegLibrary"
        val file = patched.get().asFile
        file.parentFile.mkdirs()
        var removed = 0
        ZipFile(codecs.get().asFile).use { replacements ->
            val replaced = mutableSetOf<String>()
            ZipInputStream(upstream.get().asFile.inputStream().buffered()).use { aar ->
                ZipOutputStream(file.outputStream().buffered()).use { output ->
                    while (true) {
                        val entry = aar.nextEntry ?: break
                        output.putNextEntry(ZipEntry(entry.name).apply { time = 0L })
                        val replacement = replacements.getEntry(entry.name)
                        when {
                            replacement != null && !replacement.isDirectory -> {
                                replacements.getInputStream(replacement).use { it.copyTo(output) }
                                replaced.add(entry.name)
                            }
                            entry.name == "classes.jar" -> {
                                val jarBytes = java.io.ByteArrayOutputStream()
                                ZipInputStream(aar.readBytes().inputStream()).use { jar ->
                                    ZipOutputStream(jarBytes).use { rewritten ->
                                        while (true) {
                                            val member = jar.nextEntry ?: break
                                            if (member.name == "$libraryClass.class" ||
                                                member.name.startsWith("$libraryClass\$") ||
                                                member.name == libraryClass.replace("Library", "VideoDecoder") + ".class"
                                            ) {
                                                removed++
                                                continue
                                            }
                                            rewritten.putNextEntry(ZipEntry(member.name).apply { time = 0L })
                                            jar.copyTo(rewritten)
                                            rewritten.closeEntry()
                                        }
                                    }
                                }
                                jarBytes.writeTo(output)
                            }
                            else -> aar.copyTo(output)
                        }
                        output.closeEntry()
                    }
                }
            }
            check(replaced.size == 20) { "Expected five native libraries per ABI, replaced ${replaced.size}" }
        }
        check(removed == 3) { "Unexpected NextLib FFmpeg wrapper classes: $removed" }
    }
}

val nextlibArchive = configurations.create("nextlibArchive") {
    isCanBeConsumed = false
    isTransitive = false
}
val versions = extensions.getByType<VersionCatalogsExtension>().named("libs")
dependencies.add(nextlibArchive.name, versions.findLibrary("nextlib-media3ext").get().get().toString() + "@aar")

val patchNextlib = tasks.register<PatchNextlibAar>("patchNextlibAar") {
    upstream.set(layout.file(nextlibArchive.elements.map { it.single().asFile }))
    codecs.set(rootProject.layout.projectDirectory.file("third_party/nextlib-media3ext/ffmpeg-9.0.1-android.zip"))
    patched.set(layout.buildDirectory.file("patched-dependencies/nextlib-media3ext.aar"))
}
dependencies.add("implementation", files(patchNextlib.flatMap { it.patched }))
