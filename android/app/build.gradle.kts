import org.gradle.api.GradleException
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.StringReader
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Release signing credentials come from environment variables (GitHub Actions) or a
// gitignored local android/keystore.properties file. Never commit secrets or keystores.
val keystoreProperties = Properties().apply {
    val propFile = rootProject.file("keystore.properties")
    if (propFile.isFile) {
        val text = propFile.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        StringReader(text).use { load(it) }
    }
}

fun signingSetting(envName: String, propName: String): String? =
    System.getenv(envName)?.trim()?.takeIf { it.isNotEmpty() }
        ?: keystoreProperties.getProperty(propName)?.trim()?.takeIf { it.isNotEmpty() }

val releaseStorePath = signingSetting("PCREMOTE_KEYSTORE_PATH", "storeFile")
val releaseStorePassword = signingSetting("PCREMOTE_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingSetting("PCREMOTE_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingSetting("PCREMOTE_KEY_PASSWORD", "keyPassword")

val releaseSigningFields = listOf(releaseStorePath, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
val anyReleaseSigningSet = releaseSigningFields.any { it != null }
val allReleaseSigningSet = releaseSigningFields.all { it != null }
val releaseStoreFile = releaseStorePath?.let { path ->
    val candidate = file(path)
    if (candidate.isAbsolute) candidate else rootProject.file(path)
}
val requireReleaseSigning = (findProperty("pcremote.requireReleaseSigning") as? String)
    ?.equals("true", ignoreCase = true) == true

if (anyReleaseSigningSet && !allReleaseSigningSet) {
    throw GradleException(
        "Incomplete Android release signing configuration. Set all four of " +
            "PCREMOTE_KEYSTORE_PATH/storeFile, PCREMOTE_KEYSTORE_PASSWORD/storePassword, " +
            "PCREMOTE_KEY_ALIAS/keyAlias, and PCREMOTE_KEY_PASSWORD/keyPassword.",
    )
}
if (allReleaseSigningSet && releaseStoreFile?.isFile != true) {
    throw GradleException("Android release keystore file not found: ${releaseStoreFile?.path}")
}
val hasReleaseSigning = allReleaseSigningSet && releaseStoreFile?.isFile == true
if (requireReleaseSigning && !hasReleaseSigning) {
    throw GradleException(
        "Release signing is required (-Ppcremote.requireReleaseSigning=true), but no valid " +
            "release keystore configuration was provided. See docs/frontend/release-signing.md.",
    )
}

val appVersionName = (findProperty("pcremote.versionName") as? String)
    ?.trim()?.takeIf { it.isNotEmpty() } ?: "0.2.0"
val appVersionCode = (findProperty("pcremote.versionCode") as? String)
    ?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()
    ?: run {
        val raw = findProperty("pcremote.versionCode") as? String
        if (!raw.isNullOrBlank()) throw GradleException("Invalid pcremote.versionCode: '$raw'")
        2
    }

android {
    namespace = "com.pcremote.client"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.pcremote.client"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "IS_PREVIEW", "false")
        buildConfigField("int", "DEFAULT_WS_PORT", "9876")
        buildConfigField("int", "DEFAULT_DISCOVERY_PORT", "9877")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                // minSdk is 26 (Android 8.0): V2 and V3 are supported natively; omit legacy V1.
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        create("preview") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            buildConfigField("boolean", "IS_PREVIEW", "true")
            buildConfigField("int", "DEFAULT_WS_PORT", "9878")
            buildConfigField("int", "DEFAULT_DISCOVERY_PORT", "9879")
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

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                System.getProperties()
                    .stringPropertyNames()
                    .filter { it.startsWith("pcremote.") || it.startsWith("robolectric.") }
                    .forEach { key ->
                        test.systemProperty(key, System.getProperty(key))
                    }
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.activity:activity-compose:1.10.1")

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")

    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")

    debugImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
