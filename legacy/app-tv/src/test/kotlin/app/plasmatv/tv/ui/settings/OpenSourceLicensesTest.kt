package app.plasmatv.tv.ui.settings

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A10-LIC: проверка сгенерированного списка лицензий экрана «Лицензии открытого ПО».
 */
class OpenSourceLicensesTest {
    private fun appTvDir(): File =
        listOf(File("."), File("app-tv")).first { File(it, "build.gradle.kts").isFile }

    private fun generatedLicensesDir(): File =
        File(appTvDir(), "build/generated/licenses/assets/licenses")

    @Test fun `OpenSourceLicenses loads manifest instead of hardcoded list`() {
        val source = File(appTvDir(), "src/main/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicenses.kt").readText()
        assertTrue(
            "OpenSourceLicenses.kt must load generated licenses/manifest.json",
            "licenses/manifest.json" in source,
        )
        assertFalse(
            "OpenSourceLicenses.kt must not keep the old hardcoded 6-item list",
            "License(\"AndroidX Media3 · Compose\"" in source,
        )
    }

    @Test fun `generated license manifest covers releaseRuntimeClasspath artifacts`() {
        val dir = generatedLicensesDir()
        val manifestFile = File(dir, "manifest.json")
        assertTrue("Generated license manifest not found at ${manifestFile.absolutePath}", manifestFile.isFile)

        val entries = Json.parseToJsonElement(manifestFile.readText()).jsonArray
        assertTrue("Expected at least 100 entries in manifest.json, got ${entries.size}", entries.size >= 100)

        val ids = entries.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }.toSet()
        val requiredCoordinates = listOf(
            "com.github.seancfoley:ipaddress",
            "com.google.zxing:core",
            "androidx.media3:media3-exoplayer",
            "androidx.media3:media3-container",
            "io.ktor:ktor-server-cio-jvm",
            "com.squareup.okhttp3:okhttp-android",
            "org.jetbrains.kotlin:kotlin-stdlib",
            "com.google.guava:guava",
            "org.slf4j:slf4j-api",
            "androidx.datastore:datastore-preferences-external-protobuf",
            "com.suyashbelekar:exoplayerhdrutils",
        )
        for (coord in requiredCoordinates) {
            assertTrue(
                "Missing $coord in generated license manifest",
                ids.any { it.startsWith("$coord:") || it == coord },
            )
        }

        val manualAssetsDir = File(appTvDir(), "src/main/assets/licenses")
        for (element in entries) {
            val obj = element.jsonObject
            val id = obj["id"]?.jsonPrimitive?.content.orEmpty()
            val name = obj["name"]?.jsonPrimitive?.content.orEmpty()
            val license = obj["license"]?.jsonPrimitive?.content.orEmpty()
            val assets = obj["assets"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            val raw = obj["raw"]?.jsonPrimitive?.content.orEmpty()
            assertTrue("Entry $id has blank name", name.isNotBlank())
            assertTrue("Entry $id has blank license", license.isNotBlank())
            assertTrue("Entry $id has neither assets nor raw resource", assets.isNotEmpty() || raw.isNotBlank())
            for (asset in assets) {
                val exists = File(dir, asset).isFile || File(manualAssetsDir, asset).isFile
                assertTrue("Asset $asset referenced by $id does not exist", exists)
            }
        }
    }

