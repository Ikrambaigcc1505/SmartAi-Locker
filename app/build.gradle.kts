plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  // google.services left unused for 100% offline/serverless architecture
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    val resolvePropOrEnv: (String, String?) -> String? = { propKey, envKey ->
      (project.findProperty(propKey) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        ?: envKey?.let { System.getenv(it) }?.trim()?.takeIf { it.isNotEmpty() }
    }
    val resolvedVersionCode = (
      resolvePropOrEnv("APP_VERSION_CODE", "APP_VERSION_CODE")
        ?: resolvePropOrEnv("VERSION_CODE", "VERSION_CODE")
      )?.toIntOrNull()?.takeIf { it > 0 } ?: 1
    val resolvedVersionName = (
      resolvePropOrEnv("APP_VERSION_NAME", "APP_VERSION_NAME")
        ?: resolvePropOrEnv("VERSION_NAME", "VERSION_NAME")
      ) ?: "1.0.0"
    val resolvedUpdateManifestUrl = (
      resolvePropOrEnv("UPDATE_MANIFEST_URL", "UPDATE_MANIFEST_URL")
        ?: "https://ikrambaigcc1505.github.io/SmartAi-Locker/version.json"
      ).replace("\"", "\\\"")

    applicationId = "com.aistudio.smartailocker.kxmpzq"
    minSdk = 24
    targetSdk = 36
    versionCode = resolvedVersionCode
    versionName = resolvedVersionName

    buildConfigField("String", "UPDATE_MANIFEST_URL", "\"$resolvedUpdateManifestUrl\"")

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val propOrEnv: (String, String?) -> String? = { propKey, envKey ->
        (project.findProperty(propKey) as? String)?.takeIf { it.isNotBlank() }
          ?: envKey?.let { System.getenv(it) }?.takeIf { it.isNotBlank() }
      }
      val configuredPath = propOrEnv("KEYSTORE_FILE", "KEYSTORE_FILE")
        ?: propOrEnv("KEYSTORE_PATH", "KEYSTORE_PATH")
        ?: propOrEnv("ANDROID_KEYSTORE_PATH", "ANDROID_KEYSTORE_PATH")
      val configuredFile = configuredPath?.let { file(it) }
      val defaultUploadKey = file("${rootDir}/my-upload-key.jks")
      val resolvedKeystore = when {
        configuredFile != null && configuredFile.exists() -> configuredFile
        defaultUploadKey.exists() -> defaultUploadKey
        else -> null
      }
      val resolvedStorePass = propOrEnv("KEYSTORE_PASSWORD", "KEYSTORE_PASSWORD")
        ?: propOrEnv("STORE_PASSWORD", "STORE_PASSWORD")
        ?: propOrEnv("ANDROID_KEYSTORE_PASSWORD", "ANDROID_KEYSTORE_PASSWORD")
      val resolvedAlias = propOrEnv("KEY_ALIAS", "KEY_ALIAS")
        ?: propOrEnv("ANDROID_KEY_ALIAS", "ANDROID_KEY_ALIAS")
        ?: "upload"
      val resolvedKeyPass = propOrEnv("KEY_PASSWORD", "KEY_PASSWORD")
        ?: propOrEnv("ANDROID_KEY_PASSWORD", "ANDROID_KEY_PASSWORD")
        ?: resolvedStorePass

      if (resolvedKeystore != null && !resolvedStorePass.isNullOrBlank() && !resolvedKeyPass.isNullOrBlank()) {
        storeFile = resolvedKeystore
        storePassword = resolvedStorePass
        keyAlias = resolvedAlias
        keyPassword = resolvedKeyPass
      } else {
        storeFile = file("${rootDir}/debug.keystore")
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
      }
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
      isShrinkResources = true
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
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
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

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.biometric)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material3.window.size)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.fragment)
  implementation(libs.androidx.lifecycle.process)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  // implementation(libs.firebase.firestore)
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  // implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  implementation(libs.play.services.ads)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}
