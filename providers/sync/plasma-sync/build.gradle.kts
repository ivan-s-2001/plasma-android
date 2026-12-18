plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
dependencies {
    api(project(":core:sync"))
    implementation(project(":core:network"))
    implementation(libs.ipaddress)
    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":core:sync")))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

tasks.test {
    val binary = providers.environmentVariable("PLASMA_SYNC_TEST_BINARY")
    inputs.property("integrationEnabled", binary.isPresent)
    if (binary.isPresent) inputs.file(binary.get())
}
