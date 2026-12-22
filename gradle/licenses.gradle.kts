import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Properties
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

@CacheableTask
abstract class GenerateLicenseNotices : DefaultTask() {
    /** Encoded module specs: "group|module|version|artifactPath|pomPath" */
    @get:Input
    abstract val moduleSpecs: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val artifactFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val pomFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val manualLicenseFiles: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apache2Template: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val embeddedEngineAar: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val enginePropertiesFile: RegularFileProperty

    @get:Input
    abstract val nextlibVersion: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val thirdPartyLicenseFiles: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val remoteWebPackageJson: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val remoteWebPnpmLock: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val remoteWebLicenseFiles: ConfigurableFileCollection

    @get:Input
    abstract val localFileNames: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val localFiles: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val outAssets = outputDir.get().asFile
        val outLicenses = File(outAssets, "licenses")
        val outGenerated = File(outLicenses, "generated")
        if (outLicenses.exists()) outLicenses.deleteRecursively()
        outGenerated.mkdirs()

        val manualByName = manualLicenseFiles.files.associateBy { it.name }
        val apache2Text = apache2Template.get().asFile.readText()

        val entries = mutableListOf<Map<String, Any>>()

        // Inter font (bundled in :ui:design res/raw/license_inter.txt)
        entries.add(
            mapOf(
                "id" to "font:inter",
                "name" to "Inter",
                "version" to "SIL OFL 1.1",
                "license" to "SIL OFL 1.1",
                "raw" to "license_inter",
                "assets" to emptyList<String>(),
            ),
        )

        val seenIds = mutableSetOf<String>()
        for (spec in moduleSpecs.get()) {
            val parts = spec.split("|", limit = 5)
            val group = parts[0]
            val module = parts[1]
            val version = parts[2]
            val artifactFile = File(parts[3])
            val pomFile = parts[4].takeIf { it.isNotEmpty() }?.let(::File)

            val id = "$group:$module:$version"
            if (!seenIds.add(id)) continue

            val pom = pomFile?.takeIf { it.isFile }?.let(::parsePomWithParent)
            val embeddedTexts = extractEmbeddedLicenseTexts(artifactFile)
            val manualMatch = findManualLicense(group, module, version, manualByName)

            val (licenseLabel, licenseUrl) = resolveLicenseLabel(group, module, pom, embeddedTexts, manualMatch)
            if (licenseLabel.isBlank()) {
                throw GradleException(
                    "No license metadata found for releaseRuntimeClasspath artifact $id " +
                        "(POM: ${pomFile?.absolutePath ?: "missing"}). " +
                        "Add license metadata or a verified supplement entry.",
                )
            }

            val displayName = pom?.name?.takeIf { it.isNotBlank() } ?: "$group:$module"
            val assetRelPath = "generated/${sanitizeFileName("${group}_${module}-${version}")}.txt"
            val targetFile = File(outLicenses, assetRelPath)

            val content = buildString {
                appendLine("$displayName ($id)")
                pom?.url?.takeIf { it.isNotBlank() }?.let { appendLine("URL: $it") }
                appendLine("License: $licenseLabel" + (licenseUrl?.let { " ($it)" } ?: ""))
                appendLine()
                when {
                    group == "io.put" && module == "media3-ffmpeg-decoder" -> {
                        val ffmpegDir = thirdPartyLicenseFiles.files
                            .filter { it.parentFile.name == "media3-ffmpeg-decoder" }
                            .sortedBy { it.name }
                        if (ffmpegDir.isNotEmpty()) {
                            ffmpegDir.forEachIndexed { idx, file ->
                                if (idx > 0) appendLine("\n---\n")
                                appendLine("[third_party/media3-ffmpeg-decoder/${file.name}]")
                                append(file.readText().trimEnd())
                            }
                        } else {
                            append(apache2Text.trimEnd())
                        }
                    }
                    manualMatch != null -> append(manualMatch.readText().trimEnd())
                    embeddedTexts.isNotEmpty() -> {
                        embeddedTexts.forEachIndexed { idx, (entryName, text) ->
                            if (idx > 0) appendLine("\n---\n")
                            appendLine("[$entryName]")
                            append(text.trimEnd())
                        }
                    }
                    else -> {
                        val standardText = standardLicenseText(licenseLabel, apache2Text)
                        if (standardText != null) {
                            append(standardText.trimEnd())
                        } else {
                            throw GradleException(
                                "No license text available for $id with license '$licenseLabel'. " +
                                    "Artifact has no embedded LICENSE/NOTICE and no standard text template.",
                            )
                        }
                    }
                }
                appendLine()
            }
            targetFile.writeText(content)

            entries.add(
                mapOf(
                    "id" to id,
                    "name" to displayName,
                    "version" to version,
                    "license" to licenseLabel,
                    "assets" to listOf(assetRelPath),
                ),
            )
        }