    @Test fun `generated manifest includes nuvio-engine fork, native libs and remote-web prod deps`() {
        val dir = generatedLicensesDir()
        val manifestFile = File(dir, "manifest.json")
        assertTrue("Generated license manifest not found", manifestFile.isFile)
        val entries = Json.parseToJsonElement(manifestFile.readText()).jsonArray
        val byId = entries.associateBy { it.jsonObject["id"]?.jsonPrimitive?.content.orEmpty() }

        // 1. nuvio-engine fork + LICENSE + THIRD_PARTY_NOTICES
        val nuvioEntry = byId.entries.firstOrNull { "nuvio-engine" in it.key }?.value?.jsonObject
        assertTrue("Missing nuvio-engine entry in manifest.json", nuvioEntry != null)
        val nuvioAssets = nuvioEntry!!["assets"]!!.jsonArray.map { File(dir, it.jsonPrimitive.content).readText() }.joinToString("\n")
        assertTrue("nuvio-engine notice must mention plasma-media/nuvio-engine fork", "plasma-media/nuvio-engine" in nuvioAssets)
        assertTrue("nuvio-engine notice must include GPL/LICENSE text", "GNU GENERAL PUBLIC LICENSE" in nuvioAssets)
        assertTrue("nuvio-engine notice must include THIRD_PARTY_NOTICES (libtorrent, OpenSSL, Boost)", "libtorrent" in nuvioAssets && "OpenSSL" in nuvioAssets && "Boost" in nuvioAssets)

        // 2. Native playback libs
        assertTrue("Missing nextlib-media3ext entry", byId.keys.any { "nextlib-media3ext" in it })
        assertTrue("Missing playback-compat entry", byId.keys.any { "playback-compat" in it || "lib-decoder-av1" in it })
        assertTrue("Missing media3-ffmpeg-decoder entry", byId.keys.any { "media3-ffmpeg-decoder" in it })

        // 3. Phone web app prod dependencies (solid-js, @solidjs/web), and NO devDependencies (vitest/vite)
        assertTrue("Missing remote-web solid-js", byId.keys.any { "solid-js" in it })
        assertTrue("Missing remote-web @solidjs/web", byId.keys.any { "@solidjs/web" in it })
        assertFalse("devDependency vitest must not be in manifest", byId.keys.any { "vitest" in it })
        assertFalse("devDependency happy-dom must not be in manifest", byId.keys.any { "happy-dom" in it })
    }

    @Test fun `every releaseRuntimeClasspath artifact has an entry on the licenses screen`() {
        val dir = generatedLicensesDir()
        val classpathIdsFile = File(appTvDir(), "build/generated/licenses/release-classpath-ids.txt")
        assertTrue(
            "Expected release-classpath-ids.txt generated from releaseRuntimeClasspath",
            classpathIdsFile.isFile,
        )
        val expectedIds = classpathIdsFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        assertTrue("releaseRuntimeClasspath must not be empty", expectedIds.isNotEmpty())

        val entries = parseLicenseManifest(File(dir, "manifest.json").readText())
        val manifestIds = entries.map { it.id }.toSet()
        val missing = expectedIds - manifestIds
        assertTrue("Artifacts in releaseRuntimeClasspath missing from licenses screen: $missing", missing.isEmpty())
    }

    @Test fun `npm notices use full copyright text from pinned node_modules and lockfile`() {
        val dir = generatedLicensesDir()
        val manifest = parseLicenseManifest(File(dir, "manifest.json").readText())
        val solidJs = manifest.firstOrNull { it.id.startsWith("npm:solid-js:") }
        assertTrue("Missing npm:solid-js entry", solidJs != null)
        val solidText = File(dir, solidJs!!.assets.single()).readText().replace(Regex("\\s+"), " ")
        assertTrue(
            "npm:solid-js notice must include full MIT copyright from node_modules",
            "Copyright (c) 2016-2025 Ryan Carniato" in solidText && "EXPRESS OR IMPLIED" in solidText,
        )
    }

    @Test fun `exoplayerhdrutils and all generated notices use full untruncated license texts`() {
        val dir = generatedLicensesDir()
        val manifest = parseLicenseManifest(File(dir, "manifest.json").readText())
        val hdr = manifest.firstOrNull { it.id.startsWith("com.suyashbelekar:exoplayerhdrutils:") }
        assertTrue("Missing exoplayerhdrutils entry", hdr != null)
        val hdrText = File(dir, hdr!!.assets.single()).readText().replace(Regex("\\s+"), " ")
        assertTrue(
            "exoplayerhdrutils must include author copyright and full MIT disclaimer",
            "Copyright (c) 2026 Suyash Belekar" in hdrText && "EXPRESS OR IMPLIED" in hdrText && "AUTHORS OR COPYRIGHT HOLDERS" in hdrText,
        )

        val generatedFiles = File(dir, "generated").listFiles()?.filter { it.extension == "txt" }.orEmpty()
        assertTrue("Expected generated license txt files", generatedFiles.isNotEmpty())
        for (file in generatedFiles) {
            val normalized = file.readText().replace(Regex("\\s+"), " ")
            if ("WITHOUT WARRANTY OF ANY KIND." in normalized) {
                assertTrue(
                    "Truncated MIT/warranty disclaimer in ${file.name}",
                    "EXPRESS OR IMPLIED" in normalized,
                )
            }
        }
    }

