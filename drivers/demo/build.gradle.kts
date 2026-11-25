plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":drivers:api"))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