        // 1. nuvio-engine fork (extracted from resolved AAR classes.jar!/META-INF/)
        addNuvioEngineEntry(entries, outLicenses)

        // 2. Local native playback AARs (nextlib-media3ext, playback-compat)
        addNativeThirdPartyEntries(entries, outLicenses)

        // 3. Verify no unmapped local file dependencies exist on releaseRuntimeClasspath
        for (fileName in localFileNames.get()) {
            val isCovered = fileName.startsWith("nuvio-engine-android-") ||
                fileName == "nextlib-media3ext.aar" ||
                fileName == "lib-decoder-av1-1.11.1.aar"
            if (!isCovered) {
                throw GradleException(
                    "Unmapped local file artifact on releaseRuntimeClasspath without license notice: $fileName",
                )
            }
        }

        // 4. Phone web app (remote-web/package.json prod dependencies only)
        addRemoteWebProdEntries(entries, outLicenses)

        val sorted = entries.sortedWith(compareBy({ it["name"].toString().lowercase() }, { it["id"].toString() }))
        File(outLicenses, "manifest.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(sorted)) + "\n")
    }

    private fun addNuvioEngineEntry(entries: MutableList<Map<String, Any>>, outLicenses: File): String {
        val props = Properties().apply { enginePropertiesFile.get().asFile.inputStream().use { load(it) } }
        val engineVer = props.getProperty("version", "unknown")
        val aarFile = embeddedEngineAar.get().asFile
        val metaInfTexts = linkedMapOf<String, String>()
        ZipInputStream(aarFile.inputStream().buffered()).use { aar ->
            while (true) {
                val entry = aar.nextEntry ?: break
                if (entry.name == "classes.jar") {
                    ZipInputStream(ByteArrayInputStream(aar.readBytes())).use { jar ->
                        while (true) {
                            val inner = jar.nextEntry ?: break
                            if (!inner.isDirectory && inner.name.startsWith("META-INF/") &&
                                ("LICENSE" in inner.name.uppercase() || "NOTICE" in inner.name.uppercase())
                            ) {
                                metaInfTexts[inner.name.removePrefix("META-INF/")] = jar.readBytes().decodeToString()
                            }
                        }
                    }
                    break
                }
            }
        }
        check("NUVIO_ENGINE_LICENSE.txt" in metaInfTexts && "NUVIO_ENGINE_THIRD_PARTY_NOTICES.md" in metaInfTexts) {
            "nuvio-engine AAR is missing NUVIO_ENGINE_LICENSE.txt or NUVIO_ENGINE_THIRD_PARTY_NOTICES.md in classes.jar!/META-INF/"
        }
        val relPath = "generated/nuvio-engine-android-$engineVer.txt"
        val orderedKeys = listOf(
            "NUVIO_ENGINE_LICENSE.txt",
            "NUVIO_ENGINE_THIRD_PARTY_NOTICES.md",
            "LIBTORRENT_LICENSE.txt",
            "OPENSSL_LICENSE.txt",
            "BOOST_LICENSE_1_0.txt",
            "TRY_SIGNAL_LICENSE.txt",
        ).filter { it in metaInfTexts } + metaInfTexts.keys.filter { it !in setOf("NUVIO_ENGINE_LICENSE.txt", "NUVIO_ENGINE_THIRD_PARTY_NOTICES.md", "LIBTORRENT_LICENSE.txt", "OPENSSL_LICENSE.txt", "BOOST_LICENSE_1_0.txt", "TRY_SIGNAL_LICENSE.txt") }

        val text = buildString {
            appendLine("nuvio-engine (ivan-s-2001/nuvio-engine fork of plasma-media/nuvio-engine, v$engineVer)")
            appendLine("URL: https://github.com/ivan-s-2001/nuvio-engine")
            appendLine("License: GPL-3.0-or-later (with libtorrent BSD-3-Clause, OpenSSL Apache-2.0, Boost BSL-1.0, try_signal BSD-3-Clause)")
            orderedKeys.forEach { key ->
                appendLine()
                appendLine("[$key]")
                appendLine(metaInfTexts.getValue(key).trimEnd())
            }
        }
        File(outLicenses, relPath).writeText(text)
        val id = "nuvio-engine-android:$engineVer"
        entries.add(
            mapOf(
                "id" to id,
                "name" to "nuvio-engine (ivan-s-2001/nuvio-engine)",
                "version" to engineVer,
                "license" to "GPL-3.0-or-later",
                "assets" to listOf(relPath),
            ),
        )
        return id
    }

