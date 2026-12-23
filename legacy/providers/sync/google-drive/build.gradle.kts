plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
dependencies {
    api(project(":core:sync"))
    api(project(":providers:sync:object-store"))
    implementation(project(":core:network"))
    testImplementation(project(":providers:sync:plasma-sync"))
    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":core:sync")))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
