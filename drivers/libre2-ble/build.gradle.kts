plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "org.universalcgm.drivers.libre2ble"
}

dependencies {
    api(project(":drivers:api"))
    implementation(project(":drivers:libre2-diagnostics"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