    private fun addNativeThirdPartyEntries(entries: MutableList<Map<String, Any>>, outLicenses: File): List<String> {
        val byFolder = thirdPartyLicenseFiles.files.groupBy { it.parentFile.name }

        val nextlibVer = nextlibVersion.get()
        val nextlibFiles = byFolder["nextlib-media3ext"].orEmpty().sortedBy { it.name }
        check(nextlibFiles.isNotEmpty()) { "Missing third_party/nextlib-media3ext license files" }
        val nextlibAar = localFiles.files.firstOrNull { it.name == "nextlib-media3ext.aar" }
            ?: error("Missing nextlib-media3ext.aar in localFiles")
        val nextlibNativeNotices = extractZipEntries(nextlibAar) { name ->
            name.startsWith("assets/native-dependencies/")
        }.sortedBy { it.first }
        check(nextlibNativeNotices.isNotEmpty()) { "Missing assets/native-dependencies/ notices in nextlib-media3ext.aar" }
        val nextlibRel = "generated/nextlib-media3ext-$nextlibVer.txt"
        File(outLicenses, nextlibRel).writeText(
            buildString {
                appendLine("nextlib-media3ext (io.github.anilbeesetti:nextlib-media3ext:$nextlibVer)")
                appendLine("License: GPL-3.0 / FFmpeg LGPL-3.0 / dav1d BSD-2-Clause")
                nextlibFiles.forEach { f ->
                    appendLine()
                    appendLine("[third_party/nextlib-media3ext/${f.name}]")
                    appendLine(f.readText().trimEnd())
                }
                nextlibNativeNotices.forEach { (entryName, text) ->
                    appendLine()
                    appendLine("[nextlib-media3ext.aar!/$entryName]")
                    appendLine(text.trimEnd())
                }
            },
        )
        val nextlibId = "io.github.anilbeesetti:nextlib-media3ext:$nextlibVer"
        entries.add(
            mapOf(
                "id" to nextlibId,
                "name" to "nextlib-media3ext",
                "version" to nextlibVer,
                "license" to "GPL-3.0 / LGPL-3.0 / BSD-2-Clause",
                "assets" to listOf(nextlibRel),
            ),
        )

        val compatFiles = byFolder["playback-compat"].orEmpty().sortedBy { it.name }
        check(compatFiles.isNotEmpty()) { "Missing third_party/playback-compat license files" }
        val compatRel = "generated/playback-compat-1.11.1.txt"
        File(outLicenses, compatRel).writeText(
            buildString {
                appendLine("playback-compat (lib-decoder-av1-1.11.1)")
                appendLine("License: GPL-3.0 / cpu-features Apache-2.0 / dav1d BSD-2-Clause / hdr MIT / libdovi MIT")
                compatFiles.forEach { f ->
                    appendLine()
                    appendLine("[third_party/playback-compat/${f.name}]")
                    appendLine(f.readText().trimEnd())
                }
            },
        )
        val compatId = "playback-compat:lib-decoder-av1:1.11.1"
        entries.add(
            mapOf(
                "id" to compatId,
                "name" to "playback-compat (lib-decoder-av1)",
                "version" to "1.11.1",
                "license" to "GPL-3.0 / Apache-2.0 / BSD-2-Clause / MIT",
                "assets" to listOf(compatRel),
            ),
        )
        return listOf(nextlibId, compatId)
    }

