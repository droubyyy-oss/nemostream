plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("kotlin-parcelize")
    // Marks classes the way the CloudStream app does ($stable): 1 in 3 extensions does not start without it.
    id("org.jetbrains.kotlin.plugin.compose")
}

val verName = providers.gradleProperty("APP_VERSION_NAME").orNull ?: "1.1"
val verCode = (providers.gradleProperty("APP_VERSION_CODE").orNull ?: "2").toInt()

// Firebase (for shared user reviews): read project id + API key from app/google-services.json if present.
// Without the file the app still builds and keeps reviews on the device only.
val firebaseJson = file("google-services.json")
val firebaseProjectId: String = if (firebaseJson.exists())
    Regex("\"project_id\"\\s*:\\s*\"([^\"]+)\"").find(firebaseJson.readText())?.groupValues?.get(1).orEmpty() else ""
val firebaseApiKey: String = if (firebaseJson.exists())
    Regex("\"current_key\"\\s*:\\s*\"([^\"]+)\"").find(firebaseJson.readText())?.groupValues?.get(1).orEmpty() else ""

android {
    namespace = "com.novatv.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.droubyyy.aljoudplus" // its own id: installs next to the older apps
        minSdk = 24
        targetSdk = 34
        versionCode = verCode
        versionName = verName

        vectorDrawables {
            useSupportLibrary = true
        }

        buildConfigField("String", "FIREBASE_PROJECT_ID", "\"$firebaseProjectId\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"$firebaseApiKey\"")
    }

    // Fixed key so every APK built on GitHub can install over the previous one.
    // Uses the standard public Android debug passwords: not for Play Store releases.
    signingConfigs {
        getByName("debug") {
            storeFile = file("novatv-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            // This is the build everyone installs: Android runs a debuggable app much slower.
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging { resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF" }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// The CloudStream library asks for a newer compileSdk than this Android plugin supports, but uses nothing from it.
tasks.matching { it.name.matches(Regex("check.*AarMetadata")) }.configureEach { enabled = false }

dependencies {
    // Runs CloudStream extensions (.cs3). GPL-3.0: applies to the app if it is given to others.
    implementation("com.github.recloudstream.cloudstream:library:v4.9.1") {
        exclude(group = "org.json", module = "json") // part of Android
    }
    compileOnly("com.fasterxml.jackson.core:jackson-databind:2.13.1") // comes with the library above, but hidden from this code
    compileOnly("com.github.Blatzar:NiceHttp:0.4.18") // the same
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.26.3") // same version and spelling as in the library above: Linux tells capitals apart

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.activity:activity-ktx:1.9.1")

    // Not used by this app itself. CloudStream carries these, and extensions expect to find them.
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("me.xdrop:fuzzywuzzy:1.4.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.12.4")

    // TV (Leanback)
    implementation("androidx.leanback:leanback:1.0.0")

    // Image loading
    implementation("io.coil-kt:coil:2.7.0")
    implementation("androidx.palette:palette-ktx:1.0.0")

    // Player (Media3 / ExoPlayer)
    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-ui:1.5.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.0")

    // Sound that many devices cannot play themselves (AC3, E-AC3, DTS, TrueHD). GPL-3.0, made for the Media3 version above.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")

    // Splash
    implementation("androidx.core:core-splashscreen:1.0.1")

    // Networking + parsing for content sources
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:5.3.2")
    implementation("org.jsoup:jsoup:1.22.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Built-in WireGuard VPN
    implementation("com.wireguard.android:tunnel:1.0.20230706")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.0.4")
}
