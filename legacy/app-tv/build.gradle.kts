import java.util.Properties
import org.gradle.api.tasks.CacheableTask
import com.github.gradle.node.pnpm.task.PnpmTask

plugins {
    alias(libs.plugins.node)
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
}

apply(from = rootProject.file("gradle/nextlib-codecs.gradle.kts"))
apply(from = rootProject.file("gradle/licenses.gradle.kts"))

node {
    download.set(true)
    distBaseUrl.set(null as String?) // Distribution repository lives in settings (FAIL_ON_PROJECT_REPOS).
    version.set("24.15.0")
    pnpmVersion.set("12.5.1")
    nodeProjectDir.set(rootProject.layout.projectDirectory.dir("remote-web"))
}

@CacheableTask
abstract class BuildRemoteWeb : PnpmTask() {
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
}
val installRemoteWeb = tasks.register<PnpmTask>("installRemoteWeb") {
    pnpmCommand.set(listOf("install", "--frozen-lockfile", "--prod=false",
        if (gradle.startParameter.isOffline) "--offline" else "--prefer-offline", "--engine-strict"))
    environment.put("NODE_ENV", "development") // build tools are devDependencies.
    inputs.files(rootProject.file("remote-web/package.json"), rootProject.file("remote-web/pnpm-lock.yaml"))
    outputs.dir(rootProject.file("remote-web/node_modules"))
}
val buildRemoteWeb = tasks.register<BuildRemoteWeb>("buildRemoteWeb") {
    dependsOn(installRemoteWeb)
    pnpmCommand.set(listOf("build"))
    outputDir.set(rootProject.layout.buildDirectory.dir("remote-web/dist"))
    environment.put("NODE_ENV", "production")
    environment.put("SOURCE_DATE_EPOCH", "0")
    environment.put("REMOTE_WEB_OUT", rootProject.layout.buildDirectory.dir("remote-web/dist/remote").map { it.asFile.absolutePath })
    inputs.files(rootProject.fileTree("remote-web") {
        include("src/**", "scripts/**", "public/**", "fixtures/**", "package.json", "pnpm-lock.yaml", ".nvmrc", "index.html", "vite.config.ts", "tsconfig.json")
    }, rootProject.file("ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

abstract class BundleLicenseTexts : Sync() {
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
}

abstract class BundleServices : Sync() {
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
}

val prepareServices = tasks.register<Exec>("prepareServices") {
    commandLine("python3", rootProject.file("../tools/services-manifest.py"), "prepare")
}

val bundleServices = tasks.register<BundleServices>("bundleServices") {
    val manifest = rootProject.file("../services/services.json")
    val signature = rootProject.file("../services/services.json.sig")
    dependsOn(prepareServices)
    from(manifest, signature)
    outputDir.set(layout.buildDirectory.dir("generated/services/assets"))
    into(outputDir)
}

val bundleLicenseTexts = tasks.register<BundleLicenseTexts>("bundleLicenseTexts") {
    into(outputDir)
    from(rootProject.file("third_party")) {
        into("licenses")
        include(
            "media3-ffmpeg-decoder/LICENSE", "media3-ffmpeg-decoder/NOTICE",
            "media3-ffmpeg-decoder/FFMPEG-LICENSE.md", "media3-ffmpeg-decoder/COPYING.LGPLv2.1",
            "nextlib-media3ext/LICENSE", "nextlib-media3ext/FFmpeg-LGPL-3.0", "nextlib-media3ext/dav1d-LICENSE",
            "playback-compat/*LICENSE",
        )
    }
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(bundleServices, BundleServices::outputDir)
    variant.sources.assets?.addGeneratedSourceDirectory(buildRemoteWeb, BuildRemoteWeb::outputDir)
    variant.sources.assets?.addGeneratedSourceDirectory(bundleLicenseTexts, BundleLicenseTexts::outputDir)
    variant.sources.assets?.addGeneratedSourceDirectory(
        tasks.named("generateLicenseNotices"),
        { it.property("outputDir") as DirectoryProperty },
    )
}
tasks.withType<Test>().configureEach {
    dependsOn(tasks.named("generateLicenseNotices"), tasks.named("exportReleaseClasspathIds"))
    inputs.files(
        layout.buildDirectory.file("generated/licenses/assets/licenses/manifest.json"),
        layout.buildDirectory.file("generated/licenses/release-classpath-ids.txt"),
    ).withPathSensitivity(PathSensitivity.NONE)
}

/*
 * Plasma TV's own TMDB credential (owner decision 2026-11-16, docs/04-architecture.md).
 * Source, first match wins: env PLASMA_TMDB_API_KEY, then `plasma.tmdbApiKey` in the
 * git-ignored local.properties. Never commit the value. It ends up inside the APK (BuildConfig);
 * that is accepted, obfuscation is not a protection. Release builds fail without it; debug builds
 * without it rely on a personal key entered in settings.
 */
val tmdbAppKey: String = providers.environmentVariable("PLASMA_TMDB_API_KEY")
    .orElse(
        providers.fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText.map { text ->
            Properties().apply { load(text.reader()) }.getProperty("plasma.tmdbApiKey").orEmpty()
        },
    )
    .getOrElse("")
    .trim()
// v3 API key (32 hex) or v4 read access token (JWT). Also guarantees a safe Java string literal.
require(tmdbAppKey.isEmpty() || tmdbAppKey.matches(Regex("[0-9a-f]{32}|eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"))) {
    "PLASMA_TMDB_API_KEY / plasma.tmdbApiKey is neither a TMDB v3 API key nor a v4 read access token"
}

// Installed TV OAuth clients cannot keep a client secret confidential; Google still requires this client value.
fun oauthConfig(env: String, property: String): String = providers.environmentVariable(env)
    .orElse(providers.fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText.map {
        Properties().apply { load(it.reader()) }.getProperty(property).orEmpty()
    }).getOrElse("").trim().also { value ->
        require(value.isEmpty() || value.matches(Regex("[A-Za-z0-9._-]{1,1024}"))) { "Invalid OAuth build configuration: $property" }
    }
val googleClientId = oauthConfig("PLASMA_GOOGLE_CLIENT_ID", "plasma.googleClientId")
val googleClientSecret = oauthConfig("PLASMA_GOOGLE_CLIENT_SECRET", "plasma.googleClientSecret")
require(googleClientId.isEmpty() == googleClientSecret.isEmpty()) { "Google TV OAuth requires both client ID and client secret" }
// Public client of the Microsoft identity platform: no secret. Without the ID OneDrive is shown as unavailable.
val oneDriveClientId = oauthConfig("PLASMA_ONEDRIVE_CLIENT_ID", "plasma.onedriveClientId")
// Yandex refuses its token endpoint without the secret. Without both values Yandex Disk is shown as unavailable.
val yandexClientId = oauthConfig("PLASMA_YANDEX_CLIENT_ID", "plasma.yandexClientId")
val yandexClientSecret = oauthConfig("PLASMA_YANDEX_CLIENT_SECRET", "plasma.yandexClientSecret")

// The only place to change for a release (tools/release.py reads this line). The tag is v<appVersion>.
val appVersion = "1.1.4"
// 1.0.0 -> 10000, 1.2.3 -> 10203: Android refuses an update whose code is lower than the installed one.
val appVersionCode = appVersion.split(".").map(String::toInt).let { (major, minor, patch) ->
    require(minor < 100 && patch < 100) { "minor and patch must stay below 100: $appVersion" }
    major * 10_000 + minor * 100 + patch
}

android {
    namespace = "app.plasmatv.tv"
    compileSdk = 37

    defaultConfig {
        // applicationId is provisional until the owner confirms it (see docs/11-decisions.md).
        applicationId = "app.plasmatv.tv"
        minSdk = 28
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
        buildConfigField("String", "TMDB_APP_KEY", "\"$tmdbAppKey\"")
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"$googleClientId\"")
        buildConfigField("String", "GOOGLE_CLIENT_SECRET", "\"$googleClientSecret\"")
        buildConfigField("String", "ONEDRIVE_CLIENT_ID", "\"$oneDriveClientId\"")
        buildConfigField("String", "YANDEX_CLIENT_ID", "\"$yandexClientId\"")
        buildConfigField("String", "YANDEX_CLIENT_SECRET", "\"$yandexClientSecret\"")
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Release APKs: arm64-v8a, armeabi-v7a and a universal APK with only these two ABIs.
    // x86/x86_64 are emulator-only. Splits are enabled only for release tasks, so debug
    // stays a single all-ABI APK (app-tv-debug.apk) for the x86 AVD.
    val releaseRequested = gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }
    splits {
        abi {
            isEnable = releaseRequested
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets.getByName("androidTest").assets.srcDir("schemas")
    sourceSets.getByName("androidTest").assets.srcDir("../remote-web/fixtures/v1")

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // JVM unit tests: unmocked android.jar methods (e.g. SystemClock in a Media3 exception
        // constructor) return default values instead of throwing, so localization tests can build them.
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

// Exported schemas are committed: every migration is checked against them.
room {
    schemaDirectory("$projectDir/schemas")
}

// A release without Plasma TV's TMDB key would require every user to register at TMDB.
val verifyTmdbAppKey by tasks.registering {
    val present = tmdbAppKey.isNotEmpty()
    inputs.property("tmdbAppKeyPresent", present)
    doLast {
        if (!present) throw GradleException(
            "Release needs Plasma TV's TMDB key: set PLASMA_TMDB_API_KEY or plasma.tmdbApiKey in local.properties",
        )
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyTmdbAppKey) }

// The universal APK would otherwise carry every ABI of the native dependencies.
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.packaging.jniLibs.excludes.addAll("lib/x86/**", "lib/x86_64/**")
    }
}

dependencies {
    implementation(project(":remote:server"))
    implementation(project(":ui:design"))
    implementation(project(":core:model"))
    implementation(project(":core:sync"))
    implementation(project(":providers:sync:google-drive"))
    implementation(project(":providers:sync:onedrive"))
    implementation(project(":providers:sync:yandex-disk"))
    implementation(project(":providers:sync:plasma-sync"))
    implementation(project(":core:network"))
    implementation(project(":providers:catalog:tmdb"))
    implementation(project(":core:catalog"))
    implementation(project(":providers:torrent-search:jackett"))
    implementation(project(":providers:torrent-search:jacred"))
    implementation(project(":core:torrent-search"))
    implementation(project(":engine:torrserver"))
    implementation(project(":engine:embedded"))
    runtimeOnly(files(rootProject.tasks.named("resolveEmbeddedEngineAar")))

    implementation(libs.androidx.media3.exoplayer)
    implementation("io.put:media3-ffmpeg-decoder:1.11.1+1")
    implementation("com.suyashbelekar:exoplayerhdrutils:0.3.0") {
        exclude(group = "androidx.media3")
    }
    implementation(files(rootProject.file("third_party/playback-compat/lib-decoder-av1-1.11.1.aar")))
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation("com.google.zxing:core:3.5.3")
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.tv.material)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.kotlinx.coroutines.test)
    // ViewModel-тесты экрана параметров TorrServer дёргают настоящий TorrServerSettingsClient на стабе.
    testImplementation(libs.okhttp.mockwebserver)
}
