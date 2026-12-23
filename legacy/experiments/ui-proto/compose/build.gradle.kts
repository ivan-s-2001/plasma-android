// Standalone-сборка прототипа (CONTRACT §1/§4): версии скопированы из корневого
// gradle/libs.versions.toml, чтобы референс совпадал с Plasma 1.0.0:
// agp 9.5.1, kotlin 2.4.21, compose-bom 2026.09.00, tv-material 1.1.0,
// media3 1.11.1, coil 3.6.3, okhttp 5.5.1, serialization 1.13.0,
// coroutines 1.11.0, core-ktx 1.19.1, activity-compose 1.13.0.
// Задача 199d (исследование 8.2): flavors reference/tsx; сгенерированный Kotlin
// из tools/tsx-ui-compiler подключается только к flavor tsx через Node-задачу.
import com.github.gradle.node.pnpm.task.PnpmTask
import org.gradle.api.file.DirectoryProperty

plugins {
    id("com.android.application") version "9.5.1"
    // AGP 9: встроенная поддержка Kotlin; KGP-плагин объявлен (не применён) —
    // так корневой проект закрепляет версию 2.4.21 (см. build.gradle.kts корня).
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21"
    // Node 7.1.0, как remote-web в корневом проекте (AGENTS: команды сборки).
    id("com.github.node-gradle.node") version "7.1.0"
}

// Компилятор TSX — отдельный pnpm-пакет корневого проекта (исследование 8.1/8.2).
val tsxCompilerDir = file("../../../../tools/tsx-ui-compiler")
val tsxSourceDir = file("../../../experiments/ui-proto/tsx")
val tsxGeneratedDir = layout.buildDirectory.dir("generated/plasma-ui/tsx/kotlin")

node {
    download.set(true)
    // Иначе плагин добавляет project-репозиторий дистрибутива Node, и в режиме
    // PREFER_PROJECT он вытесняет репозитории settings (проверено: все зависимости
    // «Could not find»). Образец — app-tv/build.gradle.kts корневого проекта.
    distBaseUrl.set(null as String?) // Distribution repository lives in settings (FAIL_ON_PROJECT_REPOS).
    version.set("24.15.0")
    pnpmVersion.set("12.5.1")
    nodeProjectDir.set(tsxCompilerDir)
}

val installTsxCompiler by tasks.registering(PnpmTask::class) {
    pnpmCommand.set(listOf("install", "--frozen-lockfile"))
    inputs.files(tsxCompilerDir.resolve("package.json"), tsxCompilerDir.resolve("pnpm-lock.yaml"))
    outputs.dir(tsxCompilerDir.resolve("node_modules"))
}

abstract class GenerateTsxHome : PnpmTask() {
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
}

// Генерация Kotlin из Home.tsx: входы — исходники компилятора и TSX-прототипа,
// выход — каталог генерации. Повторная сборка без изменений — UP-TO-DATE.
val generateTsxHome by tasks.registering(GenerateTsxHome::class) {
    dependsOn(installTsxCompiler)
    pnpmCommand.set(listOf(
        "generate",
        "--entry", tsxSourceDir.resolve("Home.tsx").absolutePath,
        "--schema", tsxSourceDir.resolve("home.ui.json").absolutePath,
        "--tokens", tsxSourceDir.resolve("tokens.json").absolutePath,
        "--target", "kotlin",
        "--out", tsxGeneratedDir.get().asFile.absolutePath,
    ))
    outputDir.set(tsxGeneratedDir)
    inputs.files(
        fileTree(tsxCompilerDir) { include("src/**", "package.json", "pnpm-lock.yaml", "tsconfig.json") },
        fileTree(tsxSourceDir) { include("Home.tsx", "home.ui.json", "tokens.json") },
    )
}

android {
    namespace = "app.plasmatv.proto.compose"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.plasmatv.proto.compose"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        // CONTRACT §4 + задача 194: x86 нужен для эмулятора tv34 (ABI x86).
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86")
        }
    }

    // 8.2 п.1: две реализации главной — ручная (reference) и сгенерированная (tsx).
    // Namespace и имя activity общие; в tsx отличается только application ID.
    flavorDimensions += "ui"
    productFlavors {
        create("reference") {
            dimension = "ui"
            // applicationId — из defaultConfig (CONTRACT §4).
        }
        create("tsx") {
            dimension = "ui"
            applicationId = "app.plasmatv.proto.tsx"
        }
    }

    buildTypes {
        release {
            // CONTRACT §4: release, минификация (R8), подпись отладочным ключом.
            isMinifyEnabled = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // 199e: BuildConfig.FLAVOR больше не читается — клавиши дома
        // маршрутизируются одинаково для обоих flavors (ProtoAppState).
    }
}

// 8.2 п.3: generated Kotlin — только в варианте flavor tsx, отдельный output.
androidComponents {
    onVariants { variant ->
        if (variant.flavorName == "tsx") {
            variant.sources.kotlin?.addGeneratedSourceDirectory(generateTsxHome) { task -> task.outputDir }
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    // Coil 3 как в Plasma: память + диск кеш включены по умолчанию, сеть — OkHttp.
    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
}