    @Suppress("UNCHECKED_CAST")
    private fun addRemoteWebProdEntries(entries: MutableList<Map<String, Any>>, outLicenses: File) {
        val pkgFile = remoteWebPackageJson.get().asFile
        val lockFile = remoteWebPnpmLock.get().asFile
        val parsed = JsonSlurper().parse(pkgFile) as Map<String, Any?>
        val pkgDeps = (parsed["dependencies"] as? Map<String, Any?>)?.keys.orEmpty()
        val (lockImporterDeps, snapshots) = parsePnpmLockfile(lockFile)
        val missingInLock = pkgDeps - lockImporterDeps.keys
        if (missingInLock.isNotEmpty()) {
            throw GradleException("remote-web dependencies missing from pnpm-lock.yaml: $missingInLock")
        }

        // Resolve transitive closure of production dependencies from pnpm-lock.yaml snapshots.
        val resolvedProd = linkedMapOf<Pair<String, String>, Unit>()
        val visitedSnapshots = mutableSetOf<String>()
        val queue = ArrayDeque<Pair<String, String>>()
        for (pkgName in pkgDeps.sorted()) {
            val rawVer = lockImporterDeps.getValue(pkgName)
            queue.add(pkgName to rawVer)
        }
        while (queue.isNotEmpty()) {
            val (pkgName, rawVer) = queue.removeFirst()
            val cleanVer = rawVer.substringBefore("(")
            resolvedProd.putIfAbsent(pkgName to cleanVer, Unit)
            val snapKey = "$pkgName@$rawVer"
            if (!visitedSnapshots.add(snapKey)) continue
            val snapDeps = snapshots[snapKey] ?: snapshots["$pkgName@$cleanVer"] ?: emptyMap()
            for ((depName, depRawVer) in snapDeps.entries.sortedBy { it.key }) {
                queue.add(depName to depRawVer)
            }
        }

        val licenseFilesByPkg = indexRemoteWebPackages(remoteWebLicenseFiles.files)
        for ((pkgName, pkgVersion) in resolvedProd.keys.sortedWith(compareBy({ it.first }, { it.second }))) {
            val pkgInfo = licenseFilesByPkg[pkgName to pkgVersion]
                ?: throw GradleException(
                    "Pinned remote-web dependency $pkgName@$pkgVersion not found in node_modules. " +
                        "Run installRemoteWeb or pnpm install --frozen-lockfile.",
                )
            val licenseFile = pkgInfo.licenseFile
                ?: throw GradleException("No LICENSE file found for remote-web dependency $pkgName@$pkgVersion")
            val licenseLabel = pkgInfo.licenseLabel
            val licenseText = licenseFile.readText().trimEnd()
            val relPath = "generated/npm-${sanitizeFileName(pkgName)}-${sanitizeFileName(pkgVersion)}.txt"
            File(outLicenses, relPath).writeText(
                "$pkgName ($pkgVersion) — remote-web\nLicense: $licenseLabel\n\n$licenseText\n",
            )
            entries.add(
                mapOf(
                    "id" to "npm:$pkgName:$pkgVersion",
                    "name" to "$pkgName (remote-web)",
                    "version" to pkgVersion,
                    "license" to licenseLabel,
                    "assets" to listOf(relPath),
                ),
            )
        }
    }

    private data class NpmPkgLicenseInfo(val licenseLabel: String, val licenseFile: File?)

