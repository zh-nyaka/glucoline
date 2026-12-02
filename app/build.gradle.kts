plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "org.universalcgm.sensorlab"

    defaultConfig {
        applicationId = "org.universalcgm.sensorlab"
        targetSdk = 36
        versionCode = 1
        // Build stamp so diagnostic reports always identify the exact APK (owner workflow:
        // multiple updates per day). Format: 0.1.0-b<MMddHHmm>.
        versionName = "0.1.0-b" + (System.currentTimeMillis() / 60000L)
    }

    // "standard": passive diagnostics only. "research": additionally allows the single,
    // allowlisted Libre identification command (docs/PROTOCOL_RESEARCH.md, Stage A).
    flavorDimensions += "safety"
    productFlavors {
        create("standard") {
            dimension = "safety"
            buildConfigField("boolean", "RESEARCH_NFC_COMMANDS", "false")
        }
        create("research") {
            dimension = "safety"
            applicationIdSuffix = ".research"
            versionNameSuffix = "-research"
            buildConfigField("boolean", "RESEARCH_NFC_COMMANDS", "true")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        abortOnError = true
        checkDependencies = true
        // Version-freshness checks need network access and only suggest upgrades;
        // dependency versions are pinned deliberately (docs/ARCHITECTURE.md, "Toolchain").
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:charts"))
    implementation(project(":core:export"))
    implementation(project(":core:ui"))
    implementation(project(":drivers:api"))
    implementation(project(":drivers:libre2-diagnostics"))
    // Stage B (research only): the Libre 2 Gen2 BLE module — crypto, NFC enable session,
    // GATT transport and the experimental streaming driver. The standard APK does not
    // contain this code at all.
    add("researchImplementation", project(":drivers:libre2-ble"))
    // Stage B+ (research only): the Abbott factory-calibration bridge — native
    // libabbottbridge.so + runtime extraction of libDataProcessing.so from the
    // installed LibreLink APK (never bundled; see docs/PROTOCOL_RESEARCH.md).
    add("researchImplementation", project(":drivers:libre2-abbott"))
    implementation(project(":drivers:ottai-stub"))
    implementation(project(":drivers:demo"))
    implementation(project(":features:dashboard"))
    implementation(project(":features:readings"))
    implementation(project(":features:sensorlab"))
    implementation(project(":features:settings"))
    implementation(project(":features:health"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.compose.ui.test.junit4)
}
