plugins {
    id("com.android.application")
    id("dev.flutter.flutter-gradle-plugin")
}
android {
    namespace = "app.plasmatv.proto.flutter"
    compileSdk = 36

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    defaultConfig {
        applicationId = "app.plasmatv.proto.flutter"
        minSdk = 28
        targetSdk = 36
        versionCode = flutter.versionCode
        versionName = flutter.versionName
        ndk.abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
    }
    flavorDimensions += "renderer"
    productFlavors {
        create("skia") {
            dimension = "renderer"
            applicationIdSuffix = ".skia"
            manifestPlaceholders["enableImpeller"] = "false"
        }
        create("impeller") {
            dimension = "renderer"
            applicationIdSuffix = ".impeller"
            manifestPlaceholders["enableImpeller"] = "true"
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
        }
    }
}
dependencies {
    implementation("androidx.media3:media3-exoplayer:1.11.1")
}
flutter {
    source = "../.."
}