    private fun parsePnpmLockfile(lockFile: File): Pair<Map<String, String>, Map<String, Map<String, String>>> {
        val importerDeps = linkedMapOf<String, String>()
        val snapshots = linkedMapOf<String, MutableMap<String, String>>()
        var section = ""
        var inRootImporter = false
        var inImporterDeps = false
        var currentImporterPkg: String? = null
        var currentSnapshotKey: String? = null
        var inSnapshotDeps = false
        for (rawLine in lockFile.readLines()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val indent = rawLine.indexOfFirst { !it.isWhitespace() }
            if (indent == 0) {
                section = trimmed
                inRootImporter = false
                inImporterDeps = false
                currentImporterPkg = null
                currentSnapshotKey = null
                inSnapshotDeps = false
                continue
            }
            when (section) {
                "importers:" -> {
                    if (indent == 2) {
                        inRootImporter = trimmed == ".:"
                        inImporterDeps = false
                        currentImporterPkg = null
                    } else if (inRootImporter && indent == 4) {
                        inImporterDeps = trimmed == "dependencies:"
                        currentImporterPkg = null
                    } else if (inImporterDeps && indent == 6 && trimmed.endsWith(":")) {
                        currentImporterPkg = trimmed.removeSuffix(":").trim().removeSurrounding("'").removeSurrounding("\"")
                    } else if (inImporterDeps && indent == 8 && currentImporterPkg != null && trimmed.startsWith("version:")) {
                        val rawVer = trimmed.removePrefix("version:").trim().removeSurrounding("'").removeSurrounding("\"")
                        importerDeps[currentImporterPkg!!] = rawVer
                        currentImporterPkg = null
                    }
                }
                "snapshots:" -> {
                    if (indent == 2 && trimmed.endsWith(":")) {
                        val rawKey = trimmed.removeSuffix(":").trim()
                        val unquoted = if (rawKey.endsWith("{}")) rawKey.removeSuffix("{}").trim() else rawKey
                        currentSnapshotKey = unquoted.removeSurrounding("'").removeSurrounding("\"")
                        inSnapshotDeps = false
                        snapshots.putIfAbsent(currentSnapshotKey!!, linkedMapOf())
                    } else if (indent == 4 && currentSnapshotKey != null) {
                        inSnapshotDeps = trimmed == "dependencies:" || trimmed == "optionalDependencies:"
                    } else if (indent == 6 && currentSnapshotKey != null && inSnapshotDeps && ":" in trimmed) {
                        val idx = trimmed.indexOf(':')
                        val depName = trimmed.substring(0, idx).trim().removeSurrounding("'").removeSurrounding("\"")
                        val depVer = trimmed.substring(idx + 1).trim().removeSurrounding("'").removeSurrounding("\"")
                        if (depName.isNotEmpty() && depVer.isNotEmpty()) {
                            snapshots.getValue(currentSnapshotKey!!)[depName] = depVer
                        }
                    }
                }
            }
        }
        return importerDeps to snapshots
    }

    @Suppress("UNCHECKED_CAST")
    private fun indexRemoteWebPackages(files: Set<File>): Map<Pair<String, String>, NpmPkgLicenseInfo> {
        val pkgJsonFiles = files.filter { it.name == "package.json" }.sortedBy { it.absolutePath }
        val byDir = files.groupBy { it.parentFile.absolutePath }
        val map = linkedMapOf<Pair<String, String>, NpmPkgLicenseInfo>()
        for (pkgJson in pkgJsonFiles) {
            val parsed = JsonSlurper().parse(pkgJson) as? Map<String, Any?> ?: continue
            val name = parsed["name"]?.toString()?.takeIf { it.isNotBlank() } ?: continue
            val version = parsed["version"]?.toString()?.takeIf { it.isNotBlank() } ?: continue
            val licenseLabel = parsed["license"]?.toString()?.takeIf { it.isNotBlank() } ?: "MIT"
            val dirFiles = byDir[pkgJson.parentFile.absolutePath].orEmpty()
            val licenseFile = listOf("LICENSE", "LICENSE.md", "LICENSE.txt", "LICENCE", "LICENCE.md", "LICENCE.txt")
                .firstNotNullOfOrNull { candidate -> dirFiles.firstOrNull { it.name.equals(candidate, ignoreCase = true) } }
            map.putIfAbsent(name to version, NpmPkgLicenseInfo(licenseLabel, licenseFile))
        }
        return map
    }

    private data class PomInfo(
        val name: String?,
        val url: String?,
        val licenses: List<Pair<String, String?>>,
    )

    private fun parsePomWithParent(pomFile: File): PomInfo {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pomFile)
        val root = doc.documentElement
        val name = directChildText(root, "name")
        val url = directChildText(root, "url")
        val licenses = parseLicensesElement(root)
        if (licenses.isNotEmpty()) return PomInfo(name, url, licenses)

