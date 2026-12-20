// Standalone-сборка прототипа nsh: версия AGP скопирована из корневого
// gradle/libs.versions.toml (9.5.1). Kotlin-поддержка встроенная в AGP 9
// (как в веб-прототипе experiments/ui-proto/web/android).
// nsh-рантайм — готовый AAR из GitHub Release v0.10.0 (URL и SHA-256 — в README
// прототипа; файл в libs/ не коммитится, см. .gitignore).
plugins {
    id("com.android.application") version "9.5.1"
}

android {
    namespace = "app.plasmatv.proto.nsh"
    compileSdk = 36

    defaultConfig {
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // TV-релиз: только armeabi-v7a (задача 207: «только armeabi-v7a достаточно
        // для ТВ»); смоук на эмуляторе передаёт -Pproto.abi=x86_64 (вариант той же
        // release-сборки). nsh-рантайм — release-AAR из GitHub Release (не nsh-dev).
        ndk {
            val protoAbi = providers.gradleProperty("proto.abi").orNull
            abiFilters += listOf(protoAbi ?: "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            // nsh-бандл уже минифицирован (nsh build --release: QuickJS-байткод);
            // подпись — отладочным ключом (CONTRACT §4: «Android debug key is fine»).
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // Ассеты: только nsh-бандл (nsh build --release --out .../assets/nsh).
    // Фикстура (данные, картинки, видео, иконки) НЕ бандлится — раздаётся по HTTP
    // из baseUrl (CONTRACT §2).
    sourceSets["main"].assets.srcDirs("src/main/assets")
}

dependencies {
    implementation(files("libs/nsh.aar"))
}