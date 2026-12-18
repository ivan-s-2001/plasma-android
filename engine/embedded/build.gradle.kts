plugins { alias(libs.plugins.android.library) }
android {
    namespace = "app.plasmatv.engine.embedded"
    compileSdk = 37
    defaultConfig { minSdk = 28 }
    buildFeatures { aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
val engineAar = files(rootProject.tasks.named("resolveEmbeddedEngineAar"))
// A local AAR cannot be nested in an Android library AAR; the application packages it.
dependencies {
    compileOnly(engineAar)
    api(project(":core:model"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(engineAar)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
