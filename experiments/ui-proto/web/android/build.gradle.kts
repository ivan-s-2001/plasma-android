// Standalone-сборка прототипа: версии скопированы из корневого gradle/libs.versions.toml
// (agp 9.5.1, media3 1.11.1), webkit 1.14.0. Kotlin-поддержка встроенная в AGP 9
// (как в корневом проекте: kotlin.android-плагин там объявлен, но не применяется).
plugins {
    id("com.android.application") version "9.5.1"
}

android {
    namespace = "app.plasmatv.proto.web"
    compileSdk = 36

    defaultConfig {
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    // Задача 199f: два варианта веб-прототипа на одном эмуляторе — рукописный
    // (web) и сгенерированный из Home.tsx (tsxweb); разные applicationId, чтобы
    // приложения сосуществовали и запускались независимо.
    flavorDimensions += "proto"
    productFlavors {
        create("web") {
            dimension = "proto"
            applicationId = "app.plasmatv.proto.web"
        }
        create("tsxweb") {
            dimension = "proto"
            applicationId = "app.plasmatv.proto.tsxweb"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            // Подпись — отладочным ключом (CONTRACT §4: «Android debug key is fine»).
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    // Ассеты прототипа: только веб-бандл. Фикстура (данные, картинки,
    // видео, иконки) НЕ бандлится — она раздаётся по HTTP из baseUrl (CONTRACT §2).
    // Flavor web — рукописный бандл ../dist; flavor tsxweb — сгенерированный ../dist-tsx.
    val stagedAssets = layout.buildDirectory.dir("protoAssets")
    val stagedTsxAssets = layout.buildDirectory.dir("protoAssetsTsx")
    val stageProtoAssets = tasks.register<Copy>("stageProtoAssets") {
        doFirst {
            val dist = rootProject.file("../dist")
            if (!dist.isDirectory) {
                error("Нет каталога ${dist}: сначала соберите веб-приложение (pnpm build)")
            }
        }
        from(rootProject.file("../dist")) // веб-бандл: experiments/ui-proto/web/dist
        into(stagedAssets)
    }
    val stageProtoAssetsTsx = tasks.register<Copy>("stageProtoAssetsTsx") {
        doFirst {
            val dist = rootProject.file("../dist-tsx")
            if (!dist.isDirectory) {
                error("Нет каталога ${dist}: сначала соберите веб-прототип (pnpm build:tsx)")
            }
        }
        from(rootProject.file("../dist-tsx")) // сгенерированный бандл: experiments/ui-proto/web/dist-tsx
        into(stagedTsxAssets)
    }
    sourceSets["main"].assets.setSrcDirs(listOf(stagedAssets))
    sourceSets["tsxweb"].assets.setSrcDirs(listOf(stagedTsxAssets))
}

tasks.named("preBuild") {
    dependsOn("stageProtoAssets", "stageProtoAssetsTsx")
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.webkit:webkit:1.14.0")
}