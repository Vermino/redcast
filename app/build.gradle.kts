plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// scripts/publish-dev.sh passes -PdevBuild=N for builds that update themselves from the private
// Forgejo repo. Builds without it follow the public GitHub releases.
val devBuild = (findProperty("devBuild") as String?)?.toInt()
// Dev builds sit far above public version codes, so a public release can't install over one.
val devCodeBase = 1000
val devUpdatesUrl = "https://forge.404oak.com/api/v1/repos/Vermino/redcast/releases/latest"
// Read-only token of the redcast-updates Forgejo user, built into dev builds only. Dev APKs live
// only on the private repo, so whoever has one can already read its releases.
// Token that may only open issues on the repo, so the dev overlay can file toy feedback.
val devFeedbackToken = if (devBuild == null) "" else
    file((findProperty("devFeedbackTokenFile") as String?)
        ?: "${System.getProperty("user.home")}/.agent-credentials/redcast-feedback-token")
        .takeIf { it.isFile }?.readText()?.trim().orEmpty()
val devUpdatesToken = if (devBuild == null) "" else
    file((findProperty("devUpdatesTokenFile") as String?)
        ?: "${System.getProperty("user.home")}/.agent-credentials/redcast-updates-token")
        .takeIf { it.isFile }?.readText()?.trim().orEmpty()

android {
    namespace = "com.oak404.redcast"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.oak404.redcast"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.3-toys"
        if (devBuild != null) {
            versionCode = devCodeBase + devBuild
            versionName = "$versionName.$devBuild"
        }
        buildConfigField("String", "DEV_UPDATES_URL", "\"${if (devBuild != null) devUpdatesUrl else ""}\"")
        buildConfigField("String", "DEV_UPDATES_TOKEN", "\"$devUpdatesToken\"")
        buildConfigField("String", "DEV_FEEDBACK_TOKEN", "\"$devFeedbackToken\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Sideloaded personal build: signed with the local debug key so it installs directly.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // UI tests run the real app on the JVM under Robolectric, against a fake RedGIFs.
    testOptions { unitTests { isIncludeAndroidResources = true } }
}

// Versions are pinned in gradle.lockfile and every download is checked against
// gradle/verification-metadata.xml, so a build can't quietly pick up a different library.
// After changing a dependency, see "Dependencies" in the README.
dependencyLocking { lockAllConfigurations() }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    implementation("androidx.media3:media3-database:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.mediarouter:mediarouter:1.8.1")
    implementation("com.google.android.gms:play-services-cast-framework:22.1.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("org.robolectric:robolectric:4.17")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
