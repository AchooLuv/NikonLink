import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing material lives outside this repository. The build can read it from:
//   1. -PkeystoreProperties=/absolute/path/to/keystore.properties
//   2. NIKONLINK_KEYSTORE_PROPERTIES environment variable
//   3. an untracked keystore.properties in the repository root (local convenience)
// Never commit a keystore or its passwords. Debug builds never need these values.
val releaseKeystorePropertiesPath = (project.findProperty("keystoreProperties") as String?)
    ?.takeIf { it.isNotBlank() }
    ?: System.getenv("NIKONLINK_KEYSTORE_PROPERTIES")?.takeIf { it.isNotBlank() }
    ?: rootProject.file("keystore.properties").absolutePath
val releaseKeystorePropertiesFile = rootProject.file(releaseKeystorePropertiesPath)
val releaseKeystoreProperties = Properties().apply {
    if (releaseKeystorePropertiesFile.isFile) {
        releaseKeystorePropertiesFile.inputStream().use { load(it) }
    }
}

fun releaseSigningValue(propertyName: String, environmentName: String): String? =
    System.getenv(environmentName)?.takeIf { it.isNotBlank() }
        ?: releaseKeystoreProperties.getProperty(propertyName)?.takeIf { it.isNotBlank() }

val releaseStoreFile = releaseSigningValue("storeFile", "NIKONLINK_KEYSTORE_FILE")
val releaseStorePassword = releaseSigningValue("storePassword", "NIKONLINK_KEYSTORE_PASSWORD")
val releaseKeyAlias = releaseSigningValue("keyAlias", "NIKONLINK_KEY_ALIAS")
val releaseKeyPassword = releaseSigningValue("keyPassword", "NIKONLINK_KEY_PASSWORD")
val hasReleaseSigning = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
).all { !it.isNullOrBlank() }

android {
    namespace = "com.achooluv.nikonlink"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.achooluv.nikonlink"
        minSdk = 29
        targetSdk = 35
        versionCode = 93
        versionName = "0.7.1"

        // NikonLink ships for arm64 devices only. Pass -Parm64Only=false to build a
        // host-ABI test APK for an x86_64 emulator.
        val arm64Only = (project.findProperty("arm64Only") ?: "true").toString().toBoolean()
        if (arm64Only) {
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }
        resourceConfigurations += listOf("zh", "en")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-cloud"
        }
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
        freeCompilerArgs += listOf("-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi")
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
}

// Fail a release build before it can silently produce an unsigned APK.
gradle.taskGraph.whenReady {
    val releaseTasks = setOf(
        "assembleRelease",
        "bundleRelease",
        "installRelease",
        "packageRelease",
        "signReleaseBundle",
    )
    if (allTasks.any { it.name in releaseTasks } && !hasReleaseSigning) {
        throw org.gradle.api.GradleException(
            "Release signing is not configured. Provide -PkeystoreProperties=/absolute/path/keystore.properties " +
                "or set NIKONLINK_KEYSTORE_PROPERTIES (or create an untracked root keystore.properties). " +
                "Never commit the keystore or passwords.",
        )
    }
}
