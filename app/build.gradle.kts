import com.android.build.api.variant.BuildConfigField
import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.StringReader
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  // alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.vixy.vxrmusic"
    minSdk = 24
    targetSdk = 36
    versionCode = 2
    versionName = "1.1"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    viewBinding = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

// Track .env and environment variables with Configuration-Cache-safe providers so
// SPOTIFY_CLIENT_ID / SPOTIFY_CLIENT_SECRET never stick to stale .env.example placeholders.
val rootDotEnvProvider = providers.fileContents(rootProject.layout.projectDirectory.file(".env")).asText
val spotifyEnvProviders = listOf("SPOTIFY_CLIENT_ID", "SPOTIFY_CLIENT_SECRET").associateWith { key ->
  providers.environmentVariable(key)
}

fun parseDotEnvCredential(rawEnvText: String?, key: String): String? {
  if (rawEnvText.isNullOrBlank()) return null
  val props = Properties()
  props.load(StringReader(rawEnvText))
  return props.getProperty(key)?.trim()?.trim('"', '\'')?.takeIf {
    it.isNotEmpty() && !it.equals("${key}_PLACEHOLDER", ignoreCase = true)
  }
}

androidComponents {
  onVariants { variant ->
    val dotEnvText = rootDotEnvProvider.orNull
    spotifyEnvProviders.forEach { (key, envProvider) ->
      val fromEnv = envProvider.orNull?.trim()?.trim('"', '\'')?.takeIf {
        it.isNotEmpty() && !it.equals("${key}_PLACEHOLDER", ignoreCase = true)
      }
      val resolved = fromEnv ?: parseDotEnvCredential(dotEnvText, key)
      if (resolved != null) {
        val escaped = resolved.replace("\\", "\\\\").replace("\"", "\\\"")
        variant.buildConfigFields?.put(
          key,
          BuildConfigField("String", "\"$escaped\"", "Spotify credential")
        )
      }
    }
  }
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Unused heavy dependencies are commented out to keep the APK lightweight (< 15 MB).
dependencies {
  coreLibraryDesugaring(libs.desugar.jdk.libs.nio)

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.appcompat)
  implementation(libs.google.material)
  implementation(libs.androidx.constraintlayout)
  implementation(libs.androidx.recyclerview)
  implementation(libs.androidx.activity.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.ktx)

  // Media3 (ExoPlayer + MediaSession + SimpleCache)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.session)
  implementation(libs.androidx.media3.datasource)
  implementation(libs.androidx.media3.database)
  implementation(libs.androidx.media3.common)

  // NewPipeExtractor + lightweight networking/serialization
  implementation(libs.newpipe.extractor)
  implementation(libs.okhttp)
  implementation(libs.kotlinx.serialization.json)

  // Offline-first persistence (Room + DataStore)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.datastore.preferences)
  "ksp"(libs.androidx.room.compiler)

  // Lightweight async + artwork loading
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.coroutines.guava)
  implementation(libs.coil)

  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation("org.json:json:20240303")
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
}
