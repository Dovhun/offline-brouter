import org.gradle.api.GradleException
import java.io.File
import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) {
        FileInputStream(keystorePropsFile).use { load(it) }
    }
}

fun resolveSigningProp(envKey: String, propKey: String): String? =
    System.getenv(envKey)?.trim()?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propKey)?.trim()?.takeIf { it.isNotBlank() }

val releaseStorePath = resolveSigningProp("KEYSTORE_PATH", "storeFile")
val releaseStorePassword = resolveSigningProp("KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = resolveSigningProp("KEY_ALIAS", "keyAlias")
val releaseKeyPassword = resolveSigningProp("KEY_PASSWORD", "keyPassword")
val releaseStoreFile = releaseStorePath?.let { path ->
    val candidate = File(path)
    if (candidate.isAbsolute) candidate else rootProject.file(path)
}?.takeIf { it.isFile }
val hasAnySigningInput = keystorePropsFile.isFile ||
    releaseStorePath != null ||
    releaseStorePassword != null ||
    releaseKeyAlias != null ||
    releaseKeyPassword != null
val hasReleaseSigning = releaseStoreFile != null &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

if (hasAnySigningInput && !hasReleaseSigning) {
    val problems = buildList {
        if (releaseStorePath == null) {
            add("KEYSTORE_PATH / storeFile (missing)")
        } else if (releaseStoreFile == null) {
            add("KEYSTORE_PATH / storeFile (file not found)")
        }
        if (releaseStorePassword == null) add("KEYSTORE_PASSWORD / storePassword (missing)")
        if (releaseKeyAlias == null) add("KEY_ALIAS / keyAlias (missing)")
        if (releaseKeyPassword == null) add("KEY_PASSWORD / keyPassword (missing)")
    }
    throw GradleException(
        "Incomplete or invalid release signing configuration: ${problems.joinToString(", ")}",
    )
}

if (!hasReleaseSigning) {
    logger.lifecycle(
        "Release signing not configured; copy keystore.properties.example to keystore.properties to sign release APKs.",
    )
}

android {
    namespace = "com.offlinebrouter"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.offlinebrouter"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.0.2"
    }

    androidResources {
        localeFilters += listOf("en", "uk")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFile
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
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.github.abrensch.brouter:brouter-core:v1.7.11")
    implementation("com.garmin:fit:21.223.0")
    implementation("com.google.code.gson:gson:2.12.1")
    implementation("com.google.android.gms:play-services-location:21.3.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