    @Test fun `nextlib native dependencies and remote-web bundled signals are on the licenses screen`() {
        val dir = generatedLicensesDir()
        val manifest = parseLicenseManifest(File(dir, "manifest.json").readText())

        val nextlib = manifest.firstOrNull { "nextlib-media3ext" in it.id }
        assertTrue("Missing nextlib-media3ext entry", nextlib != null)
        val nextlibText = File(dir, nextlib!!.assets.single()).readText().lowercase()
        for (nativeLib in listOf("libass", "fribidi", "freetype", "libunibreak", "harfbuzz", "fontconfig", "expat")) {
            assertTrue(
                "nextlib-media3ext notice must include $nativeLib from assets/native-dependencies/",
                nativeLib in nextlibText,
            )
        }

        val signals = manifest.firstOrNull { it.id.startsWith("npm:@solidjs/signals:") }
        assertTrue("Missing npm:@solidjs/signals entry in manifest.json", signals != null)
        val signalsText = File(dir, signals!!.assets.single()).readText().replace(Regex("\\s+"), " ")
        assertTrue(
            "npm:@solidjs/signals notice must include full MIT copyright",
            "Copyright (c) 2023-2025 Ryan Carniato" in signalsText && "EXPRESS OR IMPLIED" in signalsText,
        )

        val compat = manifest.firstOrNull { "playback-compat" in it.id || "lib-decoder-av1" in it.id }
        assertTrue("Missing playback-compat entry", compat != null)
        assertTrue(
            "playback-compat license label must include Apache-2.0 for cpu-features",
            "Apache-2.0" in compat!!.license,
        )
        val compatText = File(dir, compat.assets.single()).readText()
        assertTrue(
            "playback-compat notice header must mention cpu-features Apache-2.0",
            "cpu-features Apache-2.0" in compatText,
        )
    }

    @Test fun `OpenSourceLicenses list uses lazy sheet without eager forEach or literal tokens`() {
        val source = File(appTvDir(), "src/main/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicenses.kt").readText()
        assertTrue("OpenSourceLicenses must use LazyOptionSheet", "LazyOptionSheet(" in source)
        assertFalse("OpenSourceLicenses must not eagerly compose all entries with entries.forEach", "entries.forEach" in source)
        val literalDp = Regex("\\b\\d+\\.dp\\b")
        val literalColor = Regex("Color\\(0x")
        assertFalse("OpenSourceLicenses must not use literal .dp", literalDp.containsMatchIn(source))
        assertFalse("OpenSourceLicenses must not use literal Color(0x...)", literalColor.containsMatchIn(source))
    }

    @Test fun `resolveLicenseListFocusTarget selects first row on cold load and restores lastOpenedId`() {
        assertNull(resolveLicenseListFocusTarget(entries = null, lastOpenedId = null))
        assertNull(resolveLicenseListFocusTarget(entries = emptyList(), lastOpenedId = "a"))

        val entries = listOf(
            LicenseEntry(id = "first", name = "First"),
            LicenseEntry(id = "middle", name = "Middle"),
            LicenseEntry(id = "last", name = "Last"),
        )
        assertEquals(
            LicenseListFocusTarget(id = "first", index = 0),
            resolveLicenseListFocusTarget(entries, lastOpenedId = null),
        )
        assertEquals(
            LicenseListFocusTarget(id = "middle", index = 1),
            resolveLicenseListFocusTarget(entries, lastOpenedId = "middle"),
        )
        assertEquals(
            LicenseListFocusTarget(id = "first", index = 0),
            resolveLicenseListFocusTarget(entries, lastOpenedId = "missing"),
        )
    }
}
