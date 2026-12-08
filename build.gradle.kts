import java.util.Properties

plugins {
    id("com.android.application") version "8.9.2"
    id("org.jetbrains.kotlin.android") version "2.1.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21"
}

// Optional local default for the classic console's one-tap connect. Kept out of git so a public
// clone never carries a real watch address; `watch.mac=` in local.properties enables it.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.noisefit.offline"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.noisefit.offline"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "1.2.3"
        buildConfigField(
            "String",
            "DEFAULT_WATCH_MAC",
            "\"${localProps.getProperty("watch.mac", "")}\"",
        )
    }

    // Reuse the repo's debug key so upgrading over the classic build keeps the stored pair key
    // and health history instead of tripping INSTALL_FAILED_UPDATE_INCOMPATIBLE.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    // Keep the existing flat tree: the legacy aapt2/javac build and the JVM tests both
    // point at src/ and res/, so Gradle consumes the same files instead of a copy.
    sourceSets["main"].apply {
        manifest.srcFile("AndroidManifest.xml")
        java.srcDirs("src")
        kotlin.srcDirs("src")
        res.srcDirs("res")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation(platform("androidx.compose:compose-bom:2025.01.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
}
