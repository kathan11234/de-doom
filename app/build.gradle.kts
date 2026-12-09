import java.util.Properties

// The relay server address stays out of the public source: put
//   dedoom.server=https://your-server/dedoom
// in local.properties (not committed). Users can also change it in the app.
// Public builds: pass -Pdedoom.server= (empty) to leave it out; users then type it in Settings.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val relayServer: String = (findProperty("dedoom.server") as String?) ?: localProps.getProperty("dedoom.server", "")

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
        versionCode = 11
        versionName = "0.2.0"
        buildConfigField("String", "SERVER", "\"$relayServer\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
}
