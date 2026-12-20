// Standalone-сборка прототипа nsh: версия AGP скопирована из корневого
// gradle/libs.versions.toml (9.5.1). Kotlin-поддержка встроенная в AGP 9
// (как в веб-прототипе experiments/ui-proto/web/android).
// nsh-рантайм — готовый AAR из GitHub Release v0.10.1 (URL и SHA-256 — в README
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
        // TV владельца — armeabi-v7a (CONTRACT §4); эмулятор tv36x64 — x86_64
        // (nsh не поддерживает 32-битный x86: tv34 непригоден, см. README).
        ndk {
            abiFilters += listOf("armeabi-v7a", "x86_64")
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