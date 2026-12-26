import java.util.Properties

// The server address stays out of the public source: put
//   dedoom.server=https://your-server/dedoom
// in local.properties (not committed). It is built into the app: the update check, the account API
// and the partner link all use it (only debug builds, and builds without one, show an editor in
// Partner link). A release build without it
// could never see an update (app-standard.md, section 4), so release builds stop here without it;
// -Pdedoom.noServer=true allows one anyway (a public build whose users type the address in).
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val relayServer: String = (findProperty("dedoom.server") as String?) ?: localProps.getProperty("dedoom.server", "")
if (relayServer.isBlank() && findProperty("dedoom.noServer") != "true" &&
    gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }
) {
    throw GradleException(
        "Release build without a server address: add dedoom.server=https://<server>/dedoom to local.properties " +
            "(ask the owner for it). Without it the app can't check for updates."
    )
}
// The maintained de-doom app is com.dedoom.app.spaceqa (since 0.2.0-test.12): normal builds use that ID
// so every release updates the same install in place. -Pdedoom.appIdSuffix=NAME builds another existing
// suffixed install; -Pdedoom.appIdSuffix= (empty) builds the original com.dedoom.app. (Side-by-side test
// builds, -Pdedoom.testId, were removed after 0.4.9.)
val appIdSuffix: String = (findProperty("dedoom.appIdSuffix") as String?) ?: "spaceqa"
require(appIdSuffix.matches(Regex("[a-z][a-z0-9]*|"))) { "dedoom.appIdSuffix must be lowercase letters/digits" }

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.dedoom.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.dedoom.app"
        minSdk = 29
        targetSdk = 36
        // 0.4.0: 48 and 49 were QA builds (test phones only, never published); 49 added the date-row filter, 50 the QA fixes.
        versionCode = (findProperty("dedoom.versionCode") as String?)?.toInt() ?: 76
        versionName = (findProperty("dedoom.versionName") as String?) ?: "0.7.2"
        buildConfigField("String", "SERVER", "\"$relayServer\"")
        // QA builds only (-Pdedoom.qaFeed=true, never published): the update test feed (QaFeed.kt).
        buildConfigField("boolean", "QA_FEED", (findProperty("dedoom.qaFeed") == "true").toString())
        manifestPlaceholders["appLabel"] = "@string/app_name"
        if (appIdSuffix.isNotEmpty()) applicationIdSuffix = ".$appIdSuffix"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key here only so the APK installs for a local check: the server
            // re-signs every published APK with the release key (tools/publish_apk.sh). Built
            // non-debuggable: debuggable builds run Compose far slower.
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
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.10.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation("junit:junit:4.13.2")
}