        // Check parent POM in local Gradle cache if present
        val parentEl = directChild(root, "parent")
        if (parentEl != null) {
            val pGroup = directChildText(parentEl, "groupId")
            val pArtifact = directChildText(parentEl, "artifactId")
            val pVersion = directChildText(parentEl, "version")
            if (!pGroup.isNullOrBlank() && !pArtifact.isNullOrBlank() && !pVersion.isNullOrBlank()) {
                val parentPom = findCachedPom(pomFile, pGroup, pArtifact, pVersion)
                if (parentPom != null) {
                    val parentInfo = parsePomWithParent(parentPom)
                    if (parentInfo.licenses.isNotEmpty()) {
                        return PomInfo(name ?: parentInfo.name, url ?: parentInfo.url, parentInfo.licenses)
                    }
                }
            }
        }
        return PomInfo(name, url, emptyList())
    }

    private fun findCachedPom(anyCachedPom: File, group: String, artifact: String, version: String): File? {
        // Gradle cache layout: .../files-2.1/<group>/<artifact>/<version>/<hash>/<artifact>-<version>.pom
        val files21 = generateSequence(anyCachedPom.parentFile) { it.parentFile }
            .firstOrNull { it.name == "files-2.1" } ?: return null
        val versionDir = File(files21, "$group/$artifact/$version")
        if (!versionDir.isDirectory) return null
        return versionDir.walkTopDown().maxDepth(2)
            .firstOrNull { it.isFile && it.name == "$artifact-$version.pom" }
    }

    private fun parseLicensesElement(root: Element): List<Pair<String, String?>> {
        val licensesEl = directChild(root, "licenses") ?: return emptyList()
        val result = mutableListOf<Pair<String, String?>>()
        val children = licensesEl.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            if (node.tagName == "license") {
                val licName = directChildText(node, "name")?.trim().orEmpty()
                val licUrl = directChildText(node, "url")?.trim()
                if (licName.isNotEmpty() || !licUrl.isNullOrEmpty()) {
                    result.add(licName to licUrl)
                }
            }
        }
        return result
    }

    private fun directChild(parent: Element, tag: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            if (node.tagName == tag) return node
        }
        return null
    }

    private fun directChildText(parent: Element, tag: String): String? =
        directChild(parent, tag)?.textContent?.trim()

    private fun extractZipEntries(zipFile: File, predicate: (String) -> Boolean): List<Pair<String, String>> {
        if (!zipFile.isFile) return emptyList()
        val found = mutableListOf<Pair<String, String>>()
        ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory && predicate(entry.name)) {
                    found.add(entry.name to zip.readBytes().decodeToString())
                }
            }
        }
        return found
    }

    private fun extractEmbeddedLicenseTexts(artifactFile: File): List<Pair<String, String>> {
        if (!artifactFile.isFile) return emptyList()
        val found = mutableListOf<Pair<String, String>>()
        val ext = artifactFile.extension.lowercase()
        if (ext == "jar" || ext == "aar") {
            ZipInputStream(artifactFile.inputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (isLicenseEntry(name)) {
                        found.add(name to zip.readBytes().decodeToString())
                    } else if (ext == "aar" && name == "classes.jar") {
                        ZipInputStream(ByteArrayInputStream(zip.readBytes())).use { inner ->
                            while (true) {
                                val innerEntry = inner.nextEntry ?: break
                                if (!innerEntry.isDirectory && isLicenseEntry(innerEntry.name)) {
                                    found.add("classes.jar!/${innerEntry.name}" to inner.readBytes().decodeToString())
                                }
                            }
                        }
                    }
                }
            }
        }
        return found
    }

    private fun isLicenseEntry(name: String): Boolean {
        val upper = name.uppercase()
        if (upper.endsWith(".CLASS") || upper.endsWith(".MF") || upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA")) {
            return false
        }
        val base = upper.substringAfterLast('/')
        return base.startsWith("LICENSE") || base.startsWith("NOTICE") || base.startsWith("COPYING")
    }

    private fun findManualLicense(group: String, module: String, version: String, manualByName: Map<String, File>): File? {
        return manualByName["$module-$version.txt"]
            ?: manualByName["$group-$module-$version.txt"]
    }

    private fun resolveLicenseLabel(
        group: String,
        module: String,
        pom: PomInfo?,
        embeddedTexts: List<Pair<String, String>>,
        manualMatch: File?,
    ): Pair<String, String?> {
        val firstPom = pom?.licenses?.firstOrNull()
        if (firstPom != null) {
            val normalized = normalizeLicenseName(firstPom.first, firstPom.second)
            return normalized to firstPom.second
        }
        val supplement = knownPomSupplements["$group:$module"]
        if (supplement != null) return supplement
        if (manualMatch != null) return "Apache-2.0" to null
        if (embeddedTexts.isNotEmpty()) return "See included license" to null
        return "" to null
    }

    private fun normalizeLicenseName(rawName: String, url: String?): String {
        val combined = "$rawName ${url.orEmpty()}".lowercase()
        return when {
            "apache" in combined && "2" in combined -> "Apache-2.0"
            "bsd-3" in combined || "3-clause" in combined || "new bsd" in combined || "bsd 3-clause" in combined -> "BSD-3-Clause"
            "bsd-2" in combined || "2-clause" in combined || "simplified bsd" in combined -> "BSD-2-Clause"
            "bsd" in combined -> "BSD-3-Clause"
            "mit" in combined -> "MIT"
            "eclipse public license" in combined && "2.0" in combined -> "EPL-2.0"
            "eclipse public license" in combined && "1.0" in combined -> "EPL-1.0"
            "lgpl" in combined && "2.1" in combined -> "LGPL-2.1"
            "gpl" in combined && "3" in combined -> "GPL-3.0"
            "unlicense" in combined -> "Unlicense"
            "isc" in combined -> "ISC"
            rawName.isNotBlank() -> rawName
            else -> url.orEmpty()
        }
    }

    private fun standardLicenseText(licenseLabel: String, apache2Text: String): String? = when (licenseLabel) {
        "Apache-2.0" -> apache2Text
        "EPL-1.0" -> EPL1_INFO
        "EPL-2.0" -> EPL2_INFO
        else -> null
    }

    private fun sanitizeFileName(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9._-]"), "_")

    companion object {
        // Verified supplements only for artifacts whose published POMs omit <licenses>
        // (documented in docs/agents/reports/RELEASE-INVENTORY.md).
        private val knownPomSupplements = mapOf(
            "com.google.zxing:core" to ("Apache-2.0" to "https://www.apache.org/licenses/LICENSE-2.0"),
            "com.google.guava:guava" to ("Apache-2.0" to "https://www.apache.org/licenses/LICENSE-2.0"),
            "com.google.guava:failureaccess" to ("Apache-2.0" to "https://www.apache.org/licenses/LICENSE-2.0"),
            "com.google.guava:listenablefuture" to ("Apache-2.0" to "https://www.apache.org/licenses/LICENSE-2.0"),
            "org.slf4j:slf4j-api" to ("MIT" to "https://opensource.org/licenses/MIT"),
            "org.slf4j:slf4j-nop" to ("MIT" to "https://opensource.org/licenses/MIT"),
        )

        fun findPomInGradleCache(artifactFile: File, module: String, version: String): File? {
            val versionDir = artifactFile.parentFile?.parentFile ?: return null
            if (!versionDir.isDirectory) return null
            return versionDir.walkTopDown().maxDepth(2)
                .firstOrNull { it.isFile && it.name == "$module-$version.pom" }
        }

        private const val EPL1_INFO = "Eclipse Public License - v 1.0 (https://www.eclipse.org/legal/epl-v10.html)"
        private const val EPL2_INFO = "Eclipse Public License - v 2.0 (https://www.eclipse.org/legal/epl-2.0/)"
    }
}

