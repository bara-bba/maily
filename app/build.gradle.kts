import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Signing: a stable key is required so the SHA-1 registered in Google Cloud
// (for Gmail OAuth) matches every build. CI can override the committed dev key
// with the SIGNING_KEYSTORE_B64 / SIGNING_PASSWORD secrets.
val ciKeystoreB64: String? = System.getenv("SIGNING_KEYSTORE_B64")?.takeIf { it.isNotBlank() }
val keystoreFile: File = if (ciKeystoreB64 != null) {
    val f = layout.buildDirectory.file("ci-keystore.jks").get().asFile
    f.parentFile.mkdirs()
    f.writeBytes(Base64.getMimeDecoder().decode(ciKeystoreB64))
    f
} else {
    file("swipemail-dev.jks")
}
val keystorePassword: String = System.getenv("SIGNING_PASSWORD")?.takeIf { it.isNotBlank() } ?: "swipemail"
val keyAliasName: String = System.getenv("SIGNING_ALIAS")?.takeIf { it.isNotBlank() } ?: "swipemail"

android {
    namespace = "app.swipemail"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.swipemail"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1)
        versionName = "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
    }

    signingConfigs {
        create("stable") {
            storeFile = keystoreFile
            storePassword = keystorePassword
            keyAlias = keyAliasName
            keyPassword = keystorePassword
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("stable")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("stable")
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
        compose = true
    }
    packaging {
        resources {
            excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES")
            // android-mail and android-activation both ship these; keep one copy (do not exclude).
            pickFirsts += setOf(
                "META-INF/mimetypes.default", "META-INF/mailcap", "META-INF/mailcap.default",
                "META-INF/javamail.default.providers", "META-INF/javamail.default.address.map",
                "META-INF/javamail.charset.map",
            )
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    // Background mail check
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // IMAP / SMTP
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")

    // Google OAuth (AuthorizationClient → access token for IMAP/SMTP XOAUTH2)
    implementation("com.google.android.gms:play-services-auth:21.3.0")
}
