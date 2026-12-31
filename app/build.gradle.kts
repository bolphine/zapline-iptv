import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keyProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
// Versions of the two apps (the release workflows read these lines).
val iptvVersion = "2.3"
val iptvVersionCode = 20
val streamVersion = "2.6"
val streamVersionCode = 14

fun secret(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() } ?: keyProps.getProperty(name)

android {
    namespace = "com.zapline.iptv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.zapline.iptv"
        minSdk = 26
        targetSdk = 35
    }

    // Two apps from one codebase: Zapline IPTV (playlists, live TV) and Zapline Stream (films and series through
    // TorBox). They share the player, casting and design; each has its own home screens.
    flavorDimensions += "product"
    // The stand-in TV.
    sourceSets { getByName("test") { java.srcDir("../core/src/testShared/java"); resources.srcDir("../core/src/testShared/resources"); kotlin.srcDir("../core/src/testShared/java") } }
    productFlavors {
        create("iptv") {
            dimension = "product"
            applicationId = "com.zapline.iptv"
            versionCode = iptvVersionCode
            versionName = iptvVersion
            manifestPlaceholders["appLabel"] = "Zapline"
        }
        create("stream") {
            dimension = "product"
            applicationId = "com.zapline.stream"
            versionCode = streamVersionCode
            versionName = streamVersion
            manifestPlaceholders["appLabel"] = "Zapline Stream"
        }
    }

    // Release signing comes from outside the repo: environment variables (CI) or a local, git-ignored
    // keystore.properties. Without either, release builds fall back to the debug key so anyone can build.
    signingConfigs {
        val store = secret("ZAPLINE_KEYSTORE")
        if (store != null) create("release") {
            storeFile = rootProject.file(store)
            storePassword = secret("ZAPLINE_KEYSTORE_PASSWORD")
            keyAlias = secret("ZAPLINE_KEY_ALIAS")
            keyPassword = secret("ZAPLINE_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            it.maxHeapSize = "2g"
            // Tests that are about being offline say so themselves.
            it.systemProperty("zapline.net", "up")
            it.forkEvery = 1
        }
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    val media3 = "1.5.1"
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    // Player controls need icons outside the core set (pause, subtitles, picture-in-picture...). R8 strips the unused ones.
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-extractor:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    // Software audio decoding (DTS, TrueHD, AC-3/E-AC-3) for phones without those decoders.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")

    // Chromecast: the Default Media Receiver plays HLS and MP4 sent from the phone.
    implementation("com.google.android.gms:play-services-cast-framework:22.0.0")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    implementation("androidx.appcompat:appcompat:1.7.0")

    implementation(project(":core"))
    // Zapline Stream on Google TV: QR codes for phone setup; startup profile installer.
    "streamImplementation"("com.google.zxing:core:3.5.4")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // Streaming JSON reader: Xtream catalogues can be tens of MB, too big to hold as one string on a phone.
    implementation("com.google.code.gson:gson:2.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