@CacheableTask
abstract class ExportReleaseClasspathIds : DefaultTask() {
    @get:Input
    abstract val moduleIds: ListProperty<String>

    @get:Input
    abstract val localFileNames: ListProperty<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val enginePropertiesFile: RegularFileProperty

    @get:Input
    abstract val nextlibVersion: Property<String>

    @get:OutputFile
    abstract val classpathIdsFile: RegularFileProperty

    @TaskAction
    fun export() {
        val ids = linkedSetOf<String>()
        ids.addAll(moduleIds.get())
        val props = Properties().apply { enginePropertiesFile.get().asFile.inputStream().use { load(it) } }
        val engineVer = props.getProperty("version", "unknown")
        val nextlibVer = nextlibVersion.get()
        for (fileName in localFileNames.get()) {
            when {
                fileName.startsWith("nuvio-engine-android-") -> ids.add("nuvio-engine-android:$engineVer")
                fileName == "nextlib-media3ext.aar" -> ids.add("io.github.anilbeesetti:nextlib-media3ext:$nextlibVer")
                fileName == "lib-decoder-av1-1.11.1.aar" -> ids.add("playback-compat:lib-decoder-av1:1.11.1")
                else -> ids.add("local-file:$fileName")
            }
        }
        classpathIdsFile.get().asFile.apply {
            parentFile.mkdirs()
            writeText(ids.sorted().joinToString("\n") + "\n")
        }
    }
}

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
val resolveEngineTask = rootProject.tasks.named("resolveEmbeddedEngineAar")

