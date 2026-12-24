plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
}

// The release key comes from the environment. Without it, release builds are unsigned.
val releaseKeystore = providers.environmentVariable("KEYSTORE_PATH").orNull
  ?.takeIf { it.isNotBlank() }
  ?.let { file(it) }
  ?.takeIf { it.isFile }

android {
  namespace = "me.azraftaohid.miniclient"
  compileSdk { version = release(37) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "me.azraftaohid.miniclient"
    minSdk = 29
    targetSdk = 36
    versionCode = 1
    versionName = "0.1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  signingConfigs {
    if (releaseKeystore != null) {
      create("release") {
        storeFile = releaseKeystore
        storePassword = providers.environmentVariable("STORE_PASSWORD").orNull
        keyAlias = providers.environmentVariable("KEY_ALIAS").getOrElse("upload")
        keyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.findByName("release")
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
  lint {
    // The first three depend on the date, so the same commit could pass one day and fail the next.
    // targetSdk stays at 36 on purpose (Blueprint A-7).
    disable += setOf(
      "GradleDependency",
      "NewerVersionAvailable",
      "AndroidGradlePluginVersion",
      "OldTargetApi",
    )
    // Only for the old com.example app. Removed with it in S-8.
    baseline = file("lint-baseline.xml")
  }
  testOptions { unitTests { isReturnDefaultValues = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Gradle does not see these inputs by itself, and would reuse old test results after they change.
tasks.withType<Test>().configureEach {
  val miniserveBins = providers.environmentVariable("MINISERVE_BINS").orElse("")
  inputs.property("miniserveBins", miniserveBins)
  inputs.files(miniserveBins.map { bins -> bins.split(File.pathSeparator).filter { it.isNotBlank() } })
    .withPropertyName("miniserveBinaries")
    .withPathSensitivity(PathSensitivity.NONE)
  // ArchitectureTest reads the source files.
  inputs.dir(layout.projectDirectory.dir("src/main/java"))
    .withPropertyName("mainSources")
    .withPathSensitivity(PathSensitivity.RELATIVE)
  // BackupRulesTest reads the backup rules.
  inputs.dir(layout.projectDirectory.dir("src/main/res/xml"))
    .withPropertyName("xmlResources")
    .withPathSensitivity(PathSensitivity.RELATIVE)
}

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.jsoup)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.okhttp)

  // Used only by the old com.example code. Removed in S-8.
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  ksp(libs.androidx.room.compiler)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.okhttp.mockwebserver3)
  testImplementation(libs.okhttp.tls)

  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)

  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
