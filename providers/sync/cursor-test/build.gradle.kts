plugins { alias(libs.plugins.kotlin.jvm) }
dependencies {
    testImplementation(project(":core:sync"))
    testImplementation(testFixtures(project(":core:sync")))
    testImplementation(libs.junit)
}