val exportReleaseClasspathIds = tasks.register<ExportReleaseClasspathIds>("exportReleaseClasspathIds") {
    classpathIdsFile.set(layout.buildDirectory.file("generated/licenses/release-classpath-ids.txt"))
    enginePropertiesFile.set(rootProject.file("gradle/engine.properties"))
    nextlibVersion.set(catalog.findVersion("nextlib").get().requiredVersion)
}

val generateLicenseNotices = tasks.register<GenerateLicenseNotices>("generateLicenseNotices") {
    dependsOn(resolveEngineTask)
    dependsOn("installRemoteWeb")
    outputDir.set(layout.buildDirectory.dir("generated/licenses/assets"))
    apache2Template.set(file("src/main/assets/licenses/ipaddress-5.6.2.txt"))
    manualLicenseFiles.from(fileTree("src/main/assets/licenses"))
    embeddedEngineAar.set(layout.file(resolveEngineTask.map { it.outputs.files.singleFile }))
    enginePropertiesFile.set(rootProject.file("gradle/engine.properties"))
    nextlibVersion.set(catalog.findVersion("nextlib").get().requiredVersion)
    thirdPartyLicenseFiles.from(
        rootProject.fileTree("third_party") {
            include(
                "media3-ffmpeg-decoder/LICENSE", "media3-ffmpeg-decoder/NOTICE",
                "media3-ffmpeg-decoder/FFMPEG-LICENSE.md", "media3-ffmpeg-decoder/COPYING.LGPLv2.1",
                "nextlib-media3ext/LICENSE", "nextlib-media3ext/FFmpeg-LGPL-3.0", "nextlib-media3ext/dav1d-LICENSE",
                "playback-compat/*LICENSE",
            )
        },
    )
    remoteWebPackageJson.set(rootProject.file("remote-web/package.json"))
    remoteWebPnpmLock.set(rootProject.file("remote-web/pnpm-lock.yaml"))
    remoteWebLicenseFiles.from(
        rootProject.fileTree("remote-web/node_modules/.pnpm") {
            include(
                "*/node_modules/*/LICENSE*",
                "*/node_modules/*/LICENCE*",
                "*/node_modules/@*/*/LICENSE*",
                "*/node_modules/@*/*/LICENCE*",
                "*/node_modules/*/package.json",
                "*/node_modules/@*/*/package.json",
            )
        },
    )
}

configurations.matching { it.name == "releaseRuntimeClasspath" }.configureEach {
    val conf = this
    val resolvedView = conf.incoming.artifactView {
        componentFilter { it is ModuleComponentIdentifier }
    }.artifacts.resolvedArtifacts
    val localView = conf.incoming.artifactView {
        componentFilter { it !is ModuleComponentIdentifier && it !is ProjectComponentIdentifier }
    }.artifacts.resolvedArtifacts
    exportReleaseClasspathIds.configure {
        moduleIds.set(
            resolvedView.map { results ->
                results.mapNotNull { result ->
                    val cid = result.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
                    "${cid.group}:${cid.module}:${cid.version}"
                }.distinct()
            },
        )
        localFileNames.set(localView.map { results -> results.map { it.file.name } })
    }
    generateLicenseNotices.configure {
        val specsProvider = resolvedView.map { results ->
            results.mapNotNull { result: ResolvedArtifactResult ->
                val cid = result.id.componentIdentifier
                when (cid) {
                    is ModuleComponentIdentifier -> {
                        val pom = GenerateLicenseNotices.findPomInGradleCache(result.file, cid.module, cid.version)
                        "${cid.group}|${cid.module}|${cid.version}|${result.file.absolutePath}|${pom?.absolutePath.orEmpty()}"
                    }
                    is ProjectComponentIdentifier -> null
                    else -> null
                }
            }
        }
        moduleSpecs.set(specsProvider)
        localFileNames.set(localView.map { results -> results.map { it.file.name } })
        localFiles.from(localView.map { results -> results.map { it.file } })
        artifactFiles.from(resolvedView.map { results ->
            results.filter { it.id.componentIdentifier is ModuleComponentIdentifier }.map { it.file }
        })
        pomFiles.from(resolvedView.map { results ->
            results.mapNotNull { result ->
                val cid = result.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
                GenerateLicenseNotices.findPomInGradleCache(result.file, cid.module, cid.version)
            }
        })
    }
}
